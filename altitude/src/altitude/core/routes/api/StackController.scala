package altitude.core.routes.api

import cask.Request
import cask.Response

import altitude.core.Api
import altitude.core.App
import altitude.core.models.Permission
import altitude.core.models.Stack
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

class StackController extends BaseController:
  private val prefix = "api/stack"

  @requireLogin()
  @requirePermission(Permission.Organize, Permission.CurateOwn, Permission.CurateAll)
  @cask.post(f"/$prefix/r/:repoId")
  def stackAssets(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      stackResponse(App.altitude.service.stack.stack(uuidListOf(unscrubbedJson.get, Api.Field.ASSET_IDS)))
    }

  @requireLogin()
  @requirePermission(Permission.Organize, Permission.CurateOwn, Permission.CurateAll)
  @cask.delete(f"/$prefix/r/:repoId")
  def unstackAssets(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val shown = App.altitude.service.stack.unstack(uuidsOf(unscrubbedJson.get, Api.Field.ASSET_IDS))
      jsonResponse(ujson.Obj(Api.Field.Stack.SHOWN -> shown.size))
    }

  @requireLogin()
  @requirePermission(Permission.Organize, Permission.CurateOwn, Permission.CurateAll)
  @cask.put(f"/$prefix/r/:repoId/primary")
  def makePrimary(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      stackResponse(App.altitude.service.stack.makePrimary(uuidOf(unscrubbedJson.get, Api.Field.ASSET_ID)))
    }

  @requireLogin()
  @requirePermission(Permission.Organize, Permission.CurateOwn, Permission.CurateAll)
  @cask.delete(f"/$prefix/r/:repoId/member")
  def remove(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val removal = App.altitude.service.stack.remove(uuidOf(unscrubbedJson.get, Api.Field.ASSET_ID))
      jsonResponse(withUndo(stackJson(removal.left), removal.change))
    }

  private def stackResponse(stack: Stack): Response[String] = jsonResponse(stackJson(Some(stack)))

  private def stackJson(stack: Option[Stack]): ujson.Obj =
    ujson.Obj(Api.Field.Stack.STACK -> stack.fold[ujson.Value](ujson.Null)(_.toJson))

  initialize()
