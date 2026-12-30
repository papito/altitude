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

class UndoService(
    libraryService: LibraryService,
    folderService: FolderService,
    albumService: AlbumService,
    locationService: LocationService,
    triageService: TriageService,
    customFieldValueService: CustomFieldValueService,
    stackService: StackService):
  import UndoService.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val remembered = AtomicReference(List.empty[Remembered])

  protected def now(): Instant = Instant.now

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

  private def keep(one: Remembered): Unit = remembered.updateAndGet {
    all =>
      val (own, others) = all.partition(isOwn)
      (one :: own).sortBy(_.expiresAt)(using Ordering[Instant].reverse).take(C.Undo.MAX_CHANGES) ::: others
  }: Unit

  def changeOf(id: String): LibraryChange = requireAvailable(remembered.get.find(isAvailable(id))).change

  def undo(id: String): Undone =
    val one = requireAvailable(remembered.getAndUpdate(_.filterNot(isAvailable(id))).find(isAvailable(id)))
    try takeBack(one.change)
    catch
      case NonFatal(ex) =>
        logger.debug(s"The Undo of a change (${one.change.kind}) failed and is kept")
        keep(one)
        throw ex

  private def takeBack(change: LibraryChange): Undone =
    val (back, isOtherUndone) = change match
      case LibraryChange.Recycle(assetIds, recycledAt) => (libraryService.undoRecycle(assetIds, recycledAt).restored, false)
      case move: LibraryChange.Move => libraryService.undoMove(move)
      case sort: LibraryChange.Sort => triageService.undoSort(sort)
      case shift: LibraryChange.ShiftDate => (libraryService.undoShift(shift), false)
      case edit: LibraryChange.EditFields => customFieldValueService.undoChange(edit)
      case add: LibraryChange.AddToAlbum => albumService.undoAdd(add)
      case set: LibraryChange.SetLocation => locationService.undoSet(set)
      case clear: LibraryChange.ClearLocation => (locationService.undoClear(clear), false)
      case LibraryChange.RemoveFromAlbum(album, assetIds) => (albumService.undoRemoval(album, assetIds), false)
      case LibraryChange.RemoveFromLocation(location, assetIds) => (locationService.undoRemoval(location, assetIds), false)
      case removal: LibraryChange.RemoveFromStack => (stackService.undoRemoval(removal), false)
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

  def dropExpired(): Unit = remembered.updateAndGet(_.filterNot(isExpired)): Unit

  private def isAvailable(id: String)(one: Remembered): Boolean = one.id == id && isOwn(one) && !isExpired(one)

  private def isOwn(one: Remembered): Boolean =
    one.repositoryId == RequestContext.getRepository.persistedId && one.accountId == RequestContext.getAccount.persistedId

  private def isExpired(one: Remembered): Boolean = !now().isBefore(one.expiresAt)

  private def requireAvailable(found: Option[Remembered]): Remembered = found.getOrElse(throw UndoGoneException())
