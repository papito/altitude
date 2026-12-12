package altitude.core.routes.api

import cask.Request
import cask.Response
import org.slf4j.Logger

import altitude.core.Api
import altitude.core.App
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

class AssetController(using logger: Logger) extends BaseController:
  private val prefix = "api/asset"

  // Each body is parsed inside `answeringJson`, so a malformed one, or an ID that is no UUID, is a JSON 400 and reaches no
  // statement
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(f"/$prefix/r/:repoId/move")
  def moveAssets(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val jsonIn: ujson.Obj = unscrubbedJson.get
      val folderId = uuidOf(jsonIn, Api.Field.FOLDER_ID)
      val assetIdSet = uuidsOf(jsonIn, Api.Field.ASSET_IDS)
      logger.trace(s"Moving assets ${assetIdSet.mkString(", ")} to $folderId")

      // A move out of the trash leaves an asset whose content is live again, as a restore does
      restoreResponse(App.altitude.service.library.moveAssetsToFolder(assetIdSet, folderId).fromTrash)
    }

  // A selection is sorted out of Triage as it is sent, with no confirmation. An ID that names no live triaged asset of the
  // Library is left out, so the answer says how many were sorted
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(f"/$prefix/r/:repoId/sort")
  def sortAssets(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val assetIdSet = uuidsOf(unscrubbedJson.get, Api.Field.ASSET_IDS)
      logger.trace(s"Sorting assets ${assetIdSet.mkString(", ")} out of Triage")

      jsonResponse(ujson.Obj(Api.Field.Asset.SORTED -> App.altitude.service.library.sortAssets(assetIdSet)))
    }

  @requireLogin()
  @requirePermission(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll)
  @cask.delete(f"/$prefix/r/:repoId/move")
  def moveAssetsToTrash(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val assetIdSet = uuidsOf(unscrubbedJson.get, Api.Field.ASSET_IDS)
      logger.trace(s"Recycling assets ${assetIdSet.mkString(", ")}")

      App.altitude.service.library.recycleAssets(assetIdSet)
      jsonResponse(ujson.Obj())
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

      App.altitude.service.library.purgeSelectedAssets(assetIdSet)
      jsonResponse(ujson.Obj())
    }

  initialize()
