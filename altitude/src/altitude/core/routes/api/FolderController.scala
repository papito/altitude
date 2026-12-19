package altitude.core.routes.api

import cask.Request
import cask.Response
import org.slf4j.Logger

import altitude.core.App
import altitude.core.Const
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.Folder
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.refusedView
import altitude.core.routes.decorators.requireLogin

class FolderController(using logger: Logger) extends BaseController:
  private val prefix = "api/folder"

  /**
   * The non-recycled folder tree; `numOfAssets` counts the assets in a folder and every folder beneath it. `triaged` has the
   * meaning it has on the People list: a client sends `true` only where triaged assets are in scope, in Triage and with the
   * triaged items shown, and only then does the tree list the Triaged folders and count the triaged assets; otherwise a count is
   * of the sorted assets. A Guest sees none of those, so its `triaged=true` is a 403.
   *
   * A folder of an External folder names it (`externalFolderId`), and its top folder has its status too (`externalFolderStatus`);
   * no other row has either. Guests read the tree, so neither the directory's path nor the reason of a status, which are an
   * Admin's to see, goes into it.
   */
  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId/tree")
  def getFolderTree(repoId: String, triaged: Option[Boolean] = None)(using request: Request): Response[String] =
    refusedView(Const.Search.View.DEFAULT, triaged, json = true) match
      case Some(refusal) => return refusal
      case None =>
    val tree = App.altitude.service.folder.getTree(showTriaged = triaged.contains(true))
    jsonResponse(toJson(tree, App.altitude.service.externalFolder.statuses()))

  // Hand-built rather than the model codec: the API is camelCase, and `isRoot` and the status are not model fields. `statuses`
  // are the External folders', by their top folders
  private def toJson(folder: Folder, statuses: Map[String, ExternalFolderStatus]): ujson.Obj =
    val row = ujson.Obj(
      "id" -> folder.persistedId,
      "parentId" -> folder.parentId,
      "name" -> folder.name,
      "numOfChildren" -> folder.numOfChildren,
      "numOfAssets" -> folder.numOfAssets,
      "isRoot" -> (folder.persistedId == folder.parentId),
      "isTriaged" -> folder.isTriaged,
      "children" -> ujson.Arr.from(folder.children.map(toJson(_, statuses)))
    )
    folder.externalFolderId.foreach(id => row("externalFolderId") = id)
    statuses.get(folder.persistedId).foreach(status => row("externalFolderStatus") = status.jsonValue)
    row

  initialize()
