package altitude.core.routes.web.partial

import cask.Request
import cask.Response
import org.slf4j.Logger
import play.twirl.api.Html

import scala.annotation.tailrec

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.Validators
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderOverview
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ExternalHistoryFiles
import altitude.core.models.ExternalHistoryPage
import altitude.core.models.ExternalRestore
import altitude.core.models.HoldInDetail
import altitude.core.models.PurgeNowTarget
import altitude.core.models.RecoveryWindow
import altitude.core.models.RemovalHold
import altitude.core.models.RemovedGone
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireLogin
import altitude.core.util.Util

object ExternalFolderController:
  private val INPUT_OF_ERROR = Map(
    FieldConst.ExternalFolder.NAME -> Api.Field.ExternalFolder.NAME,
    FieldConst.ExternalFolder.PATH -> Api.Field.ExternalFolder.PATH)

  // What the dialog of an External folder opens with, where it is not the one that was asked for
  private val HOLD_IS_OVER = "The hold is over: nothing is left to decide on."
  private val PART_IS_OVER = "This part of the hold is over. What is left to decide on is below."
  private val CHANGED_SINCE =
    "The files changed since you were shown them, so nothing was done. This is how it is now: look again, then decide."

  // Why Purge now has nothing to confirm: what was asked for came back, or was purged, since the history was read
  private val NOTHING_TO_PURGE = "These assets came back or were purged meanwhile, so there is nothing to purge"

  /** The fields of the form, and of an edit what it is of: `folderId` is its top folder, whose menu the dialog returns to */
  case class Form(externalFolderId: Option[String] = None, folderId: Option[String] = None, name: String = "", path: String = ""):
    def spec: ExternalFolderSpec = ExternalFolderSpec(name, path)

  // What the Admin does where another holds the path of an External folder they restore, or its name alone: an External folder,
  // a Watch folder or a folder, each of which an Admin can edit or delete. The style guide's sample of a refused Restore says the
  // first too
  private[web] val FREE_THE_PATH_FIRST = "Edit or delete the other one first, then restore this one"
  private val FREE_THE_NAME_FIRST = "Rename or delete the other one first, then restore this one"

  // Why a Restore restores nothing where an import of a content that one of its assets brings back has not committed yet: tried
  // again, that asset stays a Recoverable asset, as the other one has its content
  private val RESTORE_IMPORTED_MEANWHILE =
    "An asset with the content of one of its assets was imported meanwhile, so nothing was restored: try again"

  /**
   * What Purge now is asked of, from an entry of an External folder history: what the entry keeps recoverable, with `assetId`
   * that one file's Recoverable asset, or where `isDeleted` the deleted External folder that the entry of its deletion stands
   * for. `entries` is how many entries the history showed, as many as it shows again after it, with the entry open: the External
   * folder's in its dialog, or where `ofLibrary` the whole Library's in a dialog of its own.
   */
  case class PurgeNowAsk(
      externalFolderId: String,
      entryId: String,
      assetId: Option[String],
      entries: Int,
      isDeleted: Boolean = false,
      ofLibrary: Boolean = false):
    def target: PurgeNowTarget =
      if isDeleted then PurgeNowTarget.Deleted(externalFolderId)
      else assetId.fold(PurgeNowTarget.Entry(externalFolderId, entryId))(one => PurgeNowTarget.Assets(externalFolderId, Set(one)))

  /** What came of a Restore, as the Library's history says it once it is done: of the External folder `name`, paused or not */
  case class Restored(name: String, outcome: ExternalRestore, isPaused: Boolean):
    /** How many assets came back, as the entry of a Restore counts them */
    def assets: String = if outcome.restored.isEmpty then "no assets" else Util.counted(outcome.restored.size, "asset")

    /** For the snackbar */
    def message: String =
      val back = s"$name restored, with $assets"
      val taken = outcome.contentTaken.size
      if taken == 0 then back
      else s"$back: ${Util.counted(taken, "more stays a Recoverable asset", "more stay Recoverable assets")}"

/**
 * The External folders in the explorer: their form, the dialog of one, and what an Admin asks of it. Each route is an Admin's,
 * since the service does not ask who it is, and the path of a directory and why it is unavailable are told nobody else.
 */
class ExternalFolderController(using logger: Logger) extends BaseController:
  import ExternalFolderController.*

  private val F = Api.Field.ExternalFolder
  private val ENTRIES_STEP = C.ExternalHistory.ENTRIES_STEP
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

  /** Owned by the request's Admin, and scanned at once */
  @requireLogin()
  @requireAdmin()
  @cask.post(Urls.ExternalFolder.add.path)
  def htmxAdd(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val form = Form(name = text(json, F.NAME), path = text(json, F.PATH))
      saving(form) {
        val added = externalFolders.add(form.spec)
        scanAtOnce(added.persistedId)
        done(s"External folder ${nameOf(added)} added: its files show as they are read")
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
      val form = formOf(stored, text(json, F.NAME), text(json, F.PATH))
      saving(form) {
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

  /** Starts a scan and answers at once. A paused External folder is a 409. */
  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.ExternalFolder.scan.path)
  def htmxScan(repoId: String)(using request: Request): Response[String] =
    answering {
      val id = idIn(unscrubbedJson.get)
      logger.info(s"Account [${RequestContext.getAccount.persistedId}] asked for a scan of External folder [$id]")
      externalFolders.scanNow(id): Unit
      done(s"Scanning ${nameOf(id)}")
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
      val later = if externalFolders.getById(id).isPaused then " once it is resumed" else ""
      done(s"${Util.counted(retried, "file")} of ${nameOf(id)} ${if retried == 1 then "is" else "are"} read again$later")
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
            "<!doctype html>" + overview(id, outcome = Some(outcome)),
            ujson.Obj("message" -> s"$removed from $name: $kept", F.ASSETS_LEFT -> (outcome.removed > 0), F.KEPT -> outcome.kept)
          )
        else if outcome.removed > 0 then done(s"$assets removed from $name", haveAssetsLeft = true)
        else done(s"The files of $name that are gone are forgotten")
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
        val history = externalFolders.history(shown.externalFolder.persistedId, ENTRIES_STEP)
        htmx.html.external_folder_dialog(shown, scanInterval, notice = Some(notice), history = history))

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
        done(s"${Util.counted(changed, "changed file")} of ${nameOf(id)} accepted")
      }
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.deleteDialog.path)
  def showDeleteDialog(repoId: String, externalFolderId: String)(using request: Request): Response[String] =
    answering {
      val stored = externalFolders.getById(uuid(externalFolderId))
      val window = RecoveryWindow.of(App.altitude.settings.current)
      htmlResponse(
        htmx.html.delete_external_folder_dialog(stored, nameOf(stored), externalFolders.workOf(stored.persistedId), window))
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
   * The newest `entries` entries of the External folder history of the External folder, or with none of the whole Library, as
   * "Show more" of either dialog asks for them, at least as many as a first read shows. Of an External folder that the Library
   * has, or had and deleted while its row is there: the service reads an empty history of any other, which the route answers as
   * unknown.
   */
  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.history.path)
  def showHistory(repoId: String, externalFolderId: String = "", entries: Int = ENTRIES_STEP)(using
      request: Request): Response[String] =
    answering {
      val of = Option(externalFolderId).filter(_.nonEmpty).map(id => externalFolders.getIncludingDeleted(uuid(id)).persistedId)
      val within = entriesWithin(entries)
      htmlResponse(htmx.html.external_history(historyOf(of, within), of, within))
    }

  /**
   * Every External folder's history of the Library, deleted ones and those whose rows are gone included, newest first, in a
   * dialog of its own, where a deleted External folder within its Recovery window can be restored or purged now
   */
  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.historyDialog.path)
  def showHistoryDialog(repoId: String)(using request: Request): Response[String] =
    answering(htmlResponse(libraryHistory()))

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
   * they can come back, and what holds Purge now to them. Where nothing of it can come back any more, a 409 that says so, and the
   * dialog it was asked from stays as it is. `ofLibrary` says whose history asks: the whole Library's, or the External folder's.
   * Of an External folder that the Library does not have any more, or an entry that is not one of its, a 404.
   */
  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.purgeNowDialog.path)
  def showPurgeNowDialog(
      repoId: String,
      externalFolderId: String,
      entryId: String,
      assetId: String = "",
      entries: Int = ENTRIES_STEP,
      deleted: String = "",
      ofLibrary: String = "")(using request: Request): Response[String] =
    answering {
      val ask = ofItsEntry(
        PurgeNowAsk(
          uuid(externalFolderId),
          uuid(entryId),
          Option(assetId).filter(_.nonEmpty).map(uuid),
          entriesWithin(entries),
          isDeleted = deleted == "true",
          ofLibrary = ofLibrary == "true"
        ))
      val stored = externalFolders.getIncludingDeleted(ask.externalFolderId)
      val toPurge =
        try externalFolders.toPurgeNow(ask.target)
        catch case IllegalOperationException(C.Msg.Err.RECOVERABLE_GONE) => throw IllegalOperationException(NOTHING_TO_PURGE)
      htmlResponse(htmx.html.purge_now_dialog(stored, nameOf(stored), ask, toPurge))
    }

  /**
   * Purges now what the Admin was shown in the confirmation (`shown`), and answers with the dialog of the history that asked
   * again, the External folder's or the Library's, its history read anew with the entry open, and a message for the snackbar. A
   * refusal, as what was shown came back or changed since, purges nothing, and answers that dialog in the same way with why. From
   * the dialog of an External folder that is deleted by then, the message alone, and a refusal as a 409. Of an External folder
   * that the Library does not have any more, or an entry that is not one of its, a 404.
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
          Option(text(json, Api.Field.ASSET_ID)).filter(_.nonEmpty).map(uuid),
          entriesIn(json),
          isDeleted = text(json, F.DELETED) == "true",
          ofLibrary = text(json, F.OF_LIBRARY) == "true"
        ))
      val shown = shownIn(json)
      def isLive = externalFolders.statusIfAny(ask.externalFolderId).isDefined
      // Before, as the purge of a deleted External folder with no asset deletes it at once
      val name = nameOf(externalFolders.getIncludingDeleted(ask.externalFolderId))
      def again(entries: Int, notice: Option[String]): Html =
        if ask.ofLibrary then libraryHistory(entries, notice, opened = Some(ask.entryId))
        else overview(ask.externalFolderId, notice = notice, entries = entries, opened = Some(ask.entryId))
      try
        val purged = Util.counted(externalFolders.purgeNow(ask.target, shown).size, "asset")
        val message = if ask.isDeleted then s"$name purged now, with $purged" else s"$purged of $name purged now"
        if !ask.ofLibrary && !isLive then done(s"$purged purged now")
        else
          // One more entry is the history's now: this Purge now's own, which comes first
          dialogOutcomeResponse(
            "<!doctype html>" + again(ask.entries + 1, None),
            ujson.Obj("message" -> message, F.ASSETS_LEFT -> false))
      catch
        case refused: IllegalOperationException if ask.ofLibrary || isLive =>
          dialogFormValidationResponse("<!doctype html>" + again(ask.entries, Some(refused.msg)))
    }

  /**
   * The confirmation of a Restore of the deleted External folder, from the Library's history: how many assets come back with it,
   * whether a scan follows, and until when it can be restored. Where it cannot be restored any more, a 409 that says why, and the
   * history stays as it is. `ofLibrary` is sent with every confirmation that the Library's history opens, and says nothing here:
   * a Restore is offered there only, and comes back to it.
   */
  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.restoreDialog.path)
  def showRestoreDialog(repoId: String, externalFolderId: String, entries: Int = ENTRIES_STEP, ofLibrary: String = "")(using
      request: Request): Response[String] =
    answering {
      val shown = externalFolders.toRestore(uuid(externalFolderId))
      shown.refusal.foreach(why => throw IllegalOperationException(why))
      htmlResponse(htmx.html.restore_external_folder_dialog(shown, entriesWithin(entries)))
    }

  /**
   * Restores the deleted External folder, and answers with the Library's history again, read anew, which says how many assets
   * came back and which assets have the contents of those that stay Recoverable assets, and a message for the snackbar, from
   * which the explorer reads the folders again. A refusal restores nothing, and answers the confirmation again with why under its
   * Restore, which keeps the focus: another holds its path or its name, which the Admin frees first, or its window has ended, or
   * a Purge now or another Restore came first.
   */
  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.ExternalFolder.restore.path)
  def htmxRestore(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val id = idIn(json)
      val entries = entriesIn(json)
      def refused(why: List[String]): Response[String] =
        logger.debug(s"Restore of External folder [$id] refused: ${why.mkString("; ")}")
        dialogFormValidationResponse(
          "<!doctype html>" + htmx.html.restore_external_folder_dialog(externalFolders.toRestore(id), entries, why))
      try
        val outcome = externalFolders.restore(id)
        val stored = externalFolders.getById(id)
        val restored = Restored(nameOf(stored), outcome, stored.isPaused)
        // One more entry is the history's now: this Restore's own, which comes first
        val again = libraryHistory(entries + 1, restored = Some(restored))
        val detail = ujson.Obj("message" -> restored.message, F.ASSETS_LEFT -> false, F.ASSETS_CAME -> outcome.restored.nonEmpty)
        dialogOutcomeResponse("<!doctype html>" + again, detail)
      catch
        case held: ValidationException if held.errors.nonEmpty =>
          val FC = FieldConst.ExternalFolder
          val freeIt = if held.errors.contains(FC.PATH) then FREE_THE_PATH_FIRST else FREE_THE_NAME_FIRST
          refused(List(FC.PATH, FC.NAME).flatMap(held.errors.get) :+ freeIt)
        case IllegalOperationException(C.Msg.Err.CONTENT_IMPORTED_MEANWHILE) => refused(List(RESTORE_IMPORTED_MEANWHILE))
        case refusal: IllegalOperationException => refused(List(refusal.msg))
    }

  private def uuid(id: String): String =
    if Validators.isUuid(id) then id else throw ValidationException(C.Msg.Err.VALUE_NOT_A_UUID)

  // The ask, once its entry is known to be one of its External folder's in the Library, as every entry that the history offers
  // Purge now in is. Purge now of one asset or of the deleted External folder reads the entry only to open it again after, so an
  // entry that is not one of its is a 404 here, as Purge now of the entry itself has it
  private def ofItsEntry(ask: PurgeNowAsk): PurgeNowAsk =
    externalFolders.entryOf(ask.externalFolderId, ask.entryId): Unit
    ask

  // As many entries as were asked for, at least as many as a first read shows and at most as many as a list of them does
  private def entriesWithin(entries: Int): Int = entries.max(ENTRIES_STEP).min(C.ExternalHistory.MAX_ENTRIES)

  private def entriesIn(json: ujson.Obj): Int = entriesWithin(text(json, F.ENTRIES).toIntOption.getOrElse(ENTRIES_STEP))

  private def text(json: ujson.Obj, field: String): String = json.value.get(field).flatMap(_.strOpt).getOrElse("")

  private def required(json: ujson.Obj, field: String): String =
    Option(text(json, field)).filter(_.nonEmpty).getOrElse(throw ValidationException(C.Msg.Err.VALUE_REQUIRED))

  private def idIn(json: ujson.Obj): String = uuid(required(json, F.EXTERNAL_FOLDER_ID))
  private def shownIn(json: ujson.Obj): String = required(json, F.SHOWN)

  private def nameOf(externalFolder: ExternalFolder): String =
    App.altitude.service.folder.getById(externalFolder.folderId).name
  private def nameOf(id: String): String = nameOf(externalFolders.getById(id))

  private def formOf(stored: ExternalFolder, name: String, path: String): Form =
    Form(stored.id, Some(stored.folderId), name, path)

  private def scanInterval: Int = App.altitude.settings.current.externalFolderScanInterval

  private def rendered(form: Form, errors: Map[String, String] = Map.empty): Html =
    htmx.html.external_folder_form(form, RequestContext.getAccount.name, scanInterval, errors)

  /**
   * The dialog of the External folder, with the newest `entries` of its history, `opened` among them open. Entries written since
   * the history was shown come before that one, so as many more are shown as it takes to reach it, if the history has it.
   */
  private def overview(
      id: String,
      notice: Option[String] = None,
      outcome: Option[RemovedGone] = None,
      entries: Int = ENTRIES_STEP,
      opened: Option[String] = None): Html =
    val (history, shown) = historyThrough(Some(id), entries, opened)
    htmx.html.external_folder_dialog(externalFolders.overview(id), scanInterval, notice, outcome, history, shown, opened)

  /**
   * The Library's history in its dialog, with its newest `entries` entries, `opened` among them open as [[overview]] has it, and
   * what it opens with where it is not only what was asked for: a `notice`, or what came of a Restore
   */
  private def libraryHistory(
      entries: Int = ENTRIES_STEP,
      notice: Option[String] = None,
      restored: Option[Restored] = None,
      opened: Option[String] = None): Html =
    val (history, shown) = historyThrough(None, entries, opened)
    htmx.html.external_history_dialog(history, shown, notice, restored, opened)

  // The newest `shown` entries of the history of the External folder, or with none of the whole Library
  private def historyOf(of: Option[String], shown: Int): ExternalHistoryPage =
    of.fold(externalFolders.history(shown))(externalFolders.history(_, shown))

  // The newest `entries` entries of the history, then twice as many and so on, until they have the opened one or are all there
  // is: each read costs the entries it shows
  @tailrec
  private def historyThrough(of: Option[String], entries: Int, opened: Option[String]): (ExternalHistoryPage, Int) =
    val page = historyOf(of, entries)
    val hasOpened = opened.forall(page.shows)
    if hasOpened || !page.hasEarlier || entries == entriesWithin(Int.MaxValue) then (page, entries)
    else historyThrough(of, entriesWithin((entries * 2L).min(Int.MaxValue).toInt), opened)

  /** The answer of what was done: `message` for the snackbar, and whether the page has assets on show that are no more */
  private def done(message: String, haveAssetsLeft: Boolean = false): Response[String] =
    dialogSuccessResponse(ujson.Obj("message" -> message, F.ASSETS_LEFT -> haveAssetsLeft))

  /** Starts a scan after what was done, unless the External folder is paused, when its resume does */
  private def scanAtOnce(id: String): Unit =
    try externalFolders.scanNow(id): Unit
    catch case paused: IllegalOperationException => logger.debug(s"External folder [$id] is not scanned: ${paused.msg}")

  /** Runs a decision on a Removal hold, or answers the dialog again where the hold is not as the Admin was shown it */
  private def deciding(id: String)(decision: => Response[String]): Response[String] =
    try decision
    catch
      case IllegalOperationException(C.Msg.Err.EXTERNAL_HOLD_CHANGED) =>
        dialogFormValidationResponse("<!doctype html>" + overview(id, notice = Some(CHANGED_SINCE)))

  /** Runs the write, or answers the form again with its errors */
  private def saving(form: Form)(write: => Response[String]): Response[String] =
    try write
    catch
      case ex: ValidationException if ex.errors.nonEmpty =>
        val fieldErrors = ex.errors.toMap.map((key, error) => INPUT_OF_ERROR.getOrElse(key, key) -> error)
        logger.debug(s"External folder form refused: ${fieldErrors.keys.mkString(", ")}")
        dialogFormValidationResponse("<!doctype html>" + rendered(form, fieldErrors))

  initialize()
