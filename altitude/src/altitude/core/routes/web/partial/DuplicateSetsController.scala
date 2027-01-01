package altitude.core.routes.web.partial

import cask.model.Response
import java.time.LocalDateTime
import java.time.format.DateTimeParseException
import play.twirl.api.Html

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.models.Feature
import altitude.core.models.NearDuplicateCopy
import altitude.core.models.NearDuplicateSet
import altitude.core.routes.BaseController
import altitude.core.routes.BaseController.uuid
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission
import altitude.core.service.NearDuplicateService
import altitude.core.util.BatchOp

object DuplicateSetsController:
  private val F = Api.Field.Duplicate

  def list(after: Option[NearDuplicateSet.Position] = None, limit: Int = NearDuplicateService.SETS_PAGE): Html =
    val service = App.altitude.service
    val page = service.nearDuplicate.sets(after, limit)
    val sorted = page.sets.flatMap(_.copies).filterNot(_.isTriaged)
    val folderPaths =
      if App.altitude.settings.library.has(Feature.Folders) then service.folder.pathsOf(sorted.flatMap(_.folderId).toSet)
      else Map.empty
    htmx.html.duplicate_sets(page, folderPaths)

  def urlAfter(position: NearDuplicateSet.Position): String =
    Urls.withQuery(Urls.Duplicate.sets(), F.AFTER -> s"${position.importedAt},${position.assetId}")

  def previewSizeOf(copy: NearDuplicateCopy, largest: NearDuplicateCopy): (Int, Int) =
    val longest = copy.width.max(copy.height)
    val share =
      math.sqrt(longest.toDouble / largest.width.max(largest.height)).max(Const.NearDuplicate.LEAST_PREVIEW_SHARE).min(1)
    def drawn(side: Int): Int = (side * share * Const.NearDuplicate.PREVIEW_BOX_PIXELS / longest).round.toInt.max(1)
    (drawn(copy.width), drawn(copy.height))

  private def positionIn(text: String): NearDuplicateSet.Position =
    text.split(",", 2) match
      case Array(at, assetId) =>
        try NearDuplicateSet.Position(LocalDateTime.parse(at), uuid(assetId))
        catch case _: DateTimeParseException => throw ValidationException(s"${F.AFTER} must start with a time")
      case _ => throw ValidationException(s"${F.AFTER} must be a time and an ID with a comma between them")

class DuplicateSetsController extends BaseController:
  import DuplicateSetsController.*

  @requireLogin()
  @requirePermission(BatchOp.Recycle.anyOf*)
  @cask.get(Urls.Duplicate.sets.path)
  def sets(repoId: String, after: Option[String] = None, shown: Int = 1): Response[String] =
    answering {
      if shown < 1 then throw ValidationException(s"${Api.Field.Duplicate.SHOWN} must be 1 or more")
      htmlResponse(list(after.map(positionIn), limit = shown.max(NearDuplicateService.SETS_PAGE)))
    }

  @requireLogin()
  @requirePermission(BatchOp.Recycle.anyOf*)
  @cask.get(Urls.Duplicate.notice.path)
  def notice(repoId: String): Response[String] =
    htmlResponse(htmx.html.duplicates_notice(App.altitude.service.nearDuplicate.count))

  @requireLogin()
  @requirePermission(BatchOp.Recycle.anyOf*)
  @cask.get(Urls.Duplicate.acceptAllDialog.path)
  def acceptAllDialog(repoId: String): Response[String] =
    answering {
      htmlResponse(htmx.html.accept_all_duplicates_dialog(App.altitude.service.nearDuplicate.allSets.map(_.keepingSuggested)))
    }

  @requireLogin()
  @requirePermission(BatchOp.Recycle.anyOf*)
  @cask.get(Urls.Duplicate.dismissAllDialog.path)
  def dismissAllDialog(repoId: String): Response[String] =
    answering {
      htmlResponse(htmx.html.dismiss_all_duplicates_dialog(App.altitude.service.nearDuplicate.allSets))
    }

  initialize()
