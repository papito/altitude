package altitude.core.service

import java.nio.file.Path
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.ValidationException
import altitude.core.dao.ExternalFolderDao
import altitude.core.dao.ScannedDirectoryDao.Placed
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ExternalFolderStatus
import altitude.core.service.scan.OwnDirectories
import altitude.core.service.scan.OwnerRules
import altitude.core.service.scan.PathRules
import altitude.core.service.scan.RealPaths
import altitude.core.transactions.TransactionManager

object ExternalFolderService:
  // How a path that overlaps an External folder's is refused
  private val OVERLAP_WORDS = PathRules.OverlapWords(
    same = Const.Msg.Err.EXTERNAL_PATH_SAME,
    inside = Const.Msg.Err.EXTERNAL_PATH_INSIDE,
    contains = Const.Msg.Err.EXTERNAL_PATH_CONTAINS,
    reason = Const.ExternalFolder.PATH_OVERLAPS
  )

/**
 * External folders (`CONTEXT.md`): directories on the server that a Library shows as they are, each as a folder at its top level.
 * Nothing here writes to such a directory.
 *
 * An External folder is its configuration (`external_folder`) and its folders: the top one, which has its name, and those that
 * mirror the directory below it. `FolderService` writes the folders, and this service the configuration. Each write is an
 * Admin's, which the route that calls it is to check, as a Watch folder's do.
 */
class ExternalFolderService(val app: Altitude):
  import ExternalFolderService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  private val dao: ExternalFolderDao = app.DAO.externalFolder
  private val txManager: TransactionManager = app.txManager
  private val F = FieldConst.ExternalFolder

  /** Where the directories a path may not overlap really are */
  protected def realPaths: RealPaths = app.realPaths

  // The rules of an External folder's owner, who owns the assets its scans add
  private val owners = OwnerRules(app, dao, "External folder")

  /**
   * Adds an External folder to the context repository, owned by the context account, with its top folder: a new folder of Browse
   * at the top level. The path must be an absolute, readable directory that overlaps neither the app's own directories, nor a
   * Watch folder of any Library, nor another External folder of this one, by real path. The name must be one that no live folder
   * at the top level holds, and a recycled holder moves aside (`FolderService.externalName`). A `ValidationException` names every
   * refused field. An account that is no active Admin by then is refused (`OwnerRules.lockEditor`), since an owner must be one.
   */
  def add(spec: ExternalFolderSpec): ExternalFolder =
    // Not in the transaction, which would stay open while it waits for a directory that hangs
    realPaths.askAhead(directoriesInUse(self = None))
    txManager.withTransaction {
      app.DAO.watchFolder.lockPaths()
      val valid = validated(spec, self = None)
      owners.lockEditor()
      // The two rows refer to each other: this one goes in first, and its key to the top folder is checked at the commit
      val added =
        dao.add(ExternalFolder(folderId = BaseDao.genId, path = valid.path, accountId = RequestContext.getAccount.persistedId))
      app.service.folder.addExternal(added, valid.name): Unit
      logger.info(
        s"Added External folder [${added.persistedId}] \"${valid.name}\" at ${added.path}. " +
          s"Repo: ${RequestContext.getRepository.persistedId}")
      added
    }

  /**
   * Edits an External folder under the rules of [[add]]: its top folder takes the name, and the context account owns it from here
   * on. The status reason is cleared for the next scan to find again; the edit writes no pause, so one paused or resumed
   * meanwhile stays as that left it.
   */
  def update(id: String, spec: ExternalFolderSpec): ExternalFolder =
    realPaths.askAhead(directoriesInUse(Some(id)))
    txManager.withTransaction {
      app.DAO.watchFolder.lockPaths()
      val stored = dao.getById(id)
      val valid = validated(spec, Some(stored))
      owners.lockEditor()
      app.service.folder.renameExternal(stored, valid.name): Unit
      val edited = stored.copy(path = valid.path, accountId = RequestContext.getAccount.persistedId, statusReason = None)
      BaseService.requireFound(dao.tableName, id, dao.update(edited)): Unit

      val moved = if edited.path == stored.path then "" else s", moved from ${stored.path}"
      logger.info(s"Edited External folder [$id] \"${valid.name}\" at ${edited.path}$moved")
      edited
    }

  /** Pauses an External folder: no scan of it starts */
  def pause(id: String): Unit =
    txManager.withTransaction {
      BaseService.requireFound(dao.tableName, id, dao.setPaused(id, isPaused = true, reason = None)): Unit
      logger.info(s"Paused External folder [$id]")
    }

  /**
   * Resumes a paused External folder. One whose owner is no longer an active Admin (which paused it) passes to the context
   * account, since its assets need an owner. It decides on the External folder as its row lock finds it, after the editor's share
   * lock (**Lock order** in `altitude/AGENTS.md`): an edit committed meanwhile made its editor, an active Admin, the owner, which
   * stands.
   */
  def resume(id: String): Unit =
    txManager.withTransaction {
      owners.lockEditor()
      val stored = dao.lock(id).getOrElse(throw NotFoundException(s"Cannot find record in '${dao.tableName}' with ID [$id]"))
      owners.takeOver(id, stored.accountId)
      dao.setPaused(id, isPaused = false, reason = None): Unit
      logger.info(s"Resumed External folder [$id]")
    }

  def getById(id: String): ExternalFolder =
    txManager.asReadOnly {
      dao.getById(id)
    }

  /** The context repository's External folders, by path */
  def all(): List[ExternalFolder] =
    txManager.asReadOnly {
      dao.all()
    }

  /** The status of each External folder of the context repository, by the ID of its top folder, in one read */
  def statuses(): Map[String, ExternalFolderStatus] =
    all().map(externalFolder => externalFolder.folderId -> statusOf(externalFolder)).toMap

  /**
   * The one place that says what status an External folder has. A pause comes first, since a status reason is the pause's while
   * there is one, and otherwise why the last scan found the directory unavailable.
   */
  private def statusOf(externalFolder: ExternalFolder): ExternalFolderStatus =
    if externalFolder.isPaused then ExternalFolderStatus.Paused
    else if externalFolder.statusReason.isDefined then ExternalFolderStatus.Unavailable
    else ExternalFolderStatus.Available

  /** Pauses every External folder the account owns, in every Library, in the transaction that deactivates or demotes it */
  def pauseOwnedBy(accountId: String, reason: String): Unit =
    owners.pauseOwnedBy(accountId, reason)

  /** Gives every External folder of a deleted account, in every Library, to the Admin who deletes it, in that transaction */
  def passOn(fromAccountId: String, toAccountId: String): Unit =
    owners.passOn(fromAccountId, toAccountId)

  /** The directory of every External folder of every Library, which no Watch folder's may overlap */
  def directories(): List[PathRules.InUse] = inUse(_ => true)

  private def inUse(isAmong: Placed => Boolean): List[PathRules.InUse] =
    txManager.asReadOnly {
      dao.everywhere().filter(isAmong).map(PathRules.InUse.of(_, OVERLAP_WORDS))
    }

  // -- The rules of a name and a path ------------------------------------------------------------------------------------------

  /**
   * The spec as stored, or a `ValidationException` naming every refused field. The name is read last, under the tree's turn and
   * its own (`FolderService.externalName`), which are held until the folder is written. So the caller holds no row yet (**Lock
   * order**), and the tree's turn, which imports and moves wait for, is not held while the directories are read.
   */
  private def validated(spec: ExternalFolderSpec, self: Option[ExternalFolder]): ExternalFolderSpec =
    val refused = ValidationException()

    val path = PathRules.accepted(spec.path)(pathProblem(_, self.flatMap(_.id)))
    path.left.foreach(error => refused.errors += F.PATH -> error)

    val name =
      if spec.name.trim.isEmpty then Left(Const.Msg.Err.VALUE_REQUIRED)
      else
        try Right(app.service.folder.externalName(spec.name, self.map(_.folderId)))
        catch
          case invalid: ValidationException => Left(invalid.message)
          case taken: DuplicateException => Left(taken.message.getOrElse(Const.Msg.Err.FOLDER_NAME_EXISTS))
    name.left.foreach(error => refused.errors += F.NAME -> error)

    refused.trigger()
    ExternalFolderSpec(name.toOption.get, path.toOption.get)

  /** What keeps the path from being an External folder's, if anything: the rules of any directory the app scans */
  private def pathProblem(path: Path, self: Option[String]): Option[PathRules.PathProblem] =
    PathRules
      .unreadable(path)
      .orElse(PathRules.overlap(path, OwnDirectories.of(app), directoriesInUse(self), realPaths))

  /**
   * The directories in use that an External folder's may not overlap: the Watch folders' of every Library, which may delete what
   * they import, and those of this one's External folders but `self`. Another Library may show the same directory.
   */
  private def directoriesInUse(self: Option[String]): List[PathRules.InUse] =
    val context = RequestContext.getRepository.persistedId
    app.service.watchFolder.directories() :::
      inUse(placed => placed.repositoryId == context && !self.contains(placed.id))
