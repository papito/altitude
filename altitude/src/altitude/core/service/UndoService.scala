package altitude.core.service

import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.{ Const => C }
import altitude.core.RequestContext
import altitude.core.UndoGoneException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.LibraryChange
import altitude.core.models.Undone

object UndoService:
  private case class Remembered(id: String, repositoryId: String, accountId: String, expiresAt: Instant, change: LibraryChange)

/**
 * Remembers the last changes that each account made to each Library, and takes one back when that account asks for it there
 * (**Undo**, `docs/library-operations.md`). A change is taken back by the service whose operation it was, which decides under its
 * own locks what is still as the change left it. Curation has an Undo of its own (`UndoSigner`), which outlives a restart.
 */
class UndoService(
    libraryService: LibraryService,
    folderService: FolderService,
    albumService: AlbumService,
    locationService: LocationService,
    triageService: TriageService,
    customFieldValueService: CustomFieldValueService):
  import UndoService.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /** The newest first, of all accounts. In memory alone: a message with an Undo lasts for seconds, and a change may be huge. */
  private val remembered = AtomicReference(List.empty[Remembered])

  protected def now(): Instant = Instant.now

  /**
   * Keeps a change that the context's account has just made in the context's Library, and answers the ID of its Undo; none for a
   * change of nothing. Called once the change has committed.
   */
  def remember(change: LibraryChange): Option[String] =
    Option.unless(change.isNothing) {
      val latest = Remembered(
        BaseDao.genId,
        RequestContext.getRepository.persistedId,
        RequestContext.getAccount.persistedId,
        expiresAt = now().plus(C.Undo.LIFETIME),
        change)
      keep(latest)
      latest.id
    }

  /** Adds a change of the context's account in its place by age; drops the account's oldest beyond `Const.Undo.MAX_CHANGES` */
  private def keep(one: Remembered): Unit = remembered.updateAndGet {
    all =>
      val (own, others) = all.partition(isOwn)
      (one :: own).sortBy(_.expiresAt)(using Ordering[Instant].reverse).take(C.Undo.MAX_CHANGES) ::: others
  }: Unit

  /**
   * The change that [[undo]] would take back, for the caller to check that the account may still make it. Refused as [[undo]]
   * refuses it.
   */
  def changeOf(id: String): LibraryChange = requireAvailable(remembered.get.find(isAvailable(id))).change

  /**
   * Takes back the change, once: of two calls at once, one finds it gone. An ID that is unknown, used, pushed out, expired or of
   * another account or Library is refused (`UndoGoneException`), always in the same words, and stays with whoever has it. An Undo
   * that fails changes nothing, and can be tried again under the same ID, unless newer changes have pushed it out meanwhile.
   *
   * It checks only the Permissions that depend on the asset (`AssetRules`). The caller checks the change's own ([[changeOf]]).
   */
  def undo(id: String): Undone =
    val one = requireAvailable(remembered.getAndUpdate(_.filterNot(isAvailable(id))).find(isAvailable(id)))
    try takeBack(one.change)
    catch
      case NonFatal(ex) =>
        logger.debug(s"The Undo of a change (${one.change.kind}) failed and is kept")
        keep(one)
        throw ex

  private def takeBack(change: LibraryChange): Undone =
    // The assets that are back, and whether anything else of the change was undone
    val (back, isOtherUndone) = change match
      case LibraryChange.Recycle(assetIds, recycledAt) => (libraryService.undoRecycle(assetIds, recycledAt).restored, false)
      case move: LibraryChange.Move => libraryService.undoMove(move)
      case sort: LibraryChange.Sort => triageService.undoSort(sort)
      case shift: LibraryChange.ShiftDate => (libraryService.undoShift(shift), false)
      case edit: LibraryChange.EditFields => customFieldValueService.undoChange(edit)
      case add: LibraryChange.AddToAlbum => albumService.undoAdd(add)
      case add: LibraryChange.AddToLocation => locationService.undoAdd(add)
      case LibraryChange.RemoveFromAlbum(album, assetIds) => (albumService.undoRemoval(album, assetIds), false)
      case LibraryChange.RemoveFromLocation(location, assetIds) => (locationService.undoRemoval(location, assetIds), false)
      case LibraryChange.DeleteAlbum(album, assetIds) => albumService.undoDelete(album, assetIds)
      case LibraryChange.DeleteLocation(location, assetIds) => locationService.undoDelete(location, assetIds)
      case delete: LibraryChange.DeleteCategory => (Set.empty, locationService.undoCategoryDelete(delete))
      case move: LibraryChange.MoveFolder => (Set.empty, folderService.undoMove(move))
      case delete: LibraryChange.DeleteFolder => libraryService.undoFolderDelete(delete)

    val undone =
      Undone(change.kind, isUndone = back.nonEmpty || isOtherUndone, back.size, left = change.numOfAssets - back.size)
    logger.info(
      s"${if undone.isUndone then "Undid" else "Undid nothing of"} a change (${undone.kind}): " +
        s"${undone.back} assets are back, ${undone.left} left as they are now")
    undone

  /** Frees what the expired changes hold, on a schedule (`Altitude`): else they stay until newer ones push them out */
  def dropExpired(): Unit = remembered.updateAndGet(_.filterNot(isExpired)): Unit

  private def isAvailable(id: String)(one: Remembered): Boolean = one.id == id && isOwn(one) && !isExpired(one)

  private def isOwn(one: Remembered): Boolean =
    one.repositoryId == RequestContext.getRepository.persistedId && one.accountId == RequestContext.getAccount.persistedId

  private def isExpired(one: Remembered): Boolean = !now().isBefore(one.expiresAt)

  private def requireAvailable(found: Option[Remembered]): Remembered = found.getOrElse(throw UndoGoneException())
