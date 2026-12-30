package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response
import play.twirl.api.Html

import altitude.core.App
import altitude.core.Const
import altitude.core.Urls
import altitude.core.models.CountedAssets
import altitude.core.models.Feature
import altitude.core.routes.BaseController
import altitude.core.routes.SearchRequestParser
import altitude.core.routes.decorators.featuresOff
import altitude.core.routes.decorators.refusedFeature
import altitude.core.routes.decorators.refusedView
import altitude.core.routes.decorators.requireLogin

class SearchPanelController extends BaseController:
  @requireLogin()
  @cask.get(Urls.Search.folderOptions.path)
  def folderOptions(
      repoId: String,
      q: String = "",
      view: String = Const.Search.View.DEFAULT,
      triaged: Option[Boolean] = None,
      picksDestination: Boolean = false)(using request: Request): Response[String] =
    optionsOf(Feature.Folders, view, triaged) {
      counted =>
        val search = App.altitude.service.search
        val options = if picksDestination then search.destinationOptions(q) else search.folderOptions(q, counted)
        htmx.html.search_options_folders(options)
    }

  @requireLogin()
  @cask.get(Urls.Search.peopleOptions.path)
  def peopleOptions(repoId: String, q: String = "", view: String = Const.Search.View.DEFAULT, triaged: Option[Boolean] = None)(
      using request: Request): Response[String] =
    optionsOf(Feature.People, view, triaged) {
      counted => htmx.html.search_options_people(App.altitude.service.search.peopleOptions(q, counted))
    }

  @requireLogin()
  @cask.get(Urls.Search.locationOptions.path)
  def locationOptions(
      repoId: String,
      q: String = "",
      view: String = Const.Search.View.DEFAULT,
      triaged: Option[Boolean] = None,
      picksDestination: Boolean = false)(using request: Request): Response[String] =
    optionsOf(Feature.Locations, view, triaged) {
      counted =>
        val search = App.altitude.service.search
        val options =
          if picksDestination then search.locationDestinationOptions(q, counted) else search.locationOptions(q, counted)
        htmx.html.search_options_locations(options)
    }

  @requireLogin()
  @cask.get(Urls.Search.panel.path)
  def panel(repoId: String, params: cask.QueryParams): Response[String] =
    val scope = searchNamedIn(params, adjust = search => search.copy(view = viewOf(search.view))) match
      case Left(refusal) => return refusal
      case Right(scope) => scope

    htmlResponse(
      htmx.html.search_panel(
        description = scope.description.getOrElse(""),
        text = scope.request.q.getOrElse(""),
        names = App.altitude.service.search
          .filterNames(scope.query.folderIds.headOption, scope.personIds, scope.locationIds, scope.query.fieldValues),
        peopleMatch = scope.query.peopleMatch,
        takenRange = scope.query.takenRange,
        importedRange = scope.query.importedRange,
        view = scope.request.view,
        showTriaged = scope.request.triaged.contains(true)
      ))

  private def optionsOf(feature: Feature, view: String, triaged: Option[Boolean])(options: CountedAssets => Html)(using
      Request): Response[String] =
    featuresOff(List(feature)) match
      case Some(off) => refusedFeature(off, json = false)
      case None => scopeOf(view, triaged).fold(identity, counted => htmlResponse(options(counted)))

  private def scopeOf(view: String, triaged: Option[Boolean])(using request: Request): Either[Response[String], CountedAssets] =
    val searched = viewOf(view)
    val off = featuresOff(SearchRequestParser.featuresOf(SearchRequestParser.Params(view = searched)))
    off
      .map(refusedFeature(_, json = false))
      .orElse(refusedView(searched, triaged))
      .orElse(
        SearchRequestParser
          .parse(SearchRequestParser.Params(view = searched, triaged = triaged))
          .left
          .toOption
          .map(message => textError(message, 400)))
      .toLeft {
        if searched == Const.Search.View.TRIAGE then CountedAssets.Triaged
        else CountedAssets.inBrowse(showTriaged = triaged.contains(true))
      }

  private def viewOf(view: String): String =
    if view == Const.Search.View.TRIAGE then view else Const.Search.View.DEFAULT

  initialize()
