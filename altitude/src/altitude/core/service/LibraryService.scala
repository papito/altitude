package altitude.core.service

import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.OffsetDateTime
import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Source
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec
import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.duration.Duration
import scala.util.control.NonFatal

import altitude.core.{ Const => _, _ }
import altitude.core.ImportDestinationException.Why
import altitude.core.models._
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineTypes.TAssetOrInvalidWithContext
import altitude.core.pipeline.sinks.AssetSeqOutputSink
import altitude.core.service.LiveAssets.Leaving
import altitude.core.service.LiveAssets.Rejoined
import altitude.core.service.LiveAssets.Rejoining
import altitude.core.service.filestore.FileStoreService
import altitude.core.transactions.TransactionManager
import altitude.core.util.BoundingBox
import altitude.core.util.GroupedSearchResult
import altitude.core.util.Query
import altitude.core.util.QueryResult
import altitude.core.util.RelPath
import altitude.core.util.SearchCursor
import altitude.core.util.SearchQuery
import altitude.core.util.SearchResult
import altitude.core.util.Sha256
import altitude.core.util.StackRule
import altitude.core.util.StackRule.Place
import altitude.core.util.TriageSubset
import altitude.core.util.Util

/** Operations on the library as a whole that span several services, above `AssetService` and its peers */
object LibraryService:
  private val SUPPORTED_MEDIA_TYPES: Set[String] = Set(
    "image",
    "video",
    "x-none" // used by tests to force empty preview data
  )

  // How many times a completion runs in all while PostgreSQL ends it as a deadlock's victim: a failed completion discards the
  // asset and fails its file, so a deadlock a lock-order bug lets through is run again rather than cost the import
  private[service] val COMPLETION_ATTEMPTS = 3

  /** The names that folders have for directories of these names */
  private def mirroredNames(directories: Seq[String]): List[String] =
    directories.map(Util.withControlCharactersReplaced).toList

  /**
   * The folders that mirror the directories, each by the names on the way to it, with every one above them, which may have no
   * file of its own
   */
  def mirrored(directories: Set[List[String]]): Set[List[String]] = directories.flatMap(mirroredNames(_).inits)

class LibraryService(val app: Altitude):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  protected val txManager: TransactionManager = app.txManager
  private val liveAssets = LiveAssets(app)

  def checkMediaType(asset: Asset): Unit = if !isSupported(asset) then throw UnsupportedMediaTypeException(asset)

  /** Whether an import takes a file of the asset's type */
  def isSupported(asset: Asset): Boolean = LibraryService.SUPPORTED_MEDIA_TYPES.contains(asset.assetType.mediaType)

  /** Stages a copy of the file to import and describes it; see [[fileToAsset]] */
  def convImportAsset2dataAsset(importAsset: ImportAsset): AssetWithData =
    fileToAsset(importAsset.fileName, app.service.staging.stageCopy(importAsset.path))

  /**
   * The asset of a file, staged or an External folder's where it is: its media type by content, its SHA-256 checksum, its size,
   * and the context account as owner. The file is only read; a staged one is the pipeline's from here.
   */
  def fileToAsset(fileName: String, file: Path): AssetWithData =
    assetOf(
      fileName,
      file,
      checksum = Sha256.hex(file),
      assetType = app.service.metadataExtractor.detectAssetType(file),
      sizeBytes = Files.size(file))

  /** [[fileToAsset]] of a file that was read before, by what it had then */
  def assetOf(fileName: String, file: Path, checksum: String, assetType: AssetType, sizeBytes: Long): AssetWithData =
    val importer = RequestContext.getAccount
    val asset = Asset(
      ownerUserId = importer.persistedId,
      originalOwner = AccountSnapshot.of(importer),
      fileName = fileName,
      checksum = checksum,
      assetType = assetType,
      sizeBytes = sizeBytes,
      isTriaged = true,
      folderId = ""
    )
    AssetWithData(asset, file)

  def addImportAsset(importAsset: ImportAsset): Asset =
    logger.debug(s"Importing asset '$importAsset'")
    val dataAssetIn = convImportAsset2dataAsset(importAsset)
    addAsset(dataAssetIn)

  def addAsset(dataAsset: AssetWithData): Asset =
    val pipelineContext =
      PipelineContext(RequestContext.getRepository, Some(RequestContext.getAccount), RequestContext.permissions.value)
    val source: Source[(AssetWithData, PipelineContext), NotUsed] = Source.single((dataAsset, pipelineContext))
    val pipelineResFuture: Future[Seq[TAssetOrInvalidWithContext]] = app.service.importPipeline.run(source, AssetSeqOutputSink())

    val result: Seq[TAssetOrInvalidWithContext] = Await.result(pipelineResFuture, Duration.Inf)

    result.head match {
      case (Left(assetOut), _) => assetOut
      case (Right(invalid), _) => throw invalid.cause.failure
    }

  /**
   * The index stage: persists the asset and writes its Search document, together. The importer record is rebuilt from the account
   * as stored now (`UserService.lockImporter`), not at upload, so an account change made while the file waited is in it, and one
   * made meanwhile waits and rewrites it; an account gone or deactivated by then fails the file.
   */
  def persistAndIndex(asset: Asset): Asset =
    txManager.withTransaction {
      val importer = app.service.user.lockImporter(asset.ownerUserId)
      val persisted = app.service.asset.add(asset.copy(originalOwner = AccountSnapshot.of(importer)))
      app.service.search.indexAsset(persisted)
      logger.trace(s"Persisted and indexed asset [${persisted.persistedId}]")
      persisted
    }

  /**
   * The completion stage, in one transaction: marks the asset complete (with its Image quality and perceptual hash), places it,
   * counts it and settles its Import file as imported, so the record says imported exactly when the asset is complete. Without a
   * destination the asset stays in Triage, in its burst's Sequence if any, or is sorted into the root folder where the Library
   * has Triage off; with one it is sorted on arrival ([[sortInto]]). A lost destination or an uncreatable folder fails it with
   * `ImportDestinationException`, a drop that creates nothing and is never a duplicate. An asset that never gets here is
   * discarded at startup, so it is never counted. A completion PostgreSQL ends as a deadlock's victim runs again in a transaction
   * of its own (`TransactionManager.withTransactionRetryingDeadlocks`).
   *
   * A file of an External folder is sorted into the folder that mirrors its directory, which its asset and the folder then say
   * they are in, and is remembered as the asset's original. It fails when it changed while it was read (`FileChangedException`),
   * which is asked before the transaction, so that none waits for a slow directory; and when the External folder was paused,
   * removed or led to another directory meanwhile (`ExternalFolderClosedException`).
   */
  def completeImport(asset: Asset, origin: Option[ImportOrigin] = None): Asset =
    val external = origin.flatMap(_.external)
    external.foreach(app.service.externalFolder.requireAsRead)
    txManager.withTransactionRetryingDeadlocks(
      s"The completion of asset [${asset.persistedId}]",
      LibraryService.COMPLETION_ATTEMPTS) {
      // The asset's owner, its importer too, before its row: a rename or a delete of the account locks the account and then
      // rewrites its assets in ID order, this one among them, while the completion locks its burst's frames after its own row
      app.service.user.shareLock(asset.ownerUserId)
      // The owner as stored once that turn is taken: an account deleted while the file went through the pipeline has handed its
      // assets, this one among them, to the Admin who deleted it, and the Sequence pairs frames of the owner the row holds. That
      // one is share-locked too, before the row: the placement writes the row a second time, which share-locks the owner it
      // names, and a delete of that Admin holds them while it waits for the row
      @tailrec def lockedOwner(locked: String): String =
        val owner = app.DAO.asset.getOwner(asset.persistedId).getOrElse(locked)
        if owner == locked then owner
        else
          app.service.user.shareLock(owner)
          lockedOwner(owner)
      val completed = app.service.asset.markAsCompleted(asset.copy(ownerUserId = lockedOwner(asset.ownerUserId)))
      external.foreach(app.service.externalFolder.requireOpenFor)
      val destination = origin.flatMap(o => app.service.imports.destinationOf(o.importFileId).map((_, o.folderPath)))
      val placed = destination match
        case Some((folder, folderPath)) => sortInto(completed, folder, folderPath, external.map(_.externalFolderId))
        case None if completed.isTriaged && !hasTriage =>
          app.service.folder.lockTree()
          val rootFolder: Folder = app.service.folder.getById(RequestContext.getRepository.rootFolderId)
          sortInto(completed, rootFolder, folderPath = Nil, externalFolderId = None)
        case None => app.service.sequence.assign(completed)
      app.service.stats.addAsset(placed)
      external.foreach(app.service.externalFolder.linkOriginal(_, placed))
      origin.foreach(o => app.service.imports.settle(o.importFileId, ImportOutcome.Imported, assetId = asset.id))
      logger.trace(s"Import of asset [${asset.persistedId}] complete")
      txManager.afterCommit(app.service.faceScan.startFor(asset))
      if placed.isTriaged then endTriageIfOffAfterCommit()
      placed
    }

  /**
   * Sorts a just-completed asset into the folder `folderPath` names under `destination` (`FolderService.ensurePath`, which takes
   * the folder and every folder above it into Browse), out of Triage and so in no Sequence. A directory's name may hold control
   * characters, which the folder rule refuses: each is replaced by U+FFFD (`Util.withControlCharactersReplaced`, as an Import's
   * shown name is), so the file lands in a folder of the cleaned name rather than fail for its directory's. It does fail under a
   * name that an External folder has there, which takes no file of an import: the reason says so. Such a file is refused before
   * it is read (`ImportService.externalInTheWay`), so one that fails here had the name taken while it was imported. That is asked
   * again here, before any folder is made: the completion holds the tree's turn, which an External folder's add and rename take
   * too, so `ensurePath` then meets no such name.
   */
  private def sortInto(asset: Asset, destination: Folder, folderPath: Seq[String], externalFolderId: Option[String]): Asset =
    if externalFolderId.isEmpty then
      app.service.imports
        .externalInTheWay(destination.id, folderPath)
        .foreach(reason => throw ImportDestinationException(Why.ExternalInTheWay, reason))

    val names = LibraryService.mirroredNames(folderPath)
    val folder =
      try app.service.folder.ensurePath(destination.persistedId, names, externalFolderId)
      catch
        case refused: ValidationException => throw uncreatable(refused.message)
        // A name that was taken meanwhile past the turn-taking, or that the root holds. Never left a DuplicateException, which
        // would settle the file as a duplicate of content in the Library
        case taken: DuplicateException =>
          throw uncreatable(taken.message.getOrElse(altitude.core.Const.Msg.Err.FOLDER_NAME_TAKEN))

    val place = Map[String, Any](FieldConst.Asset.FOLDER_ID -> folder.persistedId, FieldConst.Asset.IS_TRIAGED -> false)
    val external = externalFolderId.map(FieldConst.Asset.EXTERNAL_FOLDER_ID -> _)
    app.service.asset.updateById(asset.persistedId, place ++ external): Unit
    logger.debug(s"Sorted asset [${asset.persistedId}] into folder [${folder.persistedId}]")
    asset.copy(folderId = folder.persistedId, externalFolderId = externalFolderId, isTriaged = false)

  /** The failure of a completion whose folder cannot be created, for the reason given */
  private def uncreatable(reason: String) =
    ImportDestinationException(Why.Uncreatable, altitude.core.Const.Msg.Err.DESTINATION_FOLDER_NAME.format(reason))

  /**
   * The last stage of a refresh, in one transaction: has the External asset whose original was rewritten be what an import would
   * make of the file as it is now. The asset stays the one it is, and only what is read off a file is written anew
   * (`AssetDao.setOfFile`), with its Preview, its bytes in the stats, its edited images, which are rendered again, and its Faces,
   * unless the file has the same picture (`AssetRefresh`). What a user has given it stays: its albums, Locations, metadata
   * values, Edit and shifted capture date. So does its Search document, which holds nothing of the file but its name. In the same
   * transaction the file is remembered as of the content it has (`ExternalFolderService.setRefreshed`).
   *
   * It is a drop that changes nothing where the file changed or went since it was read (`FileChangedException`) or the asset did;
   * where the External folder takes no more files (`ExternalFolderClosedException`); and where another asset of the Library has
   * come to have the content (`DuplicateException`).
   *
   * The Preview of the new content was stored before (`AssetService.addPreview`) beside the one that the asset has. The commit
   * makes it the asset's, as the content is, and the other is deleted after that. That one cannot be current again by then: one
   * refresh of an asset runs at a time (`FilesInFlight`). The images of the new Faces are stored before the transaction too
   * (`FaceRecognitionService.withImages`), and those of the former Faces deleted after it.
   *
   * The locks are those of a library operation (**Lock order**): the tree's turn, the asset, the stats, then the people.
   */
  def completeRefresh(dataAsset: AssetWithData): Asset =
    val file = refreshOf(dataAsset)
    app.service.externalFolder.requireAsRead(file)
    val upright = Option.when(dataAsset.asset.isStillImage)(app.service.asset.uprightSize(dataAsset))

    dataAsset.detectedFaces match
      case Some(detected) =>
        app.service.faceRecognition.withImages(dataAsset.asset.persistedId, detected) {
          faces => recordRefresh(dataAsset, upright, Some(faces))
        }
      case None => recordRefresh(dataAsset, upright, faces = None)

  private def refreshOf(dataAsset: AssetWithData): ImportOrigin.Source.External =
    dataAsset.refresh.map(_.file).getOrElse(throw IllegalStateException(s"No refresh: $dataAsset"))

  /** The transaction of [[completeRefresh]]. `faces` are the new ones, whose images are stored; none where the asset keeps its. */
  private[core] def recordRefresh(dataAsset: AssetWithData, upright: Option[(Int, Int)], faces: Option[List[Face]]): Asset =
    val file = refreshOf(dataAsset)
    val fresh = dataAsset.asset
    val assetId = fresh.persistedId
    txManager.withTransactionRetryingDeadlocks(s"The refresh of asset [$assetId]", LibraryService.COMPLETION_ATTEMPTS) {
      app.service.externalFolder.requireOpenFor(file)
      val stored = app.DAO.asset.lockCompleted(Set(assetId)).headOption.getOrElse(throw FileChangedException())
      val isShifted = stored.originalCreatedAtSource.contains(CaptureDateSource.Shifted)
      val refreshed = app.service.asset.setOfFile(
        if isShifted then
          fresh.copy(originalCreatedAt = stored.originalCreatedAt, originalCreatedAtSource = stored.originalCreatedAtSource)
        else fresh)
      app.service.stats.transition(before = List(stored), after = List(stored.copy(sizeBytes = fresh.sizeBytes)))
      faces.foreach(app.service.faceRecognition.replaceFaces(refreshed, _))
      app.service.assetEdit.originalReplaced(assetId, upright)
      app.service.externalFolder.setRefreshed(file, fresh)
      txManager.afterCommit(app.service.faceScan.startFor(fresh))
      if stored.contentKey != refreshed.contentKey then
        txManager.afterCommit(app.service.asset.deleteImages(assetId, List(AssetImage.Preview(stored.contentKey))))
      refreshed
    }

  /**
   * Undoes what an asset's import wrote, for an asset the pipeline dropped or a crash cut off; nothing for one never persisted or
   * already complete. In one transaction it locks the asset's row while it is unfinished, then the people of its faces (assets
   * before people, **Lock order**), so a face another import gives one of them meanwhile keeps that person; moves covers off its
   * faces as a purge does; gives back its face counts; and marks it for purging, so that its content can be imported again at
   * once. Its files go after the commit, and its row last. Stats need nothing: an asset counts once its import completes.
   *
   * With `mayStillArrive` an upload of one of its files has failed, which the Object store may finish all the same after they are
   * deleted. The row then stays, for a later purge to look for them once more ([[requeuePurgePending]]). With `keepsFiles` its
   * files stay, and its row goes at once, so that no later purge finds them by it.
   */
  def discardImport(asset: Asset, mayStillArrive: Boolean = false, keepsFiles: Boolean = false): Unit =
    asset.id.foreach {
      assetId =>
        txManager.withTransaction {
          if app.service.asset.lockUnfinished(assetId) then
            app.service.person.moveCoversOff(Set(assetId))
            app.service.person.recycleFacesForAssets(Set(assetId))
            val marked = Map(FieldConst.Asset.IS_RECYCLED -> true, FieldConst.Asset.IS_PURGED -> true)
            app.service.asset.updateById(assetId, marked): Unit
            if keepsFiles then deletePurgedAsset(assetId)
            else txManager.afterCommit(purgeDiscarded(assetId, mayStillArrive))
        }
    }

  /** Where a file cannot be deleted, as in an outage of its Object store, the asset is left for [[requeuePurgePending]] too */
  private def purgeDiscarded(assetId: String, mayStillArrive: Boolean): Unit =
    val deletes = List(
      () => app.service.person.purgeFaceFiles(app.service.person.getAllAssetFaces(assetId)),
      () => app.service.fileStore.purgeAssetById(assetId))
    try
      FileStoreService.deleteEach(deletes)(_())
      if mayStillArrive then
        logger.debug(s"Asset [$assetId] of a discarded import stays marked for purging, as an upload may still arrive")
      else
        deletePurgedAsset(assetId)
        logger.debug(s"Discarded the import of asset [$assetId]")
    catch
      case failure: StorageException =>
        logger.warn(
          s"Asset [$assetId] of a discarded import stays marked for purging, because some of its files could not be deleted. " +
            failure.msg)
      case _: NotFoundException => logger.debug(s"The purge queue has deleted the discarded import of asset [$assetId]")

  def query(query: Query): QueryResult[Asset] =
    txManager.asReadOnly {
      val folderId = query.params.get(FieldConst.Asset.FOLDER_ID).asInstanceOf[Option[String]]

      val _query: Query =
        if folderId.isDefined then
          val allFolders = app.service.folder.getChildrenRecursive(rootId = folderId.get)
          val allFolderIds = (folderId.get :: allFolders.map(_.persistedId)).toSet

          query.add(FieldConst.Asset.FOLDER_ID -> Query.IN(allFolderIds.asInstanceOf[Set[Any]]))
        else query

      app.service.asset.query(_query)
    }

  /** A flat page, continued by cursor ([[continued]]) */
  def search(query: SearchQuery): SearchResult =
    continued(query)(app.service.search.search)

  /** The exact number of assets that an operation on everything a search matches takes now, scoped like `search` */
  def count(query: SearchQuery): Int = countTaken(query).taken

  /**
   * What [[count]] counts, and how many of it the matches hide in their Stacks, both read from one snapshot. With `among` only
   * the hidden assets that it finds are taken, as a removal takes those of its album or Location.
   */
  def countTaken(query: SearchQuery, among: Option[SearchQuery] = None): BatchCounts =
    txManager.asReadOnly {
      val scoped = app.service.search.withResolvedScope(query)
      val hidden = app.service.search.countHidden(scoped, among)
      BatchCounts(taken = app.service.search.count(scoped) + hidden, hidden = hidden)
    }

  /**
   * What an operation that leaves External assets where they are, a move or a recycle, would take now of everything a search
   * matches, and how many External ones it would leave, both exact and read from one snapshot, scoped like `count`
   */
  def countManaged(query: SearchQuery): BatchCounts =
    txManager.asReadOnly {
      val search = app.service.search
      val scoped = search.withResolvedScope(query)
      val (external, hiddenExternal) = (search.countExternal(scoped), search.countHidden(scoped, externalOnly = true))
      val hidden = search.countHidden(scoped) - hiddenExternal
      BatchCounts(taken = search.count(scoped) - external + hidden, external = external + hiddenExternal, hidden = hidden)
    }

  /**
   * The exact counts of the Triage view and each of its Triage subsets, scoped like `count` and read in one statement, so each is
   * how many results the Triage view has under that subset
   */
  def triageSummary(): TriageSummary =
    txManager.asReadOnly {
      val summary = app.service.search.triageSummary(triageView)
      logger.debug(s"Triage summary: $summary")
      summary
    }

  /**
   * Use the same Triage scope and filters as `triageSummary` so badges agree with summary counts. IDs outside Triage have no
   * entry.
   */
  def triageTodos(assetIds: Set[String]): Map[String, Seq[TriageSubset]] =
    txManager.asReadOnly {
      val todos = app.service.search.triageTodos(triageView, assetIds)
      logger.debug(
        s"Triage to-dos of ${assetIds.size} assets: ${todos.size} in Triage, ${todos.count(_._2.nonEmpty)} with a to-do")
      todos
    }

  /** The Triage view's search, its scope resolved as `count` resolves it, which the Triage summary and the TODO rows read */
  private def triageView: SearchQuery = app.service.search.withResolvedScope(new SearchQuery(params = SearchQuery.TRIAGE_VIEW))

  /** How many assets a search matches up to the query's cap, scoped like `search`; one past the cap means more */
  def cappedCount(query: SearchQuery): Int =
    txManager.asReadOnly {
      app.service.search.cappedCount(app.service.search.withResolvedScope(query))
    }

  /** The map's cells and Locations for a viewport at a zoom, scoped like `search`; both aggregates read one snapshot */
  def mapCells(query: SearchQuery, bbox: BoundingBox, zoom: Int): MapCells =
    txManager.asReadOnly {
      app.service.search.mapCells(app.service.search.withResolvedScope(query), bbox, zoom)
    }

  /** The box around every point a search plots, scoped like `search`; nothing when nothing is plotted */
  def mapBounds(query: SearchQuery): Option[MapBounds] =
    txManager.asReadOnly {
      app.service.search.mapBounds(app.service.search.withResolvedScope(query))
    }

  /** A grouped page, continued by cursor ([[continued]]) */
  def searchGrouped(query: SearchQuery): GroupedSearchResult =
    continued(query)(app.service.search.searchGrouped)

  /**
   * Runs a page of a search that a cursor may continue, accepting a cursor only for the search it was issued for. The fingerprint
   * is of the request as given (the folder, the Search text as typed), since descendants and matched names resolve afresh per
   * page.
   */
  private def continued[T](query: SearchQuery)(page: (SearchQuery, String) => T): T =
    txManager.asReadOnly {
      val scope = SearchCursor.scopeFingerprint(query, RequestContext.getRepository.persistedId, app.dataSourceType)
      query.cursor.foreach(_.requireScope(scope))
      page(app.service.search.withResolvedScope(query), scope)
    }

  /**
   * Deletes a folder (never the root, nor one of an External folder: `FolderService.requireManaged`) and its descendants,
   * recycling their assets, so a folder holding any takes Recycle. It takes its turn with imports sorting into the tree
   * (`FolderService.lockTree`), so no import leaves anything live under it.
   */
  def deleteFolderById(id: String): Unit =
    if app.service.folder.isRootFolder(id) then throw IllegalOperationException("Cannot delete the root folder")

    txManager.withTransaction {
      // Before any read: an import sorting into these folders has committed by then, so what it created is recycled here
      app.service.folder.lockTree()
      val folder: Folder = app.service.folder.requireManaged(app.service.folder.getById(id))
      logger.debug(s"Deleting folder $folder")

      val children = app.service.folder.getChildrenRecursive(id)
      val allFoldersToDeleteIds = (children.map(_.persistedId) :+ folder.persistedId).toSet

      val folderQuery = new Query().add(FieldConst.ID -> Query.IN(allFoldersToDeleteIds.toSet[Any]))
      app.service.folder.updateByQuery(folderQuery, Map(FieldConst.Folder.IS_RECYCLED -> true))

      // IDs alone: recycling reads and locks the rows it changes
      recycleAssets(app.service.asset.getIdsInFolders(allFoldersToDeleteIds))
    }

  /**
   * Restores recycled assets in one transaction: the assets back among the live ones ([[LiveAssets.rejoin]]), then their folders.
   * An asset whose content is live again (imported anew since) stays in the Trash, its memberships and covers still kept aside,
   * and is reported; any other failure restores nothing. A live or purge-marked asset is ignored, but a Recoverable asset is not
   * found (`AssetDao.getByIds`). Restoring takes what recycling would, checked after the read, so another repository's asset is
   * not found rather than refused.
   */
  def restoreRecycledAssets(assetIds: Set[String]): RestoreResult =
    logger.debug(s"Restoring recycled assets: ${Util.inBrief(assetIds)}")

    val result = txManager.withTransaction {
      // Before the reads and row locks, as a folder delete takes it: a delete under way is seen done, restores take their
      // folders' name locks one at a time, and of two restores or moves of copies of one content the second sees the first's
      app.service.folder.lockTree()
      val recycled = app.service.asset.getAssetsToRestore(assetIds)
      requireAssets(assetIds -- recycled.map(_.persistedId))
      AssetRules.requireRestore(recycled)

      val Rejoined(back, stayed) = liveAssets.rejoin(recycled, Rejoining.OutOfTrash)
      restoreFoldersOf(back)
      RestoreResult(restored = back.map(_.persistedId).toSet, duplicates = stayed.keySet)
    }

    logger.debug(s"Restored ${result.restored.size} assets; ${result.duplicates.size} left in the trash as duplicates")
    result

  /** [[restoreRecycledAssets]] of every asset a search matches as the restore runs ([[onMatching]]) */
  def restoreMatching(query: SearchQuery, description: Option[String]): BatchCounts =
    onMatching("Restore", query, description)(restoreRecycledAssets).counts

  /** Fails with NotFoundException when an ID is no asset of the context repository, a Recoverable asset's included */
  private def requireAssets(assetIds: Set[String]): Unit =
    if assetIds.isEmpty then return

    val unknown = assetIds -- app.DAO.asset.getByIds(assetIds).map(_.persistedId)
    if unknown.nonEmpty then throw NotFoundException.selectedAssets(unknown)

  /**
   * Brings the folder of each restored asset out of the Trash, with every folder above it. Each folder is read and restored once,
   * however many of the assets are in it, in the order of the first of them, which can decide the names of two folders that come
   * back under one name (`FolderService.restoreRecycled`). A folder of an External folder refuses the restore whole
   * (`FolderService.requireManaged`), as anything else put into one.
   */
  private def restoreFoldersOf(assets: List[Asset]): Unit =
    // An asset recycled from Triage may have no folder; a triaged one moved into a folder has one, restored as a sorted one's is
    assets.map(_.folderId).filter(_.nonEmpty).distinct.foreach {
      folderId =>
        val folder = app.service.folder.requireManaged(app.service.folder.getById(folderId))

        // Its ancestors top-down (from the top-level folder to the parent), then the folder, so the tree stays consistent
        val ancestors: List[Folder] = app.service.folder.getAncestors(folderId)
        ancestors.foreach(ancestor => app.service.folder.restoreRecycled(ancestor): Unit)

        app.service.folder.restoreRecycled(folder): Unit
    }

  /**
   * Moves assets into a folder, taking them out of the Trash. A triaged asset stays in Triage and in its Sequence: only
   * [[sortAssets]] takes an asset out of Triage. A Triaged folder that is given a sorted asset, one out of the Trash included,
   * enters Browse with every folder above it (`FolderService.enterBrowse`); triaged assets alone leave it triaged. An asset moved
   * out of the Trash is restored, taking what recycling it would and coming back among the live ones ([[LiveAssets.rejoin]]); as
   * in [[restoreRecycledAssets]], one whose content is live again stays in the Trash and is reported among the `duplicates`, and
   * the rest move. An External asset stays in its folder, which mirrors the directory its file is in, and is named as left; only
   * [[placeExternalAssets]] puts one elsewhere. A destination in the Trash, as a stale folder picker may still offer one, or of
   * an External folder is refused (`IllegalOperationException`, `FolderService.requireDestination`). It takes the tree's turn
   * first, as a restore and a folder delete do, so of two restores or moves of copies of one content the second sees the first's,
   * and a delete of the destination at the same time is seen done. Answers the destination, read whether or not there is anything
   * to move, the assets it moved, of the recycled ones which it restored and which stayed, and the External ones it left.
   *
   * `isRecycled` keeps the move to the assets in the Trash, or to those out of it, as their locked rows have them; any other is
   * left out, as an ID of no asset of the Library is. Picked assets dropped on a folder are moved from either. Those whose folder
   * is chosen in the Move to folder dialog, which is not offered in the Trash, are held to the ones out of it, so one recycled
   * since it was picked stays there (`BatchController.move`). [[moveMatching]] asks for the state its search is of.
   */
  def moveAssetsToFolder(assetIds: Set[String], destFolderId: String, isRecycled: Option[Boolean] = None): MoveResult =
    if destFolderId == null then throw IllegalOperationException("Destination folder ID cannot be null")

    val result = txManager.withTransaction {
      // Before the reads and row locks (**Lock order**)
      app.service.folder.lockTree()
      val destination = app.service.folder.requireDestination(destFolderId)
      val (recycled, live) = app.service.asset.getAssetsToMove(assetIds, isRecycled).partition(_.isRecycled)
      AssetRules.requireRestore(recycled)

      // Each row is written once: a live one here, which stays in its stat, and one in the Trash by `rejoin`
      if live.nonEmpty then
        // A primary took the assets it hides along, so none stays behind
        val leavingStack = StackRule.settle(live, Nil, asset => Some(Place(destFolderId, asset.isTriaged))).leaving
        app.service.asset.moveTo(live.map(_.persistedId).toSet, destFolderId, leavingStack): Unit
      val Rejoined(back, stayed) = liveAssets.rejoin(recycled, Rejoining.OutOfTrashInto(destFolderId))
      val moved = live ++ back
      logger.debug(s"Moved ${moved.length} assets to folder [$destFolderId], of those asked: ${Util.inBrief(assetIds)}")

      // The destination is as it was read, under the tree's turn, and a folder that is not triaged is under no Triaged folder
      if destination.isTriaged && moved.exists(!_.isTriaged) then app.service.folder.enterBrowse(Set(destFolderId)): Unit

      MoveResult(
        destination = destination,
        moved = moved.map(_.persistedId).toSet,
        fromTrash = RestoreResult(restored = back.map(_.persistedId).toSet, duplicates = stayed.keySet),
        external = app.service.asset.getExternalIds(assetIds)
      )
    }

    val duplicates = result.fromTrash.duplicates
    if duplicates.nonEmpty then logger.debug(s"Moving assets left ${duplicates.size} in the trash as duplicates")
    if result.external.nonEmpty then logger.debug(s"Moving assets left ${result.external.size} External ones in their folders")
    result

  /**
   * [[moveAssetsToFolder]] of every asset a search matches as the move runs ([[onMatching]]), in the Trash or out of it as the
   * search asked. A recycle of picked assets takes no turn on the folder tree, so one under way as the matches are read leaves
   * its assets among them, and the move waits for their rows: without the search's flag it would find them recycled and bring
   * them back out of the Trash, though the search was of live assets.
   */
  def moveMatching(query: SearchQuery, description: Option[String], destFolderId: String): MoveResult =
    onMatching("Move", query, description)(moveAssetsToFolder(_, destFolderId, query.isRecycled))

  /**
   * [[moveAssetsToFolder]] into a folder added for the move under `parentId`, in one transaction: the folder and the move, or
   * neither. The folder is added as `FolderService.addOrAdopt` adds one: in Triage (`fromTriage`) a Triaged folder; in Browse,
   * under a name a Triaged folder holds there, that folder, adopted; and under a deleted folder's name that one, restored. A name
   * or a parent the add refuses moves nothing. The folder is added even where there is nothing to move, but where External assets
   * are all there is: then the move is refused (`IllegalOperationException`) and no folder is added, adopted or restored.
   *
   * Answers the add and the move. Both have the folder as it was before the assets were moved into it: one added in Triage that a
   * sorted asset then took into Browse, as one sorted since it was picked does, is still marked as a Triaged folder.
   */
  def moveAssetsToNewFolder(
      assetIds: Set[String],
      name: String,
      parentId: String,
      fromTriage: Boolean,
      isRecycled: Option[Boolean]): (Added[Folder], MoveResult) =
    txManager.withTransaction {
      // Takes the tree's turn and then the name's, before the move locks the assets' rows (**Lock order**)
      val added = app.service.folder.addOrAdopt(name, Some(parentId), fromTriage)
      val result = moveAssetsToFolder(assetIds, added.row.persistedId, isRecycled)
      // Takes the folder back too
      if result.moved.isEmpty && result.external.nonEmpty then
        throw IllegalOperationException(altitude.core.Const.Msg.Err.NOTHING_TO_MOVE_BUT_EXTERNAL)
      // Worded for a folder adopted or restored too, which `FolderService` logs as such
      logger.info(s"Moved ${result.moved.size} asset(s) to folder [${added.row.name}], added with the move")
      (added, result)
    }

  /**
   * [[moveAssetsToNewFolder]] of every asset a search matches as the move runs ([[onMatching]]), in the Trash or out of it as the
   * search asked ([[moveMatching]]). The folder is made in Triage when the search is of the Triage view, and in Browse otherwise.
   */
  def moveMatchingToNewFolder(
      query: SearchQuery,
      description: Option[String],
      name: String,
      parentId: String): (Added[Folder], MoveResult) =
    onMatching("Move to new folder", query, description)(
      moveAssetsToNewFolder(_, name, parentId, fromTriage = query.isTriageView, isRecycled = query.isRecycled))

  /**
   * Sorts the live triaged assets among the IDs out of Triage, for good, in one transaction, and answers how many it sorted. A
   * sorted asset never carries a Sequence, so the sort clears it, and is always in a folder, so one in none lands in the root
   * folder. An ID that is in the Trash, already sorted or no asset of the Library is left out, not refused: an asset in the Trash
   * keeps its triage flag and its Sequence until it is restored and sorted. The folders of the sorted assets enter Browse, with
   * every folder above them, and so do the Locations that hold them, with their Categories ([[sortInTurn]]). It takes the tree's
   * turn first, as a move, a restore and a folder delete do, and then locks the rows it writes in ID order (**Lock order**).
   */
  def sortAssets(assetIds: Set[String]): Int =
    txManager.withTransaction {
      // Before the reads and row locks (**Lock order**)
      app.service.folder.lockTree()
      val sorted = sortInTurn(assetIds)
      if sorted > 0 then logger.info(s"Sorted $sorted assets out of Triage")
      sorted
    }

  /**
   * Runs an operation on every asset a search matches, in any view, and answers what the operation answers. An operation of this
   * service or another that takes a set of IDs takes a whole search through this one method, in a twin of its own named
   * `…Matching` ([[moveMatching]], `AlbumService.addMatching`), and so keeps every rule it has for a selection. The search is
   * resolved and its matches are read here, under the tree's turn, in the transaction the operation runs in: the set is the one
   * the search matches as the operation runs, in a page of the results or not and past the cap of a search's total, so an asset
   * imported since the results were counted is in it too; a purge alone is held to what was counted ([[purgeMatching]]). The
   * assets to leave as they are, the Exclusions, are the query's own (`SearchQuery.exceptIds`), so a count of the same query
   * leaves them out too. An operation that fails rolls all of it back.
   *
   * The tree's turn comes before any row lock (**Lock order**), so a caller with a transaction of its own calls this before it
   * locks a row. An operation that takes the turn itself (a move, a restore) already has it; one that takes none for a selection
   * (a recycle, a purge, an album or Location membership) has it here. What must wait for the commit (handing assets to the purge
   * queue) is done with the answer, not in the operation. No Permission is checked here: that is the route's, and the operation's
   * for each asset it is handed, as for a selection's.
   *
   * A Describe search is refused (`IllegalOperationException`) and the operation is not run: its results are a likeness ranking
   * that ends at a threshold and a limit, so only the assets picked among them are acted on. A request's description stands
   * beside the query built from it (`SearchRequestParser.Scope`), so the caller hands it in as `description`; a query that
   * carries a description itself (`SearchQuery.described`) is refused the same way.
   *
   * `name` is the operation's in the one INFO line logged here, with the number of matches and of Exclusions, so what a
   * selection's operation logs at INFO of its own number of assets (a sort, a purge) is logged outside the operation handed in.
   */
  private[service] def onMatching[T](name: String, query: SearchQuery, description: Option[String])(
      operation: Set[String] => T): T =
    requireUndescribed(query, description)

    txManager.withTransaction {
      // Before the search is resolved and read (**Lock order**): a restore, a move or a folder delete under way is seen done, so
      // the matches are those of the Library the operation then writes
      app.service.folder.lockTree()
      val matching = app.service.search.matchingIds(app.service.search.withResolvedScope(query))
      logger.info(s"$name over a whole search: ${matching.size} assets match, ${query.exceptIds.size} excluded")
      operation(matching)
    }

  /** Refuses a Describe search where a whole search is asked for, as [[onMatching]] says */
  private[service] def requireUndescribed(query: SearchQuery, description: Option[String]): Unit =
    if description.isDefined || query.described.isDefined then
      throw IllegalOperationException(altitude.core.Const.Msg.Err.WHOLE_SEARCH_DESCRIBED)

  /**
   * Sorts every asset a search of the Triage view matches as the sort runs ([[onMatching]]), as [[sortAssets]] sorts a selection,
   * and answers how many it sorted. A search that is not the Triage view's is refused (`IllegalOperationException`), and so is a
   * Describe search, by its `description` or by one the query carries; each sorts nothing.
   */
  def sortMatching(query: SearchQuery, description: Option[String]): Int =
    if !query.isTriageView then throw IllegalOperationException(altitude.core.Const.Msg.Err.SORT_OUTSIDE_TRIAGE)

    onMatching("Sort", query, description)(sortInTurn)

  /**
   * The sort itself, of [[sortAssets]] and [[sortMatching]], which hold the tree's turn in their transaction: locks the live
   * triaged assets among the IDs in ID order, writes them and moves their stats from triage to sorted. Answers how many it
   * sorted.
   *
   * What now holds a sorted asset enters Browse: the folders the assets were in, with every folder above them
   * (`FolderService.enterBrowse`, under the tree's turn), and the Locations they are members of, with their Categories
   * (`LocationService.enterBrowse`). The memberships are read once the assets' rows are locked: an add of one of them to a
   * Location share-locks the asset first, so it has committed by then and is read here, or waits for the sort and then finds the
   * asset sorted (`LocationService.addAssets`).
   */
  private def sortInTurn(assetIds: Set[String]): Int =
    val assetsToSort = app.service.asset.getAssetsToSort(assetIds)
    logger.debug(s"Sorting assets out of Triage: ${Util.inBrief(assetIds)}, ${assetsToSort.length} to sort")

    if assetsToSort.nonEmpty then
      takeOutOfTriage(assetsToSort)
      app.service.stats.transition(before = assetsToSort, after = assetsToSort.map(_.copy(isTriaged = false)))

      // The root folder, which the assets in no folder took, is never triaged
      app.service.folder.enterBrowse(assetsToSort.map(_.folderId).filter(_.nonEmpty).toSet): Unit
      val sortedIds = assetsToSort.map(_.persistedId).toSet
      app.service.location.enterBrowse(app.service.location.getMemberships(sortedIds).keySet): Unit

    assetsToSort.length

  /**
   * Writes each of the locked rows once: an asset in no folder takes the root folder in the update that sorts it, and one that
   * leaves its Stack is out of it by that update too
   */
  private def takeOutOfTriage(assets: List[Asset]): Unit =
    val sorted = Map[String, Any](FieldConst.Asset.IS_TRIAGED -> false, FieldConst.Asset.SEQUENCE_ID -> None)
    val rootFolderId = RequestContext.getRepository.rootFolderId
    def placeOf(asset: Asset): Option[Place] =
      Option.unless(asset.isRecycled)(Place(if asset.folderId.isEmpty then rootFolderId else asset.folderId, isTriaged = false))
    // A primary is sorted with the assets it hides, so one that leaves its Stack is sorted alone
    val leavingStack = StackRule.settle(assets, Nil, placeOf).leaving
    assets.groupBy(asset => (asset.folderId.isEmpty, leavingStack.contains(asset.persistedId))).foreach {
      case ((isFolderless, leavesStack), written) =>
        val changes = sorted ++ Option.when(isFolderless)(FieldConst.Asset.FOLDER_ID -> rootFolderId) ++
          Option.when(leavesStack)(FieldConst.Asset.STACK_PRIMARY_ID -> None)
        app.service.asset.updateByQuery(withIds(written), changes): Unit
    }

  private def hasTriage: Boolean = app.settings.library.has(Feature.Triage)

  /** How many assets are in Triage, which is how many [[endTriage]] would sort */
  def triagedCount(): Int = count(new SearchQuery(params = SearchQuery.TRIAGE_VIEW))

  /** [[triagedCount]] over the Libraries that follow the Default */
  def triagedCountByDefault(): Int =
    app.service.repository.getAll.map {
      repository =>
        RequestContext.repository.withValue(Some(repository)) {
          if app.settings.overrides.contains(Feature.Triage.setting) then 0 else triagedCount()
        }
    }.sum

  /**
   * Leaves nothing triaged in a Library that has Triage off, in one transaction, and answers how many assets it sorted: all of
   * Triage, as [[sortAssets]] sorts a selection. The assets in the Trash stay there, and are taken out of Triage and their
   * Sequences too, so that they come back as sorted ones, those in no folder in the root folder. Every Triaged folder, Location
   * and Category enters Browse, the empty ones as well.
   *
   * It runs as the switch is saved. The settings the readers see have changed by then, so whatever is written into Triage after
   * its reads finds the switch off, or had read it as on and looks again once it has committed ([[endTriageIfOffAfterCommit]]).
   * What a stopped server or a failure left is sorted by the next save, by the daily tasks and at the next start
   * ([[endTriageWhereOff]]).
   */
  def endTriage(): Int =
    txManager.withTransactionRetryingDeadlocks("The sort of all of Triage", LibraryService.COMPLETION_ATTEMPTS) {
      // Before the reads and row locks (**Lock order**)
      app.service.folder.lockTree()
      if hasTriage then 0
      else
        val (inTrash, live) = app.service.asset.getTriaged().partition(_.isRecycled)
        takeOutOfTriage(live ++ inTrash)
        app.service.stats.transition(before = live, after = live.map(_.copy(isTriaged = false)))
        app.service.folder.allEnterBrowse()
        app.service.location.allEnterBrowse()
        if live.nonEmpty || inTrash.nonEmpty then
          logger.info(
            s"Triage is off: sorted all ${live.size} assets in it, and took ${inTrash.size} in the Trash out of it. " +
              s"Repo: ${RequestContext.getRepository.name}")
        live.size
    }

  /** For a transaction that has written something triaged: [[endTriage]] once it commits, where Triage is off by then */
  def endTriageIfOffAfterCommit(): Unit = txManager.afterCommit(if !hasTriage then endTriage(): Unit)

  /**
   * [[endTriage]] in every Library with Triage off, for startup, the daily schedule and a save of the Settings; a failure is
   * logged
   */
  def endTriageWhereOff(): Unit =
    forEachRepositoryOrLog("Sorting what is left in Triage")(_ => if !hasTriage then endTriage(): Unit)

  private def withIds(assets: List[Asset]): Query =
    new Query().add(FieldConst.ID -> Query.IN(assets.map(_.persistedId).toSet[Any]))

  /**
   * Moves the capture dates of the live assets among the IDs by a number of minutes, backward if negative, in one transaction,
   * and answers how many it moved. An asset with no date is left out. An External asset is included, since nothing is written to
   * its file and a refresh keeps the date ([[completeRefresh]]). The shift is refused whole (`IllegalOperationException`) if a
   * date would leave the years 1 to 9999: beyond them SQLite's date functions give NULL or text that is no date.
   *
   * A triaged asset stays in its Sequence. A new import does not join it by the shifted date (`SequenceRule.CameraClockSources`).
   */
  def shiftDates(assetIds: Set[String], minutes: Long): Int =
    txManager.withTransaction {
      val assets = app.DAO.asset.getAssetsToShift(assetIds)
      val years = assets.flatMap(_.originalCreatedAt).map(_.plusMinutes(minutes).getYear)
      if years.exists(year => year < 1 || year > 9999) then
        throw IllegalOperationException(altitude.core.Const.Msg.Err.SHIFTED_OUT_OF_YEARS)

      val shifted = app.DAO.asset.shiftDates(assets.map(_.persistedId).toSet, minutes)
      if shifted > 0 then logger.info(s"Shifted the capture dates of $shifted assets by $minutes minutes")
      shifted
    }

  /** [[shiftDates]] of every asset a search matches as the shift runs ([[onMatching]]) */
  def shiftDatesMatching(query: SearchQuery, description: Option[String], minutes: Long): Int =
    onMatching("Shift dates", query, description)(shiftDates(_, minutes))

  /** What [[shiftDates]] would move among these assets now, and how many it would leave out, for its dialog */
  def countDates(assetIds: Set[String]): DatesToShift =
    txManager.asReadOnly(app.DAO.asset.countDates(assetIds))

  /** [[countDates]] of everything a search matches, scoped like `count` */
  def countDatesMatching(query: SearchQuery): DatesToShift =
    txManager.asReadOnly(countDates(app.service.search.matchingIds(app.service.search.withResolvedScope(query))))

  /**
   * Recycles the live assets among the IDs in one transaction, leaving out the rest; one asset the account may not recycle
   * (`AssetRules.requireRecycle`) recycles nothing. An External asset is left out too, and named as left: it goes when its file
   * does ([[removeExternalAssets]]). Answers the assets it recycled and the External ones it left. All else that leaving the live
   * assets takes, the move of their covers included, is in [[LiveAssets.leave]].
   *
   * * A primary takes the assets that its Stack hides along.
   */
  def recycleAssets(assetIds: Set[String]): RecycleResult = recycled(assetIds, withStacks = true)

  /**
   * [[recycleAssets]] of the assets named alone, for Curation, where each was on show: the next asset of a Stack that loses its
   * primary is the primary then. Those of the assets that stay behind and are among `leavingSequence` leave their Sequence too,
   * in the same write of their rows. The caller has the tree's turn, as this writes assets that it does not take.
   */
  private[service] def recycleFrames(assetIds: Set[String], leavingSequence: Set[String] = Set.empty): RecycleResult =
    recycled(assetIds, withStacks = false, leavingSequence)

  private def recycled(assetIds: Set[String], withStacks: Boolean, leavingSequence: Set[String] = Set.empty): RecycleResult =
    txManager.withTransaction {
      val (assetsToRecycle, staying) =
        app.service.asset.getAssetsToRecycle(assetIds).partition(asset => withStacks || assetIds.contains(asset.persistedId))
      AssetRules.requireRecycle(assetsToRecycle)
      val external = app.service.asset.getExternalIds(assetIds)
      logger.debug(s"Recycling assets: ${Util.inBrief(assetIds)}, ${assetsToRecycle.size} recyclable, ${external.size} External")

      if assetsToRecycle.isEmpty then RecycleResult(Set.empty, None, external)
      else
        // One stamp for the whole recycle, which a Curation Undo holds and restores by, in the update that recycles the rows
        val recycledAt = Util.utcNow
        liveAssets.leave(assetsToRecycle, Leaving.ToTrash(recycledAt), staying, leavingSequence)
        RecycleResult(assetsToRecycle.map(_.persistedId).toSet, Some(recycledAt.toLocalDateTime), external)
    }

  /**
   * [[recycleAssets]] of every asset a search matches as the recycle runs ([[onMatching]]); answers how many it recycled and how
   * many it left
   */
  def recycleMatching(query: SearchQuery, description: Option[String]): BatchCounts =
    onMatching("Recycle", query, description)(recycleAssets).counts

  def purgeRecycleBin(): Unit =
    logger.debug("Purging the recycle bin")
    purge(None): Unit

  /**
   * Purges the assets in the Trash among the IDs and answers how many it marked for purging. An ID that is not in the Trash, or
   * is no asset of the Library, is left out, not refused; [[idsInTrash]] says beforehand which it would take.
   */
  def purgeSelectedAssets(assetIds: Set[String]): Int =
    logger.debug(s"Purging selected assets: ${Util.inBrief(assetIds)}")
    purge(Some(assetIds))

  /**
   * The assets among the IDs that are in the Trash now, without those marked for purging: what a purge of them would take
   * ([[purgeSelectedAssets]]) and a restore would read ([[restoreRecycledAssets]]), which the confirmation of either is of
   */
  def idsInTrash(assetIds: Set[String]): Set[String] = app.service.asset.getIdsInTrash(assetIds)

  /**
   * Marks the assets in the Trash, or those of them among the IDs, and hands them to the purge queue once that has committed.
   * Answers how many it marked.
   */
  private def purge(assetIds: Option[Set[String]]): Int =
    purgeMarked(txManager.withTransaction(markForPurging(app.service.asset.getAssetsToPurge(assetIds))))

  /**
   * Hands assets to the purge queue once the transaction that marked them has committed, or the caller's that it joined
   * (`TransactionManager.afterCommit`); answers how many there are. Not before: the queue's last step deletes only a row that it
   * finds marked ([[deletePurgedAsset]]), and on PostgreSQL a marking not yet committed is not found, so the asset would wait for
   * the daily job.
   */
  private def purgeMarked(assets: List[Asset]): Int =
    txManager.afterCommit {
      if assets.nonEmpty then logger.info(s"Marked ${assets.size} assets for purging")
      queueForPurging(assets): Unit
    }
    assets.size

  /**
   * How many assets a purge of everything a search matches would take now, with what holds the purge to them once it is confirmed
   * ([[purgeMatching]]). All of it is read from one snapshot, so no asset counted was recycled later than the time handed on.
   */
  def countPurge(query: SearchQuery): PurgeCount =
    txManager.asReadOnly {
      val assetIds = idsInTrash(app.service.search.matchingIds(app.service.search.withResolvedScope(query)))
      // A Trash with no stamped asset is held to a time before any recycle
      val latestRecycle = app.service.asset.getLatestRecycle.getOrElse(LocalDateTime.of(1970, 1, 1, 0, 0))
      PurgeCount(assetIds.size, PurgeBound(Sha256.ofSet(assetIds), latestRecycle))
    }

  /**
   * Purges the assets of the Trash a search matches ([[onMatching]]), as [[purgeSelectedAssets]] does a selection: marked in the
   * transaction, and handed to the purge queue once it has committed. Answers how many it marked.
   *
   * Nothing brings a purged asset back, so unlike the other operations this one takes the assets counted for its confirmation
   * ([[countPurge]]) or none. An asset recycled later than the latest recycle in the Trash was then is left there and stops
   * nothing. Where the rest are not the very assets counted, the purge is refused (`IllegalOperationException`): one counted has
   * left the Trash or was recycled again, or one not counted has come to match. That one was in the Trash all along (its folder
   * moved, its Person was merged), or its stamp does not tell that it came later: its recycle had not committed when the Trash
   * was counted, or the clock was set back.
   */
  def purgeMatching(query: SearchQuery, description: Option[String], confirmed: PurgeBound): Int =
    purgeMarked(onMatching("Purge", query, description) {
      assetIds =>
        val assets = app.service.asset.getAssetsToPurge(Some(assetIds), Some(confirmed.recycledUpTo))
        if Sha256.ofSet(assets.map(_.persistedId)) != confirmed.digest then
          logger.info(s"Purge refused: the ${assets.size} assets it would take are not those counted for it")
          throw IllegalOperationException(altitude.core.Const.Msg.Err.PURGE_CHANGED)
        markForPurging(assets)
    })

  /**
   * Marks these assets of the Trash, whose rows are locked, for purging and takes them out of the recycled stats. From here they
   * are out of every library operation; the purge queue deletes their files and rows.
   */
  private def markForPurging(assets: List[Asset]): List[Asset] =
    if assets.nonEmpty then
      // Out of their Stacks too, so that no change of one writes an asset that the purge queue is about to delete
      val marked = Map(FieldConst.Asset.IS_PURGED -> true, FieldConst.Asset.STACK_PRIMARY_ID -> None)
      app.service.asset.updateByQuery(withIds(assets), marked)

      app.service.stats.transition(before = assets, after = Nil)
    assets

  /**
   * Removes External assets whose files are gone from their External folder's directory, or whose External folder is removed, and
   * answers how many. No Permission is asked: no account acts, or an Admin whom the route has checked. The folders they leave
   * empty go to the Trash (`FolderService.recycleEmptied`).
   *
   * In one transaction they are recycled, stamped with the time of their removal (`at`, now unless the caller's removal has a
   * time of its own) and marked for purging, so none is ever in the Trash to be restored, and out of every library operation,
   * stat and result. They are Recoverable assets: kept whole, with their Faces, Edit, metadata values and Preview, beside where
   * their files were and the memberships they left, and nothing is handed to the purge queue, then or at a start
   * ([[requeuePurgePending]]). All else that leaving the live assets takes, the move of their covers included, is in
   * [[LiveAssets.leave]].
   *
   * They may be all that a Library has, and everything that sorts, moves or imports waits for the tree's turn meanwhile, so each
   * table is written by one statement however many they are: the rows of the assets once for all of it (`AssetDao.setRemoved`;
   * two writes of 100,000 rows took 19 s on PostgreSQL), and what is kept of them by one `INSERT … SELECT` each. The removal of
   * 100,000 assets, each in an album and at a Location, has them wait for 15 s on PostgreSQL and 4 s on SQLite (on a local SSD),
   * over half of it on PostgreSQL in the checks of the keys of the rows kept. With the entry of the External folder history that
   * lists the file of each, as a scan's removal writes it, it is 17 s on PostgreSQL: the entry's files are few statements too
   * (`ExternalHistoryDao.addFiles`). The deletion of an External folder is such a removal of all of its assets, whose entry lists
   * no file.
   *
   * `choose` names the assets and `after` then writes what else goes with them, given the IDs of those it removed: the External
   * folder's memory of their files or its own row, and the entry of the External folder history that records the removal, all in
   * that transaction. Where their files were is kept before. It takes the tree's turn first, so `choose` decides on what no
   * import, edit or other removal of the External folder changes any more, and then locks the assets before `after` writes
   * (**Lock order**). So a caller with a transaction of its own calls it before it locks a row, as with [[onMatching]].
   */
  def removeExternalAssets(externalFolderId: String, at: OffsetDateTime = Util.utcNow)(choose: => Set[String])(
      after: Set[String] => Unit): Int =
    txManager.withTransaction {
      app.service.folder.lockTree()
      val chosen = choose
      val (assets, staying) = app.service.asset.lockLiveStacks(chosen).partition(asset => chosen.contains(asset.persistedId))
      // Before `after`: it keeps where the files were, and a scan's removal then forgets the files
      liveAssets.leave(assets, Leaving.AsRecoverable(at), staying)
      app.service.folder.recycleEmptied(externalFolderId)
      after(assets.map(_.persistedId).toSet)
      assets.size
    }

  /**
   * Puts External assets where their files are now, each by its path below the directory, after the files were moved or renamed
   * there: in the folder that mirrors the directory, which is made or restored as for an import ([[completeImport]]), under the
   * file's name, which the Search document follows. Nothing else of them changes. The folders they leave empty go to the Trash.
   * It takes the tree's turn, then locks the assets (**Lock order**); one that is marked for purging is left as it is.
   *
   * A folder is found by its name key, so where a directory was renamed in case or accents alone it is the folder that was there,
   * which is then given the directory's name as it is spelled now. `mirrored` are the folders of all the directories that have
   * files ([[LibraryService.mirrored]]): while one spelled as the folder is there too, the two are one folder, which keeps its
   * name.
   */
  def placeExternalAssets(externalFolder: ExternalFolder, relPaths: Map[String, String], mirrored: Set[List[String]]): Unit =
    txManager.withTransaction {
      app.service.folder.lockTree()
      val (moving, staying) =
        app.service.asset.lockLiveStacks(relPaths.keySet).partition(asset => relPaths.contains(asset.persistedId))
      val placed = moving.map {
        asset =>
          val names = relPaths(asset.persistedId).split(RelPath.SEPARATOR).toList
          (asset, LibraryService.mirroredNames(names.init), names.last)
      }

      val folderOf = placed
        .groupBy((_, folderNames, _) => folderNames)
        .toList
        .flatMap {
          (folderNames, inFolder) =>
            val folder = mirrorOf(externalFolder, folderNames, mirrored)
            inFolder.map((asset, _, _) => asset.persistedId -> folder.persistedId)
        }
        .toMap
      val stacks = StackRule.settle(moving, staying, asset => Some(Place(folderOf(asset.persistedId), asset.isTriaged)))
      def leavesStack(asset: Asset): Boolean = stacks.leaving.contains(asset.persistedId)

      // Each row is written once, the folder and the name together, as a second write of it would share-lock its owner, whom an
      // account write holds (**Lock order**): those moved alone a folder at a time
      val (renamed, kept) = placed.partition((asset, _, fileName) => asset.fileName != fileName)
      val moved = kept.map(_._1).filter(asset => asset.folderId != folderOf(asset.persistedId) || leavesStack(asset))
      moved.groupBy(asset => (folderOf(asset.persistedId), leavesStack(asset))).foreach {
        case ((folderId, leaves), assets) =>
          val changes = Map[String, Any](FieldConst.Asset.FOLDER_ID -> folderId) ++
            Option.when(leaves)(FieldConst.Asset.STACK_PRIMARY_ID -> None)
          app.service.asset.updateByQuery(withIds(assets), changes): Unit
      }
      renamed.foreach {
        (asset, _, fileName) =>
          val folderId = Some(folderOf(asset.persistedId)).filter(_ != asset.folderId)
          app.service.asset.renamed(asset.persistedId, fileName, folderId, leavesStack(asset)): Unit
      }
      app.DAO.asset.setStackPrimaries(stacks.pointers): Unit
      app.service.folder.recycleEmptied(externalFolder.persistedId)
    }

  /**
   * The folder that mirrors the directory of these names below the External folder's, made or restored as for an import. Each
   * folder on the way is found by its name key and given the name that its directory is spelled with now, unless one spelled as
   * the folder is among the `mirrored` too ([[placeExternalAssets]]). The caller holds the tree's turn.
   */
  private def mirrorOf(externalFolder: ExternalFolder, folderNames: List[String], mirrored: Set[List[String]]): Folder =
    val folder = app.service.folder.ensurePath(externalFolder.folderId, folderNames, externalFolder.id)
    app.service.folder.getPath(folder.persistedId).tail.zip(folderNames.inits.toList.reverse.tail).foreach {
      (mirror, names) =>
        if mirror.name != names.last && !mirrored.contains(names.init :+ mirror.name) then
          app.service.folder.respell(mirror, names.last)
    }
    folder

  /**
   * Has a Recoverable asset of the External folder come back, as its file has, at `relPath` below the directory: one whose row
   * the caller's transaction has locked as such (`AssetService.lockRecoverable`) under the tree's turn, once the contents that it
   * would have are free. In that transaction, and answers the asset as it is now.
   *
   * It comes back among the live ones ([[LiveAssets.rejoin]]) in the folder that mirrors the file's directory, made or restored
   * as for an import ([[completeImport]]), under the file's name, which the Search document follows. All else stayed with it: its
   * Faces, Edit, metadata values and Preview. It is refused where an import of its content has committed since the caller found
   * that content free (`ContentImportedMeanwhileException`); the caller's transaction then rolls back, the folder with it.
   *
   * The locks are those of a library operation (**Lock order**): the tree's turn and the asset, which the caller holds, folder
   * names, the stats, the people, then the rows that hang off the asset.
   */
  def returnExternalAsset(asset: Asset, externalFolder: ExternalFolder, relPath: String, mirrored: Set[List[String]]): Asset =
    txManager.withTransaction {
      val assetId = asset.persistedId
      val names = relPath.split(RelPath.SEPARATOR).toList
      val folder = mirrorOf(externalFolder, LibraryService.mirroredNames(names.init), mirrored)
      val returned =
        liveAssets.rejoin(List(asset), Rejoining.WithItsFile(folder.persistedId, names.last)).back.headOption.getOrElse {
          // The caller found the content free under the tree's turn, which every operation that brings an asset back takes first.
          // An import takes no turn, so only one that has committed since can have the content
          throw ContentImportedMeanwhileException()
        }
      // The Search document holds the words of the file name. The asset was read whole, metadata values and all, which this writes
      if returned.fileName != asset.fileName then app.service.search.reindexAsset(returned)
      logger.debug(
        s"Asset [$assetId] of External folder [${externalFolder.persistedId}] has come back into folder [${folder.persistedId}]")
      returned
    }

  /**
   * Brings back the Recoverable assets that the deletion of the External folder took, as an Admin restores it, in the caller's
   * transaction, which holds the turns of the paths and of the tree, the name of its top folder and the Admin's account (**Lock
   * order**), and writes the External folder's row once this is done. Answers which came back and which did not.
   *
   * They are its Recoverable assets whose files it still remembers (`ExternalFileDao.recoverableRemembered`): not by the time of
   * their removal, which two removals may share, and an asset that came back with no file would be an External asset that nothing
   * removes again. Those that its scans removed before stay Recoverable assets, as they would have. Locked as such in ID order
   * (`AssetService.lockRecoverableAmong`), they come back among the live ones ([[LiveAssets.rejoin]]) all at once, one statement
   * for each table however many they are, in the folders and under the names they had; those folders then come back with the top
   * folder (`FolderService.restoreExternal`).
   *
   * One whose content a live asset has now, imported since, cannot come back while that one has it (`asset_01`), as in a restore
   * from the Trash: it stays a Recoverable asset, and the answer names that one as the holder. An import of such a content whose
   * insert has not committed refuses the whole of it (`ContentImportedMeanwhileException`).
   */
  def restoreExternalAssets(externalFolder: ExternalFolder): ExternalRestore =
    txManager.withTransaction {
      val id = externalFolder.persistedId
      val recoverable = app.service.asset.lockRecoverableAmong(app.DAO.externalFile.recoverableRemembered(id))
      val Rejoined(back, stayed) = liveAssets.rejoin(recoverable, Rejoining.WithItsExternalFolder)
      // After the assets: it brings back the folders that hold a live one
      app.service.folder.restoreExternal(externalFolder): Unit
      logger.debug(s"${back.size} assets of External folder [$id] came back with it")
      ExternalRestore(back.map(_.persistedId).toSet, stayed)
    }

  /**
   * Purges Recoverable assets whose Recovery windows have ended, or that an Admin purges now, whose rows the caller's transaction
   * has locked as such (`AssetService.lockRecoverableAmong`): they are none any more, each row written once
   * (`AssetDao.endRecovery`), and where their files were is forgotten. Once that has committed they are handed to the purge
   * queue, as any asset marked for purging, whose first step moves the covers off their Faces; what was kept of their memberships
   * and covers goes with their rows. A server that stops between the two queues them at its next start ([[requeuePurgePending]]),
   * as they are not Recoverable assets any more.
   *
   * They were taken out of the stats when they were removed. One statement for each table however many they are, as a deleted
   * External folder may have as many as its directory had files. Answers how many.
   */
  def purgeRecoverable(assets: List[Asset]): Int =
    txManager.withTransaction {
      val assetIds = assets.map(_.persistedId).toSet
      app.DAO.asset.endRecovery(assetIds): Unit
      app.DAO.externalFile.dropPlaces(assetIds): Unit
      // With the Admin who purges them now, as the Trash's purge is queued with its account; the end of their windows has none
      txManager.afterCommit(queueForPurging(assets): Unit)
      assets.size
    }

  /**
   * The purge's last step for an asset: deletes its row, which cascades to its Faces and its Edit, and then the unnamed people it
   * leaves with no Face. A named person keeps their row and name with no Face, still someone a Face can be given to.
   *
   * The asset is locked first, as a library operation locks its assets before their people: marked for purging, it is in no
   * library operation, but an account write may hold it, rewriting the importer records or the owner of the account's assets.
   * Then the people of its Faces (`PersonService.lockAssetPeople`, whoever has the Faces once locked), before the delete
   * row-locks the Faces: people, then their Faces, the order a merge or a correction takes them in. A Face an import gives one of
   * them meanwhile either has committed, and they keep it, or waits and then finds them gone.
   *
   * Only a row so locked is deleted (`AssetService.lockPurged`). Any other is not found, and nothing of it is touched: one gone
   * already, one not marked for purging, and a Recoverable asset, which is marked so but is not purged while it is one.
   */
  def deletePurgedAsset(assetId: String): Unit =
    txManager.withTransaction {
      if !app.service.asset.lockPurged(assetId) then
        throw NotFoundException(s"Asset [$assetId] is no asset to purge: gone, not marked for purging, or a Recoverable asset")
      val people = app.service.person.lockAssetPeople(Set(assetId))
      app.DAO.asset.leaveStackOf(assetId): Unit
      app.service.asset.deleteById(assetId): Unit
      val deleted = app.service.person.deleteUnnamedPeopleWithoutFaces(people)
      logger.debug(s"Deleted purged asset [$assetId] and ${deleted.size} unnamed people it left with no face")
    }
    app.service.editRender.forget(assetId)

  /** Hands assets marked for purging to the purge queue, with the context account, if any, as the pipeline's */
  private def queueForPurging(assets: List[Asset], account: Option[User] = RequestContext.account.value): Int =
    val pipelineContext = PipelineContext(repository = RequestContext.getRepository, account = account)
    app.service.purgePipeline.enqueue(assets.map((_, pipelineContext)))

  /**
   * Queues again, in every repository, the assets marked for purging that are still there and not in the queue: the app stopped
   * before the purge queue deleted them, or their files or their row could not be deleted, those of a discarded import among them
   * ([[discardImport]]). For startup and the daily schedule, as [[deleteSpentFolders]] is. They were taken out of the stats when
   * they were marked. A Recoverable asset is marked so too, and is left out: it is not purged while it is one.
   *
   * So is a Library that is not Reachable: its assets are queued once it is, as they would hold up the queue that all Libraries
   * share.
   */
  def requeuePurgePending(): Unit =
    forEachRepositoryOrLog("Queueing the assets marked for purging again") {
      repository => if app.service.fileStores.isReachable(repository) then queuePurgePending(repository)
    }

  /** [[requeuePurgePending]] for one Library, as its files can be reached again */
  def requeuePurgePending(repositoryId: String): Unit = inRepository(repositoryId)(queuePurgePending)

  private def queuePurgePending(repository: Repository): Unit =
    // No request queues them, so no account does: a Library has no owner to stand in for one
    val queued = queueForPurging(app.service.asset.getPurgePending(), account = None)
    if queued > 0 then logger.info(s"Queueing again $queued assets that are marked for purging. Repo: ${repository.name}")

  /** Repairs every repository's stats from its assets, which the library operations only ever adjust */
  def reconcileStats(): Unit =
    forEachRepository(_ => app.service.stats.reconcile(): Unit)

  /**
   * Discards, in every repository, the imports a crash or a shutdown cut off before they completed ([[discardImport]]). On a
   * restored server that has not taken the files of a Library over, the original one may have completed them since the Backup, so
   * their files stay: they may be the only copy.
   */
  def pruneDanglingAssets(): Unit =
    val isRestored = app.service.backup.saved.isRestored
    forEachRepository {
      repository =>
        logger.debug(s"Pruning dangling assets. Repo: ${repository.name}")
        val danglingAssets = app.service.asset.getDanglingAssets

        if danglingAssets.nonEmpty then logger.warn(s"Found ${danglingAssets.size} dangling assets")
        val keepsFiles = isRestored && danglingAssets.nonEmpty && !app.service.fileStores.isReachableOnceChecked(repository)
        danglingAssets.foreach {
          asset =>
            val files =
              if keepsFiles then ". Its files stay on the Object store, as the original server may have finished importing it"
              else ""
            logger.warn(s"Will prune: ${asset.persistedId} - ${asset.fileName}$files")
            discardImport(asset, keepsFiles = keepsFiles)
        }
    }

  /**
   * Deletes every repository's spent folders ([[FolderService.deleteSpent]]), for startup and the daily schedule, which a failed
   * sweep must not stop: a failure is logged, not thrown, and one repository's does not keep the next one's from running
   */
  def deleteSpentFolders(): Unit =
    forEachRepositoryOrLog("Deleting the spent folders")(_ => app.service.folder.deleteSpent(): Unit)

  /** [[forEachRepository]], where a failure is logged by what the operation does, and the next repository still has its turn */
  private def forEachRepositoryOrLog(what: String)(operation: Repository => Unit): Unit =
    try
      forEachRepository {
        repository =>
          try operation(repository)
          catch case NonFatal(e) => logger.error(s"$what failed. Repo: ${repository.name}", e)
      }
    // What is left to fail is the read of the repositories
    catch case NonFatal(e) => logger.error(s"$what failed for every repository", e)

  /**
   * Runs the operation in each repository's context, restoring the caller's after. The operation opens its own transactions, so
   * work it does after a commit, such as deleting files, follows that commit.
   */
  def forEachRepository(operation: Repository => Unit): Unit =
    app.service.repository.getAll.foreach {
      repository => RequestContext.repository.withValue(Some(repository))(operation(repository))
    }

  /** As [[forEachRepository]], for one repository alone */
  def inRepository(repositoryId: String)(operation: Repository => Unit): Unit =
    val repository = app.service.repository.getById(repositoryId)
    RequestContext.repository.withValue(Some(repository))(operation(repository))
