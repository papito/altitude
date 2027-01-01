package altitude.core.service

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.Validators
import altitude.core.dao.LocationDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryChange
import altitude.core.models.HistoryProperty
import altitude.core.models.HistoryValues
import altitude.core.models.LibraryChange
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.Location
import altitude.core.models.LocationKind
import altitude.core.util.NameKey
import altitude.core.util.NumberedNames
import altitude.core.util.Query
import altitude.core.util.SearchQuery
import altitude.core.util.Util

class LocationService(val app: Altitude) extends MembershipService[Location]:
  import MembershipService.Joined

  override protected val dao: LocationDao = app.DAO.location

  private def validName(name: String): String =
    Validators.validName(name, Api.Field.Location.NAME, Api.Constraints.MAX_LOCATION_NAME_LENGTH)

  override protected def renumbered(location: Location): Iterator[Location] =
    NumberedNames.of(location.name)(validName).map(name => location.copy(name = name))

  def addLocation(
      name: String,
      latitude: Double,
      longitude: Double,
      categoryId: Option[String] = None,
      fromTriage: Boolean = false): Location =
    addOrAdoptLocation(name, latitude, longitude, categoryId, fromTriage).row

  def addOrAdoptLocation(
      name: String,
      latitude: Double,
      longitude: Double,
      categoryId: Option[String] = None,
      fromTriage: Boolean = false): Added[Location] =
    recordingAdd(HistoryAction.LocationAdded) {
      categoryId.foreach(requireCategory)
      logger.debug(s"Adding location [$name] at [$latitude, $longitude]" + categoryId.fold("")(id => s" under [$id]"))
      val added = addOrAdopt(
        Location(
          name = validName(name.trim),
          kind = LocationKind.Location,
          categoryId = categoryId,
          latitude = Some(latitude),
          longitude = Some(longitude),
          isTriaged = fromTriage))
      if added.adopted || fromTriage then added else added.copy(intoBrowse = enterBrowse(categoryId.toSet))
    }

  def addCategory(name: String, fromTriage: Boolean = false): Location = addOrAdoptCategory(name, fromTriage).row

  def addOrAdoptCategory(name: String, fromTriage: Boolean = false): Added[Location] =
    recordingAdd(HistoryAction.CategoryAdded) {
      logger.debug(s"Adding location category [$name]")
      addOrAdopt(Location(name = validName(name.trim), kind = LocationKind.Category, isTriaged = fromTriage))
    }

  private def recordingAdd(action: HistoryAction)(add: => Added[Location]): Added[Location] =
    history.recording[Added[Location]](added => Some(history.entryNaming(action, added.row.name)))(add)

  private def addOrAdopt(wanted: Location): Added[Location] =
    if wanted.isTriaged then app.service.triage.endTriageIfOffAfterCommit()
    holderOf(wanted.nameKey) match
      case Some(holder) if holder.isTriaged && !wanted.isTriaged && holder.kind == wanted.kind =>
        logger.info(s"Adopting Triaged Location [${holder.persistedId}] \"${holder.name}\": its name was added in Browse")
        Added(holder.copy(isTriaged = false), adopted = true, intoBrowse = enterBrowse(Set(holder.persistedId)))
      case Some(holder) => throw nameTaken(holder)
      case None =>
        wanted.categoryId.foreach(id => dao.shareLock(id).getOrElse(throw BaseDao.notFound(dao.tableName, id)))
        Added(add(wanted))

  private def holderOf(nameKey: String): Option[Location] =
    dao.query(new Query().add(FieldConst.Location.NAME_KEY -> nameKey)).records.headOption

  private def nameTaken(holder: Location): DuplicateException =
    DuplicateException(Option.when(holder.isTriaged) {
      if holder.kind == LocationKind.Category then Const.Msg.Err.CATEGORY_NAME_TRIAGED
      else Const.Msg.Err.LOCATION_NAME_TRIAGED
    })

  def enterBrowse(locationIds: Set[String]): Set[String] =
    if locationIds.isEmpty then return Set.empty

    txManager.withTransaction {
      if !dao.anyTriaged(locationIds) then Set.empty
      else
        val entered =
          dao.clearTriaged(locationIds, LocationKind.Location) ++ dao.clearTriaged(locationIds, LocationKind.Category)
        if entered.nonEmpty then logger.info(s"${entered.size} Triaged Location(s) and Categories entered Browse")
        entered
    }

  def returnToTriage(ids: Set[String]): Set[String] =
    txManager.withTransaction(returnLockedToTriage(ids, lockToReturn(ids)))

  private[service] def lockToReturn(ids: Set[String]): Set[String] = txManager.withTransaction(dao.lockWithLocations(ids))

  private[service] def returnLockedToTriage(ids: Set[String], lockedIds: Set[String]): Set[String] =
    if ids.isEmpty || !app.service.triage.hasTriage then return Set.empty

    app.service.triage.endTriageIfOffAfterCommit()
    val returned = dao.setTriaged(ids, lockedIds)
    logger.info(s"${returned.size} Location(s) and Categories are triaged again; ${ids.size - returned.size} stay in Browse")
    returned

  def allEnterBrowse(): Unit =
    txManager.withTransaction {
      enterBrowse(getAll.filter(_.isTriaged).map(_.persistedId).toSet): Unit
    }

  def getAll: List[Location] =
    txManager.asReadOnly {
      dao.getAll
    }

  def getListed(showTriaged: Boolean = false): List[Location] =
    getAll.filter(location => showTriaged || !location.isTriaged)

  def getLocationsByIds(ids: Set[String]): List[Location] =
    txManager.asReadOnly {
      val locations = dao.getByIds(ids).filter(_.kind == LocationKind.Location)
      val categoryNames =
        dao.getByIds(locations.flatMap(_.categoryId).toSet).map(category => category.persistedId -> category.name).toMap
      locations.map(location => location.copy(categoryName = location.categoryId.flatMap(categoryNames.get)))
    }

  def rename(id: String, newName: String): Location =
    history.recordingWith[Location, Location](entryOfRename) {
      val location: Location = getById(id)
      val renamed = location.copy(name = validName(newName.trim))
      holderOf(renamed.nameKey).filter(_.persistedId != id).foreach(holder => throw nameTaken(holder))

      logger.debug(s"Renaming location [${location.name}] to [${renamed.name}]")
      updateById(id, Map(FieldConst.Location.NAME -> renamed.name, FieldConst.Location.NAME_KEY -> renamed.nameKey))
      (renamed, location)
    }

  private def entryOfRename(renamed: Location, former: Location): Option[LibraryHistoryEntry] =
    val action = former.kind match
      case LocationKind.Location => HistoryAction.LocationRenamed
      case LocationKind.Category => HistoryAction.CategoryRenamed
    history.entryOfRename(action, former.name, renamed.name)

  def moveToCategory(id: String, categoryId: Option[String]): Location =
    history.recordingWith[Location, Location](entryOfMove) {
      val location: Location = getById(id)
      if location.kind != LocationKind.Location then throw IllegalOperationException(s"Only a Location can be moved: $id")
      categoryId.foreach(requireCategory)

      logger.debug(s"Moving location [${location.name}] to " + categoryId.fold("the top level")(id => s"category [$id]"))
      updateById(id, Map(FieldConst.Location.CATEGORY_ID -> categoryId))

      val moved: Location = getById(id)
      if !moved.isTriaged then enterBrowse(categoryId.toSet): Unit
      (moved, location)
    }

  private def entryOfMove(moved: Location, former: Location): Option[LibraryHistoryEntry] =
    def categoryOf(location: Location) = HistoryValues.of(dao.getByIds(location.categoryId.toSet).map(_.name)*)
    Option.when(former.categoryId != moved.categoryId) {
      val change = HistoryChange(HistoryProperty.Category, from = categoryOf(former), to = categoryOf(moved))
      history.entryChanging(HistoryAction.LocationMoved, List(moved.name), List(change))
    }

  def delete(id: String): LibraryChange =
    history.recordingChange {
      val locationIds = dao.moveChildrenToRoot(id)
      val (location, assetIds) = deleted(id)
      location.kind match
        case LocationKind.Location => LibraryChange.DeleteLocation(location, assetIds)
        case LocationKind.Category =>
          logger.debug(s"Moved ${locationIds.size} location(s) of the deleted category [$id] to the top level")
          LibraryChange.DeleteCategory(location, locationIds)
    }

  def undoCategoryDelete(change: LibraryChange.DeleteCategory): Boolean =
    txManager.withTransaction {
      val locations = dao.lockAtTopLevel(change.locationIds)
      val (category, isAdded) = broughtBack(change.category)
      if locations.nonEmpty then
        val moved = Map(FieldConst.Location.CATEGORY_ID -> category.id)
        dao.updateByQuery(Query.withIds(locations.map(_.persistedId).toSet), moved): Unit
        if locations.exists(!_.isTriaged) then enterBrowse(category.id.toSet): Unit
      isAdded || locations.nonEmpty
    }

  // On PostgreSQL, with a share lock, the later of two sets would skip its insert at the unique index once the earlier one commits
  override protected def lockLive(assetIds: Set[String]): Unit = app.service.asset.lockInAnyState(assetIds)

  override protected def lockRemaining(assetIds: Set[String]): Unit = app.service.asset.lockInAnyState(assetIds)

  def setLocation(locationId: String, assetIds: Set[String]): LibraryChange.SetLocation =
    history.recordingChange {
      setLocationAlone(locationId, app.service.asset.withStacks(assetIds))
    }

  def setLocationAlone(locationId: String, assetIds: Set[String]): LibraryChange.SetLocation =
    history.recordingChange {
      requireLocation(locationId): Unit
      val locked = lockedToSet(assetIds, alongside = Set(locationId))
      moveInto(locked.getOrElse(locationId, throw BaseDao.notFound(dao.tableName, locationId)), assetIds, locked)
    }

  def setNewLocation(
      name: String,
      latitude: Double,
      longitude: Double,
      categoryId: Option[String],
      assetIds: Set[String],
      fromTriage: Boolean): LibraryChange.SetLocation =
    history.recordingChange {
      // Locked after the others, the Triaged Location to adopt could deadlock with an Undo that locks a Category's Locations by ID
      val toAdopt = holderOf(NameKey.of(validName(name.trim))).filter(_.kind == LocationKind.Location)
      val taken = app.service.asset.withStacks(assetIds)
      val locked = lockedToSet(taken, alongside = toAdopt.map(_.persistedId).toSet)
      val added = addOrAdoptLocation(name, latitude, longitude, categoryId, fromTriage)
      val change = moveInto(added.row, taken, locked)
      logger.info(
        s"${if added.adopted then "Adopted" else "Created"} location [${added.row.name}] with ${change.assetIds.size} asset(s)")
      change.copy(isNew = !added.adopted, intoBrowse = change.intoBrowse ++ added.intoBrowse)
    }

  private def lockedToSet(assetIds: Set[String], alongside: Set[String]): Map[String, Location] =
    lockLive(assetIds)
    val locked = dao.shareLockAll(dao.getMemberships(assetIds).keySet ++ alongside)
    locked.map(row => row.persistedId -> row).toMap

  private def moveInto(location: Location, assetIds: Set[String], locked: Map[String, Location]): LibraryChange.SetLocation =
    val from = dao.removeFromOthers(location.persistedId, assetIds).map((id, assetIds) => locked(id) -> assetIds)
    val joined = addMembers(location, assetIds)
    logger.debug(
      s"Set ${joined.assetIds.size} of ${assetIds.size} asset(s) to location [${location.persistedId}], " +
        s"${from.values.map(_.size).sum} of them from ${from.size} other(s)")
    LibraryChange.SetLocation(location, joined.assetIds, from, joined.intoBrowse)

  def undoSet(set: LibraryChange.SetLocation): (Set[String], Boolean) =
    txManager.withTransaction {
      app.service.folder.lockTree()
      lockLive(set.assetIds)
      val id = set.location.persistedId
      val lockedIds = dao.lockWithLocations(set.intoBrowse ++ Option.when(set.isNew)(id))
      val locked = dao.shareLockAll(set.from.keySet.map(_.persistedId) + id)

      val removed = dao.removeAssets(id, set.assetIds)
      val isAsAdded = set.isNew && locked.exists {
        row => row.persistedId == id && row.name == set.location.name && row.categoryId == set.location.categoryId
      }
      val isDeleted = isAsAdded && dao.isEmpty(id)
      if isDeleted then
        dao.deleteById(id): Unit
        logger.info(s"Deleted location [$id]: the set that made it was undone")

      putBack(set.from.view.mapValues(_ & removed).toMap): Unit
      val isTriagedAgain = returnLockedToTriage(set.intoBrowse, lockedIds).nonEmpty
      (removed, isDeleted || isTriagedAgain)
    }

  private def putBack(from: Map[Location, Set[String]]): Set[String] =
    from.toList
      .filter(_._2.nonEmpty)
      .sortBy(_._1.persistedId)
      .flatMap((location, assetIds) => addMembers(broughtBack(location)._1, assetIds).assetIds)
      .toSet

  def clearLocation(assetIds: Set[String]): LibraryChange.ClearLocation =
    history.recordingChange {
      val taken = app.service.asset.withStacks(assetIds)
      val locked = lockedToSet(taken, alongside = Set.empty)
      val from = locked.values.toList.sortBy(_.persistedId).map(row => row -> dao.removeAssets(row.persistedId, taken))
      logger.debug(s"Cleared the location of ${from.map(_._2.size).sum} of ${taken.size} asset(s)")
      LibraryChange.ClearLocation(from.filter(_._2.nonEmpty).toMap)
    }

  def clearMatching(query: SearchQuery, description: Option[String]): LibraryChange.ClearLocation =
    app.service.librarySearch.onMatching("Clear Location", query, description)(clearLocation)

  def undoClear(clear: LibraryChange.ClearLocation): Set[String] =
    txManager.withTransaction {
      app.service.folder.lockTree()
      lockLive(clear.from.values.flatten.toSet)
      dao.shareLockAll(clear.from.keySet.map(_.persistedId)): Unit
      txManager.undoingIf(putBack(clear.from))(_.isEmpty)
    }

  override protected def addMembers(location: Location, assetIds: Set[String], withKept: Boolean = false): Joined =
    txManager.withTransaction {
      val joined = super.addMembers(location, assetIds, withKept)

      if app.service.asset.anySorted(joined.assetIds) then joined.copy(intoBrowse = enterBrowse(Set(location.persistedId)))
      else joined
    }

  override protected def addedIfFree(location: Location): Option[Location] =
    txManager.withTransaction {
      if location.isTriaged then app.service.triage.endTriageIfOffAfterCommit()
      val categoryId = location.categoryId.flatMap(dao.shareLock).map(_.persistedId)
      val added = super.addedIfFree(location.copy(categoryId = categoryId))
      if added.exists(!_.isTriaged) then enterBrowse(categoryId.toSet): Unit
      added
    }

  def setMatching(locationId: String, query: SearchQuery, description: Option[String]): LibraryChange.SetLocation =
    app.service.librarySearch.onMatching("Set Location", query, description)(setLocation(locationId, _))

  def setMatchingToNewLocation(
      name: String,
      latitude: Double,
      longitude: Double,
      categoryId: Option[String],
      query: SearchQuery,
      description: Option[String]): LibraryChange.SetLocation =
    app.service.librarySearch.onMatching("Set new Location", query, description)(
      setNewLocation(name, latitude, longitude, categoryId, _, fromTriage = query.isTriageView))

  def removeAssets(locationId: String, assetIds: Set[String]): LibraryChange.RemoveFromLocation =
    history.recordingChange {
      removeAssetsAlone(locationId, app.service.asset.withStacks(assetIds))
    }

  def removeAssetsAlone(locationId: String, assetIds: Set[String]): LibraryChange.RemoveFromLocation =
    history.recordingChange {
      val location = requireLocation(locationId)
      LibraryChange.RemoveFromLocation(location, removed(location, assetIds))
    }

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

  def getLocationsOfAssets(assetIds: Set[String]): Map[String, Location] =
    if assetIds.isEmpty then return Map.empty

    txManager.asReadOnly {
      dao.getLocationsOfAssets(assetIds)
    }

  def getLocationOfAsset(assetId: String): Option[Location] = getLocationsOfAssets(Set(assetId)).get(assetId)

  private def requireCategory(id: String): Location =
    val category: Location = getById(id)
    if category.kind != LocationKind.Category then throw IllegalOperationException(s"Not a location category: $id")
    category

  def requireLocation(id: String): Location =
    val location: Location = getById(id)
    if location.kind != LocationKind.Location then throw IllegalOperationException(s"Not a location, cannot hold assets: $id")
    location
