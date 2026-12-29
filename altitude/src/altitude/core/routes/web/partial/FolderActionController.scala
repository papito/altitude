package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.DuplicateException
import altitude.core.IllegalOperationException
import altitude.core.Urls
import altitude.core.models.Folder
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

class FolderActionController extends BaseController:
  private val prefix = "htmx/folder"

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
    htmlResponse(htmx.html.folders())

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
          val payload = htmx.html.add_folder_dialog(
            fieldErrors = errors,
            formJson = form,
            parentId = fieldText(form, Api.Field.Folder.PARENT_ID),
            fromTriage = fromTriage
          )
          dialogFormValidationResponse(payload)
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Folder.rename.path)
  def htmxRenameFolder(repoId: String)(using request: Request): Response[String] =
    answering {
      val jsonIn: ujson.Obj = FolderForm.scrubbed(unscrubbedJson.get)
      val folderId = uuidOf(jsonIn, Api.Field.ID)
      submitting(
        errors =>
          htmx.html
            .rename_folder_dialog(
              title = C.UI.RENAME_FOLDER_DIALOG_TITLE,
              fieldErrors = errors,
              formJson = jsonIn,
              id = folderId),
        taken = Some(Api.Field.Folder.NAME -> C.Msg.Err.FOLDER_NAME_EXISTS)
      ) {
        FolderForm.validate(jsonIn, required = Nil)
        val newName = fieldText(jsonIn, Api.Field.Folder.NAME)
        App.altitude.service.folder.rename(folderId = folderId, newName = newName)
        cask.Response(newName, 200, Seq(("Content-Type", "text/html")))
      }
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(f"/$prefix/r/:repoId/move")
  def htmxMoveFolder(repoId: String, movedFolderId: String, newParentId: String)(using request: Request): Response[String] =
    logger.trace(s"Moving folder $movedFolderId to $newParentId")

    if movedFolderId == newParentId then return cask.Response("", 400, Seq(("Content-Type", "text/html")))

    answering {
      try jsonResponse(withUndo(ujson.Obj(), App.altitude.service.folder.move(movedFolderId, newParentId)))
      catch
        case ex: DuplicateException =>
          cask.Response(FolderForm.nameTaken(ex), 409, Seq(("Content-Type", "text/html")))
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.delete(Urls.Folder.delete.path)
  def htmxDeleteFolder(repoId: String, id: String, onlyEmpty: Boolean = false)(using request: Request): Response[String] =
    answering {
      if onlyEmpty && App.altitude.service.watchFolder.targeting(id).nonEmpty then
        throw IllegalOperationException("A Watch folder imports into the folder")
      dialogSuccessResponse(withUndo(ujson.Obj(), App.altitude.service.library.deleteFolderById(id, onlyEmpty)))
    }

  initialize()
