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
  @cask.get(Urls.Search.strongMatches.path)
  def strongMatches(repoId: String, params: cask.QueryParams): Response[String] =
    val scope = searchNamedIn(params, json = true) match
      case Left(refusal) => return refusal
      case Right(scope) => scope
    val description = scope.description match
      case None => return jsonError(s"${Api.Field.Search.DESCRIBE} is required", 400)
      case Some(description) => description

    val hiddenByMatch =
      try App.altitude.service.librarySearch.strongMatches(scope.query, description)
      catch case _: QueryTimeoutException => return jsonError(Const.Msg.Err.SEARCH_TIMED_OUT, 503)
    logger.debug(s"Listed the ${hiddenByMatch.size} strong matches of a Describe search")
    jsonResponse(
      ujson.Obj("matches" -> ujson.Arr.from(hiddenByMatch.map((id, hidden) => ujson.Obj("id" -> id, "hidden" -> hidden)))))

  initialize()
