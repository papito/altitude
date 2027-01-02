package altitude.core.service.scan

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Altitude
import altitude.core.ContentImportedMeanwhileException
import altitude.core.dao.ExternalFileDao.Recoverable
import altitude.core.models.AssetWithData
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.ExternalHistoryReason
import altitude.core.service.ExternalOriginals.sourceOf
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.ExternalHistory.Listed
import altitude.core.service.scan.ExternalHistory.why
import altitude.core.transactions.TransactionManager
import altitude.core.util.NameKey

object ExternalReturns:

  enum Match:
    case ByContent(asset: Recoverable)

    case ByPicture(asset: Recoverable)

    case Several(assetIds: List[String])

  val CAME_BACK: Set[String] = Set("ByContent", "ByPicture")

  enum Outcome:
    case Returned(assetId: String, isByPicture: Boolean)

    case NotReturned(why: Why)

  enum Why:
    case Several(assetIds: List[String])

    case ContentTaken(assetId: String, holderId: String, isNewContent: Boolean)

    case ImportedMeanwhile(assetId: String, holderId: Option[String])

    case NoLongerRecoverable(assetId: String)

    def takenFor: Option[String] = this match
      case Several(_) => None
      case ContentTaken(assetId, _, _) => Some(assetId)
      case ImportedMeanwhile(assetId, _) => Some(assetId)
      case NoLongerRecoverable(assetId) => Some(assetId)

  final class Recoverables(app: Altitude, externalFolderId: String):
    private lazy val (byContent, byName) =
      val all = app.txManager.asReadOnly {
        val dao = app.DAO.externalFile
        if dao.hasRecoverable(externalFolderId) then dao.recoverableOf(externalFolderId) else Nil
      }
      (all.groupBy(_.checksum), all.groupBy(asset => NameKey.of(asset.fileName)))

    def find(file: AssetWithData): Option[Match] =
      byContent.getOrElse(file.asset.checksum, Nil) match
        case List(asset) => Some(Match.ByContent(asset))
        case Nil =>
          val named = byName.getOrElse(NameKey.of(file.asset.fileName), Nil)
          val pictures = app.service.asset.picturesOf(file, named.map(_.picture)).toSet
          named.filter(asset => pictures.contains(asset.picture)) match
            case Nil => None
            case List(asset) => Some(Match.ByPicture(asset))
            case several => Some(Match.Several(several.map(_.assetId).sorted))
        case several => Some(Match.Several(several.map(_.assetId).sorted))

class ExternalReturns(app: Altitude, history: ExternalHistory):
  import ExternalReturns.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager

  def take(run: ExternalRun, file: Found, described: AssetWithData, found: Match): Outcome =
    val outcome = found match
      case Match.Several(assetIds) => Outcome.NotReturned(Why.Several(assetIds))
      case Match.ByContent(asset) => returned(run, file, described, found, asset, newContent = None)
      case Match.ByPicture(asset) => returned(run, file, described, found, asset, Some(described.asset.checksum))
    outcome match
      case Outcome.NotReturned(notBack) => txManager.withTransaction(recordOf(run, file, notBack.takenFor, why(notBack)))
      case Outcome.Returned(_, _) =>
    told(run, file, outcome)
    outcome

  private def recordOf(run: ExternalRun, file: Found, assetId: Option[String], reason: Option[ExternalHistoryReason]): Unit =
    val listed = List(Listed(file.relPath, assetId, reason))
    run.returnsEntry.get match
      case Some(entryId) => history.addTo(entryId, listed)
      case None =>
        val entryId = history.record(run.read.id, ExternalHistoryKind.Returned, None, files = listed)
        txManager.afterCommit(run.returnsEntry.set(Some(entryId)))

  def tell(run: ExternalRun): Unit =
    val (returned, notReturned) = (run.returned.get, run.notReturned.get)
    if returned > 0 then logger.info(s"$returned Recoverable assets of ${run.read.named} came back with their files")
    if notReturned > 0 then
      logger.info(
        s"Recoverable assets of ${run.read.named} did not come back with $notReturned files that may be theirs, " +
          "which are offered to the import")

  private def returned(
      run: ExternalRun,
      file: Found,
      described: AssetWithData,
      by: Match,
      found: Recoverable,
      newContent: Option[String]): Outcome =
    val assetId = found.assetId
    val source = sourceOf(run.externalFolder, file, described.path)
    app.service.externalFolder.requireAsRead(source)
    val mirrored = run.mirrored
    try
      txManager.withTransaction {
        app.service.externalFolder.requireOpenFor(source)
        app.service.asset.lockRecoverable(assetId) match
          case None => Outcome.NotReturned(Why.NoLongerRecoverable(assetId))
          case Some(asset) =>
            app.service.asset.liveWithContent(Set(asset.checksum) ++ newContent).sortBy(_.checksum != asset.checksum) match
              case holder :: _ =>
                Outcome.NotReturned(Why.ContentTaken(assetId, holder.assetId, isNewContent = holder.checksum != asset.checksum))
              case Nil =>
                val removedAt = app.DAO.asset.getRecycledAt(Set(assetId)).get(assetId)
                val back = app.service.externalAsset.returnExternalAsset(asset, run.externalFolder, file.relPath, mirrored)
                app.service.externalFolder.linkReturned(source, back, newContent)
                removedAt.foreach(app.DAO.externalFolder.takeFromRemoval(run.read.id, _): Unit)
                recordOf(run, file, Some(assetId), Some(ExternalHistoryReason(by.productPrefix)))
                Outcome.Returned(assetId, isByPicture = newContent.isDefined)
      }
    catch
      case _: ContentImportedMeanwhileException =>
        val holder = app.service.asset.liveWithContent(Set(found.checksum)).headOption.map(_.assetId)
        Outcome.NotReturned(Why.ImportedMeanwhile(assetId, holder))

  private def told(run: ExternalRun, file: Found, outcome: Outcome): Unit =
    val named = run.read.named
    def stays(assetId: String, why: String): Unit =
      run.notReturned.incrementAndGet(): Unit
      logger.debug(s"Asset [$assetId] of $named stays a Recoverable asset: $why")

    outcome match
      case Outcome.Returned(assetId, isByPicture) =>
        run.returned.incrementAndGet(): Unit
        val by = if isByPicture then "its name and its picture" else "its content"
        logger.debug(s"Asset [$assetId] of $named came back with ${file.logged}, by $by")
      case Outcome.NotReturned(Why.Several(assetIds)) =>
        run.notReturned.incrementAndGet(): Unit
        logger.debug(
          s"Assets [${assetIds.mkString(", ")}] of $named stay Recoverable assets: ${file.logged} may be the file of each")
      case Outcome.NotReturned(Why.ContentTaken(assetId, holderId, isNewContent)) =>
        val content = if isNewContent then s"${file.logged} has now" else "it was made from"
        stays(assetId, s"asset [$holderId] has the content that $content")
      case Outcome.NotReturned(Why.ImportedMeanwhile(assetId, holderId)) =>
        val imported = holderId.fold("an asset")(id => s"asset [$id]")
        stays(assetId, s"$imported of its content was imported as it came back with ${file.logged}")
      case Outcome.NotReturned(Why.NoLongerRecoverable(assetId)) =>
        logger.debug(s"Asset [$assetId] of $named was no Recoverable asset any more as ${file.logged} was read")
