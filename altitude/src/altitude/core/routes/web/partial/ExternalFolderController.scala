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
import altitude.core.models.ExternalHistoryPage
import altitude.core.models.ExternalRestore
import altitude.core.models.Feature
import altitude.core.models.HoldInDetail
import altitude.core.models.PurgeNowTarget
import altitude.core.models.RecoveryWindow
import altitude.core.models.RemovalHold
import altitude.core.models.RemovedGone
import altitude.core.routes.BaseController
import altitude.core.routes.BaseController.uuid
import altitude.core.routes.decorators.featuresOff
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireFeatures
import altitude.core.routes.decorators.requireLogin
import altitude.core.util.DateRange
import altitude.core.util.Util

object ExternalFolderController:
  private val INPUT_OF_ERROR = Map(
    FieldConst.ExternalFolder.NAME -> Api.Field.ExternalFolder.NAME,
    FieldConst.ExternalFolder.PATH -> Api.Field.ExternalFolder.PATH)

  // What the dialog of an External folder opens with, where it is not the one that was asked for
  private val HOLD_IS_OVER = "The hold has ended. No further action is needed."
  private val PART_IS_OVER = "Some changes have been resolved. Review the remaining changes below."
  private val CHANGED_SINCE =
    "The files have changed since your last visit. No changes were applied. Review the updated list."

  // Why a read of the history is refused: a kind it does not know, none at all, or a cursor that is not one
  private val UNKNOWN_KIND = s"Unknown ${Api.Field.ExternalFolder.KIND} value"
  private val NO_KIND = s"A read of the history names one ${Api.Field.ExternalFolder.KIND} or more"
  private val HALF_CURSOR =
    s"${Api.Field.ExternalFolder.BEFORE_AT} and ${Api.Field.ExternalFolder.BEFORE_ID} are given together or not at all"
  private val CURSOR_AT_NO_TIME = s"${Api.Field.ExternalFolder.BEFORE_AT} must be a time, as 2024-06-01T10:15:30.123456"

  // Why Purge now has nothing to confirm: what was asked for came back, or was purged, since the history was read
  private val NOTHING_TO_PURGE = "These assets have already been recovered or permanently deleted."

  /** The fields of the form, and of an edit what it is of: `folderId` is its top folder, whose menu the dialog returns to */
  case class Form(externalFolderId: Option[String] = None, folderId: Option[String] = None, name: String = "", path: String = ""):
    def spec: ExternalFolderSpec = ExternalFolderSpec(name, path)

  // What the Admin does where another holds the path of an External folder they restore, or its name alone: an External folder,
  // a Watch folder or a folder, each of which an Admin can edit or delete
  private val FREE_THE_PATH_FIRST = "Change or remove the conflicting path, then retry Restore"
  private val FREE_THE_NAME_FIRST = "Rename or delete the other one first, then restore this one"

  // Why a Restore restores nothing where an import of a content that one of its assets brings back has not committed yet: tried
  // again, that asset stays a Recoverable asset, as the other one has its content
  private val RESTORE_IMPORTED_MEANWHILE =
    "An identical asset was imported during restoration. Nothing was restored. Please try again."

  /**
   * What Purge now is asked of, from an entry of an External folder history: what the entry keeps recoverable, with `assetId`
   * that one file's Recoverable asset, or where `isDeleted` the deleted External folder that the entry of its deletion stands
   * for. The History dialog comes back after it through the entry, open.
   */
  case class PurgeNowAsk(externalFolderId: String, entryId: String, assetId: Option[String], isDeleted: Boolean = false):
    def target: PurgeNowTarget =
      if isDeleted then PurgeNowTarget.Deleted(externalFolderId)
      else assetId.fold(PurgeNowTarget.Entry(externalFolderId, entryId))(one => PurgeNowTarget.Assets(externalFolderId, Set(one)))

  /**
   * The External folder whose History dialog it is, as its ⋯ menu or its dialog opened it: by its ID, its top folder
   * (`folderId`), whose ⋯ trigger the dialog and its confirmations give the focus back to, and its name as it is now, which the
   * dialog names it by
   */
  case class HistoryFolder(externalFolderId: String, folderId: String, name: String)

  /**
   * What the History dialog shows, which a read of its next page, each confirmation that it opens and each one's answer carry, so
   * that the dialog comes back as it was: the External folder that opened it (`folder`), whatever its scope, and what of the
   * history it keeps (`filter`), of that External folder alone or of the whole Library. The root folder's ⋯ menu opens it with no
   * External folder, as the Library may have none left: it keeps the whole Library's history then, and has no other side. One
   * whose External folder was purged since, its row gone, comes back so too ([[historyStateOf]]).
   */
  case class HistoryState(folder: Option[HistoryFolder], filter: ExternalHistoryFilter):
    require(
      filter.externalFolderId.forall(id => folder.exists(_.externalFolderId == id)),
      "The History dialog shows its External folder's history or the whole Library's"
    )

    /** Whether it shows the whole Library's history, rather than its External folder's alone */
    def isAll: Boolean = filter.externalFolderId.isEmpty

    /**
     * The folder whose ⋯ trigger the dialog and its confirmations give the focus back to: its External folder's top folder, or
     * the root folder, whose menu opened it where it has none
     */
    def menuFolderId: String = folder.fold(RequestContext.getRepository.rootFolderId)(_.folderId)

    /**
     * Its request parameters, as a read and a confirmation send them and a confirmation's form has them as fields: the External
     * folder by its ID where it has one, `all` where it is the whole Library's, each kind it keeps by its `dbValue` in the order
     * of the enum (every kind too, as a read names one or more), and the days of its range that are set, as 2024-06-01
     */
    def params: List[(String, String)] =
      val F = Api.Field.ExternalFolder
      val kinds = ExternalHistoryKind.values.toList.filter(filter.kinds.contains).map(F.KIND -> _.dbValue)
      val days =
        filter.days.toList.flatMap(range => range.from.map(F.FROM -> _.toString).toList ++ range.to.map(F.TO -> _.toString))
      folder.map(F.HISTORY_FOLDER_ID -> _.externalFolderId).toList ++ (if isAll then List(F.ALL -> "true") else Nil) ++
        kinds ++ days

  object HistoryState:
    /**
     * As an External folder opens its History dialog, on its side, or as the root folder's ⋯ menu opens it with none, on the
     * whole Library's: of every kind on any day
     */
    def of(folder: Option[HistoryFolder]): HistoryState =
      HistoryState(folder, ExternalHistoryFilter.all(folder.map(_.externalFolderId)))

  /**
   * What came of a Restore, as the History dialog says it once it is done: of the External folder `name`, and whether it is not
   * scanned now, as it came back paused or as its Library has Import off
   */
  case class Restored(name: String, outcome: ExternalRestore, isPaused: Boolean, isImportOff: Boolean):
    /** How many assets came back, as the entry of a Restore counts them */
    def assets: String = if outcome.restored.isEmpty then "no assets" else Util.counted(outcome.restored.size, "asset")

    /** For the snackbar */
    def message: String =
      val back = s"$name restored, with $assets"
      val taken = outcome.contentTaken.size
      if taken == 0 then back
      else s"$back: ${Util.counted(taken, "additional asset remains recoverable", "additional assets remain recoverable")}"

/**
 * The External folders in the explorer: their form, the dialog of one, and what an Admin asks of it. Each route is an Admin's,
 * since the service does not ask who it is, and the path of a directory and why it is unavailable are told nobody else.
 */
class ExternalFolderController extends BaseController:
  import ExternalFolderController.*

  private val F = Api.Field.ExternalFolder
  private def externalFolders = App.altitude.service.externalFolder

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.addDialog.path)
  def showAddDialog(repoId: String)(using request: Request): Response[String] =
    answering {
      requireFeatures(List(Feature.Import))
      htmlResponse(rendered(Form()))
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.editDialog.path)
  def showEditDialog(repoId: String, externalFolderId: String)(using request: Request): Response[String] =
    answering {
      val stored = externalFolders.getById(uuid(externalFolderId))
      htmlResponse(rendered(formOf(stored, nameOf(stored), stored.path)))
    }

  /** Owned by the request's Admin, and scanned at once */
  @requireLogin()
  @requireAdmin()
  @cask.post(Urls.ExternalFolder.add.path)
  def htmxAdd(repoId: String)(using request: Request): Response[String] =
    answering {
      requireFeatures(List(Feature.Import))
      val json = unscrubbedJson.get
      val form = Form(name = fieldText(json, F.NAME), path = fieldText(json, F.PATH))
      submitting(rendered(form, _), fieldOf = INPUT_OF_ERROR) {
        val added = externalFolders.add(form.spec)
        scanAtOnce(added.persistedId)
        done(s"External folder ${nameOf(added)} added")
      }
    }

  /** The editing Admin owns it from here on, and it is scanned at once, as it may be another directory now */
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

  /** How the External folder is, what its last scan found, and what can be done with it */
  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.dialog.path)
  def showDialog(repoId: String, externalFolderId: String)(using request: Request): Response[String] =
    answering(htmlResponse(overview(uuid(externalFolderId))))

  /** Starts a scan and answers at once. A paused External folder is a 409, as is any while the Library has Import off. */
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

  /** It is scanned at once, for what changed while it was paused */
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

  /**
   * The files that failed or are unsupported, and the originals that changed into something that could not be read, are read
   * again by a scan that starts at once, or for a paused one by the first after its resume
   */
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
        if externalFolders.statusIfAny(id).contains(ExternalFolderStatus.Paused) then
          s"Altitude will retry $files when scanning resumes."
        else s"Retrying $files",
        isPending = true
      )
    }

  /** What the removal of the files on a Removal hold takes along; where the hold is over by now, the dialog that says how it is */
  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.removeGoneDialog.path)
  def showRemoveGoneDialog(repoId: String, externalFolderId: String)(using request: Request): Response[String] =
    answering(
      confirmation(externalFolderId, hold => hold.assets + hold.otherFiles > 0, htmx.html.external_folder_removal_dialog(_, _)))

  /**
   * Removes the assets of the files that are gone, as the Admin was shown them. What is not as it was shown then removes nothing,
   * and the dialog comes again with what there is now. Where some files stay on hold, it stays open and says which and why.
   */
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

  /** What becomes of the assets whose files have another picture; where nothing is to accept by now, as the dialog of a removal */
  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.acceptChangesDialog.path)
  def showAcceptChangesDialog(repoId: String, externalFolderId: String)(using request: Request): Response[String] =
    answering(confirmation(externalFolderId, _.changed > 0, htmx.html.external_folder_acceptance_dialog(_, _)))

  /**
   * The confirmation of a decision on a Removal hold, or where the hold has nothing of the kind by now (`isToDecide`), the dialog
   * of the External folder, which says whether the hold is over or has the other kind of files still
   */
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

  /** Takes the files that have another picture as they are, as the Admin was shown them, and starts the scan that refreshes them */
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

  /**
   * A page of the External folder history that the History dialog shows ([[historyStateOf]]): the first page, as a change of its
   * filters asks for it, or as "Show more" does the one of the entries older than that of `beforeAt` and `beforeId`, the last of
   * the page before, which are given together or not at all. Half a cursor, or one at no time, is a 400, as is what
   * [[historyStateOf]] refuses.
   */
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

  /**
   * The History dialog of the External folder whose ⋯ menu or dialog opened it (`externalFolderId`), on its side, or with none,
   * as the root folder's ⋯ menu opens it, of the whole Library: of every kind on any day, newest first. Of an External folder
   * that the Library has, or had and deleted, as every route of the history answers ([[historyStateOf]]); any other is a 404, and
   * an ID that is no UUID a 400.
   */
  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.historyDialog.path)
  def showHistoryDialog(repoId: String, externalFolderId: String = "")(using request: Request): Response[String] =
    answering {
      htmlResponse(historyDialog(HistoryState.of(historyFolderOf(externalFolderId))))
    }

  /**
   * A page of the files of an entry of the history, with what became of each: the first, or the one after the file of `afterPath`
   * and `afterId`, the last of the page before, which are given together or not at all. Of an entry that the Library has,
   * whatever became of its External folder since, as the history outlives it.
   */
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

  /**
   * The confirmation of Purge now of what an entry of the history keeps recoverable, of one file's Recoverable asset, or of the
   * deleted External folder that the entry of its deletion stands for (`deleted`): what people made of the assets, until when
   * they can come back, and what holds Purge now to them. It carries what the History dialog that asks shows
   * ([[historyStateOf]]), which it comes back to. Where nothing of it can come back any more, a 409 that says so, and the dialog
   * it was asked from stays as it is: so too where its External folder was purged and its row is gone, which the history alone
   * names then. Of an External folder that the Library never had, or an entry that is not one of its, a 404.
   */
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

  /**
   * Purges now what the Admin was shown in the confirmation (`shown`), and answers with the History dialog that asked, as it
   * showed the history ([[historyStateIn]]), read anew from the newest entry through the one Purge now was asked from, which is
   * open, and a message for the snackbar. A refusal, as what was shown came back or changed since, or its External folder was
   * purged and its row is gone, as from a second History dialog, purges nothing, and answers that dialog in the same way with
   * why. Of an External folder that the Library never had, or an entry that is not one of its, a 404.
   */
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
        // Before, as the purge of a deleted External folder with no asset deletes it at once. One whose row is gone already is
        // refused here, as Purge now would refuse it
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

  /**
   * The confirmation of a Restore of the deleted External folder, from the entry of its deletion (`entryId`), which the History
   * dialog shows in "All": how many assets come back with it, whether a scan follows, and until when it can be restored. It
   * carries the entry and what the History dialog that asks shows ([[historyStateOf]]), which it comes back to. Where it cannot
   * be restored any more, a 409 that says why, and the dialog stays as it is.
   */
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

  /**
   * Restores the deleted External folder, and answers with the History dialog that asked, as it showed the history
   * ([[historyStateIn]]), read anew from the newest entry through the deletion the Restore was asked from (`entryId`), which says
   * how many assets came back and which assets have the contents of those that stay Recoverable assets, and a message for the
   * snackbar, from which the explorer reads the folders again. The entry is read only to come back through it: where it was
   * pruned meanwhile, the dialog comes back with its first page. A refusal restores nothing, and answers the confirmation again
   * with why under its Restore, which keeps the focus: another holds its path or its name, which the Admin frees first, or its
   * window has ended, or a Purge now or another Restore came first. Where it was purged and its row is gone, as from a second
   * History dialog, there is no confirmation to answer again: the History dialog comes back through the deletion with why, as
   * after a refused Purge now.
   */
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
        val isImportOff = featuresOff(List(Feature.Import)).isDefined
        val restored = Restored(nameOf(stored), outcome, stored.isPaused, isImportOff)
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

  /**
   * What the History dialog shows, as a read and a confirmation send it ([[HistoryState.params]]): the External folder that
   * opened it (`historyFolderId`), its history alone or with `all` "true" the whole Library's, the kinds named, each `kind` an
   * `ExternalHistoryKind.dbValue`, one or more, and the days from `from` to `to`, by the server's time zone, either left open or
   * empty. With no External folder, as the root folder's ⋯ menu opens the dialog, it is the whole Library's history, whatever
   * `all` says. An ID that is no UUID, an unknown kind, no kind, a bad day or a reversed range is a 400. Of an External folder
   * that the Library has, or had and deleted, as every route of the history answers: once it is purged and its row is gone, its
   * top folder with it, the History dialog that it opened has none, as the root folder's has, and its focus goes back to the root
   * folder's ⋯ trigger. Any other is a 404.
   */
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

  /**
   * [[historyStateOf]] the fields of a confirmation's form, as `hx-json-enc` sends them: `kind` a string where the dialog keeps
   * one kind, and an array of them where it keeps several
   */
  private def historyStateIn(json: ujson.Obj): HistoryState =
    val kinds = json.value.get(F.KIND).toList.flatMap(value => value.arrOpt.fold(value.strOpt.toList)(_.toList.flatMap(_.strOpt)))
    def day(field: String) = Option(fieldText(json, field))
    historyStateOf(fieldText(json, F.HISTORY_FOLDER_ID), fieldText(json, F.ALL), kinds, day(F.FROM), day(F.TO))

  /**
   * The External folder of the ID that opened the History dialog, live or deleted, or none where it is empty, or where it was
   * purged and its row is gone ([[historyStateOf]])
   */
  private def historyFolderOf(externalFolderId: String): Option[HistoryFolder] =
    Option(externalFolderId).filter(_.nonEmpty).flatMap {
      id =>
        try
          val externalFolder = externalFolders.getIncludingDeleted(uuid(id))
          Some(HistoryFolder(externalFolder.persistedId, externalFolder.folderId, nameOf(externalFolder)))
        catch case IllegalOperationException(C.Msg.Err.EXTERNAL_FOLDER_PURGED) => None
    }

  // The kinds of change that a read of the history names, by their `dbValue`s: one or more, each one that is known
  private def kindsOf(names: Seq[String]): Set[ExternalHistoryKind] =
    if names.isEmpty then throw ValidationException(NO_KIND)
    names.map {
      name =>
        try ExternalHistoryKind.fromDbValue(name)
        catch case _: IllegalArgumentException => throw ValidationException(UNKNOWN_KIND)
    }.toSet

  // Where a page of the history begins: before the entry of this time, as `LocalDateTime` writes it, and ID, or with neither the
  // first page
  private def cursorOf(beforeAt: String, beforeId: String): Option[ExternalHistoryPage.Before] =
    (beforeAt, beforeId) match
      case ("", "") => None
      case (at, id) if at.nonEmpty && id.nonEmpty =>
        val time =
          try LocalDateTime.parse(at)
          catch case _: DateTimeParseException => throw ValidationException(CURSOR_AT_NO_TIME)
        Some(ExternalHistoryPage.Before(time, uuid(id)))
      case _ => throw ValidationException(HALF_CURSOR)

  // The ask, once its entry is known to be one of its External folder's in the Library, as every entry that the history offers
  // Purge now in is. Purge now of one asset or of the deleted External folder reads the entry only to open it again after, so an
  // entry that is not one of its is a 404 here, as Purge now of the entry itself has it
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

  /**
   * The History dialog as `state` shows it, and what it opens with where it is not only what was asked for: a `notice`, or what
   * came of a Restore. Its first page, or where an entry was acted on (`opened`), every entry that it keeps from the newest down
   * to that one, which is open, as Purge now and Restore come back to it. One pruned meanwhile is on no page: the first is shown
   * without it.
   */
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

  /**
   * The answer of what was done: `message` for the snackbar, whether the page has assets on show that are no more, and whether
   * what was asked for is still to come
   */
  private def done(message: String, haveAssetsLeft: Boolean = false, isPending: Boolean = false): Response[String] =
    dialogSuccessResponse(ujson.Obj("message" -> message, F.ASSETS_LEFT -> haveAssetsLeft, F.PENDING -> isPending))

  /** Starts a scan after what was done, unless its resume does, as it is paused, or the return of the Library's files */
  private def scanAtOnce(id: String): Unit =
    try externalFolders.scanNow(id): Unit
    catch
      case notNow: (IllegalOperationException | ObjectStoreException) =>
        logger.debug(s"External folder [$id] is not scanned: ${notNow.getMessage}")

  /** Runs a decision on a Removal hold, or answers the dialog again where the hold is not as the Admin was shown it */
  private def deciding(id: String)(decision: => Response[String]): Response[String] =
    try decision
    catch
      case IllegalOperationException(C.Msg.Err.EXTERNAL_HOLD_CHANGED) =>
        dialogFormValidationResponse(overview(id, notice = Some(CHANGED_SINCE)))

  initialize()
