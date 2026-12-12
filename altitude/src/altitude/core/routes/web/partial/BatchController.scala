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
import altitude.core.routes.BatchOpForm
import altitude.core.routes.BatchOpForm.CountedSearch
import altitude.core.routes.BatchOpForm.WholeSearch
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
 * A purge and a restore are confirmed on picked assets too, by the same dialog and the same submits: each takes their IDs
 * (`Api.Field.ASSET_IDS`) in place of a search. The submit of a move takes them as well, from the dialog their folder is chosen
 * in, which `FolderActionController` serves. Anything else here refuses them: the two adds have a dialog of their own for them,
 * where the target is picked (`AlbumActionController`, `LocationActionController`), and the rest act on them with no dialog.
 */
class BatchController(using logger: Logger) extends BaseController:
  private val prefix = "htmx/batch"

  /**
   * The confirmation of an op over a whole search: how many assets it takes now, exactly and without the Exclusions, and what its
   * submit sends back as hidden fields, the search's filters and Exclusions, the folder a move names and what holds a purge to
   * the assets counted ([[overTrash]]). It only reads, and is a POST because the Exclusions may be too many for a URL. The body
   * names the op (`Api.Field.OP`), the search and its Exclusions (`BatchOpForm.wholeSearch`), and the target of a move or an add
   * (`Api.Field.TARGET_ID`), unless it is still to be picked; a search's other parameters (sort, grouping, layout, paging) narrow
   * nothing and are ignored, so the client sends its search parameters as they are. A map area (`bbox`) narrows whenever it is
   * sent, in either layout, unlike the map layout of the results, which counts the whole search behind the crowded-pin panel.
   *
   * The body of a purge or a restore may name picked assets in place of the search (`Api.Field.ASSET_IDS`), of which its dialog
   * then counts and hands on those in the Trash ([[overPicked]]).
   *
   * An add is confirmed by the dialog its target is picked in, in its form for a search (`WholeSearchAdds`). Its body may name
   * the album or the Location too, as a drop on one does, which the form then shows chosen. A move that names no folder is
   * confirmed by the dialog its folder is chosen in too ([[moveForm]]), and one that names it, as a drop on a folder does, by the
   * shared dialog. A move of a search of the Trash has to name it ([[folderOfMove]]).
   *
   * The Permission depends on the op, which no decorator reads, so it is checked here as the op's submit route checks it. What
   * the submit would refuse is refused here in the same words, before anything is counted: a description, which a count knows
   * nothing of, is a 409, and a target the body names is read as the op reads it.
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

      htmlResponse(op match
        // The dialogs of these two take picked assets; a search is read for any other op, which refuses them
        case BatchOp.Purge => pickedIn(form, BatchOp.Purge).map(overPicked(BatchOp.Purge, _)).getOrElse(overTrash(form))
        case BatchOp.Restore =>
          pickedIn(form, BatchOp.Restore).map(overPicked(BatchOp.Restore, _)).getOrElse(overSearch(op, form))
        case _ => overSearch(op, form))
    }

  /**
   * Moves picked assets, or what a search matches, to the folder the form names: the submit of the dialog the folder is chosen in
   * ([[moveForm]], `FolderActionController.showMoveToFolderDialog`), and of the one that confirms a drop of a whole search on a
   * folder. Of picked assets it takes those out of the Trash, where the dialog is not offered: one recycled since it was picked
   * stays there and is not counted, as one that is gone or another Library's is not. The move reads the folder itself, whether or
   * not it finds anything to move, and refuses it as the dialog does. The answer says what the folder is called, and nothing for
   * the root folder, whose stored name no page shows.
   */
  @requireLogin()
  @requirePermission(BatchOp.Move.anyOf*)
  @cask.post(f"/$prefix/r/:repoId/move")
  def move(repoId: String)(using request: Request): Response[String] =
    answering {
      val form = unscrubbedJson.get
      val library = App.altitude.service.library
      // Read after what is to be moved, whose refusals come first
      def folderId = uuidOf(form, Api.Field.TARGET_ID)
      val moved = pickedIn(form, BatchOp.Move) match
        case Some(assetIds) => library.moveAssetsToFolder(assetIds, folderId, isRecycled = Some(false))
        case None =>
          val search = BatchOpForm.wholeSearch(form, BatchOp.Move)
          library.moveMatching(search.query, search.scope.description, folderId)

      val folder = moved.destination
      val isRoot = App.altitude.service.folder.isRootFolder(folder.persistedId)
      batchOpResponse(moved.counts, targetName = Option.unless(isRoot)(folder.name))
    }

  @requireLogin()
  @requirePermission(BatchOp.Recycle.anyOf*)
  @cask.post(f"/$prefix/r/:repoId/recycle")
  def recycle(repoId: String)(using request: Request): Response[String] =
    submitted(BatchOp.Recycle) {
      search => BatchCounts(App.altitude.service.library.recycleMatching(search.query, search.scope.description))
    }

  @requireLogin()
  @requirePermission(BatchOp.Restore.anyOf*)
  @cask.post(f"/$prefix/r/:repoId/restore")
  def restore(repoId: String)(using request: Request): Response[String] =
    answering {
      val form = unscrubbedJson.get
      val library = App.altitude.service.library
      batchOpResponse(pickedIn(form, BatchOp.Restore) match
        case Some(assetIds) => library.restoreRecycledAssets(assetIds).counts
        case None =>
          val search = BatchOpForm.wholeSearch(form, BatchOp.Restore)
          library.restoreMatching(search.query, search.scope.description))
    }

  @requireLogin()
  @requirePermission(BatchOp.Purge.anyOf*)
  @cask.post(f"/$prefix/r/:repoId/purge")
  def purge(repoId: String)(using request: Request): Response[String] =
    answering {
      val form = unscrubbedJson.get
      val library = App.altitude.service.library
      val purged = pickedIn(form, BatchOp.Purge) match
        case Some(assetIds) => library.purgeSelectedAssets(assetIds)
        case None =>
          val search = BatchOpForm.wholeSearch(form, BatchOp.Purge)
          library.purgeMatching(search.query, search.scope.description, BatchOpForm.purgeBound(form))
      batchOpResponse(BatchCounts(purged))
    }

  @requireLogin()
  @requirePermission(BatchOp.RemoveFromAlbum.anyOf*)
  @cask.post(f"/$prefix/r/:repoId/remove-from-album")
  def removeFromAlbum(repoId: String)(using request: Request): Response[String] =
    submitted(BatchOp.RemoveFromAlbum) {
      search =>
        // Read here too: the removal reads it only once its search has matched something
        val albumId = albumOf(search).persistedId
        BatchCounts(App.altitude.service.album.removeMatching(albumId, search.query, search.scope.description))
    }

  @requireLogin()
  @requirePermission(BatchOp.RemoveFromLocation.anyOf*)
  @cask.post(f"/$prefix/r/:repoId/remove-from-location")
  def removeFromLocation(repoId: String)(using request: Request): Response[String] =
    submitted(BatchOp.RemoveFromLocation) {
      search =>
        val locationId = locationOf(search).persistedId
        BatchCounts(App.altitude.service.location.removeMatching(locationId, search.query, search.scope.description))
    }

  /**
   * The submit of an op that takes a search alone: `run` acts on what the search of the dialog's hidden fields matches by then,
   * so the numbers answered may be more or fewer than the dialog stated. A refusal is plain text, and the op has then changed
   * nothing.
   */
  private def submitted(op: BatchOp.Confirmed)(run: WholeSearch => BatchCounts)(using request: Request): Response[String] =
    answering {
      batchOpResponse(run(BatchOpForm.wholeSearch(unscrubbedJson.get, op)))
    }

  /**
   * The picked assets the form of a purge, a restore or a move names in place of a search, each ID a UUID and at least one; none
   * for a form with no such field, which names a search (`BatchOpForm.namesPickedAssets`)
   */
  private def pickedIn(form: ujson.Obj, op: BatchOp): Option[Set[String]] =
    Option.when(BatchOpForm.namesPickedAssets(form, op))(selectionIds(form))

  /**
   * The dialog of a purge or a restore of picked assets. It is of those in the Trash now: it states how many they are and hands
   * their IDs alone to the submit, and a purge's says how many of the picked ones are no longer there. One restored since it was
   * picked can be back in the Trash by the submit, and handed on it would be purged beyond the number confirmed. An ID of another
   * Library is left out as an ID of no asset is, so it tells nothing. The page knows which assets it asked for, and unpicks them
   * all.
   */
  private def overPicked(op: BatchOp.Confirmed, assetIds: Set[String]): Html =
    val inTrash = App.altitude.service.library.idsInTrash(assetIds)
    logger.debug(s"Dialog of ${op.apiValue} over ${assetIds.size} picked assets: ${inTrash.size} in the Trash")
    htmx.html.batch_confirm_dialog(
      op,
      count = inTrash.size,
      assets = Seq(Api.Field.ASSET_IDS -> inTrash.mkString(",")),
      exceptIds = Set.empty,
      picked = Some(assetIds.size))

  /**
   * The dialog of a purge of the whole search of the Trash the form names. Besides the search it hands on what holds the submit
   * to the assets it counted (`PurgeBound`).
   */
  private def overTrash(form: ujson.Obj): Html =
    val search = BatchOpForm.wholeSearch(form, BatchOp.Purge)
    search.refuseDescription()

    val counted = App.altitude.service.library.countPurge(search.query)
    logger.debug(s"Dialog of ${BatchOp.Purge.apiValue} over a whole search: ${counted.count} assets")
    val fields = search.filters ++ BatchOpForm.fieldsOf(counted.bound)
    htmx.html.batch_confirm_dialog(BatchOp.Purge, counted.count, fields, search.exceptIds)

  /** The dialog of any other op over the whole search the form names */
  private def overSearch(op: BatchOp, form: ujson.Obj): Html =
    val search = BatchOpForm.wholeSearch(form, op)
    search.refuseDescription()
    // Before the count, so that a refused target counts nothing
    val target = targetOf(op, form, search)

    val over = search.counted
    logger.debug(s"Dialog of ${op.apiValue} over a whole search: ${over.count} assets")
    op match
      case BatchOp.Move if target.isEmpty => moveForm(over)
      case op: BatchOp.Confirmed =>
        htmx.html.batch_confirm_dialog(op, over.count, search.filters, search.exceptIds, target)
      // An add's form offers every target and shows the one the request names as chosen
      case BatchOp.AddToAlbum => WholeSearchAdds.addToAlbumForm(over, form)
      case BatchOp.AddToLocation => WholeSearchAdds.addToLocationForm(over, form)

  /**
   * The Move to folder form over a search, which lists the Triaged folders where the search reaches triaged assets, the rule of
   * the dialog for picked assets (`FolderActionController.showMoveToFolderDialog`)
   */
  private def moveForm(over: CountedSearch): Html =
    htmx.html.move_to_folder_dialog(
      App.altitude.service.folder.getTree(showTriaged = over.search.reachesTriaged),
      over = Some(over))

  /**
   * What an op acts with, as its dialog names it, refused as the op refuses it; none for an op that names nothing, and for a move
   * or an add whose target is still to be picked in its dialog
   */
  private def targetOf(op: BatchOp, form: ujson.Obj, search: WholeSearch): Option[BatchOp.Target] = op match
    case BatchOp.Move =>
      folderOfMove(form, search).map(folder => BatchOp.Target(folder.persistedId, folder.name))
    case BatchOp.RemoveFromAlbum =>
      val album = albumOf(search)
      Some(BatchOp.Target(album.persistedId, album.name))
    case BatchOp.RemoveFromLocation =>
      val location = locationOf(search)
      Some(BatchOp.Target(location.persistedId, location.name))
    case BatchOp.AddToAlbum =>
      targetIdIn(form).map(App.altitude.service.album.getById).map(album => BatchOp.Target(album.persistedId, album.name))
    case BatchOp.AddToLocation =>
      targetIdIn(form)
        .map(App.altitude.service.location.requireLocation)
        .map(location => BatchOp.Target(location.persistedId, location.name))
    case BatchOp.Recycle | BatchOp.Restore | BatchOp.Purge | BatchOp.Sort => None

  /** The ID of the target the request of a move's or an add's dialog names, if it names one: none is still to be picked */
  private def targetIdIn(form: ujson.Obj): Option[String] =
    Option.when(form.value.contains(Api.Field.TARGET_ID))(uuidOf(form, Api.Field.TARGET_ID))

  /**
   * The folder the request of a move's dialog names, if it names one, read in the Library; one in the Trash is refused as the
   * move refuses it. Over a search of the Trash it must name one: the dialog a folder is chosen in is not offered there, and does
   * not say that the assets leave the Trash.
   */
  private def folderOfMove(form: ujson.Obj, search: WholeSearch): Option[Folder] =
    val folders = App.altitude.service.folder
    val ofTrash = search.filters.contains(Api.Field.Search.VIEW -> Const.Search.View.TRASHBIN)
    val folderId = if ofTrash then Some(uuidOf(form, Api.Field.TARGET_ID)) else targetIdIn(form)
    folderId.map(id => folders.requireLive(folders.getById(id), Const.Msg.Err.DESTINATION_IN_TRASH))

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
