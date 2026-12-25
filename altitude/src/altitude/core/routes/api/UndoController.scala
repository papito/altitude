package altitude.core.routes.api

import cask.Request
import cask.Response

import altitude.core.Api
import altitude.core.App
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireAnyOf
import altitude.core.routes.decorators.requireFeatures
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireMember

class UndoController extends BaseController:
  private val prefix = "api/undo"
  private val fields = Api.Field.Undo

  /**
   * Takes back the change that the body's Undo names. No decorator can know that change's Permissions and Feature, so they are
   * checked here, before the change is undone.
   */
  @requireLogin()
  @requireMember()
  @cask.post(f"/$prefix/r/:repoId")
  def undoChange(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val undoId = uuidOf(unscrubbedJson.get, fields.UNDO)
      val undos = App.altitude.service.undo
      val change = undos.changeOf(undoId)
      requireAnyOf(request, change.kind)(change.anyOf*)
      requireFeatures(change.feature)

      val undone = undos.undo(undoId)
      jsonResponse(
        ujson.Obj(
          fields.KIND -> undone.kind,
          fields.IS_UNDONE -> undone.isUndone,
          fields.BACK -> undone.back,
          fields.LEFT -> undone.left))
    }

  initialize()
