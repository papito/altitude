package altitude.core.routes.web

import cask.model.Response
import java.nio.file.Path
import org.slf4j.Logger

import altitude.core.App
import altitude.core.Environment
import altitude.core.Urls
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.rememberRepository
import altitude.core.routes.decorators.requireLogin
import altitude.core.util.StyleGuideScan

object StyleGuideController:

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
  import StyleGuideController.{ excludedFiles, scanRoots }

  // The working directory of a dev run is the repository root
  private val moduleDir = Path.of(Environment.ROOT_PATH, "altitude")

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

  initialize()
