package altitude.core.service

import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.{ Const => C }
import altitude.core.RequestContext
import altitude.core.UndoGoneException
import altitude.core.models.AccountType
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
    stackService: StackService,
    curationService: CurationService,
    nearDuplicateService: NearDuplicateService,
    history: LibraryHistoryService):
  import UndoService.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val remembered = AtomicReference(List.empty[Remembered])

  protected def now(): Instant = Instant.now

  def remember(change: LibraryChange, entryId: Option[String]): Option[String] =
    Option.unless(change.isNothing) {
      val latest = Remembered(
        entryId.getOrElse(throw IllegalStateException(s"A change (${change.kind}) has no entry in the Library history")),
        RequestContext.getRepository.persistedId,
        RequestContext.getAccount.persistedId,
        expiresAt = now().plus(C.Undo.LIFETIME),
        change
      )
      keep(latest)
      latest.id
    }

  private def keep(one: Remembered): Unit = remembered.updateAndGet {
    all =>
      val newestFirst = (one :: all).filterNot(isExpired).sortBy(_.expiresAt)(using Ordering[Instant].reverse)
      val newestOfEach =
        newestFirst
          .groupBy(kept => (kept.repositoryId, kept.accountId))
          .values
          .flatMap(_.take(C.Undo.ALWAYS_KEPT))
          .map(_.id)
          .toSet
      val (always, older) = newestFirst.partition(kept => newestOfEach(kept.id))

      def fit(kept: List[Remembered]): Boolean =
        kept.map(_.change.numOfAssets.toLong).sum <= C.Undo.MAX_ASSETS &&
          kept.map(_.change.formerCharacters).sum <= C.Undo.MAX_FORMER_CHARACTERS
      always ::: older.inits.find(rest => fit(always ::: rest)).getOrElse(Nil)
  }: Unit

  def changeOf(id: String): LibraryChange = requireAvailable(remembered.get.find(isAvailable(id))).change

  /** The changes among these that the bound account can still undo, by their IDs */
  def available(ids: Set[String]): Map[String, LibraryChange] =
    remembered.get.filter(one => ids(one.id) && isAvailable(one.id)(one)).map(one => one.id -> one.change).toMap

  def undo(id: String): Undone =
    val one = requireAvailable(remembered.getAndUpdate(_.filterNot(isAvailable(id))).find(isAvailable(id)))
    def recorded: Undone = history.recording[Undone](history.entryOfUndo(Some(one.id), _))(takeBack(one.change))
    val undone =
      try
        one.change match
          case _: LibraryChange.Curate => curationService.withinWriteLimit(recorded)
          case _ => recorded
      catch
        case NonFatal(ex) =>
          logger.debug(s"The Undo of a change (${one.change.kind}) failed and is kept")
          keep(one)
          throw ex
    if !undone.isUndone && !history.isUndone(one.id) then keep(one)
    logger.info(
      s"${if undone.isUndone then "Undid" else "Undid nothing of"} a change (${undone.kind}): " +
        s"${undone.back} assets are back, ${undone.left} left as they are now")
    undone

  private def takeBack(change: LibraryChange): Undone =
    val (back, isOtherUndone) = change match
      case LibraryChange.Recycle(assetIds, recycledAt) => (libraryService.undoRecycle(assetIds, recycledAt).restored, false)
      case move: LibraryChange.Move => libraryService.undoMove(move)
      case sort: LibraryChange.Sort => triageService.undoSort(sort)
      case shift: LibraryChange.ShiftDate => (libraryService.undoShift(shift), false)
      case set: LibraryChange.SetDate => (libraryService.undoSetDate(set), false)
      case edit: LibraryChange.EditFields => customFieldValueService.undoChange(edit)
      case add: LibraryChange.AddToAlbum => albumService.undoAdd(add)
      case set: LibraryChange.SetLocation => locationService.undoSet(set)
      case clear: LibraryChange.ClearLocation => (locationService.undoClear(clear), false)
      case LibraryChange.RemoveFromAlbum(album, assetIds) => (albumService.undoRemoval(album, assetIds), false)
      case LibraryChange.RemoveFromLocation(location, assetIds) => (locationService.undoRemoval(location, assetIds), false)
      case removal: LibraryChange.RemoveFromStack => (stackService.undoRemoval(removal), false)
      case LibraryChange.DeleteAlbum(album, assetIds) => albumService.undoDelete(album, assetIds)
      case LibraryChange.DeleteLocation(location, assetIds) => locationService.undoDelete(location, assetIds)
      case delete: LibraryChange.DeleteCategory => (Set.empty[String], locationService.undoCategoryDelete(delete))
      case move: LibraryChange.MoveFolder => (Set.empty[String], folderService.undoMove(move))
      case delete: LibraryChange.DeleteFolder => libraryService.undoFolderDelete(delete)
      case LibraryChange.Curate(restoration, _) => (curationService.undoOutcome(restoration)._2, false)
      case LibraryChange.AcceptDuplicates(merge) => nearDuplicateService.undoAccept(merge)
      case dismissal: LibraryChange.DismissDuplicates => nearDuplicateService.undoDismiss(dismissal)

    Undone.of(change, back, isOtherUndone)

  def forget(id: String): Unit = remembered.updateAndGet(_.filterNot(_.id == id)): Unit

  def dropExpired(): Unit = remembered.updateAndGet(_.filterNot(isExpired)): Unit

  private def isAvailable(id: String)(one: Remembered): Boolean = one.id == id && mayUndo(one) && !isExpired(one)

  private def mayUndo(one: Remembered): Boolean =
    val account = RequestContext.getAccount
    one.repositoryId == RequestContext.getRepository.persistedId &&
    (one.accountId == account.persistedId || account.accountType == AccountType.Admin)

  private def isExpired(one: Remembered): Boolean = !now().isBefore(one.expiresAt)

  private def requireAvailable(found: Option[Remembered]): Remembered = found.getOrElse(throw UndoGoneException())
