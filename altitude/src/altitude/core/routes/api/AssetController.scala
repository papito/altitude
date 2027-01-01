package altitude.core.routes.api

import cask.Request
import cask.Response

import altitude.core.Api
import altitude.core.App
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.BaseController.uuid
import altitude.core.routes.DateTakenForm
import altitude.core.routes.decorators.requireFeatures
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission
import altitude.core.util.BatchOp

class AssetController extends BaseController:
  private val prefix = "api/asset"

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

      val result = App.altitude.service.library.moveAssetsToFolder(assetIdSet, folderId)
      val more = ujson.Obj(Api.Field.Asset.MOVED -> result.moved.size, Api.Field.Asset.EXTERNAL -> result.external.toSeq)
      restoreResponse(result.fromTrash, withUndo(more, result.change))
    }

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
  @requirePermission(Permission.EditMetadata)
  @cask.put(f"/$prefix/r/:repoId/date-taken/:assetId")
  def setDateTaken(repoId: String, assetId: String)(using request: Request): Response[String] =
    answeringJson {
      val change = App.altitude.service.library.setDateAlone(uuid(assetId), DateTakenForm.takenIn(unscrubbedJson.get))
      jsonResponse(withUndo(ujson.Obj("changed" -> change.numOfAssets), change))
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

  @requireLogin()
  @requirePermission(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll)
  @cask.put(f"/$prefix/r/:repoId/restore")
  def restoreAssets(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val assetIdSet = uuidsOf(unscrubbedJson.get, Api.Field.ASSET_IDS)
      logger.trace(s"Restoring assets ${assetIdSet.mkString(", ")}")

      restoreResponse(App.altitude.service.library.restoreRecycledAssets(assetIdSet))
    }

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
