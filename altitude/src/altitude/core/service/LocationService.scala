package altitude.core.service

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.Validators
import altitude.core.dao.LocationDao
import altitude.core.models.Location
import altitude.core.models.LocationKind
import altitude.core.util.Query
import altitude.core.util.Util

/**
 * Categories and Locations, one table and one name pool per repository. Nothing here touches an asset, only membership rows; a
 * recycled asset leaves every Location (`LibraryService.recycleAssets`), and a purge's row delete cascades its memberships.
 */
class LocationService(val app: Altitude) extends MembershipService[Location]:
  override protected val dao: LocationDao = app.DAO.location
  override protected val rowsName: String = "Locations"

  private def validName(name: String): String =
    Validators.validName(name, Api.Field.Location.NAME, Api.Constraints.MAX_LOCATION_NAME_LENGTH)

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
   * for its own.
   */
  def addOrAdoptLocation(
      name: String,
      latitude: Double,
      longitude: Double,
      categoryId: Option[String] = None,
      fromTriage: Boolean = false): Added[Location] =
    txManager.withTransaction {
      categoryId.foreach(requireCategory)
      logger.debug(s"Adding location [$name] at [$latitude, $longitude]" + categoryId.fold("")(id => s" under [$id]"))
      addOrAdopt(
        Location(
          name = validName(name.trim),
          kind = LocationKind.Location,
          categoryId = categoryId,
          latitude = Some(latitude),
          longitude = Some(longitude),
          isTriaged = fromTriage))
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
   * Category. A Category named by its own ID enters alone, its Locations left as they are. The rows are locked in ID order
   * (`LocationDao.clearTriaged`), so two calls over the same rows never wait on each other in a cycle.
   */
  def enterBrowse(locationIds: Set[String]): Int =
    if locationIds.isEmpty then return 0

    txManager.withTransaction {
      val entered = dao.clearTriaged(locationIds)
      if entered > 0 then logger.info(s"$entered Triaged Location(s) and Categories entered Browse")
      entered
    }

  def getAll: List[Location] =
    txManager.asReadOnly {
      dao.getAll
    }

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

  /** Moves a Location under a category, or to the top level with `None`. Categories stay where they are: one level only. */
  def moveToCategory(id: String, categoryId: Option[String]): Location =
    txManager.withTransaction {
      val location: Location = getById(id)
      if location.kind != LocationKind.Location then throw IllegalOperationException(s"Only a Location can be moved: $id")
      categoryId.foreach(requireCategory)

      logger.debug(s"Moving location [${location.name}] to " + categoryId.fold("the top level")(id => s"category [$id]"))
      updateById(id, Map(FieldConst.Location.CATEGORY_ID -> categoryId))
      location.copy(categoryId = categoryId)
    }

  /** A hard delete of either kind. A category's Locations move to the top level first, in the same transaction. */
  override def deleteById(id: String): Int =
    txManager.withTransaction {
      val location: Location = getById(id)

      if location.kind == LocationKind.Category then
        val moved = dao.moveChildrenToRoot(id)
        logger.debug(s"Deleting location category [${location.name}], moving $moved location(s) to the top level")
      else logger.debug(s"Deleting location [${location.name}]")

      super.deleteById(id)
    }

  def addAssets(locationId: String, assetIds: Set[String]): Int =
    txManager.withTransaction {
      requireLocation(locationId)
      if assetIds.isEmpty then 0
      else
        // A recycle of one of them meanwhile either waits for this add and then drops the member, or is waited for, and the
        // asset is then left out
        app.service.asset.shareLockLive(assetIds)
        val added = dao.addAssets(locationId, assetIds)
        logger.debug(s"Added $added of ${assetIds.size} asset(s) to location [$locationId]")
        added
    }

  def removeAssets(locationId: String, assetIds: Set[String]): Int =
    txManager.withTransaction {
      requireLocation(locationId)
      if assetIds.isEmpty then 0
      else
        val removed = dao.removeAssets(locationId, assetIds)
        logger.debug(s"Removed $removed asset(s) from location [$locationId]")
        removed
    }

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

  /** The Locations holding the asset, in path order with their category names */
  def getLocationsOfAsset(assetId: String): List[Location] =
    txManager.asReadOnly {
      dao.getLocationsOfAsset(assetId)
    }

  /** A category is the only thing a Location can be put under */
  private def requireCategory(id: String): Unit =
    if (getById(id): Location).kind != LocationKind.Category then throw IllegalOperationException(s"Not a location category: $id")

  /** Categories hold no assets */
  private def requireLocation(id: String): Unit =
    if (getById(id): Location).kind != LocationKind.Location then
      throw IllegalOperationException(s"Not a location, cannot hold assets: $id")
