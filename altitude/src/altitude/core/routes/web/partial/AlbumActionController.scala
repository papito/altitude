package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response
import org.slf4j.Logger
import play.twirl.api.Html

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.DataScrubber
import altitude.core.DuplicateException
import altitude.core.NotFoundException
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.Validators.ApiRequestValidator
import altitude.core.models.Album
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.BatchOpForm
import altitude.core.routes.BatchOpForm.WholeSearch
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission
import altitude.core.util.BatchOp

/** The Albums tab shell and the album dialogs. The list itself is rendered client-side from `AlbumController.getAlbumList`. */
class AlbumActionController(using logger: Logger) extends BaseController:
  private val prefix = "htmx/album"

  private val nameScrubber = DataScrubber(trim = List(Api.Field.Album.NAME))

  private def nameValidator(required: List[String], uuid: List[String] = List()) = ApiRequestValidator(
    required = required,
    maxLengths = Map(Api.Field.Album.NAME -> Api.Constraints.MAX_ALBUM_NAME_LENGTH),
    minLengths = Map(Api.Field.Album.NAME -> Api.Constraints.MIN_ALBUM_NAME_LENGTH),
    uuid = uuid
  )

  @requireLogin()
  @cask.get(Urls.Album.tab.path)
  def showAlbumsTab(repoId: String)(using request: Request): Response[String] =
    val payload = "<!doctype html>" + htmx.html.albums()
    cask.Response(payload, 200, Seq(("Content-Type", "text/html")))

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/add-album")
  def showAddAlbumDialog(repoId: String)(using request: Request): Response[String] =
    val payload = "<!doctype html>" + htmx.html.add_album_dialog()
    cask.Response(payload, 200, Seq(("Content-Type", "text/html")))

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/rename-album")
  def showRenameAlbumDialog(repoId: String, id: String)(using request: Request): Response[String] =
    answering {
      val album: Album = App.altitude.service.album.getById(id)
      htmlResponse(
        htmx.html.rename_album_dialog(
          title = C.UI.RENAME_ALBUM_DIALOG_TITLE,
          existingName = Some(album.name),
          id = id
        ))
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/delete-album")
  def showDeleteAlbumDialog(repoId: String, id: String)(using request: Request): Response[String] =
    answering {
      val album: Album = App.altitude.service.album.getById(id)
      htmlResponse(htmx.html.delete_album_dialog(title = C.UI.DELETE_ALBUM_DIALOG_TITLE, album = album))
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.post(Urls.Album.add.path)
  def htmxAddAlbum(repoId: String)(using request: Request): Response[String] =
    val jsonIn: ujson.Obj = nameScrubber.scrub(unscrubbedJson.get)

    def responseWithValidationErrors(errors: Map[String, String]): Response[String] =
      val payload = "<!doctype html>" + htmx.html.add_album_dialog(fieldErrors = errors, formJson = jsonIn)
      dialogFormValidationResponse(payload)

    try nameValidator(required = List(Api.Field.Album.NAME)).validate(jsonIn)
    catch
      case validationException: ValidationException =>
        return responseWithValidationErrors(validationException.errors.toMap)

    try App.altitude.service.album.add(jsonIn(Api.Field.Album.NAME).str)
    catch
      // The name rule applied to the normalized name (`Validators.validName`)
      case ex: ValidationException => return responseWithValidationErrors(ex.errors.toMap)
      case ex: DuplicateException =>
        return responseWithValidationErrors(Map(Api.Field.Album.NAME -> ex.message.getOrElse("Album already exists")))

    cask.Response("", 200, Seq(("Content-Type", "text/html")))

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Album.rename.path)
  def htmxRenameAlbum(repoId: String)(using request: Request): Response[String] =
    val jsonIn: ujson.Obj = nameScrubber.scrub(unscrubbedJson.get)

    def responseWithValidationErrors(errors: Map[String, String], albumId: String): Response[String] =
      val payload = "<!doctype html>" + htmx.html.rename_album_dialog(
        title = C.UI.RENAME_ALBUM_DIALOG_TITLE,
        fieldErrors = errors,
        formJson = jsonIn,
        id = albumId
      )
      dialogFormValidationResponse(payload)

    try nameValidator(required = List(Api.Field.Album.NAME, Api.Field.ID), uuid = List(Api.Field.ID)).validate(jsonIn)
    catch
      case validationException: ValidationException =>
        return responseWithValidationErrors(validationException.errors.toMap, albumId = jsonIn(Api.Field.ID).str)

    val newName = jsonIn(Api.Field.Album.NAME).str
    val albumId = jsonIn(Api.Field.ID).str

    answering {
      try
        App.altitude.service.album.rename(albumId = albumId, newName = newName)
        cask.Response(newName, 200, Seq(("Content-Type", "text/html")))
      catch
        // The name rule applied to the normalized name (`Validators.validName`)
        case ex: ValidationException => responseWithValidationErrors(ex.errors.toMap, albumId = albumId)
        case ex: DuplicateException =>
          responseWithValidationErrors(
            Map(Api.Field.Album.NAME -> ex.message.getOrElse("Album already exists")),
            albumId = albumId)
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/dialogs/add-to-album")
  def showAddToAlbumDialog(repoId: String)(using request: Request): Response[String] =
    val payload =
      "<!doctype html>" + htmx.html.add_to_album_dialog(C.UI.ADD_TO_ALBUM_DIALOG_TITLE, App.altitude.service.album.getAll)
    cask.Response(payload, 200, Seq(("Content-Type", "text/html")))

  /**
   * Adds the picked assets, or everything a search matches but its Exclusions (`BatchOpForm.namesPickedAssets`), to the chosen
   * album or, when none is chosen, to a new album by the submitted name, created in the same transaction. `added` counts only
   * assets that were not already members. A field error answers the form that was sent, one over a search with the search's count
   * as it is by then.
   */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Album.assets.path)
  def htmxAddAssets(repoId: String)(using request: Request): Response[String] =
    answering {
      val jsonIn: ujson.Obj = nameScrubber.scrub(unscrubbedJson.get)
      if BatchOpForm.namesPickedAssets(jsonIn, BatchOp.AddToAlbum) then addPicked(jsonIn)
      else addMatching(jsonIn, WholeSearchAdds.searchToAdd(jsonIn, BatchOp.AddToAlbum))
    }

  private def addPicked(json: ujson.Obj): Response[String] =
    val albums = App.altitude.service.album
    respondToAdd(
      errors =>
        htmx.html
          .add_to_album_dialog(C.UI.ADD_TO_ALBUM_DIALOG_TITLE, albums.getAll, fieldErrors = errors, formJson = json),
      Api.Field.Album.ALBUM_ID
    ) {
      val ids = selectionIds(json, C.Msg.Err.ASSET_SELECTION_REQUIRED)
      chosenAlbum(json, Api.Field.Album.ALBUM_ID) match
        case Some(album) => addedResponse(album, albums.addAssets(album.persistedId, ids), created = false)
        case None =>
          val (album, added) = albums.addAssetsToNewAlbum(newAlbumName(json), ids)
          addedResponse(album, added, created = true)
    }

  private def addMatching(json: ujson.Obj, search: WholeSearch): Response[String] =
    val albums = App.altitude.service.album
    val (query, description) = (search.query, search.scope.description)
    respondToAdd(errors => WholeSearchAdds.addToAlbumForm(search.counted(BatchOp.AddToAlbum), json, errors), Api.Field.TARGET_ID) {
      chosenAlbum(json, Api.Field.TARGET_ID) match
        case Some(album) => addedResponse(album, albums.addMatching(album.persistedId, query, description), created = false)
        case None =>
          val (album, added) = albums.addMatchingToNewAlbum(newAlbumName(json), query, description)
          addedResponse(album, added, created = true)
    }

  /** The album `field` names; none when it names none, which asks for a new one */
  private def chosenAlbum(json: ujson.Obj, field: String): Option[Album] =
    json.obj.get(field).flatMap(_.strOpt).filter(_.nonEmpty).map {
      id =>
        ApiRequestValidator(uuid = List(field)).validate(json)
        App.altitude.service.album.getById(id)
    }

  private def newAlbumName(json: ujson.Obj): String =
    nameValidator(required = List(Api.Field.Album.NAME)).validate(json)
    json(Api.Field.Album.NAME).str

  private def addedResponse(album: Album, added: Int, created: Boolean): Response[String] =
    dialogSuccessResponse(
      ujson.Obj(
        Api.Field.Album.ALBUM_ID -> album.persistedId,
        Api.Field.Album.NAME -> album.name,
        "added" -> added,
        "created" -> created))

  /**
   * An add's answer, or its form again with the field error. An unknown album, or another repository's, is an error of
   * `albumField` here rather than a 404.
   */
  private def respondToAdd(form: Map[String, String] => Html, albumField: String)(add: => Response[String]): Response[String] =
    def responseWithValidationErrors(errors: Map[String, String]): Response[String] =
      logger.debug(s"Add to album validation failed for ${errors.keys.mkString(", ")}")
      dialogFormValidationResponse("<!doctype html>" + form(errors))

    try add
    catch
      case ex: ValidationException => responseWithValidationErrors(ex.errors.toMap)
      case ex: DuplicateException =>
        responseWithValidationErrors(Map(Api.Field.Album.NAME -> ex.message.getOrElse("Album already exists")))
      case ex: NotFoundException => responseWithValidationErrors(Map(albumField -> ex.userMessage))

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.delete(Urls.Album.delete.path)
  def htmxDeleteAlbum(repoId: String, id: String)(using request: Request): Response[String] =
    answering {
      App.altitude.service.album.deleteById(id)
      cask.Response("", 200, Seq(("Content-Type", "text/html")))
    }

  initialize()
