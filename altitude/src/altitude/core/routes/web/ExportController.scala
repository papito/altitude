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
  /** The most bytes of an archive's form: room for the IDs of some 100,000 picked assets, 39 bytes each as a form encodes them */
  private val MAX_FORM_BYTES: Long = 4 * 1024 * 1024

  private val DOWNLOAD_HEADERS = Seq("Cache-Control" -> "no-store", "X-Content-Type-Options" -> "nosniff")

  /** What an export's scope holds now, and what an archive of it is called: `name`, then `date` where it has one */
  private case class Scoped(contents: List[ExportedAsset], name: String, date: Option[LocalDate]):
    def archiveName(format: ArchiveFormat): String = ExportNames.archiveName(name, date, format.apiValue)

    /** Why nothing can be exported, if nothing can. Whether an original can be read is what the last scan knows. */
    def refusal: Option[String] =
      Option.when(contents.forall(_.isUnreadable))(contents.size match
        case 0 => Const.Msg.Err.NOTHING_TO_EXPORT
        case 1 => Const.Msg.Err.EXPORT_UNREADABLE_ONE
        case _ => Const.Msg.Err.EXPORT_UNREADABLE)

/**
 * The Export of picked assets, of a search or of a folder: its dialog, and the downloads that the dialog starts.
 *
 * It only reads, and whoever sees an asset may export it. So no route here takes a Permission, and a Guest exports what Browse
 * shows it.
 */
class ExportController extends BaseController:
  import ExportController.*

  /**
   * The dialog. The body says what to export, as [[archive]]'s form does again: picked assets (`Api.Field.ASSET_IDS`), or a
   * search and its Exclusions (`BatchOpForm.wholeSearch`). With `Api.Field.Export.FROM_FOLDER`, the search is of the folder it
   * names, opened from that folder's menu.
   */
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

  /**
   * Refuses the scope that [[archive]] would, and is an empty 200 otherwise. The dialog submits its form here first, since the
   * page cannot read why a download is refused.
   */
  @requireLogin()
  @cask.post(Urls.Export.check.path)
  def check(repoId: String)(using request: Request): Response[String] =
    answering {
      readExportable(fieldText(unscrubbedJson.get, Api.Field.Export.SCOPE))
      cask.Response("", 200, Seq(("Content-Type", "text/html")))
    }

  /**
   * The archive, as the dialog's form asks for it. The browser posts the form itself, as it has to receive the file, so what the
   * dialog's request said in JSON is the text of one field, `scope`.
   */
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

  /**
   * One asset's file, for the dialog's separate files: the edited photo, or the original. An asset that is in no export, as one
   * that the account may not see or that is in the Trash, is a 404, and so is one with no original to read. One that the Object
   * store does not give is a 503, as it is not gone.
   */
  @requireLogin()
  @cask.get(Urls.Export.file.path)
  def file(repoId: String, assetId: String)(using request: Request): Response.Raw =
    answeringFile {
      def notFound(why: String): NotFoundException =
        logger.debug(s"The file of asset [$assetId] is not exported: $why")
        NotFoundException.ofRow(NotFoundException.Row.Asset, s"Asset [$assetId] has no file to export")

      val asset = App.altitude.service.exports
        .contents(Set(BaseController.uuid(assetId)))
        .headOption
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
              // Whole, whatever range is asked for: with no validator, a resumed download could join the parts of two contents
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

  /** What a form's `scope` holds now, refused where nothing can be exported */
  private def readExportable(scope: String): Scoped =
    val scoped = read(jsonObject(scope))
    scoped.refusal.foreach(why => throw IllegalOperationException(why))
    scoped

  /**
   * What the scope holds now, for the account: a view that it does not see is refused, and so is a folder that is not there, and
   * then any scope while the Library is Unreachable
   */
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
