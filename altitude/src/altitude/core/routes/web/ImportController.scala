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

class ImportController(using caskLogger: cask.Logger, context: castor.Context) extends BaseController:
  private def imports = App.altitude.service.imports

  /** With Import off an old link to the page leads to Browse */
  @requireLogin()
  @requirePermission(Permission.Import)
  @rememberRepository()
  @cask.get(Urls.Page.imports.path)
  def pipeline(repoId: String): cask.Response[String] =
    if !App.altitude.settings.library.has(Feature.Import) then
      return cask.Response("", 302, Seq("Location" -> Urls.Page.library()), Nil)

    val stats = App.altitude.service.stats.getStats
    val history = imports.history(Const.ImportHistory.IMPORTS_STEP)
    val files = App.altitude.service.fileStores.stateOf(RequestContext.getRepository)
    htmlResponse(html.pipeline(stats = stats, history = history, watchFolders = WatchFolderController.list, files = files))

  /**
   * Opens an upload's Import. A `destFolderId` (none is Triage) takes Folders, and Organize as well as Import; `expectedFiles`
   * lets the Import history count the files yet to come as remaining.
   */
  @requireLogin()
  @requirePermission(Permission.Import)
  @cask.post(Urls.Import.uploads.path)
  def openImport(repoId: String)(using request: cask.Request): cask.Response[String] =
    answeringJson {
      requireFeatures(List(Feature.Import))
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

  /** None when absent or null; anything but a whole number from 0 that fits an Int is a `ValidationException` */
  private def expectedFiles(json: ujson.Obj): Option[Int] =
    json.obj.get(Api.Field.Import.EXPECTED_FILES).filterNot(_.isNull).map {
      case ujson.Num(files) if files >= 0 && files <= Int.MaxValue && files == files.floor => files.toInt
      case _ => throw ValidationException(Const.Msg.Err.EXPECTED_FILES_INVALID)
    }

  /** A text field of a JSON body, trimmed; none when it is absent, empty or no text */
  private def text(json: ujson.Obj, field: String): Option[String] =
    json.obj.get(field).flatMap(_.strOpt).map(_.trim).filter(_.nonEmpty)

  /**
   * Takes one file of an upload: the body is the file, `relPath` its path relative to what was chosen. The request waits while
   * the import queue is full. A file recorded but not handed to the pipeline is answered as failed, not as a failed request, so
   * the page does not send it again; so is a file whose destination folder is in the Trash, recorded failed and never staged.
   *
   * A refused file (a bad path, an empty file) is a 400 and is not recorded, refused before its body is read where the path says
   * so. An Import that is not the account's own upload is a 403, one that takes no more files a 409, as is any once Import is
   * off, and any a 503 while the Library is Unreachable, also before the body is read; the page stops on each of them.
   */
  @requireLogin()
  @requirePermission(Permission.Import)
  @cask.post("/import/r/:repoId/imports/:importId/files")
  def uploadFile(repoId: String, importId: String, relPath: String = "")(using request: cask.Request): cask.Response[String] =
    answeringUpload {
      requireFeatures(List(Feature.Import))
      imports.requireTakes(importId, relPath)

      // A request that says its length, as a browser's does, is failed for a lost destination before its body is staged
      val length = request.exchange.getRequestContentLength
      val lost = if length > 0 then imports.failOnArrival(importId, relPath, length) else None

      fileResponse(lost.getOrElse(imports.upload(importId, relPath, App.altitude.service.staging.stage(request.data))))
    }

  /**
   * Records as failed a file the page could not send after its retries; refused as [[uploadFile]] refuses a path and an Import,
   * but for Import that is off: it and [[closeImport]] end what was begun before, or that would stay in progress until the next
   * start
   */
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

  /**
   * No more files will come, whether the page sent them all or the upload was cancelled; the Import stays in progress until its
   * files are settled
   */
  @requireLogin()
  @requirePermission(Permission.Import)
  @cask.post("/import/r/:repoId/imports/:importId/close")
  def closeImport(repoId: String, importId: String): cask.Response[String] =
    answeringJson {
      imports.closeUpload(importId)
      jsonResponse(ujson.Obj())
    }

  /** An Import that takes no more files is a 409, which the page tells from a refused file's 400 */
  private def answeringUpload(f: => cask.Response[String]): cask.Response[String] =
    answeringJson {
      try f
      catch case ex: IllegalOperationException => jsonError(ex.getMessage, 409)
    }

  private def fileResponse(file: ImportFile): cask.Response[String] =
    val json = ujson.Obj(Api.Field.ID -> file.persistedId, Api.Field.Import.OUTCOME -> file.outcome.dbValue)
    file.reason.foreach(json(Api.Field.Import.REASON) = _)
    jsonResponse(json)

  /**
   * The import status feed of the path's Library, for an account holding Import in it. The account's sockets close when its
   * versions change (`ImportStatusWsActor.CloseAllFor`).
   */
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
