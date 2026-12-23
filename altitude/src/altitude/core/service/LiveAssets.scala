package altitude.core.service

import java.time.OffsetDateTime
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.Altitude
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

/**
 * Takes assets out of a Library's live ones (`CONTEXT.md`): what every such operation of `LibraryService` owes alike, so that
 * none of it can be left out or done out of order. The operation keeps what is its own: the turn and the row locks, Permission
 * rules, folders, an External folder's memory and history, and its answer.
 *
 * The caller hands over the rows as it locked them, in the transaction that locked them. The module writes each of them once, so
 * the caller writes none of them in that transaction, and has nothing left to do once it has committed.
 *
 * The steps, in the **Lock order** (`docs/concurrency.md`): assets, stats, people, then the rows that hang off them.
 *
 *   1. The rows, by the statement of the way.
 *   1. The stats (`StatsService.transition`), from the rows as locked and as written. A Recoverable asset counts in none.
 *   1. The people: the assets' Faces leave their counts, which are of live assets alone.
 *   1. The albums and Locations: the memberships are kept aside (`AssetDao.keepMemberships`) and then taken out, as only a live
 *      asset is in one.
 *   1. For a Recoverable asset, where its file was (`ExternalFileDao.keepPlaces`): the flag and that row are tied by code alone,
 *      so one transaction writes both, and before the caller forgets the file.
 *   1. Once the outermost transaction has committed, the covers move off the assets' Faces, each move kept. Not before: the
 *      people's rows were written above, and a second write of them would break **A transaction writes a row once**. A failure is
 *      logged at ERROR and the assets stay out, their covers on those Faces.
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
        val out = written(assets, how)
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

  // The one place that tells a Recoverable asset from one in the Trash
  private def isOfRecoverable(how: Leaving): Boolean = how match
    case Leaving.AsRecoverable(_) => true
    case Leaving.ToTrash(_) => false

  // Writes the rows out by the way's statement, and answers them as they are then
  private def written(assets: List[Asset], how: Leaving): List[Asset] =
    val assetIds = assets.map(_.persistedId).toSet
    how match
      case Leaving.ToTrash(at) => app.DAO.asset.setRecycled(assetIds, Some(at)): Unit
      case Leaving.AsRecoverable(at) => app.DAO.asset.setRemoved(assetIds, at): Unit
    assets.map(_.copy(isRecycled = true))

  // Runs `action` once the outermost transaction has committed. What was committed stands whatever becomes of the action
  private def onceCommitted(what: String, assetIds: Set[String])(action: => Unit): Unit =
    txManager.afterCommit {
      try action
      catch case NonFatal(failure) => logger.error(s"Cannot $what: ${Util.inBrief(assetIds)}", failure)
    }
