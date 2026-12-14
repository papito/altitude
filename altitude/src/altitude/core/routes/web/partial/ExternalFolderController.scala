package altitude.core.routes.web.partial

import cask.Request
import cask.Response
import org.slf4j.Logger
import play.twirl.api.Html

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
import altitude.core.models.HoldInDetail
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

  /** The fields of the form, and of an edit what it is of: `folderId` is its top folder, whose menu the dialog returns to */
  case class Form(externalFolderId: Option[String] = None, folderId: Option[String] = None, name: String = "", path: String = ""):
    def spec: ExternalFolderSpec = ExternalFolderSpec(name, path)

/**
 * The External folders in the explorer: their form, the dialog of one, and what an Admin asks of it. Each route is an Admin's,
 * since the service does not ask who it is, and the path of a directory and why it is unavailable are told nobody else.
 */
class ExternalFolderController(using logger: Logger) extends BaseController:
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

  /** The failed files are read again by a scan that starts at once, or for a paused one by the first after its resume */
  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.ExternalFolder.retry.path)
  def htmxRetry(repoId: String)(using request: Request): Response[String] =
    answering {
      val id = idIn(unscrubbedJson.get)
      val retried = externalFolders.retryFailed(id)
      scanAtOnce(id)
      val files = if retried == 1 then "The failed file" else s"The ${Util.count(retried)} failed files"
      val later = if externalFolders.getById(id).isPaused then " once it is resumed" else ""
      done(s"$files of ${nameOf(id)} ${if retried == 1 then "is" else "are"} read again$later")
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
        if outcome.kept > 0 then
          val kept = if outcome.kept == 1 then "1 file stays on hold" else s"${Util.count(outcome.kept)} files stay on hold"
          val removed = if outcome.removed > 0 then s"${assets(outcome.removed)} removed" else "Nothing removed"
          dialogOutcomeResponse(
            "<!doctype html>" + overview(id, outcome = Some(outcome)),
            ujson.Obj("message" -> s"$removed from $name: $kept", F.ASSETS_LEFT -> (outcome.removed > 0), F.KEPT -> outcome.kept)
          )
        else if outcome.removed > 0 then done(s"${assets(outcome.removed)} removed from $name", haveAssetsLeft = true)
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
        done(s"${if changed == 1 then "1 changed file" else s"${Util.count(changed)} changed files"} of ${nameOf(id)} accepted")
      }
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.ExternalFolder.deleteDialog.path)
  def showDeleteDialog(repoId: String, externalFolderId: String)(using request: Request): Response[String] =
    answering {
      val stored = externalFolders.getById(uuid(externalFolderId))
      htmlResponse(htmx.html.delete_external_folder_dialog(stored, nameOf(stored), externalFolders.workOf(stored.persistedId)))
    }

  @requireLogin()
  @requireAdmin()
  @cask.delete(Urls.ExternalFolder.delete.path)
  def htmxDelete(repoId: String, externalFolderId: String)(using request: Request): Response[String] =
    answering {
      val stored = externalFolders.getById(uuid(externalFolderId))
      val name = nameOf(stored)
      val removed = externalFolders.remove(stored.persistedId)
      val withAssets = if removed > 0 then s", with its ${assets(removed)}" else ""
      done(s"$name deleted$withAssets", haveAssetsLeft = removed > 0)
    }

  private def uuid(id: String): String =
    if Validators.isUuid(id) then id else throw ValidationException(C.Msg.Err.VALUE_NOT_A_UUID)

  private def text(json: ujson.Obj, field: String): String = json.value.get(field).flatMap(_.strOpt).getOrElse("")

  private def required(json: ujson.Obj, field: String): String =
    Option(text(json, field)).filter(_.nonEmpty).getOrElse(throw ValidationException(C.Msg.Err.VALUE_REQUIRED))

  private def idIn(json: ujson.Obj): String = uuid(required(json, F.EXTERNAL_FOLDER_ID))
  private def shownIn(json: ujson.Obj): String = required(json, F.SHOWN)

  private def nameOf(externalFolder: ExternalFolder): String =
    App.altitude.service.folder.getById(externalFolder.folderId).name
  private def nameOf(id: String): String = nameOf(externalFolders.getById(id))

  private def assets(count: Int): String = if count == 1 then "1 asset" else s"${Util.count(count)} assets"

  private def formOf(stored: ExternalFolder, name: String, path: String): Form =
    Form(stored.id, Some(stored.folderId), name, path)

  private def scanInterval: Int = App.altitude.settings.current.externalFolderScanInterval

  private def rendered(form: Form, errors: Map[String, String] = Map.empty): Html =
    htmx.html.external_folder_form(form, RequestContext.getAccount.name, scanInterval, errors)

  private def overview(id: String, notice: Option[String] = None, outcome: Option[RemovedGone] = None): Html =
    htmx.html.external_folder_dialog(externalFolders.overview(id), scanInterval, notice, outcome)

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
