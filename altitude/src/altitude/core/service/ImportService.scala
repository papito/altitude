package altitude.core.service

import java.nio.file.Files
import java.nio.file.Path
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.Await
import scala.concurrent.duration.Duration
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.ImportDestinationException
import altitude.core.ImportDestinationException.Why
import altitude.core.RequestContext
import altitude.core.ValidationException
import altitude.core.dao.ImportDao
import altitude.core.dao.ImportFileDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.Asset
import altitude.core.models.Feature
import altitude.core.models.Folder
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryChange
import altitude.core.models.HistoryDetail
import altitude.core.models.HistoryNumbers
import altitude.core.models.HistoryProperty
import altitude.core.models.HistoryValues
import altitude.core.models.Import
import altitude.core.models.ImportEntry
import altitude.core.models.ImportFile
import altitude.core.models.ImportFiles
import altitude.core.models.ImportHistory
import altitude.core.models.ImportOrigin
import altitude.core.models.ImportOutcome
import altitude.core.models.ImportSource
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.LibrarySettings
import altitude.core.models.Permission
import altitude.core.pipeline.DropCause
import altitude.core.pipeline.DropCause.Kind
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.transactions.TransactionManager
import altitude.core.util.RelPath
import altitude.core.util.Util

object ImportService:
  private val TRIAGE = "Triage"
  private val BROWSE = "Browse"

  def placeOf(destination: Option[String], library: LibrarySettings): String =
    if destination.isEmpty && library.has(Feature.Triage) then TRIAGE
    else if library.has(Feature.Folders) then destination.getOrElse(FolderService.TOP_LEVEL)
    else BROWSE

  val INTERRUPTED = "Interrupted by a restart"

  val EXTERNAL_IN_THE_WAY: String = Const.Msg.Err.DESTINATION_FOLDER_NAME.format(Const.Msg.Err.FOLDER_NAME_EXTERNAL)
  private val UPLOAD_FAILED = "Upload failed"
  private val MAX_LOGGED_PATH_LENGTH = 512

  private def logged(name: Option[String]): String =
    name.fold("")(n => s" \"${Util.printable(n, Api.Constraints.MAX_IMPORT_NAME_LENGTH)}\"")

  private def logged(relPath: String): String = Util.printable(relPath, MAX_LOGGED_PATH_LENGTH)

class ImportService(val app: Altitude):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  private val importDao: ImportDao = app.DAO.imports
  private val fileDao: ImportFileDao = app.DAO.importFile
  private val txManager: TransactionManager = app.txManager
  private val listeners = CopyOnWriteArrayList[(String, Import) => Unit]()

  def open(
      source: ImportSource,
      name: Option[String] = None,
      destFolderId: Option[String] = None,
      watchFolderId: Option[String] = None,
      expectedFiles: Option[Int] = None): Import =
    require(source != ImportSource.ExternalFolder, "openExternal opens the Import of an External folder's scan")
    txManager.withTransaction {
      destFolderId.foreach {
        folderId =>
          app.service.folder.lockTree()
          app.service.folder.requireDestination(folderId)
      }
      watchFolderId.foreach(app.service.watchFolder.getById)
      opened(
        Import(
          source = source,
          name = name.map(Util.withControlCharactersReplaced),
          watchFolderId = watchFolderId,
          destFolderId = destFolderId,
          expectedFiles = expectedFiles))
    }

  def openExternal(externalFolderId: String, expectedFiles: Option[Int] = None): Import =
    txManager.withTransaction {
      val top = app.service.folder.getById(app.service.externalFolder.requireOpen(externalFolderId).folderId)
      opened(
        Import(
          source = ImportSource.ExternalFolder,
          name = Some(top.name),
          externalFolderId = Some(externalFolderId),
          destFolderId = top.id,
          expectedFiles = expectedFiles))
    }

  private def opened(wanted: Import): Import =
    if wanted.expectedFiles.exists(_ < 0) then throw ValidationException(Const.Msg.Err.EXPECTED_FILES_INVALID)

    val added = importDao.add(wanted.copy(accountId = Some(RequestContext.getAccount.persistedId)))
    logger.info(
      s"Opened Import [${added.persistedId}]: ${added.source.dbValue}${ImportService.logged(added.name)}. " +
        s"Repo: ${RequestContext.getRepository.persistedId}")
    changed(added.persistedId)
    added

  def openUpload(name: Option[String] = None, destFolderId: Option[String] = None, expectedFiles: Option[Int] = None): Import =
    app.service.fileStores.refuseUnreachable(RequestContext.getRepository)
    txManager.withTransaction {
      destFolderId.foreach {
        folderId =>
          app.service.folder.getById(folderId): Unit
          requireOrganize()
      }
      open(ImportSource.Upload, name, destFolderId, expectedFiles = expectedFiles)
    }

  private def requireOrganize(): Unit =
    if !RequestContext.holds(Permission.Organize) then
      throw ForbiddenException(Const.Msg.Err.FORBIDDEN_PERMISSION.format(Permission.Organize.label))

  def destinationOf(importFileId: String): Option[Folder] =
    txManager.asReadOnly {
      val anImport = importDao.getById(fileDao.getById(importFileId).importId)
      if anImport.destFolderId.isDefined then app.service.folder.lockTree()
      lostDestination(anImport).foreach(reason => throw ImportDestinationException(Why.InTrash, reason))
      anImport.destFolderId.map(app.service.folder.getById)
    }

  private def lostDestination(anImport: Import): Option[String] =
    anImport.destFolderId
      .filter(app.service.folder.getById(_).isRecycled)
      .map(_ => Const.Msg.Err.DESTINATION_IN_TRASH)

  private def ownUpload(importId: String): Import =
    val found = importDao.getById(importId)
    val isOwn = RequestContext.account.value.flatMap(_.id).exists(found.accountId.contains)
    if found.source != ImportSource.Upload || !isOwn then throw ForbiddenException(Const.Msg.Err.FORBIDDEN_UPLOAD)
    found

  private def ownUploadTakingFiles(importId: String): Import =
    val found = ownUpload(importId)
    if found.destFolderId.isDefined then requireOrganize()
    found

  def requireTakes(importId: String, relPath: String): Unit =
    RelPath.segments(relPath): Unit
    txManager.asReadOnly {
      if ownUploadTakingFiles(importId).isComplete then throw complete
    }
    app.service.fileStores.refuseUnreachable(RequestContext.getRepository)

  def failOnArrival(importId: String, relPath: String, sizeBytes: Long): Option[ImportFile] =
    RelPath.segments(relPath): Unit
    txManager.withTransaction {
      failedOnArrival(ownUploadTakingFiles(importId), relPath).map(failedArriving(importId, relPath, sizeBytes, _))
    }

  private def failedOnArrival(anImport: Import, relPath: String): Option[String] =
    Option
      .when(relPath.contains('\u0000'))(Const.Msg.Err.PATH_HOLDS_NUL)
      .orElse(lostDestination(anImport))
      .orElse(externalInTheWay(anImport.destFolderId, RelPath.segments(relPath).init))

  def externalInTheWay(destFolderId: Option[String], folderPath: Seq[String]): Option[String] =
    for
      destination <- destFolderId
      first <- folderPath.headOption
      if app.service.folder.isNameOfExternal(destination, Util.withControlCharactersReplaced(first))
    yield ImportService.EXTERNAL_IN_THE_WAY

  private def failedArriving(importId: String, relPath: String, sizeBytes: Long, reason: String): ImportFile =
    // PostgreSQL cannot store a NUL in text
    val recorded = if relPath.contains('\u0000') then Util.printable(relPath, Int.MaxValue) else relPath
    val file = addFailed(importId, recorded, sizeBytes, reason)
    logger.info(
      s"Import file [${file.persistedId}] \"${ImportService.logged(relPath)}\" of Import [$importId] is failed on arrival: $reason")
    file

  def addFailed(importId: String, relPath: String, sizeBytes: Long, reason: String): ImportFile =
    txManager.withTransaction {
      // Not `addFile` and `settle`: PostgreSQL checks every foreign key of a row that a transaction writes twice, and those
      // locks can deadlock with a write of the account or a removal of the External folder
      if importDao.addSettled(importId, ImportOutcome.Failed) == 0 then
        importDao.getById(importId): Unit
        throw complete

      val failed = ImportFile(importId = importId, relPath = relPath, sizeBytes = sizeBytes, outcome = ImportOutcome.Failed)
      val file = fileDao.add(failed.copy(reason = Some(reason)))
      logger.debug(s"Added Import file [${file.persistedId}] \"${ImportService.logged(relPath)}\" to Import [$importId], failed")
      changed(importId)
      file
    }

  private def complete = IllegalOperationException("This import has already ended.")

  def upload(
      importId: String,
      relPath: String,
      staged: Path,
      pipeline: ImportPipelineService = app.service.importPipeline): ImportFile =
    val (names, file) =
      try
        val names = RelPath.segments(relPath)
        val size = Files.size(staged)
        if size == 0 then throw ValidationException(Const.Msg.Err.EMPTY_FILE)
        val file = txManager.withTransaction {
          failedOnArrival(ownUploadTakingFiles(importId), relPath) match
            case Some(reason) => failedArriving(importId, relPath, size, reason)
            case None => addFile(importId, relPath, size)
        }
        (names, file)
      catch
        case NonFatal(refused) =>
          app.service.staging.discard(staged)
          throw refused

    if file.outcome == ImportOutcome.Failed then
      app.service.staging.discard(staged)
      return file

    try
      val described = app.service.intake
        .fileToAsset(names.last, staged)
        .copy(origin = Some(ImportOrigin(file.persistedId, names.init)))
      val context =
        PipelineContext(RequestContext.getRepository, Some(RequestContext.getAccount), RequestContext.permissions.value)
      Await.result(pipeline.addToQueue((described, context)), Duration.Inf)
      file
    catch
      case NonFatal(failure) =>
        val cause = DropCause.of(failure)
        val reason = cause.reason
        val message = s"Import file [${file.persistedId}] \"${ImportService.logged(relPath)}\" of Import [$importId] failed " +
          s"before the pipeline: $reason"
        if cause.isExpected then logger.warn(message) else logger.warn(message, failure)
        app.service.staging.discard(staged)
        settle(file.persistedId, ImportOutcome.Failed, reason = Some(reason))
        file.copy(outcome = ImportOutcome.Failed, reason = Some(reason))

  def addFailedFile(importId: String, relPath: String, sizeBytes: Long): ImportFile =
    RelPath.segments(relPath): Unit
    txManager.withTransaction {
      ownUploadTakingFiles(importId): Unit
      failedArriving(importId, relPath, sizeBytes, ImportService.UPLOAD_FAILED)
    }

  def addFile(importId: String, relPath: String, sizeBytes: Long): ImportFile =
    txManager.withTransaction {
      if importDao.addPending(importId) == 0 then
        importDao.getById(importId): Unit
        throw complete

      val file = fileDao.add(ImportFile(importId = importId, relPath = relPath, sizeBytes = sizeBytes))
      logger.debug(s"Added Import file [${file.persistedId}] \"${ImportService.logged(relPath)}\" to Import [$importId]")
      changed(importId)
      file
    }

  def settle(fileId: String, outcome: ImportOutcome, reason: Option[String] = None, assetId: Option[String] = None): Unit =
    require(outcome != ImportOutcome.Pending, "A file settles with an outcome other than pending")

    txManager.withTransaction {
      val file = fileDao.getById(fileId)
      assetId.foreach(app.DAO.asset.getIncludingRecoverable)

      if fileDao.settle(fileId, outcome, reason, assetId) == 1 then
        val counted = importDao
          .fileSettled(file.importId, outcome)
          .getOrElse(throw BaseDao.notFound(importDao.tableName, file.importId))
        logger.debug(
          s"Import file [$fileId] \"${ImportService.logged(file.relPath)}\" of Import [${file.importId}] is ${outcome.dbValue}")
        changed(file.importId)
        if !counted.isInProgress then recordClosed(counted)
      else
        logger.warn(
          s"Import file [$fileId] \"${ImportService.logged(file.relPath)}\" was settled already: left as it is, not " +
            outcome.dbValue)
    }

  def settleDropped(fileId: String, asset: Asset, cause: DropCause): Unit =
    require(RequestContext.conn.value.isEmpty, "A dropped file is settled in a transaction of its own")
    try
      txManager.withTransaction {
        cause.kind match
          case Kind.Duplicate =>
            app.service.asset.getByChecksum(asset.checksum).filter(_.isPipelineProcessed) match
              case Some(existing) =>
                settle(fileId, ImportOutcome.Duplicate, reason = Some(placeOf(existing)), assetId = existing.id)
              case None => settle(fileId, ImportOutcome.Failed, reason = Some(Const.Msg.Err.COPY_NOT_IN_LIBRARY))
          case Kind.Unsupported => settle(fileId, ImportOutcome.Unsupported, reason = Some(cause.reason))
          case Kind.Undecodable | Kind.ExternalInTheWay | Kind.NoFaultOfFile | Kind.FaultOfFile =>
            settle(fileId, ImportOutcome.Failed, reason = Some(cause.reason))
      }
    catch
      case NonFatal(e) =>
        logger.error(s"Settling Import file [$fileId] by its drop cause failed; failing it instead", e)
        settle(fileId, ImportOutcome.Failed, reason = Some(cause.reason))

  private def placeOf(asset: Asset): String =
    if asset.isTriaged then ImportService.TRIAGE
    else ImportService.placeOf(Some(pathOf(asset.folderId)), app.settings.library)

  def pathOf(folderId: String, separator: String = RelPath.SEPARATOR): String =
    app.service.folder.pathsOf(Set(folderId), separator)(folderId)

  def releaseDestinations(folderIds: Set[String]): Unit =
    txManager.withTransaction {
      val released = importDao.releaseDestinations(app.service.folder.pathsOf(folderIds))
      if released > 0 then logger.debug(s"$released closed Imports keep the path of a folder that is deleted")
    }

  def close(importId: String): Unit =
    txManager.withTransaction {
      importDao.markComplete(importId) match
        case Some(completed) =>
          logger.info(s"Import [$importId] is complete")
          changed(importId)
          if !completed.isInProgress then recordClosed(completed)
        case None => importDao.getById(importId): Unit
    }

  private def recordClosed(closed: Import): Unit =
    if closed.imported > 0 then
      val files = fileDao.ofImport(closed.persistedId, Some(ImportOutcome.Imported), HistoryDetail.MAX_FILES)
      val (action, actor, destinationId) = closed.source match
        case ImportSource.Upload => (HistoryAction.Uploaded, uploaderOf(closed, files), closed.destFolderId)
        case ImportSource.WatchFolder => (HistoryAction.WatchFolderImported, None, closed.destFolderId)
        case ImportSource.ExternalFolder => (HistoryAction.ExternalFolderImported, None, None)
      val destination = app.service.folder.pathsOf(destinationId.toSet).values.toList
      def number(outcome: ImportOutcome): Option[Int] = Some(closed.count(outcome)).filter(_ > 0)

      app.service.libraryHistory.recordImport(
        LibraryHistoryEntry(
          action = action,
          actor = actor,
          assets = Some(closed.imported),
          detail = HistoryDetail(
            names = closed.name.toList,
            changes = destination.map(path => HistoryChange(HistoryProperty.Folder, to = HistoryValues.of(path))),
            numbers = HistoryNumbers(
              duplicate = number(ImportOutcome.Duplicate),
              unsupported = number(ImportOutcome.Unsupported),
              failed = number(ImportOutcome.Failed)),
            files = files.map(file => RelPath.nameOf(file.relPath))
          )
        ))

  private def uploaderOf(upload: Import, imported: List[ImportFile]): Option[AccountSnapshot] =
    upload.accountId match
      case Some(accountId) => Some(AccountSnapshot.of(app.DAO.user.getById(accountId)))
      case None => app.DAO.asset.getByIds(imported.flatMap(_.assetId).toSet).headOption.map(_.originalOwner)

  def closeUpload(importId: String): Unit =
    txManager.withTransaction {
      ownUpload(importId): Unit
      close(importId)
    }

  def startup(): Unit =
    failInterrupted()
    pruneOrLog()

  def failInterrupted(): Unit =
    app.service.repository.forEachRepository {
      repository =>
        val (failed, closed) = txManager.withTransaction {
          val failed = fileDao.failPending(ImportService.INTERRUPTED)
          val closed = importDao.closeInterrupted()
          closed.foreach(recordClosed)
          (failed, closed.size)
        }
        if closed > 0 then
          logger.warn(
            s"Closed $closed Imports a restart interrupted, failing $failed pending Import files. Repo: ${repository.name}")
    }

  def prune(): Unit =
    val days = app.settings.server.importHistoryDays
    app.service.watchFolder.forgetAbsent(if days == 0 then Const.WatchFolder.FORGET_AFTER_DAYS else days)

    if days == 0 then logger.debug("The Import history is kept forever: nothing to prune")
    else
      val cutoff = OffsetDateTime.now(ZoneOffset.UTC).minusDays(days)
      app.service.repository.forEachRepository {
        repository =>
          val pruned = txManager.withTransaction(importDao.deleteClosedBefore(cutoff))
          if pruned > 0 then logger.info(s"Pruned $pruned Imports older than $days days. Repo: ${repository.name}")
          else logger.debug(s"No Import older than $days days to prune. Repo: ${repository.name}")
      }

  def pruneOrLog(): Unit =
    try prune()
    catch case NonFatal(e) => logger.error("Pruning the Import history failed", e)

  def getById(importId: String): Import =
    txManager.asReadOnly {
      importDao.getById(importId)
    }

  def history(shown: Int): ImportHistory =
    txManager.asReadOnly {
      val listed = importDao.list(shown)
      val names =
        app.DAO.user.getByIds(listed.records.flatMap(_.accountId).toSet).map(account => account.persistedId -> account.name).toMap
      val destinations = app.service.folder.pathsOf(listed.records.flatMap(_.destFolderId).toSet)
      val interrupted = fileDao.havingReason(
        listed.records.filter(anImport => !anImport.isInProgress && anImport.failed > 0).map(_.persistedId).toSet,
        ImportOutcome.Failed,
        ImportService.INTERRUPTED)

      val entries = listed.records.map {
        anImport =>
          ImportEntry(
            anImport,
            openedAt = anImport.createdAt.map(Util.instantOf),
            deliveredBy = anImport.accountId.flatMap(names.get),
            destination = anImport.destPath.orElse(anImport.destFolderId.map(destinations)),
            isInterrupted = interrupted.contains(anImport.persistedId)
          )
      }
      ImportHistory(entries, listed.total)
    }

  def filesShown(importId: String, outcome: Option[ImportOutcome], shown: Int): ImportFiles =
    txManager.asReadOnly {
      ImportFiles(importDao.getById(importId), outcome, fileDao.ofImport(importId, outcome, shown))
    }

  def onChange(listener: (String, Import) => Unit): Unit = listeners.add(listener): Unit

  private def changed(importId: String): Unit =
    val repositoryId = RequestContext.getRepository.persistedId
    txManager.afterCommit {
      val committed = getById(importId)
      listeners.forEach(_(repositoryId, committed))
    }
