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

/**
 * The advanced search panel: its comboboxes' options and its form filled in from a search. An options route matches `q` as the
 * Search text matches a name, up to `Const.Search.MAX_FILTER_OPTIONS`; with no usable term, the first names unfiltered.
 */
class SearchPanelController extends BaseController:
  /**
   * In the folder tree's order; the root is no option. A folder is one where a search of it in the panel's `view` and `triaged`
   * scope finds something, as a Person is. A field that picks a destination folder, which no scope bears on, says so
   * (`picksDestination`) and is offered every folder but the Triaged ones and those of an External folder.
   */
  @requireLogin()
  @cask.get(Urls.Search.folderOptions.path)
  def folderOptions(
      repoId: String,
      q: String = "",
      view: String = Const.Search.View.DEFAULT,
      triaged: Option[Boolean] = None,
      picksDestination: Boolean = false)(using request: Request): Response[String] =
    scopeOf(view, triaged) match
      case Left(refusal) => refusal
      case Right(counted) =>
        val search = App.altitude.service.search
        val options = if picksDestination then search.destinationOptions(q) else search.folderOptions(q, counted)
        htmlResponse(htmx.html.search_options_folders(options))

  /**
   * Each Person counts the assets a search of them would find in the panel's `view` and `triaged` scope, so a Person with nothing
   * to find is no option.
   */
  @requireLogin()
  @cask.get(Urls.Search.peopleOptions.path)
  def peopleOptions(repoId: String, q: String = "", view: String = Const.Search.View.DEFAULT, triaged: Option[Boolean] = None)(
      using request: Request): Response[String] =
    optionsOf(Feature.People, view, triaged) {
      counted => htmx.html.search_options_people(App.altitude.service.search.peopleOptions(q, counted))
    }

  /** A Category is no option, and a Location is one where a search of it in the scope finds something, as a folder is */
  @requireLogin()
  @cask.get(Urls.Search.locationOptions.path)
  def locationOptions(repoId: String, q: String = "", view: String = Const.Search.View.DEFAULT, triaged: Option[Boolean] = None)(
      using request: Request): Response[String] =
    optionsOf(Feature.Locations, view, triaged) {
      counted => htmx.html.search_options_locations(App.altitude.service.search.locationOptions(q, counted))
    }

  /**
   * The panel's form filled in from a search's parameters, parsed as a search of that view parses them, so what a search refuses
   * is a 400 here too. Parameters that are no filter of the panel (sort, grouping, layout, paging) are ignored. An ID that names
   * nothing in the repository is left out of the form rather than a 404: the panel shows what is left of a search.
   */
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
        names = App.altitude.service.search.filterNames(scope.query.folderIds.headOption, scope.personIds, scope.locationIds),
        peopleMatch = scope.query.peopleMatch,
        takenRange = scope.query.takenRange,
        importedRange = scope.query.importedRange,
        view = scope.request.view,
        showTriaged = scope.request.triaged.contains(true)
      ))

  /** The options of a Feature's field, which has none while the Library has the Feature off */
  private def optionsOf(feature: Feature, view: String, triaged: Option[Boolean])(options: CountedAssets => Html)(using
      Request): Response[String] =
    featuresOff(List(feature)) match
      case Some(off) => refusedFeature(off, json = false)
      case None => scopeOf(view, triaged).fold(identity, counted => htmlResponse(options(counted)))

  /**
   * The assets an options request's `view` and `triaged` put in scope: the triaged alone in the Triage view, every asset with
   * `triaged=true`, and the sorted alone otherwise, which is what a request naming neither gets, as a Guest's panel asks. The
   * options follow it: a Person's count is of those assets, and a Person, a folder or a Location is offered where it holds one.
   * Or the refusal: a Guest's of triaged assets (a 403), and the pair a search refuses (a 400).
   */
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

  /** The Triage view when named, else the repository view, since the panel searches no trash */
  private def viewOf(view: String): String =
    if view == Const.Search.View.TRIAGE then view else Const.Search.View.DEFAULT

  initialize()
