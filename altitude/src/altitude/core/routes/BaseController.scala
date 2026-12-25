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
import altitude.core.util.Util

object BaseController:

  /** The client's address, which an account event records */
  def clientIpOf(request: Request): Option[String] =
    Option(request.exchange.getSourceAddress).map(_.getAddress.getHostAddress)

  /** A request's ID, refused unless a UUID, so no other text reaches SQL or the log */
  def uuid(id: String): String =
    if Validators.isUuid(id) then id else throw ValidationException(C.Msg.Err.VALUE_NOT_A_UUID)

  /**
   * The IDs the text of a form's `field` names, separated by commas as a dialog's hidden field writes them, each once; none for
   * an empty text. Every one must be a UUID, since each reaches a statement: any other is a `ValidationException` on that field.
   * A UUID may be spelled in either case, so each is answered in lower case, as it is stored: an Exclusion in upper case would
   * match no asset and exclude nothing.
   */
  def uuidsIn(text: String, field: String): Set[String] =
    val ids = text.split(",").map(_.trim.toLowerCase(Locale.ROOT)).filter(_.nonEmpty).toSet
    val validator = ApiRequestValidator(uuid = List(field))
    ids.foreach(id => validator.validate(ujson.Obj(field -> id)))
    ids

  /** A feed's open socket. The account and its Permissions in the Library are those the handshake's login gave. */
  final case class OpenedSocket(repositoryId: String, account: User, permissions: Permissions, client: FeedSockets.Client)

abstract class BaseController extends cask.Routes:
  protected val logger: Logger = LoggerFactory.getLogger(getClass)

  /**
   * The request body as a JSON object, `{}` when empty. A wrong content type, or a body that is not a JSON object, is a
   * `ValidationException`: the client's mistake, not the route's failure.
   */
  def unscrubbedJson(using request: Request): Option[ujson.Obj] =
    // The header's media type, its parameters (a charset) left off; `Request.httpContentType` is geny's and always empty
    val mediaType = request.headers.get("content-type").flatMap(_.headOption).map(_.split(";")(0).trim.toLowerCase)
    if mediaType.exists(_ != "application/json") then throw ValidationException(C.Msg.Err.INVALID_CONTENT_TYPE)

    val text = request.text()
    Some(if text.isEmpty then ujson.Obj() else jsonObject(text))

  /** The text as a JSON object; any other text is a `ValidationException` */
  def jsonObject(text: String): ujson.Obj =
    val parsed =
      try ujson.read(text)
      catch case _: ujson.ParsingFailedException => throw ValidationException(C.Msg.Err.MALFORMED_JSON)
    parsed match
      case obj: ujson.Obj => obj
      case _ => throw ValidationException(C.Msg.Err.MALFORMED_JSON)

  /** A body field's text: empty where the field is missing or is no string */
  def fieldText(json: ujson.Obj, field: String): String = json.obj.get(field).flatMap(_.strOpt).getOrElse("")

  /**
   * The flags of `shown` that somebody has unchecked in the form, as off: those that it showed checked and that the body lacks.
   * So neither a request that leaves a flag out nor a page opened while the flag was off ever turns it off.
   */
  def uncheckedFlags(json: ujson.Obj, shown: List[SettingDef]): Map[String, String] =
    val wereChecked = fieldText(json, Api.Field.FLAGS_SHOWN).split(',').toSet
    shown.map(_.name).filter(name => wereChecked(name) && !json.obj.contains(name)).map(_ -> "false").toMap

  def jsonResponse(value: ujson.Value, status: Int = 200): Response[String] =
    cask.Response(value.toString, status, Seq(("Content-Type", "application/json")))

  // The shape every JSON route uses for a client or upstream failure
  def jsonError(message: String, status: Int): Response[String] = jsonResponse(ujson.Obj("error" -> message), status)

  def htmlResponse(payload: Html, headers: (String, String)*): Response[String] =
    cask.Response("<!doctype html>" + payload, 200, ("Content-Type", "text/html") +: headers)

  /** Nothing for HTMX to swap */
  def noContentResponse: Response[String] = cask.Response("", 204, Seq(("Content-Type", "text/html")))

  /** A plain-text refusal, which the snackbar reports */
  def textError(message: String, status: Int): Response[String] =
    cask.Response(message, status, Seq(("Content-Type", "text/plain")))

  /**
   * A read past the read time limit (`QueryTimeoutException`): a plain-text 503 saying what took too long, which the client shows
   * as written (`reportFailure`, static/js/common/request-failure.js)
   */
  def timedOut(message: String = C.Msg.Err.SEARCH_TIMED_OUT): Response[String] = textError(message, 503)

  /**
   * The search a GET's query string names, each parameter by its first value, or the refusal to answer with instead: a 400 for a
   * `triaged` that is neither true nor false, then a Guest's 403 for a view it does not see, then a 409 for something of a
   * Feature that is off, then a 400 for a search the parser refuses. The refusals are JSON for a `json` route. `adjust` changes
   * the request before the view is checked and the search parsed. `layout` is the layout the search is shown in, which a
   * description can refuse (`SearchRequestParser.parse`).
   */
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

  /**
   * Adds the ID of the change's Undo (`UndoService.remember`) to the answer, unless the change changed nothing. Only for a change
   * that has committed.
   */
  def withUndo(answer: ujson.Obj, change: LibraryChange): ujson.Obj =
    App.altitude.service.undo.remember(change).foreach(id => answer(Api.Field.Undo.UNDO) = id)
    answer

  /** The shape the client reads to report duplicates, wherever assets leave the trash, with what a move has to add (`more`) */
  def restoreResponse(result: RestoreResult, more: ujson.Obj = ujson.Obj()): Response[String] =
    val answer = ujson.Obj(
      Api.Field.Asset.RESTORED -> result.restored.toSeq,
      Api.Field.Asset.DUPLICATES -> result.duplicates.toSeq
    )
    answer.value ++= more.value
    jsonResponse(answer)

  /**
   * A batch dialog's hidden `ASSET_IDS` field is comma-separated, unlike the JSON API's array. Every ID must be a UUID
   * (`BaseController.uuidsIn`), and an empty selection is an error on that field.
   */
  def selectionIds(json: ujson.Obj, emptyMessage: String = C.Msg.Err.VALUE_REQUIRED): Set[String] =
    val ids = BaseController.uuidsIn(fieldText(json, Api.Field.ASSET_IDS), Api.Field.ASSET_IDS)
    if ids.isEmpty then
      val errors = ValidationException()
      errors.errors += Api.Field.ASSET_IDS -> emptyMessage
      errors.trigger()
    ids

  /**
   * Whether a dialog that adds a folder or a Location was opened in Triage, by the view the page requested it with
   * (`Api.Field.Search.VIEW`): Triage's name alone. Any other value, and none, is Browse, so a missing or unknown view never
   * marks what is added as triaged, and neither does a page from before the Library had Triage turned off.
   */
  def openedInTriage(view: Option[String]): Boolean =
    view.contains(C.Search.View.TRIAGE) && App.altitude.settings.library.has(Feature.Triage)

  /** [[openedInTriage]] of such a dialog's submit, which carries the view back in its hidden field (`includes/view_field`) */
  def submittedInTriage(json: ujson.Obj): Boolean = openedInTriage(json.obj.get(Api.Field.Search.VIEW).flatMap(_.strOpt))

  /**
   * Whether a dialog that lists folders, Categories or Locations offers the triaged ones with the others: when it is opened where
   * triaged assets are in scope, in Triage (`view`) or with the triaged items shown (`triaged=true`). Every dialog that asks
   * takes Organize, which a Guest never holds, so no Guest is refused the triaged ones.
   */
  def offersTriaged(view: Option[String], triaged: Option[Boolean]): Boolean = openedInTriage(view) || triaged.contains(true)

  /** [[offersTriaged]] of a dialog's submit, which carries both back in hidden fields (`includes/triaged_field`) */
  def submittedOfferingTriaged(json: ujson.Obj): Boolean =
    submittedInTriage(json) || json.obj.get(Api.Field.Search.TRIAGED).flatMap(_.strOpt).contains(true.toString)

  /**
   * The success detail of the dialog that adds a Location or a Category: whether the add adopted a triaged one of the name
   * instead of adding one (`service.Added`), and the name the row is stored under, which for an adopted row is its own, not the
   * one typed. An add of folders says it by `FolderForm.adoptedNames`.
   */
  def addedDetail(adopted: Boolean, name: String): ujson.Obj =
    ujson.Obj(Api.Field.ADOPTED -> adopted, Api.Field.ADDED_NAME -> name)

  /**
   * A JSON body's array of IDs under `field`, every one a UUID, since each reaches a statement. A missing field, one that is no
   * array, an entry that is no string or no UUID is a [[ValidationException]] naming the field, a 400 under [[answeringJson]].
   */
  def uuidsOf(json: ujson.Obj, field: String): Set[String] = uuidListOf(json, field).toSet

  /** [[uuidsOf]] in the order given, for a route that goes by it */
  def uuidListOf(json: ujson.Obj, field: String): List[String] =
    json.value.get(field).flatMap(_.arrOpt) match
      case None => throw invalid(field, s"Expected $field, an array of UUIDs")
      case Some(values) => values.map(value => uuidIn(value, field)).toList

  /**
   * The asset IDs a request for rows of cells names, as [[uuidsOf]] reads them. More than `MAX_ROW_ASSETS` are refused, with the
   * rows named `what` ("TODO rows").
   */
  def rowAssetIds(what: String)(using request: Request): Set[String] =
    val assetIds = uuidsOf(unscrubbedJson.get, Api.Field.ASSET_IDS)
    if assetIds.size > C.Search.MAX_ROW_ASSETS then
      logger.debug(s"Refused the $what of ${assetIds.size} assets")
      throw ValidationException(s"$what are read for at most ${C.Search.MAX_ROW_ASSETS} assets at a time")
    assetIds

  /** A JSON body's UUID under `field`, refused as [[uuidsOf]] refuses an entry */
  def uuidOf(json: ujson.Obj, field: String): String =
    json.value.get(field).map(uuidIn(_, field)).getOrElse(throw invalid(field, s"Expected $field, a UUID"))

  private def uuidIn(value: ujson.Value, field: String): String =
    value.strOpt.filter(Validators.isUuid).getOrElse(throw invalid(field, C.Msg.Err.VALUE_NOT_A_UUID))

  /** A refusal of one field, for a check of a route's own */
  def invalid(field: String, message: String): ValidationException =
    val ex = ValidationException()
    ex.errors += field -> message
    ex

  /**
   * Turns a route's expected failures into plain-text refusals the snackbar reports, a read past the read time limit among them
   * ([[timedOut]]; a route with words of its own for that catches it itself). Any other failure is the route's own.
   */
  def answering(f: => Response[String]): Response[String] =
    try f
    catch refusals

  /** [[answering]] for a route that answers with a file */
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

  /**
   * [[answering]] for a JSON route, except that a refused operation is a 400 rather than a 409, and that a read past the time
   * limit is left to the route. An Undo that is gone is a 410, by which the page knows not to offer it again.
   */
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

  /** What a request says that needs a file of the Library: what is wrong with its Object store is for the log */
  private def whyUnreachable(ex: ObjectStoreException): String =
    logger.debug(s"Refused what needs the Library's files: ${ex.getMessage}")
    C.Msg.Err.FILES_UNREACHABLE

  /** What a bad request says: its message, or its field errors when it has none */
  private def whyInvalid(ex: ValidationException): String =
    if ex.message.nonEmpty then ex.message else ex.errors.values.mkString(", ")

  /** The refusal of a feed's handshake, if a page of another site made it. `feed` is as in [[feedSocket]]. */
  protected def refusedOrigin(feed: String, request: Request): Option[WebsocketResult] =
    Option.unless(isSameOriginOrNone(request)) {
      val origin = Option(request.exchange.getRequestHeaders.getFirst("Origin")).getOrElse("")
      logger.warn(s"Refused $feed handshake from another origin [${Util.printable(origin, 200)}]")
      WebsocketResult.Response(textError("Forbidden: another origin", 403))
    }

  /**
   * Answers the handshake of a feed's WebSocket. A RawDecorator cannot wrap a WebSocket endpoint, whose result is not a response,
   * so this method makes the checks of `requireLogin` and the gates itself.
   *
   * `feed` names the feed in the log, with its article ("an import status"). The feed must close an account's sockets when the
   * account changes (`FeedSockets.closeAllFor`), or a socket could outlive the access that opened it.
   */
  protected def feedSocket(feed: String, repoId: String, needs: Option[Permission] = None)(
      opened: BaseController.OpenedSocket => Unit,
      closed: BaseController.OpenedSocket => Unit)(using
      request: Request,
      context: castor.Context,
      log: cask.Logger): WebsocketResult =
    val refused = refusedOrigin(feed, request)
    if refused.isDefined then return refused.get

    authenticate(request) match
      case None => WebsocketResult.Response(textError("Authentication required", 401))
      case Some(login) =>
        val account = login.account
        val userId = account.persistedId
        // The Library `repoContext` found for the path, and the account's Permissions in it, if it can see it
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

  /**
   * For a dialog form that failed validation: the rendered form replaces the submitting form itself rather than the normal
   * target, which the client takes as a validation replacement, not a completed operation.
   *
   * `settle:0` restates the global `defaultSettleDelay: 0`. A settle would copy the old text field's empty value attribute over
   * the submitted value, which the field then keeps once it has focus.
   */
  def dialogFormValidationResponse(payload: Html): Response[String] =
    htmlResponse(payload, ("HX-Retarget", "this"), ("HX-Reswap", "outerHTML settle:0"))

  /**
   * Runs a dialog form's `write`. When the write is refused for a reason the form can show, answers the form again in place
   * ([[dialogFormValidationResponse]]) with the reason at its field:
   *   - a `ValidationException` with field errors: each error at `fieldOf` of its key, else at its key. `fieldOf` maps a field as
   *     the `service/` layer names it to the form's input;
   *   - a `DuplicateException`, when `taken` gives the name's field and a fallback message: at that field, in the refusal's own
   *     words, else the fallback;
   *   - a `NotFoundException` or an `IllegalOperationException`, when `refusedAt` gives a field: at that field.
   *
   * Must run inside [[answering]], which answers every other failure: a `ValidationException` with a message alone is its 400,
   * and a 500 outside it. Validate what the user cannot correct in the dialog, such as a hidden ID, before calling this: inside
   * `write` its error would go to a field the form does not show.
   */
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

  /**
   * For a dialog operation whose outcome only the server knows (how many assets a membership change applied): `detail` goes as
   * JSON in a header, merged by the client into the dialog's success detail. A header value is Latin-1, so the JSON escapes every
   * non-ASCII character.
   */
  def dialogSuccessResponse(detail: ujson.Obj): Response[String] =
    cask.Response("", 200, Seq(("Content-Type", "text/html"), successDetail(detail)))

  private def successDetail(detail: ujson.Obj): (String, String) =
    Api.Field.SUCCESS_DETAIL_HEADER -> ujson.write(detail, escapeUnicode = true)

  /**
   * For a dialog operation that was carried out and left something to say, which no message has room for: the rendered dialog
   * replaces the submitting form, as [[dialogFormValidationResponse]]'s does, so it stays open. `detail` announces the success
   * all the same, as [[dialogSuccessResponse]]'s does.
   */
  def dialogOutcomeResponse(payload: Html, detail: ujson.Obj): Response[String] =
    val replacement = dialogFormValidationResponse(payload)
    replacement.copy(headers = replacement.headers :+ successDetail(detail))

  /**
   * The answer of a confirmed Batch op's submit: all three numbers for every op, so the page reads every answer one way, and what
   * only its op has to say (`more`), as a move does of its folder
   */
  def batchOpResponse(counts: BatchCounts, more: ujson.Obj = ujson.Obj()): Response[String] =
    val detail = ujson.Obj(
      Api.Field.Batch.TAKEN -> counts.taken,
      Api.Field.Batch.DUPLICATES -> counts.duplicates,
      Api.Field.Batch.EXTERNAL -> counts.external)
    detail.value ++= more.value
    dialogSuccessResponse(detail)

  /** [[batchOpResponse]] of a change that says only how many assets it took, with the ID of its Undo */
  def batchOpResponse(change: LibraryChange): Response[String] =
    batchOpResponse(BatchCounts(change.numOfAssets), withUndo(ujson.Obj(), change))
