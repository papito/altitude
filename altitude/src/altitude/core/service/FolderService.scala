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
import altitude.core.models.LibraryChange
import altitude.core.models.LibraryChange.AddedFolder
import altitude.core.util.NameKey
import altitude.core.util.NumberedNames
import altitude.core.util.Query
import altitude.core.util.SortKey
import altitude.core.util.Util

object FolderService:
  /** The names that folders have for directories of these names */
  private[service] def mirroredNames(directories: Seq[String]): List[String] =
    directories.map(Util.withControlCharactersReplaced).toList

class FolderService(val app: Altitude) extends BaseService[Folder]:

  override protected val dao: FolderDao = app.DAO.folder

  /** [[addOrAdopt]], for a caller that only needs the folder */
  def add(name: String, parentId: Option[String] = None, fromTriage: Boolean = false): Folder =
    addOrAdopt(name, parentId, fromTriage).row

  /**
   * Adds the folder under `parentId`, or under the repository root: a Triaged folder when the add is made in Triage
   * (`fromTriage`), a folder of Browse otherwise. What a folder of the name there does to the add:
   *
   *   - A recycled one is restored instead, alone and under the name as given, as [[ensurePath]] restores one, so a deleted
   *     folder never keeps its name from a new one. It keeps the triaged flag it had when the add is made in Triage; an add in
   *     Browse takes it into Browse ([[enterBrowse]]). One of an External folder is never restored, as it is none of the
   *     Library's own: it moves aside, and the add makes a new folder ([[moveAside]]).
   *   - A live Triaged folder is adopted by an add in Browse, which may not list it: it enters Browse under its own name, with
   *     every folder above it, nothing is added, and the answer says so (`adopted`).
   *   - Any other live one is a duplicate, as a Triaged folder is for an add in Triage, which lists it, and an External folder
   *     for any add ([[nameTaken]]).
   *
   * [[parentOfAdd]] decides whether a folder can be added there and [[decided]] what becomes of its name, for this and for
   * [[addAll]]. An add in Browse under a Triaged folder takes that folder, and every folder above it, into Browse.
   *
   * It takes the tree's turn first ([[lockTree]]), so a delete of the parent at the same time either has recycled it by the read
   * or recycles the new folder with it, and what the add reads is still so when it writes: an import creating the folder at the
   * same time has committed it, and the add is refused as a duplicate instead of failing the import's file.
   */
  def addOrAdopt(name: String, parentId: Option[String] = None, fromTriage: Boolean = false): Added[Folder] =
    txManager.withTransaction {
      dao.lockTree()
      val parent = parentOfAdd(parentId)
      carriedOut(List(decidedInTurn(named(name, parent.persistedId, isTriaged = fromTriage))), parent, fromTriage).head
    }

  /**
   * Adds a folder of each name under the one parent, all of them or none, each as [[addOrAdopt]] adds one, and answers them in
   * the order of the names. Every name is checked before anything is written, so that a refusal (`FolderNamesRefusedException`)
   * says of every refused name why it is, and leaves the deleted and the Triaged folders that the others would have restored or
   * adopted as they are. A name that an earlier one has by its Name key is refused; the earlier one is not, for that.
   */
  def addAll(names: List[String], parentId: Option[String] = None, fromTriage: Boolean = false): List[Added[Folder]] =
    txManager.withTransaction {
      dao.lockTree()
      val parent = parentOfAdd(parentId)
      carriedOut(allDecided(names, parent, fromTriage)(decidedInTurn), parent, fromTriage)
    }

  /**
   * Refuses what [[addAll]] would refuse now, in the same way, and adds nothing: for a form that is refused already. With no name
   * it refuses the parent alone. It is a read, which takes no turn and waits for no writer, so it promises nothing of an add made
   * after it: that one decides for itself.
   */
  def requireAddable(names: List[String], parentId: Option[String] = None, fromTriage: Boolean = false): Unit =
    txManager.asReadOnly {
      allDecided(names, parentOfAdd(parentId), fromTriage)(decided): Unit
    }

  /** What an add does with a name that nothing refuses */
  private enum Adding:
    /** `aside` is the recycled folder of an External folder that has the name, which it gives up */
    case New(wanted: Folder, aside: Option[Folder] = None)
    case Restore(recycled: Folder, name: String)
    case Adopt(triaged: Folder)

  /**
   * The folder an add goes under, the repository root for none. It is the one place that refuses an add for its parent, of one
   * name ([[addOrAdopt]]) and of several ([[addAll]]) alike: one in the Trash or of an External folder
   * (`ParentFolderRefusedException`), and one that is no folder of the repository (`NotFoundException`).
   */
  private def parentOfAdd(parentId: Option[String]): Folder =
    try requireManaged(requireLive(getById(parentId.getOrElse(contextRepo.rootFolderId)), C.Msg.Err.PARENT_FOLDER_IN_TRASH))
    catch case refused: IllegalOperationException => throw ParentFolderRefusedException(refused.msg)

  /**
   * What an add does with the name of `wanted`, by the folder that holds it under the parent. It is the one place that refuses a
   * name the folder rule accepts ([[validName]]), for [[addOrAdopt]], [[addAll]] and [[requireAddable]] alike, so they never
   * disagree. It only reads, and takes no lock: an add asks through [[decidedInTurn]].
   */
  private def decided(wanted: Folder): Adding =
    dao.getChild(wanted.parentId, wanted.nameKey) match
      case None => Adding.New(wanted)
      case Some(holder) if holder.isRecycled && holder.isExternal => Adding.New(wanted, aside = Some(holder))
      case Some(holder) if holder.isRecycled => Adding.Restore(holder, wanted.name)
      case Some(holder) if holder.isTriaged && !wanted.isTriaged => Adding.Adopt(holder)
      case Some(holder) => throw nameTaken(holder)

  /**
   * [[decided]] for an add, which waits its turn on the name (`FolderDao.lockName`) before the read. The caller holds the tree's
   * turn, so the answer is still true when it is carried out ([[carriedOut]]).
   *
   * An add of several names takes several of those locks, as a restore and [[ensurePath]] do, and in any order: each taker holds
   * the tree's turn by then, which one transaction has at a time, so no two of them wait on each other's names.
   */
  private def decidedInTurn(wanted: Folder): Adding =
    dao.lockName(wanted.parentId, wanted.nameKey)
    decided(wanted)

  /**
   * What `decide` answers for each of the names in their order, or the refusal of every one that is refused ([[addAll]]): an add
   * decides with [[decidedInTurn]], a check with [[decided]]
   */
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

  /** The folders once each is added, restored or adopted as decided, in the same order */
  private def carriedOut(addings: List[Adding], parent: Folder, fromTriage: Boolean): List[Added[Folder]] =
    // Whatever an add in Browse does with a name puts a folder of Browse there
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

  /**
   * For the Undo of a change that added a folder ([[addOrAdopt]]): puts the folder in the Trash as a delete does, under its
   * former name there if the add brought it back. Answers whether it went: it stays if it was renamed or moved since, or if
   * anything uses it (`FolderDao.isUnused`). The caller holds the tree's turn ([[lockTree]]) and has put back what the change
   * moved into the folder.
   */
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

  /**
   * Takes the folders, and every folder above each, into Browse: those that are Triaged folders stop being so, and the rest are
   * left as they are. Answers the IDs of those that it wrote, which the Undo of the change can make triaged again
   * ([[returnToTriage]]). The folders above enter with them so that a folder of Browse is never under a Triaged folder.
   *
   * It is called wherever a Triaged folder would otherwise come to hold a sorted asset or a folder of Browse: a sort and a move
   * of a sorted asset (`TriageService.sortAssets`, `sortMatching`, `LibraryService.moveAssetsToFolder`, `undoMove`), an import
   * sorted on arrival ([[ensurePath]]), [[move]], [[undoMove]], [[addOrAdopt]] and [[addAll]]. The caller holds the tree's turn
   * ([[lockTree]]), as every writer of a folder does, so the folders are written by one transaction at a time. It is one
   * statement, which writes and locks no row when no folder among them or above them is triaged.
   */
  def enterBrowse(folderIds: Set[String]): Set[String] =
    if folderIds.isEmpty then return Set.empty

    txManager.withTransaction {
      val entered = dao.clearTriaged(folderIds)
      if entered.nonEmpty then logger.info(s"${entered.size} Triaged folder(s) entered Browse")
      entered
    }

  /**
   * The reverse of [[enterBrowse]], for the Undo of the change that took the folders into Browse: those that nothing else keeps
   * there are Triaged folders again (`FolderDao.setTriaged`), and it answers their IDs. The rest stay in Browse, as all do where
   * Triage is off. The caller holds the tree's turn ([[lockTree]]) and has put back what the change moved. A sort, and whatever
   * is given a folder as its destination, takes that turn too, so anything that keeps a folder in Browse has committed and is
   * read here.
   */
  def returnToTriage(folderIds: Set[String]): Set[String] =
    if folderIds.isEmpty || !app.service.triage.hasTriage then return Set.empty

    txManager.withTransaction {
      app.service.triage.endTriageIfOffAfterCommit()
      val returned = dao.setTriaged(folderIds)
      logger.info(s"${returned.size} folder(s) are Triaged folders again; ${folderIds.size - returned.size} stay in Browse")
      returned
    }

  /** [[enterBrowse]] for every Triaged folder of the Library, those in the Trash too, under the tree's turn as well */
  def allEnterBrowse(): Unit =
    txManager.withTransaction {
      val entered = dao.clearAllTriaged()
      if entered > 0 then logger.info(s"All $entered Triaged folder(s) entered Browse")
    }

  /**
   * [[enterBrowse]] of the folder and every folder above it. A folder that is not triaged is under no Triaged folder, so nothing
   * is written for it; the caller holds the tree's turn, so the folder is as it was read.
   */
  private def intoBrowse(folder: Folder): Set[String] =
    if folder.isTriaged then enterBrowse(Set(folder.persistedId)) else Set.empty

  /**
   * The refusal of a name another folder holds. When the holder is a Triaged folder the message says so, since Browse may not
   * list it, and when it is an External folder, which the tree a move's folder is chosen from does not list
   * ([[getDestinationTree]]). Otherwise the exception carries no message and its catcher words it.
   */
  private def nameTaken(holder: Folder): DuplicateException =
    DuplicateException(
      if holder.isExternal then Some(C.Msg.Err.FOLDER_NAME_EXTERNAL)
      else Option.when(holder.isTriaged)(C.Msg.Err.FOLDER_NAME_TRIAGED))

  /**
   * Refuses the name key under `parentId` for the folder `takerId`, or for a new one, when another live folder holds it
   * ([[nameTaken]]). A recycled holder keeps it from nobody: it moves aside ([[takeName]]). The caller holds the name's lock.
   */
  private def requireFree(parentId: String, nameKey: String, takerId: Option[String]): Unit =
    dao
      .getChild(parentId, nameKey)
      .filter(holder => !holder.isRecycled && !takerId.contains(holder.persistedId))
      .foreach(holder => throw nameTaken(holder))

  /**
   * Waits its turn on the name key under `parentId`, as an add does, and takes it for the folder `takerId`: from a recycled
   * holder, which moves aside ([[takeName]]), while a live one refuses it ([[requireFree]]). The caller holds the tree's turn.
   */
  private def claimName(parentId: String, nameKey: String, takerId: String): Unit =
    dao.lockName(parentId, nameKey)
    takeName(parentId, nameKey, takerId)
    requireFree(parentId, nameKey, Some(takerId))

  /**
   * The folder at the end of the path `names` under `parentId` (the parent itself for none), which an import sorts a file into.
   * Each folder is found by its name key: a live one is reused, a recycled one restored alone (as restoring an asset restores the
   * folders above it), a missing one added. Creators take turns on a name, so of two imports missing a folder the second finds
   * the first's. A refused name or an unknown parent rolls the whole path back.
   *
   * The whole path is in the External folder `externalFolderId`, or with none, of the Library's own folders. It must start at
   * such a folder (`IllegalOperationException`), and the folders it adds are such. A folder of the other kind that has a name of
   * the path is never entered or restored: a live one has the name taken ([[nameTaken]]), and a recycled one moves aside for a
   * new folder ([[moveAside]]). So no file of an upload lands in an External folder that has the name of a folder uploaded.
   *
   * The folder is in Browse when this returns, with every folder above it ([[enterBrowse]]): a Triaged folder the path starts at,
   * reuses or restores stops being one, as it comes to hold a sorted asset or a folder added here, which is a folder of Browse.
   * The caller holds the tree's turn ([[lockTree]]).
   */
  def ensurePath(parentId: String, names: Seq[String], externalFolderId: Option[String] = None): Folder =
    txManager.withTransaction {
      val start = getById(parentId)
      externalFolderId match
        case None => requireManaged(start): Unit
        case Some(id) if start.externalFolderId.contains(id) =>
        case Some(id) => throw IllegalOperationException(s"Folder [$parentId] is not in External folder [$id]")

      val path = names.scanLeft(start)(ensureChild(_, _, externalFolderId))
      val folder = path.last
      // A folder of Browse is under no Triaged folder, so with none on the path there is none above it either
      if path.exists(_.isTriaged) then
        enterBrowse(Set(folder.persistedId)): Unit
        folder.copy(isTriaged = false)
      else folder
    }

  /**
   * The name as the top folder of an External folder is given it: trimmed and held to the folder rule ([[validName]]), and a
   * duplicate while a live folder at the top level other than `topId`, the top folder being renamed, holds it ([[nameTaken]]).
   * Such a folder is never put in the place of another: it adopts no Triaged folder and restores no recycled one, which moves
   * aside once the name is written ([[addExternal]], [[renameExternal]]): a folder that came back would bring assets of the
   * Library's own into the External folder.
   *
   * It takes the tree's turn and then the name's, so what it finds is still so when the caller's transaction writes the name. The
   * caller holds no row yet (**Lock order** in `docs/concurrency.md`).
   */
  def externalName(name: String, topId: Option[String] = None): String =
    txManager.withTransaction {
      dao.lockTree()
      val wanted = named(name, contextRepo.rootFolderId)
      dao.lockName(wanted.parentId, wanted.nameKey)
      requireFree(wanted.parentId, wanted.nameKey, topId)
      wanted.name
    }

  /**
   * Adds the top folder of an External folder, whose row names it already (`ExternalFolder.folderId`): a folder of Browse under
   * the repository root, of that name ([[externalName]]), that says which External folder it is in.
   */
  def addExternal(externalFolder: ExternalFolder, name: String): Folder =
    txManager.withTransaction {
      dao.lockTree()
      val wanted = named(name, contextRepo.rootFolderId)
        .copy(id = Some(externalFolder.folderId), externalFolderId = Some(externalFolder.persistedId))
      claimName(wanted.parentId, wanted.nameKey, externalFolder.folderId)
      add(wanted)
    }

  /** Renames the top folder of an External folder, which an edit of the External folder alone does, as [[rename]] renames any */
  def renameExternal(externalFolder: ExternalFolder, newName: String): Folder = renamed(externalFolder.folderId, newName)

  /**
   * Gives a folder of an External folder the name of its directory as that is spelled now, which has the same name key: the
   * directory was renamed in case or accents alone. The caller holds the tree's turn ([[lockTree]]).
   */
  def respell(mirror: Folder, name: String): Unit =
    val respelled = mirror.copy(name = name)
    require(respelled.nameKey == mirror.nameKey, s"[$name] is another name than [${mirror.name}]")
    logger.debug(s"Folder [${mirror.persistedId}] \"${mirror.name}\" is spelled \"$name\" now, as its directory is")
    updateById(mirror.persistedId, Map(FieldConst.Folder.NAME -> name)): Unit

  /**
   * Puts the folders of an External folder in the Trash that hold no live asset any more, in them or below them, once assets of
   * it were removed or went with their files to another directory: a directory is mirrored only while it has an indexed file. The
   * next file indexed there brings the folder back ([[ensurePath]]), and the sweep of spent folders deletes one that stays empty
   * ([[deleteSpent]]). The top folder stays. The caller holds the tree's turn ([[lockTree]]), so no import is on its way into
   * one.
   */
  def recycleEmptied(externalFolderId: String): Unit =
    txManager.withTransaction {
      val recycled = dao.recycleEmptied(externalFolderId)
      if recycled > 0 then logger.debug(s"$recycled folder(s) of External folder [$externalFolderId] hold no asset any more")
    }

  /**
   * Puts every folder of an External folder that is removed in the Trash, its top folder too: no tree, list, picker or count of
   * folders has one from here on, the Trash lists none, and their names are free. Those its assets' removal emptied are there
   * already ([[recycleEmptied]]), and are not written again. They wait there for the External folder to be deleted
   * ([[deleteExternal]]) or restored ([[restoreExternal]]), and nothing in the Trash brings one back. The caller holds the tree's
   * turn ([[lockTree]]).
   */
  def recycleExternal(externalFolderId: String): Unit =
    txManager.withTransaction {
      dao.updateByQuery(
        new Query().add(FieldConst.Folder.EXTERNAL_FOLDER_ID -> externalFolderId, FieldConst.Folder.IS_RECYCLED -> false),
        Map(FieldConst.Folder.IS_RECYCLED -> true)
      ): Unit
    }

  /**
   * Brings the folders of an External folder that is restored out of the Trash, where [[recycleExternal]] put them: its top
   * folder, which takes its name back as an add takes one ([[claimName]]), and every folder that holds one of its live assets,
   * which the caller has written back by then, with each folder above it (`FolderDao.restoreExternal`). One that a scan's removal
   * emptied before stays there, as it would have. A live folder at the top level with its name refuses it ([[nameTaken]]), as
   * [[externalName]] did before, and a recycled one moves aside. The caller holds the tree's turn ([[lockTree]]).
   */
  def restoreExternal(externalFolder: ExternalFolder): Folder =
    txManager.withTransaction {
      val top = getById(externalFolder.folderId)
      claimName(top.parentId, top.nameKey, top.persistedId)
      val restored = restore(top, top.name)
      val below = dao.restoreExternal(externalFolder.persistedId)
      logger.debug(s"Restored the top folder of External folder [${externalFolder.persistedId}] and $below folder(s) below it")
      restored
    }

  /**
   * Deletes every folder of an External folder for good, its top folder too, as the External folder is deleted, whose row goes
   * next: that one refers to its top folder, which is checked at the commit. No asset is in them any more and no Import goes into
   * one (`ExternalFolderService.finishRemovals`). The caller holds the tree's turn ([[lockTree]]).
   */
  def deleteExternal(externalFolderId: String): Unit =
    txManager.withTransaction {
      val folders = dao.query(new Query().add(FieldConst.Folder.EXTERNAL_FOLDER_ID -> externalFolderId)).records
      deleteForGood(folders.map(_.persistedId).toSet): Unit
    }

  /**
   * Takes the caller's turn, until its transaction ends, among imports sorting a file into the folder tree, folder deletes,
   * restores, folder adds, moves and renames, an External folder's add, edit and removal, moves of assets into folders, sorts out
   * of Triage, the sweep of spent folders ([[deleteSpent]]), whatever is given a folder as its destination (an Import as it is
   * opened, a Watch folder added or edited), the Undo of any of these and of an add that took a Location into Browse, and every
   * operation on a whole search (`LibrarySearchService.onMatching`), a recycle, a purge or an album or Location membership change
   * among them, which take no turn for a selection. Each takes it before reading, so the second sees what the first committed: a
   * completion, an add, a move, an asset move, an Import or a Watch folder finds its destination in the Trash, a rename its
   * folder there or under its new parent, a delete recycles what the first put there, a move sees another's new parent, a sweep
   * leaves a folder a restore or an add brought back and one that was made a destination, and an operation on a whole search
   * matches what a restore brought back.
   */
  def lockTree(): Unit =
    txManager.withTransaction {
      dao.lockTree()
    }

  /**
   * The folder of the name under `parent`: the one there, restored if it was recycled, or a new one, in the External folder that
   * `parent` is in, if any. One there that is not in it, or that is in one where `parent` is in none, is refused while it is live
   * ([[nameTaken]]), and gives the name up to a new one in the Trash ([[moveAside]]).
   */
  private def ensureChild(parent: Folder, name: String, externalFolderId: Option[String]): Folder =
    val wanted = named(name, parent.persistedId).copy(externalFolderId = externalFolderId)

    // Before the read: a creator that waits here reads the folder the one before it committed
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

  /**
   * The recycled folder out of the Trash alone, its subfolders and assets left there, named `name` under the name's own key,
   * which a folder moved aside ([[takeName]]) gets back here
   */
  private def restore(folder: Folder, name: String): Folder =
    val restored = folder.copy(name = name, isRecycled = false)
    val data = Map(
      FieldConst.Folder.IS_RECYCLED -> false,
      FieldConst.Folder.NAME -> restored.name,
      FieldConst.Folder.NAME_KEY -> restored.nameKey)
    dao.updateById(folder.persistedId, data): Unit
    restored

  /**
   * Brings a recycled folder out of the Trash alone, under its own name or a numbered one ([[nameAmongSiblings]]); a live folder
   * is left as it is. It waits its turn on each name it reads, as an add does, and reads the folder again once it has the name's
   * turn, so a restore that committed meanwhile is what it sees. The caller takes the tree's turn first ([[lockTree]]), which
   * orders restores among themselves and with deletes, so their name locks never wait on each other in a cycle.
   */
  def restoreRecycled(folder: Folder): Folder =
    if !folder.isRecycled then return folder

    txManager.withTransaction {
      dao.lockName(folder.parentId, folder.nameKey)
      // A recycled folder's name changes only by coming out of the Trash, so the name locked is still its own when it is recycled
      val current = getById(folder.persistedId)
      if !current.isRecycled then current
      else
        val name = nameAmongSiblings(current)
        logger.debug(s"Restoring recycled folder [${current.persistedId}] as [$name]")
        restore(current, name)
    }

  /**
   * Brings the folders out of the Trash, each after every folder above it ([[restoreRecycled]]), for a restore of their assets
   * and for the Undo of their delete. An ID of no folder is left out, as a spent folder may have been deleted for good since.
   * They come back in the order given, which can decide which of two with the same name is numbered. If any is a folder of an
   * External folder, none comes back ([[requireManaged]]). Answers whether any folder came back. The caller holds the tree's turn
   * ([[lockTree]]).
   */
  def restorePaths(folderIds: List[String]): Boolean =
    txManager.withTransaction {
      val paths = dao.getPaths(folderIds.toSet)
      val recycled =
        folderIds.flatMap(paths.getOrElse(_, Nil)).distinctBy(_.persistedId).map(requireManaged).filter(_.isRecycled)
      recycled.foreach(restoreRecycled(_): Unit)
      recycled.nonEmpty
    }

  /**
   * The name that a folder gets when it goes back under its `parentId`: its own, which a recycled sibling gives up
   * ([[takeName]]), or, where a live sibling has it, the first free "name (2)", "name (3)" and so on. The caller holds the name's
   * lock.
   */
  private def nameAmongSiblings(folder: Folder): String =
    dao.getChild(folder.parentId, folder.nameKey) match
      case Some(holder) if holder.persistedId != folder.persistedId && !holder.isRecycled => freeNumberedName(folder)
      case _ =>
        takeName(folder.parentId, folder.nameKey, folder.persistedId)
        folder.name

  /**
   * Frees the name key under `parentId` for the folder `takerId` when a recycled sibling holds it ([[moveAside]]). The caller
   * holds the name's lock.
   */
  private def takeName(parentId: String, nameKey: String, takerId: String): Unit =
    dao.getChild(parentId, nameKey).filter(holder => holder.isRecycled && holder.persistedId != takerId).foreach(moveAside)

  /**
   * Has a recycled folder give its name up to another: it moves aside under a key of its own ID that no name folds to (folded
   * keys are lower case), keeping its name, so a deleted folder never keeps its name from a live one and is still shown by its
   * name in the Trash. A folder of an External folder gives its name up as any other does, to an add and an import too, which
   * would restore one of the Library's own. The caller holds the name's lock.
   */
  private def moveAside(recycled: Folder): Unit =
    logger.info(s"Moving recycled folder [${recycled.persistedId}] \"${recycled.name}\" aside: another folder takes its name")
    dao.updateById(recycled.persistedId, Map(FieldConst.Folder.NAME_KEY -> s"Recycled ${recycled.persistedId}")): Unit

  /**
   * The first of "name (2)", "name (3)" and so on that no other folder beside `folder` holds, live or recycled; each is locked as
   * it is read
   */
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

  /** The folder, or `IllegalOperationException` with `refusal` when it is in the Trash */
  def requireLive(folder: Folder, refusal: String): Folder =
    if folder.isRecycled then throw IllegalOperationException(refusal)
    folder

  /**
   * The folder, or `IllegalOperationException` when it is of an External folder, its top folder or one below it: those mirror a
   * directory on the server, so no write of a user changes one or puts anything into one. A write of a folder, and one that puts
   * something into a folder, asks this of each folder it names. Which External folder a folder is in is fixed as it is added, so
   * what it finds stays so.
   *
   * What an External folder does to its own folders goes around it: its top folder's add and rename ([[addExternal]],
   * [[renameExternal]]), and the folders a scan mirrors ([[ensurePath]]).
   */
  def requireManaged(folder: Folder): Folder =
    if folder.isExternal then throw IllegalOperationException(C.Msg.Err.EXTERNAL_FOLDER_READ_ONLY)
    folder

  /**
   * The folder that assets or files are to go into, refused in the Trash ([[requireLive]]) and of an External folder
   * ([[requireManaged]]). Whatever writes the folder, or an asset into it, holds the tree's turn by then ([[lockTree]]).
   */
  def requireDestination(folderId: String): Folder =
    requireManaged(requireLive(getById(folderId), C.Msg.Err.DESTINATION_IN_TRASH))

  /**
   * Whether an External folder has the name of a folder that an import would put under `parentId`. It takes no turn itself: asked
   * before a file is read, it only spares the work, and the completion decides by it under the tree's turn that it holds
   * (`IntakeService.sortInto`). [[ensurePath]] refuses such a name too, as a backstop.
   */
  def isNameOfExternal(parentId: String, name: String): Boolean =
    txManager.asReadOnly {
      dao.getChild(parentId, NameKey.of(name.trim)).exists(holder => holder.isExternal && !holder.isRecycled)
    }

  /** A folder to add under `parentId`, its name trimmed and validated */
  private def named(name: String, parentId: String, isTriaged: Boolean = false): Folder =
    Folder(name = validName(name.trim), parentId = parentId, isTriaged = isTriaged)

  private def validName(name: String): String =
    Validators.validName(name, Api.Field.Folder.NAME, Api.Constraints.MAX_FOLDER_NAME_LENGTH)

  override def add(folder: Folder): Folder =
    txManager.withTransaction {
      logger.debug(s"Adding folder [${folder.name}] under [${folder.parentId}]")
      super.add(folder)
    }

  /** Every folder of the repository, Triaged and recycled ones included, in no order: the read for a caller that needs them all */
  def getAll: List[Folder] =
    txManager.asReadOnly {
      dao.query(new Query()).records
    }

  /**
   * The live folder tree from the repository root, children sorted by name, each node with `numOfChildren` and the recursive
   * `numOfAssets`; two queries, one for the folders and one counting assets by folder.
   *
   * It is a list offered to a person, so it leaves the Triaged folders out unless `showTriaged` asks for them, which a caller
   * does only where triaged assets are in scope. A Triaged folder goes with every folder below it, and a folder's `numOfChildren`
   * is of the children listed. `showTriaged` decides the counts too, as `triaged=true` decides a Person's on the People list:
   * without it a folder counts its sorted assets, with it its triaged ones as well, so a count is what clicking the folder finds
   * in Browse with "Show triaged items" in that position. A Triaged folder holds no sorted asset, so one left out adds nothing to
   * the folders above it. A read that must see every folder ([[getAll]], [[getChildrenRecursive]], [[getPath]], [[getPaths]])
   * takes no such choice.
   */
  def getTree(showTriaged: Boolean = false): Folder =
    treeOf(folder => showTriaged || !folder.isTriaged, showTriaged)

  /**
   * [[getTree]] for choosing the folder a move puts assets in: without the External folders, which take none
   * ([[requireDestination]]). They are at the top level, each left out with every folder below it. The assets they hold still
   * count in the root folder's number, which is of no use here.
   */
  def getDestinationTree(showTriaged: Boolean): Folder =
    treeOf(folder => !folder.isExternal && (showTriaged || !folder.isTriaged), showTriaged)

  /**
   * The live folder tree without the folders that `isListed` refuses, nor any below one. `showTriaged` decides the counts alone,
   * as [[getTree]] says.
   */
  private def treeOf(isListed: Folder => Boolean, showTriaged: Boolean): Folder =
    txManager.asReadOnly {
      val folders = getAll.filterNot(_.isRecycled)

      val rootFolder = folders
        .find(_.persistedId == contextRepo.rootFolderId)
        .getOrElse(throw NotFoundException(s"Root folder ${contextRepo.rootFolderId} not found"))

      // The root folder is its own parent - keep it out of the index so it does not become its own child
      val childrenByParentId = folders.filter(f => f.persistedId != f.parentId).groupBy(_.parentId)

      // Assets in recycled folders never surface here: deleting a folder recycles its assets in the same transaction, and no move
      // or import puts a live asset under a folder in the Trash (each takes the tree's turn and refuses such a destination)
      val directCounts = app.service.search.countByFolder(CountedAssets.inBrowse(showTriaged))

      assembleTree(rootFolder, childrenByParentId, directCounts, isListed)
    }

  /**
   * Post-order pass: a folder's asset count is its own assets plus those of every child assembled, and its children are those
   * `isListed` leaves. A folder left out is dropped whole, so no folder below it is listed, whatever its own flag. By the
   * invariants of both kinds left out it would be left out too: every folder below a Triaged folder is one, and every folder
   * below an External folder's is in it.
   */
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
      // Counted over every child, listed or not, as a search of the folder reaches its whole subtree. A Triaged folder left out
      // holds no sorted asset, so it adds nothing to a count without the triaged assets
      numOfAssets = directCounts.getOrElse(folder.persistedId, 0) + children.map(_.numOfAssets).sum
    )

  def isRootFolder(id: String): Boolean =
    id == contextRepo.rootFolderId

  def getChildrenRecursive(rootId: String): List[Folder] =
    txManager.asReadOnly {
      dao.getChildrenRecursive(rootId)
    }

  /** The folders above `folderId`, the top-level one first and its parent last; the repository root is not among them */
  def getAncestors(folderId: String): List[Folder] =
    txManager.asReadOnly {
      dao.getAncestors(folderId)
    }

  /**
   * The folder's path, the top-level folder first and the folder itself last, the repository root not among them unless it is the
   * folder; none for an ID that names no folder of the repository
   */
  def getPath(folderId: String): List[Folder] =
    txManager.asReadOnly {
      dao.getPath(folderId)
    }

  /** Each folder's [[getPath]] by its ID, read in one statement; no entry for an ID that names no folder of the repository */
  def getPaths(folderIds: Set[String]): Map[String, List[Folder]] =
    txManager.asReadOnly {
      dao.getPaths(folderIds)
    }

  override def deleteById(id: String): Int =
    throw NotImplementedError("Deleting a folder is handled by the library service")

  override def deleteByQuery(query: Query): Int =
    throw NotImplementedError("Cannot delete folders by query")

  /**
   * Deletes the repository's spent folders for good and answers how many: the recycled ones that nothing needs any more, no
   * asset, Watch folder, Import in progress or External folder, nor a folder below them that one needs (`FolderDao.getSpent`).
   * Each closed Import that went into one keeps its path instead (`ImportService.releaseDestinations`). It is a sweep, never a
   * user's request.
   *
   * It takes the tree's turn first ([[lockTree]]), so nothing is about to use a folder it deletes: no restore, add, move or
   * import completion, and no Import or Watch folder that is given it as its destination. It then deletes them at once, a tree
   * whole, so that it locks every Import it writes in one pass in ID order, as whatever else writes closed Imports does (**Lock
   * order**): a pass for each level of the tree would not. A reference it did not ask about fails the whole of it on the foreign
   * key, and nothing is lost.
   */
  def deleteSpent(): Int =
    val deleted = txManager.withTransaction {
      dao.lockTree()
      deleteForGood(dao.getSpent())
    }

    if deleted > 0 then logger.info(s"Deleted $deleted spent folders. Repo: ${contextRepo.name}")
    else logger.debug(s"No spent folder to delete. Repo: ${contextRepo.name}")
    deleted

  /**
   * Deletes every repository's spent folders ([[deleteSpent]]), for startup and the daily schedule, which a failed sweep must not
   * stop: a failure is logged, not thrown, and one repository's does not keep the next one's from running
   */
  def deleteSpentFolders(): Unit =
    app.service.repository.forEachRepositoryOrLog("Deleting the spent folders")(_ => deleteSpent(): Unit)

  // Deletes folders that nothing needs any more, the closed Imports that went into one keeping its path; how many
  private def deleteForGood(folderIds: Set[String]): Int =
    if folderIds.isEmpty then 0
    else
      app.service.imports.releaseDestinations(folderIds)
      dao.deleteByQuery(Query.withIds(folderIds))

  /**
   * Moves the folder under `destFolderId`, refusing the root, a destination in the Trash, a move into the folder itself or below
   * it, and a folder of an External folder at either end ([[requireManaged]]). It takes the tree's turn ([[lockTree]]) before any
   * read, so of two moves at once the second checks its ancestors against what the first committed, and no two moves commit a
   * cycle; a delete of the destination at the same time is seen done or recycles the moved folder with it. A live folder of its
   * name in the destination is a duplicate, which says so when that folder is a Triaged folder or an External folder
   * ([[nameTaken]]). A folder of Browse moved under a Triaged folder takes it, and every folder above it, into Browse
   * ([[enterBrowse]]); a Triaged folder, which holds nothing of Browse, stays triaged wherever it is moved and leaves the
   * destination as it is. Answers the change for [[undoMove]].
   */
  def move(folderBeingMovedId: String, destFolderId: String): LibraryChange.MoveFolder =
    if isRootFolder(folderBeingMovedId) then throw IllegalOperationException("Cannot move the root folder")

    logger.debug(s"Moving folder $folderBeingMovedId to $destFolderId")

    if folderBeingMovedId == destFolderId then
      throw IllegalOperationException(s"Cannot move a folder into itself. ID: $folderBeingMovedId")

    txManager.withTransaction {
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

  /**
   * Writes a folder under `parent` by its name, which is free there, and takes `parent` into Browse as [[move]] says. Answers the
   * folders that entered Browse.
   */
  private def putInto(folder: Folder, parent: Folder): Set[String] =
    val data = Map(
      FieldConst.Folder.PARENT_ID -> parent.persistedId,
      FieldConst.Folder.NAME -> folder.name,
      FieldConst.Folder.NAME_KEY -> folder.nameKey)
    updateById(folder.persistedId, data): Unit
    if folder.isTriaged then Set.empty else intoBrowse(parent)

  /**
   * Undoes a move of a folder, if the folder is still live under the parent that the move gave it: puts it back under its former
   * parent, with the name that it has by now, or numbered where a live folder has that name there ([[nameAmongSiblings]]). A
   * former parent that is in the Trash by now comes back, with the folders above it ([[restoreRecycled]]). The folder stays where
   * it is if that parent was deleted for good, or is below the folder by now. The folders that the move took into Browse are
   * Triaged folders again if they can be ([[returnToTriage]]). Answers whether it changed anything.
   */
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

  /**
   * Renames the folder, refusing the root, a folder in the Trash and one of an External folder ([[requireManaged]]). It takes the
   * tree's turn ([[lockTree]]) before any read, so a move of the folder at the same time is seen done, and the name is freed
   * beside it where it now is, and a delete of it is seen done and refused. A live sibling of the new name is a duplicate, which
   * says so when that sibling is a Triaged folder or an External folder ([[nameTaken]]): a rename adopts nothing.
   */
  def rename(folderId: String, newName: String): Folder =
    txManager.withTransaction {
      dao.lockTree()
      requireManaged(getById(folderId)): Unit
      renamed(folderId, newName)
    }

  /** The rename of [[rename]], and of an External folder's top folder ([[renameExternal]]) */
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
