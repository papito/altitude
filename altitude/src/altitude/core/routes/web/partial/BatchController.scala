package altitude.core.routes.web.partial

import cask.Request
import cask.Response
import org.slf4j.Logger
import play.twirl.api.Html

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.ValidationException
import altitude.core.Validators
import altitude.core.models.Album
import altitude.core.models.BatchCounts
import altitude.core.models.Folder
import altitude.core.models.Location
import altitude.core.routes.BaseController
import altitude.core.routes.SearchRequestParser
import altitude.core.routes.SearchRequestParser.CountedSearch
import altitude.core.routes.SearchRequestParser.WholeSearch
import altitude.core.routes.decorators.requireAnyOf
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireMember
import altitude.core.routes.decorators.requirePermission
import altitude.core.util.BatchOp

/**
 * The Batch ops on everything a search matches but its Exclusions (`BatchOp`): the dialog that confirms one, and the route each
 * submits to. The submits here are those of every op but the sort, which is Triage's (`TriageController.sort`), and the two adds,
 * which submit to the routes their own dialogs use for picked assets.
 *
 * A purge, which nothing undoes, is confirmed on picked assets too, by the same dialog and the same submit: each takes their IDs
 * (`Api.Field.ASSET_IDS`) in place of a search. Every other op acts on picked assets with no dialog (`AssetController`), and is
 * refused here with them.
 */
class BatchController(using logger: Logger) extends BaseController:
  private val prefix = "htmx/batch"

  /**
   * The confirmation of an op over a whole search: how many assets it takes now, exactly and without the Exclusions, and what its
   * submit sends back as hidden fields, the search's filters and Exclusions and a move's folder. It only reads, and is a POST
   * because the Exclusions may be too many for a URL. The body names the op (`Api.Field.OP`), the search and its Exclusions
   * (`SearchRequestParser.wholeSearch`), and a move's folder; a search's other parameters (sort, grouping, layout, paging) narrow
   * nothing and are ignored, so the client sends its search parameters as they are. A map area (`bbox`) narrows whenever it is
   * sent, in either layout, unlike the map layout of the results, which counts the whole search behind the crowded-pin panel.
   *
   * A purge's body may name picked assets in place of the search (`Api.Field.ASSET_IDS`), of which its dialog then counts and
   * hands on those in the Trash ([[overPicked]]).
   *
   * An add is confirmed by the dialog its target is picked in, in its form for a search (`WholeSearchAdds`). Its body may name
   * the album or the Location too, as a drop on one does, which the form then shows chosen.
   *
   * The Permission depends on the op, which no decorator reads, so it is checked here as the op's submit route checks it. What
   * the submit would refuse is refused here in the same words, before anything is counted: a description, which a count knows
   * nothing of, is a 409, and a target is read as the op reads it.
   */
  @requireLogin()
  @requireMember()
  @cask.post(f"/$prefix/r/:repoId/dialogs/confirm")
  def confirmDialog(repoId: String)(using request: Request): Response[String] =
    answering {
      val form = unscrubbedJson.get
      val named = form.value.get(Api.Field.OP).flatMap(_.strOpt).flatMap(BatchOp.fromApiValue)
      val op = named.getOrElse(throw ValidationException(s"${Api.Field.OP} names no Batch op"))
      requireAnyOf(request, op.apiValue)(op.anyOf*)

      // A purge alone takes picked assets; a search is read for any other op, which refuses them
      val picked = if op == BatchOp.Purge then pickedIn(form) else None
      htmlResponse(picked.map(overPicked).getOrElse(overSearch(op, form)))
    }

  @requireLogin()
  @requirePermission(BatchOp.Move.anyOf*)
  @cask.post(f"/$prefix/r/:repoId/move")
  def move(repoId: String)(using request: Request): Response[String] =
    submitted(BatchOp.Move) {
      (form, search) =>
        // The move reads the folder itself, whether or not its search matches anything, and refuses it as the dialog does
        val folderId = uuidOf(form, Api.Field.TARGET_ID)
        App.altitude.service.library.moveMatching(search.query, search.scope.description, folderId)
    }

  @requireLogin()
  @requirePermission(BatchOp.Recycle.anyOf*)
  @cask.post(f"/$prefix/r/:repoId/recycle")
  def recycle(repoId: String)(using request: Request): Response[String] =
    submitted(BatchOp.Recycle) {
      (_, search) => BatchCounts(App.altitude.service.library.recycleMatching(search.query, search.scope.description))
    }

  @requireLogin()
  @requirePermission(BatchOp.Restore.anyOf*)
  @cask.post(f"/$prefix/r/:repoId/restore")
  def restore(repoId: String)(using request: Request): Response[String] =
    submitted(BatchOp.Restore) {
      (_, search) => App.altitude.service.library.restoreMatching(search.query, search.scope.description)
    }

  @requireLogin()
  @requirePermission(BatchOp.Purge.anyOf*)
  @cask.post(f"/$prefix/r/:repoId/purge")
  def purge(repoId: String)(using request: Request): Response[String] =
    answering {
      val form = unscrubbedJson.get
      val library = App.altitude.service.library
      val purged = pickedIn(form) match
        case Some(assetIds) => library.purgeSelectedAssets(assetIds)
        case None =>
          val search = SearchRequestParser.wholeSearch(form, BatchOp.Purge)
          library.purgeMatching(search.query, search.scope.description)
      batchOpResponse(BatchCounts(purged))
    }

  @requireLogin()
  @requirePermission(BatchOp.RemoveFromAlbum.anyOf*)
  @cask.post(f"/$prefix/r/:repoId/remove-from-album")
  def removeFromAlbum(repoId: String)(using request: Request): Response[String] =
    submitted(BatchOp.RemoveFromAlbum) {
      (_, search) =>
        // Read here too: the removal reads it only once its search has matched something
        val albumId = albumOf(search).persistedId
        BatchCounts(App.altitude.service.album.removeMatching(albumId, search.query, search.scope.description))
    }

  @requireLogin()
  @requirePermission(BatchOp.RemoveFromLocation.anyOf*)
  @cask.post(f"/$prefix/r/:repoId/remove-from-location")
  def removeFromLocation(repoId: String)(using request: Request): Response[String] =
    submitted(BatchOp.RemoveFromLocation) {
      (_, search) =>
        val locationId = locationOf(search).persistedId
        BatchCounts(App.altitude.service.location.removeMatching(locationId, search.query, search.scope.description))
    }

  /**
   * An op's submit: `run` acts on what the search of the dialog's hidden fields matches by then, so the numbers answered may be
   * more or fewer than the dialog stated. A refusal is plain text, and the op has then changed nothing.
   */
  private def submitted(op: BatchOp.Confirmed)(run: (ujson.Obj, WholeSearch) => BatchCounts)(using
      request: Request): Response[String] =
    answering {
      val form = unscrubbedJson.get
      batchOpResponse(run(form, SearchRequestParser.wholeSearch(form, op)))
    }

  /**
   * The picked assets the form of a purge names in place of a search, each ID a UUID and at least one; none for a form with no
   * such field, which names a search (`SearchRequestParser.namesPickedAssets`)
   */
  private def pickedIn(form: ujson.Obj): Option[Set[String]] =
    Option.when(SearchRequestParser.namesPickedAssets(form))(selectionIds(form))

  /**
   * The dialog of a purge of picked assets. It is of those in the Trash now: it states how many they are, hands their IDs alone
   * to the submit, and says how many of the picked ones are no longer there. One restored since it was picked can be back in the
   * Trash by the submit, and handed on it would be purged beyond the number confirmed. An ID of another Library is left out as an
   * ID of no asset is, so it tells nothing. The page knows which assets it asked for, and unpicks them all.
   */
  private def overPicked(assetIds: Set[String]): Html =
    val inTrash = App.altitude.service.library.purgeable(assetIds)
    logger.debug(s"Dialog of ${BatchOp.Purge.apiValue} over ${assetIds.size} picked assets: ${inTrash.size} in the Trash")
    htmx.html.batch_confirm_dialog(
      BatchOp.Purge,
      count = inTrash.size,
      assets = Seq(Api.Field.ASSET_IDS -> inTrash.mkString(",")),
      exceptIds = Set.empty,
      picked = Some(assetIds.size))

  /** The dialog of an op over the whole search the form names */
  private def overSearch(op: BatchOp, form: ujson.Obj): Html =
    val search = SearchRequestParser.wholeSearch(form, op)
    search.refuseDescription()

    op match
      case op: BatchOp.Confirmed =>
        val target = targetOf(op, form, search)
        htmx.html.batch_confirm_dialog(op, countFor(op, search), search.filters, search.exceptIds, target)
      // An add's target is read to refuse it alone: the form offers every one and shows the one chosen
      case BatchOp.AddToAlbum =>
        addedTo(form).foreach(App.altitude.service.album.getById)
        WholeSearchAdds.addToAlbumForm(CountedSearch(search, countFor(op, search)), form)
      case BatchOp.AddToLocation =>
        addedTo(form).foreach(App.altitude.service.location.requireLocation)
        WholeSearchAdds.addToLocationForm(CountedSearch(search, countFor(op, search)), form)

  /** How many assets an op takes now, which its dialog states */
  private def countFor(op: BatchOp, search: WholeSearch): Int =
    val count = App.altitude.service.library.count(search.query)
    logger.debug(s"Dialog of ${op.apiValue} over a whole search: $count assets")
    count

  /** What an op acts with, as its dialog names it, refused as the op refuses it; none for an op that names nothing */
  private def targetOf(op: BatchOp.Confirmed, form: ujson.Obj, search: WholeSearch): Option[BatchOp.Target] = op match
    case BatchOp.Move =>
      val folder = folderOf(form)
      Some(BatchOp.Target(folder.persistedId, folder.name))
    case BatchOp.RemoveFromAlbum =>
      val album = albumOf(search)
      Some(BatchOp.Target(album.persistedId, album.name))
    case BatchOp.RemoveFromLocation =>
      val location = locationOf(search)
      Some(BatchOp.Target(location.persistedId, location.name))
    case BatchOp.Recycle | BatchOp.Restore | BatchOp.Purge | BatchOp.Sort => None

  /** The ID of the album or Location the request of an add's dialog names, if it names one: none is still to be picked */
  private def addedTo(form: ujson.Obj): Option[String] =
    Option.when(form.value.contains(Api.Field.TARGET_ID))(uuidOf(form, Api.Field.TARGET_ID))

  /** The folder a move's dialog names, read in the Library; one in the Trash is refused as the move refuses it */
  private def folderOf(form: ujson.Obj): Folder =
    val folders = App.altitude.service.folder
    folders.requireLive(folders.getById(uuidOf(form, Api.Field.TARGET_ID)), Const.Msg.Err.DESTINATION_IN_TRASH)

  /** The album a removal takes its assets out of: the one its search is narrowed to */
  private def albumOf(search: WholeSearch): Album =
    App.altitude.service.album.getById(onlyId(search.scope.albumIds, Api.Field.Search.ALBUM_ID))

  /** As [[albumOf]], the Location; a Category, which holds no assets, is refused as the removal refuses it */
  private def locationOf(search: WholeSearch): Location =
    App.altitude.service.location.requireLocation(onlyId(search.scope.locationIds, Api.Field.Search.LOCATION_ID))

  /** The one ID a search names under `field`: with none, or with several, it does not say what the removal is from */
  private def onlyId(ids: Iterable[String], field: String): String = ids.toList match
    case List(id) if Validators.isUuid(id) => id
    case _ => throw ValidationException(s"$field must name the one to remove from")

  initialize()
