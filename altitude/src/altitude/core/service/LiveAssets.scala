package altitude.core.service

import java.sql.SQLException
import java.time.LocalDateTime
import java.time.OffsetDateTime
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.ContentImportedMeanwhileException
import altitude.core.dao.AssetDao
import altitude.core.dao.ExternalFileDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.transactions.TransactionManager
import altitude.core.util.StackRule
import altitude.core.util.StackRule.Place
import altitude.core.util.Util

object LiveAssets:

  /** A way out of the live assets: one statement of `AssetDao`, which writes each row once */
  enum Leaving:
    /** Into the Trash, stamped with when the recycle ran (`AssetDao.setRecycled`) */
    case ToTrash(at: OffsetDateTime)

    /**
     * Back into the Trash, by the Undo of a move out of it: each where its model has it, with its stamp in `recycledAt` if any
     * (`AssetDao.putBack`)
     */
    case BackToTrash(former: List[Asset], recycledAt: Map[String, LocalDateTime])

    /** Out of sight as Recoverable assets, stamped with when they were removed (`AssetDao.setRemoved`): External assets alone */
    case AsRecoverable(at: OffsetDateTime)

  /** A way back among the live assets: one statement of `AssetDao`, which writes each row once */
  enum Rejoining:
    /** Out of the Trash, back where they were (`AssetDao.setRecycled`, with no stamp) */
    case OutOfTrash

    /** Out of the Trash into the folder (`AssetDao.moveTo`) */
    case OutOfTrashInto(folderId: String)

    /** One Recoverable asset whose file is back, into the folder and under the name that the file has (`AssetDao.setReturned`) */
    case WithItsFile(folderId: String, fileName: String)

    /** Recoverable assets whose deleted External folder is restored, back where they were (`AssetDao.setRestored`) */
    case WithItsExternalFolder

  /**
   * The assets that are `back` among the live ones, as they are now, and those that `stayed` as they were, each ID with that of
   * the live asset that has its content
   */
  case class Rejoined(back: List[Asset], stayed: Map[String, String])

/**
 * Takes assets out of a Library's live assets (`CONTEXT.md`) and brings them back: the steps that every such operation of
 * `LibraryService` and `ExternalAssetService` shares, kept here so that none is left out or done out of order. The operation
 * keeps what is its own: the tree's turn and the row locks, Permission rules, folders, an External folder's memory and history,
 * and its answer.
 *
 * The caller hands over the rows as it locked them, in the transaction that locked them and, for a way back, under the tree's
 * turn, which every operation that brings assets back takes first: of two that bring back copies of one content, the second reads
 * what the first left live. The module writes each of the rows once, so the caller writes none of them in that transaction, and
 * has nothing left to do for them once that transaction has committed. Rows that are not in the state that the way takes are
 * refused (`IllegalArgumentException`).
 *
 * The steps, in the **Lock order** (`docs/concurrency.md`): assets, stats, people, then the rows that hang off them.
 *
 *   1. On the way back alone, the read of which contents live assets have (`AssetService.liveWithContent`): a Library has at most
 *      one live asset of a content (`asset_01`), so an asset stays as it is while a live asset has its content, or one that comes
 *      back before it in the same call does, and the rest go on.
 *   1. The rows, by the statement of the way. On the way back the write is guarded: an import is the one writer of a content that
 *      takes no turn, so on PostgreSQL an insert of its that had not committed when the contents were read makes the write wait
 *      at `asset_01` and fail once it commits. The whole call is then refused, as one to try again
 *      (`ContentImportedMeanwhileException`). On the way back, an asset whose Stack's primary is not beside it then leaves the
 *      Stack in that write (`StackRule`).
 *   1. On the way out, where a primary leaves without the assets that it hides, those name the next of them, or a page would show
 *      none of them.
 *   1. The stats (`StatsService.transition`), from the rows as locked and as written. A Recoverable asset counts in none.
 *   1. The people: the assets' Faces leave their counts, which are of live assets alone, or join them again. On the way back the
 *      cover moves kept for the assets are then taken (`PersonService.takeMovedCovers`) under the people's locks: one left there
 *      would collide with a later move off the same Face.
 *   1. The albums and Locations. On the way out the memberships are kept aside (`AssetDao.keepMemberships`) and then taken out,
 *      as only a live asset is in one. On the way back they are put back into those still there, and none stays kept aside: one
 *      left behind would refuse the asset's next way out (`recoverable_membership_02`, `_03`).
 *   1. For a Recoverable asset, where its file was (`ExternalFileDao.keepPlaces`, `dropPlaces`): nothing in the database ties
 *      that row to the asset being a Recoverable asset, so one transaction writes both, on the way out before the caller forgets
 *      the file.
 *   1. Once the outermost transaction has committed, the covers: off the assets' Faces, each move kept, or back where nobody
 *      changed them meanwhile (`PersonService.restoreCovers`). Not before: the people's rows were written above, and a second
 *      write of them would break **A transaction writes a row once**. A failure is logged at ERROR and the assets stay as
 *      written, with the covers where they were. For a Recoverable asset that is back, an Edit that did not render while it was
 *      out of sight is queued again too.
 */
class LiveAssets(
    txManager: TransactionManager,
    assetDao: AssetDao,
    externalFileDao: ExternalFileDao,
    assetService: AssetService,
    statsService: StatsService,
    personService: PersonService,
    albumService: AlbumService,
    locationService: LocationService,
    editRenderService: EditRenderService):
  import LiveAssets.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /**
   * Takes live assets, whose rows the caller's transaction has locked, out of the live ones by the way given: External assets as
   * Recoverable assets, any other asset into the Trash. `staying` are the live assets that one of these hides and that do not
   * leave with it, their rows locked too. Those of them among `leavingSequence` leave their Sequence in the one write of their
   * rows.
   */
  def leave(assets: List[Asset], how: Leaving, staying: List[Asset] = Nil, leavingSequence: Set[String] = Set.empty): Unit =
    txManager.withTransaction {
      require(assets.forall(!_.isRecycled), "Only a live asset leaves the live ones")
      require(
        assets.forall(_.isExternal == isOfRecoverable(how)),
        s"An External asset leaves as a Recoverable asset, and any other asset into the Trash: ${how.productPrefix}"
      )
      if assets.nonEmpty then
        val assetIds = assets.map(_.persistedId).toSet
        val written = writtenOut(assets, how)
        val pointers = StackRule.settle(assets, staying, _ => None).pointers
        assetDao.setStackPrimaries(pointers, pointers.keySet.intersect(leavingSequence).map(_ -> None).toMap): Unit
        statsService.transition(before = assets, after = written)
        personService.recycleFacesForAssets(assetIds)
        val kept = assetDao.keepMemberships(assetIds)
        albumService.removeAssetsFromAllAlbums(assetIds)
        locationService.removeAssetsFromAllLocations(assetIds)
        val places = if isOfRecoverable(how) then externalFileDao.keepPlaces(assetIds) else 0
        logger.debug(
          s"${assets.size} assets left the live ones, ${how.productPrefix}: kept $kept album and Location memberships, and " +
            s"where $places files were")

        onceCommitted("move the covers off the Faces of assets that left the live ones, which are out all the same", assetIds) {
          if isOfRecoverable(how) then personService.moveCoversOffRecoverable(assetIds): Unit
          else personService.moveCoversOffInTrash(assetIds): Unit
        }
    }

  /**
   * Brings assets back among the live ones by the way given: assets in the Trash for the two ways out of it, Recoverable assets
   * for the other two, whose rows the caller's transaction has locked as such under the tree's turn. Answers which are back and
   * which stayed. Where an import of the content of one commits meanwhile, it throws `ContentImportedMeanwhileException`, and the
   * caller's transaction must then roll back.
   *
   * A row shows whether its asset is in the Trash and whether it is External, and no more. One that is a Recoverable asset no
   * longer is refused by its write, which then changes fewer rows than it was given. The statements of the two ways out of the
   * Trash test nothing of a row, so there only the caller's lock keeps out an asset marked for purging
   * (`AssetDao.getAssetsToRestore`, `getAssetsToMove`).
   */
  def rejoin(assets: List[Asset], how: Rejoining): Rejoined =
    txManager.withTransaction {
      val isRecoverable = isOfRecoverable(how)
      require(
        assets.forall(asset => asset.isRecycled && asset.isExternal == isRecoverable),
        s"Only ${if isRecoverable then "Recoverable assets" else "assets in the Trash"} come back $how"
      )
      require(!how.isInstanceOf[Rejoining.WithItsFile] || assets.sizeIs <= 1, "A file brings one asset back")

      val (free, stayed) = withFreeContent(assets)
      if stayed.nonEmpty then
        logger.debug(
          s"${stayed.size} assets stay as they are, as a live asset has the content of each: ${Util.inBrief(stayed.keySet)}")
      if free.isEmpty then Rejoined(Nil, stayed)
      else
        val assetIds = free.map(_.persistedId).toSet
        val back = refusingAContentImportedMeanwhile(writtenBack(free, how))
        statsService.transition(before = if isRecoverable then Nil else free, after = back)
        personService.restoreFacesForAssets(assetIds)
        val covers = personService.takeMovedCovers(assetIds)
        val returned = assetDao.returnMemberships(assetIds)
        if isRecoverable then externalFileDao.dropPlaces(assetIds): Unit
        logger.debug(
          s"${back.size} assets are back among the live ones, $how: put back $returned album and Location memberships, with " +
            s"${covers.size} covers to give back")

        onceCommitted("give back the covers on the Faces of assets that came back, which are live all the same", assetIds) {
          personService.restoreCovers(assetIds, covers)
        }
        if isRecoverable then txManager.afterCommit(editRenderService.enqueueUnrendered(assetIds))
        Rejoined(back, stayed)
    }

  // Whether the way is a Recoverable asset's, and not one of the Trash
  private def isOfRecoverable(how: Leaving | Rejoining): Boolean = how match
    case Leaving.AsRecoverable(_) | Rejoining.WithItsFile(_, _) | Rejoining.WithItsExternalFolder => true
    case Leaving.ToTrash(_) | Leaving.BackToTrash(_, _) | Rejoining.OutOfTrash | Rejoining.OutOfTrashInto(_) => false

  // Writes the rows out by the way's statement, and answers them as the stats count them then: a Recoverable asset in none
  private def writtenOut(assets: List[Asset], how: Leaving): List[Asset] =
    val assetIds = assets.map(_.persistedId).toSet
    how match
      case Leaving.ToTrash(at) =>
        assetDao.setRecycled(assetIds, Some(at)): Unit
        assets.map(_.copy(isRecycled = true))
      case Leaving.BackToTrash(former, recycledAt) =>
        assetDao.putBack(former, recycledAt): Unit
        former
      case Leaving.AsRecoverable(at) =>
        assetDao.setRemoved(assetIds, at): Unit
        Nil

  // Those of the assets that come back out of their Stacks. What they name is read once their caller has its locks, so no recycle
  // can take a primary away before the caller commits (`AssetDao.getAssetsToRestore`)
  private def leavingStacks(assets: List[Asset], how: Rejoining): Set[String] =
    val primaries = assetDao.getByIds(assets.flatMap(_.stackPrimaryId).toSet).filterNot(_.isRecycled)
    StackRule.returning(
      assets,
      primaries,
      asset =>
        how match
          case Rejoining.OutOfTrash | Rejoining.WithItsExternalFolder => Place.of(asset)
          case Rejoining.OutOfTrashInto(folderId) => Place(folderId, asset.isTriaged)
          case Rejoining.WithItsFile(folderId, _) => Place(folderId, asset.isTriaged)
    )

  // Writes the rows back by the way's statement, and answers them as they are then. A statement for Recoverable assets writes no
  // other row, so one that wrote fewer rows than it was given was given an asset that is none any more
  private def writtenBack(assets: List[Asset], how: Rejoining): List[Asset] =
    val assetIds = assets.map(_.persistedId).toSet
    val leaving = leavingStacks(assets, how)
    def requireAll(written: Int): Unit =
      require(written == assets.size, s"Only Recoverable assets come back $how: $written of ${assets.size} rows were written")
    val back = how match
      case Rejoining.OutOfTrash =>
        assetDao.setRecycled(assetIds, None, leaving): Unit
        assets.map(_.copy(isRecycled = false))
      case Rejoining.OutOfTrashInto(folderId) =>
        assetDao.moveTo(assetIds, folderId, leaving): Unit
        assets.map(_.copy(isRecycled = false, folderId = folderId))
      case Rejoining.WithItsFile(folderId, fileName) =>
        requireAll(assets.map(asset => assetDao.setReturned(asset.persistedId, folderId, fileName, leaving)).sum)
        assets.map(_.copy(isRecycled = false, folderId = folderId, fileName = fileName))
      case Rejoining.WithItsExternalFolder =>
        requireAll(assetDao.setRestored(assetIds, leaving))
        assets.map(_.copy(isRecycled = false))
    StackRule.unstacked(back, leaving)

  // The assets whose content no live asset has, in their order, and for each of the others the live asset that has it:
  // one that was live already, or one that comes back before it
  private def withFreeContent(assets: List[Asset]): (List[Asset], Map[String, String]) =
    val live = assetService.liveWithContent(assets.map(_.checksum).toSet).map(one => one.checksum -> one.assetId).toMap
    val (free, stayed, _) = assets.foldLeft((List.empty[Asset], Map.empty[String, String], live)) {
      case ((free, stayed, holders), asset) =>
        holders.get(asset.checksum) match
          case Some(holder) => (free, stayed + (asset.persistedId -> holder), holders)
          case None => (asset :: free, stayed, holders + (asset.checksum -> asset.persistedId))
    }
    (free.reverse, stayed)

  private def refusingAContentImportedMeanwhile[T](write: => T): T =
    try write
    catch
      case ex: SQLException if BaseDao.violates(ex, AssetDao.LIVE_CHECKSUM_INDEX) =>
        logger.info(s"An asset with the content of one coming back among the live ones was imported meanwhile: ${ex.getMessage}")
        throw ContentImportedMeanwhileException()

  // Runs `action` once the outermost transaction has committed. What was committed stands whatever becomes of the action
  private def onceCommitted(what: String, assetIds: Set[String])(action: => Unit): Unit =
    txManager.afterCommit {
      try action
      catch case NonFatal(failure) => logger.error(s"Cannot $what: ${Util.inBrief(assetIds)}", failure)
    }
