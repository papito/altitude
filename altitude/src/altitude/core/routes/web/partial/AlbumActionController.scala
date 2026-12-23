package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.DataScrubber
import altitude.core.Urls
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
class AlbumActionController extends BaseController:
  private val prefix = "htmx/album"

  private val nameScrubber = DataScrubber(trim = List(Api.Field.Album.NAME))

  private val nameValidator = ApiRequestValidator(
    required = List(Api.Field.Album.NAME),
    maxLengths = Map(Api.Field.Album.NAME -> Api.Constraints.MAX_ALBUM_NAME_LENGTH),
    minLengths = Map(Api.Field.Album.NAME -> Api.Constraints.MIN_ALBUM_NAME_LENGTH)
  )

  /** The field at which a form shows a duplicate album name, and the message it shows when the refusal has none */
  private val albumNameTaken = Some(Api.Field.Album.NAME -> "Album already exists")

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
    answering {
      val jsonIn: ujson.Obj = nameScrubber.scrub(unscrubbedJson.get)
      submitting(errors => htmx.html.add_album_dialog(fieldErrors = errors, formJson = jsonIn), taken = albumNameTaken) {
        nameValidator.validate(jsonIn)
        App.altitude.service.album.add(jsonIn(Api.Field.Album.NAME).str)
        cask.Response("", 200, Seq(("Content-Type", "text/html")))
      }
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Album.rename.path)
  def htmxRenameAlbum(repoId: String)(using request: Request): Response[String] =
    answering {
      val jsonIn: ujson.Obj = nameScrubber.scrub(unscrubbedJson.get)
      val albumId = uuidOf(jsonIn, Api.Field.ID)
      submitting(
        errors =>
          htmx.html
            .rename_album_dialog(title = C.UI.RENAME_ALBUM_DIALOG_TITLE, fieldErrors = errors, formJson = jsonIn, id = albumId),
        taken = albumNameTaken
      ) {
        nameValidator.validate(jsonIn)
        val newName = jsonIn(Api.Field.Album.NAME).str
        App.altitude.service.album.rename(albumId = albumId, newName = newName)
        cask.Response(newName, 200, Seq(("Content-Type", "text/html")))
      }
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
   * as it is by then. An unknown album, or another Library's, is an error at the album's field rather than a 404.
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
    submitting(
      errors =>
        htmx.html
          .add_to_album_dialog(C.UI.ADD_TO_ALBUM_DIALOG_TITLE, albums.getAll, fieldErrors = errors, formJson = json),
      taken = albumNameTaken,
      refusedAt = Some(Api.Field.Album.ALBUM_ID)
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
    submitting(
      errors => WholeSearchAdds.addToAlbumForm(search.counted(BatchOp.AddToAlbum), json, errors),
      taken = albumNameTaken,
      refusedAt = Some(Api.Field.TARGET_ID)
    ) {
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
    nameValidator.validate(json)
    json(Api.Field.Album.NAME).str

  private def addedResponse(album: Album, added: Int, created: Boolean): Response[String] =
    dialogSuccessResponse(
      ujson.Obj(
        Api.Field.Album.ALBUM_ID -> album.persistedId,
        Api.Field.Album.NAME -> album.name,
        "added" -> added,
        "created" -> created))

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.delete(Urls.Album.delete.path)
  def htmxDeleteAlbum(repoId: String, id: String)(using request: Request): Response[String] =
    answering {
      App.altitude.service.album.deleteById(id)
      cask.Response("", 200, Seq(("Content-Type", "text/html")))
    }

  initialize()
