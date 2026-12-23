package altitude.core.routes

import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

import scala.util.Try

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.ValidationException
import altitude.core.models.PurgeBound
import altitude.core.routes.SearchRequestParser.Params
import altitude.core.routes.SearchRequestParser.Scope
import altitude.core.util.BatchOp
import altitude.core.util.SearchQuery

/**
 * What the form of a Batch op says it acts on, as its dialog's request and its submit send it: everything a search matches but
 * its Exclusions ([[wholeSearch]]), the search being the one its results' request names (`SearchRequestParser`), or for an op
 * that takes them here too, picked assets in its place ([[namesPickedAssets]]).
 *
 * One field tells the two apart: a form with `Api.Field.ASSET_IDS` names picked assets and any other a search. So whichever
 * reader a route uses, neither form is ever taken for the other, and a form with neither is a search without its view, which is
 * refused. A move's form of picked assets has a view of its own ([[fieldsBesidePickedAssets]]): without the field it would be
 * read as a search of that whole view, so it always sends the field, and an empty one is refused.
 */
object BatchOpForm:

  /**
   * A whole search, as a request of an operation on everything it matches names it.
   *
   * `filters` are those of [[wholeSearchFilters]] the request gave, in that list's order and as it spelled them: a dialog writes
   * them back as its hidden fields, so its submit names the same search. `exceptIds` are the Exclusions given, whether the search
   * matches them or not. The `scope` is what the filters parse to; its description stands beside the query, for the operation to
   * refuse, or before it a route that counts the search ([[refuseDescription]]).
   */
  case class WholeSearch(filters: Seq[(String, String)], exceptIds: Set[String], scope: Scope):

    /**
     * What the operation acts on and its dialog counts: everything the filters match but the Exclusions. They enter a query here
     * alone, so no paged search, which is built from a scope, leaves one out of its results.
     */
    def query: SearchQuery = scope.query().withExceptIds(exceptIds)

    /**
     * Refuses a description in the words the operation does (`LibraryService.onMatching`). A count knows nothing of one, so a
     * route that states how many assets the search matches calls this first.
     */
    def refuseDescription(): Unit =
      if scope.description.isDefined then throw IllegalOperationException(Const.Msg.Err.WHOLE_SEARCH_DESCRIBED)

    /** The search with how many assets `op` takes of it now: a form answered again may have stated another number */
    def counted(op: BatchOp): CountedSearch =
      val library = App.altitude.service.library
      if op.leavesExternal then
        val counts = library.countManaged(query)
        CountedSearch(this, counts.taken, counts.external)
      else CountedSearch(this, library.count(query))

    /** Whether the search can match a triaged asset: one of Triage does, and one of Browse with the triaged items shown */
    def reachesTriaged: Boolean = !scope.params.get(FieldConst.Asset.IS_TRIAGED).contains(false)

  /**
   * A whole search and how many assets an operation takes of what it matches without its Exclusions, which the operation's dialog
   * states, with how many `external` ones the operation leaves where they are, as a move and a recycle do
   */
  case class CountedSearch(search: WholeSearch, count: Int, external: Int = 0)

  /** The views a whole search may name: every view the results have */
  private val VIEWS = Set(Const.Search.View.DEFAULT, Const.Search.View.TRIAGE, Const.Search.View.TRASHBIN)

  /**
   * The filters of a whole search, each under the name a request spells it with, and the field of the search it sets. What a
   * dialog reads, what it writes back as hidden fields and what its submit reads are this one list. A search's other parameters
   * (sort, grouping, layout, paging) narrow nothing and are none of them, so every `Params` field but the layout is here
   * (`BatchOpFormTests` fails without one). The names are spelled out because `RouteTableTests` reads the routes' ID fields off
   * them, and an alias named as another object's is could resolve to that one.
   */
  private val wholeSearchFilters: Seq[(String, (Params, String) => Params)] = Seq(
    Api.Field.Search.VIEW -> ((search, value) => search.copy(view = value)),
    Api.Field.Search.QUERY_TEXT -> ((search, value) => search.copy(q = Some(value))),
    Api.Field.Search.FOLDER_ID -> ((search, value) => search.copy(folderId = Some(value))),
    Api.Field.Search.PERSON_ID -> ((search, value) => search.copy(personId = Some(value))),
    Api.Field.Search.ALBUM_ID -> ((search, value) => search.copy(albumId = Some(value))),
    Api.Field.Search.LOCATION_ID -> ((search, value) => search.copy(locationId = Some(value))),
    Api.Field.Search.PEOPLE_MATCH -> ((search, value) => search.copy(peopleMatch = Some(value))),
    Api.Field.Search.TAKEN_FROM -> ((search, value) => search.copy(takenFrom = Some(value))),
    Api.Field.Search.TAKEN_TO -> ((search, value) => search.copy(takenTo = Some(value))),
    Api.Field.Search.IMPORTED_FROM -> ((search, value) => search.copy(importedFrom = Some(value))),
    Api.Field.Search.IMPORTED_TO -> ((search, value) => search.copy(importedTo = Some(value))),
    Api.Field.Search.BBOX -> ((search, value) => search.copy(bbox = Some(value))),
    Api.Field.Search.TRIAGED -> ((search, value) => search.copy(triaged = Some(triagedOf(value)))),
    Api.Field.Search.SUBSET -> ((search, value) => search.copy(subset = Some(value))),
    Api.Field.Search.DESCRIBE -> ((search, value) => search.copy(describe = Some(value)))
  )

  /**
   * The whole search a form's fields name for `op`, with its Exclusions; any field that is neither is ignored, so a client sends
   * its search parameters as they are, but for picked assets (`Api.Field.ASSET_IDS`), which are refused. The form must name one
   * of the [[VIEWS]], whatever the op. `triaged` is none of the filters in Triage, where every asset is triaged and
   * `SearchRequestParser.parse` refuses `triaged=false`.
   *
   * Picked assets, whatever the field holds, a value that is no text, an Exclusion that is no UUID and a search the results
   * refuse are a `ValidationException`. So are three things the results take: no view or an unknown one, which they read as the
   * repository's, a view the op does not act in (`BatchOp.actsIn`), and a `personId` or `locationId` of no ID, which they read as
   * none. Nothing malformed is passed over, since a search read without its view, its filter or its Exclusion is one of more
   * assets, and so is one read in place of the assets picked.
   */
  def wholeSearch(form: ujson.Obj, op: BatchOp): WholeSearch =
    if form.value.contains(Api.Field.ASSET_IDS) then throw pickedBesideASearch

    val view = textOf(form, Api.Field.Search.VIEW)
      .filter(VIEWS.contains)
      .getOrElse(throw ValidationException(s"${Api.Field.Search.VIEW} must be one of ${VIEWS.mkString(", ")}"))

    if !op.actsIn(view) then throw ValidationException(s"${op.apiValue} does not act in the $view view")

    val named = wholeSearchFilters
      .filterNot((name, _) => name == Api.Field.Search.TRIAGED && view == Const.Search.View.TRIAGE)
      .flatMap((name, set) => textOf(form, name).map(value => (name, value, set)))
    val params = named.foldLeft(Params(view = view)) { case (search, (_, value, set)) => set(search, value) }
    List(Api.Field.Search.PERSON_ID -> params.personId, Api.Field.Search.LOCATION_ID -> params.locationId).foreach {
      (name, ids) =>
        if ids.isDefined && SearchRequestParser.idsOf(ids).isEmpty then throw ValidationException(s"$name must name an ID")
    }

    WholeSearch(
      filters = named.map((name, value, _) => name -> value),
      exceptIds = textOf(form, Api.Field.EXCEPT_IDS).map(BaseController.uuidsIn(_, Api.Field.EXCEPT_IDS)).getOrElse(Set.empty),
      scope = SearchRequestParser.parse(params).fold(message => throw ValidationException(message), identity)
    )

  /**
   * Whether a form names picked assets (`Api.Field.ASSET_IDS`) in place of a whole search. A route of an op that takes either (a
   * purge, a restore, a date shift, and the submits of a move and of the two adds) asks this before it reads anything else, and
   * then reads the IDs or the [[wholeSearch]].
   *
   * The field tells by being there, whatever it holds, so an empty or a malformed list is refused as a list and never read as a
   * search, which would take assets nobody picked. Beside it anything of a search (a filter, the Exclusions, the target an op on
   * a search names), whatever that holds, is a `ValidationException`, but for the fields the op's form of picked assets has for a
   * reason of its own ([[fieldsBesidePickedAssets]]): no form sends both, and neither can be passed over.
   */
  def namesPickedAssets(form: ujson.Obj, op: BatchOp): Boolean =
    val picked = form.value.contains(Api.Field.ASSET_IDS)
    val ofSearch = List(Api.Field.EXCEPT_IDS, Api.Field.TARGET_ID) ++ wholeSearchFilters.map((name, _) => name)
    if picked && ofSearch.filterNot(fieldsBesidePickedAssets(op)).exists(form.value.contains) then throw pickedBesideASearch
    picked

  /**
   * The fields of an op's form of picked assets that have the name of one of a search's: the folder a move is to, which its form
   * of a search names the same way, the album or the Location an add is to, the `triaged` of the dialogs of a move and of Add to
   * location, which says whether they offer the Triaged folders and Locations (`includes/triaged_field`), and the view a move's
   * was opened in, which says whether a folder added with the move is a Triaged folder (`includes/view_field`)
   */
  private def fieldsBesidePickedAssets(op: BatchOp): Set[String] = op match
    case BatchOp.Move => Set(Api.Field.TARGET_ID, Api.Field.Search.VIEW, Api.Field.Search.TRIAGED)
    case BatchOp.AddToAlbum => Set(Api.Field.Album.ALBUM_ID)
    case BatchOp.AddToLocation => Set(Api.Field.Location.LOCATION_ID, Api.Field.Search.TRIAGED)
    case _ => Set.empty

  /** The hidden fields by which the dialog of a purge of a whole search hands on what it counted ([[purgeBound]] reads them) */
  def fieldsOf(bound: PurgeBound): Seq[(String, String)] =
    Seq(Api.Field.CONFIRMED_DIGEST -> bound.digest, Api.Field.RECYCLED_UP_TO -> bound.recycledUpTo.toString)

  /**
   * What holds a purge of a whole search to the assets its dialog counted, from its submit's form. Both fields are required and
   * neither has a default, as a purge held to nothing would take what was not confirmed: one missing or malformed is a
   * `ValidationException`.
   */
  def purgeBound(form: ujson.Obj): PurgeBound =
    PurgeBound(
      digest = requiredIn(form, Api.Field.CONFIRMED_DIGEST)(text => Option.when(text.matches("[0-9a-f]{64}"))(text)),
      recycledUpTo = dateIn(form, Api.Field.RECYCLED_UP_TO)
    )

  /**
   * The minutes a date shift moves its assets by, read from its submitted form: the difference between the date its dialog opened
   * with and the date it was left at. A missing or malformed date is a `ValidationException`, and so are two equal dates.
   */
  def dateShift(form: ujson.Obj): Long =
    val minutes = ChronoUnit.MINUTES.between(dateIn(form, Api.Field.SHIFT_FROM), dateIn(form, Api.Field.SHIFT_TO))
    if minutes == 0 then throw ValidationException(s"${Api.Field.SHIFT_FROM} and ${Api.Field.SHIFT_TO} are the same")
    minutes

  private def dateIn(form: ujson.Obj, name: String): LocalDateTime =
    // `parse` takes years no database does
    requiredIn(form, name)(text => Try(LocalDateTime.parse(text)).toOption.filter(at => at.getYear > 0 && at.getYear <= 9999))

  private def requiredIn[T](form: ujson.Obj, name: String)(parse: String => Option[T]): T =
    textOf(form, name).flatMap(parse).getOrElse(throw ValidationException(s"$name is missing or malformed"))

  /** The text of a form's field: a form sends every field as text, so anything else is no dialog's, a `ValidationException` */
  private def textOf(form: ujson.Obj, name: String): Option[String] =
    form.value.get(name).map(_.strOpt.getOrElse(throw ValidationException(s"$name must be text")))

  private def pickedBesideASearch: ValidationException =
    ValidationException(s"${Api.Field.ASSET_IDS} and a search cannot be sent together")

  /** As the results' route reads it (cask's `Boolean` parameter), which refuses anything else too */
  private def triagedOf(value: String): Boolean =
    value.toBooleanOption.getOrElse(throw ValidationException(s"${Api.Field.Search.TRIAGED} must be true or false"))
