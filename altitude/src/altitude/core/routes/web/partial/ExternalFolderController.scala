package altitude.core.routes.web.partial

import cask.Request
import cask.Response
import java.time.LocalDateTime
import java.time.format.DateTimeParseException
import play.twirl.api.Html

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.ObjectStoreException
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderOverview
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.ExternalHistoryFiles
import altitude.core.models.ExternalHistoryFilter
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.ExternalRestore
import altitude.core.models.HistoryPosition
import altitude.core.models.HoldInDetail
import altitude.core.models.PurgeNowTarget
import altitude.core.models.RecoveryWindow
import altitude.core.models.RemovalHold
import altitude.core.models.RemovedGone
import altitude.core.routes.BaseController
import altitude.core.routes.BaseController.uuid
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireLogin
import altitude.core.util.DateRange
import altitude.core.util.Util

object ExternalFolderController:
  private val INPUT_OF_ERROR = Map(
    FieldConst.ExternalFolder.NAME -> Api.Field.ExternalFolder.NAME,
    FieldConst.ExternalFolder.PATH -> Api.Field.ExternalFolder.PATH)

  private val HOLD_IS_OVER = "The hold has ended. No further action is needed."
  private val PART_IS_OVER = "Some changes have been resolved. Review the remaining changes below."
  private val CHANGED_SINCE =
    "The files have changed since your last visit. No changes were applied. Review the updated list."

  private val UNKNOWN_KIND = s"Unknown ${Api.Field.ExternalFolder.KIND} value"
  private val NO_KIND = s"A read of the history names one ${Api.Field.ExternalFolder.KIND} or more"
  private val HALF_CURSOR =
    s"${Api.Field.ExternalFolder.BEFORE_AT} and ${Api.Field.ExternalFolder.BEFORE_ID} are given together or not at all"
  private val CURSOR_AT_NO_TIME = s"${Api.Field.ExternalFolder.BEFORE_AT} must be a time, as 2024-06-01T10:15:30.123456"

  private val NOTHING_TO_PURGE = "These assets have already been recovered or permanently deleted."

  case class Form(externalFolderId: Option[String] = None, folderId: Option[String] = None, name: String = "", path: String = ""):
    def spec: ExternalFolderSpec = ExternalFolderSpec(name, path)

  private val FREE_THE_PATH_FIRST = "Change or remove the conflicting path, then retry Restore"
  private val FREE_THE_NAME_FIRST = "Rename or delete the other one first, then restore this one"

  private val RESTORE_IMPORTED_MEANWHILE =
    "An identical asset was imported during restoration. Nothing was restored. Please try again."

  case class PurgeNowAsk(externalFolderId: String, entryId: String, assetId: Option[String], isDeleted: Boolean = false):
    def target: PurgeNowTarget =
      if isDeleted then PurgeNowTarget.Deleted(externalFolderId)
      else assetId.fold(PurgeNowTarget.Entry(externalFolderId, entryId))(one => PurgeNowTarget.Assets(externalFolderId, Set(one)))

  case class HistoryFolder(externalFolderId: String, folderId: String, name: String)

  case class HistoryState(folder: Option[HistoryFolder], filter: ExternalHistoryFilter):
    require(
      filter.externalFolderId.forall(id => folder.exists(_.externalFolderId == id)),
      "The History dialog shows its External folder's history or the whole Library's"
    )

    def isAll: Boolean = filter.externalFolderId.isEmpty

    def menuFolderId: String = folder.fold(RequestContext.getRepository.rootFolderId)(_.folderId)

    def params: List[(String, String)] =
      val F = Api.Field.ExternalFolder
      val kinds = ExternalHistoryKind.values.toList.filter(filter.kinds.contains).map(F.KIND -> _.dbValue)
      val days =
        filter.days.toList.flatMap(range => range.from.map(F.FROM -> _.toString).toList ++ range.to.map(F.TO -> _.toString))
      folder.map(F.HISTORY_FOLDER_ID -> _.externalFolderId).toList ++ (if isAll then List(F.ALL -> "true") else Nil) ++
        kinds ++ days

  object HistoryState:
    def of(folder: Option[HistoryFolder], isAll: Boolean = false): HistoryState =
      HistoryState(folder, ExternalHistoryFilter.all(folder.filterNot(_ => isAll).map(_.externalFolderId)))

  case class Restored(name: String, outcome: ExternalRestore, isPaused: Boolean):
    def assets: String = if outcome.restored.isEmpty then "no assets" else Util.counted(outcome.restored.size, "asset")

    def message: String =
      val back = s"$name restored, with $assets"
      val taken = outcome.contentTaken.size
      if taken == 0 then back
      else s"$back: ${Util.counted(taken, "additional asset remains recoverable", "additional assets remain recoverable")}"

class ExternalFolderController extends BaseController:
  import ExternalFolderController.*

  private val F = Api.Field.ExternalFolder
  private def externalFolders = App.altitude.service.externalFolder

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.addDialog.path)
  def showAddDialog(repoId: String)(using request: Request): Response[String] =
    htmlResponse(rendered(Form()))

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.editDialog.path)
  def showEditDialog(repoId: String, externalFolderId: String)(using request: Request): Response[String] =
    answering {
      val stored = externalFolders.getById(uuid(externalFolderId))
      htmlResponse(rendered(formOf(stored, nameOf(stored), stored.path)))
    }

  @requireLogin()
  @requireAdmin()
  @cask.post(Urls.ExternalFolder.add.path)
  def htmxAdd(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val form = Form(name = fieldText(json, F.NAME), path = fieldText(json, F.PATH))
      submitting(rendered(form, _), fieldOf = INPUT_OF_ERROR) {
        val added = externalFolders.add(form.spec)
        scanAtOnce(added.persistedId)
        done(s"External folder ${nameOf(added)} added")
      }
    }

  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.ExternalFolder.edit.path)
  def htmxEdit(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val stored = externalFolders.getById(idIn(json))
      val form = formOf(stored, fieldText(json, F.NAME), fieldText(json, F.PATH))
      submitting(rendered(form, _), fieldOf = INPUT_OF_ERROR) {
        val edited = externalFolders.update(stored.persistedId, form.spec)
        scanAtOnce(edited.persistedId)
        done(s"External folder ${nameOf(edited)} saved")
      }
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.dialog.path)
  def showDialog(repoId: String, externalFolderId: String)(using request: Request): Response[String] =
    answering(htmlResponse(overview(uuid(externalFolderId))))

  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.ExternalFolder.scan.path)
  def htmxScan(repoId: String)(using request: Request): Response[String] =
    answering {
      val id = idIn(unscrubbedJson.get)
      logger.info(s"Account [${RequestContext.getAccount.persistedId}] asked for a scan of External folder [$id]")
      externalFolders.scanNow(id): Unit
      done(s"Scanning ${nameOf(id)}", isPending = true)
    }

  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.ExternalFolder.pause.path)
  def htmxPause(repoId: String)(using request: Request): Response[String] =
    answering {
      val id = idIn(unscrubbedJson.get)
      externalFolders.pause(id)
      done(s"${nameOf(id)} paused")
    }

  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.ExternalFolder.resume.path)
  def htmxResume(repoId: String)(using request: Request): Response[String] =
    answering {
      val id = idIn(unscrubbedJson.get)
      externalFolders.resume(id)
      scanAtOnce(id)
      done(s"${nameOf(id)} resumed")
    }

  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.ExternalFolder.retry.path)
  def htmxRetry(repoId: String)(using request: Request): Response[String] =
    answering {
      val id = idIn(unscrubbedJson.get)
      val retried = externalFolders.retryFailed(id)
      scanAtOnce(id)
      val files = s"${Util.counted(retried, "file")} in ${nameOf(id)}"
      done(
        if showsPaused(id) then s"Altitude will retry $files when scanning resumes." else s"Retrying $files",
        isPending = true
      )
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.removeGoneDialog.path)
  def showRemoveGoneDialog(repoId: String, externalFolderId: String)(using request: Request): Response[String] =
    answering(
      confirmation(externalFolderId, hold => hold.assets + hold.otherFiles > 0, htmx.html.external_folder_removal_dialog(_, _)))

  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.ExternalFolder.removeGone.path)
  def htmxRemoveGone(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val id = idIn(json)
      deciding(id) {
        val outcome = externalFolders.removeGone(id, shownIn(json))
        val name = nameOf(id)
        val assets = Util.counted(outcome.removed, "asset")
        if outcome.kept > 0 then
          val kept = s"${Util.counted(outcome.kept, "file stays", "files stay")} on hold"
          val removed = if outcome.removed > 0 then s"$assets removed" else "Nothing removed"
          dialogOutcomeResponse(
            overview(id, outcome = Some(outcome)),
            ujson.Obj("message" -> s"$removed from $name: $kept", F.ASSETS_LEFT -> (outcome.removed > 0), F.KEPT -> outcome.kept)
          )
        else if outcome.removed > 0 then done(s"$assets removed from $name", haveAssetsLeft = true)
        else done(s"Stopped tracking missing files in $name")
      }
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.acceptChangesDialog.path)
  def showAcceptChangesDialog(repoId: String, externalFolderId: String)(using request: Request): Response[String] =
    answering(confirmation(externalFolderId, _.changed > 0, htmx.html.external_folder_acceptance_dialog(_, _)))

  private def confirmation(
      externalFolderId: String,
      isToDecide: RemovalHold => Boolean,
      dialog: (ExternalFolderOverview, HoldInDetail) => Html): Response[String] =
    val shown = externalFolders.overview(uuid(externalFolderId))
    htmlResponse(shown.hold match
      case Some(detail) if isToDecide(detail.hold) => dialog(shown, detail)
      case rest =>
        val notice = if rest.isDefined then PART_IS_OVER else HOLD_IS_OVER
        htmx.html.external_folder_dialog(shown, scanInterval, notice = Some(notice)))

  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.ExternalFolder.acceptChanges.path)
  def htmxAcceptChanges(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val id = idIn(json)
      deciding(id) {
        val changed = externalFolders.removalHold(id).fold(0)(_.changed)
        externalFolders.acceptChanges(id, shownIn(json))
        scanAtOnce(id)
        done(s"Accepted ${Util.counted(changed, "changed file")} in ${nameOf(id)}")
      }
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.deleteDialog.path)
  def showDeleteDialog(repoId: String, externalFolderId: String)(using request: Request): Response[String] =
    answering {
      val stored = externalFolders.getById(uuid(externalFolderId))
      val window = RecoveryWindow.of(App.altitude.settings.server)
      val work = externalFolders.workOf(stored.persistedId)
      htmlResponse(htmx.html.delete_external_folder_dialog(stored, nameOf(stored), work, window))
    }

  @requireLogin()
  @requireAdmin()
  @cask.delete(Urls.ExternalFolder.delete.path)
  def htmxDelete(repoId: String, externalFolderId: String)(using request: Request): Response[String] =
    answering {
      val stored = externalFolders.getById(uuid(externalFolderId))
      val name = nameOf(stored)
      val removed = externalFolders.remove(stored.persistedId)
      val withAssets = if removed > 0 then s", with its ${Util.counted(removed, "asset")}" else ""
      done(s"$name deleted$withAssets", haveAssetsLeft = removed > 0)
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.history.path)
  def showHistory(
      repoId: String,
      historyFolderId: String = "",
      all: String = "",
      kind: Seq[String] = Nil,
      from: Option[String] = None,
      to: Option[String] = None,
      beforeAt: String = "",
      beforeId: String = "")(using request: Request): Response[String] =
    answering {
      val state = historyStateOf(historyFolderId, all, kind, from, to)
      htmlResponse(htmx.html.external_history(externalFolders.history(state.filter, cursorOf(beforeAt, beforeId)), state))
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.historyDialog.path)
  def showHistoryDialog(repoId: String, externalFolderId: String = "", all: String = "", entryId: String = "")(using
      request: Request): Response[String] =
    answering {
      val state = HistoryState.of(historyFolderOf(externalFolderId), isAll = all == "true")
      htmlResponse(historyDialog(state, opened = Option(entryId).filter(_.nonEmpty).map(uuid)))
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.historyFiles.path)
  def showHistoryFiles(repoId: String, entryId: String, afterPath: String = "", afterId: String = "")(using
      request: Request): Response[String] =
    answering {
      val after = (afterPath, afterId) match
        case ("", "") => None
        case (path, id) if path.nonEmpty => Some(ExternalHistoryFiles.After(path, uuid(id)))
        case _ => throw ValidationException(C.Msg.Err.VALUE_REQUIRED)
      htmlResponse(htmx.html.external_history_files(externalFolders.entryFiles(uuid(entryId), after), isFirst = after.isEmpty))
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.purgeNowDialog.path)
  def showPurgeNowDialog(
      repoId: String,
      externalFolderId: String,
      entryId: String,
      assetId: String = "",
      deleted: String = "",
      historyFolderId: String = "",
      all: String = "",
      kind: Seq[String] = Nil,
      from: Option[String] = None,
      to: Option[String] = None)(using request: Request): Response[String] =
    answering {
      val ask = ofItsEntry(
        PurgeNowAsk(
          uuid(externalFolderId),
          uuid(entryId),
          Option(assetId).filter(_.nonEmpty).map(uuid),
          isDeleted = deleted == "true"))
      val state = historyStateOf(historyFolderId, all, kind, from, to)
      val stored = externalFolders.getIncludingDeleted(ask.externalFolderId)
      val toPurge =
        try externalFolders.toPurgeNow(ask.target)
        catch case IllegalOperationException(C.Msg.Err.RECOVERABLE_GONE) => throw IllegalOperationException(NOTHING_TO_PURGE)
      htmlResponse(htmx.html.purge_now_dialog(stored, nameOf(stored), ask, state, toPurge))
    }

  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.ExternalFolder.purgeNow.path)
  def htmxPurgeNow(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val ask = ofItsEntry(
        PurgeNowAsk(
          idIn(json),
          uuid(required(json, F.ENTRY_ID)),
          Option(fieldText(json, Api.Field.ASSET_ID)).filter(_.nonEmpty).map(uuid),
          isDeleted = fieldText(json, F.DELETED) == "true"
        ))
      val state = historyStateIn(json)
      val shown = shownIn(json)
      def again(notice: Option[String]): Html =
        historyDialog(state, notice = notice, opened = Some(ask.entryId))
      try
        val name = nameOf(externalFolders.getIncludingDeleted(ask.externalFolderId))
        val purged = externalFolders.purgeNow(ask.target, shown).size
        val assets = Util.counted(purged, "asset")
        val message =
          if !ask.isDeleted then s"Permanently deleted $assets from $name"
          else if purged == 0 then s"Permanently deleted “$name”"
          else s"Permanently deleted “$name” and $assets"
        dialogOutcomeResponse(again(None), ujson.Obj("message" -> message, F.ASSETS_LEFT -> false))
      catch case refused: IllegalOperationException => dialogFormValidationResponse(again(Some(refused.msg)))
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.restoreDialog.path)
  def showRestoreDialog(
      repoId: String,
      externalFolderId: String,
      entryId: String = "",
      historyFolderId: String = "",
      all: String = "",
      kind: Seq[String] = Nil,
      from: Option[String] = None,
      to: Option[String] = None)(using request: Request): Response[String] =
    answering {
      val deletion = uuid(entryId)
      val state = historyStateOf(historyFolderId, all, kind, from, to)
      val shown = externalFolders.toRestore(uuid(externalFolderId))
      shown.refusal.foreach(why => throw IllegalOperationException(why))
      htmlResponse(htmx.html.restore_external_folder_dialog(shown, deletion, state))
    }

  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.ExternalFolder.restore.path)
  def htmxRestore(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val id = idIn(json)
      val entryId = uuid(required(json, F.ENTRY_ID))
      val state = historyStateIn(json)
      def refused(why: List[String]): Response[String] =
        logger.debug(s"Restore of External folder [$id] refused: ${why.mkString("; ")}")
        val again =
          try htmx.html.restore_external_folder_dialog(externalFolders.toRestore(id), entryId, state, why)
          catch
            case IllegalOperationException(C.Msg.Err.EXTERNAL_FOLDER_PURGED) =>
              historyDialog(state, notice = Some(C.Msg.Err.EXTERNAL_FOLDER_PURGED), opened = Some(entryId))
        dialogFormValidationResponse(again)
      try
        val outcome = externalFolders.restore(id)
        val stored = externalFolders.getById(id)
        val restored = Restored(nameOf(stored), outcome, showsPaused(id))
        val again = historyDialog(state, restored = Some(restored), opened = Some(entryId))
        val detail = ujson.Obj("message" -> restored.message, F.ASSETS_LEFT -> false, F.ASSETS_CAME -> outcome.restored.nonEmpty)
        dialogOutcomeResponse(again, detail)
      catch
        case held: ValidationException if held.errors.nonEmpty =>
          val FC = FieldConst.ExternalFolder
          val errors = List(FC.PATH, FC.NAME).flatMap(held.errors.get)
          val next =
            if errors.size == 2 then "Resolve both conflicts, then retry Restore"
            else if held.errors.contains(FC.PATH) then FREE_THE_PATH_FIRST
            else FREE_THE_NAME_FIRST
          refused(errors :+ next)
        case IllegalOperationException(C.Msg.Err.CONTENT_IMPORTED_MEANWHILE) => refused(List(RESTORE_IMPORTED_MEANWHILE))
        case refusal: IllegalOperationException => refused(List(refusal.msg))
    }

  private def historyStateOf(
      historyFolderId: String,
      all: String,
      kinds: Seq[String],
      from: Option[String],
      to: Option[String]): HistoryState =
    val folder = historyFolderOf(historyFolderId)
    val days = DateRange.parse(F.FROM, from.filter(_.nonEmpty), F.TO, to.filter(_.nonEmpty))
    val of = folder.filter(_ => all != "true").map(_.externalFolderId)
    HistoryState(folder, ExternalHistoryFilter(of, kindsOf(kinds), days.fold(why => throw ValidationException(why), identity)))

  private def historyStateIn(json: ujson.Obj): HistoryState =
    // htmx's json-enc sends a repeated field as an array, but as a plain string when it occurs once
    val kinds = json.value.get(F.KIND).toList.flatMap(value => value.arrOpt.fold(value.strOpt.toList)(_.toList.flatMap(_.strOpt)))
    def day(field: String) = Option(fieldText(json, field))
    historyStateOf(fieldText(json, F.HISTORY_FOLDER_ID), fieldText(json, F.ALL), kinds, day(F.FROM), day(F.TO))

  private def historyFolderOf(externalFolderId: String): Option[HistoryFolder] =
    Option(externalFolderId).filter(_.nonEmpty).flatMap {
      id =>
        try
          val externalFolder = externalFolders.getIncludingDeleted(uuid(id))
          Some(HistoryFolder(externalFolder.persistedId, externalFolder.folderId, nameOf(externalFolder)))
        catch case IllegalOperationException(C.Msg.Err.EXTERNAL_FOLDER_PURGED) => None
    }

  private def kindsOf(names: Seq[String]): Set[ExternalHistoryKind] =
    if names.isEmpty then throw ValidationException(NO_KIND)
    names.map {
      name =>
        try ExternalHistoryKind.fromDbValue(name)
        catch case _: IllegalArgumentException => throw ValidationException(UNKNOWN_KIND)
    }.toSet

  private def cursorOf(beforeAt: String, beforeId: String): Option[HistoryPosition] =
    (beforeAt, beforeId) match
      case ("", "") => None
      case (at, id) if at.nonEmpty && id.nonEmpty =>
        val time =
          try LocalDateTime.parse(at)
          catch case _: DateTimeParseException => throw ValidationException(CURSOR_AT_NO_TIME)
        Some(HistoryPosition(time, uuid(id)))
      case _ => throw ValidationException(HALF_CURSOR)

  private def ofItsEntry(ask: PurgeNowAsk): PurgeNowAsk =
    externalFolders.entryOf(ask.externalFolderId, ask.entryId): Unit
    ask

  private def required(json: ujson.Obj, field: String): String =
    Option(fieldText(json, field)).filter(_.nonEmpty).getOrElse(throw ValidationException(C.Msg.Err.VALUE_REQUIRED))

  private def idIn(json: ujson.Obj): String = uuid(required(json, F.EXTERNAL_FOLDER_ID))
  private def shownIn(json: ujson.Obj): String = required(json, F.SHOWN)

  private def nameOf(externalFolder: ExternalFolder): String =
    App.altitude.service.folder.getById(externalFolder.folderId).name
  private def nameOf(id: String): String = nameOf(externalFolders.getById(id))

  private def formOf(stored: ExternalFolder, name: String, path: String): Form =
    Form(stored.id, Some(stored.folderId), name, path)

  private def scanInterval: Int = App.altitude.settings.server.externalFolderScanInterval

  private def rendered(form: Form, errors: Map[String, String] = Map.empty): Html =
    htmx.html.external_folder_form(form, scanInterval, errors)

  private def overview(id: String, notice: Option[String] = None, outcome: Option[RemovedGone] = None): Html =
    htmx.html.external_folder_dialog(externalFolders.overview(id), scanInterval, notice, outcome)

  private def historyDialog(
      state: HistoryState,
      notice: Option[String] = None,
      restored: Option[Restored] = None,
      opened: Option[String] = None): Html =
    def firstPage = externalFolders.history(state.filter, before = None)
    val page = opened.fold(firstPage) {
      entryId =>
        try externalFolders.historyThrough(state.filter, entryId)
        catch case _: NotFoundException => firstPage
    }
    htmx.html.external_history_dialog(page, state, notice, restored, opened)

  private def done(message: String, haveAssetsLeft: Boolean = false, isPending: Boolean = false): Response[String] =
    dialogSuccessResponse(ujson.Obj("message" -> message, F.ASSETS_LEFT -> haveAssetsLeft, F.PENDING -> isPending))

  private def scanAtOnce(id: String): Unit =
    try externalFolders.scanNow(id): Unit
    catch
      case notNow: (IllegalOperationException | ObjectStoreException) =>
        logger.debug(s"External folder [$id] is not scanned: ${notNow.getMessage}")

  private def showsPaused(id: String): Boolean = externalFolders.statusIfAny(id).contains(ExternalFolderStatus.Paused)

  private def deciding(id: String)(decision: => Response[String]): Response[String] =
    try decision
    catch
      case IllegalOperationException(C.Msg.Err.EXTERNAL_HOLD_CHANGED) =>
        dialogFormValidationResponse(overview(id, notice = Some(CHANGED_SINCE)))

  initialize()
