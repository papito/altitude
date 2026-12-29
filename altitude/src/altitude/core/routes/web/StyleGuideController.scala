package altitude.core.routes.web

import cask.model.Response
import java.nio.file.Path

import altitude.core.App
import altitude.core.Environment
import altitude.core.Look
import altitude.core.Urls
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.rememberRepository
import altitude.core.routes.decorators.requireLogin
import altitude.core.util.StyleGuideScan

object StyleGuideController:

  def scanRoots(moduleDir: Path): Seq[Path] =
    Seq("css", "js").map(moduleDir.resolve("static").resolve(_)) :+ moduleDir.resolve("views")

  val excludedFiles: Set[String] = Set(
    "font-awesome.min.css",
    "leaflet.css",
    "flatpickr.css",
    "style_guide.scala.html",
    "style_guide.css",
    "style-guide.js",
    "setup.css",
    "design-tweaks.js"
  ) ++ Look.values.map(look => s"${look.name}.css")

class StyleGuideController extends BaseController:
  import StyleGuideController.{ excludedFiles, scanRoots }

  private val moduleDir = Path.of(Environment.ROOT_PATH, "altitude")

  @requireLogin()
  @rememberRepository()
  @cask.get(Urls.Page.styleGuide.path)
  def styleGuide(repoId: String): Response[String] =
    val scan = StyleGuideScan.scan(scanRoots(moduleDir), excludedFiles)
    logger.debug(s"Style guide scanned ${scan.filesScanned} source files")

    // The page holds this JSON in a script element, which a `</script` in a scanned value would end
    val scanJson = ujson.write(scan.toJson).replace("</", "<\\/")
    val stats = App.altitude.service.stats.getStats
    htmlResponse(html.style_guide(stats = stats, scanJson = scanJson))

  @requireLogin()
  @cask.get("/style-guide/scan.json")
  def scanJson(): Response[String] =
    val scan = StyleGuideScan.scan(scanRoots(moduleDir), excludedFiles)
    logger.debug(s"Style guide scanned ${scan.filesScanned} source files for the design tweaks panel")
    cask.Response(ujson.write(scan.toJson), 200, Seq(("Content-Type", "application/json")))

  initialize()
