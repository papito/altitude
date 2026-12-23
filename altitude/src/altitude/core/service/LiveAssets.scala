package altitude.core.service

import java.sql.SQLException
import java.time.OffsetDateTime
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.ContentImportedMeanwhileException
import altitude.core.dao.AssetDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.transactions.TransactionManager
import altitude.core.util.Util

object LiveAssets:

  /** A way out of the live assets: one statement of `AssetDao`, which writes each row once */
  enum Leaving:
    /** Into the Trash, stamped with when the recycle ran (`AssetDao.setRecycled`) */
    case ToTrash(at: OffsetDateTime)

    /** Out of sight as Recoverable assets, stamped with when they were removed (`AssetDao.setRemoved`): External assets alone */
    case AsRecoverable(at: OffsetDateTime)

  /** A way back among the live assets: one statement of `AssetDao`, which writes each row once */
  enum Rejoining:
    /** Out of the Trash, where they were (`AssetDao.setRecycled`, with no stamp) */
    case OutOfTrash

    /** Out of the Trash into the folder (`AssetDao.moveTo`) */
    case OutOfTrashInto(folderId: String)

    /** One Recoverable asset whose file is back, into the folder and under the name that the file has (`AssetDao.setReturned`) */
    case WithItsFile(folderId: String, fileName: String)

    /** Recoverable assets whose deleted External folder is restored, where they were (`AssetDao.setRestored`) */
    case WithItsExternalFolder

  /**
   * The assets that are `back` among the live ones, as they are now, and those that `stayed` as they were, each with the live
   * asset that has its content
   */
  case class Rejoined(back: List[Asset], stayed: Map[String, String])

/**
 * Takes assets out of a Library's live ones (`CONTEXT.md`) and brings them back: what every such operation of `LibraryService`
 * owes alike, so that none of it can be left out or done out of order. The operation keeps what is its own: the turn and the row
 * locks, Permission rules, folders, an External folder's memory and history, and its answer.
 *
 * The caller hands over the rows as it locked them, in the transaction that locked them, and for a way back under the tree's
 * turn, which every operation that brings assets back takes first: of two that bring back copies of one content, the second reads
 * what the first left live. The module writes each of the rows once, so the caller writes none of them in that transaction, and
 * has nothing left to do once it has committed.
 *
 * The steps, in the **Lock order** (`docs/concurrency.md`): assets, stats, people, then the rows that hang off them.
 *
 *   1. On the way back alone, which contents live assets have (`AssetService.liveWithContent`): a Library has one live asset of a
 *      content (`asset_01`), so an asset stays as it is while another has its content, or one that comes back before it in the
 *      same call, and the rest go on.
 *   1. The rows, by the statement of the way. On the way back it is guarded: an import is the one writer of a content that takes
 *      no turn, so on PostgreSQL its insert, not committed when the contents were read, has the write wait at `asset_01` and fail
 *      once it commits. The whole is then refused, as one to try again (`ContentImportedMeanwhileException`).
 *   1. The stats (`StatsService.transition`), from the rows as locked and as written. A Recoverable asset counts in none.
 *   1. The people: the assets' Faces leave their counts, which are of live assets alone, or join them again. On the way back the
 *      covers kept for the assets are then taken (`PersonService.takeMovedCovers`), under the people's locks, or a later move off
 *      one of those Faces would find its row still there.
 *   1. The albums and Locations. On the way out the memberships are kept aside (`AssetDao.keepMemberships`) and then taken out,
 *      as only a live asset is in one. On the way back they are put back into those still there, and none is left kept: one left
 *      behind would refuse the asset's next way out (`recoverable_membership_02`, `_03`).
 *   1. For a Recoverable asset, where its file was (`ExternalFileDao.keepPlaces`, `dropPlaces`): the flag and that row are tied
 *      by code alone, so one transaction writes both, and on the way out before the caller forgets the file.
 *   1. Once the outermost transaction has committed, the covers: off the assets' Faces, each move kept, or back where nobody
 *      changed them meanwhile (`PersonService.restoreCovers`). Not before: the people's rows were written above, and a second
 *      write of them would break **A transaction writes a row once**. A failure is logged at ERROR and the assets stay as
 *      written, with the covers where they were. A Recoverable asset that is back also has an Edit that did not render while it
 *      was out of sight queued again.
 */
class LiveAssets(app: Altitude):
  import LiveAssets.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager

  /** Takes live assets, whose rows the caller's transaction has locked, out of the live ones by the way given */
  def leave(assets: List[Asset], how: Leaving): Unit =
    txManager.withTransaction {
      require(assets.forall(!_.isRecycled), "Only a live asset leaves the live ones")
      if assets.nonEmpty then
        val assetIds = assets.map(_.persistedId).toSet
        val out = writtenOut(assets, how)
        app.service.stats.transition(before = assets, after = if isOfRecoverable(how) then Nil else out)
        app.service.person.recycleFacesForAssets(assetIds)
        val kept = app.DAO.asset.keepMemberships(assetIds)
        app.service.album.removeAssetsFromAllAlbums(assetIds)
        app.service.location.removeAssetsFromAllLocations(assetIds)
        val places = if isOfRecoverable(how) then app.DAO.externalFile.keepPlaces(assetIds) else 0
        logger.debug(
          s"${assets.size} assets left the live ones, $how: kept $kept album and Location memberships and $places places")

        onceCommitted("move the covers off the Faces of assets that left the live ones, which are out all the same", assetIds) {
          if isOfRecoverable(how) then app.service.person.moveCoversOffRecoverable(assetIds): Unit
          else app.service.person.moveCoversOffInTrash(assetIds): Unit
        }
    }

  /**
   * Brings assets back among the live ones by the way given: assets in the Trash for the first two ways, Recoverable assets for
   * the other two, whose rows the caller's transaction has locked as such under the tree's turn. Answers which are back and which
   * stayed. An import of the content of one that commits meanwhile is a `ContentImportedMeanwhileException`, and the caller's
   * transaction must then roll back.
   */
  def rejoin(assets: List[Asset], how: Rejoining): Rejoined =
    txManager.withTransaction {
      val isRecoverable = isOfRecoverable(how)
      // The row tells no more of a Recoverable asset than this: the caller locked it as one
      require(
        assets.forall(asset => asset.isRecycled && asset.isExternal == isRecoverable),
        s"Not ${if isRecoverable then "Recoverable assets" else "assets in the Trash"}, which alone come back $how"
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
        app.service.stats.transition(before = if isRecoverable then Nil else free, after = back)
        app.service.person.restoreFacesForAssets(assetIds)
        val covers = app.service.person.takeMovedCovers(assetIds)
        val returned = app.DAO.asset.returnMemberships(assetIds)
        if isRecoverable then app.DAO.externalFile.dropPlaces(assetIds): Unit
        logger.debug(
          s"${back.size} assets are back among the live ones, $how: put back $returned album and Location memberships, with " +
            s"${covers.size} covers to give back")

        onceCommitted("give back the covers on the Faces of assets that are back among the live ones all the same", assetIds) {
          app.service.person.restoreCovers(assetIds, covers)
        }
        if isRecoverable then txManager.afterCommit(app.service.editRender.enqueueUnrendered(assetIds))
        Rejoined(back, stayed)
    }

  // The one place that tells a Recoverable asset from one in the Trash
  private def isOfRecoverable(how: Leaving | Rejoining): Boolean = how match
    case Leaving.AsRecoverable(_) | Rejoining.WithItsFile(_, _) | Rejoining.WithItsExternalFolder => true
    case Leaving.ToTrash(_) | Rejoining.OutOfTrash | Rejoining.OutOfTrashInto(_) => false

  // Writes the rows out by the way's statement, and answers them as they are then
  private def writtenOut(assets: List[Asset], how: Leaving): List[Asset] =
    val assetIds = assets.map(_.persistedId).toSet
    how match
      case Leaving.ToTrash(at) => app.DAO.asset.setRecycled(assetIds, Some(at)): Unit
      case Leaving.AsRecoverable(at) => app.DAO.asset.setRemoved(assetIds, at): Unit
    assets.map(_.copy(isRecycled = true))

  // Writes the rows back by the way's statement, and answers them as they are then
  private def writtenBack(assets: List[Asset], how: Rejoining): List[Asset] =
    val assetIds = assets.map(_.persistedId).toSet
    how match
      case Rejoining.OutOfTrash =>
        app.DAO.asset.setRecycled(assetIds, None): Unit
        assets.map(_.copy(isRecycled = false))
      case Rejoining.OutOfTrashInto(folderId) =>
        app.DAO.asset.moveTo(assetIds, folderId): Unit
        assets.map(_.copy(isRecycled = false, folderId = folderId))
      case Rejoining.WithItsFile(folderId, fileName) =>
        assets.foreach(asset => app.DAO.asset.setReturned(asset.persistedId, folderId, fileName): Unit)
        assets.map(_.copy(isRecycled = false, folderId = folderId, fileName = fileName))
      case Rejoining.WithItsExternalFolder =>
        app.DAO.asset.setRestored(assetIds): Unit
        assets.map(_.copy(isRecycled = false))

  // Which of the assets no live asset has the content of, in their order, and for each of the others the live asset that has it:
  // one that was live already, or one that comes back before it
  private def withFreeContent(assets: List[Asset]): (List[Asset], Map[String, String]) =
    val live = app.service.asset.liveWithContent(assets.map(_.checksum).toSet).map(one => one.checksum -> one.assetId).toMap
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
