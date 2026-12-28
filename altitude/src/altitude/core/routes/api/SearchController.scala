package altitude.core.routes.api

import cask.Response

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.QueryTimeoutException
import altitude.core.Urls
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin

class SearchController extends BaseController:

  @requireLogin()
  @cask.get(Urls.Search.matches.path)
  def matches(repoId: String, strongOnly: Option[String] = None, params: cask.QueryParams): Response[String] =
    val scope = searchNamedIn(params, json = true) match
      case Left(refusal) => return refusal
      case Right(scope) => scope
    val description = scope.description match
      case None => return jsonError(s"${Api.Field.Search.DESCRIBE} is required", 400)
      case Some(description) => description
    val isStrongOnly = strongOnly.fold(Some(false))(_.toBooleanOption) match
      case None => return jsonError(s"${Api.Field.Search.STRONG_ONLY} must be true or false", 400)
      case Some(isStrongOnly) => isStrongOnly

    val hiddenByMatch =
      try App.altitude.service.librarySearch.describedMatches(scope.query, description, isStrongOnly)
      catch case _: QueryTimeoutException => return jsonError(Const.Msg.Err.SEARCH_TIMED_OUT, 503)
    logger.debug(s"Listed the ${hiddenByMatch.size} matches of a Describe search (strong only: $isStrongOnly)")
    jsonResponse(
      ujson.Obj("matches" -> ujson.Arr.from(hiddenByMatch.map((id, hidden) => ujson.Obj("id" -> id, "hidden" -> hidden)))))

  initialize()
