package altitude.core.routes.web.partial

import cask.Request
import cask.Response
import play.twirl.api.Html

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.models.AccountType
import altitude.core.models.Feature
import altitude.core.models.NamedPath
import altitude.core.models.Permission
import altitude.core.models.WatchFolder
import altitude.core.models.WatchFolderSpec
import altitude.core.routes.BaseController
import altitude.core.routes.BaseController.uuid
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireFeatures
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

object WatchFolderController:
  private val DIALOG_FIELD_OF_ERROR = Map(
    FieldConst.WatchFolder.NAME -> Api.Field.WatchFolder.NAME,
    FieldConst.WatchFolder.PATH -> Api.Field.WatchFolder.PATH,
    FieldConst.WatchFolder.DEST_FOLDER_ID -> Api.Field.WatchFolder.DEST_FOLDER_ID
  )

  /** The dialog's fields. `storedName` is what an edit's title shows, whatever was typed; `destination` is the chip's path. */
  case class Form(
      watchFolderId: Option[String] = None,
      name: String = "",
      path: String = "",
      keepsStructure: Boolean = false,
      destFolderId: Option[String] = None,
      deletesImported: Boolean = false,
      storedName: Option[String] = None,
      destination: Option[String] = None):

    /** A destination only with "Keep folder structure" on */
    def spec: WatchFolderSpec = WatchFolderSpec(name, path, destFolderId.filter(_ => keepsStructure), deletesImported)

  object Form:
    def of(watchFolder: WatchFolder): Form =
      Form(
        watchFolderId = watchFolder.id,
        name = watchFolder.name,
        path = watchFolder.path,
        keepsStructure = watchFolder.destFolderId.isDefined,
        destFolderId = watchFolder.destFolderId,
        deletesImported = watchFolder.deletesImported,
        storedName = Some(watchFolder.name)
      )

    /** A switch arrives as the text of its hidden input, "true" or "false" */
    def ofWatchFolderBody(json: ujson.Obj): Form =
      def text(field: String): String = json.obj.get(field).flatMap(_.strOpt).getOrElse("")
      def isOn(field: String): Boolean =
        json.obj.get(field).exists(value => value.strOpt.contains("true") || value.boolOpt.contains(true))

      Form(
        watchFolderId = Option(text(Api.Field.WatchFolder.WATCH_FOLDER_ID)).filter(_.nonEmpty),
        name = text(Api.Field.WatchFolder.NAME),
        path = text(Api.Field.WatchFolder.PATH),
        keepsStructure = isOn(Api.Field.WatchFolder.KEEPS_STRUCTURE),
        destFolderId = Option(text(Api.Field.WatchFolder.DEST_FOLDER_ID).trim).filter(_.nonEmpty),
        deletesImported = isOn(Api.Field.WatchFolder.DELETES_IMPORTED)
      )

  private def isAdmin: Boolean = RequestContext.getAccount.accountType == AccountType.Admin

  /** An Admin's cards carry their actions */
  def list: Html = htmx.html.watch_folders(App.altitude.service.watchFolder.cards(), isAdmin)

/** The Import page's Watch folders: any holder of Import reads the cards; every write is an Admin's */
class WatchFolderController extends BaseController:
  import WatchFolderController.*

  private def watchFolders = App.altitude.service.watchFolder

  @requireLogin()
  @requirePermission(Permission.Import)
  @cask.get(Urls.WatchFolder.list.path)
  def htmxList(repoId: String)(using request: Request): Response[String] =
    htmlResponse(WatchFolderController.list)

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.WatchFolder.addDialog.path)
  def showAddDialog(repoId: String)(using request: Request): Response[String] =
    htmlResponse(rendered(Form()))

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.WatchFolder.editDialog.path)
  def showEditDialog(repoId: String, watchFolderId: String)(using request: Request): Response[String] =
    answering {
      htmlResponse(rendered(Form.of(watchFolders.getById(uuid(watchFolderId)))))
    }

  /** Owned by the request's Admin. A destination that is no folder of the Library is a 404. */
  @requireLogin()
  @requireAdmin()
  @cask.post(Urls.WatchFolder.add.path)
  def htmxAdd(repoId: String)(using request: Request): Response[String] =
    answering {
      val form = submittedForm
      saving(form) {
        val added = watchFolders.add(form.spec)
        dialogSuccessResponse(ujson.Obj("message" -> s"Watch folder ${added.name} added"))
      }
    }

  /**
   * The editing Admin owns the Watch folder from here on. With Folders off it keeps its destination, of which the form says
   * nothing.
   */
  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.WatchFolder.edit.path)
  def htmxEdit(repoId: String)(using request: Request): Response[String] =
    answering {
      val submitted = submittedForm
      val id = uuid(submitted.watchFolderId.getOrElse(throw ValidationException(C.Msg.Err.VALUE_REQUIRED)))
      val stored = watchFolders.getById(id)
      val form =
        if App.altitude.settings.library.has(Feature.Folders) then submitted
        else submitted.copy(keepsStructure = stored.destFolderId.isDefined, destFolderId = stored.destFolderId)
      saving(form.copy(storedName = Some(stored.name))) {
        val edited = watchFolders.update(id, form.spec)
        dialogSuccessResponse(ujson.Obj("message" -> s"Watch folder ${edited.name} saved"))
      }
    }

  /**
   * The notice once "Delete imported files" is on: how many files a scan would find at `path` now, or the warning alone for a
   * path that cannot be a Watch folder's. `watchFolderId` is the one edited, whose own path is no overlap.
   */
  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.WatchFolder.deletionNotice.path)
  def deletionNotice(repoId: String, path: String = "", watchFolderId: String = "")(using request: Request): Response[String] =
    answering {
      val self = Option(watchFolderId).filter(_.nonEmpty).map(uuid)
      htmlResponse(includes.html.watch_folder_deletion_notice(watchFolders.fileCount(path, self)))
    }

  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.WatchFolder.pause.path)
  def htmxPause(repoId: String)(using request: Request): Response[String] =
    answering {
      watchFolders.pause(watchFolderIdOf(unscrubbedJson.get))
      noContentResponse
    }

  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.WatchFolder.resume.path)
  def htmxResume(repoId: String)(using request: Request): Response[String] =
    answering {
      watchFolders.resume(watchFolderIdOf(unscrubbedJson.get))
      noContentResponse
    }

  /** Starts a scan and answers at once. A paused Watch folder, or one whose destination is in the Trash, is a 409. */
  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.WatchFolder.scan.path)
  def htmxScan(repoId: String)(using request: Request): Response[String] =
    answering {
      val id = watchFolderIdOf(unscrubbedJson.get)
      logger.info(s"Account [${RequestContext.getAccount.persistedId}] asked for a scan of Watch folder [$id]")
      watchFolders.scanNow(id): Unit
      noContentResponse
    }

  /** The failed files are read again by the next scans */
  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.WatchFolder.retry.path)
  def htmxRetry(repoId: String)(using request: Request): Response[String] =
    answering {
      watchFolders.retryFailed(watchFolderIdOf(unscrubbedJson.get)): Unit
      noContentResponse
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.WatchFolder.removeDialog.path)
  def showRemoveDialog(repoId: String, watchFolderId: String)(using request: Request): Response[String] =
    answering {
      htmlResponse(htmx.html.remove_watch_folder_dialog(watchFolders.getById(uuid(watchFolderId))))
    }

  @requireLogin()
  @requireAdmin()
  @cask.delete(Urls.WatchFolder.remove.path)
  def htmxRemove(repoId: String, watchFolderId: String)(using request: Request): Response[String] =
    answering {
      val watchFolder = watchFolders.getById(uuid(watchFolderId))
      watchFolders.remove(watchFolder.persistedId)
      dialogSuccessResponse(ujson.Obj("message" -> s"Watch folder ${watchFolder.name} removed"))
    }

  /** With Folders off the dialog has no field for a destination, so a form with one is of a page from before */
  private def submittedForm(using request: Request): Form =
    val json = unscrubbedJson.get
    requireFeatures(Option.when(json.obj.contains(Api.Field.WatchFolder.KEEPS_STRUCTURE))(Feature.Folders))
    Form.ofWatchFolderBody(json)

  private def watchFolderIdOf(json: ujson.Obj): String =
    uuid(
      json.obj
        .get(Api.Field.WatchFolder.WATCH_FOLDER_ID)
        .flatMap(_.strOpt)
        .getOrElse(throw ValidationException(C.Msg.Err.VALUE_REQUIRED)))

  // With the destination's path for its chip (a folder that is not the Library's is a 404) and, with deletion on, the file count
  private def rendered(form: Form, errors: Map[String, String] = Map.empty): Html =
    val destination = form.destFolderId.map {
      folderId =>
        App.altitude.service.imports.pathOf(App.altitude.service.folder.getById(uuid(folderId)).persistedId, NamedPath.SEPARATOR)
    }
    val fileCount = if form.deletesImported then watchFolders.fileCount(form.path, form.watchFolderId) else None
    val scanInterval = App.altitude.settings.server.watchFolderScanInterval
    htmx.html.watch_folder_form(form.copy(destination = destination), fileCount, scanInterval, errors)

  /** Runs the write, or answers the form again with its errors. "Keep folder structure" with no folder is refused here. */
  private def saving(form: Form)(write: => Response[String]): Response[String] =
    submitting(rendered(form, _), fieldOf = DIALOG_FIELD_OF_ERROR) {
      if form.keepsStructure && form.destFolderId.isEmpty then
        throw invalid(Api.Field.WatchFolder.DEST_FOLDER_ID, C.Msg.Err.DESTINATION_REQUIRED)
      write
    }

  initialize()
