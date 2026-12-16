package altitude.core

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

import scala.util.matching.Regex

import altitude.core.models.Asset

/**
 * Every route the server links to, declared once: its controller's annotation takes the `path`
 * (`@cask.get(Urls.Album.tab.path)`), and a template, a redirect or a header calls it for the URL (`Urls.Album.tab()`). A URL is
 * a path from the root, with no host. A route that only the client modules call is declared by its annotation alone, until the
 * server links to it too.
 */
object Urls:
  private val pathParam: Regex = ":[A-Za-z]+".r

  /** A route by its path as cask takes it, `:name` standing for a parameter. The cases differ by the parameters a URL needs. */
  sealed abstract class Route(val path: String):
    /** The path with its parameters replaced by `values`, in order: IDs and names of the app's own, so none is encoded */
    protected def fill(values: String*): String =
      val remaining = values.iterator
      pathParam.replaceAllIn(path, _ => Regex.quoteReplacement(remaining.next()))

  final class Fixed(path: String) extends Route(path):
    def apply(): String = path

  /** A route of a Library, the request's own unless another is given */
  final class InLibrary(path: String) extends Route(path):
    def apply(repoId: String = currentLibrary): String = fill(repoId)

  /** A route of one thing in the request's Library */
  final class OfItem(path: String) extends Route(path):
    def apply(id: String): String = fill(currentLibrary, id)

  /** A route with two parameters of its own in the request's Library */
  final class OfTwo(path: String) extends Route(path):
    def apply(first: String, second: String): String = fill(currentLibrary, first, second)

  private def currentLibrary: String = RequestContext.getRepository.persistedId

  /** `url` with a query string of `params`, in their order, the values encoded */
  def withQuery(url: String, params: (String, String)*): String =
    if params.isEmpty then url
    else params.map((name, value) => s"$name=${URLEncoder.encode(value, StandardCharsets.UTF_8)}").mkString(s"$url?", "&", "")

  object Page:
    val home: Fixed = Fixed("/")
    val setup: Fixed = Fixed("/setup")
    val library: InLibrary = InLibrary("/r/:repoId")
    val asset: OfItem = OfItem("/r/:repoId/asset/:assetId")
    val imports: InLibrary = InLibrary("/pipeline/r/:repoId")
    val users: InLibrary = InLibrary("/users/r/:repoId")
    val settings: InLibrary = InLibrary("/settings/r/:repoId")
    val styleGuide: InLibrary = InLibrary("/style-guide/r/:repoId")

    /** The results of a search in the request's Library, by the search's parameters (`Api.Field.Search`) in their order */
    def results(params: (String, String)*): String = withQuery(library(), params*)

  object Session:
    val login: Fixed = Fixed("/login")
    val logout: Fixed = Fixed("/logout")

    /** The login, which comes back to `page` (its path and query) */
    def loginFrom(page: String): String = withQuery(login(), "redirect" -> page)

  object Content:
    /** Stored content by its data type (`Const.DataStore`) and ID: a Preview, a file or a Face's crop, unsigned */
    val item: OfTwo = OfTwo("/content/r/:repoId/:dataType/:itemId")

    /**
     * An asset's Preview: the edited one (`?v=<editRev>`, which a new render changes) for an edited asset, the original's
     * otherwise. That of an External asset, whose file may be rewritten, carries its content's key (`?c=`, `Asset.contentKey`).
     * Curation uses the original's ([[item]]): it judges captures, not edits, and shows no External asset.
     */
    def preview(asset: Asset): String =
      if asset.editRev > 0 then withQuery(item(Const.DataStore.PREVIEW, asset.persistedId), "v" -> asset.editRev.toString)
      else keyed(Const.DataStore.PREVIEW, asset)

    /** An asset's original, an External asset's with its content's key: a page that shows it again then asks for what it is now */
    def original(asset: Asset): String = keyed(Const.DataStore.FILE, asset)

    private def keyed(dataType: String, asset: Asset): String =
      withQuery(item(dataType, asset.persistedId), asset.contentKey.map("c" -> _).toList*)

  object Account:
    val infoDialog: InLibrary = InLibrary("/htmx/account/r/:repoId/dialogs/info")
    val passwordDialog: Fixed = Fixed("/htmx/account/dialogs/password")
    val password: Fixed = Fixed("/htmx/account/password")

  object Album:
    val tab: InLibrary = InLibrary("/htmx/album/r/:repoId/tab")
    val add: InLibrary = InLibrary("/htmx/album/r/:repoId/add")
    val rename: InLibrary = InLibrary("/htmx/album/r/:repoId/rename")
    val delete: InLibrary = InLibrary("/htmx/album/r/:repoId")
    val assets: InLibrary = InLibrary("/htmx/album/r/:repoId/assets")

  object AssetDetail:
    val modal: OfItem = OfItem("/htmx/asset/r/:repoId/modals/asset-detail/:assetId")

  object Batch:
    val move: InLibrary = InLibrary("/htmx/batch/r/:repoId/move")
    val recycle: InLibrary = InLibrary("/htmx/batch/r/:repoId/recycle")
    val restore: InLibrary = InLibrary("/htmx/batch/r/:repoId/restore")
    val purge: InLibrary = InLibrary("/htmx/batch/r/:repoId/purge")
    val removeFromAlbum: InLibrary = InLibrary("/htmx/batch/r/:repoId/remove-from-album")
    val removeFromLocation: InLibrary = InLibrary("/htmx/batch/r/:repoId/remove-from-location")

  /** Every one an Admin's */
  object ExternalFolder:
    val addDialog: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/dialogs/add")
    val add: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/add")
    val editDialog: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/dialogs/edit")
    val edit: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/edit")

    /** What it is, how its last scan went and what can be done with it */
    val dialog: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/dialogs/external-folder")
    val scan: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/scan")
    val pause: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/pause")
    val resume: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/resume")
    val retry: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/retry")
    val removeGoneDialog: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/dialogs/remove-gone")
    val removeGone: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/remove-gone")
    val acceptChangesDialog: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/dialogs/accept-changes")
    val acceptChanges: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/accept-changes")
    val deleteDialog: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/dialogs/delete")
    val delete: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/external-folder")

    /**
     * Its External folder history, or the whole Library's, its newest entries first; a page of the files of an entry; and the
     * Library's in a dialog of its own
     */
    val history: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/history")
    val historyFiles: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/history/files")
    val historyDialog: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/dialogs/history")

    /**
     * Purge now of what an entry of its history keeps recoverable, of one file's Recoverable asset of it, or of a deleted
     * External folder
     */
    val purgeNowDialog: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/dialogs/purge-now")
    val purgeNow: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/purge-now")

    /** Restore of a deleted External folder, from the Library's history */
    val restoreDialog: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/dialogs/restore")
    val restore: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/restore")

    /**
     * The routes that the templates of the External folder history ask, for more of it and for its confirmations and their
     * submits: these, or in the style guide its samples' ([[StyleGuide.historyRoutes]]), which store nothing
     */
    case class HistoryRoutes(
        history: InLibrary,
        historyFiles: InLibrary,
        purgeNowDialog: InLibrary,
        purgeNow: InLibrary,
        restoreDialog: InLibrary,
        restore: InLibrary)

    val historyRoutes: HistoryRoutes = HistoryRoutes(history, historyFiles, purgeNowDialog, purgeNow, restoreDialog, restore)

  object Folder:
    val tab: InLibrary = InLibrary("/htmx/folder/r/:repoId/tab")
    val add: InLibrary = InLibrary("/htmx/folder/r/:repoId/add")
    val rename: InLibrary = InLibrary("/htmx/folder/r/:repoId/rename")
    val delete: InLibrary = InLibrary("/htmx/folder/r/:repoId")

  object Import:
    val uploads: InLibrary = InLibrary("/import/r/:repoId/imports")
    val status: InLibrary = InLibrary("/import/r/:repoId/status")
    val history: InLibrary = InLibrary("/htmx/import/r/:repoId/history")
    val files: OfItem = OfItem("/htmx/import/r/:repoId/imports/:importId/files")

  object Library:
    val newDialog: InLibrary = InLibrary("/htmx/library/r/:repoId/dialogs/new")
    val create: InLibrary = InLibrary("/htmx/library/r/:repoId/new")

  object Location:
    val tab: InLibrary = InLibrary("/htmx/location/r/:repoId/tab")
    val add: InLibrary = InLibrary("/htmx/location/r/:repoId/add")
    val addCategory: InLibrary = InLibrary("/htmx/location/r/:repoId/add-category")
    val rename: InLibrary = InLibrary("/htmx/location/r/:repoId/rename")
    val move: InLibrary = InLibrary("/htmx/location/r/:repoId/move")
    val delete: InLibrary = InLibrary("/htmx/location/r/:repoId")
    val assets: InLibrary = InLibrary("/htmx/location/r/:repoId/assets")

  object Nav:
    val reload: InLibrary = InLibrary("/htmx/nav/r/:repoId")

  object Person:
    val tab: InLibrary = InLibrary("/htmx/people/r/:repoId/tab")
    val chooseCoverModal: InLibrary = InLibrary("/htmx/people/r/:repoId/modals/choose-person-cover-face")
    val renameDialog: InLibrary = InLibrary("/htmx/people/r/:repoId/dialogs/rename-person")
    val rename: OfItem = OfItem("/htmx/people/r/:repoId/p/:personId/rename")
    val name: OfItem = OfItem("/htmx/people/r/:repoId/p/:personId/name")
    val editName: OfItem = OfItem("/htmx/people/r/:repoId/p/:personId/name/edit")
    val cover: OfItem = OfItem("/htmx/people/r/:repoId/p/:personId/cover-image")
    val hide: OfItem = OfItem("/htmx/people/r/:repoId/p/:personId/hide")
    val show: OfItem = OfItem("/htmx/people/r/:repoId/p/:personId/show")
    val delete: OfItem = OfItem("/htmx/people/r/:repoId/p/:personId")

    /** Merges the first Person into the second */
    val merge: OfTwo = OfTwo("/htmx/people/r/:repoId/src/:srcPersonId/dest/:destPersonId")

  object Search:
    val panel: InLibrary = InLibrary("/htmx/search/r/:repoId/panel")
    val folderOptions: InLibrary = InLibrary("/htmx/search/r/:repoId/options/folders")
    val peopleOptions: InLibrary = InLibrary("/htmx/search/r/:repoId/options/people")
    val locationOptions: InLibrary = InLibrary("/htmx/search/r/:repoId/options/locations")

  object Settings:
    val save: InLibrary = InLibrary("/htmx/settings/r/:repoId")

  object Setup:
    val submit: Fixed = Fixed("/htmx/setup")

  object StyleGuide:
    val sample: InLibrary = InLibrary("/htmx/style-guide/r/:repoId/sample")
    val newLibraryDialog: InLibrary = InLibrary("/htmx/style-guide/r/:repoId/dialogs/new-library")
    val newLibrary: InLibrary = InLibrary("/htmx/style-guide/r/:repoId/new-library")

    /**
     * The sample of an External folder history, of a Library that has none: its dialog, more of its entries, the files of an
     * entry, and the confirmations of Purge now and of a Restore with their submits, which store nothing
     */
    val externalHistoryDialog: InLibrary = InLibrary("/htmx/style-guide/r/:repoId/dialogs/external-history")
    val externalHistory: InLibrary = InLibrary("/htmx/style-guide/r/:repoId/external-history")
    val externalHistoryFiles: InLibrary = InLibrary("/htmx/style-guide/r/:repoId/external-history/files")
    val purgeNowDialog: InLibrary = InLibrary("/htmx/style-guide/r/:repoId/dialogs/purge-now")
    val purgeNow: InLibrary = InLibrary("/htmx/style-guide/r/:repoId/purge-now")
    val restoreDialog: InLibrary = InLibrary("/htmx/style-guide/r/:repoId/dialogs/restore")
    val restore: InLibrary = InLibrary("/htmx/style-guide/r/:repoId/restore")

    val historyRoutes: ExternalFolder.HistoryRoutes =
      ExternalFolder.HistoryRoutes(externalHistory, externalHistoryFiles, purgeNowDialog, purgeNow, restoreDialog, restore)

  object Trash:
    val purge: InLibrary = InLibrary("/htmx/trash/r/:repoId/purge")

  object Triage:
    val summary: InLibrary = InLibrary("/htmx/triage/r/:repoId/summary")
    val sort: InLibrary = InLibrary("/htmx/triage/r/:repoId/sort")

  object User:
    val accounts: InLibrary = InLibrary("/htmx/users/r/:repoId/accounts")
    val addDialog: InLibrary = InLibrary("/htmx/users/r/:repoId/dialogs/add")
    val add: InLibrary = InLibrary("/htmx/users/r/:repoId/add")
    val editDialog: InLibrary = InLibrary("/htmx/users/r/:repoId/dialogs/edit")
    val edit: InLibrary = InLibrary("/htmx/users/r/:repoId/edit")
    val passwordDialog: InLibrary = InLibrary("/htmx/users/r/:repoId/dialogs/set-password")
    val password: InLibrary = InLibrary("/htmx/users/r/:repoId/password")
    val deactivate: InLibrary = InLibrary("/htmx/users/r/:repoId/deactivate")
    val reactivate: InLibrary = InLibrary("/htmx/users/r/:repoId/reactivate")
    val deleteDialog: InLibrary = InLibrary("/htmx/users/r/:repoId/dialogs/delete")
    val delete: InLibrary = InLibrary("/htmx/users/r/:repoId/account")

  object WatchFolder:
    val list: InLibrary = InLibrary("/htmx/watch-folders/r/:repoId/list")
    val addDialog: InLibrary = InLibrary("/htmx/watch-folders/r/:repoId/dialogs/add")
    val add: InLibrary = InLibrary("/htmx/watch-folders/r/:repoId/add")
    val editDialog: InLibrary = InLibrary("/htmx/watch-folders/r/:repoId/dialogs/edit")
    val edit: InLibrary = InLibrary("/htmx/watch-folders/r/:repoId/edit")
    val deletionNotice: InLibrary = InLibrary("/htmx/watch-folders/r/:repoId/deletion-notice")
    val pause: InLibrary = InLibrary("/htmx/watch-folders/r/:repoId/pause")
    val resume: InLibrary = InLibrary("/htmx/watch-folders/r/:repoId/resume")
    val scan: InLibrary = InLibrary("/htmx/watch-folders/r/:repoId/scan")
    val retry: InLibrary = InLibrary("/htmx/watch-folders/r/:repoId/retry")
    val removeDialog: InLibrary = InLibrary("/htmx/watch-folders/r/:repoId/dialogs/remove")
    val remove: InLibrary = InLibrary("/htmx/watch-folders/r/:repoId/watch-folder")
