package altitude.core.service

import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.Await
import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters._
import scala.util.Try
import scala.util.control.NonFatal

import altitude.core.{ Const => C }
import altitude.core.ContentOfAnotherAssetException
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.VersionConflictException
import altitude.core.VersionRefusedException
import altitude.core.VersionUnderWayException
import altitude.core.dao.AssetDao
import altitude.core.dao.AssetVersionDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.AssetRefresh
import altitude.core.models.AssetVersion
import altitude.core.models.AssetWithData
import altitude.core.models.Face
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryChange
import altitude.core.models.HistoryNumbers
import altitude.core.models.HistoryProperty
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.OriginalFile
import altitude.core.models.Repository
import altitude.core.models.SeenVersion
import altitude.core.models.VersionChange
import altitude.core.models.VersionSource
import altitude.core.pipeline.DropCause.Kind
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.service.filestore.FileStores
import altitude.core.transactions.TransactionManager
import altitude.core.util.Query

class VersionService(
    txManager: TransactionManager,
    settings: SettingsService,
    assetDao: AssetDao,
    assetVersionDao: AssetVersionDao,
    repositoryService: RepositoryService,
    userService: UserService,
    folderService: FolderService,
    assetService: AssetService,
    intakeService: IntakeService,
    stagingService: StagingService,
    searchService: SearchService,
    statsService: StatsService,
    personService: PersonService,
    faceRecognitionService: FaceRecognitionService,
    faceScanService: FaceScanService,
    assetEditService: AssetEditService,
    history: LibraryHistoryService,
    fileStores: FileStores,
    purgePipeline: PurgePipelineService,
    versionPipeline: VersionPipelineService):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val changing = ConcurrentHashMap.newKeySet[String]()

  @volatile private[core] var beforeCompletion: String => Unit = _ => ()

  def add(assetId: String, seen: SeenVersion, source: VersionSource, file: Path, comment: Option[String] = None): Asset =
    try
      changeLatest(assetId, seen) {
        former =>
          val described = intakeService.fileToAsset(former.fileName, file)
          val checksum = described.asset.checksum
          requireNew(former, checksum)
          holderOf(checksum, besides = assetId).foreach(holder => throw ContentOfAnotherAssetException(holder))
          val stored = assetService.fileWithContent(former, checksum)
          toShow(described, VersionChange.Add(former, source, comment = comment), stored)
      }
    finally stagingService.discard(file)

  def makeLatest(assetId: String, seen: SeenVersion, version: Int): Asset =
    changeLatest(assetId, seen) {
      former =>
        val older = versionOf(assetId, version)
        requireNew(former, older.checksum)
        toShowAgain(older, VersionChange.Add(former, VersionSource.Restored, restoredFrom = Some(version)))
    }

  def deleteLatest(assetId: String, seen: SeenVersion): Asset =
    changeLatest(assetId, seen) {
      former =>
        if former.version == 1 then throw VersionRefusedException(C.Msg.Err.VERSION_ONE_STAYS)
        val before = assetService.versionsOf(assetId).filter(_.version < former.version).maxBy(_.version)
        toShowAgain(before, VersionChange.DeleteLatest(former, before.version))
    }

  def requireAddable(assetId: String, seen: SeenVersion): Unit =
    requireAsSeen(assetService.getById(assetId), seen)
    if changing.contains(assetId) then throw VersionUnderWayException()
    fileStores.refuseUnreachable(RequestContext.getRepository)

  def setComment(assetId: String, of: SeenVersion, comment: Option[String]): Unit =
    history.recording[Option[AssetVersion]](
      _.map(former => entryOf(HistoryAction.VersionCommentChanged, assetId, of.version, from = former.comment, to = comment))) {
      val asset = assetDao.lockCompleted(Set(assetId)).headOption.getOrElse(throw BaseDao.notFound(assetDao.tableName, assetId))
      requireChangeable(asset)
      val former = versionOf(assetId, of.version, Some(of.fileKey))
      Option.when(former.comment != comment) {
        assetVersionDao.updateByQuery(rowOf(assetId, of.version), Map(FieldConst.AssetVersion.COMMENT -> comment)): Unit
        txManager.afterCommit(logger.info(s"Changed the comment of version [${of.version}] of asset [$assetId]"))
        former
      }
    }: Unit

  private def requireNew(former: Asset, checksum: String): Unit =
    if checksum == former.checksum then throw VersionRefusedException(C.Msg.Err.VERSION_IS_LATEST)

  private def holderOf(checksum: String, besides: String): Option[String] =
    assetService.liveWithContent(Set(checksum)).map(_.assetId).find(_ != besides)

  private def versionOf(assetId: String, number: Int, fileKey: Option[String] = None): AssetVersion =
    assetService
      .versionsOf(assetId)
      .find(version => version.version == number && fileKey.forall(_ == version.fileKey))
      .getOrElse(throw NotFoundException.ofRow(NotFoundException.Row.Version, s"Asset [$assetId] has no such version [$number]"))

  private def rowOf(assetId: String, version: Int): Query =
    new Query(Map(FieldConst.AssetVersion.ASSET_ID -> assetId, FieldConst.AssetVersion.VERSION -> version))

  private def toShowAgain(older: AssetVersion, change: VersionChange): AssetWithData =
    val former = change.former
    val file = assetService.readOriginal(former.copy(fileKey = older.fileKey, assetType = older.assetType))(stagingService.stage)
    toShow(
      intakeService.assetOf(former.fileName, file, older.checksum, older.assetType, older.sizeBytes),
      change,
      stored = Some(older))

  private def toShow(described: AssetWithData, change: VersionChange, stored: Option[OriginalFile]): AssetWithData =
    val asset = described.asset.keyedByContent.copy(id = change.former.id)
    described.copy(
      asset = stored.fold(asset)(file => asset.copy(fileKey = file.fileKey, assetType = file.assetType)),
      refresh = Some(AssetRefresh.OfVersion(change, isStored = stored.isDefined))
    )

  private def changeLatest(assetId: String, seen: SeenVersion)(describe: Asset => AssetWithData): Asset =
    val outcome = inTurn(assetId) {
      val former = assetService.getById(assetId)
      requireAsSeen(former, seen)
      val dataAsset = describe(former)
      try Try(runPipeline(dataAsset))
      finally dataAsset.ownFile.foreach(stagingService.discard)
    }.getOrElse(throw VersionUnderWayException())
    deleteUnusedFiles(assetId)
    outcome.get

  private[service] def inTurn[A](assetId: String)(work: => A): Option[A] =
    Option.when(changing.add(assetId)) {
      try work
      finally changing.remove(assetId): Unit
    }

  private def requireAsSeen(asset: Asset, seen: SeenVersion): Unit =
    requireChangeable(asset)
    if SeenVersion.of(asset) != seen then throw VersionConflictException(asset)

  private def requireChangeable(asset: Asset): Unit =
    AssetRules.requireEditImages()
    val why =
      if asset.isExternal then Some(C.Msg.Err.VERSION_EXTERNAL)
      else if asset.isRecycled then Some(C.Msg.Err.VERSION_RECYCLED)
      else if !asset.isPipelineProcessed then Some(C.Msg.Err.VERSION_UNFINISHED)
      else None
    why.foreach(reason => throw VersionRefusedException(reason))

  private def runPipeline(dataAsset: AssetWithData): Asset =
    val assetId = dataAsset.asset.persistedId
    txManager.withTransaction {
      BaseService.requireFound(assetDao.tableName, assetId, assetDao.setNeedsCleanup(assetId, true))
    }: Unit
    val context =
      PipelineContext(RequestContext.getRepository, Some(RequestContext.getAccount), RequestContext.permissions.value)
    Await.result(versionPipeline.run((dataAsset, context)), Duration.Inf) match
      case Left(asset) => asset
      case Right(dropped) =>
        val cause = dropped.cause
        throw cause.kind match
          case Kind.Unsupported | Kind.Undecodable => VersionRefusedException(cause.reason)
          case _ => cause.failure

  private def refreshOf(dataAsset: AssetWithData): AssetRefresh.OfVersion = dataAsset.refresh match
    case Some(refresh: AssetRefresh.OfVersion) => refresh
    case _ => throw IllegalStateException(s"No change of a version: $dataAsset")

  private[core] def compared(dataAsset: AssetWithData): AssetWithData =
    def kindOf(asset: Asset) = (asset.assetType.mediaType, asset.isStillImage)
    val refresh = refreshOf(dataAsset)
    val former = refresh.change.former
    if kindOf(former) != kindOf(dataAsset.asset) then throw VersionRefusedException(C.Msg.Err.VERSION_OTHER_KIND)
    if !former.isStillImage || !assetService.hasPictureOf(former, dataAsset) then dataAsset
    else dataAsset.copy(refresh = Some(refresh.copy(keptFaces = Some(personService.getAllAssetFaces(former.persistedId)))))

  private[core] def complete(dataAsset: AssetWithData): Asset =
    val assetId = dataAsset.asset.persistedId
    beforeCompletion(assetId)
    try faceRecognitionService.withDetected(dataAsset)(recordChange(dataAsset.asset, refreshOf(dataAsset).change, _))
    catch
      case duplicate: DuplicateException =>
        throw holderOf(dataAsset.asset.checksum, besides = assetId).fold(duplicate)(ContentOfAnotherAssetException(_))

  private def recordChange(fresh: Asset, change: VersionChange, faces: Option[List[Face]]): Asset =
    val assetId = fresh.persistedId
    txManager.withTransactionRetryingDeadlocks(
      s"The change of the latest version of asset [$assetId]",
      IntakeService.COMPLETION_ATTEMPTS) {
      history.recordingWith[Asset, List[AssetVersion]]((latest, versions) => entryOf(change, latest, versions)) {
        folderService.lockTree()
        val account = userService.lockActor(RequestContext.getAccount.persistedId)
        val stored = assetDao
          .lockCompleted(Set(assetId))
          .headOption
          .getOrElse(throw VersionRefusedException(NotFoundException.Row.Asset.gone))
        requireAsSeen(stored, SeenVersion.of(change.former))

        val versions = assetService.versionsOf(assetId)
        val filesLeft: List[OriginalFile] = change match
          case _: VersionChange.Add => fresh :: versions
          case _: VersionChange.DeleteLatest => versions.filter(_.version < stored.version)
        val latest = assetService.setLatestVersion(
          fresh.copy(
            version = change.nextVersion,
            storedBytes = filesLeft.distinctBy(_.fileKey).map(_.sizeBytes).sum,
            fileName = stored.fileNameOf(fresh),
            originalCreatedAt = stored.originalCreatedAt.orElse(fresh.originalCreatedAt),
            originalCreatedAtSource =
              if stored.originalCreatedAt.isDefined then stored.originalCreatedAtSource else fresh.originalCreatedAtSource,
            latitude = stored.latitude.orElse(fresh.latitude),
            longitude = stored.longitude.orElse(fresh.longitude)
          ))
        statsService.transition(before = List(stored), after = List(latest))
        faces.foreach(faceRecognitionService.replaceFaces(latest, _))
        if latest.fileName != stored.fileName then searchService.indexAsset(assetId)
        assetEditService.originalReplaced(assetId, Option.when(latest.isStillImage)(latest.uprightSize))
        change match
          case VersionChange.Add(_, source, restoredFrom, comment) =>
            assetVersionDao.add(
              AssetVersion.of(latest, source, account.id).copy(restoredFrom = restoredFrom, comment = comment)): Unit
          case _: VersionChange.DeleteLatest =>
            assetVersionDao.deleteByQuery(rowOf(assetId, stored.version)): Unit
        txManager.afterCommit {
          logger.info(
            s"Asset [$assetId] shows version [${latest.version}]: ${change.productPrefix} by account [${account.persistedId}]")
          faceScanService.startFor(fresh)
        }
        (latest, versions)
      }
    }

  private def entryOf(change: VersionChange, latest: Asset, versions: List[AssetVersion]): Option[LibraryHistoryEntry] =
    val assetId = latest.persistedId
    change match
      case VersionChange.Add(_, VersionSource.Upload, _, comment) =>
        Some(entryOf(HistoryAction.VersionUploaded, assetId, latest.version, to = comment))
      case VersionChange.Add(_, VersionSource.Restored, restoredFrom, _) =>
        Some(entryOf(HistoryAction.VersionMadeLatest, assetId, latest.version, restoredFrom))
      case _: VersionChange.Add => None
      case VersionChange.DeleteLatest(former, _) =>
        val comment = versions.find(_.version == former.version).flatMap(_.comment)
        Some(entryOf(HistoryAction.VersionDeleted, assetId, former.version, from = comment))

  private def entryOf(
      action: HistoryAction,
      assetId: String,
      version: Int,
      restoredFrom: Option[Int] = None,
      from: Option[String] = None,
      to: Option[String] = None): LibraryHistoryEntry =
    history.entryFor(
      action,
      Set(assetId),
      changes = HistoryChange.between(Map(HistoryProperty.Comment -> from.toList), Map(HistoryProperty.Comment -> to.toList)),
      numbers = HistoryNumbers(version = Some(version), restoredFrom = restoredFrom)
    )

  def deleteUnusedFiles(): Unit = repositoryService.forEachRepositoryOrLog("Deleting files that no version uses")(deleteUnusedOf)

  def startDeletingUnusedFiles(repositoryId: String): Unit =
    Thread.ofVirtual().name(s"version-files-$repositoryId").start {
      () =>
        try repositoryService.inRepository(repositoryId)(deleteUnusedOf)
        catch case NonFatal(e) => logger.error(s"Deleting files of Library [$repositoryId] that no version uses failed", e)
    }: Unit

  private def deleteUnusedOf(repository: Repository): Unit =
    if fileStores.isReachable(repository) then txManager.asReadOnly(assetDao.getNeedingCleanup).foreach(deleteUnusedFiles(_))

  private def deleteUnusedFiles(assetId: String): Unit = purgePipeline.onceReleased {
    inTurn(assetId) {
      try
        val used = txManager.withTransaction {
          // A commit whose answer was lost can still be under way, and makes the files that it names used ones
          assetDao.lockInAnyState(Set(assetId))
          assetService.versionsOf(assetId).map(_.fileKey).toSet ++ assetDao.getCurrentImages(assetId).map(_.fileKey)
        }
        fileStores.of(RequestContext.getRepository).deleteUnused(assetId, used)
        txManager.withTransaction(assetDao.setNeedsCleanup(assetId, false)): Unit
      catch
        case NonFatal(e) =>
          logger.warn(s"Files of asset [$assetId] that no version uses are left. They are deleted daily and at the next start", e)
    }: Unit
  }

  def shutdown(): Unit =
    val timeout = settings.server.pipelineShutdownTimeout.seconds
    val deadline = timeout.fromNow
    while !changing.isEmpty && deadline.hasTimeLeft() do Thread.sleep(50)
    if !changing.isEmpty then
      logger.warn(s"Changes of versions under way after $timeout are left as they are: ${changing.asScala.mkString(", ")}")
