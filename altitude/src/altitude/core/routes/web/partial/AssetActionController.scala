package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.DataScrubber
import altitude.core.DuplicateException
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.Validators.ApiRequestValidator
import altitude.core.models.Asset
import altitude.core.models.Feature
import altitude.core.models.Permission
import altitude.core.models.Person
import altitude.core.models.Stack
import altitude.core.routes.BaseController
import altitude.core.routes.api.VersionController
import altitude.core.routes.decorators.mayChangeVersions
import altitude.core.routes.decorators.maySeeOlderVersions
import altitude.core.routes.decorators.refusedView
import altitude.core.routes.decorators.requireFeatures
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireMember
import altitude.core.routes.decorators.requirePermission
import altitude.core.routes.decorators.visibleOnly
import altitude.core.service.AssetRules
import altitude.core.service.PersonService.FaceTarget
import altitude.core.util.JsonCodec.++

class AssetActionController extends BaseController:
  private val prefix = "htmx/asset"

  private val nameScrubber = DataScrubber(trim = List(Api.Field.Person.NAME))
  private val nameMaxLength = Map(Api.Field.Person.NAME -> Api.Constraints.MAX_NAME_LENGTH)
  private val nameMinLength = Map(Api.Field.Person.NAME -> Api.Constraints.MIN_NAME_LENGTH)

  @requireLogin()
  @cask.get(Urls.AssetDetail.modal.path)
  def showAssetDetailModal(repoId: String, assetId: String)(using request: Request): Response[String] =
    val contentType = request.exchange.getRequestHeaders.getFirst("Content-Type")
    val accept = request.exchange.getRequestHeaders.getFirst("Accept")

    val isJsonFormat =
      (contentType != null && contentType.contains("application/json")) ||
        (accept != null && accept.contains("application/json"))
    if isJsonFormat then
      answeringJson {
        val detail = detailOf(assetId)
        import detail.asset
        val json = asset.toBrowserJson ++ ujson.Obj(
          Api.Field.Edit.EDITABLE -> detail.isEditable,
          Api.Field.Asset.SHOWN_URL -> Urls.Content.shown(asset))
        detail.latestVersion.foreach(version => json(Api.Field.Version.LATEST_VERSION) = version)
        detail.refusal.foreach(why => json(Api.Field.Edit.REFUSAL) = why)
        if detail.isOriginalUnavailable then json(Api.Field.Asset.ORIGINAL_UNAVAILABLE) = true
        detail.stack.foreach(stack => json(Api.Field.Stack.STACK) = stack.toJson)
        jsonResponse(json)
      }
    else
      answering {
        val detail = detailOf(assetId)
        htmlResponse(
          htmx.html.view_image_detail_modal(
            detail.asset,
            detail.latestVersion.map(ujson.write(_)),
            detail.isEditable,
            detail.refusal,
            detail.isOriginalUnavailable,
            detail.stack
          ))
      }

  private case class ShownAsset(
      asset: Asset,
      latestVersion: Option[ujson.Obj],
      isEditable: Boolean,
      refusal: Option[String],
      isOriginalUnavailable: Boolean,
      stack: Option[Stack])

  private def detailOf(assetId: String): ShownAsset =
    val asset = visibleOnly(App.altitude.service.asset.getById(assetId))
    val whyNot = AssetRules.whyNotEditable(asset)
    ShownAsset(
      asset,
      latestVersion = Option.when(maySeeOlderVersions)(VersionController.latestVersionJson(asset)),
      isEditable = mayChangeVersions && whyNot.isEmpty,
      refusal = whyNot.filter(_ => mayChangeVersions),
      isOriginalUnavailable = !asset.isRaw && App.altitude.service.asset.isOriginalUnavailable(asset),
      stack = App.altitude.service.stack.stackOf(asset)
    )

  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId/detail-panel/:assetId")
  def showDetailPanel(repoId: String, assetId: String, triaged: Option[Boolean] = None)(using
      request: Request): Response[String] =
    refusedView(C.Search.View.DEFAULT, triaged).getOrElse {
      answering {
        val detail = App.altitude.service.asset.detailOf(assetId)
        visibleOnly(detail.asset): Unit
        val versions = if maySeeOlderVersions then App.altitude.service.version.newestFirst(assetId) else Nil
        htmlResponse(htmx.html.detail_panel(detail, versions, offersTriaged = triaged.contains(true)))
      }
    }

  @requireLogin()
  @requireMember()
  @cask.post(f"/$prefix/r/:repoId/date-rows")
  def dateRows(repoId: String)(using request: Request): Response[String] =
    answering {
      htmlResponse(htmx.html.date_rows(App.altitude.service.asset.getByIds(rowAssetIds("Date rows"))))
    }

  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.put(f"/$prefix/r/:repoId/face/:faceId/person")
  def changeFacePerson(repoId: String, faceId: String)(using request: Request): Response[String] =
    answering {
      requireFeatures(List(Feature.People))
      val json: ujson.Obj = nameScrubber.scrub(unscrubbedJson.get)
      val personId = json.obj.get(Api.Field.PERSON_ID).flatMap(_.strOpt).filter(_.nonEmpty)
      val name = json.obj.get(Api.Field.Person.NAME).flatMap(_.strOpt).filter(_.nonEmpty)

      val target = (personId, name) match
        case (Some(id), None) =>
          ApiRequestValidator(uuid = List(Api.Field.PERSON_ID)).validate(json)
          FaceTarget.ExistingPerson(id)
        case (None, Some(personName)) =>
          ApiRequestValidator(maxLengths = nameMaxLength, minLengths = nameMinLength).validate(json)
          FaceTarget.Named(personName)
        case _ => throw ValidationException(C.Msg.Err.FACE_TARGET_REQUIRED)

      movedTo(faceId, target)
    }

  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.put(f"/$prefix/r/:repoId/face/:faceId/person/name")
  def nameFacePerson(repoId: String, faceId: String)(using request: Request): Response[String] =
    answering {
      requireFeatures(List(Feature.People))
      val json: ujson.Obj = nameScrubber.scrub(unscrubbedJson.get)
      ApiRequestValidator(
        required = List(Api.Field.PERSON_ID, Api.Field.Person.NAME),
        uuid = List(Api.Field.PERSON_ID),
        maxLengths = nameMaxLength,
        minLengths = nameMinLength
      ).validate(json)
      val personId = json(Api.Field.PERSON_ID).str
      val name = json(Api.Field.Person.NAME).str

      try
        val naming = App.altitude.service.person.nameFacePerson(faceId, personId, name)
        logger.info(
          s"Named person [$personId] [${naming.after.name.get}], formerly [${naming.before.name.get}], " +
            s"from face [$faceId] of asset [${naming.face.assetId.get}]")

        peopleSection(naming.face.assetId.get, C.Msg.FaceCorrection.NAMED.format(naming.before.name.get, naming.after.name.get))
      catch
        case _: DuplicateException =>
          logger.debug(s"Name [$name] for person [$personId] of face [$faceId] is held by another person")
          textError(C.Msg.Err.PERSON_NAME_ALREADY_EXISTS, 400)
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(f"/$prefix/r/:repoId/face/:faceId/person/merge")
  def mergeFacePerson(repoId: String, faceId: String)(using request: Request): Response[String] =
    answering {
      requireFeatures(List(Feature.People))
      val json: ujson.Obj = unscrubbedJson.get
      val ids = List(Api.Field.PERSON_ID, Api.Field.Person.DEST_PERSON_ID)
      ApiRequestValidator(required = ids, uuid = ids).validate(json)
      val personId = json(Api.Field.PERSON_ID).str
      val destId = json(Api.Field.Person.DEST_PERSON_ID).str

      val merge = App.altitude.service.person.mergeFacePerson(faceId, personId, destId)
      logger.info(
        s"Merged person [$personId] [${merge.before.name.get}] into [$destId] [${merge.after.name.get}] " +
          s"from face [$faceId] of asset [${merge.face.assetId.get}]")

      peopleSection(
        merge.face.assetId.get,
        C.Msg.FaceCorrection.MERGED.format(merge.before.name.get, merge.after.name.get),
        merge = Some(merge.before -> merge.after))
    }

  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.delete(f"/$prefix/r/:repoId/face/:faceId/person")
  def removeFaceMatch(repoId: String, faceId: String)(using request: Request): Response[String] =
    answering {
      requireFeatures(List(Feature.People))
      movedTo(faceId, FaceTarget.Unknown)
    }

  private def movedTo(faceId: String, target: FaceTarget): Response[String] =
    val move = App.altitude.service.person.moveFace(faceId, target)
    logger.info(
      s"Moved face [$faceId] of asset [${move.face.assetId.get}] from person [${move.source.persistedId}] " +
        s"to [${move.target.persistedId}]${if move.sourceDeleted then ", deleting the source" else ""}")

    peopleSection(
      move.face.assetId.get,
      C.Msg.FaceCorrection.MOVED.format(move.target.name.getOrElse("")),
      Option.when(move.sourceDeleted)(move.source))

  private def peopleSection(
      assetId: String,
      message: String,
      deletedPerson: Option[Person] = None,
      merge: Option[(Person, Person)] = None): Response[String] =
    val asset: Asset = App.altitude.service.asset.getById(assetId)
    val faces = App.altitude.service.person.getAssetFacesForDetail(assetId)
    htmlResponse(htmx.html.detail_panel_people(asset, faces, Some(message), deletedPerson, merge))

  initialize()
