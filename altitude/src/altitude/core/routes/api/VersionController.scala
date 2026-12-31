package altitude.core.routes.api

import cask.Request
import cask.Response

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.ContentOfAnotherAssetException
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.Validators
import altitude.core.VersionConflictException
import altitude.core.VersionUnderWayException
import altitude.core.models.Asset
import altitude.core.models.EditRecipe
import altitude.core.models.Permission
import altitude.core.models.SeenVersion
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission
import altitude.core.util.Util

object VersionController:
  private val fields = Api.Field.Version

  def commentIn(text: String): Option[String] =
    Option(Util.withoutBlanksAround(text))
      .filter(_.nonEmpty)
      .map(Validators.validText(_, fields.COMMENT, Api.Constraints.MAX_VERSION_COMMENT_LENGTH))

  def latestVersionJson(asset: Asset): ujson.Obj =
    val (uprightWidth, uprightHeight) = asset.uprightSize
    val json = ujson.Obj(
      fields.VERSION -> asset.version,
      fields.FILE_KEY -> asset.fileKey,
      fields.FILE_NAME -> asset.fileName,
      fields.FILE_SIZE -> Util.humanReadableByteCount(asset.sizeBytes),
      fields.WIDTH -> asset.width,
      fields.HEIGHT -> asset.height,
      fields.UPRIGHT_WIDTH -> uprightWidth,
      fields.UPRIGHT_HEIGHT -> uprightHeight,
      Api.Field.Asset.SHOWN_URL -> Urls.Content.shown(asset)
    )
    App.altitude.service.version
      .originalUnder(asset)
      .foreach(original => json(fields.ORIGINAL_URL) = Urls.Content.shown(original))
    json

class VersionController extends BaseController:
  private val fields = Api.Field.Version
  private def versions = App.altitude.service.version

  @requireLogin()
  @requirePermission(Permission.EditImages)
  @cask.post(Urls.Version.add.path)
  def addVersion(repoId: String, assetId: String, seenVersion: Int, seenFileKey: String, comment: String = "")(using
      request: Request): Response[String] =
    answeringChange {
      val id = BaseController.uuid(assetId)
      val seen = SeenVersion(seenVersion, seenFileKey)
      val validComment = VersionController.commentIn(comment)
      versions.requireAddable(id, seen)

      versions.addUpload(id, seen, App.altitude.service.staging.stage(request.data), validComment)
    }

  @requireLogin()
  @requirePermission(Permission.EditImages)
  @cask.post(Urls.Version.edit.path)
  def saveEdit(repoId: String, assetId: String)(using request: Request): Response[String] =
    answeringChange {
      val body = unscrubbedJson.get
      val recipe = body.obj.getOrElse(Api.Field.Edit.RECIPE, throw ValidationException(Const.Msg.Err.EDIT_RECIPE_REQUIRED))
      versions.addEdit(BaseController.uuid(assetId), seenIn(body), EditRecipe.parse(recipe))
    }

  @requireLogin()
  @requirePermission(Permission.EditImages)
  @cask.put(Urls.Version.latest.path)
  def makeVersionLatest(repoId: String, assetId: String)(using request: Request): Response[String] =
    answeringChange {
      val body = unscrubbedJson.get
      versions.makeLatest(BaseController.uuid(assetId), seenIn(body), wholeNumberOf(body, fields.VERSION))
    }

  @requireLogin()
  @requirePermission(Permission.EditImages)
  @cask.delete(Urls.Version.latest.path)
  def deleteLatestVersion(repoId: String, assetId: String)(using request: Request): Response[String] =
    answeringChange(versions.deleteLatest(BaseController.uuid(assetId), seenIn(unscrubbedJson.get)))

  private def seenIn(body: ujson.Obj): SeenVersion =
    SeenVersion(wholeNumberOf(body, fields.SEEN_VERSION), textOf(body, fields.SEEN_FILE_KEY))

  private def answeringChange(change: => Asset): Response[String] =
    answeringJson {
      try jsonResponse(VersionController.latestVersionJson(change))
      catch
        case ex: VersionConflictException =>
          val state = VersionController.latestVersionJson(ex.latest)
          jsonResponse(ujson.Obj(Api.Field.ERROR -> ex.getMessage, fields.STATE -> state), 409)
        case ex: VersionUnderWayException => jsonError(ex.getMessage, 409)
        case ex: ContentOfAnotherAssetException =>
          jsonResponse(ujson.Obj(Api.Field.ERROR -> ex.getMessage, Api.Field.ASSET_ID -> ex.assetId), 400)
    }

  initialize()

class VersionCommentController extends BaseController:
  private val fields = Api.Field.Version

  @requireLogin()
  @requirePermission(Permission.EditImages)
  @cask.put(Urls.Version.comment.path)
  def setVersionComment(repoId: String, assetId: String)(using request: Request): Response[String] =
    answeringJson {
      val body = unscrubbedJson.get
      val of = SeenVersion(wholeNumberOf(body, fields.VERSION), textOf(body, fields.FILE_KEY))
      val comment = VersionController.commentIn(textOf(body, fields.COMMENT))
      App.altitude.service.version.setComment(BaseController.uuid(assetId), of, comment)
      jsonResponse(ujson.Obj(fields.COMMENT -> comment.fold(ujson.Null: ujson.Value)(ujson.Str(_))))
    }

  initialize()
