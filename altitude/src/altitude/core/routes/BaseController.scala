package altitude.core.routes

import cask.Request
import cask.endpoints.WebsocketResult
import cask.model.Response
import java.util.Locale
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import play.twirl.api.Html

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.DuplicateException
import altitude.core.FeatureOffException
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.LibraryBusyException
import altitude.core.NotFoundException
import altitude.core.ObjectStoreException
import altitude.core.QueryTimeoutException
import altitude.core.RequestContext
import altitude.core.UndoGoneException
import altitude.core.ValidationException
import altitude.core.Validators
import altitude.core.Validators.ApiRequestValidator
import altitude.core.actors.FeedSockets
import altitude.core.models.AccountType
import altitude.core.models.BatchCounts
import altitude.core.models.Feature
import altitude.core.models.LibraryChange
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.RestoreResult
import altitude.core.models.SettingDef
import altitude.core.models.User
import altitude.core.routes.SearchRequestParser.Params
import altitude.core.routes.SearchRequestParser.Scope
import altitude.core.routes.decorators.authenticate
import altitude.core.routes.decorators.featuresOff
import altitude.core.routes.decorators.forbidden
import altitude.core.routes.decorators.isSameOriginOrNone
import altitude.core.routes.decorators.refusedFeature
import altitude.core.routes.decorators.refusedView
import altitude.core.util.BatchOp
import altitude.core.util.Util

object BaseController:

  def clientIpOf(request: Request): Option[String] =
    Option(request.exchange.getSourceAddress).map(_.getAddress.getHostAddress)

  def uuid(id: String): String =
    if Validators.isUuid(id) then id else throw ValidationException(C.Msg.Err.VALUE_NOT_A_UUID)

  def uuidsIn(text: String, field: String): Set[String] =
    val ids = text.split(",").map(_.trim.toLowerCase(Locale.ROOT)).filter(_.nonEmpty).toSet
    val validator = ApiRequestValidator(uuid = List(field))
    ids.foreach(id => validator.validate(ujson.Obj(field -> id)))
    ids

  final case class OpenedSocket(repositoryId: String, account: User, permissions: Permissions, client: FeedSockets.Client)

abstract class BaseController extends cask.Routes:
  protected val logger: Logger = LoggerFactory.getLogger(getClass)

  def unscrubbedJson(using request: Request): Option[ujson.Obj] =
    // cask never fills in `Request.httpContentType`: it is always None
    val mediaType = request.headers.get("content-type").flatMap(_.headOption).map(_.split(";")(0).trim.toLowerCase)
    if mediaType.exists(_ != "application/json") then throw ValidationException(C.Msg.Err.INVALID_CONTENT_TYPE)

    val text = request.text()
    Some(if text.isEmpty then ujson.Obj() else jsonObject(text))

  def jsonObject(text: String): ujson.Obj =
    val parsed =
      try ujson.read(text)
      catch case _: ujson.ParsingFailedException => throw ValidationException(C.Msg.Err.MALFORMED_JSON)
    parsed match
      case obj: ujson.Obj => obj
      case _ => throw ValidationException(C.Msg.Err.MALFORMED_JSON)

  def fieldText(json: ujson.Obj, field: String): String = json.obj.get(field).flatMap(_.strOpt).getOrElse("")

  def uncheckedFlags(json: ujson.Obj, shown: List[SettingDef]): Map[String, String] =
    val wereChecked = fieldText(json, Api.Field.FLAGS_SHOWN).split(',').toSet
    shown.map(_.name).filter(name => wereChecked(name) && !json.obj.contains(name)).map(_ -> "false").toMap

  def jsonResponse(value: ujson.Value, status: Int = 200): Response[String] =
    cask.Response(value.toString, status, Seq(("Content-Type", "application/json")))

  def jsonError(message: String, status: Int): Response[String] = jsonResponse(ujson.Obj("error" -> message), status)

  def htmlResponse(payload: Html, headers: (String, String)*): Response[String] =
    cask.Response("<!doctype html>" + payload, 200, ("Content-Type", "text/html") +: headers)

  def noContentResponse: Response[String] = cask.Response("", 204, Seq(("Content-Type", "text/html")))

  def textError(message: String, status: Int): Response[String] =
    cask.Response(message, status, Seq(("Content-Type", "text/plain")))

  def timedOut(message: String = C.Msg.Err.SEARCH_TIMED_OUT): Response[String] = textError(message, 503)

  def searchNamedIn(
      query: cask.QueryParams,
      layout: Option[String] = None,
      json: Boolean = false,
      adjust: Params => Params = identity): Either[Response[String], Scope] =
    def refusal(message: String): Response[String] = if json then jsonError(message, 400) else textError(message, 400)

    for
      named <- SearchRequestParser.paramsNamedBy(name => query.value.get(name).flatMap(_.headOption)).left.map(refusal)
      request = adjust(named)
      _ <- refusedView(request.view, request.triaged, json).toLeft(())
      _ <- featuresOff(SearchRequestParser.featuresOf(request)).map(refusedFeature(_, json)).toLeft(())
      scope <- SearchRequestParser.parse(request, layout).left.map(refusal)
    yield scope

  def withUndo(answer: ujson.Obj, change: LibraryChange): ujson.Obj =
    App.altitude.service.undo
      .remember(change, RequestContext.libraryHistoryEntryId.value)
      .foreach(id => answer(Api.Field.Undo.UNDO) = id)
    answer

  def setLocationAnswer(change: LibraryChange.SetLocation): ujson.Obj =
    withUndo(ujson.Obj("set" -> change.assetIds.size, "replaced" -> change.from.values.map(_.size).sum), change)

  def addToAlbumAnswer(change: LibraryChange.AddToAlbum): ujson.Obj =
    val answer = ujson.Obj(
      Api.Field.Album.ALBUM_ID -> change.album.persistedId,
      Api.Field.Album.NAME -> change.album.name,
      "added" -> change.assetIds.size,
      "created" -> change.isNew)
    withUndo(answer, change)

  def restoreResponse(result: RestoreResult, more: ujson.Obj = ujson.Obj()): Response[String] =
    val answer = ujson.Obj(
      Api.Field.Asset.RESTORED -> result.restored.toSeq,
      Api.Field.Asset.DUPLICATES -> result.duplicates.toSeq
    )
    answer.value ++= more.value
    jsonResponse(answer)

  def selectionIds(json: ujson.Obj, emptyMessage: String = C.Msg.Err.VALUE_REQUIRED): Set[String] =
    val ids = BaseController.uuidsIn(fieldText(json, Api.Field.ASSET_IDS), Api.Field.ASSET_IDS)
    if ids.isEmpty then
      val errors = ValidationException()
      errors.errors += Api.Field.ASSET_IDS -> emptyMessage
      errors.trigger()
    ids

  def pickedIn(form: ujson.Obj, op: BatchOp): Option[Set[String]] =
    Option.when(BatchOpForm.namesPickedAssets(form, op))(selectionIds(form))

  def openedInTriage(view: Option[String]): Boolean =
    view.contains(C.Search.View.TRIAGE) && App.altitude.settings.library.has(Feature.Triage)

  def submittedInTriage(json: ujson.Obj): Boolean = openedInTriage(json.obj.get(Api.Field.Search.VIEW).flatMap(_.strOpt))

  def offersTriaged(view: Option[String], triaged: Option[Boolean]): Boolean = openedInTriage(view) || triaged.contains(true)

  def submittedOfferingTriaged(json: ujson.Obj): Boolean =
    submittedInTriage(json) || json.obj.get(Api.Field.Search.TRIAGED).flatMap(_.strOpt).contains(true.toString)

  def addedDetail(adopted: Boolean, name: String): ujson.Obj =
    ujson.Obj(Api.Field.ADOPTED -> adopted, Api.Field.ADDED_NAME -> name)

  def uuidsOf(json: ujson.Obj, field: String): Set[String] = uuidListOf(json, field).toSet

  def uuidListOf(json: ujson.Obj, field: String): List[String] =
    json.value.get(field).flatMap(_.arrOpt) match
      case None => throw invalid(field, s"Expected $field, an array of UUIDs")
      case Some(values) => values.map(value => uuidIn(value, field)).toList

  def rowAssetIds(what: String)(using request: Request): Set[String] =
    val assetIds = uuidsOf(unscrubbedJson.get, Api.Field.ASSET_IDS)
    if assetIds.size > C.Search.MAX_ROW_ASSETS then
      logger.debug(s"Refused the $what of ${assetIds.size} assets")
      throw ValidationException(s"$what are read for at most ${C.Search.MAX_ROW_ASSETS} assets at a time")
    assetIds

  def uuidOf(json: ujson.Obj, field: String): String =
    json.value.get(field).map(uuidIn(_, field)).getOrElse(throw invalid(field, s"Expected $field, a UUID"))

  def booleanOf(json: ujson.Obj, field: String): Boolean =
    json.value.get(field).exists(_.boolOpt.getOrElse(throw invalid(field, s"Expected $field, a boolean")))

  def wholeNumberOf(json: ujson.Obj, field: String): Int =
    json.value
      .get(field)
      .flatMap(_.numOpt)
      .filter(n => n.isWhole && n >= 0 && n <= Int.MaxValue)
      .map(_.toInt)
      .getOrElse(throw invalid(field, C.Msg.Err.WHOLE_NUMBER.format(field)))

  def textOf(json: ujson.Obj, field: String): String =
    json.value.get(field).flatMap(_.strOpt).getOrElse(throw invalid(field, s"Expected $field, a text"))

  private def uuidIn(value: ujson.Value, field: String): String =
    value.strOpt.filter(Validators.isUuid).getOrElse(throw invalid(field, C.Msg.Err.VALUE_NOT_A_UUID))

  def invalid(field: String, message: String): ValidationException =
    val ex = ValidationException()
    ex.errors += field -> message
    ex

  def answering(f: => Response[String]): Response[String] =
    try f
    catch refusals

  def answeringFile(f: => Response.Raw): Response.Raw =
    try f
    catch refusals.andThen(refusal => refusal)

  private val refusals: PartialFunction[Throwable, Response[String]] =
    case ex: ValidationException => textError(whyInvalid(ex), 400)
    case ex: ForbiddenException => forbidden(ex.getMessage, json = false)
    case ex: NotFoundException => textError(ex.userMessage, 404)
    case ex: IllegalOperationException => textError(ex.getMessage, 409)
    case ex: LibraryBusyException => textError(ex.getMessage, 409)
    case ex: ObjectStoreException => textError(whyUnreachable(ex), 503)
    case _: QueryTimeoutException => timedOut()

  def answeringJson(f: => Response[String]): Response[String] =
    try f
    catch
      case ex: ValidationException => jsonError(whyInvalid(ex), 400)
      case ex: ForbiddenException => forbidden(ex.getMessage, json = true)
      case ex: NotFoundException => jsonError(ex.userMessage, 404)
      case ex: FeatureOffException => jsonError(ex.getMessage, 409)
      case ex: UndoGoneException => jsonError(ex.getMessage, 410)
      case ex: IllegalOperationException => jsonError(ex.getMessage, 400)
      case ex: LibraryBusyException => jsonError(ex.getMessage, 409)
      case ex: ObjectStoreException => jsonError(whyUnreachable(ex), 503)

  private def whyUnreachable(ex: ObjectStoreException): String =
    logger.debug(s"Refused what needs the Library's files: ${ex.getMessage}")
    C.Msg.Err.FILES_UNREACHABLE

  private def whyInvalid(ex: ValidationException): String =
    if ex.message.nonEmpty then ex.message else ex.errors.values.mkString(", ")

  protected def refusedOrigin(feed: String, request: Request): Option[WebsocketResult] =
    Option.unless(isSameOriginOrNone(request)) {
      val origin = Option(request.exchange.getRequestHeaders.getFirst("Origin")).getOrElse("")
      logger.warn(s"Refused $feed handshake from another origin [${Util.printable(origin, 200)}]")
      WebsocketResult.Response(textError("Forbidden: another origin", 403))
    }

  protected def feedSocket(feed: String, repoId: String, needs: Option[Permission] = None)(
      opened: BaseController.OpenedSocket => Unit,
      closed: BaseController.OpenedSocket => Unit)(using
      request: Request,
      context: castor.Context,
      log: cask.Logger): WebsocketResult =
    // cask's WebSocket endpoints take no RawDecorator such as `requireLogin`, so its checks and the gates' are repeated here
    val refused = refusedOrigin(feed, request)
    if refused.isDefined then return refused.get

    authenticate(request) match
      case None => WebsocketResult.Response(textError("Authentication required", 401))
      case Some(login) =>
        val account = login.account
        val userId = account.persistedId
        val granted = RequestContext.repository.value.flatMap(
          repository => login.permissionsIn(repository.persistedId).map(repository.persistedId -> _))

        granted match
          case None =>
            logger.warn(s"Refused $feed handshake of account [$userId]: no access to repository [${Util.printable(repoId, 64)}]")
            WebsocketResult.Response(textError(C.Msg.Err.LIBRARY_NOT_FOUND, 404))
          case Some(_) if account.accountType == AccountType.Guest =>
            logger.warn(s"Refused $feed handshake of Guest [$userId]")
            WebsocketResult.Response(forbidden(C.Msg.Err.FORBIDDEN_GUEST, json = false))
          case Some((repositoryId, permissions)) =>
            needs.filterNot(permissions.has) match
              case Some(lacked) =>
                logger.warn(s"Refused $feed handshake of account [$userId]: no ${lacked.label} in the repository")
                WebsocketResult.Response(forbidden(C.Msg.Err.FORBIDDEN_PERMISSION.format(lacked.label), json = false))
              case None =>
                cask.WsHandler {
                  client =>
                    val socket = BaseController.OpenedSocket(repositoryId, account, permissions, client)
                    opened(socket)

                    cask.WsActor {
                      case cask.Ws.Error(e) =>
                        logger.warn("Connection error: " + e.getMessage)
                        closed(socket)
                      case cask.Ws.Close(_, _) | cask.Ws.ChannelClosed() =>
                        logger.debug("Connection closed.")
                        closed(socket)
                    }
                }

  def dialogFormValidationResponse(payload: Html): Response[String] =
    // While it settles, htmx gives a new field the old one's `value`; a focused field keeps that, losing what was typed
    htmlResponse(payload, ("HX-Retarget", "this"), ("HX-Reswap", "outerHTML settle:0"))

  def submitting(
      again: Map[String, String] => Html,
      fieldOf: Map[String, String] = Map.empty,
      taken: Option[(String, String)] = None,
      refusedAt: Option[String] = None)(write: => Response[String]): Response[String] =
    def refusedWith(errors: Map[String, String]): Response[String] =
      logger.debug(s"Form refused at ${errors.keys.map(Util.printable(_, 64)).mkString(", ")}")
      dialogFormValidationResponse(again(errors))

    try write
    catch
      case ex: ValidationException if ex.errors.nonEmpty =>
        refusedWith(ex.errors.toMap.map((key, error) => fieldOf.getOrElse(key, key) -> error))
      case ex: DuplicateException if taken.nonEmpty =>
        val (nameField, words) = taken.get
        refusedWith(Map(nameField -> ex.message.getOrElse(words)))
      case ex: NotFoundException if refusedAt.nonEmpty => refusedWith(Map(refusedAt.get -> ex.userMessage))
      case ex: IllegalOperationException if refusedAt.nonEmpty => refusedWith(Map(refusedAt.get -> ex.getMessage))

  def dialogSuccessResponse(detail: ujson.Obj): Response[String] =
    cask.Response("", 200, Seq(("Content-Type", "text/html"), successDetail(detail)))

  private def successDetail(detail: ujson.Obj): (String, String) =
    // A header value is Latin-1, so an unescaped name in another script would arrive garbled
    Api.Field.SUCCESS_DETAIL_HEADER -> ujson.write(detail, escapeUnicode = true)

  def dialogOutcomeResponse(payload: Html, detail: ujson.Obj): Response[String] =
    val replacement = dialogFormValidationResponse(payload)
    replacement.copy(headers = replacement.headers :+ successDetail(detail))

  def batchOpResponse(counts: BatchCounts, more: ujson.Obj = ujson.Obj()): Response[String] =
    val detail = ujson.Obj(
      Api.Field.Batch.TAKEN -> counts.taken,
      Api.Field.Batch.DUPLICATES -> counts.duplicates,
      Api.Field.Batch.EXTERNAL -> counts.external)
    detail.value ++= more.value
    dialogSuccessResponse(detail)

  def batchOpResponse(change: LibraryChange): Response[String] =
    batchOpResponse(BatchCounts(change.numOfAssets), withUndo(ujson.Obj(), change))
