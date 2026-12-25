package altitude.core.service

import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.{ Const => C }
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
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
    triageService: TriageService):
  import UndoService.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /** The newest first, of all accounts. In memory alone: a message with an Undo lasts for seconds, and a change may be huge. */
  private val remembered = AtomicReference(List.empty[Remembered])

  protected def now(): Instant = Instant.now

  /**
   * Keeps a change that the context's account has just made in the context's Library, and answers the ID of its Undo; none for a
   * change of nothing. Called once the change has committed. It drops that account's oldest change there beyond
   * `Const.Undo.MAX_CHANGES`, and every expired one.
   */
  def remember(change: LibraryChange): Option[String] =
    Option.unless(change.isNothing) {
      val latest = Remembered(
        BaseDao.genId,
        RequestContext.getRepository.persistedId,
        RequestContext.getAccount.persistedId,
        expiresAt = now().plus(C.Undo.LIFETIME),
        change)
      remembered.updateAndGet {
        all =>
          val (own, others) = all.filterNot(isExpired).partition(isOwn)
          latest :: own.take(C.Undo.MAX_CHANGES - 1) ::: others
      }
      latest.id
    }

  /**
   * The change that [[undo]] would take back, for the caller to check that the account may still make it before the Undo is used
   * up. Refused as [[undo]] refuses it.
   */
  def changeOf(id: String): LibraryChange = requireAvailable(remembered.get.find(isAvailable(id)))

  /**
   * Takes back the change, once: of two calls at once, one finds it gone. An ID that is unknown, used, pushed out, expired or of
   * another account or Library is refused (`IllegalOperationException`), always in the same words, and stays with whoever has it.
   * An Undo that fails changes nothing and is used up too.
   *
   * It checks only the Permissions that depend on the asset (`AssetRules`). The caller checks the change's own ([[changeOf]]).
   */
  def undo(id: String): Undone =
    val change = requireAvailable(remembered.getAndUpdate(_.filterNot(isAvailable(id))).find(isAvailable(id)))
    // The assets that are back, and whether anything else of the change was undone
    val (back, isOtherUndone) = change match
      case LibraryChange.Recycle(assetIds, recycledAt) => (libraryService.undoRecycle(assetIds, recycledAt).restored, false)
      case move: LibraryChange.Move => libraryService.undoMove(move)
      case sort: LibraryChange.Sort => triageService.undoSort(sort)
      case shift: LibraryChange.ShiftDate => (libraryService.undoShift(shift), false)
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

  private def isAvailable(id: String)(one: Remembered): Boolean = one.id == id && isOwn(one) && !isExpired(one)

  private def isOwn(one: Remembered): Boolean =
    one.repositoryId == RequestContext.getRepository.persistedId && one.accountId == RequestContext.getAccount.persistedId

  private def isExpired(one: Remembered): Boolean = !now().isBefore(one.expiresAt)

  private def requireAvailable(found: Option[Remembered]): LibraryChange =
    found.map(_.change).getOrElse(throw IllegalOperationException(C.Msg.Err.UNDO_GONE))
