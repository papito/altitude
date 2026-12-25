package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.DataScrubber
import altitude.core.DuplicateException
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.Validators.ApiRequestValidator
import altitude.core.models.Asset
import altitude.core.models.Feature
import altitude.core.models.Permission
import altitude.core.models.Person
import altitude.core.models.Stack
import altitude.core.routes.BaseController
import altitude.core.routes.api.EditController
import altitude.core.routes.decorators.requireFeatures
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission
import altitude.core.routes.decorators.visibleOnly
import altitude.core.service.AssetEditService
import altitude.core.service.PersonService.FaceTarget
import altitude.core.util.JsonCodec.++

class AssetActionController extends BaseController:
  private val prefix = "htmx/asset"

  // A Person name in a Face correction is trimmed and held to the rename dialog's length rules
  private val nameScrubber = DataScrubber(trim = List(Api.Field.Person.NAME))
  private val nameMaxLength = Map(Api.Field.Person.NAME -> Api.Constraints.MAX_NAME_LENGTH)
  private val nameMinLength = Map(Api.Field.Person.NAME -> Api.Constraints.MIN_NAME_LENGTH)

  /**
   * The asset's detail modal, or its JSON when asked for. Both carry the asset's Edit when it has one, whether the account may
   * edit it, and, for a holder of Edit images, why an asset no Edit may change is refused. Both say so of an External asset whose
   * original cannot be read now, which the page then does not ask for, and which Stack the asset is in. The disk is asked each
   * time, so once a drive is back the next detail has the original. Everybody is told that much, and nobody here which directory
   * it is or why.
   */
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
        val json = asset.toBrowserJson ++ ujson.Obj(Api.Field.Edit.EDITABLE -> detail.isEditable)
        detail.edit.foreach(edit => json(Api.Field.Edit.EDIT) = edit)
        detail.refusal.foreach(why => json(Api.Field.Edit.REFUSAL) = why)
        asset.contentKey.foreach(key => json(Api.Field.Asset.CONTENT_KEY) = key)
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
            detail.edit.map(ujson.write(_)),
            detail.isEditable,
            detail.refusal,
            detail.isOriginalUnavailable,
            detail.stack))
      }

  /** An asset as its detail shows it. `refusal` is why no Edit may change it, told a holder of Edit images alone */
  private case class ShownAsset(
      asset: Asset,
      edit: Option[ujson.Obj],
      isEditable: Boolean,
      refusal: Option[String],
      isOriginalUnavailable: Boolean,
      stack: Option[Stack])

  private def detailOf(assetId: String): ShownAsset =
    val asset = visibleOnly(App.altitude.service.asset.getById(assetId))
    val isUnavailable = App.altitude.service.asset.isOriginalUnavailable(asset)
    // Without Edit images there is no Edit toggle, so no refusal to explain
    val holdsEdit = RequestContext.holds(Permission.EditImages)
    val whyNot =
      AssetEditService.whyNotEditable(asset).orElse(Option.when(isUnavailable)(C.Msg.Err.ORIGINAL_UNAVAILABLE))
    ShownAsset(
      asset,
      edit = App.altitude.service.assetEdit.editOf(asset, isUnavailable).map(EditController.stateJson),
      isEditable = holdsEdit && whyNot.isEmpty,
      refusal = whyNot.filter(_ => holdsEdit),
      isOriginalUnavailable = isUnavailable,
      stack = App.altitude.service.stack.stackOf(asset)
    )

  /** The Detail panel's People and Details sections, read in one snapshot; for an asset in the trash, People is read-only */
  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId/detail-panel/:assetId")
  def showDetailPanel(repoId: String, assetId: String)(using request: Request): Response[String] =
    answering {
      val detail = App.altitude.service.asset.detailOf(assetId)
      visibleOnly(detail.asset): Unit
      htmlResponse(htmx.html.detail_panel(detail))
    }

  /**
   * Change: gives the Face to the Person of `personId`, or to the Person named `name` (matched in any case, or created). A Face
   * gone or moved meanwhile is a 404; a Face of an asset in the trash, a 409.
   */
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

      val move = App.altitude.service.person.moveFace(faceId, target)
      logger.info(
        s"Moved face [$faceId] of asset [${move.face.assetId.get}] from person [${move.source.persistedId}] " +
          s"to [${move.target.persistedId}]${if move.sourceDeleted then ", deleting the source" else ""}")

      peopleSection(
        move.face.assetId.get,
        C.Msg.FaceCorrection.MOVED.format(move.target.name.getOrElse("")),
        Option.when(move.sourceDeleted)(move.source))
    }

  /**
   * Name: names the Face's Person as a whole, `personId` being the Person the panel showed with the Face. A Face given to someone
   * else meanwhile is a 404; a Person who has a name by now, a 409, as the client's section is stale.
   */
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

  /**
   * Merge: merges the Face's Person as a whole into the named Person `destPersonId`, with the same stale-state answers as Name.
   * It merges People, so it needs Organize rather than Edit metadata as the other corrections do.
   */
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

  /** Remove: deletes the Face and its files */
  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.delete(f"/$prefix/r/:repoId/face/:faceId")
  def removeFace(repoId: String, faceId: String)(using request: Request): Response[String] =
    answering {
      requireFeatures(List(Feature.People))
      val removal = App.altitude.service.person.removeFace(faceId)
      logger.info(
        s"Removed face [$faceId] of person [${removal.person.persistedId}] from asset [${removal.face.assetId.get}]" +
          s"${if removal.personDeleted then ", deleting the person" else ""}")

      peopleSection(
        removal.face.assetId.get,
        C.Msg.FaceCorrection.REMOVED.format(removal.person.name.getOrElse("")),
        Option.when(removal.personDeleted)(removal.person))
    }

  /** The People section after a correction, carrying its message, any Person it deleted and, after a merge, both People */
  private def peopleSection(
      assetId: String,
      message: String,
      deletedPerson: Option[Person] = None,
      merge: Option[(Person, Person)] = None): Response[String] =
    val asset: Asset = App.altitude.service.asset.getById(assetId)
    val faces = App.altitude.service.person.getAssetFacesForDetail(assetId)
    htmlResponse(htmx.html.detail_panel_people(asset, faces, Some(message), deletedPerson, merge))

  initialize()
