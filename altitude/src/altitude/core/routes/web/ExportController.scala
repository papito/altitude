package altitude.core.routes.web

import cask.Request
import cask.model.Response
import java.time.LocalDate
import org.xnio.IoUtils

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.ObjectStoreException
import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.models.ExportedAsset
import altitude.core.models.Feature
import altitude.core.routes.ArchiveFormat
import altitude.core.routes.BaseController
import altitude.core.routes.BatchOpForm
import altitude.core.routes.ExportStreaming
import altitude.core.routes.RangeStreaming
import altitude.core.routes.decorators.formPost
import altitude.core.routes.decorators.refusedView
import altitude.core.routes.decorators.requireFeatures
import altitude.core.routes.decorators.requireLogin
import altitude.core.service.ExportService.EditedFile
import altitude.core.util.BatchOp
import altitude.core.util.ExportLayout
import altitude.core.util.ExportNames
import altitude.core.util.Util

object ExportController:
  private val MAX_FORM_BYTES: Long = 4 * 1024 * 1024

  private val DOWNLOAD_HEADERS = Seq("Cache-Control" -> "no-store", "X-Content-Type-Options" -> "nosniff")

  private case class Scoped(contents: List[ExportedAsset], name: String, date: Option[LocalDate]):
    def archiveName(format: ArchiveFormat): String = ExportNames.archiveName(name, date, format.apiValue)

    def refusal: Option[String] =
      Option.when(contents.forall(_.isUnreadable))(contents.size match
        case 0 => Const.Msg.Err.NOTHING_TO_EXPORT
        case 1 => Const.Msg.Err.EXPORT_UNREADABLE_ONE
        case _ => Const.Msg.Err.EXPORT_UNREADABLE)

class ExportController extends BaseController:
  import ExportController.*

  @requireLogin()
  @cask.post(Urls.Export.dialog.path)
  def dialog(repoId: String)(using request: Request): Response[String] =
    answering {
      val scope = unscrubbedJson.get
      val scoped = read(scope)
      logger.debug(s"Dialog of an export: ${scoped.contents.size} assets, ${scoped.contents.count(_.isUnreadable)} unreadable")
      htmlResponse(
        htmx.html.export_dialog(scoped.contents, scoped.refusal, scoped.archiveName, isOfFolder(scope), ujson.write(scope)))
    }

  @requireLogin()
  @cask.post(Urls.Export.check.path)
  def check(repoId: String)(using request: Request): Response[String] =
    answering {
      readExportable(fieldText(unscrubbedJson.get, Api.Field.Export.SCOPE))
      cask.Response("", 200, Seq(("Content-Type", "text/html")))
    }

  @requireLogin()
  @formPost(Urls.Export.archive.path, MAX_FORM_BYTES)
  def archive(repoId: String, scope: String, layout: String, format: String)(using request: Request): Response.Raw =
    answeringFile {
      val exportLayout = ExportLayout.fromApiValue(layout).getOrElse(throw ValidationException("Unknown layout"))
      val archiveFormat = ArchiveFormat.fromApiValue(format).getOrElse(throw ValidationException("Unknown archive format"))
      requireFeatures(Option.when(exportLayout == ExportLayout.Tree)(Feature.Folders))
      val scoped = readExportable(scope)

      val connection = request.exchange.getConnection
      val streaming =
        ExportStreaming(App.altitude, scoped.contents, exportLayout, archiveFormat, () => IoUtils.safeClose(connection))
      cask.Response(streaming, headers = dispositionOf(scoped.archiveName(archiveFormat)) +: DOWNLOAD_HEADERS)
    }

  @requireLogin()
  @cask.get(Urls.Export.file.path)
  def file(repoId: String, assetId: String)(using request: Request): Response.Raw =
    answeringFile {
      def notFound(why: String): NotFoundException =
        logger.debug(s"The file of asset [$assetId] is not exported: $why")
        NotFoundException.ofRow(NotFoundException.Row.Asset, s"Asset [$assetId] has no file to export")

      val asset = App.altitude.service.exports
        .contents(Set(BaseController.uuid(assetId)))
        .find(_.assetId == assetId)
        .getOrElse(throw notFound("the account sees none in the Library"))
      refuseUnreachable()
      def nameOf(newExtension: Option[String]): String = ExportNames(List(asset), ExportLayout.Files).pathOf(asset, newExtension)

      val response: Response.Raw =
        try
          App.altitude.service.exports.editedFile(assetId) match
            case EditedFile.Rendered(data, mimeType, newExtension) =>
              cask.Response(data, headers = Seq("Content-Type" -> mimeType, dispositionOf(nameOf(newExtension))))
            case _ =>
              val original = App.altitude.service.asset.requireOriginal(App.altitude.service.asset.getById(assetId))
              // With no `ETag` sent, a browser that resumes a download by range could join parts of two versions of the file
              RangeStreaming.respond(original, asset.assetType.mime, nameOf(None), rangeHeader = None, asAttachment = true)
        catch
          case failure: ObjectStoreException => throw failure
          case unreadable: (IllegalOperationException | StorageException) => throw notFound(Util.printable(unreadable))

      logger.debug(s"Exporting the file of asset [$assetId]")
      response.copy(headers = response.headers ++ DOWNLOAD_HEADERS)
    }

  private def dispositionOf(fileName: String): (String, String) =
    "Content-Disposition" -> RangeStreaming.contentDisposition(fileName, asAttachment = true)

  private def isOfFolder(scope: ujson.Obj): Boolean = fieldText(scope, Api.Field.Export.FROM_FOLDER) == true.toString

  private def readExportable(scope: String): Scoped =
    val scoped = read(jsonObject(scope))
    scoped.refusal.foreach(why => throw IllegalOperationException(why))
    scoped

  private def read(scope: ujson.Obj): Scoped =
    val exports = App.altitude.service.exports
    def ofLibrary(contents: List[ExportedAsset]) =
      Scoped(contents, RequestContext.getRepository.name, date = Some(LocalDate.now))

    val scoped =
      if BatchOpForm.namesPickedAssets(scope, BatchOp.Export) then ofLibrary(exports.contents(selectionIds(scope)))
      else
        val search = BatchOpForm.wholeSearch(scope, BatchOp.Export)
        if refusedView(search.scope.request.view, search.scope.request.triaged).isDefined then
          throw ForbiddenException(Const.Msg.Err.FORBIDDEN_GUEST)

        val folders = App.altitude.service.folder
        val folder = Option.when(isOfFolder(scope))(folders.getById(uuidOf(scope, Api.Field.Search.FOLDER_ID)))
        val contents = exports.contentsMatching(search.query, search.scope.description)
        folder
          .filterNot(folder => folders.isRootFolder(folder.persistedId))
          .fold(ofLibrary(contents))(folder => Scoped(contents, folder.name, date = None))
    refuseUnreachable()
    scoped

  private def refuseUnreachable(): Unit = App.altitude.service.fileStores.refuseUnreachable(RequestContext.getRepository)

  initialize()
