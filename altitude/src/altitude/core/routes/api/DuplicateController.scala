package altitude.core.routes.api

import cask.Request
import cask.Response

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.models.NearDuplicateChoice
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

class DuplicateController extends BaseController:
  private val prefix = "api/duplicate"
  private val fields = Api.Field.Duplicate

  @requireLogin()
  @requirePermission(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll)
  @cask.post(f"/$prefix/r/:repoId/dismiss")
  def dismiss(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val change = App.altitude.service.nearDuplicate.dismiss(duplicateSetsIn(unscrubbedJson.get)(dismissedSet))
      jsonResponse(withUndo(ujson.Obj(fields.SETS -> change.sets.size, fields.ASSETS -> change.numOfAssets), change))
    }

  @requireLogin()
  @requirePermission(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll)
  @cask.post(f"/$prefix/r/:repoId/accept")
  def accept(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val choices = duplicateSetsIn(unscrubbedJson.get)(choiceIn)
      try
        val merge = App.altitude.service.nearDuplicate.accept(choices)
        val answer = ujson.Obj(fields.SETS -> merge.keptIds.size, fields.RECYCLED -> merge.recycle.assetIds.toList.sorted)
        jsonResponse(withUndo(answer, merge.change))
      catch case ex: IllegalOperationException => jsonError(ex.getMessage, 409)
    }

  private def duplicateSetsIn[A](json: ujson.Obj)(read: ujson.Obj => A): List[A] =
    val sets = json.value.get(fields.SETS).flatMap(_.arrOpt).map(_.toList).getOrElse(Nil)
    if sets.isEmpty || sets.size > Const.NearDuplicate.MAX_SETS then
      throw invalid(fields.SETS, s"Expected ${fields.SETS}, an array of 1 to ${Const.NearDuplicate.MAX_SETS} sets")
    sets.map {
      case set: ujson.Obj => read(set)
      case _ => throw invalid(fields.SETS, "Expected each set to be an object")
    }

  private def dismissedSet(set: ujson.Obj): Set[String] =
    val assetIds = uuidsOf(set, Api.Field.ASSET_IDS)
    if assetIds.size < 2 then throw invalid(Api.Field.ASSET_IDS, "A set needs at least two assets")
    assetIds

  private def choiceIn(set: ujson.Obj): NearDuplicateChoice =
    val choice = NearDuplicateChoice(uuidOf(set, fields.KEEP_ID), uuidsOf(set, fields.TRASH_IDS))
    if choice.trashIds.isEmpty || choice.trashIds(choice.keepId) then
      throw invalid(fields.TRASH_IDS, "A set needs assets to trash, other than the one to keep")
    choice

  initialize()
