package altitude.core.service

import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.ThreadVariable
import altitude.core.dao.AssetDao
import altitude.core.dao.CustomFieldDao
import altitude.core.dao.ExternalHistoryDao
import altitude.core.dao.LibraryHistoryDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.ExternalHistoryCounts
import altitude.core.models.ExternalHistoryEntry
import altitude.core.models.ExternalHistorySearch
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryAuthor
import altitude.core.models.HistoryChange
import altitude.core.models.HistoryDetail
import altitude.core.models.HistoryListed
import altitude.core.models.HistoryNumbers
import altitude.core.models.HistoryPosition
import altitude.core.models.HistoryProperty
import altitude.core.models.HistoryValues
import altitude.core.models.LibraryChange
import altitude.core.models.LibraryChange.FieldValuesChange
import altitude.core.models.LibraryChange.HeldValue
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.LibraryHistoryFilter
import altitude.core.models.LibraryHistoryPage
import altitude.core.models.NamedPath
import altitude.core.models.RestoreResult
import altitude.core.models.Undone
import altitude.core.transactions.TransactionManager
import altitude.core.util.SortKey

class LibraryHistoryService(
    txManager: TransactionManager,
    settings: SettingsService,
    dao: LibraryHistoryDao,
    externalHistoryDao: ExternalHistoryDao,
    assetDao: AssetDao,
    customFieldDao: CustomFieldDao,
    repositoryService: RepositoryService,
    folderService: FolderService):
  private val isRecording = new ThreadVariable(false)

  def page(
      filter: LibraryHistoryFilter,
      before: Option[HistoryPosition] = None,
      limit: Int = Const.LibraryHistory.ENTRIES_PAGE): LibraryHistoryPage =
    txManager.asReadOnly {
      val read = newest(filter, before, limit + 1)
      val listed = read.take(limit)
      pageOf(listed, next = Option.when(read.size > limit)(listed.last.position))
    }

  /** Every entry that the filter keeps, down to this one of either history, which it may itself leave out */
  def pageThrough(filter: LibraryHistoryFilter, entryId: String): LibraryHistoryPage =
    txManager.asReadOnly {
      val to = dao.getByIds(Set(entryId)).headOption.fold(externalHistoryDao.getById(entryId).position)(_.position)
      val listed = merged(dao.through(filter, to), externalHistoryDao.through(filter.external, to))
      pageOf(listed, next = Option.when(newest(filter, Some(to), limit = 1).nonEmpty)(to))
    }

  /** The accounts that either history names, deleted ones too, each as its last entry has it */
  def people: List[AccountSnapshot] =
    txManager.asReadOnly {
      (dao.actors ++ externalHistoryDao.actors)
        .groupMapReduce((account, _) => account.id)(identity)((one, other) => if one._2.isBefore(other._2) then other else one)
        .values
        .map((account, _) => account)
        .toList
        .sortBy(account => SortKey.of(account.name))
    }

  /** Whether the External folder history has an entry by one of these, or by anyone where none is named */
  def hasExternalEntry(authors: Set[HistoryAuthor]): Boolean =
    txManager.asReadOnly {
      externalHistoryDao.page(ExternalHistorySearch(authors = authors), before = None, limit = 1).nonEmpty
    }

  private def pageOf(listed: List[HistoryListed], next: Option[HistoryPosition]): LibraryHistoryPage =
    val own = listed.collect { case HistoryListed.OfLibrary(entry) => entry }
    LibraryHistoryPage(
      withFileCounts(listed),
      next,
      undone = dao.getByIds(own.flatMap(_.undoesId).toSet).map(one => one.persistedId -> one).toMap,
      undos = dao.undosOf(own.map(_.persistedId).toSet).flatMap(undo => undo.undoesId.map(_ -> undo)).toMap
    )

  private def newest(filter: LibraryHistoryFilter, before: Option[HistoryPosition], limit: Int): List[HistoryListed] =
    merged(dao.page(filter, before, limit), externalHistoryDao.page(filter.external, before, limit)).take(limit)

  private def merged(own: List[LibraryHistoryEntry], external: List[ExternalHistoryEntry]): List[HistoryListed] =
    (own.map(HistoryListed.OfLibrary(_)) ++ external.map(HistoryListed.OfExternalFolder(_)))
      .sortBy(_.position)(using Ordering[HistoryPosition].reverse)

  private def withFileCounts(listed: List[HistoryListed]): List[HistoryListed] =
    val counts = externalHistoryDao.countsOf(listed.collect {
      case HistoryListed.OfExternalFolder(entry, _) => entry.persistedId
    }.toSet)
    listed.map {
      case HistoryListed.OfExternalFolder(entry, _) =>
        HistoryListed.OfExternalFolder(entry, ExternalHistoryCounts(counts.getOrElse(entry.persistedId, Map.empty)))
      case own => own
    }

  def recording[A](describe: A => Option[LibraryHistoryEntry])(change: => A): A =
    if isRecording.value then change
    else
      txManager.withTransaction {
        val result = isRecording.withValue(true)(change)
        describe(result).foreach {
          entry =>
            val stored = write(entry.copy(actor = Some(AccountSnapshot.of(RequestContext.getAccount))))
            txManager.afterCommit {
              RequestContext.libraryHistoryEntryId.value = stored.id
            }
        }
        result
      }

  def recordingWith[A, B](describe: (A, B) => Option[LibraryHistoryEntry])(change: => (A, B)): A =
    recording[(A, B)](describe.tupled)(change)._1

  def record(entry: LibraryHistoryEntry): Unit = recording[Unit](_ => Some(entry))(())

  def recordImport(entry: LibraryHistoryEntry): Unit = txManager.withTransaction(write(entry)): Unit

  def recordingChange[A <: LibraryChange](change: => A): A = recording[A](entryOf)(change)

  def entryOf(change: LibraryChange): Option[LibraryHistoryEntry] = Option.unless(change.isNothing)(described(change))

  def entryOfRestore(result: RestoreResult): Option[LibraryHistoryEntry] =
    Option.when(result.restored.nonEmpty)(
      entryFor(
        HistoryAction.AssetsRestored,
        result.restored,
        changes = List(HistoryChange(HistoryProperty.Folder, to = foldersOf(result.restored))),
        numbers = HistoryNumbers(duplicate = Option.when(result.duplicates.nonEmpty)(result.duplicates.size))
      ))

  def isUndone(entryId: String): Boolean = txManager.asReadOnly(dao.undosOf(Set(entryId)).nonEmpty)

  def entryOfUndo(entryId: Option[String], undone: Undone): Option[LibraryHistoryEntry] =
    Option.when(undone.isUndone) {
      val undoes = entryId.map(id => txManager.asReadOnly(dao.getById(id)))
      LibraryHistoryEntry(
        action = HistoryAction.ChangeUndone,
        assets = Option.unless(undoes.exists(_.assets.isEmpty))(undone.back),
        detail = HistoryDetail(
          names = undoes.fold(Nil)(_.detail.names),
          numbers = HistoryNumbers(left = Option.when(undone.left > 0)(undone.left))),
        undoesId = entryId
      )
    }

  def entryNaming(action: HistoryAction, names: String*): LibraryHistoryEntry =
    LibraryHistoryEntry(action = action, detail = HistoryDetail(names = names.toList))

  def entryOfRename(action: HistoryAction, from: String, to: String): Option[LibraryHistoryEntry] =
    Option.when(from != to)(entryNaming(action, from, to))

  def entryChanging(action: HistoryAction, names: List[String], changes: List[HistoryChange]): LibraryHistoryEntry =
    LibraryHistoryEntry(action = action, detail = HistoryDetail(names, changes))

  def entryBetween(
      action: HistoryAction,
      former: Map[HistoryProperty, List[String]],
      now: Map[HistoryProperty, List[String]]): Option[LibraryHistoryEntry] =
    val names = List(former, now).flatMap(_.getOrElse(HistoryProperty.Name, Nil)).distinct
    val isRenamed = names.size > 1
    val changes = HistoryChange.between(former, now).filter(change => isRenamed || change.property != HistoryProperty.Name)
    Option.when(changes.nonEmpty)(entryChanging(action, names, changes))

  def entryFor(
      action: HistoryAction,
      assetIds: Set[String],
      names: List[String] = Nil,
      changes: List[HistoryChange] = Nil,
      numbers: HistoryNumbers = HistoryNumbers()): LibraryHistoryEntry =
    val listed = txManager.asReadOnly(assetDao.getByIds(assetIds.take(HistoryDetail.MAX_FILES)))
    val files = listed.map(_.fileName).sortBy(SortKey.of)
    LibraryHistoryEntry(action = action, assets = Some(assetIds.size), detail = HistoryDetail(names, changes, numbers, files))

  private def described(change: LibraryChange): LibraryHistoryEntry = change match
    case LibraryChange.Recycle(assetIds, _) =>
      entryFor(HistoryAction.AssetsTrashed, assetIds, changes = formerFolders(assetIds))
    case move: LibraryChange.Move if move.from.isEmpty =>
      entryNaming(HistoryAction.FolderAdded, folderService.pathsOf(Set(move.destinationId))(move.destinationId))
    case move: LibraryChange.Move =>
      val pathOf = folderService.pathsOf(move.from.keySet.map(_.folderId) + move.destinationId)
      val destination = pathOf(move.destinationId)
      val from = counted(move.from.toList.map((origin, assetIds) => pathOf.get(origin.folderId) -> assetIds.size))
      entryFor(
        HistoryAction.AssetsMoved,
        move.from.values.flatten.toSet,
        List(destination),
        List(HistoryChange(HistoryProperty.Folder, from = from, to = HistoryValues.of(destination)))
      )
    case sort: LibraryChange.Sort => entryFor(HistoryAction.AssetsSorted, sort.from.values.flatten.toSet)
    case LibraryChange.ShiftDate(minutes, former) =>
      val earliest = former.values.flatMap(_.values).min(using Ordering.fromLessThan(_.isBefore(_)))
      val dates = HistoryChange(
        HistoryProperty.CreatedDate,
        from = HistoryValues.of(earliest.toString),
        to = HistoryValues.of(earliest.plusMinutes(minutes).toString))
      entryFor(
        HistoryAction.DatesShifted,
        former.values.flatMap(_.keys).toSet,
        changes = List(dates),
        numbers = HistoryNumbers(minutes = Some(minutes)))
    case LibraryChange.SetDate(taken, former) =>
      val date = if taken.source.hasTime then taken.at else taken.at.toLocalDate
      entryFor(
        HistoryAction.DatesSet,
        former.keySet,
        changes = List(HistoryChange(HistoryProperty.DateTaken, to = HistoryValues.of(date.toString))))
    case LibraryChange.EditFields(edited) =>
      val byField = edited.groupBy(_.fieldId)
      val changes =
        for field <- customFieldDao.getAll; ofField <- byField.get(field.persistedId)
        yield HistoryChange(HistoryProperty.Field, Some(field.name), valuesIn(ofField, _.before), valuesIn(ofField, _.after))
      entryFor(HistoryAction.FieldsEdited, edited.flatMap(_.assetIds).toSet, changes.flatMap(_.name), changes)
    case LibraryChange.AddToAlbum(album, assetIds, _) if assetIds.isEmpty => entryNaming(HistoryAction.AlbumAdded, album.name)
    case LibraryChange.AddToAlbum(album, assetIds, _) => entryFor(HistoryAction.AddedToAlbum, assetIds, List(album.name))
    case LibraryChange.RemoveFromAlbum(album, assetIds) => entryFor(HistoryAction.RemovedFromAlbum, assetIds, List(album.name))
    case LibraryChange.DeleteAlbum(album, assetIds) => entryFor(HistoryAction.AlbumDeleted, assetIds, List(album.name))
    case LibraryChange.SetLocation(location, assetIds, _, _, _) if assetIds.isEmpty =>
      entryNaming(HistoryAction.LocationAdded, location.name)
    case LibraryChange.SetLocation(location, assetIds, former, _, _) =>
      val ofNone = assetIds.size - former.values.map(_.size).sum
      val from = former.map((location, assetIds) => Option(location.name) -> assetIds.size) ++
        Option.when(ofNone > 0)(None -> ofNone)
      entryFor(
        HistoryAction.LocationSet,
        assetIds,
        List(location.name),
        List(HistoryChange(HistoryProperty.Location, from = HistoryValues.counted(from), to = HistoryValues.of(location.name)))
      )
    case LibraryChange.ClearLocation(former) =>
      val from = HistoryValues.counted(former.map((location, assetIds) => Option(location.name) -> assetIds.size))
      entryFor(
        HistoryAction.LocationCleared,
        former.values.flatten.toSet,
        changes = List(HistoryChange(HistoryProperty.Location, from = from)))
    case LibraryChange.RemoveFromLocation(location, assetIds) =>
      entryFor(HistoryAction.RemovedFromLocation, assetIds, List(location.name))
    case LibraryChange.DeleteLocation(location, assetIds) =>
      entryFor(HistoryAction.LocationDeleted, assetIds, List(location.name))
    case LibraryChange.DeleteCategory(category, _) => entryNaming(HistoryAction.CategoryDeleted, category.name)
    case LibraryChange.RemoveFromStack(assetId, _, _) => entryFor(HistoryAction.RemovedFromStack, Set(assetId))
    case LibraryChange.MoveFolder(folder, destinationId, _) =>
      val pathOf = folderService.pathsOf(Set(folder.parentId, folder.persistedId, destinationId))
      val from =
        if folderService.isRootFolder(folder.parentId) then folder.name
        else pathOf(folder.parentId) + NamedPath.SEPARATOR + folder.name
      val to = pathOf(folder.persistedId)
      entryChanging(
        HistoryAction.FolderMoved,
        List(from, pathOf(destinationId)),
        List(HistoryChange(HistoryProperty.Folder, from = HistoryValues.of(from), to = HistoryValues.of(to)))
      )
    case LibraryChange.DeleteFolder(folder, _, LibraryChange.Recycle(assetIds, _)) =>
      val path = folderService.pathsOf(Set(folder.persistedId))(folder.persistedId)
      entryFor(HistoryAction.FolderDeleted, assetIds, List(path), formerFolders(assetIds))
    case LibraryChange.Curate(restoration, keptIds) =>
      val trashed = restoration.assetIds
      entryFor(
        HistoryAction.AssetsCurated,
        keptIds ++ trashed,
        numbers = HistoryNumbers(kept = Some(keptIds.size), trashed = Some(trashed.size)))
    case LibraryChange.AcceptDuplicates(merge) =>
      val (kept, trashed) = (merge.keptIds, merge.recycle.assetIds)
      entryFor(
        HistoryAction.DuplicatesAccepted,
        kept ++ trashed,
        numbers = HistoryNumbers(kept = Some(kept.size), trashed = Some(trashed.size), sets = Some(kept.size)))
    case LibraryChange.DismissDuplicates(sets, versionOf) =>
      entryFor(HistoryAction.DuplicatesDismissed, versionOf.keySet, numbers = HistoryNumbers(sets = Some(sets.size)))

  private def formerFolders(assetIds: Set[String]): List[HistoryChange] =
    Option.when(assetIds.nonEmpty)(HistoryChange(HistoryProperty.Folder, from = foldersOf(assetIds))).toList

  private def foldersOf(assetIds: Set[String]): HistoryValues =
    val byFolder = assetDao.countByFolder(assetIds)
    val pathOf = folderService.pathsOf(byFolder.keySet.flatten)
    counted(byFolder.toList.map((folderId, assets) => folderId.flatMap(pathOf.get) -> assets))

  private def valuesIn(edited: List[FieldValuesChange], held: FieldValuesChange => Set[HeldValue]): HistoryValues =
    counted(edited.flatMap {
      one =>
        val texts = held(one).map(value => Option(value.value.shown))
        (if texts.isEmpty then Set(None) else texts).map(_ -> one.assetIds.size)
    })

  private def counted(assetsOf: List[(Option[String], Int)]): HistoryValues =
    HistoryValues.counted(assetsOf.groupMapReduce(_._1)(_._2)(_ + _))

  def prune(): Unit =
    repositoryService.pruneHistoryOrLog("Library history", settings.server.libraryHistoryDays) {
      before => txManager.withTransaction(dao.prune(before))
    }

  private def write(entry: LibraryHistoryEntry): LibraryHistoryEntry =
    dao.add(entry.copy(detail = entry.detail.copy(files = entry.detail.files.take(HistoryDetail.MAX_FILES))))
