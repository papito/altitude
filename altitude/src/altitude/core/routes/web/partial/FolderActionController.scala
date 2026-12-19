package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response
import org.slf4j.Logger

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.DuplicateException
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.models.Folder
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

class FolderActionController(using logger: Logger) extends BaseController:
  private val prefix = "htmx/folder"

  /** The explorer requests the dialog with its view, which the form carries back to the add: Triage's adds a Triaged folder */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/add-folder")
  def showAddFolderDialog(repoId: String, parentId: String, view: Option[String] = None)(using
      request: Request): Response[String] =
    htmlResponse(htmx.html.add_folder_dialog(parentId = parentId, fromTriage = openedInTriage(view)))

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/rename-folder")
  def showRenameFolderDialog(repoId: String, id: String, parentId: Option[String] = None)(using
      request: Request): Response[String] =
    answering {
      val folder: Folder = App.altitude.service.folder.getById(id)
      htmlResponse(
        htmx.html.rename_folder_dialog(
          title = C.UI.RENAME_FOLDER_DIALOG_TITLE,
          existingName = Some(folder.name),
          id = id
        ))
    }

  /** The Delete confirmation warns of the Watch folders that sort files into the folder or below it */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/delete-folder")
  def showDeleteFolderDialog(repoId: String, id: String, parentId: Option[String] = None)(using
      request: Request): Response[String] =
    answering {
      val folder: Folder = App.altitude.service.folder.getById(id)
      htmlResponse(
        htmx.html.delete_folder_dialog(
          title = C.UI.DELETE_FOLDER_DIALOG_TITLE,
          folder = folder,
          watchFolders = App.altitude.service.watchFolder.targeting(folder.persistedId)))
    }

  /**
   * The Move to folder dialog in its form of picked assets; over a whole search `BatchController.confirmDialog` answers it. It
   * lists the Triaged folders with the others when it is opened in Triage or with `triaged=true` ([[offersTriaged]]), and never
   * an External folder, which nothing is moved into. Its form carries the view back to the move: a new folder made in Triage is a
   * Triaged folder.
   */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/move-to-folder")
  def showMoveToFolderDialog(repoId: String, view: Option[String] = None, triaged: Option[Boolean] = None)(using
      request: Request): Response[String] =
    val showTriaged = offersTriaged(view, triaged)
    htmlResponse(
      htmx.html.move_to_folder_dialog(
        App.altitude.service.folder.getDestinationTree(showTriaged),
        offersTriaged = showTriaged,
        fromTriage = openedInTriage(view)))

  @requireLogin()
  @cask.get(Urls.Folder.tab.path)
  def showFoldersTab(repoId: String)(using request: Request): Response[String] =
    val payload = "<!doctype html>" + htmx.html.folders()
    cask.Response(payload, 200, Seq(("Content-Type", "text/html")))

  /**
   * Adds the folder the form names, or with its additional fields several, all or none (`FolderForm.addedAll`). A parent that is
   * no folder of the repository, one in the Trash, or one of an External folder is a form error, as a refused name is, not a 404
   * or 409. The folders are Triaged folders when the form's view is Triage's. In any other view a name a Triaged folder holds
   * there adds nothing and takes that folder into Browse, which the success detail says (`FolderForm.adoptedNames`).
   */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.post(Urls.Folder.add.path)
  def htmxAddFolder(repoId: String)(using request: Request): Response[String] =
    answering {
      val form = FolderForm.scrubbed(unscrubbedJson.get)
      val fromTriage = submittedInTriage(form)

      FolderForm.addedAll(form, fromTriage) match
        case Right(added) => dialogSuccessResponse(ujson.Obj(FolderForm.adoptedNames(added)))
        case Left(errors) =>
          logger.debug(s"Adding no folder: ${errors.mkString(", ")}")
          val payload = "<!doctype html>" + htmx.html.add_folder_dialog(
            fieldErrors = errors,
            formJson = form,
            // The form names its parent, but for a request that no page made
            parentId = form.value.get(Api.Field.Folder.PARENT_ID).flatMap(_.strOpt).getOrElse(""),
            fromTriage = fromTriage
          )
          dialogFormValidationResponse(payload)
    }

  /** The root folder and a folder of an External folder are a 409 */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Folder.rename.path)
  def htmxRenameFolder(repoId: String)(using request: Request): Response[String] =
    val jsonIn: ujson.Obj = FolderForm.scrubbed(unscrubbedJson.get)

    def responseWithValidationErrors(errors: Map[String, String], folderId: String): Response[String] =
      val payload = "<!doctype html>" + htmx.html.rename_folder_dialog(
        title = C.UI.RENAME_FOLDER_DIALOG_TITLE,
        fieldErrors = errors,
        formJson = jsonIn,
        id = folderId
      )
      dialogFormValidationResponse(payload)

    try FolderForm.validate(jsonIn, required = List(Api.Field.ID), uuid = List(Api.Field.ID))
    catch
      case validationException: ValidationException =>
        return responseWithValidationErrors(validationException.errors.toMap, folderId = jsonIn(Api.Field.ID).str)

    val newName = jsonIn(Api.Field.Folder.NAME).str
    val folderId = jsonIn(Api.Field.ID).str

    answering {
      try
        App.altitude.service.folder.rename(folderId = folderId, newName = newName)
        cask.Response(newName, 200, Seq(("Content-Type", "text/html")))
      catch
        // The name rule applied to the normalized name (`Validators.validName`)
        case ex: ValidationException => responseWithValidationErrors(ex.errors.toMap, folderId = folderId)
        case ex: DuplicateException =>
          responseWithValidationErrors(Map(Api.Field.Folder.NAME -> FolderForm.nameTaken(ex)), folderId = folderId)
    }

  /** A destination that is not the repository's is a 400, not a 404. A folder of an External folder at either end is a 409. */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(f"/$prefix/r/:repoId/move")
  def htmxMoveFolder(repoId: String, movedFolderId: String, newParentId: String)(using request: Request): Response[String] =
    logger.trace(s"Moving folder $movedFolderId to $newParentId")

    // A folder cannot be moved under itself
    if movedFolderId == newParentId then return cask.Response("", 400, Seq(("Content-Type", "text/html")))

    answering {
      try
        App.altitude.service.folder.move(movedFolderId, newParentId)
        cask.Response("", 200, Seq(("Content-Type", "text/html")))
      catch
        case ex: DuplicateException =>
          cask.Response(FolderForm.nameTaken(ex), 409, Seq(("Content-Type", "text/html")))
    }

  /** The root folder and a folder of an External folder are a 409 */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.delete(Urls.Folder.delete.path)
  def htmxDeleteFolder(repoId: String, id: String)(using request: Request): Response[String] =
    answering {
      App.altitude.service.library.deleteFolderById(id)
      cask.Response("", 200, Seq(("Content-Type", "text/html")))
    }

  initialize()
