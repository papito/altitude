package altitude.core.service

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.Validators
import altitude.core.dao.LocationDao
import altitude.core.models.LibraryChange
import altitude.core.models.Location
import altitude.core.models.LocationKind
import altitude.core.util.NumberedNames
import altitude.core.util.Query
import altitude.core.util.SearchQuery
import altitude.core.util.Util

/**
 * Categories and Locations, one table and one name pool per repository. Nothing here touches an asset, only membership rows; a
 * recycled asset leaves every Location (`LibraryService.recycleAssets`), and a purge's row delete cascades its memberships.
 */
class LocationService(val app: Altitude) extends MembershipService[Location]:
  override protected val dao: LocationDao = app.DAO.location

  private def validName(name: String): String =
    Validators.validName(name, Api.Field.Location.NAME, Api.Constraints.MAX_LOCATION_NAME_LENGTH)

  override protected def renumbered(location: Location): Iterator[Location] =
    NumberedNames.of(location.name)(validName).map(name => location.copy(name = name))

  /** [[addOrAdoptLocation]], for a caller that only needs the Location */
  def addLocation(
      name: String,
      latitude: Double,
      longitude: Double,
      categoryId: Option[String] = None,
      fromTriage: Boolean = false): Location =
    addOrAdoptLocation(name, latitude, longitude, categoryId, fromTriage).row

  /**
   * Adds the Location: a Triaged Location when the add is made in Triage (`fromTriage`), a Location of Browse otherwise. An add
   * in Browse under a name a Triaged Location holds adopts it ([[addOrAdopt]]): the pin and the Category asked for are dropped
   * for its own. A Location added in Browse into a triaged Category takes the Category into Browse ([[enterBrowse]]).
   */
  def addOrAdoptLocation(
      name: String,
      latitude: Double,
      longitude: Double,
      categoryId: Option[String] = None,
      fromTriage: Boolean = false): Added[Location] =
    txManager.withTransaction {
      val category = categoryId.map(requireCategory)
      logger.debug(s"Adding location [$name] at [$latitude, $longitude]" + categoryId.fold("")(id => s" under [$id]"))
      val added = addOrAdopt(
        Location(
          name = validName(name.trim),
          kind = LocationKind.Location,
          categoryId = categoryId,
          latitude = Some(latitude),
          longitude = Some(longitude),
          isTriaged = fromTriage))
      // A new Location of Browse; an adopted one took its own Category with it
      if !added.adopted && !fromTriage then category.foreach(categoryEntersBrowse)
      added
    }

  /** [[addOrAdoptCategory]], for a caller that only needs the Category */
  def addCategory(name: String, fromTriage: Boolean = false): Location = addOrAdoptCategory(name, fromTriage).row

  /**
   * Adds the Category: triaged when the add is made in Triage (`fromTriage`). An add in Browse under a name a triaged Category
   * holds adopts it ([[addOrAdopt]]).
   */
  def addOrAdoptCategory(name: String, fromTriage: Boolean = false): Added[Location] =
    txManager.withTransaction {
      logger.debug(s"Adding location category [$name]")
      addOrAdopt(Location(name = validName(name.trim), kind = LocationKind.Category, isTriaged = fromTriage))
    }

  /**
   * Adds the row, unless a row holds its name. A row to add in Browse (one that is not triaged) adopts a triaged holder of its
   * own kind, which Browse may not list: the holder enters Browse as it is stored, with its Category ([[enterBrowse]]), nothing
   * is added, and the answer says so (`adopted`). Any other holder is a duplicate ([[nameTaken]]): one of the other kind, one
   * that is not triaged, and a triaged one for an add in Triage, which lists it. The name is read before the insert, with no
   * lock, so of two adds of one name at once the index `location_01` still refuses the second.
   */
  private def addOrAdopt(wanted: Location): Added[Location] =
    if wanted.isTriaged then app.service.triage.endTriageIfOffAfterCommit()
    holderOf(wanted.nameKey) match
      case Some(holder) if holder.isTriaged && !wanted.isTriaged && holder.kind == wanted.kind =>
        logger.info(s"Adopting Triaged Location [${holder.persistedId}] \"${holder.name}\": its name was added in Browse")
        enterBrowse(Set(holder.persistedId))
        Added(holder.copy(isTriaged = false), adopted = true)
      case Some(holder) => throw nameTaken(holder)
      case None => Added(add(wanted))

  /** The Location or Category of the name key, if any: the two kinds share one pool of names */
  private def holderOf(nameKey: String): Option[Location] =
    dao.query(new Query().add(FieldConst.Location.NAME_KEY -> nameKey)).records.headOption

  /**
   * The refusal of a name a row holds. When the holder is triaged the message says so, by its kind, since Browse may not list it;
   * otherwise the exception carries no message and its catcher words it.
   */
  private def nameTaken(holder: Location): DuplicateException =
    DuplicateException(Option.when(holder.isTriaged) {
      if holder.kind == LocationKind.Category then Const.Msg.Err.CATEGORY_NAME_TRIAGED
      else Const.Msg.Err.LOCATION_NAME_TRIAGED
    })

  /**
   * Takes the Locations, and the Category of each, into Browse: those that are triaged stop being so, for good, and the rest are
   * left as they are; how many it wrote. A Location's Category enters with it so that a Location of Browse is never in a triaged
   * Category. A Category named by its own ID enters alone, its Locations left as they are.
   *
   * It is called wherever a Triaged Location would otherwise come to hold a sorted asset, or a triaged Category a Location of
   * Browse: a sort (`TriageService.sortAssets`, `sortMatching`), [[addAssets]], [[moveToCategory]] and the adds. Most calls find
   * nothing triaged, which one read that locks no row settles. Otherwise the Locations are written first and the Categories
   * after, each kind locked in ID order (`LocationDao.clearTriaged`), which is the order every writer of several `location` rows
   * takes them in (a Category's delete, a move into a Category), so no two wait on each other in a cycle. The Categories are read
   * once the Locations are this transaction's: a Location moved into a Category while this waited for its row takes that
   * Category, not the one it had when this began.
   */
  def enterBrowse(locationIds: Set[String]): Int =
    if locationIds.isEmpty then return 0

    txManager.withTransaction {
      if !dao.anyTriaged(locationIds) then 0
      else
        val entered =
          dao.clearTriaged(locationIds, LocationKind.Location) + dao.clearTriaged(locationIds, LocationKind.Category)
        if entered > 0 then logger.info(s"$entered Triaged Location(s) and Categories entered Browse")
        entered
    }

  /** [[enterBrowse]] for every Triaged Location and Category of the Library */
  def allEnterBrowse(): Unit =
    txManager.withTransaction {
      enterBrowse(getAll.filter(_.isTriaged).map(_.persistedId).toSet): Unit
    }

  /** Takes the Category into Browse when it is triaged, as it comes to hold a Location of Browse ([[enterBrowse]]) */
  private def categoryEntersBrowse(category: Location): Unit =
    // A row once read as not triaged stays so: the flag is only ever cleared
    if category.isTriaged then enterBrowse(Set(category.persistedId)): Unit

  /**
   * Every Category and Location of the repository in path order, each Location with its Category's name and its asset count,
   * triaged ones included: the read for a caller that needs them all. A list offered to a person is [[getListed]].
   */
  def getAll: List[Location] =
    txManager.asReadOnly {
      dao.getAll
    }

  /**
   * The Categories and Locations a list offers a person, as [[getAll]] reads them. The Triaged Locations and the triaged
   * Categories are left out unless `showTriaged` asks for them, which a caller does only where triaged assets are in scope. Each
   * row is judged by its own flag: by the invariant a triaged Category holds Triaged Locations alone, so it goes with them, and a
   * Category of Browse is listed without the Triaged Locations it holds.
   */
  def getListed(showTriaged: Boolean = false): List[Location] =
    getAll.filter(location => showTriaged || !location.isTriaged)

  /** The Locations of the IDs with their category names, in no order; a category's or an unknown ID has no entry */
  def getLocationsByIds(ids: Set[String]): List[Location] =
    txManager.asReadOnly {
      val locations = dao.getByIds(ids).filter(_.kind == LocationKind.Location)
      val categoryNames =
        dao.getByIds(locations.flatMap(_.categoryId).toSet).map(category => category.persistedId -> category.name).toMap
      locations.map(location => location.copy(categoryName = location.categoryId.flatMap(categoryNames.get)))
    }

  def rename(id: String, newName: String): Location =
    txManager.withTransaction {
      val location: Location = getById(id)
      // The copy validates the new name the same way a new row is validated
      val renamed = location.copy(name = validName(newName.trim))
      // A rename adopts nothing: another row of the name refuses it, in words of its own when it is triaged
      holderOf(renamed.nameKey).filter(_.persistedId != id).foreach(holder => throw nameTaken(holder))

      logger.debug(s"Renaming location [${location.name}] to [${renamed.name}]")
      updateById(id, Map(FieldConst.Location.NAME -> renamed.name, FieldConst.Location.NAME_KEY -> renamed.nameKey))
      renamed
    }

  /**
   * Moves a Location under a category, or to the top level with `None`. Categories stay where they are: one level only. A
   * Location of Browse takes a triaged Category it is moved into with it into Browse ([[enterBrowse]]); a Triaged Location leaves
   * the Category as it is.
   */
  def moveToCategory(id: String, categoryId: Option[String]): Location =
    txManager.withTransaction {
      val location: Location = getById(id)
      if location.kind != LocationKind.Location then throw IllegalOperationException(s"Only a Location can be moved: $id")
      val category = categoryId.map(requireCategory)

      logger.debug(s"Moving location [${location.name}] to " + categoryId.fold("the top level")(id => s"category [$id]"))
      updateById(id, Map(FieldConst.Location.CATEGORY_ID -> categoryId))

      // Read again only when the answer can matter. The row is this transaction's from the write on, and the write waited for
      // any entry of the Location into Browse under way, which the first read could not see: that entry took the Category the
      // Location had then, so this move takes the new one
      val moved: Location = if location.isTriaged && category.exists(_.isTriaged) then getById(id) else location
      if !moved.isTriaged then category.foreach(categoryEntersBrowse)
      moved.copy(categoryId = categoryId)
    }

  /**
   * A hard delete of either kind. A category's Locations move to the top level first, in the same transaction, locked in ID order
   * and before the Category, as [[enterBrowse]] takes them.
   */
  override def deleteById(id: String): Int =
    txManager.withTransaction {
      val location: Location = getById(id)

      if location.kind == LocationKind.Category then
        val moved = dao.moveChildrenToRoot(id)
        logger.debug(s"Deleting location category [${location.name}], moving $moved location(s) to the top level")
      else logger.debug(s"Deleting location [${location.name}]")

      super.deleteById(id)
    }

  /**
   * Adds the live assets among the IDs, and those that the Stack of one hides, to the Location; the change has those that were
   * new. A Triaged Location given a sorted asset enters Browse with its Category ([[enterBrowse]]); triaged assets alone leave it
   * triaged.
   */
  def addAssets(locationId: String, assetIds: Set[String]): LibraryChange.AddToLocation =
    txManager.withTransaction {
      val location = requireLocation(locationId)
      // A recycle of one of them meanwhile either waits for this add and then drops the member, or is waited for, and the asset
      // is then left out
      val taken = app.service.asset.withStacks(assetIds)
      app.service.asset.shareLockLive(taken)
      val added = addMembers(location, taken)
      logger.debug(s"Added ${added.size} of ${taken.size} asset(s) to location [$locationId]")
      LibraryChange.AddToLocation(locationId, added)
    }

  /** A Triaged Location given a sorted asset enters Browse with its Category ([[enterBrowse]]) */
  override protected def addMembers(location: Location, assetIds: Set[String]): Set[String] =
    txManager.withTransaction {
      val added = super.addMembers(location, assetIds)

      // A Location read as not triaged stays so, and then nothing is read. Whether an asset is sorted is read under the share
      // locks: a sort of one of them has committed by now, or waits for this add and then takes the Locations it finds the
      // asset in. A sorted asset that was already a member took the Location into Browse when it joined or was sorted
      if location.isTriaged && app.service.asset.anySorted(assetIds) then enterBrowse(Set(location.persistedId)): Unit
      added
    }

  /** A Location whose Category was deleted meanwhile is added at the top level, where that delete would have moved it */
  override protected def addedIfFree(location: Location): Option[Location] =
    txManager.withTransaction {
      if location.isTriaged then app.service.triage.endTriageIfOffAfterCommit()
      super.addedIfFree(location.copy(categoryId = location.categoryId.flatMap(dao.shareLock).map(_.persistedId)))
    }

  /** Undoes an add: takes the assets that it put into the Location, where they are still in it, out again; which they are */
  def undoAdd(change: LibraryChange.AddToLocation): Set[String] =
    txManager.withTransaction {
      app.service.asset.shareLockLive(change.assetIds)
      dao.removeAssets(change.locationId, change.assetIds)
    }

  /** [[addAssets]] of every asset a search matches as the add runs (`LibrarySearchService.onMatching`) */
  def addMatching(locationId: String, query: SearchQuery, description: Option[String]): LibraryChange.AddToLocation =
    app.service.librarySearch.onMatching("Add to Location", query, description)(addAssets(locationId, _))

  /**
   * Takes the assets among the IDs, and those that the Stack of one hides, out of the Location; the change has those that were in
   * it
   */
  def removeAssets(locationId: String, assetIds: Set[String]): LibraryChange.RemoveFromLocation =
    txManager.withTransaction {
      val location = requireLocation(locationId)
      // A recycle of one of them deletes the same memberships, which it may reach in another order than this: it waits for this
      // removal at the assets, or is waited for there, so neither holds a membership the other wants
      val taken = app.service.asset.withStacks(assetIds)
      app.service.asset.shareLockLive(taken)
      val removed = dao.removeAssets(locationId, taken)
      logger.debug(s"Removed ${removed.size} asset(s) from location [$locationId]")
      LibraryChange.RemoveFromLocation(location, removed)
    }

  /** [[removeAssets]] of every asset a search matches as the removal runs (`LibrarySearchService.onMatching`) */
  def removeMatching(locationId: String, query: SearchQuery, description: Option[String]): LibraryChange.RemoveFromLocation =
    app.service.librarySearch.onMatching("Remove from Location", query, description)(removeAssets(locationId, _))

  def removeAssetsFromAllLocations(assetIds: Set[String]): Int =
    if assetIds.isEmpty then return 0

    txManager.withTransaction {
      val removed = dao.removeAssetsFromAllLocations(assetIds)
      logger.trace(s"Removed $removed location membership(s) for assets: ${Util.inBrief(assetIds)}")
      removed
    }

  def getAssetIds(locationId: String): Set[String] =
    txManager.asReadOnly {
      dao.getAssetIds(locationId)
    }

  def getAssetsInAnyLocation(assetIds: Set[String]): Set[String] =
    txManager.asReadOnly {
      dao.getAssetsInAnyLocation(assetIds)
    }

  /** The Locations holding each asset, in path order with their category names; an asset in none has no entry */
  def getLocationsOfAssets(assetIds: Set[String]): Map[String, List[Location]] =
    if assetIds.isEmpty then return Map.empty

    txManager.asReadOnly {
      dao.getLocationsOfAssets(assetIds)
    }

  /** The Locations holding the asset, in path order with their category names */
  def getLocationsOfAsset(assetId: String): List[Location] =
    getLocationsOfAssets(Set(assetId)).getOrElse(assetId, Nil)

  /** The Category of the ID: a category is the only thing a Location can be put under */
  private def requireCategory(id: String): Location =
    val category: Location = getById(id)
    if category.kind != LocationKind.Category then throw IllegalOperationException(s"Not a location category: $id")
    category

  /** The Location of the ID; a Category holds no assets, so it is refused */
  def requireLocation(id: String): Location =
    val location: Location = getById(id)
    if location.kind != LocationKind.Location then throw IllegalOperationException(s"Not a location, cannot hold assets: $id")
    location
