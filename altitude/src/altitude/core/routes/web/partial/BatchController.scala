package altitude.core.routes.web.partial

import cask.Request
import cask.Response
import play.twirl.api.Html

import altitude.core.Api
import altitude.core.App
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.Validators
import altitude.core.models.Album
import altitude.core.models.BatchCounts
import altitude.core.models.FieldChange
import altitude.core.models.Folder
import altitude.core.models.Location
import altitude.core.models.MoveResult
import altitude.core.routes.BaseController
import altitude.core.routes.BatchOpForm
import altitude.core.routes.BatchOpForm.CountedSearch
import altitude.core.routes.BatchOpForm.WholeSearch
import altitude.core.routes.FieldChangeForm
import altitude.core.routes.decorators.requireAnyOf
import altitude.core.routes.decorators.requireFeatures
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireMember
import altitude.core.routes.decorators.requirePermission
import altitude.core.service.Added
import altitude.core.util.BatchOp

/**
 * The Batch ops on everything a search matches but its Exclusions (`BatchOp`): the dialog that confirms one, and the route each
 * submits to. The submits here are those of every op but the sort, which is Triage's (`TriageController.sort`), and the two adds,
 * which submit to the routes their own dialogs use for picked assets. The dialog and the submit of an export are not here.
 *
 * A purge, a restore, a date shift and a change of fields are confirmed on picked assets too, each by the dialog and submit it
 * uses for a search, which take their IDs (`Api.Field.ASSET_IDS`) in place of a search. The submit of a move takes them as well,
 * from the dialog their folder is chosen in, which `FolderActionController` serves. Anything else here refuses them: the two adds
 * have a dialog of their own for them, where the target is picked (`AlbumActionController`, `LocationActionController`), and the
 * rest act on them with no dialog.
 */
class BatchController extends BaseController:
  private val prefix = "htmx/batch"

  /** An op [[confirmDialog]] serves: any but an export, which a Guest may run, while this route refuses Guests */
  private type Confirmable = BatchOp.Counted | BatchOp.ShiftDate.type | BatchOp.EditFields.type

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
   * then counts and hands on those in the Trash ([[overPicked]]). So may the body of a date shift, whose dialog has the date
   * field ([[shiftForm]]), and of a change of fields ([[fieldsForm]]).
   *
   * An add is confirmed by the dialog its target is picked in, in its form for a search (`WholeSearchAdds`). Its body may name
   * the album or the Location too, as a drop on one does, which the form then shows chosen. A move that names no folder is
   * confirmed by the dialog its folder is chosen in too ([[moveForm]]), and one that names it, as a drop on a folder does, by the
   * shared dialog.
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
      val op: Confirmable = named match
        case Some(op: Confirmable) => op
        case _ => throw ValidationException(s"${Api.Field.OP} names no Batch op confirmed here")
      requireAnyOf(request, op.apiValue)(op.anyOf*)
      requireFeatures(op.feature)

      htmlResponse(op match
        // The dialogs of these four take picked assets; a search is read for any other op, which refuses them
        case BatchOp.Purge => pickedIn(form, BatchOp.Purge).map(overPicked(BatchOp.Purge, _)).getOrElse(overTrash(form))
        case BatchOp.Restore =>
          pickedIn(form, BatchOp.Restore).map(overPicked(BatchOp.Restore, _)).getOrElse(overSearch(BatchOp.Restore, form))
        case BatchOp.ShiftDate => shiftForm(form)
        case BatchOp.EditFields => fieldsForm(form, rowsAskedFor(form))
        case op: BatchOp.Counted => overSearch(op, form))
    }

  /**
   * Moves picked assets, or what a search matches, to the folder the form names: the submit of the dialog the folder is chosen in
   * ([[moveForm]], `FolderActionController.showMoveToFolderDialog`), and of the one that confirms a drop of a whole search on a
   * folder. Of picked assets it takes those out of the Trash, where the dialog is not offered: one recycled since it was picked
   * stays there and is not counted, as one that is gone or another Library's is not. The move reads the folder itself, whether or
   * not it finds anything to move, and refuses it as the dialog does. The answer says what the folder is called, and nothing for
   * the root folder, whose stored name no page shows.
   *
   * A form that has a folder's name (`Api.Field.Folder.NAME`), an empty one too, asks for a new folder: the folder it names is
   * then the one the new one is added in, with the move, and the answer says which folder was added and whether it was adopted.
   * In Triage it is a Triaged folder: picked assets say so by the view their dialog was opened in, and a search by its own. A
   * name or a parent the add refuses answers the form again with the reason ([[movedToNew]]), and any other refusal is plain
   * text.
   */
  @requireLogin()
  @requirePermission(BatchOp.Move.anyOf*)
  @cask.post(Urls.Batch.move.path)
  def move(repoId: String)(using request: Request): Response[String] =
    answering {
      requireFeatures(BatchOp.Move.feature)
      val form = FolderForm.scrubbed(unscrubbedJson.get)
      pickedIn(form, BatchOp.Move) match
        case Some(assetIds) => movePicked(form, assetIds)
        case None => moveMatching(form, BatchOpForm.wholeSearch(form, BatchOp.Move))
    }

  @requireLogin()
  @requirePermission(BatchOp.Recycle.anyOf*)
  @cask.post(Urls.Batch.recycle.path)
  def recycle(repoId: String)(using request: Request): Response[String] =
    submitted(BatchOp.Recycle) {
      search =>
        val result = App.altitude.service.library.recycleMatching(search.query, search.scope.description)
        batchOpResponse(result.counts, withUndo(ujson.Obj(), result.change))
    }

  @requireLogin()
  @requirePermission(BatchOp.Restore.anyOf*)
  @cask.post(Urls.Batch.restore.path)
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
  @cask.post(Urls.Batch.purge.path)
  def purge(repoId: String)(using request: Request): Response[String] =
    answering {
      val form = unscrubbedJson.get
      val purge = App.altitude.service.purge
      val purged = pickedIn(form, BatchOp.Purge) match
        case Some(assetIds) => purge.purgeSelectedAssets(assetIds)
        case None =>
          val search = BatchOpForm.wholeSearch(form, BatchOp.Purge)
          purge.purgeMatching(search.query, search.scope.description, BatchOpForm.purgeBound(form))
      batchOpResponse(BatchCounts(purged))
    }

  /** Moves the capture dates of picked assets, or of what a search matches, by the change made in the dialog ([[shiftForm]]) */
  @requireLogin()
  @requirePermission(BatchOp.ShiftDate.anyOf*)
  @cask.post(Urls.Batch.shiftDate.path)
  def shiftDate(repoId: String)(using request: Request): Response[String] =
    answering {
      val form = unscrubbedJson.get
      val library = App.altitude.service.library
      batchOpResponse(pickedIn(form, BatchOp.ShiftDate) match
        case Some(assetIds) => library.shiftDates(assetIds, BatchOpForm.dateShift(form))
        case None =>
          val search = BatchOpForm.wholeSearch(form, BatchOp.ShiftDate)
          library.shiftDatesMatching(search.query, search.scope.description, BatchOpForm.dateShift(form)))
    }

  /**
   * Makes the changes of the dialog ([[fieldsForm]]) in picked assets, or in what a search matches, all or none. A value that a
   * field refuses answers the form again, with the reason at the field's row. A new Preset needs Manage metadata too.
   */
  @requireLogin()
  @requirePermission(BatchOp.EditFields.anyOf*)
  @cask.post(Urls.Batch.editFields.path)
  def editFields(repoId: String)(using request: Request): Response[String] =
    answering {
      val form = unscrubbedJson.get
      val rows = FieldChangeForm.rowsIn(form)
      val changes = rows.map(_.change)
      val values = App.altitude.service.customFieldValue
      val change = pickedIn(form, BatchOp.EditFields) match
        case Some(assetIds) => () => values.change(assetIds, changes)
        case None =>
          val search = BatchOpForm.wholeSearch(form, BatchOp.EditFields)
          // The form answered again states a count, which knows nothing of a description
          search.refuseDescription()
          () => values.changeMatching(search.query, search.scope.description, changes)
      submitting(again = fieldsForm(form, rows, _)) {
        val changed = change()
        batchOpResponse(BatchCounts(changed.changed), changed.undoable.map(withUndo(ujson.Obj(), _)).getOrElse(ujson.Obj()))
      }
    }

  @requireLogin()
  @requirePermission(BatchOp.RemoveFromAlbum.anyOf*)
  @cask.post(Urls.Batch.removeFromAlbum.path)
  def removeFromAlbum(repoId: String)(using request: Request): Response[String] =
    submitted(BatchOp.RemoveFromAlbum) {
      search =>
        val albumId = albumOf(search).persistedId
        batchOpResponse(App.altitude.service.album.removeMatching(albumId, search.query, search.scope.description))
    }

  @requireLogin()
  @requirePermission(BatchOp.RemoveFromLocation.anyOf*)
  @cask.post(Urls.Batch.removeFromLocation.path)
  def removeFromLocation(repoId: String)(using request: Request): Response[String] =
    submitted(BatchOp.RemoveFromLocation) {
      search =>
        val locationId = locationOf(search).persistedId
        batchOpResponse(App.altitude.service.location.removeMatching(locationId, search.query, search.scope.description))
    }

  /**
   * The submit of an op that takes a search alone: `run` acts on what the search of the dialog's hidden fields matches by then,
   * so the numbers answered may be more or fewer than the dialog stated. A refusal is plain text, and the op has then changed
   * nothing.
   */
  private def submitted(op: BatchOp.Confirmed)(run: WholeSearch => Response[String])(using request: Request): Response[String] =
    answering {
      requireFeatures(op.feature)
      run(BatchOpForm.wholeSearch(unscrubbedJson.get, op))
    }

  /**
   * The picked assets the form of a purge, a restore, a date shift, a change of fields or a move names in place of a search, each
   * ID a UUID and at least one; none for a form with no such field, which names a search (`BatchOpForm.namesPickedAssets`)
   */
  private def pickedIn(form: ujson.Obj, op: BatchOp): Option[Set[String]] =
    Option.when(BatchOpForm.namesPickedAssets(form, op))(selectionIds(form))

  /** The submit of a move of picked assets, to the folder the form names or to a new one in it */
  private def movePicked(form: ujson.Obj, assetIds: Set[String]): Response[String] =
    val library = App.altitude.service.library
    if asksForNewFolder(form) then
      movedToNew(form, moveFormOfPicked(form, _)) {
        (name, parentId) =>
          library.moveAssetsToNewFolder(assetIds, name, parentId, submittedInTriage(form), isRecycled = Some(false))
      }
    else movedResponse(library.moveAssetsToFolder(assetIds, uuidOf(form, Api.Field.TARGET_ID), isRecycled = Some(false)))

  /** As [[movePicked]], of what the search the form names matches */
  private def moveMatching(form: ujson.Obj, search: WholeSearch): Response[String] =
    val library = App.altitude.service.library
    val (query, description) = (search.query, search.scope.description)
    if asksForNewFolder(form) then
      // The form answered again states a count, which knows nothing of a description
      search.refuseDescription()
      movedToNew(form, moveForm(search.counted(BatchOp.Move), _, form)) {
        (name, parentId) => library.moveMatchingToNewFolder(query, description, name, parentId)
      }
    else movedResponse(library.moveMatching(query, description, uuidOf(form, Api.Field.TARGET_ID)))

  /** Whether a move's form asks for a new folder: it has the field of a name for that alone, whatever the field holds */
  private def asksForNewFolder(form: ujson.Obj): Boolean = form.value.contains(Api.Field.Folder.NAME)

  /**
   * The answer of a move to a new folder, or where its name or its parent is refused the form `again` with the reason, nothing
   * moved and no folder added. A parent that is no ID is no form's, and is refused as any folder of a move is.
   */
  private def movedToNew(form: ujson.Obj, again: Map[String, String] => Html)(
      move: (String, String) => (Added[Folder], MoveResult)): Response[String] =
    uuidOf(form, Api.Field.TARGET_ID): Unit
    FolderForm.added(form, Api.Field.TARGET_ID)(move) match
      case Right((added, moved)) => movedResponse(moved, Some(added))
      case Left(errors) =>
        logger.debug(s"Not moving to a new folder: ${errors.mkString(", ")}")
        dialogFormValidationResponse(again(errors))

  /** What a move answers: what its folder is called, but for the root folder, that folder if the move `added` it, and its Undo */
  private def movedResponse(moved: MoveResult, added: Option[Added[Folder]] = None): Response[String] =
    val folder = moved.destination
    val isRoot = App.altitude.service.folder.isRootFolder(folder.persistedId)
    val name = Option.unless(isRoot)(Api.Field.Batch.TARGET_NAME -> ujson.Str(folder.name))
    val newFolder = added.map {
      made => Api.Field.Batch.NEW_FOLDER -> ujson.Obj(Api.Field.ID -> made.row.persistedId, FolderForm.adoptedNames(List(made)))
    }
    batchOpResponse(moved.counts, withUndo(ujson.Obj.from(name ++ newFolder), moved.change))

  /**
   * The dialog of a purge or a restore of picked assets. It is of those in the Trash now: it states how many they are and hands
   * their IDs alone to the submit, and a purge's says how many of the picked ones are no longer there. One restored since it was
   * picked can be back in the Trash by the submit, and handed on it would be purged beyond the number confirmed. An ID of another
   * Library is left out as an ID of no asset is, so it tells nothing. The page knows which assets it asked for, and unpicks them
   * all.
   */
  private def overPicked(op: BatchOp.Confirmed, assetIds: Set[String]): Html =
    val inTrash = App.altitude.service.asset.getIdsInTrash(assetIds)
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

    val counted = App.altitude.service.purge.countPurge(search.query)
    logger.debug(s"Dialog of ${BatchOp.Purge.apiValue} over a whole search: ${counted.count} assets")
    val fields = search.filters ++ BatchOpForm.fieldsOf(counted.bound)
    htmx.html.batch_confirm_dialog(BatchOp.Purge, counted.count, fields, search.exceptIds)

  /** The dialog of a date shift, of the picked assets or the whole search the form names */
  private def shiftForm(form: ujson.Obj): Html =
    val library = App.altitude.service.library
    val (dates, assets, exceptIds) = pickedIn(form, BatchOp.ShiftDate) match
      case Some(assetIds) =>
        (library.countDates(assetIds), Seq(Api.Field.ASSET_IDS -> assetIds.mkString(",")), Set.empty[String])
      case None =>
        val search = BatchOpForm.wholeSearch(form, BatchOp.ShiftDate)
        search.refuseDescription()
        (library.countDatesMatching(search.query), search.filters, search.exceptIds)
    logger.debug(s"Dialog of ${BatchOp.ShiftDate.apiValue}: ${dates.dated} assets, ${dates.undated} with no date left")
    htmx.html.shift_date_dialog(dates, assets, exceptIds)

  /** The rows that the dialog of a change of fields opens with: the one field and the value that a drop names, if it names any */
  private def rowsAskedFor(form: ujson.Obj): List[FieldChangeForm.Row] =
    fieldIn(form).map {
      fieldId =>
        val value = Option.when(form.value.contains(Api.Field.CustomField.VALUE))(fieldText(form, Api.Field.CustomField.VALUE))
        FieldChangeForm.Row(fieldId, FieldChange.Action.Add, value.toSeq)
    }.toList

  /** The one field that the dialog of a change of fields is for, or none where it shows all */
  private def fieldIn(form: ujson.Obj): Option[String] =
    Option.when(form.value.contains(Api.Field.CustomField.FIELD_ID))(uuidOf(form, Api.Field.CustomField.FIELD_ID))

  /** The dialog of a change of fields, of the picked assets or the whole search the form names, with the rows as they are filled */
  private def fieldsForm(form: ujson.Obj, rows: List[FieldChangeForm.Row], errors: Map[String, String] = Map.empty): Html =
    val values = App.altitude.service.customFieldValue
    val fieldId = fieldIn(form)
    val (toEdit, assets, exceptIds) = pickedIn(form, BatchOp.EditFields) match
      case Some(assetIds) =>
        (values.tally(assetIds, fieldId), Seq(Api.Field.ASSET_IDS -> assetIds.mkString(",")), Set.empty[String])
      case None =>
        val search = BatchOpForm.wholeSearch(form, BatchOp.EditFields)
        search.refuseDescription()
        (values.tallyMatching(search.query, fieldId), search.filters, search.exceptIds)
    logger.debug(s"Dialog of ${BatchOp.EditFields.apiValue}: ${toEdit.count} assets, ${toEdit.fields.size} fields")
    val only = fieldId.map(Api.Field.CustomField.FIELD_ID -> _)
    htmx.html.edit_fields_dialog(toEdit, assets ++ only, exceptIds, rows.map(row => row.fieldId -> row).toMap, errors)

  /** The dialog of any other op over the whole search the form names */
  private def overSearch(op: BatchOp.Counted, form: ujson.Obj): Html =
    val search = BatchOpForm.wholeSearch(form, op)
    search.refuseDescription()
    // Before the count, so that a refused target counts nothing
    val target = targetOf(op, form, search)

    val over = search.counted(op)
    logger.debug(
      s"Dialog of ${op.apiValue} over a whole search: ${over.count} assets, ${over.hidden} of them hidden in Stacks, " +
        s"${over.external} External ones left")
    op match
      case BatchOp.Move if target.isEmpty => moveForm(over)
      case op: BatchOp.Confirmed =>
        htmx.html.batch_confirm_dialog(
          op,
          over.count,
          search.filters,
          search.exceptIds,
          target,
          external = over.external,
          hidden = over.hidden)
      // An add's form offers every target and shows the one the request names as chosen
      case BatchOp.AddToAlbum => WholeSearchAdds.addToAlbumForm(over, form)
      case BatchOp.AddToLocation => WholeSearchAdds.addToLocationForm(over, form)

  /**
   * The Move to folder form over a search, which lists the Triaged folders where the search reaches triaged assets, the rule of
   * the dialog for picked assets (`FolderActionController.showMoveToFolderDialog`). Answered again it has the `errors` of `form`,
   * which is what was sent.
   */
  private def moveForm(over: CountedSearch, errors: Map[String, String] = Map.empty, form: ujson.Obj = ujson.Obj()): Html =
    htmx.html.move_to_folder_dialog(
      App.altitude.service.folder.getDestinationTree(showTriaged = over.search.reachesTriaged),
      fieldErrors = errors,
      formJson = form,
      over = Some(over))

  /** The Move to folder form of picked assets answered again, as `form` was sent: the IDs, the view and the folders listed */
  private def moveFormOfPicked(form: ujson.Obj, errors: Map[String, String]): Html =
    val showTriaged = submittedOfferingTriaged(form)
    htmx.html.move_to_folder_dialog(
      App.altitude.service.folder.getDestinationTree(showTriaged),
      fieldErrors = errors,
      formJson = form,
      offersTriaged = showTriaged,
      fromTriage = submittedInTriage(form)
    )

  /**
   * What an op acts with, as its dialog names it, refused as the op refuses it; none for an op that names nothing, and for a move
   * or an add whose target is still to be picked in its dialog
   */
  private def targetOf(op: BatchOp.Counted, form: ujson.Obj, search: WholeSearch): Option[BatchOp.Target] = op match
    case BatchOp.Move =>
      folderOfMove(form).map(folder => BatchOp.Target(folder.persistedId, folder.name))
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
   * The folder the request of a move's dialog names, if it names one, read in the Library; one in the Trash or of an External
   * folder is refused as the move refuses it. With none, it is to be chosen in the dialog for that.
   */
  private def folderOfMove(form: ujson.Obj): Option[Folder] =
    targetIdIn(form).map(App.altitude.service.folder.requireDestination)

  /** The album a removal takes its assets out of: the one its search is narrowed to */
  private def albumOf(search: WholeSearch): Album =
    App.altitude.service.album.getById(onlyId(search.scope.query.albumIds, Api.Field.Search.ALBUM_ID))

  /** As [[albumOf]], the Location; a Category, which holds no assets, is refused as the removal refuses it */
  private def locationOf(search: WholeSearch): Location =
    App.altitude.service.location.requireLocation(onlyId(search.scope.locationIds, Api.Field.Search.LOCATION_ID))

  /** The one ID a search names under `field`: with none, or with several, it does not say what the removal is from */
  private def onlyId(ids: Iterable[String], field: String): String = ids.toList match
    case List(id) if Validators.isUuid(id) => id
    case _ => throw ValidationException(s"$field must name the one to remove from")

  initialize()
