package altitude.core.routes.web.partial

import cask.Request
import cask.Response

import altitude.core.App
import altitude.core.Const
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.models.ImportOutcome
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

class ImportHistoryController extends BaseController:
  private val sizes = Const.ImportHistory

  @requireLogin()
  @requirePermission(Permission.Import)
  @cask.get(Urls.Import.history.path)
  def history(repoId: String, shown: Int = sizes.IMPORTS_STEP)(using request: Request): Response[String] =
    val within = shown.max(sizes.IMPORTS_STEP).min(sizes.MAX_IMPORTS)
    htmlResponse(htmx.html.import_history(App.altitude.service.imports.history(within), within))

  @requireLogin()
  @requirePermission(Permission.Import)
  @cask.get(Urls.Import.files.path)
  def files(repoId: String, importId: String, outcome: String = "", shown: Int = sizes.FILES_STEP)(using
      request: Request): Response[String] =
    answering {
      val filter = Option(outcome).filter(_.nonEmpty).map {
        named =>
          ImportOutcome.values.find(_.dbValue == named).getOrElse(throw ValidationException(s"[$named] is no outcome of a file"))
      }
      val within = shown.max(sizes.FILES_STEP).min(sizes.MAX_FILES)
      logger.debug(s"Files of Import [$importId]: the first $within${filter.fold("")(of => s" ${of.dbValue}")}")
      htmlResponse(htmx.html.import_files(App.altitude.service.imports.filesShown(importId, filter, within), within))
    }

  initialize()
