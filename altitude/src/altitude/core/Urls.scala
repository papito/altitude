package altitude.core

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

import scala.util.matching.Regex

import altitude.core.models.Asset
import altitude.core.models.OriginalFile

object Urls:
  private val pathParam: Regex = ":[A-Za-z]+".r

  sealed abstract class Route(val path: String):
    protected def fill(values: String*): String =
      val remaining = values.iterator
      pathParam.replaceAllIn(path, _ => Regex.quoteReplacement(remaining.next()))

  final class Fixed(path: String) extends Route(path):
    def apply(): String = path

  final class InLibrary(path: String) extends Route(path):
    def apply(repoId: String = currentLibrary): String = fill(repoId)

  final class OfItem(path: String) extends Route(path):
    def apply(id: String): String = fill(currentLibrary, id)

  final class OfTwo(path: String) extends Route(path):
    def apply(first: String, second: String): String = fill(currentLibrary, first, second)

  private def currentLibrary: String = RequestContext.getRepository.persistedId

  def withQuery(url: String, params: (String, String)*): String = if params.isEmpty then url else s"$url?${query(params*)}"

  def query(params: (String, String)*): String =
    params.map((name, value) => s"$name=${URLEncoder.encode(value, StandardCharsets.UTF_8)}").mkString("&")

  object Page:
    val home: Fixed = Fixed("/")
    val setup: Fixed = Fixed("/setup")
    val library: InLibrary = InLibrary("/r/:repoId")
    val asset: OfItem = OfItem("/r/:repoId/asset/:assetId")
    val duplicates: InLibrary = InLibrary("/r/:repoId/duplicates")
    val imports: InLibrary = InLibrary("/pipeline/r/:repoId")
    val users: InLibrary = InLibrary("/users/r/:repoId")
    val defaults: InLibrary = InLibrary("/settings/defaults/r/:repoId")
    val libraryFeatures: InLibrary = InLibrary("/settings/features/r/:repoId")
    val libraryOverrides: InLibrary = InLibrary("/settings/library/r/:repoId")
    val libraries: InLibrary = InLibrary("/settings/libraries/r/:repoId")
    val backup: InLibrary = InLibrary("/settings/backup/r/:repoId")
    val statistics: InLibrary = InLibrary("/settings/statistics/r/:repoId")
    val libraryHistory: InLibrary = InLibrary("/settings/library-history/r/:repoId")
    val userHistory: InLibrary = InLibrary("/settings/user-history/r/:repoId")
    val preferences: InLibrary = InLibrary("/settings/preferences/r/:repoId")
    val customFields: InLibrary = InLibrary("/custom-fields/r/:repoId")
    val help: InLibrary = InLibrary("/help/r/:repoId")
    val helpPage: OfItem = OfItem("/help/r/:repoId/:page")
    val styleGuide: InLibrary = InLibrary("/style-guide/r/:repoId")
    val sqlDebug: InLibrary = InLibrary("/sql-debug/r/:repoId")

    def assetWithDetailPanel(id: String): String = withQuery(asset(id), "panel" -> "only")

    def results(params: (String, String)*): String = withQuery(library(), params*)

  object SqlDebug:
    val clear: InLibrary = InLibrary("/sql-debug/r/:repoId/clear")

  object Session:
    val login: Fixed = Fixed("/login")
    val logout: Fixed = Fixed("/logout")

    def loginFrom(page: String): String = withQuery(login(), "redirect" -> page)

  object Content:
    val item: OfTwo = OfTwo("/content/r/:repoId/:dataType/:itemId")

    def preview(asset: Asset): String = preview(asset.persistedId, asset.fileKey)

    def preview(assetId: String, fileKey: String): String = keyed(Const.DataStore.PREVIEW, assetId, fileKey)

    def previewSrcset(asset: Asset): String =
      val sizes = List(
        Const.DataStore.PREVIEW -> Const.AssetView.PREVIEW_BOX_PIXELS,
        Const.DataStore.LARGE_PREVIEW -> Const.AssetView.LARGE_PREVIEW_BOX_PIXELS)
      sizes.map((kind, width) => s"${keyed(kind, asset.persistedId, asset.fileKey)} ${width}w").mkString(", ")

    def original(file: OriginalFile): String = keyed(Const.DataStore.FILE, file.assetId, file.fileKey)

    def camera(file: OriginalFile): String = keyed(Const.DataStore.CAMERA, file.assetId, file.fileKey)

    def shown(file: OriginalFile): String = if file.assetType.isRaw then camera(file) else original(file)

    private def keyed(dataType: String, assetId: String, fileKey: String): String =
      withQuery(item(dataType, assetId), Option.when(fileKey.nonEmpty)("c" -> fileKey).toList*)

  object Account:
    val infoDialog: InLibrary = InLibrary("/htmx/account/r/:repoId/dialogs/info")
    val passwordDialog: Fixed = Fixed("/htmx/account/dialogs/password")
    val password: Fixed = Fixed("/htmx/account/password")
    val shortcuts: Fixed = Fixed("/htmx/account/shortcuts")
    val shortcutDialog: Fixed = Fixed("/htmx/account/dialogs/shortcut")
    val changeShortcut: Fixed = Fixed("/htmx/account/shortcuts/change")
    val resetShortcut: Fixed = Fixed("/htmx/account/shortcuts/reset")
    val resetShortcutsDialog: Fixed = Fixed("/htmx/account/dialogs/reset-shortcuts")

  object Album:
    val tab: InLibrary = InLibrary("/htmx/album/r/:repoId/tab")
    val options: InLibrary = InLibrary("/htmx/album/r/:repoId/options")
    val add: InLibrary = InLibrary("/htmx/album/r/:repoId/add")
    val rename: InLibrary = InLibrary("/htmx/album/r/:repoId/rename")
    val delete: InLibrary = InLibrary("/htmx/album/r/:repoId")
    val assets: InLibrary = InLibrary("/htmx/album/r/:repoId/assets")

  object AssetDetail:
    val modal: OfItem = OfItem("/htmx/asset/r/:repoId/modals/asset-detail/:assetId")

  object Backup:
    val save: InLibrary = InLibrary("/htmx/backup/r/:repoId")
    val start: InLibrary = InLibrary("/htmx/backup/r/:repoId/start")
    val status: InLibrary = InLibrary("/htmx/backup/r/:repoId/status")
    val list: InLibrary = InLibrary("/htmx/backup/r/:repoId/list")

  object Statistics:
    val breakdown: InLibrary = InLibrary("/htmx/statistics/r/:repoId/breakdown")

  object Batch:
    val move: InLibrary = InLibrary("/htmx/batch/r/:repoId/move")
    val recycle: InLibrary = InLibrary("/htmx/batch/r/:repoId/recycle")
    val restore: InLibrary = InLibrary("/htmx/batch/r/:repoId/restore")
    val purge: InLibrary = InLibrary("/htmx/batch/r/:repoId/purge")
    val shiftDate: InLibrary = InLibrary("/htmx/batch/r/:repoId/shift-date")
    val setDate: InLibrary = InLibrary("/htmx/batch/r/:repoId/set-date")
    val editFields: InLibrary = InLibrary("/htmx/batch/r/:repoId/edit-fields")
    val removeFromAlbum: InLibrary = InLibrary("/htmx/batch/r/:repoId/remove-from-album")
    val removeFromLocation: InLibrary = InLibrary("/htmx/batch/r/:repoId/remove-from-location")

  object CustomField:
    val tab: InLibrary = InLibrary("/htmx/custom-fields/r/:repoId/tab")
    val options: InLibrary = InLibrary("/htmx/custom-fields/r/:repoId/options")
    val valueOfAsset: OfItem = OfItem("/htmx/asset/r/:repoId/asset/:assetId/value")
    val valuesOfAsset: OfItem = OfItem("/htmx/asset/r/:repoId/asset/:assetId/values")

    val list: InLibrary = InLibrary("/htmx/custom-fields/r/:repoId/list")
    val addDialog: InLibrary = InLibrary("/htmx/custom-fields/r/:repoId/dialogs/add")
    val add: InLibrary = InLibrary("/htmx/custom-fields/r/:repoId/add")
    val editDialog: InLibrary = InLibrary("/htmx/custom-fields/r/:repoId/dialogs/edit")
    val valuesInUse: InLibrary = InLibrary("/htmx/custom-fields/r/:repoId/values")
    val edit: InLibrary = InLibrary("/htmx/custom-fields/r/:repoId/edit")
    val deleteDialog: InLibrary = InLibrary("/htmx/custom-fields/r/:repoId/dialogs/delete")
    val delete: InLibrary = InLibrary("/htmx/custom-fields/r/:repoId/field")

  object Duplicate:
    val sets: InLibrary = InLibrary("/htmx/duplicate/r/:repoId/sets")
    val notice: InLibrary = InLibrary("/htmx/duplicate/r/:repoId/notice")
    val acceptAllDialog: InLibrary = InLibrary("/htmx/duplicate/r/:repoId/dialogs/accept-all")
    val dismissAllDialog: InLibrary = InLibrary("/htmx/duplicate/r/:repoId/dialogs/dismiss-all")

  object Export:
    val dialog: InLibrary = InLibrary("/htmx/export/r/:repoId/dialog")

    val check: InLibrary = InLibrary("/htmx/export/r/:repoId/check")
    val archive: InLibrary = InLibrary("/export/r/:repoId/archive")

    val file: OfItem = OfItem("/export/r/:repoId/file/:assetId")

  object ExternalFolder:
    val addDialog: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/dialogs/add")
    val add: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/add")
    val editDialog: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/dialogs/edit")
    val edit: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/edit")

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

    val history: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/history")
    val historyFiles: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/history/files")
    val historyDialog: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/dialogs/history")

    val purgeNowDialog: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/dialogs/purge-now")
    val purgeNow: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/purge-now")

    val restoreDialog: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/dialogs/restore")
    val restore: InLibrary = InLibrary("/htmx/external-folders/r/:repoId/restore")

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

  object Version:
    val add: OfItem = OfItem("/api/version/r/:repoId/asset/:assetId")
    val edit: OfItem = OfItem("/api/version/r/:repoId/asset/:assetId/edit")
    val latest: OfItem = OfItem("/api/version/r/:repoId/asset/:assetId/latest")
    val comment: OfItem = OfItem("/api/version/r/:repoId/asset/:assetId/comment")

  object Library:
    val newDialog: InLibrary = InLibrary("/htmx/library/r/:repoId/dialogs/new")
    val create: InLibrary = InLibrary("/htmx/library/r/:repoId/new")
    val renameDialog: InLibrary = InLibrary("/htmx/library/r/:repoId/dialogs/rename")
    val rename: InLibrary = InLibrary("/htmx/library/r/:repoId/rename")
    val deleteDialog: InLibrary = InLibrary("/htmx/library/r/:repoId/dialogs/delete")
    val delete: InLibrary = InLibrary("/htmx/library/r/:repoId/delete")
    val unreachableReason: InLibrary = InLibrary("/htmx/library/r/:repoId/unreachable-reason")
    val takeOverFilesDialog: InLibrary = InLibrary("/htmx/library/r/:repoId/dialogs/take-over-files")
    val takeOverFiles: InLibrary = InLibrary("/htmx/library/r/:repoId/take-over-files")

  object LibraryHistory:
    val entries: InLibrary = InLibrary("/htmx/library-history/r/:repoId/entries")
    val ownEntries: InLibrary = InLibrary("/htmx/user-history/r/:repoId/entries")

  object Location:
    val tab: InLibrary = InLibrary("/htmx/location/r/:repoId/tab")
    val add: InLibrary = InLibrary("/htmx/location/r/:repoId/add")
    val addCategory: InLibrary = InLibrary("/htmx/location/r/:repoId/add-category")
    val rename: InLibrary = InLibrary("/htmx/location/r/:repoId/rename")
    val move: InLibrary = InLibrary("/htmx/location/r/:repoId/move")
    val delete: InLibrary = InLibrary("/htmx/location/r/:repoId")
    val assets: InLibrary = InLibrary("/htmx/location/r/:repoId/assets")

  object Migration:
    val start: Fixed = Fixed("/migration/start")
    val feed: Fixed = Fixed("/migration/feed")

  object Nav:
    val reload: InLibrary = InLibrary("/htmx/nav/r/:repoId")

  object Person:
    val tab: InLibrary = InLibrary("/htmx/people/r/:repoId/tab")
    val chooseCoverModal: InLibrary = InLibrary("/htmx/people/r/:repoId/modals/choose-person-cover-face")
    val renameDialog: InLibrary = InLibrary("/htmx/people/r/:repoId/dialogs/rename-person")
    val rename: OfItem = OfItem("/htmx/people/r/:repoId/p/:personId/rename")
    val cover: OfItem = OfItem("/htmx/people/r/:repoId/p/:personId/cover-image")
    val hide: OfItem = OfItem("/htmx/people/r/:repoId/p/:personId/hide")
    val show: OfItem = OfItem("/htmx/people/r/:repoId/p/:personId/show")
    val delete: OfItem = OfItem("/htmx/people/r/:repoId/p/:personId")

    val mergeSuggestions: OfItem = OfItem("/htmx/people/r/:repoId/p/:personId/merge-suggestions")

    val distinct: OfTwo = OfTwo("/htmx/people/r/:repoId/p/:personId/distinct/:otherId")

    val merge: OfTwo = OfTwo("/htmx/people/r/:repoId/src/:srcPersonId/dest/:destPersonId")

  object Progress:
    val feed: InLibrary = InLibrary("/progress/r/:repoId/feed")

  object Search:
    val strongMatches: InLibrary = InLibrary("/api/search/r/:repoId/strong-matches")
    val panel: InLibrary = InLibrary("/htmx/search/r/:repoId/panel")
    val folderOptions: InLibrary = InLibrary("/htmx/search/r/:repoId/options/folders")
    val peopleOptions: InLibrary = InLibrary("/htmx/search/r/:repoId/options/people")
    val locationOptions: InLibrary = InLibrary("/htmx/search/r/:repoId/options/locations")

  object Settings:
    val save: InLibrary = InLibrary("/htmx/settings/r/:repoId")
    val saveFeatures: InLibrary = InLibrary("/htmx/settings/r/:repoId/features")
    val saveOverrides: InLibrary = InLibrary("/htmx/settings/r/:repoId/library")

  object Setup:
    val submit: Fixed = Fixed("/htmx/setup")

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
