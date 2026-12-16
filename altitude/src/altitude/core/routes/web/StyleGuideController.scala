package altitude.core.routes.web

import cask.Request
import cask.model.Response
import java.nio.file.Path
import org.slf4j.Logger

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.DataScrubber
import altitude.core.Environment
import altitude.core.FieldConst
import altitude.core.NotFoundException
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.Validators.ApiRequestValidator
import altitude.core.models.ExternalHistoryFiles
import altitude.core.models.Repository
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.rememberRepository
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.web.partial.ExternalFolderController.PurgeNowAsk
import altitude.core.util.StyleGuideScan
import altitude.core.util.Util

object StyleGuideController:
  object Field:
    val NAME = "name"

  /** Where styles are written, under the `altitude` module directory */
  def scanRoots(moduleDir: Path): Seq[Path] =
    Seq("css", "js").map(moduleDir.resolve("static").resolve(_)) :+ moduleDir.resolve("views")

  // Left out of the scan: vendored stylesheets, whose literals are not the app's; the guide's own files, whose specimens would
  // count as uses; the setup page's private `--setup-*` palette; and the design tweaks adapter, which names tokens to
  // configure the panel rather than to use them. Everything under a `lib/` directory is skipped by the scan itself
  val excludedFiles: Set[String] = Set(
    "font-awesome.min.css",
    "leaflet.css",
    "flatpickr.css",
    "style_guide.scala.html",
    "style_guide.css",
    "style-guide.js",
    "setup.css",
    "design-tweaks.js"
  )

/** The style guide page and the source scan behind it. `App` registers these routes in dev only. */
class StyleGuideController(using logger: Logger) extends BaseController:
  import StyleGuideController.{ excludedFiles, scanRoots, Field }

  private val prefix = "htmx/style-guide"

  // The working directory of a dev run is the repository root
  private val moduleDir = Path.of(Environment.ROOT_PATH, "altitude")

  private val nameScrubber = DataScrubber(trim = List(Field.NAME))
  private val nameValidator = ApiRequestValidator(required = List(Field.NAME))

  /** Scans the source tree on every request, so an edit shows on reload */
  @requireLogin()
  @rememberRepository()
  @cask.get(Urls.Page.styleGuide.path)
  def styleGuide(repoId: String): Response[String] =
    val scan = StyleGuideScan.scan(scanRoots(moduleDir), excludedFiles)
    logger.debug(s"Style guide scanned ${scan.filesScanned} source files")

    // Embedded in a script element, which a "</" in a scanned value could otherwise close
    val scanJson = ujson.write(scan.toJson).replace("</", "<\\/")
    val stats = App.altitude.service.stats.getStats
    val payload = "<!doctype html>" + html.style_guide(stats = stats, scanJson = scanJson)
    cask.Response(payload, 200, Seq(("Content-Type", "text/html")))

  /**
   * The source scan for the design tweaks panel (`static/js/lib/tokentweak.js`), which reads its sources schema v1 from it:
   * `version`, `rootTokens`, `literals` and `lengthLiterals`. The other keys are the style guide's.
   */
  @requireLogin()
  @cask.get("/style-guide/scan.json")
  def scanJson(): Response[String] =
    val scan = StyleGuideScan.scan(scanRoots(moduleDir), excludedFiles)
    logger.debug(s"Style guide scanned ${scan.filesScanned} source files for the design tweaks panel")
    cask.Response(ujson.write(scan.toJson), 200, Seq(("Content-Type", "application/json")))

  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId/dialogs/sample")
  def showSampleDialog(repoId: String): Response[String] =
    val payload = "<!doctype html>" + htmx.html.style_guide_sample_dialog()
    cask.Response(payload, 200, Seq(("Content-Type", "text/html")))

  /** The New library dialog in its name-taken error state, posting to the sample operation below rather than the create route */
  @requireLogin()
  @cask.get(Urls.StyleGuide.newLibraryDialog.path)
  def showNewLibrarySample(repoId: String): Response[String] =
    htmlResponse(
      htmx.html.new_library_dialog(
        fieldErrors = Map(Api.Field.Library.NAME -> C.Msg.Err.LIBRARY_NAME_TAKEN.format("client smith")),
        formJson = ujson.Obj(Api.Field.Library.NAME -> "client  smith"),
        postUrl = Urls.StyleGuide.newLibrary()
      ))

  /** Validates the name as the create route does, except for whether it is taken, and creates nothing */
  @requireLogin()
  @cask.post(Urls.StyleGuide.newLibrary.path)
  def htmxSubmitNewLibrarySample(repoId: String)(using request: Request): Response[String] =
    val jsonIn: ujson.Obj = unscrubbedJson.get
    val name = jsonIn.obj.get(Api.Field.Library.NAME).flatMap(_.strOpt).getOrElse("")

    try Repository.validName(name)
    catch
      case ex: ValidationException =>
        return dialogFormValidationResponse(
          "<!doctype html>" + htmx.html.new_library_dialog(
            fieldErrors = Map(Api.Field.Library.NAME -> ex.errors.getOrElse(FieldConst.Repository.NAME, ex.message)),
            formJson = jsonIn,
            postUrl = Urls.StyleGuide.newLibrary()
          ))

    cask.Response("", 200, Seq(("Content-Type", "text/html")))

  /** Validates as a real dialog does and persists nothing */
  @requireLogin()
  @cask.post(Urls.StyleGuide.sample.path)
  def htmxSubmitSample(repoId: String)(using request: Request): Response[String] =
    val jsonIn: ujson.Obj = nameScrubber.scrub(unscrubbedJson.get)

    try nameValidator.validate(jsonIn)
    catch
      case validationException: ValidationException =>
        val payload = "<!doctype html>" + htmx.html.style_guide_sample_dialog(fieldErrors = validationException.errors.toMap)
        return dialogFormValidationResponse(payload)

    cask.Response("", 200, Seq(("Content-Type", "text/html")))

  // -- The sample of an External folder history (`ExternalHistorySample`) -----------------------------------------------------
  //
  // The real templates, asking these routes in place of the External folders' (`Urls.StyleGuide.historyRoutes`). A confirmed
  // Purge now or Restore stores nothing, and its answer is retargeted at the confirmation with no success detail, as a refusal's
  // is: a success would send `EXTERNAL_FOLDERS_CHANGED_EVENT`, whose listener reads the Library's folder tree into the page's
  // specimen of it. So it shows no snackbar.

  private val F = Api.Field.ExternalFolder
  private val ENTRIES_STEP = C.ExternalHistory.ENTRIES_STEP
  private val historyRoutes = Urls.StyleGuide.historyRoutes
  private val NO_SUCH_SAMPLE = "The sample has no such External folder or entry"

  private def sample(done: Option[ExternalHistorySample.Done] = None) = ExternalHistorySample(Util.utcNow.toLocalDateTime, done)

  /** The Library's history in its dialog, as its History control opens it */
  @requireLogin()
  @cask.get(Urls.StyleGuide.externalHistoryDialog.path)
  def showExternalHistorySample(repoId: String): Response[String] =
    htmlResponse(htmx.html.external_history_dialog(sample().page(ENTRIES_STEP), ENTRIES_STEP, routes = historyRoutes))

  /** Its newest `entries` entries, as "Show more" asks for them */
  @requireLogin()
  @cask.get(Urls.StyleGuide.externalHistory.path)
  def showExternalHistoryEntriesSample(repoId: String, entries: Int = ENTRIES_STEP): Response[String] =
    val shown = entries.max(ENTRIES_STEP)
    htmlResponse(htmx.html.external_history(sample().page(shown), None, shown, routes = historyRoutes))

  /** A page of the files of an entry: the first, or the one after the file of `afterPath` and `afterId` */
  @requireLogin()
  @cask.get(Urls.StyleGuide.externalHistoryFiles.path)
  def showExternalHistoryFilesSample(
      repoId: String,
      entryId: String,
      afterPath: String = "",
      afterId: String = ""): Response[String] =
    answering {
      val after = Option.when(afterId.nonEmpty)(ExternalHistoryFiles.After(afterPath, afterId))
      val page = sample().files(entryId, after).getOrElse(throw NotFoundException(NO_SUCH_SAMPLE))
      htmlResponse(htmx.html.external_history_files(page, isFirst = after.isEmpty, historyRoutes))
    }

  /** The confirmation of Purge now that a control of the history asks for */
  @requireLogin()
  @cask.get(Urls.StyleGuide.purgeNowDialog.path)
  def showPurgeNowSample(
      repoId: String,
      externalFolderId: String,
      entryId: String,
      assetId: String = "",
      entries: Int = ENTRIES_STEP,
      deleted: String = "",
      ofLibrary: String = ""): Response[String] =
    answering {
      val ask = PurgeNowAsk(
        externalFolderId,
        entryId,
        Option(assetId).filter(_.nonEmpty),
        entries.max(ENTRIES_STEP),
        isDeleted = deleted == "true",
        ofLibrary = ofLibrary == "true")
      val (externalFolder, name, toPurge) = sample().toPurgeNow(ask).getOrElse(throw NotFoundException(NO_SUCH_SAMPLE))
      htmlResponse(htmx.html.purge_now_dialog(externalFolder, name, ask, toPurge, historyRoutes))
    }

  /** Purges nothing, and answers the history again as the real one does: its entry first, and the entry it was asked from open */
  @requireLogin()
  @cask.put(Urls.StyleGuide.purgeNow.path)
  def htmxPurgeNowSample(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val ask = PurgeNowAsk(
        textIn(json, F.EXTERNAL_FOLDER_ID),
        textIn(json, F.ENTRY_ID),
        Option(textIn(json, Api.Field.ASSET_ID)).filter(_.nonEmpty),
        entriesIn(json),
        isDeleted = textIn(json, F.DELETED) == "true",
        ofLibrary = textIn(json, F.OF_LIBRARY) == "true"
      )
      if sample().toPurgeNow(ask).isEmpty then throw NotFoundException(NO_SUCH_SAMPLE)
      // One more entry, this Purge now's, which comes first
      val shown = ask.entries + 1
      val again = sample(Some(ExternalHistorySample.Done.PurgedNow(ask))).page(shown)
      dialogFormValidationResponse(
        "<!doctype html>" + htmx.html.external_history_dialog(again, shown, opened = Some(ask.entryId), routes = historyRoutes))
    }

  /** The confirmation of a Restore of a deleted External folder of the sample */
  @requireLogin()
  @cask.get(Urls.StyleGuide.restoreDialog.path)
  def showRestoreSample(
      repoId: String,
      externalFolderId: String,
      entries: Int = ENTRIES_STEP,
      ofLibrary: String = ""): Response[String] =
    answering {
      val shown = sample().toRestore(externalFolderId).getOrElse(throw NotFoundException(NO_SUCH_SAMPLE))
      htmlResponse(htmx.html.restore_external_folder_dialog(shown, entries.max(ENTRIES_STEP), routes = historyRoutes))
    }

  /**
   * Restores nothing, and answers as the real one does: the confirmation again with why under its Restore, for the External
   * folder whose path another has, or the history with what came of it
   */
  @requireLogin()
  @cask.put(Urls.StyleGuide.restore.path)
  def htmxRestoreSample(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val id = textIn(json, F.EXTERNAL_FOLDER_ID)
      val entries = entriesIn(json)
      val answer = sample().restore(id).getOrElse(throw NotFoundException(NO_SUCH_SAMPLE)) match
        case Left(refused) =>
          htmx.html.restore_external_folder_dialog(sample().toRestore(id).get, entries, refused, historyRoutes)
        case Right(restored) =>
          // One more entry, this Restore's, which comes first
          val again = sample(Some(ExternalHistorySample.Done.Restored(id))).page(entries + 1)
          htmx.html.external_history_dialog(again, entries + 1, restored = Some(restored), routes = historyRoutes)
      dialogFormValidationResponse("<!doctype html>" + answer)
    }

  private def textIn(json: ujson.Obj, field: String): String = json.value.get(field).flatMap(_.strOpt).getOrElse("")

  private def entriesIn(json: ujson.Obj): Int = textIn(json, F.ENTRIES).toIntOption.getOrElse(ENTRIES_STEP).max(ENTRIES_STEP)

  initialize()
