package altitude.core.routes.api

import cask.Request
import cask.Response
import org.slf4j.Logger

import altitude.core.App
import altitude.core.Const
import altitude.core.models.Folder
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.refusedView
import altitude.core.routes.decorators.requireLogin

class FolderController(using logger: Logger) extends BaseController:
  private val prefix = "api/folder"

  /**
   * The non-recycled folder tree; `numOfAssets` counts the assets in a folder and every folder beneath it. Only `triaged=true`
   * lists the Triaged folders, as the People list takes it: a client sends it only where triaged assets are in scope, in Triage
   * and with the triaged items shown. A Guest sees none of those, so its `triaged=true` is a 403.
   */
  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId/tree")
  def getFolderTree(repoId: String, triaged: Option[Boolean] = None)(using request: Request): Response[String] =
    refusedView(Const.Search.View.DEFAULT, triaged, json = true) match
      case Some(refusal) => return refusal
      case None =>
    jsonResponse(toJson(App.altitude.service.folder.getTree(showTriaged = triaged.contains(true))))

  // Hand-built rather than the model codec: the API is camelCase and `isRoot` is not a model field
  private def toJson(folder: Folder): ujson.Obj =
    ujson.Obj(
      "id" -> folder.persistedId,
      "parentId" -> folder.parentId,
      "name" -> folder.name,
      "numOfChildren" -> folder.numOfChildren,
      "numOfAssets" -> folder.numOfAssets,
      "isRoot" -> (folder.persistedId == folder.parentId),
      "isTriaged" -> folder.isTriaged,
      "children" -> ujson.Arr.from(folder.children.map(toJson))
    )

  initialize()
