package altitude.core.service

import scala.collection.mutable

import altitude.core.{ Const => C }
import altitude.core.Altitude
import altitude.core.Api
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.FolderNamesRefusedException
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.ParentFolderRefusedException
import altitude.core.ValidationException
import altitude.core.Validators
import altitude.core.dao.FolderDao
import altitude.core.models.CountedAssets
import altitude.core.models.ExternalFolder
import altitude.core.models.Folder
import altitude.core.models.HistoryAction
import altitude.core.models.LibraryChange
import altitude.core.models.LibraryChange.AddedFolder
import altitude.core.models.NamedPath
import altitude.core.util.NameKey
import altitude.core.util.NumberedNames
import altitude.core.util.Query
import altitude.core.util.SortKey
import altitude.core.util.Util

object FolderService:
  val TOP_LEVEL = "Top level"

  private[service] def mirroredNames(directories: Seq[String]): List[String] =
    directories.map(Util.withControlCharactersReplaced).toList

class FolderService(val app: Altitude) extends BaseService[Folder]:

  override protected val dao: FolderDao = app.DAO.folder

  private def history: LibraryHistoryService = app.service.libraryHistory

  def add(name: String, parentId: Option[String] = None, fromTriage: Boolean = false): Folder =
    addOrAdopt(name, parentId, fromTriage).row

  def addOrAdopt(name: String, parentId: Option[String] = None, fromTriage: Boolean = false): Added[Folder] =
    recordingAdd(parentId, fromTriage) {
      parent => List(decidedInTurn(named(name, parent.persistedId, isTriaged = fromTriage)))
    }.head

  def addAll(names: List[String], parentId: Option[String] = None, fromTriage: Boolean = false): List[Added[Folder]] =
    recordingAdd(parentId, fromTriage)(allDecided(names, _, fromTriage)(decidedInTurn))

  private def recordingAdd(parentId: Option[String], fromTriage: Boolean)(decide: Folder => List[Adding]): List[Added[Folder]] =
    history.recording[List[Added[Folder]]] {
      added =>
        val folderIds = added.map(_.row.persistedId)
        val pathOf = pathsOf(folderIds.toSet)
        Option.when(added.nonEmpty)(history.entryNaming(HistoryAction.FolderAdded, folderIds.map(pathOf)*))
    } {
      dao.lockTree()
      val parent = parentOfAdd(parentId)
      carriedOut(decide(parent), parent, fromTriage)
    }

  def requireAddable(names: List[String], parentId: Option[String] = None, fromTriage: Boolean = false): Unit =
    txManager.asReadOnly {
      allDecided(names, parentOfAdd(parentId), fromTriage)(decided): Unit
    }

  private enum Adding:
    case New(wanted: Folder, aside: Option[Folder] = None)
    case Restore(recycled: Folder, name: String)
    case Adopt(triaged: Folder)

  private def parentOfAdd(parentId: Option[String]): Folder =
    try requireManaged(requireLive(getById(parentId.getOrElse(contextRepo.rootFolderId)), C.Msg.Err.PARENT_FOLDER_IN_TRASH))
    catch case refused: IllegalOperationException => throw ParentFolderRefusedException(refused.msg)

  private def decided(wanted: Folder): Adding =
    dao.getChild(wanted.parentId, wanted.nameKey) match
      case None => Adding.New(wanted)
      case Some(holder) if holder.isRecycled && holder.isExternal => Adding.New(wanted, aside = Some(holder))
      case Some(holder) if holder.isRecycled => Adding.Restore(holder, wanted.name)
      case Some(holder) if holder.isTriaged && !wanted.isTriaged => Adding.Adopt(holder)
      case Some(holder) => throw nameTaken(holder)

  private def decidedInTurn(wanted: Folder): Adding =
    dao.lockName(wanted.parentId, wanted.nameKey)
    decided(wanted)

  private def allDecided(names: List[String], parent: Folder, fromTriage: Boolean)(decide: Folder => Adding): List[Adding] =
    val keys = mutable.Set[String]()
    val (refusals, addings) = names.zipWithIndex.partitionMap {
      (name, place) =>
        try
          val wanted = named(name, parent.persistedId, isTriaged = fromTriage)
          if !keys.add(wanted.nameKey) then throw DuplicateException(Some(C.Msg.Err.FOLDER_NAME_REPEATED))
          Right(decide(wanted))
        catch case refusal: (ValidationException | DuplicateException) => Left(place -> refusal)
    }
    if refusals.nonEmpty then throw FolderNamesRefusedException(refusals.toMap)
    addings

  private def carriedOut(addings: List[Adding], parent: Folder, fromTriage: Boolean): List[Added[Folder]] =
    val above = if fromTriage || addings.isEmpty then Set.empty else intoBrowse(parent)
    if fromTriage then app.service.triage.endTriageIfOffAfterCommit()

    addings.map {
      case Adding.New(wanted, aside) =>
        aside.foreach(moveAside)
        Added(add(wanted), intoBrowse = above)
      case Adding.Restore(recycled, name) =>
        logger.info(
          s"Restoring recycled folder [${recycled.persistedId}] \"${recycled.name}\", which a folder of its name replaces")
        val restored = restore(recycled, name)
        if fromTriage then Added(restored, inTrash = Some(recycled))
        else Added(restored.copy(isTriaged = false), inTrash = Some(recycled), intoBrowse = above ++ intoBrowse(restored))
      case Adding.Adopt(triaged) =>
        logger.info(
          s"Adopting Triaged folder [${triaged.persistedId}] \"${triaged.name}\": a folder of its name was added in Browse")
        Added(triaged.copy(isTriaged = false), adopted = true, intoBrowse = above ++ intoBrowse(triaged))
    }

  def undoAdd(added: AddedFolder): Boolean =
    txManager.withTransaction {
      val isAsAdded = dao.getByIds(Set(added.id)).exists {
        folder => !folder.isRecycled && folder.parentId == added.parentId && folder.name == added.name
      }
      val isGone = isAsAdded && dao.isUnused(added.id)
      if isGone then
        val name = added.nameInTrash.getOrElse(added.name)
        updateById(added.id, Map(FieldConst.Folder.IS_RECYCLED -> true, FieldConst.Folder.NAME -> name)): Unit
        logger.info(s"Folder [${added.id}] \"${added.name}\" is in the Trash: the change that added it was undone")
      else logger.debug(s"Folder [${added.id}] \"${added.name}\" stays, though the change that added it was undone")
      isGone
    }

  def enterBrowse(folderIds: Set[String]): Set[String] =
    if folderIds.isEmpty then return Set.empty

    txManager.withTransaction {
      val entered = dao.clearTriaged(folderIds)
      if entered.nonEmpty then logger.info(s"${entered.size} Triaged folder(s) entered Browse")
      entered
    }

  def returnToTriage(folderIds: Set[String]): Set[String] =
    if folderIds.isEmpty || !app.service.triage.hasTriage then return Set.empty

    txManager.withTransaction {
      app.service.triage.endTriageIfOffAfterCommit()
      val returned = dao.setTriaged(folderIds)
      logger.info(s"${returned.size} folder(s) are Triaged folders again; ${folderIds.size - returned.size} stay in Browse")
      returned
    }

  def allEnterBrowse(): Unit =
    txManager.withTransaction {
      val entered = dao.clearAllTriaged()
      if entered > 0 then logger.info(s"All $entered Triaged folder(s) entered Browse")
    }

  private def intoBrowse(folder: Folder): Set[String] =
    if folder.isTriaged then enterBrowse(Set(folder.persistedId)) else Set.empty

  private def nameTaken(holder: Folder): DuplicateException =
    DuplicateException(
      if holder.isExternal then Some(C.Msg.Err.FOLDER_NAME_EXTERNAL)
      else Option.when(holder.isTriaged)(C.Msg.Err.FOLDER_NAME_TRIAGED))

  private def requireFree(parentId: String, nameKey: String, takerId: Option[String]): Unit =
    dao
      .getChild(parentId, nameKey)
      .filter(holder => !holder.isRecycled && !takerId.contains(holder.persistedId))
      .foreach(holder => throw nameTaken(holder))

  private def claimName(parentId: String, nameKey: String, takerId: String): Unit =
    dao.lockName(parentId, nameKey)
    takeName(parentId, nameKey, takerId)
    requireFree(parentId, nameKey, Some(takerId))

  def ensurePath(parentId: String, names: Seq[String], externalFolderId: Option[String] = None): Folder =
    txManager.withTransaction {
      val start = getById(parentId)
      externalFolderId match
        case None => requireManaged(start): Unit
        case Some(id) if start.externalFolderId.contains(id) =>
        case Some(id) => throw IllegalOperationException(s"Folder [$parentId] is not in External folder [$id]")

      val path = names.scanLeft(start)(ensureChild(_, _, externalFolderId))
      val folder = path.last
      if path.exists(_.isTriaged) then
        enterBrowse(Set(folder.persistedId)): Unit
        folder.copy(isTriaged = false)
      else folder
    }

  def externalName(name: String, topId: Option[String] = None): String =
    txManager.withTransaction {
      dao.lockTree()
      val wanted = named(name, contextRepo.rootFolderId)
      dao.lockName(wanted.parentId, wanted.nameKey)
      requireFree(wanted.parentId, wanted.nameKey, topId)
      wanted.name
    }

  def addExternal(externalFolder: ExternalFolder, name: String): Folder =
    txManager.withTransaction {
      dao.lockTree()
      val wanted = named(name, contextRepo.rootFolderId)
        .copy(id = Some(externalFolder.folderId), externalFolderId = Some(externalFolder.persistedId))
      claimName(wanted.parentId, wanted.nameKey, externalFolder.folderId)
      add(wanted)
    }

  def renameExternal(externalFolder: ExternalFolder, newName: String): Folder = renamed(externalFolder.folderId, newName)

  def respell(mirror: Folder, name: String): Unit =
    val respelled = mirror.copy(name = name)
    require(respelled.nameKey == mirror.nameKey, s"[$name] is another name than [${mirror.name}]")
    logger.debug(s"Folder [${mirror.persistedId}] \"${mirror.name}\" is spelled \"$name\" now, as its directory is")
    updateById(mirror.persistedId, Map(FieldConst.Folder.NAME -> name)): Unit

  def recycleEmptied(externalFolderId: String): Unit =
    txManager.withTransaction {
      val recycled = dao.recycleEmptied(externalFolderId)
      if recycled > 0 then logger.debug(s"$recycled folder(s) of External folder [$externalFolderId] hold no asset any more")
    }

  def recycleExternal(externalFolderId: String): Unit =
    txManager.withTransaction {
      dao.updateByQuery(
        new Query().add(FieldConst.Folder.EXTERNAL_FOLDER_ID -> externalFolderId, FieldConst.Folder.IS_RECYCLED -> false),
        Map(FieldConst.Folder.IS_RECYCLED -> true)
      ): Unit
    }

  def restoreExternal(externalFolder: ExternalFolder): Folder =
    txManager.withTransaction {
      val top = getById(externalFolder.folderId)
      claimName(top.parentId, top.nameKey, top.persistedId)
      val restored = restore(top, top.name)
      val below = dao.restoreExternal(externalFolder.persistedId)
      logger.debug(s"Restored the top folder of External folder [${externalFolder.persistedId}] and $below folder(s) below it")
      restored
    }

  def deleteExternal(externalFolderId: String): Unit =
    txManager.withTransaction {
      val folders = dao.query(new Query().add(FieldConst.Folder.EXTERNAL_FOLDER_ID -> externalFolderId)).records
      deleteForGood(folders.map(_.persistedId).toSet): Unit
    }

  def lockTree(): Unit =
    txManager.withTransaction {
      dao.lockTree()
    }

  private def ensureChild(parent: Folder, name: String, externalFolderId: Option[String]): Folder =
    val wanted = named(name, parent.persistedId).copy(externalFolderId = externalFolderId)

    dao.lockName(parent.persistedId, wanted.nameKey)
    dao.getChild(parent.persistedId, wanted.nameKey) match
      case Some(existing) if existing.externalFolderId != externalFolderId =>
        if !existing.isRecycled then throw nameTaken(existing)
        moveAside(existing)
        add(wanted)
      case Some(existing) =>
        if existing.isRecycled then
          logger.info(s"Restoring recycled folder [${existing.persistedId}] \"${existing.name}\", which an import sorts into")
          restore(existing, existing.name)
        else existing
      case None => add(wanted)

  private def restore(folder: Folder, name: String): Folder =
    val restored = folder.copy(name = name, isRecycled = false)
    val data = Map(
      FieldConst.Folder.IS_RECYCLED -> false,
      FieldConst.Folder.NAME -> restored.name,
      FieldConst.Folder.NAME_KEY -> restored.nameKey)
    dao.updateById(folder.persistedId, data): Unit
    restored

  def restoreRecycled(folder: Folder): Folder =
    if !folder.isRecycled then return folder

    txManager.withTransaction {
      dao.lockName(folder.parentId, folder.nameKey)
      val current = getById(folder.persistedId)
      if !current.isRecycled then current
      else
        val name = nameAmongSiblings(current)
        logger.debug(s"Restoring recycled folder [${current.persistedId}] as [$name]")
        restore(current, name)
    }

  def restorePaths(folderIds: List[String]): Boolean =
    txManager.withTransaction {
      val paths = dao.getPaths(folderIds.toSet)
      val recycled =
        folderIds.flatMap(paths.getOrElse(_, Nil)).distinctBy(_.persistedId).map(requireManaged).filter(_.isRecycled)
      recycled.foreach(restoreRecycled(_): Unit)
      recycled.nonEmpty
    }

  private def nameAmongSiblings(folder: Folder): String =
    dao.getChild(folder.parentId, folder.nameKey) match
      case Some(holder) if holder.persistedId != folder.persistedId && !holder.isRecycled => freeNumberedName(folder)
      case _ =>
        takeName(folder.parentId, folder.nameKey, folder.persistedId)
        folder.name

  private def takeName(parentId: String, nameKey: String, takerId: String): Unit =
    dao.getChild(parentId, nameKey).filter(holder => holder.isRecycled && holder.persistedId != takerId).foreach(moveAside)

  private def moveAside(recycled: Folder): Unit =
    logger.info(s"Moving recycled folder [${recycled.persistedId}] \"${recycled.name}\" aside: another folder takes its name")
    dao.updateById(recycled.persistedId, Map(FieldConst.Folder.NAME_KEY -> s"Recycled ${recycled.persistedId}")): Unit

  private def freeNumberedName(folder: Folder): String =
    NumberedNames
      .of(folder.name)(validName)
      .find {
        candidate =>
          val key = NameKey.of(candidate)
          dao.lockName(folder.parentId, key)
          dao.getChild(folder.parentId, key).forall(_.persistedId == folder.persistedId)
      }
      .get

  def requireLive(folder: Folder, refusal: String): Folder =
    if folder.isRecycled then throw IllegalOperationException(refusal)
    folder

  def requireManaged(folder: Folder): Folder =
    if folder.isExternal then throw IllegalOperationException(C.Msg.Err.EXTERNAL_FOLDER_READ_ONLY)
    folder

  def requireDestination(folderId: String): Folder =
    requireManaged(requireLive(getById(folderId), C.Msg.Err.DESTINATION_IN_TRASH))

  def isNameOfExternal(parentId: String, name: String): Boolean =
    txManager.asReadOnly {
      dao.getChild(parentId, NameKey.of(name.trim)).exists(holder => holder.isExternal && !holder.isRecycled)
    }

  private def named(name: String, parentId: String, isTriaged: Boolean = false): Folder =
    Folder(name = validName(name.trim), parentId = parentId, isTriaged = isTriaged)

  private def validName(name: String): String =
    Validators.validName(name, Api.Field.Folder.NAME, Api.Constraints.MAX_FOLDER_NAME_LENGTH)

  override def add(folder: Folder): Folder =
    txManager.withTransaction {
      logger.debug(s"Adding folder [${folder.name}] under [${folder.parentId}]")
      super.add(folder)
    }

  def getAll: List[Folder] =
    txManager.asReadOnly {
      dao.query(new Query()).records
    }

  def getTree(showTriaged: Boolean = false): Folder =
    treeOf(folder => showTriaged || !folder.isTriaged, showTriaged)

  def getDestinationTree(showTriaged: Boolean): Folder =
    treeOf(folder => !folder.isExternal && (showTriaged || !folder.isTriaged), showTriaged)

  private def treeOf(isListed: Folder => Boolean, showTriaged: Boolean): Folder =
    txManager.asReadOnly {
      val folders = getAll.filterNot(_.isRecycled)

      val rootFolder = folders
        .find(_.persistedId == contextRepo.rootFolderId)
        .getOrElse(throw NotFoundException(s"Root folder ${contextRepo.rootFolderId} not found"))

      val childrenByParentId = folders.filter(f => f.persistedId != f.parentId).groupBy(_.parentId)

      val directCounts = app.service.search.countByFolder(CountedAssets.inBrowse(showTriaged))

      assembleTree(rootFolder, childrenByParentId, directCounts, isListed)
    }

  private def assembleTree(
      folder: Folder,
      childrenByParentId: Map[String, List[Folder]],
      directCounts: Map[String, Int],
      isListed: Folder => Boolean): Folder =
    val children =
      childrenByParentId.getOrElse(folder.persistedId, Nil).map(assembleTree(_, childrenByParentId, directCounts, isListed))
    val listed = children.filter(isListed).sortBy(child => (SortKey.of(child.name), child.persistedId))

    folder.copy(
      children = listed,
      numOfChildren = listed.length,
      numOfAssets = directCounts.getOrElse(folder.persistedId, 0) + children.map(_.numOfAssets).sum
    )

  def isRootFolder(id: String): Boolean =
    id == contextRepo.rootFolderId

  def getChildrenRecursive(rootId: String): List[Folder] =
    txManager.asReadOnly {
      dao.getChildrenRecursive(rootId)
    }

  def getAncestors(folderId: String): List[Folder] =
    txManager.asReadOnly {
      dao.getAncestors(folderId)
    }

  def getPath(folderId: String): List[Folder] =
    txManager.asReadOnly {
      dao.getPath(folderId)
    }

  def getPaths(folderIds: Set[String]): Map[String, List[Folder]] =
    txManager.asReadOnly {
      dao.getPaths(folderIds)
    }

  def pathsOf(folderIds: Set[String], separator: String = NamedPath.SEPARATOR): Map[String, String] =
    getPaths(folderIds).map {
      (folderId, path) =>
        folderId -> (if isRootFolder(folderId) then FolderService.TOP_LEVEL else path.map(_.name).mkString(separator))
    }

  override def deleteById(id: String): Int =
    throw NotImplementedError("Deleting a folder is handled by the library service")

  override def deleteByQuery(query: Query): Int =
    throw NotImplementedError("Cannot delete folders by query")

  def deleteSpent(): Int =
    val deleted = txManager.withTransaction {
      dao.lockTree()
      deleteForGood(dao.getSpent())
    }

    if deleted > 0 then logger.info(s"Deleted $deleted spent folders. Repo: ${contextRepo.name}")
    else logger.debug(s"No spent folder to delete. Repo: ${contextRepo.name}")
    deleted

  def deleteSpentFolders(): Unit =
    app.service.repository.forEachRepositoryOrLog("Deleting the spent folders")(_ => deleteSpent(): Unit)

  private def deleteForGood(folderIds: Set[String]): Int =
    if folderIds.isEmpty then 0
    else
      app.service.imports.releaseDestinations(folderIds)
      dao.deleteByQuery(Query.withIds(folderIds))

  def move(folderBeingMovedId: String, destFolderId: String): LibraryChange.MoveFolder =
    if isRootFolder(folderBeingMovedId) then throw IllegalOperationException("Cannot move the root folder")

    logger.debug(s"Moving folder $folderBeingMovedId to $destFolderId")

    if folderBeingMovedId == destFolderId then
      throw IllegalOperationException(s"Cannot move a folder into itself. ID: $folderBeingMovedId")

    history.recordingChange {
      dao.lockTree()

      val destFolder: Folder =
        try getById(destFolderId)
        catch case _: NotFoundException => throw ValidationException(s"Destination folder ID $destFolderId does not exist")
      requireManaged(requireLive(destFolder, "Cannot move a folder into a folder in the Trash"))

      val folderBeingMoved: Folder =
        requireManaged(requireLive(getById(folderBeingMovedId), "Cannot move a folder in the Trash"))

      if getAncestors(destFolderId).map(_.persistedId).contains(folderBeingMovedId) then
        throw IllegalOperationException("Choose a destination outside this folder.")

      claimName(destFolderId, folderBeingMoved.nameKey, folderBeingMovedId)

      LibraryChange.MoveFolder(folderBeingMoved, destFolderId, intoBrowse = putInto(folderBeingMoved, destFolder))
    }

  private def putInto(folder: Folder, parent: Folder): Set[String] =
    val data = Map(
      FieldConst.Folder.PARENT_ID -> parent.persistedId,
      FieldConst.Folder.NAME -> folder.name,
      FieldConst.Folder.NAME_KEY -> folder.nameKey)
    updateById(folder.persistedId, data): Unit
    if folder.isTriaged then Set.empty else intoBrowse(parent)

  def undoMove(move: LibraryChange.MoveFolder): Boolean =
    txManager.withTransaction {
      dao.lockTree()
      val folderId = move.folder.persistedId
      val pathBack = dao.getPath(move.folder.parentId)
      val hasWayBack = pathBack.nonEmpty && !pathBack.exists(_.persistedId == folderId)
      val goingBack = dao
        .getByIds(Set(folderId))
        .find(folder => hasWayBack && !folder.isRecycled && folder.parentId == move.destinationId)

      goingBack.foreach {
        folder =>
          val parent = pathBack.map(restoreRecycled).last
          val back = folder.copy(parentId = parent.persistedId)
          dao.lockName(back.parentId, back.nameKey)
          putInto(back.copy(name = nameAmongSiblings(back)), parent): Unit
      }
      logger.debug(s"Undo of a folder move: folder [$folderId] ${if goingBack.isEmpty then "left where it is" else "put back"}")
      val returned = returnToTriage(move.intoBrowse)
      goingBack.isDefined || returned.nonEmpty
    }

  def rename(folderId: String, newName: String): Folder =
    history.recordingWith[Folder, (String, String)] {
      case (_, (from, to)) => history.entryOfRename(HistoryAction.FolderRenamed, from, to)
    } {
      dao.lockTree()
      requireManaged(getById(folderId)): Unit
      def path = pathsOf(Set(folderId))(folderId)
      val former = path
      (renamed(folderId, newName), (former, path))
    }

  private def renamed(folderId: String, newName: String): Folder =
    if isRootFolder(folderId) then throw IllegalOperationException("Cannot rename the root folder")

    txManager.withTransaction {
      dao.lockTree()
      val folder: Folder = requireLive(getById(folderId), "Cannot rename a folder in the Trash")
      logger.debug(s"Renaming folder [${folder.name}] to [$newName]")

      val folderForUpdate: Folder = folder.copy(name = validName(newName))

      claimName(folder.parentId, folderForUpdate.nameKey, folderId)

      val data = Map(FieldConst.Folder.NAME -> folderForUpdate.name, FieldConst.Folder.NAME_KEY -> folderForUpdate.nameKey)

      updateById(folderId, data)
      folderForUpdate
    }
