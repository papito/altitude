package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response

import altitude.core.App
import altitude.core.Urls
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission

class TrashActionController extends BaseController:
  @requireLogin()
  @requirePermission(Permission.Purge)
  @cask.delete(Urls.Trash.purge.path)
  def purgeRecycleBin(repoId: String)(using request: Request): Response[String] =
    logger.debug("Purging the recycle bin")

    App.altitude.service.purge.purgeRecycleBin()

    htmlResponse(htmx.html.trashbin_purged())

  initialize()
