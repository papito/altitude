package altitude.core.routes.api

import cask.Request
import cask.Response
import org.slf4j.Logger

import altitude.core.Api
import altitude.core.App
import altitude.core.ValidationException
import altitude.core.models.CurationOutcome
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

class CurationController(using logger: Logger) extends BaseController:
  private val prefix = "api/curation"
  private val fields = Api.Field.Curation

  /** The number of Sequences in the queue; the client never adds or subtracts */
  @requireLogin()
  @requirePermission(Permission.CurateOwn, Permission.CurateAll)
  @cask.get(f"/$prefix/r/:repoId/count")
  def count(repoId: String)(using request: Request): Response[String] =
    jsonResponse(ujson.Obj(fields.COUNT -> App.altitude.service.curation.countQueue()))

  /**
   * Keeps the Picks, recycles the others and answers with each Pick that left its Sequence, the frames it recycled and its Undo,
   * for the client to post back to `reopen`. A Sequence's set names the Sequence it was read as (`sequenceId`), a selection's
   * none
   */
  @requireLogin()
  @requirePermission(Permission.CurateOwn, Permission.CurateAll)
  @cask.post(f"/$prefix/r/:repoId/resolve")
  def resolve(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val jsonIn = unscrubbedJson.get
      val sequenceId = Option.unless(jsonIn.value.get(fields.SEQUENCE_ID).forall(_.isNull))(uuidOf(jsonIn, fields.SEQUENCE_ID))
      val (keepIds, recycleIds) = (uuidsOf(jsonIn, fields.KEEP_IDS), uuidsOf(jsonIn, fields.RECYCLE_IDS))
      outcomeResponse(App.altitude.service.curation.resolve(keepIds, recycleIds, sequenceId))
    }

  /**
   * Recycles a Bundle's or a frame's assets as the grid's Recycle does, and answers the frames it recycled and its Undo, which
   * also puts them back in the albums and Locations they left
   */
  @requireLogin()
  @requirePermission(Permission.CurateOwn, Permission.CurateAll)
  @cask.post(f"/$prefix/r/:repoId/recycle")
  def recycle(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      outcomeResponse(App.altitude.service.curation.recycle(uuidsOf(unscrubbedJson.get, Api.Field.ASSET_IDS)))
    }

  /**
   * The Undo of a `resolve` or a `recycle`, the one it answered; a duplicate left in the trash is reported as a restore does. An
   * Undo that is not one is refused as no longer valid, as an expired one is.
   */
  @requireLogin()
  @requirePermission(Permission.CurateOwn, Permission.CurateAll)
  @cask.post(f"/$prefix/r/:repoId/reopen")
  def reopen(repoId: String)(using request: Request): Response[String] =
    answeringJson {
      val undo = unscrubbedJson.get.value
        .get(fields.UNDO)
        .flatMap(_.strOpt)
        .getOrElse(throw ValidationException(s"Expected ${fields.UNDO}, the Undo an outcome answered"))
      restoreResponse(App.altitude.service.curation.reopen(undo))
    }

  private def outcomeResponse(outcome: CurationOutcome): Response[String] =
    jsonResponse(
      ujson.Obj(
        fields.SEQUENCE_OF -> ujson.Obj.from(outcome.sequenceOf.view.mapValues(ujson.Str(_))),
        fields.RECYCLED -> ujson.Arr.from(outcome.recycled.toList.sorted.map(ujson.Str(_))),
        fields.UNDO -> outcome.undo
      ))

  initialize()
