package altitude.core.routes.web.partial

import cask.Request
import cask.Response

import scala.util.Try

import altitude.core.App
import altitude.core.Const
import altitude.core.Validators
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

class CurationActionController extends BaseController:
  private val prefix = "htmx/curation"

  @requireLogin()
  @requirePermission(Permission.CurateOwn, Permission.CurateAll)
  @cask.get(f"/$prefix/r/:repoId")
  def shell(repoId: String)(using request: Request): Response[String] = htmlResponse(htmx.html.curation())

  @requireLogin()
  @requirePermission(Permission.CurateOwn, Permission.CurateAll)
  @cask.get(f"/$prefix/r/:repoId/queue")
  def queue(repoId: String)(using request: Request): Response[String] =
    htmlResponse(htmx.html.curation_queue(App.altitude.service.curation.queue()))

  @requireLogin()
  @requirePermission(Permission.CurateOwn, Permission.CurateAll)
  @cask.get(f"/$prefix/r/:repoId/sequence/:sequenceId")
  def sequenceSet(repoId: String, sequenceId: String)(using request: Request): Response[String] =
    if !Validators.isUuid(sequenceId) then return textError(Const.Msg.Err.VALUE_NOT_A_UUID, 400)

    App.altitude.service.curation.sequenceSet(sequenceId) match
      case None => noContentResponse
      case set => htmlResponse(htmx.html.curation_set(set))

  @requireLogin()
  @requirePermission(Permission.CurateOwn, Permission.CurateAll)
  @cask.post(f"/$prefix/r/:repoId/selection")
  def selectionSet(repoId: String)(using request: Request): Response[String] =
    Try(selectionIds(unscrubbedJson.get)).toOption match
      case None => textError("Expected assetIds, a comma-separated list of UUIDs", 400)
      case Some(assetIds) if assetIds.size > Const.Curation.MAX_SELECTION =>
        logger.debug(s"Refused a Curation selection of ${assetIds.size} images")
        textError(s"Select up to ${Const.Curation.MAX_SELECTION} images to compare.", 400)
      case Some(assetIds) => htmlResponse(htmx.html.curation_set(App.altitude.service.curation.selectionSet(assetIds)))

  initialize()
