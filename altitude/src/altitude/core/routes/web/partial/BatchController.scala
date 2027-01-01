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
import altitude.core.routes.BatchOpForm
import altitude.core.routes.BatchOpForm.CountedSubject
import altitude.core.routes.BatchOpForm.PickedAssets
import altitude.core.routes.BatchOpForm.WholeSearch
import altitude.core.routes.DateTakenForm
import altitude.core.routes.FieldChangeForm
import altitude.core.routes.decorators.requireAnyOf
import altitude.core.routes.decorators.requireFeatures
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireMember
import altitude.core.routes.decorators.requirePermission
import altitude.core.service.Added
import altitude.core.util.BatchOp

class BatchController extends TargetForms:
  private val prefix = "htmx/batch"

  private type Confirmable = BatchOp.Counted | BatchOp.ShiftDate.type | BatchOp.EditFields.type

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
        case BatchOp.Purge => pickedIn(form, BatchOp.Purge).map(overPickedInTrash(BatchOp.Purge, _)).getOrElse(overTrash(form))
        case BatchOp.Restore =>
          pickedIn(form, BatchOp.Restore)
            .map(overPickedInTrash(BatchOp.Restore, _))
            .getOrElse(overSearch(BatchOp.Restore, form))
        case BatchOp.ShiftDate => shiftForm(form)
        case BatchOp.EditFields => fieldsForm(form, rowsAskedFor(form))
        case BatchOp.RemoveFromAlbum => overSearch(BatchOp.RemoveFromAlbum, form)
        case op: BatchOp.CountedPicked => pickedIn(form, op).map(overPicked(op, form, _)).getOrElse(overSearch(op, form)))
    }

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
    answering {
      val form = unscrubbedJson.get
      val library = App.altitude.service.library
      val result = pickedIn(form, BatchOp.Recycle) match
        case Some(assetIds) => library.recycleAssets(assetIds)
        case None =>
          val search = BatchOpForm.wholeSearch(form, BatchOp.Recycle)
          library.recycleMatching(search.query, search.scope.description)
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

  @requireLogin()
  @requirePermission(BatchOp.SetDate.anyOf*)
  @cask.post(Urls.Batch.setDate.path)
  def setDate(repoId: String)(using request: Request): Response[String] =
    answering {
      val form = unscrubbedJson.get
      val library = App.altitude.service.library
      val (subject, set) = pickedIn(form, BatchOp.SetDate) match
        case Some(assetIds) => (() => PickedAssets(assetIds).counted(BatchOp.SetDate), library.setDate(assetIds, _))
        case None =>
          val search = BatchOpForm.wholeSearch(form, BatchOp.SetDate)
          search.refuseDescription()
          (() => search.counted(BatchOp.SetDate), library.setDateMatching(search.query, search.scope.description, _))
      submitting(again = htmx.html.set_date_dialog(subject(), _, form))(batchOpResponse(set(DateTakenForm.takenIn(form))))
    }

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
    answering {
      requireFeatures(BatchOp.RemoveFromAlbum.feature)
      val form = unscrubbedJson.get
      val search = BatchOpForm.wholeSearch(form, BatchOp.RemoveFromAlbum)
      batchOpResponse(
        App.altitude.service.album.removeMatching(albumOf(search).persistedId, search.query, search.scope.description))
    }

  @requireLogin()
  @requirePermission(BatchOp.RemoveFromLocation.anyOf*)
  @cask.post(Urls.Batch.removeFromLocation.path)
  def removeFromLocation(repoId: String)(using request: Request): Response[String] =
    answering {
      requireFeatures(BatchOp.RemoveFromLocation.feature)
      val form = unscrubbedJson.get
      val location = App.altitude.service.location
      batchOpResponse(pickedIn(form, BatchOp.RemoveFromLocation) match
        case Some(assetIds) => location.removeAssets(uuidOf(form, Api.Field.TARGET_ID), assetIds)
        case None =>
          val search = BatchOpForm.wholeSearch(form, BatchOp.RemoveFromLocation)
          location.removeMatching(locationOf(search).persistedId, search.query, search.scope.description))
    }

  private def movePicked(form: ujson.Obj, assetIds: Set[String]): Response[String] =
    val library = App.altitude.service.library
    if asksForNewFolder(form) then
      movedToNew(form, moveFormOfPicked(form, _)) {
        (name, parentId) =>
          library.moveAssetsToNewFolder(assetIds, name, parentId, submittedInTriage(form), isRecycled = Some(false))
      }
    else movedResponse(library.moveAssetsToFolder(assetIds, uuidOf(form, Api.Field.TARGET_ID), isRecycled = Some(false)))

  private def moveMatching(form: ujson.Obj, search: WholeSearch): Response[String] =
    val library = App.altitude.service.library
    val (query, description) = (search.query, search.scope.description)
    if asksForNewFolder(form) then
      search.refuseDescription()
      movedToNew(form, moveForm(search.counted(BatchOp.Move), _, form)) {
        (name, parentId) => library.moveMatchingToNewFolder(query, description, name, parentId)
      }
    else movedResponse(library.moveMatching(query, description, uuidOf(form, Api.Field.TARGET_ID)))

  private def asksForNewFolder(form: ujson.Obj): Boolean = form.value.contains(Api.Field.Folder.NAME)

  private def movedToNew(form: ujson.Obj, again: Map[String, String] => Html)(
      move: (String, String) => (Added[Folder], MoveResult)): Response[String] =
    uuidOf(form, Api.Field.TARGET_ID): Unit
    FolderForm.added(form, Api.Field.TARGET_ID)(move) match
      case Right((added, moved)) => movedResponse(moved, Some(added))
      case Left(errors) =>
        logger.debug(s"Not moving to a new folder: ${errors.mkString(", ")}")
        dialogFormValidationResponse(again(errors))

  private def movedResponse(moved: MoveResult, added: Option[Added[Folder]] = None): Response[String] =
    val folder = moved.destination
    val isRoot = App.altitude.service.folder.isRootFolder(folder.persistedId)
    val name = Option.unless(isRoot)(Api.Field.Batch.TARGET_NAME -> ujson.Str(folder.name))
    val newFolder = added.map {
      made => Api.Field.Batch.NEW_FOLDER -> ujson.Obj(Api.Field.ID -> made.row.persistedId, FolderForm.adoptedNames(List(made)))
    }
    batchOpResponse(moved.counts, withUndo(ujson.Obj.from(name ++ newFolder), moved.change))

  private def overPickedInTrash(op: BatchOp.Confirmed, assetIds: Set[String]): Html =
    val inTrash = App.altitude.service.asset.getIdsInTrash(assetIds)
    logger.debug(s"Dialog of ${op.apiValue} over ${assetIds.size} picked assets: ${inTrash.size} in the Trash")
    htmx.html.batch_confirm_dialog(
      op,
      count = inTrash.size,
      assets = Seq(Api.Field.ASSET_IDS -> inTrash.mkString(",")),
      exceptIds = Set.empty,
      picked = Some(assetIds.size))

  private def overTrash(form: ujson.Obj): Html =
    val search = BatchOpForm.wholeSearch(form, BatchOp.Purge)
    search.refuseDescription()

    val counted = App.altitude.service.purge.countPurge(search.query)
    logger.debug(s"Dialog of ${BatchOp.Purge.apiValue} over a whole search: ${counted.count} assets")
    val fields = search.fields ++ BatchOpForm.fieldsOf(counted.bound)
    htmx.html.batch_confirm_dialog(BatchOp.Purge, counted.count, fields, search.exceptIds)

  private def shiftForm(form: ujson.Obj): Html =
    val library = App.altitude.service.library
    val (dates, assets, exceptIds) = pickedIn(form, BatchOp.ShiftDate) match
      case Some(assetIds) =>
        (library.countDates(assetIds), Seq(Api.Field.ASSET_IDS -> assetIds.mkString(",")), Set.empty[String])
      case None =>
        val search = BatchOpForm.wholeSearch(form, BatchOp.ShiftDate)
        search.refuseDescription()
        (library.countDatesMatching(search.query), search.fields, search.exceptIds)
    logger.debug(
      s"Dialog of ${BatchOp.ShiftDate.apiValue}: ${dates.timed} assets, ${dates.dateOnly} with no time and ${dates.undated} with no date left")
    htmx.html.shift_date_dialog(dates, assets, exceptIds)

  private def rowsAskedFor(form: ujson.Obj): List[FieldChangeForm.Row] =
    fieldIn(form).map {
      fieldId =>
        val value = Option.when(form.value.contains(Api.Field.CustomField.VALUE))(fieldText(form, Api.Field.CustomField.VALUE))
        FieldChangeForm.Row(fieldId, FieldChange.Action.Add, value.toSeq)
    }.toList

  private def fieldIn(form: ujson.Obj): Option[String] =
    Option.when(form.value.contains(Api.Field.CustomField.FIELD_ID))(uuidOf(form, Api.Field.CustomField.FIELD_ID))

  private def fieldsForm(form: ujson.Obj, rows: List[FieldChangeForm.Row], errors: Map[String, String] = Map.empty): Html =
    val values = App.altitude.service.customFieldValue
    val fieldId = fieldIn(form)
    val (toEdit, assets, exceptIds) = pickedIn(form, BatchOp.EditFields) match
      case Some(assetIds) =>
        (values.tally(assetIds, fieldId), Seq(Api.Field.ASSET_IDS -> assetIds.mkString(",")), Set.empty[String])
      case None =>
        val search = BatchOpForm.wholeSearch(form, BatchOp.EditFields)
        search.refuseDescription()
        (values.tallyMatching(search.query, fieldId), search.fields, search.exceptIds)
    logger.debug(s"Dialog of ${BatchOp.EditFields.apiValue}: ${toEdit.count} assets, ${toEdit.fields.size} fields")
    val only = fieldId.map(Api.Field.CustomField.FIELD_ID -> _)
    htmx.html.edit_fields_dialog(toEdit, assets ++ only, exceptIds, rows.map(row => row.fieldId -> row).toMap, errors)

  private def overPicked(op: BatchOp.CountedPicked, form: ujson.Obj, assetIds: Set[String]): Html =
    val target = targetOf(op, form, None)
    countedDialog(op, form, pickedFor(op, form, assetIds, target).counted(op, target.map(_.id)), target)

  private def overSearch(op: BatchOp.Counted, form: ujson.Obj): Html =
    val search = BatchOpForm.wholeSearch(form, op)
    search.refuseDescription()
    val target = targetOf(op, form, Some(search))
    countedDialog(op, form, search.counted(op), target)

  private def countedDialog(op: BatchOp.Counted, form: ujson.Obj, over: CountedSubject, target: Option[BatchOp.Target]): Html =
    logger.debug(
      s"Dialog of ${op.apiValue}: ${over.count} assets, ${over.hidden} of them hidden in Stacks, " +
        s"${over.external} External ones left")
    op match
      case BatchOp.Move if target.isEmpty => moveForm(over)
      case op: BatchOp.Confirmed =>
        htmx.html.batch_confirm_dialog(
          op,
          over.count,
          over.subject.fields,
          over.subject.exceptIds,
          target,
          external = over.external,
          hidden = over.hidden)
      case BatchOp.AddToAlbum => addToAlbumForm(over, form)
      case BatchOp.SetLocation => setLocationForm(over, form)
      case BatchOp.SetDate => htmx.html.set_date_dialog(over)

  private def pickedFor(
      op: BatchOp.CountedPicked,
      form: ujson.Obj,
      assetIds: Set[String],
      target: Option[BatchOp.Target]): PickedAssets =
    op match
      case BatchOp.RemoveFromLocation => PickedAssets(assetIds, target.map(Api.Field.TARGET_ID -> _.id).toSeq)
      case BatchOp.Move if target.isEmpty => pickedForTargetForm(op, assetIds, form)
      case BatchOp.AddToAlbum | BatchOp.SetLocation => pickedForTargetForm(op, assetIds, form)
      case _ => PickedAssets(assetIds)

  private def moveForm(over: CountedSubject, errors: Map[String, String] = Map.empty, form: ujson.Obj = ujson.Obj()): Html =
    htmx.html.move_to_folder_dialog(
      App.altitude.service.folder.getDestinationTree(showTriaged = over.subject.reachesTriaged),
      fieldErrors = errors,
      formJson = form,
      over = Some(over))

  private def moveFormOfPicked(form: ujson.Obj, errors: Map[String, String]): Html =
    formOverPicked(BatchOp.Move, form)(moveForm(_, errors, form)) {
      val showTriaged = submittedOfferingTriaged(form)
      htmx.html.move_to_folder_dialog(
        App.altitude.service.folder.getDestinationTree(showTriaged),
        fieldErrors = errors,
        formJson = form,
        offersTriaged = showTriaged,
        fromTriage = submittedInTriage(form)
      )
    }

  private def targetOf(op: BatchOp.Counted, form: ujson.Obj, search: Option[WholeSearch]): Option[BatchOp.Target] = op match
    case BatchOp.Move =>
      folderOfMove(form).map(folder => BatchOp.Target(folder.persistedId, folder.name))
    case BatchOp.RemoveFromAlbum =>
      search.map(albumOf).map(album => BatchOp.Target(album.persistedId, album.name))
    case BatchOp.RemoveFromLocation =>
      val location =
        search.fold(App.altitude.service.location.requireLocation(uuidOf(form, Api.Field.TARGET_ID)))(locationOf)
      Some(BatchOp.Target(location.persistedId, location.name))
    case BatchOp.AddToAlbum =>
      targetIdIn(form).map(App.altitude.service.album.getById).map(album => BatchOp.Target(album.persistedId, album.name))
    case BatchOp.SetLocation =>
      targetIdIn(form)
        .map(App.altitude.service.location.requireLocation)
        .map(location => BatchOp.Target(location.persistedId, location.name))
    case BatchOp.Recycle | BatchOp.Restore | BatchOp.Purge | BatchOp.Sort | BatchOp.SetDate => None

  private def targetIdIn(form: ujson.Obj): Option[String] =
    Option.when(form.value.contains(Api.Field.TARGET_ID))(uuidOf(form, Api.Field.TARGET_ID))

  private def folderOfMove(form: ujson.Obj): Option[Folder] =
    targetIdIn(form).map(App.altitude.service.folder.requireDestination)

  private def albumOf(search: WholeSearch): Album =
    App.altitude.service.album.getById(onlyId(search.scope.query.albumIds, Api.Field.Search.ALBUM_ID))

  private def locationOf(search: WholeSearch): Location =
    App.altitude.service.location.requireLocation(onlyId(search.scope.locationIds, Api.Field.Search.LOCATION_ID))

  private def onlyId(ids: Iterable[String], field: String): String = ids.toList match
    case List(id) if Validators.isUuid(id) => id
    case _ => throw ValidationException(s"$field must name the one to remove from")

  initialize()
