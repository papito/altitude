package altitude.core.routes.api

import cask.Request
import cask.Response
import org.slf4j.Logger

import scala.util.Try

import altitude.core.Api
import altitude.core.App
import altitude.core.Validators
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
    Try {
      val jsonIn = unscrubbedJson.get
      val sequenceId = jsonIn.value.get(fields.SEQUENCE_ID).filterNot(_.isNull).map(id => uuid(id.str))
      (idsOf(jsonIn, fields.KEEP_IDS), idsOf(jsonIn, fields.RECYCLE_IDS), sequenceId)
    }.toOption match
      case None =>
        jsonError(
          s"Expected ${fields.KEEP_IDS} and ${fields.RECYCLE_IDS} arrays of UUIDs, and a UUID or none as ${fields.SEQUENCE_ID}",
          400)
      case Some((keepIds, recycleIds, sequenceId)) =>
        answeringJson {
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
    Try(idsOf(unscrubbedJson.get, Api.Field.ASSET_IDS)).toOption match
      case None => jsonError(s"Expected ${Api.Field.ASSET_IDS}, an array of UUIDs", 400)
      case Some(assetIds) => answeringJson(outcomeResponse(App.altitude.service.curation.recycle(assetIds)))

  /**
   * The Undo of a `resolve` or a `recycle`, the one it answered; a duplicate left in the trash is reported as a restore does. An
   * Undo that is not one is refused as no longer valid, as an expired one is.
   */
  @requireLogin()
  @requirePermission(Permission.CurateOwn, Permission.CurateAll)
  @cask.post(f"/$prefix/r/:repoId/reopen")
  def reopen(repoId: String)(using request: Request): Response[String] =
    Try(unscrubbedJson.get(fields.UNDO).str).toOption match
      case None => jsonError(s"Expected ${fields.UNDO}, the Undo an outcome answered", 400)
      case Some(undo) => answeringJson(restoreResponse(App.altitude.service.curation.reopen(undo)))

  private def outcomeResponse(outcome: CurationOutcome): Response[String] =
    jsonResponse(
      ujson.Obj(
        fields.SEQUENCE_OF -> ujson.Obj.from(outcome.sequenceOf.view.mapValues(ujson.Str(_))),
        fields.RECYCLED -> ujson.Arr.from(outcome.recycled.toList.sorted.map(ujson.Str(_))),
        fields.UNDO -> outcome.undo
      ))

  private def idsOf(jsonIn: ujson.Obj, field: String): Set[String] = jsonIn(field).arr.map(id => uuid(id.str)).toSet

  /** Every ID of these bodies reaches a statement */
  private def uuid(id: String): String =
    require(Validators.isUuid(id))
    id

  initialize()
