package altitude.core.routes.api

import cask.Request
import cask.Response

import altitude.core.Api
import altitude.core.App
import altitude.core.RequestContext
import altitude.core.models.LibraryChange
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.featuresOff
import altitude.core.routes.decorators.requireAnyOf
import altitude.core.routes.decorators.requireFeatures
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireMember

object UndoController:
  def mayUndo(change: LibraryChange): Boolean = RequestContext.holds(change.anyOf*) && featuresOff(change.feature).isEmpty

  private def requireMayUndo(request: Request, change: LibraryChange): Unit =
    requireAnyOf(request, change.kind)(change.anyOf*)
    requireFeatures(change.feature)

class UndoController extends BaseController:
  import UndoController.*

  private val prefix = "api/undo"
  private val fields = Api.Field.Undo

  @requireLogin()
  @requireMember()
  @cask.post(f"/$prefix/r/:repoId")
  def undoChange(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val undoId = uuidOf(unscrubbedJson.get, fields.UNDO)
      val undos = App.altitude.service.undo
      requireMayUndo(request, undos.changeOf(undoId))

      val undone = undos.undo(undoId)
      jsonResponse(
        ujson.Obj(
          fields.KIND -> undone.kind,
          fields.IS_UNDONE -> undone.isUndone,
          fields.BACK -> undone.back,
          fields.LEFT -> undone.left))
    }

  initialize()
