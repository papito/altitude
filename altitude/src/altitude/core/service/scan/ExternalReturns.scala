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

/**
 * The files of External folders that come back. A file that a scan reads may be the file of a Recoverable asset of its External
 * folder, which keeps all that the Library held of it, and is then to take that asset back rather than be imported as a new one.
 * Whose it is, if anyone's, [[ExternalReturns.Recoverables.find]] tells, and [[ExternalReturns.take]] takes the asset back.
 */
object ExternalReturns:

  /** Whose file a file that a scan has read is, of the Recoverable assets of its External folder */
  enum Match:
    /** It has the content that the asset was made from, wherever it is in the directory */
    case ByContent(asset: Recoverable)

    /**
     * It has the asset's file name and picture (`AssetService.hasPictureOf`), with another content: the asset's file, whose tags
     * a program rewrote while it was away
     */
    case ByPicture(asset: Recoverable)

    /**
     * More than one of them has its content, or its file name and its picture, and nothing tells which it is the file of, so it
     * is none's: the IDs of those assets, sorted
     */
    case Several(assetIds: List[String])

  /**
   * The reasons that the scan's entry of the External folder history gives the files that Recoverable assets came back with: the
   * names of the [[Match]] cases they were told by, as the return writes them. Any other file of the entry brought none back
   */
  val CAME_BACK: Set[String] = Set("ByContent", "ByPicture")

  /** What came of a file that a Recoverable asset may have come back with ([[ExternalReturns.take]]) */
  enum Outcome:
    /** The asset came back with the file, by its content, or with `isByPicture` by its name and its picture */
    case Returned(assetId: String, isByPicture: Boolean)

    /** None came back with it, for the reason given, and the file is offered to the import as any new one */
    case NotReturned(why: Why)

  /**
   * Why no Recoverable asset came back with a file that may be its own, with the assets that tell it by their IDs. Each but the
   * last leaves the asset a Recoverable asset, as it was.
   */
  enum Why:
    /** More than one may, and nothing tells which: the IDs of those assets, sorted ([[Match.Several]]) */
    case Several(assetIds: List[String])

    /**
     * The asset would have a content that another asset of the Library has, `holderId`: the one it was made from, or with
     * `isNewContent` the one that the file has now, of a file with its name and its picture. Where both are taken, the one it was
     * made from is named.
     */
    case ContentTaken(assetId: String, holderId: String, isNewContent: Boolean)

    /**
     * An import of the content that the asset was made from committed its asset, `holderId`, as the asset came back, which then
     * could not (`asset_01`). None where that asset was gone again by the time it was looked for.
     */
    case ImportedMeanwhile(assetId: String, holderId: Option[String])

    /** The asset is no Recoverable asset any more, as the scan's look took it for: purged, or come back with another file */
    case NoLongerRecoverable(assetId: String)

    /** The asset that the file was taken for, none where it was taken for several */
    def takenFor: Option[String] = this match
      case Several(_) => None
      case ContentTaken(assetId, _, _) => Some(assetId)
      case ImportedMeanwhile(assetId, _) => Some(assetId)
      case NoLongerRecoverable(assetId) => Some(assetId)

  /**
   * The Recoverable assets of an External folder, as one scan looks among them for the files that it reads ([[find]]). They are
   * read once, as the first file is looked for, by `recoverable_asset_01` and of the columns that tell a file as one's own alone,
   * since a removal may have left as many of them as a directory has files. Where the External folder has none, the first look
   * asks that of the index and reads nothing more, however many assets the External folder has.
   *
   * So a scan that looks for no file asks nothing, and every look of a scan is among what its first one read: an asset that came
   * back or was purged since is still among them, and whatever takes one back asks again whether it is recoverable.
   */
  final class Recoverables(app: Altitude, externalFolderId: String):
    // By the content each was made from, and by the key of its file name, which is what a file is told by
    private lazy val (byContent, byName) =
      val all = app.txManager.asReadOnly {
        val dao = app.DAO.externalFile
        if dao.hasRecoverable(externalFolderId) then dao.recoverableOf(externalFolderId) else Nil
      }
      (all.groupBy(_.checksum), all.groupBy(asset => NameKey.of(asset.fileName)))

    /**
     * Whose file the file that the scan has read is, of these assets, if anyone's: first by the content that each was made from,
     * then by its file name and its picture, which a file whose tags a program rewrote while it was away has kept. The picture is
     * no proof by itself, as another frame of a burst may have it, so it is asked only of the assets with the file's name
     * (`NameKey`), and the file is decoded once for all of them. A file that was renamed and rewritten both is no asset's. One
     * that cannot be read for its picture is an `IOException`.
     */
    def find(file: AssetWithData): Option[Match] =
      byContent.getOrElse(file.asset.checksum, Nil) match
        case List(asset) => Some(Match.ByContent(asset))
        case Nil =>
          val named = byName.getOrElse(NameKey.of(file.asset.fileName), Nil)
          // With no asset of its name, nothing of the file is read
          val pictures = app.service.asset.picturesOf(file, named.map(_.picture)).toSet
          named.filter(asset => pictures.contains(asset.picture)) match
            case Nil => None
            case List(asset) => Some(Match.ByPicture(asset))
            case several => Some(Match.Several(several.map(_.assetId).sorted))
        case several => Some(Match.Several(several.map(_.assetId).sorted))

/**
 * Takes Recoverable assets back with their files, as a scan reads a new file and before it offers that to the import
 * (`ExternalScan`). It cannot wait for the import's completion: by then a new asset has the content, with Faces of its own, and a
 * Library has one live asset of a content (`asset_01`).
 *
 * Each return is a transaction of its own under the tree's turn, as a completion is, and is in no Import, as a move is not. The
 * scan counts its returns ([[ExternalRun.returned]]).
 *
 * A file that may be the file of a Recoverable asset brings none back, and is offered to the import as any new file, where
 * ([[ExternalReturns.Why]]):
 *   - more than one Recoverable asset of the External folder has its content, or its name and its picture;
 *   - another asset of the Library has a content that the asset would have: the one it was made from, or the one that a file with
 *     its name and picture has now. Whatever has it: an asset of the same External folder whose file was rewritten with it, an
 *     asset of another, an upload. The file is then a duplicate of that asset, or a new asset where only the content that the
 *     asset was made from is taken;
 *   - an import of the content that the asset was made from committed its asset as the asset came back;
 *   - the asset is no Recoverable asset any more: it came back with another file of the scan, or was purged meanwhile.
 *
 * The asset then stays as it is until it is purged, unless a later scan reads a file that brings it back: a file that is a
 * duplicate is read again once no asset has its content, and the daily purge waits while such a file waits for that, of the
 * content that the asset was made from or of its name (`Losses.whyOpen`). A file that is no Recoverable asset's is a new asset,
 * and nothing is told of the asset it may have been: one with the picture of an asset under another name, as another frame of a
 * burst may have it; one that was renamed and rewritten both; and one in another External folder, as a scan looks among the
 * Recoverable assets of its own alone, and no index finds those of a Library by their content.
 */
class ExternalReturns(app: Altitude, history: ExternalHistory):
  import ExternalReturns.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager

  /**
   * Has the Recoverable asset that the file was found to be the file of come back with it
   * (`ExternalAssetService.returnExternalAsset`), and answers whether it did, or why not: then the file is to go to the import as
   * today. One file that two or more assets may be the file of is none's. Of a file with the asset's content, the file becomes
   * its original as an import's does. Of one with its name and picture, the file is remembered changed to that picture, and the
   * scans refresh the asset from it as from any file that was rewritten so: a still image keeps its Faces, and a Video's are
   * detected anew.
   *
   * It is refused, as a completion is, where the file is not as the walk found it any more (`FileChangedException`), and where
   * the External folder was paused, removed or led to another directory meanwhile (`ExternalFolderClosedException`). The asset
   * then stays as it is, and the file is for a later scan.
   *
   * The returns of the scan are one entry of the External folder history, which the first of them opens ([[recordOf]]): each file
   * that an asset came back with is added in the transaction of its return, with how it was told, and each that brought none back
   * in a transaction of its own, with why.
   */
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

  /**
   * Adds the file to the scan's entry of the External folder history, in the caller's transaction, or opens the entry with it
   * where the scan has none yet: the entry is the scan's once that commits, so a return that rolls back leaves the next one to
   * open it. The scan takes one file at a time, so no two open one.
   */
  private def recordOf(run: ExternalRun, file: Found, assetId: Option[String], reason: Option[ExternalHistoryReason]): Unit =
    val listed = List(Listed(file.relPath, assetId, reason))
    run.returnsEntry.get match
      case Some(entryId) => history.addTo(entryId, listed)
      case None =>
        val entryId = history.record(run.read.id, ExternalHistoryKind.Returned, None, files = listed)
        txManager.afterCommit(run.returnsEntry.set(Some(entryId)))

  /**
   * Says how many assets came back with the files of the scan, and with how many files that may be theirs some stay Recoverable
   * assets, if any, once it has read them all
   */
  def tell(run: ExternalRun): Unit =
    val (returned, notReturned) = (run.returned.get, run.notReturned.get)
    if returned > 0 then logger.info(s"$returned Recoverable assets of ${run.read.named} came back with their files")
    if notReturned > 0 then
      logger.info(
        s"Recoverable assets of ${run.read.named} did not come back with $notReturned files that may be theirs, " +
          "which are offered to the import")

  /**
   * The return as a completion is made, in the **Lock order**: the file is asked to be as it was read before the transaction, and
   * the External folder to take files in it, under the tree's turn. Then the asset is locked while it is a Recoverable asset, and
   * the contents that it would have are asked to be free under those locks, before a folder is made for it: the one it was made
   * from, which it keeps until it is refreshed, and the `newContent` of a file with its picture, which nothing else checks:
   * `asset_01` guards only the content that the asset keeps. An import of the asset's content that commits after that fails the
   * return (`ContentImportedMeanwhileException`).
   *
   * Not so an import of the `newContent`, which the asset takes only as it is refreshed: one that commits its asset after the
   * contents were asked stands, and the scans then take the file as they take an original rewritten with another asset's content,
   * its asset keeping the content it was made from (`Losses.toAccept`).
   */
  private def returned(
      run: ExternalRun,
      file: Found,
      described: AssetWithData,
      by: Match,
      found: Recoverable,
      newContent: Option[String]): Outcome =
    val assetId = found.assetId
    val source = sourceOf(run.externalFolder, file, described.path)
    // Not in the transaction, which would stay open while it waits for a directory that hangs
    app.service.externalFolder.requireAsRead(source)
    val mirrored = run.mirrored
    try
      txManager.withTransaction {
        app.service.externalFolder.requireOpenFor(source)
        app.service.asset.lockRecoverable(assetId) match
          case None => Outcome.NotReturned(Why.NoLongerRecoverable(assetId))
          case Some(asset) =>
            // The holder of the content that the asset was made from first, where both are taken
            app.service.asset.liveWithContent(Set(asset.checksum) ++ newContent).sortBy(_.checksum != asset.checksum) match
              case holder :: _ =>
                Outcome.NotReturned(Why.ContentTaken(assetId, holder.assetId, isNewContent = holder.checksum != asset.checksum))
              case Nil =>
                val back = app.service.externalAsset.returnExternalAsset(asset, run.externalFolder, file.relPath, mirrored)
                app.service.externalFolder.linkReturned(source, back, newContent)
                recordOf(run, file, Some(assetId), Some(ExternalHistoryReason(by.productPrefix)))
                Outcome.Returned(assetId, isByPicture = newContent.isDefined)
      }
    catch
      // The import has committed by then, so its asset has the content now
      case _: ContentImportedMeanwhileException =>
        val holder = app.service.asset.liveWithContent(Set(found.checksum)).headOption.map(_.assetId)
        Outcome.NotReturned(Why.ImportedMeanwhile(assetId, holder))

  // What the log says of it: a return, and a file with which assets stay Recoverable assets, are counted for the scan's lines, and
  // each is told by the assets' IDs and the file's path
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
