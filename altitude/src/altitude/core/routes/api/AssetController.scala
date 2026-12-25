package altitude.core.routes.api

import cask.Request
import cask.Response

import altitude.core.Api
import altitude.core.App
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireFeatures
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission
import altitude.core.util.BatchOp

class AssetController extends BaseController:
  private val prefix = "api/asset"

  // Each body is parsed inside `answeringJson`, so a malformed one, or an ID that is no UUID, is a JSON 400 and reaches no
  // statement
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(f"/$prefix/r/:repoId/move")
  def moveAssets(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      requireFeatures(BatchOp.Move.feature)
      val jsonIn: ujson.Obj = unscrubbedJson.get
      val folderId = uuidOf(jsonIn, Api.Field.FOLDER_ID)
      val assetIdSet = uuidsOf(jsonIn, Api.Field.ASSET_IDS)
      logger.trace(s"Moving assets ${assetIdSet.mkString(", ")} to $folderId")

      // A move out of the trash leaves an asset whose content is live again, as a restore does, and any move the External ones. It
      // names both, so the page follows up the others alone, which need not have a cell in its grid
      val result = App.altitude.service.library.moveAssetsToFolder(assetIdSet, folderId)
      val more = ujson.Obj(Api.Field.Asset.MOVED -> result.moved.size, Api.Field.Asset.EXTERNAL -> result.external.toSeq)
      restoreResponse(result.fromTrash, withUndo(more, result.change))
    }

  // A selection is sorted out of Triage as it is sent, with no confirmation. An ID that names no live triaged asset of the
  // Library is left out, so the answer says how many were sorted
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(f"/$prefix/r/:repoId/sort")
  def sortAssets(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      requireFeatures(BatchOp.Sort.feature)
      val assetIdSet = uuidsOf(unscrubbedJson.get, Api.Field.ASSET_IDS)
      logger.trace(s"Sorting assets ${assetIdSet.mkString(", ")} out of Triage")

      val change = App.altitude.service.triage.sortAssets(assetIdSet)
      jsonResponse(withUndo(ujson.Obj(Api.Field.Asset.SORTED -> change.numOfAssets), change))
    }

  @requireLogin()
  @requirePermission(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll)
  @cask.delete(f"/$prefix/r/:repoId/move")
  def moveAssetsToTrash(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val assetIdSet = uuidsOf(unscrubbedJson.get, Api.Field.ASSET_IDS)
      logger.trace(s"Recycling assets ${assetIdSet.mkString(", ")}")

      val result = App.altitude.service.library.recycleAssets(assetIdSet)
      val answer =
        ujson.Obj(Api.Field.Asset.RECYCLED -> result.recycled.size, Api.Field.Asset.EXTERNAL -> result.external.toSeq)
      jsonResponse(withUndo(answer, result.change))
    }

  // For API clients, as the purge below is: the page confirms a restore of picked assets first, whose dialog submits to
  // `BatchController.restore`
  @requireLogin()
  @requirePermission(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll)
  @cask.put(f"/$prefix/r/:repoId/restore")
  def restoreAssets(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val assetIdSet = uuidsOf(unscrubbedJson.get, Api.Field.ASSET_IDS)
      logger.trace(s"Restoring assets ${assetIdSet.mkString(", ")}")

      restoreResponse(App.altitude.service.library.restoreRecycledAssets(assetIdSet))
    }

  // For API clients: the page does not call it, but confirms a purge of picked assets first, whose dialog submits to
  // `BatchController.purge`. Nothing is asked here, and an ID that is not in the Trash of the Library is left out
  @requireLogin()
  @requirePermission(Permission.Purge)
  @cask.delete(f"/$prefix/r/:repoId/purge")
  def purgeSelectedAssets(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val assetIdSet = uuidsOf(unscrubbedJson.get, Api.Field.ASSET_IDS)
      logger.trace(s"Purging selected assets ${assetIdSet.mkString(", ")}")

      App.altitude.service.purge.purgeSelectedAssets(assetIdSet)
      jsonResponse(ujson.Obj())
    }

  initialize()
