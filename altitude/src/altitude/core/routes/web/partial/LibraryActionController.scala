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

/**
 * The New library dialog, and what an Admin sees and does where the Library's files cannot be reached. A creator who is not an
 * Admin reaches the new Library by a grant of every Permission (`RepositoryService.addRepository`).
 */
class LibraryActionController extends BaseController:
  /** For the notice of an Admin's open page. Nothing to swap in where the files can be reached by now. */
  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.Library.unreachableReason.path)
  def unreachableReason(repoId: String)(using request: Request): Response[String] =
    App.altitude.service.fileStores
      .stateOf(RequestContext.getRepository)
      .whyUnreachable
      .fold(noContentResponse)(why => htmlResponse(includes.html.unreachable_reason(why)))

  /** The confirmation of [[takeOverFiles]] */
  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.Library.takeOverFilesDialog.path)
  def showTakeOverFilesDialog(repoId: String)(using request: Request): Response[String] =
    htmlResponse(htmx.html.take_over_files_dialog(RequestContext.getRepository.name))

  /**
   * Has this server use the files of a Library on an Object store that another server uses, as after a Server restore, and opens
   * the Library. A failure of the Object store answers the confirmation again with why.
   */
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

  /**
   * The name is not scrubbed here: the Library name rule normalizes and checks it in `addRepository`, and a trim would hide the
   * control characters at its ends that the rule refuses. A created Library redirects to its Import page, or with Import off to
   * Browse.
   */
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
        taken = Some(Api.Field.Library.NAME -> C.Msg.Err.LIBRARY_NAME_TAKEN.format(name)),
        // A creator who is not an Admin already holds as many grants as an account may
        refusedAt = Some(Api.Field.Library.NAME)
      ) {
        val repositories = App.altitude.service.repository
        val storage = repositories.validStorage(fieldText(jsonIn, Api.Field.STORAGE), name)
        val repo = repositories.addRepository(
          name = name,
          storage = storage,
          creatorId = Some(account.persistedId),
          features = chosenFeatures(jsonIn))
        logger.info(s"Account [${account.persistedId}] created library [${repo.persistedId}] [${repo.name}] on [${storage.name}]")
        // The add has made the new Library the context's
        val page = if App.altitude.settings.library.has(Feature.Import) then Urls.Page.imports else Urls.Page.library
        cask.Response("", 200, Seq("Content-Type" -> "text/html", "HX-Redirect" -> page(repo.persistedId)))
      }
    }

  /** The Features chosen in the New library dialog, none where the body does not say that it showed them */
  private def chosenFeatures(json: ujson.Obj): Map[Feature, Boolean] =
    if fieldText(json, Api.Field.FLAGS_SHOWN).isEmpty then Map.empty
    else Feature.values.map(feature => feature -> (fieldText(json, feature.setting) == true.toString)).toMap

  initialize()
