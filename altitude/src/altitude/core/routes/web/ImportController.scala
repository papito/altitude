package altitude.core.routes.web

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.Validators.ApiRequestValidator
import altitude.core.actors.ImportStatusWsActor
import altitude.core.models.Feature
import altitude.core.models.ImportFile
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.rememberRepository
import altitude.core.routes.decorators.requireFeatures
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission
import altitude.core.routes.web.partial.WatchFolderController

class ImportOffController extends BaseController:
  @requireLogin()
  @cask.get(Urls.Page.imports.path)
  def pipeline(repoId: String): cask.Response[String] = cask.Response("", 302, Seq("Location" -> Urls.Page.library()))

  initialize()

class ImportController(using caskLogger: cask.Logger, context: castor.Context) extends BaseController:
  private def imports = App.altitude.service.imports

  @requireLogin()
  @requirePermission(Permission.Import)
  @rememberRepository()
  @cask.get(Urls.Page.imports.path)
  def pipeline(repoId: String): cask.Response[String] =
    val stats = App.altitude.service.stats.getStats
    val history = imports.history(Const.ImportHistory.IMPORTS_STEP)
    val files = App.altitude.service.fileStores.stateOf(RequestContext.getRepository)
    htmlResponse(html.pipeline(stats = stats, history = history, watchFolders = WatchFolderController.list, files = files))

  @requireLogin()
  @requirePermission(Permission.Import)
  @cask.post(Urls.Import.uploads.path)
  def openImport(repoId: String)(using request: cask.Request): cask.Response[String] =
    answeringJson {
      val json = unscrubbedJson.get
      ApiRequestValidator(maxLengths = Map(Api.Field.Import.NAME -> Api.Constraints.MAX_IMPORT_NAME_LENGTH)).validate(json)

      val destFolderId = text(json, Api.Field.Import.DEST_FOLDER_ID)
      requireFeatures(destFolderId.map(_ => Feature.Folders))

      val opened = imports.openUpload(
        name = text(json, Api.Field.Import.NAME),
        destFolderId = destFolderId,
        expectedFiles = expectedFiles(json))
      jsonResponse(ujson.Obj(Api.Field.ID -> opened.persistedId))
    }

  private def expectedFiles(json: ujson.Obj): Option[Int] =
    json.obj.get(Api.Field.Import.EXPECTED_FILES).filterNot(_.isNull).map {
      case ujson.Num(files) if files >= 0 && files <= Int.MaxValue && files == files.floor => files.toInt
      case _ => throw ValidationException(Const.Msg.Err.EXPECTED_FILES_INVALID)
    }

  private def text(json: ujson.Obj, field: String): Option[String] =
    json.obj.get(field).flatMap(_.strOpt).map(_.trim).filter(_.nonEmpty)

  @requireLogin()
  @requirePermission(Permission.Import)
  @cask.post("/import/r/:repoId/imports/:importId/files")
  def uploadFile(repoId: String, importId: String, relPath: String = "")(using request: cask.Request): cask.Response[String] =
    answeringUpload {
      imports.requireTakes(importId, relPath)

      val length = request.exchange.getRequestContentLength
      val lost = if length > 0 then imports.failOnArrival(importId, relPath, length) else None

      fileResponse(lost.getOrElse(imports.upload(importId, relPath, App.altitude.service.staging.stage(request.data))))
    }

  @requireLogin()
  @requirePermission(Permission.Import)
  @cask.post("/import/r/:repoId/imports/:importId/failures")
  def recordFailedFile(repoId: String, importId: String)(using request: cask.Request): cask.Response[String] =
    answeringUpload {
      val json = unscrubbedJson.get
      ApiRequestValidator(required = List(Api.Field.Import.REL_PATH)).validate(json)
      val sizeBytes = json.obj.get(Api.Field.Import.SIZE_BYTES).flatMap(_.numOpt).map(_.toLong).filter(_ >= 0).getOrElse(0L)

      fileResponse(imports.addFailedFile(importId, json(Api.Field.Import.REL_PATH).str, sizeBytes))
    }

  @requireLogin()
  @requirePermission(Permission.Import)
  @cask.post("/import/r/:repoId/imports/:importId/close")
  def closeImport(repoId: String, importId: String): cask.Response[String] =
    answeringJson {
      imports.closeUpload(importId)
      jsonResponse(ujson.Obj())
    }

  private def answeringUpload(f: => cask.Response[String]): cask.Response[String] =
    answeringJson {
      try f
      catch case ex: IllegalOperationException => jsonError(ex.getMessage, 409)
    }

  private def fileResponse(file: ImportFile): cask.Response[String] =
    val json = ujson.Obj(Api.Field.ID -> file.persistedId, Api.Field.Import.OUTCOME -> file.outcome.dbValue)
    file.reason.foreach(json(Api.Field.Import.REASON) = _)
    jsonResponse(json)

  @cask.websocket(Urls.Import.status.path)
  def pipelineStatus(repoId: String)(using request: cask.Request): cask.WebsocketResult =
    feedSocket("an import status", repoId, needs = Some(Permission.Import))(
      opened = socket =>
        App.altitude.actorSystem ! ImportStatusWsActor.AddClient(socket.repositoryId, socket.account.persistedId, socket.client),
      closed = socket =>
        App.altitude.actorSystem !
          ImportStatusWsActor.RemoveClient(socket.repositoryId, socket.account.persistedId, socket.client)
    )

  initialize()
