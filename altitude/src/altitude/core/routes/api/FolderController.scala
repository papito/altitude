package altitude.core.routes.api

import cask.Request
import cask.Response

import altitude.core.App
import altitude.core.Const
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.Folder
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.refusedView
import altitude.core.routes.decorators.requireLogin

class FolderController extends BaseController:
  private val prefix = "api/folder"

  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId/tree")
  def getFolderTree(repoId: String, triaged: Option[Boolean] = None)(using request: Request): Response[String] =
    refusedView(Const.Search.View.DEFAULT, triaged, json = true) match
      case Some(refusal) => return refusal
      case None =>
    val tree = App.altitude.service.folder.getTree(showTriaged = triaged.contains(true))
    jsonResponse(toJson(tree, App.altitude.service.externalFolder.statuses()))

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
