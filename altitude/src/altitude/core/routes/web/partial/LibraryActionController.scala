package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.FieldConst
import altitude.core.ObjectStoreException
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.models.Feature
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireLibraryCreator
import altitude.core.routes.decorators.requireLogin

class LibraryActionController extends BaseController:
  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.Library.unreachableReason.path)
  def unreachableReason(repoId: String)(using request: Request): Response[String] =
    App.altitude.service.fileStores
      .stateOf(RequestContext.getRepository)
      .whyUnreachable
      .fold(noContentResponse)(why => htmlResponse(includes.html.unreachable_reason(why)))

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.Library.takeOverFilesDialog.path)
  def showTakeOverFilesDialog(repoId: String)(using request: Request): Response[String] =
    htmlResponse(htmx.html.take_over_files_dialog(RequestContext.getRepository.name))

  @requireLogin()
  @requireAdmin()
  @cask.post(Urls.Library.takeOverFiles.path)
  def takeOverFiles(repoId: String)(using request: Request): Response[String] =
    val library = RequestContext.getRepository
    try
      App.altitude.service.fileStores.takeOver(library)
      logger.info(s"Account [${RequestContext.getAccount.persistedId}] had this server take over the files of Library [$repoId]")
      cask.Response("", 200, Seq("Content-Type" -> "text/html", "HX-Redirect" -> Urls.Page.library(repoId)))
    catch
      case failure: ObjectStoreException =>
        logger.warn(s"The files of Library [$repoId] were not taken over. ${failure.msg}")
        dialogFormValidationResponse(htmx.html.take_over_files_dialog(library.name, refused = Some(failure.reason)))

  @requireLogin()
  @requireLibraryCreator()
  @cask.get(Urls.Library.newDialog.path)
  def showNewLibraryDialog(repoId: String)(using request: Request): Response[String] =
    htmlResponse(htmx.html.new_library_dialog())

  @requireLogin()
  @requireLibraryCreator()
  @cask.post(Urls.Library.create.path)
  def htmxNewLibrary(repoId: String)(using request: Request): Response[String] =
    answering {
      val jsonIn: ujson.Obj = unscrubbedJson.get
      val name = fieldText(jsonIn, Api.Field.Library.NAME)
      val account = RequestContext.getAccount

      submitting(
        errors => htmx.html.new_library_dialog(fieldErrors = errors, formJson = jsonIn),
        fieldOf = Map(FieldConst.Repository.NAME -> Api.Field.Library.NAME),
        taken = Some(Api.Field.Library.NAME -> C.Msg.Err.LIBRARY_NAME_TAKEN.format(name))
      ) {
        val repositories = App.altitude.service.repository
        val storage = repositories.validStorage(fieldText(jsonIn, Api.Field.STORAGE), name)
        val repo = repositories.addRepository(
          name = name,
          storage = storage,
          creatorId = Some(account.persistedId),
          features = chosenFeatures(jsonIn))
        logger.info(s"Account [${account.persistedId}] created library [${repo.persistedId}] [${repo.name}] on [${storage.name}]")
        cask.Response("", 200, Seq("Content-Type" -> "text/html", "HX-Redirect" -> Urls.Page.imports(repo.persistedId)))
      }
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.Library.renameDialog.path)
  def showRenameDialog(repoId: String)(using request: Request): Response[String] =
    htmlResponse(htmx.html.rename_library_dialog(RequestContext.getRepository.name))

  @requireLogin()
  @requireAdmin()
  @cask.post(Urls.Library.rename.path)
  def htmxRenameLibrary(repoId: String)(using request: Request): Response[String] =
    answering {
      val name = fieldText(unscrubbedJson.get, Api.Field.Library.NAME)

      submitting(
        errors => htmx.html.rename_library_dialog(name, errors),
        fieldOf = Map(FieldConst.Repository.NAME -> Api.Field.Library.NAME),
        taken = Some(Api.Field.Library.NAME -> C.Msg.Err.LIBRARY_NAME_TAKEN.format(name))
      ) {
        App.altitude.service.repository.rename(name, RequestContext.getAccount.persistedId, BaseController.clientIpOf(request))
        librariesPage
      }
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.Library.deleteDialog.path)
  def showDeleteDialog(repoId: String)(using request: Request): Response[String] =
    htmlResponse(htmx.html.delete_library_dialog(RequestContext.getRepository, App.altitude.service.stats.getStats))

  @requireLogin()
  @requireAdmin()
  @cask.post(Urls.Library.delete.path)
  def htmxDeleteLibrary(repoId: String)(using request: Request): Response[String] =
    answering {
      val typed = fieldText(unscrubbedJson.get, Api.Field.Library.NAME)
      val service = App.altitude.service

      submitting(
        errors => htmx.html.delete_library_dialog(RequestContext.getRepository, service.stats.getStats, errors, typed),
        fieldOf = Map(FieldConst.Repository.NAME -> Api.Field.Library.NAME)
      ) {
        service.repository.delete(typed, RequestContext.getAccount.persistedId, BaseController.clientIpOf(request))
        librariesPage
      }
    }

  // Not the Library of the request, which is the one that the dialog changes
  private def librariesPage: Response[String] =
    val shown = App.altitude.service.repository.landingRepositoryOf(RequestContext.getAccount).get
    cask.Response("", 200, Seq("Content-Type" -> "text/html", "HX-Redirect" -> Urls.Page.libraries(shown.persistedId)))

  private def chosenFeatures(json: ujson.Obj): Map[Feature, Boolean] =
    if fieldText(json, Api.Field.FLAGS_SHOWN).isEmpty then Map.empty
    else Feature.values.map(feature => feature -> (fieldText(json, feature.setting) == true.toString)).toMap

  initialize()
