package altitude.core.service

import java.sql.SQLException
import java.time.LocalDateTime
import java.time.OffsetDateTime
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.ContentImportedMeanwhileException
import altitude.core.dao.AssetDao
import altitude.core.dao.AssetVersionDao
import altitude.core.dao.ExternalFileDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.transactions.TransactionManager
import altitude.core.util.StackRule
import altitude.core.util.StackRule.Place
import altitude.core.util.Util

object LiveAssets:

  enum Leaving:
    case ToTrash(at: OffsetDateTime)

    case BackToTrash(former: List[Asset], recycledAt: Map[String, LocalDateTime])

    case AsRecoverable(at: OffsetDateTime)

  enum Rejoining:
    case OutOfTrash

    case OutOfTrashInto(folderId: String)

    case WithItsFile(folderId: String, fileName: String)

    case WithItsExternalFolder

  case class Rejoined(back: List[Asset], stayed: Map[String, String])

class LiveAssets(
    txManager: TransactionManager,
    assetDao: AssetDao,
    assetVersionDao: AssetVersionDao,
    externalFileDao: ExternalFileDao,
    assetService: AssetService,
    statsService: StatsService,
    personService: PersonService,
    albumService: AlbumService,
    locationService: LocationService,
    editRenderService: EditRenderService):
  import LiveAssets.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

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
        assetDao.setStackPrimaries(pointers, pointers.keySet.intersect(leavingSequence)): Unit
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

  private def isOfRecoverable(how: Leaving | Rejoining): Boolean = how match
    case Leaving.AsRecoverable(_) | Rejoining.WithItsFile(_, _) | Rejoining.WithItsExternalFolder => true
    case Leaving.ToTrash(_) | Leaving.BackToTrash(_, _) | Rejoining.OutOfTrash | Rejoining.OutOfTrashInto(_) => false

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

  private def withFreeContent(assets: List[Asset]): (List[Asset], Map[String, String]) =
    val versions = assetVersionDao.getChecksums(assets.map(_.persistedId).toSet)
    def contentsOf(asset: Asset) = versions.getOrElse(asset.persistedId, Set.empty) + asset.checksum
    val live = assetService.liveWithContent(assets.flatMap(contentsOf).toSet).map(one => one.checksum -> one.assetId).toMap
    val (free, stayed, _) = assets.foldLeft((List.empty[Asset], Map.empty[String, String], live)) {
      case ((free, stayed, holders), asset) =>
        val contents = contentsOf(asset)
        contents.flatMap(holders.get).headOption match
          case Some(holder) => (free, stayed + (asset.persistedId -> holder), holders)
          case None => (asset :: free, stayed, holders ++ contents.map(_ -> asset.persistedId))
    }
    (free.reverse, stayed)

  private def refusingAContentImportedMeanwhile[T](write: => T): T =
    try write
    catch
      case ex: SQLException if BaseDao.violates(ex, AssetDao.LIVE_CHECKSUM_INDEX) =>
        logger.info(s"An asset with the content of one coming back among the live ones was imported meanwhile: ${ex.getMessage}")
        throw ContentImportedMeanwhileException()

  private def onceCommitted(what: String, assetIds: Set[String])(action: => Unit): Unit =
    txManager.afterCommit {
      try action
      catch case NonFatal(failure) => logger.error(s"Cannot $what: ${Util.inBrief(assetIds)}", failure)
    }
