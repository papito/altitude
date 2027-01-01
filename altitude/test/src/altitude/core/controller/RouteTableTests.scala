package altitude.core.controller

import altitude.test.TestContext
import java.net.HttpCookie
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.annotation.tailrec
import scala.jdk.CollectionConverters.*
import scala.meta.*
import scala.util.matching.Regex

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.MigrationApp
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.models.AccountType
import altitude.core.models.CustomFieldType
import altitude.core.models.EditRecipe
import altitude.core.models.ImportSource
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Person
import altitude.core.models.Repository
import altitude.core.models.User
import altitude.core.models.WatchFolder
import altitude.core.routes.ArchiveFormat
import altitude.core.routes.decorators.requireAccountCreator
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireLibraryCreator
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireLoginOrSignature
import altitude.core.routes.decorators.requireMember
import altitude.core.routes.decorators.requirePermission
import altitude.core.util.BatchOp
import altitude.core.util.ExportLayout
import altitude.core.util.Sha256

/**
 * One table over every route of `App.allRoutes` and `MigrationApp.allRoutes`: who may call it, and how it answers another
 * repository's IDs. A new route fails the first test until it has a row, with its ID parameters probed and the access its
 * decorators declare.
 */
@DoNotDiscover class RouteTableTests extends ControllerTestCore {

  /**
   * Who may call a route. `Login` is any account with access to the path's Library (`requireLogin`), `Holder` the holder of any
   * one of `anyOf` there (`requirePermission`), and the others but `Public` mirror their decorators. The `InRoute` cases are
   * routes that make the same check themselves, with the reason.
   */
  private enum Access:
    case Public(reason: String)
    case Login
    case LoginInRoute(reason: String)
    case Member
    case MemberInRoute(reason: String)
    case Holder(anyOf: Set[Permission])
    case HolderInRoute(anyOf: Set[Permission], reason: String)
    case AccountCreator
    case LibraryCreator
    case Admin

    /**
     * Whether such an account may call. It holds no grant elsewhere, so a create Permission held in any Library is one held in
     * this one.
     */
    def allows(accountType: AccountType, permissions: Permissions, canCreateLibraries: Boolean): Boolean = this match {
      case Public(_) | Login | LoginInRoute(_) => true
      case Member | MemberInRoute(_) => accountType != AccountType.Guest
      case Holder(anyOf) => accountType == AccountType.Admin || anyOf.exists(permissions.has)
      case HolderInRoute(anyOf, _) => accountType == AccountType.Admin || anyOf.exists(permissions.has)
      case AccountCreator =>
        accountType == AccountType.Admin || Access.creates.exists(permissions.has)
      case LibraryCreator => accountType == AccountType.Admin || canCreateLibraries
      case Admin => accountType == AccountType.Admin
    }

    /** What the route's decorators declare of this: nothing for a public route or one that makes the check itself */
    def declared: Option[Access] = this match {
      case Public(_) | LoginInRoute(_) | MemberInRoute(_) | HolderInRoute(_, _) => None
      case access => Some(access)
    }

  private object Access:
    // The Permissions any one of which, in any Library, opens the Users page (`requireAccountCreator`)
    val creates: Set[Permission] = Set(Permission.CreateUsers, Permission.CreateGuests)

  /** What a route takes: no entity ID, parameters that name no row of a repository (with the reason), or probed entity IDs */
  private enum Ids:
    case NoEntity
    case NotEntity(params: Set[String], reason: String)
    case Probed(probes: Fixtures => List[Probe])

  /**
   * A request to a route with IDs of the other repository, and the status it expects. `path` fills the path parameters other than
   * `:repoId`. A status other than 404 says why in `why`. The body goes as JSON, or as what `sentAs` makes of it.
   */
  private case class Probe(
      status: Int,
      path: Map[String, String] = Map.empty,
      query: Map[String, String] = Map.empty,
      body: Option[ujson.Value] = None,
      json: Boolean = false,
      why: String = "",
      sentAs: ujson.Value => requests.RequestBlob = body => body) {
    def sent: String = (path.values ++ query.values ++ body.map(ujson.write(_))).mkString(" ")
  }

  /**
   * A route: its method, path, IDs and who may call it. `ignored` names the ID fields its code names through `Api.Field` but does
   * not act on, each with why. `onlyReads` says why a route whose method is another than GET changes nothing.
   */
  private case class Row(
      method: String,
      path: String,
      ids: Ids,
      access: Access = Access.Login,
      ignored: Map[String, String] = Map.empty,
      onlyReads: Option[String] = None) {
    def key: (String, String) = (method, path)

    def ignoring(fields: (String, String)*): Row = copy(ignored = ignored ++ fields)

    def onlyReading(why: String): Row = copy(onlyReads = Some(why))

    /** The route needs any one of the Permissions in the Library */
    def needs(anyOf: Permission*): Row = copy(access = Access.Holder(anyOf.toSet))

    def forMembers: Row = copy(access = Access.Member)

    def forLibraryCreators: Row = copy(access = Access.LibraryCreator)

    def forAccountCreators: Row = copy(access = Access.AccountCreator)

    def forAdmins: Row = copy(access = Access.Admin)
  }

  /**
   * The user's repository (`mine`) and their other repository (`theirs`) and the IDs a probe sends: the `my*` IDs are the first
   * repository's, the rest the other's. Every name in the other repository carries `MARK`, which no answer may show.
   */
  private case class Fixtures(
      mine: Repository,
      theirs: Repository,
      myAsset: String,
      myRootFolder: String,
      myFolder: String,
      myAlbum: String,
      myLocation: String,
      myPerson: String,
      myFace: String,
      myCustomField: String,
      asset: String,
      assetFileName: String,
      frames: List[String],
      recycled: String,
      folder: String,
      album: String,
      location: String,
      category: String,
      person: String,
      face: String,
      sequence: String,
      anImport: String,
      watchFolder: String,
      externalFolder: String,
      customField: String) {

    /** The other repository's IDs, which an answer may show only when the request sent them */
    def theirIds: List[String] =
      List(
        asset,
        recycled,
        folder,
        album,
        location,
        category,
        person,
        face,
        sequence,
        anImport,
        watchFolder,
        externalFolder,
        customField,
        theirs.rootFolderId) ++
        frames

    /** The same requests with every ID of the other repository replaced by one that does not exist */
    def unknown: Fixtures = {
      def random = UUID.randomUUID.toString
      copy(
        asset = random,
        frames = frames.map(_ => random),
        recycled = random,
        folder = random,
        album = random,
        location = random,
        category = random,
        person = random,
        face = random,
        sequence = random,
        anImport = random,
        watchFolder = random,
        externalFolder = random,
        customField = random
      )
    }
  }

  /**
   * What every name in the other repository carries, and no answer may show. A word no page, script or message holds: the check
   * is a plain substring match on the whole answer, so a common word such as "theirs" would fail it with nothing leaked.
   */
  private val MARK = "Quxtheirs"

  private val LIBRARY_PATH = "/r/:repoId"

  private val GET = "GET"
  private val POST = "POST"
  private val PUT = "PUT"
  private val DELETE = "DELETE"
  // A WebSocket's handshake, which cask routes as a method of its own
  private val WEBSOCKET = "WEBSOCKET"

  private def json(fields: (String, ujson.Value)*): Option[ujson.Value] = Some(ujson.Obj.from(fields))
  private def ids(values: String*): ujson.Value = ujson.Arr.from(values.map(ujson.Str(_)))

  private def none(method: String, path: String, access: Access = Access.Login): Row = Row(method, path, Ids.NoEntity, access)
  private def probed(method: String, path: String)(probes: Fixtures => List[Probe]): Row = Row(method, path, Ids.Probed(probes))

  private val publicRoute = Access.Public

  // An Admin's route refuses the probes' User before it reads an ID. An Admin naming another Library's Watch folder is
  // WatchFolderControllerTests', and one naming its External folder ExternalFolderControllerTests'
  private val ADMIN_ROUTE = "an Admin's route, which refuses the probes' User before it reads an ID"

  /** A probe of a route that only an Admin calls, which answers the probes' User a 403 whatever IDs it is sent */
  private def adminOnly(query: Map[String, String] = Map.empty, body: Option[ujson.Value] = None): Probe =
    Probe(403, query = query, body = body, why = ADMIN_ROUTE)

  /** The other repository's Watch folder, as a request's parameter or body field names it */
  private def watchFolderOf(fx: Fixtures): Map[String, String] = Map(Api.Field.WatchFolder.WATCH_FOLDER_ID -> fx.watchFolder)

  private def watchFolderBody(fx: Fixtures): Option[ujson.Value] = json(Api.Field.WatchFolder.WATCH_FOLDER_ID -> fx.watchFolder)

  private def externalFolderOf(fx: Fixtures): Map[String, String] =
    Map(Api.Field.ExternalFolder.EXTERNAL_FOLDER_ID -> fx.externalFolder)

  /** The other repository's External folder as the one whose History dialog a request comes from */
  private def historyOf(fx: Fixtures): Map[String, String] =
    Map(Api.Field.ExternalFolder.HISTORY_FOLDER_ID -> fx.externalFolder)

  private def externalFolderBody(fx: Fixtures): Option[ujson.Value] =
    json(Api.Field.ExternalFolder.EXTERNAL_FOLDER_ID -> fx.externalFolder)

  // An entry of an External folder's history, and the file a page of its files starts after, which no fixture has: an Admin's
  // route refuses the probes' User before it reads them, so nonexistent IDs suffice
  private val ENTRY = Api.Field.ExternalFolder.ENTRY_ID
  private val AFTER_PATH = Api.Field.ExternalFolder.AFTER_PATH
  private val AFTER = Api.Field.ExternalFolder.AFTER_ID
  private val HISTORY_ENTRY = Api.Field.LibraryHistory.ENTRY_ID
  private def randomId: String = UUID.randomUUID.toString

  // The filters that name a row, and the search a Batch op's probe starts from, by the names a request gives them
  private val FOLDER = Api.Field.Search.FOLDER_ID
  private val ALBUM = Api.Field.Search.ALBUM_ID
  private val LOCATION = Api.Field.Search.LOCATION_ID
  private val ofBrowse = Map(Api.Field.Search.VIEW -> Const.Search.View.DEFAULT)
  private val ofTriage = Map(Api.Field.Search.VIEW -> Const.Search.View.TRIAGE)
  private val ofTrash = Map(Api.Field.Search.VIEW -> Const.Search.View.TRASHBIN)

  private def albumOf(fx: Fixtures): (String, String) = ALBUM -> fx.myAlbum
  private def locationOf(fx: Fixtures): (String, String) = LOCATION -> fx.myLocation

  /** A dialog's fields, each a text, as its form sends them */
  private def text(fields: Map[String, String]): Option[ujson.Value] = json(fields.view.mapValues(ujson.Str(_)).toSeq*)

  /**
   * The probes of a route of an op on a whole search, whose body is `named` with one filter at a time naming a row of the other
   * repository, then with Exclusions of its assets, then with one of its assets picked beside the search. `target` is the filter
   * that names the row the op acts with, for a route that reads it: an unknown one is a 404, where any other filter matches
   * nothing. With no target the Exclusions' search is of the first repository's folder, which holds no asset, so that the op
   * changes none.
   */
  private def wholeSearchProbes(fx: Fixtures, named: Map[String, String], target: Option[String] = None): List[Probe] = {
    val filters = List(FOLDER -> fx.folder, Api.Field.Search.PERSON_ID -> fx.person, ALBUM -> fx.album, LOCATION -> fx.location)
    filters.map {
      (name, id) =>
        val body = text(named + (name -> id))
        if (target.contains(name)) Probe(404, body = body)
        else Probe(200, body = body, why = "a scope the repository does not hold matches nothing, so the op takes no asset")
    } ++ List(
      Probe(
        200,
        body = text(
          (if (target.isEmpty) Map(FOLDER -> fx.myFolder) else Map.empty) ++ named +
            (Api.Field.EXCEPT_IDS -> fx.frames.mkString(","))),
        why = "an Exclusion the repository does not hold names nothing its search matches"
      ),
      Probe(
        400,
        body = text(named + (FOLDER -> fx.myFolder) + (Api.Field.ASSET_IDS -> fx.asset)),
        why = "picked assets beside a search are refused, whatever they are, before any is read"
      )
    )
  }

  /**
   * The probe of a route that answers of the picked assets in the Trash alone (a purge's, and the dialog of a restore) with one
   * of the other repository's recycled assets picked and no search, beside an asset of the first repository that is not in the
   * Trash
   */
  private def pickedInTrashProbe(fx: Fixtures, named: Map[String, String] = Map.empty): Probe =
    Probe(
      200,
      body = text(named + (Api.Field.ASSET_IDS -> s"${fx.recycled},${fx.myAsset}")),
      why = "picked assets that are not in the repository's Trash are left out of a purge, and of the dialog of one or a restore"
    )

  private def targetBesidePickedProbe(fx: Fixtures, more: (String, String)*): Probe =
    Probe(
      400,
      body = text(Map(Api.Field.ASSET_IDS -> fx.recycled, Api.Field.TARGET_ID -> fx.folder) ++ more),
      why = "a target belongs to an op on a search, so beside picked assets it is refused before any asset is read"
    )

  /** The probes of a route that reads what to export, `nothing` being its status where that holds no asset */
  private def exportProbes(fx: Fixtures, nothing: Int): List[Probe] =
    wholeSearchProbes(fx, ofBrowse).map(probe => if (probe.status == 200) probe.copy(status = nothing) else probe) ++ List(
      Probe(
        nothing,
        body = text(Map(Api.Field.ASSET_IDS -> s"${fx.asset},${fx.recycled}")),
        why = "picked assets that are not the repository's are left out of an export, as when they are gone"
      ),
      targetBesidePickedProbe(fx),
      Probe(404, body = text(ofBrowse ++ Map(FOLDER -> fx.folder, Api.Field.Export.FROM_FOLDER -> "true")))
    )

  private val SCRUBBED_CATEGORY = "the Location dialogs' shared scrubber trims it, and the route reads no category"

  private val PRESET_ID = Api.Field.CustomField.PRESET_ID

  // Account management reaches every account, and gives Libraries of the whole instance
  private val ACCOUNT = "an account, which belongs to no Library: an Admin reaches every one by its ID"
  private val ACCOUNT_FORM =
    "an account (an Admin's edit) and the Libraries it is given, any of the instance's, which the service holds to the creator's " +
      "ceiling, refusing an unknown Library as one above it"

  /** Every route of the app, each answering another repository's IDs as it would an unknown ID */
  private val table: List[Row] = List(
    // Public: what runs before or without a login
    none(GET, "/api/health", publicRoute("the health check of a load balancer or a container")),
    none(GET, "/login", publicRoute("the login page")),
    none(POST, "/login", publicRoute("the login")),
    none(POST, "/logout", publicRoute("ending a session needs no valid one")),
    none(POST, "/api/logout", publicRoute("ending a session needs no valid one")),
    none(GET, "/setup", publicRoute("setup runs before any account exists")),
    none(POST, "/htmx/setup", publicRoute("setup runs before any account exists, and refuses once the instance is set up")),
    none(
      POST,
      "/migration/start",
      publicRoute("no session exists during a Migration, so the route checks an Admin's password itself")),
    none(
      WEBSOCKET,
      "/migration/feed",
      publicRoute("anyone may see the migration page, whose feed names no account, Library or reason for a failure")),
    none(GET, "/static/", publicRoute("the app's own scripts, styles and fonts")),
    none(GET, "/assets/:name", publicRoute("the app's stylesheet bundle")),
    // Pages
    none(GET, "/", Access.LoginInRoute("sends a request with no login to the login page, and one with a login to its Library")),
    probed(GET, "/r/:repoId") {
      fx =>
        List(
          Probe(
            200,
            query = Map("personId" -> fx.person, "folderId" -> fx.folder),
            why = "reads neither ID: the client seeds its search from them"))
    },
    probed(GET, "/r/:repoId/asset/:assetId")(fx => List(Probe(404, path = Map("assetId" -> fx.asset)))),
    none(GET, "/r/:repoId/duplicates").needs(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll),
    none(GET, "/pipeline/r/:repoId").needs(Permission.Import),
    none(GET, "/settings/defaults/r/:repoId").forAdmins,
    none(GET, "/settings/features/r/:repoId").forAdmins,
    none(GET, "/settings/library/r/:repoId").forAdmins,
    none(GET, "/settings/libraries/r/:repoId").forAdmins,
    none(GET, "/settings/backup/r/:repoId").forAdmins,
    none(GET, "/settings/statistics/r/:repoId").forMembers,
    none(GET, "/settings/preferences/r/:repoId"),
    none(GET, "/settings/library-history/r/:repoId").forAdmins,
    none(GET, "/settings/user-history/r/:repoId").forMembers,
    none(GET, "/help/r/:repoId"),
    none(GET, "/help/r/:repoId/:page"),
    probed(POST, "/import/r/:repoId/imports") {
      fx => List(Probe(404, body = json(Api.Field.Import.DEST_FOLDER_ID -> fx.folder), json = true))
    }.needs(Permission.Import).ignoring(Api.Field.ID -> "the ID of the Import it opened, written into its answer"),
    probed(POST, "/import/r/:repoId/imports/:importId/files") {
      fx => List(Probe(404, path = Map("importId" -> fx.anImport), query = Map("relPath" -> "photo.jpg"), json = true))
    }.needs(Permission.Import).ignoring(Api.Field.ID -> "the ID of the Import file, written into its answer"),
    probed(POST, "/import/r/:repoId/imports/:importId/failures") {
      fx =>
        List(
          Probe(404, path = Map("importId" -> fx.anImport), body = json(Api.Field.Import.REL_PATH -> "photo.jpg"), json = true))
    }.needs(Permission.Import).ignoring(Api.Field.ID -> "the ID of the Import file, written into its answer"),
    probed(POST, "/import/r/:repoId/imports/:importId/close") {
      fx => List(Probe(404, path = Map("importId" -> fx.anImport), json = true))
    }.needs(Permission.Import),
    none(
      WEBSOCKET,
      "/import/r/:repoId/status",
      Access.HolderInRoute(Set(Permission.Import), "a WebSocket handshake, which no decorator wraps, checks the login and Import")
    ),
    none(
      WEBSOCKET,
      "/progress/r/:repoId/feed",
      Access.MemberInRoute("a WebSocket handshake, which no decorator wraps, checks the login and refuses a Guest")
    ),
    none(GET, "/htmx/import/r/:repoId/history").needs(Permission.Import),
    probed(GET, "/htmx/import/r/:repoId/imports/:importId/files")(fx => List(Probe(404, path = Map("importId" -> fx.anImport))))
      .needs(Permission.Import),
    // Watch folders: the cards are a holder of Import's, everything else an Admin's
    none(GET, "/htmx/watch-folders/r/:repoId/list").needs(Permission.Import),
    none(GET, "/htmx/watch-folders/r/:repoId/dialogs/add").forAdmins,
    probed(GET, "/htmx/watch-folders/r/:repoId/dialogs/edit")(fx => List(adminOnly(query = watchFolderOf(fx)))).forAdmins,
    probed(POST, "/htmx/watch-folders/r/:repoId/add") {
      fx => List(adminOnly(body = json(Api.Field.WatchFolder.DEST_FOLDER_ID -> fx.folder)))
    }.forAdmins
      .ignoring(Api.Field.WatchFolder.WATCH_FOLDER_ID -> "read with the form the edit shares, and not acted on by an add"),
    probed(PUT, "/htmx/watch-folders/r/:repoId/edit") {
      fx =>
        List(
          adminOnly(body =
            json(Api.Field.WatchFolder.WATCH_FOLDER_ID -> fx.watchFolder, Api.Field.WatchFolder.DEST_FOLDER_ID -> fx.folder)))
    }.forAdmins,
    probed(GET, "/htmx/watch-folders/r/:repoId/deletion-notice")(fx => List(adminOnly(query = watchFolderOf(fx)))).forAdmins,
    probed(PUT, "/htmx/watch-folders/r/:repoId/pause")(fx => List(adminOnly(body = watchFolderBody(fx)))).forAdmins,
    probed(PUT, "/htmx/watch-folders/r/:repoId/resume")(fx => List(adminOnly(body = watchFolderBody(fx)))).forAdmins,
    probed(PUT, "/htmx/watch-folders/r/:repoId/scan")(fx => List(adminOnly(body = watchFolderBody(fx)))).forAdmins,
    probed(PUT, "/htmx/watch-folders/r/:repoId/retry")(fx => List(adminOnly(body = watchFolderBody(fx)))).forAdmins,
    probed(GET, "/htmx/watch-folders/r/:repoId/dialogs/remove")(fx => List(adminOnly(query = watchFolderOf(fx)))).forAdmins,
    probed(DELETE, "/htmx/watch-folders/r/:repoId/watch-folder")(fx => List(adminOnly(query = watchFolderOf(fx)))).forAdmins,
    // External folders: every one an Admin's
    none(GET, "/htmx/external-folders/r/:repoId/dialogs/add").forAdmins,
    none(POST, "/htmx/external-folders/r/:repoId/add").forAdmins,
    probed(GET, "/htmx/external-folders/r/:repoId/dialogs/edit")(fx => List(adminOnly(query = externalFolderOf(fx)))).forAdmins,
    probed(PUT, "/htmx/external-folders/r/:repoId/edit")(fx => List(adminOnly(body = externalFolderBody(fx)))).forAdmins,
    probed(GET, "/htmx/external-folders/r/:repoId/dialogs/external-folder")(
      fx => List(adminOnly(query = externalFolderOf(fx)))).forAdmins,
    probed(PUT, "/htmx/external-folders/r/:repoId/scan")(fx => List(adminOnly(body = externalFolderBody(fx)))).forAdmins,
    probed(PUT, "/htmx/external-folders/r/:repoId/pause")(fx => List(adminOnly(body = externalFolderBody(fx)))).forAdmins,
    probed(PUT, "/htmx/external-folders/r/:repoId/resume")(fx => List(adminOnly(body = externalFolderBody(fx)))).forAdmins,
    probed(PUT, "/htmx/external-folders/r/:repoId/retry")(fx => List(adminOnly(body = externalFolderBody(fx)))).forAdmins,
    probed(GET, "/htmx/external-folders/r/:repoId/dialogs/remove-gone")(
      fx => List(adminOnly(query = externalFolderOf(fx)))).forAdmins,
    probed(PUT, "/htmx/external-folders/r/:repoId/remove-gone")(fx => List(adminOnly(body = externalFolderBody(fx)))).forAdmins,
    probed(GET, "/htmx/external-folders/r/:repoId/dialogs/accept-changes")(
      fx => List(adminOnly(query = externalFolderOf(fx)))).forAdmins,
    probed(PUT, "/htmx/external-folders/r/:repoId/accept-changes")(
      fx => List(adminOnly(body = externalFolderBody(fx)))).forAdmins,
    probed(GET, "/htmx/external-folders/r/:repoId/dialogs/delete")(fx => List(adminOnly(query = externalFolderOf(fx)))).forAdmins,
    probed(DELETE, "/htmx/external-folders/r/:repoId/external-folder")(
      fx => List(adminOnly(query = externalFolderOf(fx)))).forAdmins,
    probed(GET, "/htmx/external-folders/r/:repoId/history")(
      fx =>
        List(
          adminOnly(query = historyOf(fx) ++ Map(
            Api.Field.ExternalFolder.KIND -> "deleted",
            Api.Field.ExternalFolder.BEFORE_AT -> "2024-06-01T10:15:30.123456",
            Api.Field.ExternalFolder.BEFORE_ID -> randomId
          )))).forAdmins,
    probed(GET, "/htmx/external-folders/r/:repoId/history/files")(
      _ => List(adminOnly(query = Map(ENTRY -> randomId, AFTER_PATH -> "a.png", AFTER -> randomId)))).forAdmins,
    probed(GET, "/htmx/external-folders/r/:repoId/dialogs/purge-now")(
      fx =>
        List(
          adminOnly(query =
            externalFolderOf(fx) ++ historyOf(fx) ++ Map(ENTRY -> randomId, Api.Field.ASSET_ID -> fx.asset)))).forAdmins,
    probed(PUT, "/htmx/external-folders/r/:repoId/purge-now")(
      fx =>
        List(
          adminOnly(body = json(
            Api.Field.ExternalFolder.EXTERNAL_FOLDER_ID -> fx.externalFolder,
            ENTRY -> randomId,
            Api.Field.ASSET_ID -> fx.asset,
            Api.Field.ExternalFolder.SHOWN -> "what was shown",
            Api.Field.ExternalFolder.HISTORY_FOLDER_ID -> fx.externalFolder
          )))).forAdmins,
    // Opened from an External folder's ⋯ menu, at an entry, and from the root folder's menu, which names none
    probed(GET, "/htmx/external-folders/r/:repoId/dialogs/history")(
      fx => List(adminOnly(query = externalFolderOf(fx) + (ENTRY -> randomId)), adminOnly())).forAdmins,
    probed(GET, "/htmx/external-folders/r/:repoId/dialogs/restore")(
      fx => List(adminOnly(query = externalFolderOf(fx) ++ historyOf(fx) + (ENTRY -> randomId)))).forAdmins,
    probed(PUT, "/htmx/external-folders/r/:repoId/restore")(
      fx =>
        List(
          adminOnly(body = json(
            Api.Field.ExternalFolder.EXTERNAL_FOLDER_ID -> fx.externalFolder,
            ENTRY -> randomId,
            Api.Field.ExternalFolder.HISTORY_FOLDER_ID -> fx.externalFolder)))).forAdmins,
    probed(GET, "/content/r/:repoId/:dataType/:itemId") {
      fx =>
        List(
          Probe(404, path = Map("dataType" -> Const.DataStore.PREVIEW, "itemId" -> fx.asset)),
          Probe(404, path = Map("dataType" -> Const.DataStore.FILE, "itemId" -> fx.asset)),
          Probe(404, path = Map("dataType" -> Const.DataStore.FACE, "itemId" -> fx.face))
        )
    },
    // Assets
    probed(PUT, "/api/asset/r/:repoId/move") {
      fx =>
        List(
          Probe(404, body = json(Api.Field.FOLDER_ID -> fx.folder, Api.Field.ASSET_IDS -> ids(fx.myAsset))),
          Probe(
            200,
            body = json(Api.Field.FOLDER_ID -> fx.myFolder, Api.Field.ASSET_IDS -> ids(fx.asset)),
            why = "assets that are not the repository's are left out, as when they are gone"
          )
        )
    }.needs(Permission.Organize),
    probed(PUT, "/api/asset/r/:repoId/sort") {
      fx =>
        List(
          Probe(
            200,
            body = json(Api.Field.ASSET_IDS -> ids(fx.frames*)),
            why = "sorting leaves out assets that are not the repository's"))
    }.needs(Permission.Organize),
    probed(PUT, "/api/asset/r/:repoId/date-taken/:assetId") {
      fx =>
        List(
          Probe(
            404,
            path = Map("assetId" -> fx.asset),
            body = json(Api.Field.TAKEN_DATE -> "2024-07-04", Api.Field.TAKEN_TIME -> "")))
    }.needs(Permission.EditMetadata),
    probed(POST, "/api/stack/r/:repoId")(fx => List(Probe(404, body = json(Api.Field.ASSET_IDS -> ids(fx.myAsset, fx.asset)))))
      .needs(Permission.Organize, Permission.CurateOwn, Permission.CurateAll),
    probed(DELETE, "/api/stack/r/:repoId") {
      fx =>
        List(
          Probe(
            200,
            body = json(Api.Field.ASSET_IDS -> ids(fx.asset)),
            why = "assets that are not the repository's are left out, and the count says none is shown again"))
    }.needs(Permission.Organize, Permission.CurateOwn, Permission.CurateAll),
    probed(PUT, "/api/stack/r/:repoId/primary")(fx => List(Probe(404, body = json(Api.Field.ASSET_ID -> fx.asset))))
      .needs(Permission.Organize, Permission.CurateOwn, Permission.CurateAll),
    probed(DELETE, "/api/stack/r/:repoId/member")(fx => List(Probe(404, body = json(Api.Field.ASSET_ID -> fx.asset))))
      .needs(Permission.Organize, Permission.CurateOwn, Permission.CurateAll),
    probed(DELETE, "/api/asset/r/:repoId/move") {
      fx =>
        List(
          Probe(
            200,
            body = json(Api.Field.ASSET_IDS -> ids(fx.asset)),
            why = "recycling leaves out assets that are not the repository's"))
    }.needs(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll),
    probed(PUT, "/api/asset/r/:repoId/restore")(fx => List(Probe(404, body = json(Api.Field.ASSET_IDS -> ids(fx.recycled)))))
      .needs(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll),
    probed(DELETE, "/api/asset/r/:repoId/purge") {
      fx =>
        List(
          Probe(
            200,
            body = json(Api.Field.ASSET_IDS -> ids(fx.recycled)),
            why = "purging leaves out assets that are not the repository's"))
    }.needs(Permission.Purge),
    // Only the account that made a change or an Admin can undo it, and only in its Library (`UndoServiceTests`). The Permissions
    // depend on the change that the body names, so the route checks them itself (`UndoControllerTests`)
    none(POST, "/api/undo/r/:repoId").forMembers,
    probed(GET, "/htmx/asset/r/:repoId/modals/asset-detail/:assetId") {
      fx => List(Probe(404, path = Map("assetId" -> fx.asset)), Probe(404, path = Map("assetId" -> fx.asset), json = true))
    },
    probed(GET, "/htmx/asset/r/:repoId/detail-panel/:assetId")(fx => List(Probe(404, path = Map("assetId" -> fx.asset)))),
    probed(POST, "/htmx/asset/r/:repoId/date-rows") {
      fx =>
        List(
          Probe(
            200,
            body = json(Api.Field.ASSET_IDS -> ids(fx.asset, fx.recycled)),
            why = "assets that are not the repository's have no entry (AssetActionControllerTests)"))
    }.forMembers,
    // Versions
    probed(POST, "/api/version/r/:repoId/asset/:assetId") {
      fx => List(Probe(404, path = Map("assetId" -> fx.asset), query = Map("seenVersion" -> "1", "seenFileKey" -> "")))
    }.needs(Permission.EditImages),
    probed(POST, "/api/version/r/:repoId/asset/:assetId/edit") {
      fx =>
        List(
          Probe(
            404,
            path = Map("assetId" -> fx.asset),
            body = json(
              Api.Field.Version.SEEN_VERSION -> 1,
              Api.Field.Version.SEEN_FILE_KEY -> "",
              Api.Field.Edit.RECIPE -> EditRecipe.Identity.copy(contrast = 10).toJson)
          ))
    }.needs(Permission.EditImages),
    probed(PUT, "/api/version/r/:repoId/asset/:assetId/latest") {
      fx =>
        List(
          Probe(
            404,
            path = Map("assetId" -> fx.asset),
            body =
              json(Api.Field.Version.SEEN_VERSION -> 1, Api.Field.Version.SEEN_FILE_KEY -> "", Api.Field.Version.VERSION -> 1)
          ))
    }.needs(Permission.EditImages),
    probed(DELETE, "/api/version/r/:repoId/asset/:assetId/latest") {
      fx =>
        List(
          Probe(
            404,
            path = Map("assetId" -> fx.asset),
            body = json(Api.Field.Version.SEEN_VERSION -> 1, Api.Field.Version.SEEN_FILE_KEY -> "")))
    }.needs(Permission.EditImages),
    probed(PUT, "/api/version/r/:repoId/asset/:assetId/comment") {
      fx =>
        List(
          Probe(
            404,
            path = Map("assetId" -> fx.asset),
            body = json(Api.Field.Version.VERSION -> 1, Api.Field.Version.FILE_KEY -> "", Api.Field.Version.COMMENT -> "Brighter")
          ))
    }.needs(Permission.EditImages),
    probed(PUT, "/htmx/asset/r/:repoId/face/:faceId/person") {
      fx =>
        List(
          Probe(404, path = Map("faceId" -> fx.face), body = json(Api.Field.PERSON_ID -> fx.myPerson)),
          Probe(404, path = Map("faceId" -> fx.myFace), body = json(Api.Field.PERSON_ID -> fx.person))
        )
    }.needs(Permission.EditMetadata),
    probed(PUT, "/htmx/asset/r/:repoId/face/:faceId/person/name") {
      fx =>
        List(
          Probe(
            404,
            path = Map("faceId" -> fx.face),
            body = json(Api.Field.PERSON_ID -> fx.person, Api.Field.Person.NAME -> "Renamed")),
          Probe(
            404,
            path = Map("faceId" -> fx.myFace),
            body = json(Api.Field.PERSON_ID -> fx.person, Api.Field.Person.NAME -> "Renamed"))
        )
    }.needs(Permission.EditMetadata),
    probed(PUT, "/htmx/asset/r/:repoId/face/:faceId/person/merge") {
      fx =>
        List(
          Probe(
            404,
            path = Map("faceId" -> fx.face),
            body = json(Api.Field.PERSON_ID -> fx.person, Api.Field.Person.DEST_PERSON_ID -> fx.myPerson)),
          Probe(
            404,
            path = Map("faceId" -> fx.myFace),
            body = json(Api.Field.PERSON_ID -> fx.myPerson, Api.Field.Person.DEST_PERSON_ID -> fx.person))
        )
    }.needs(Permission.Organize),
    probed(DELETE, "/htmx/asset/r/:repoId/face/:faceId/person")(fx => List(Probe(404, path = Map("faceId" -> fx.face))))
      .needs(Permission.EditMetadata),
    // Folders
    none(GET, "/api/folder/r/:repoId/tree"),
    none(GET, "/htmx/folder/r/:repoId/tab"),
    probed(GET, "/htmx/folder/r/:repoId/dialogs/add-folder") {
      fx =>
        List(
          Probe(
            200,
            query = Map("parentId" -> fx.folder),
            why = "reads nothing: the empty form carries the parent for the add, which checks it"))
    }.needs(Permission.Organize),
    probed(GET, "/htmx/folder/r/:repoId/dialogs/rename-folder") {
      fx =>
        List(
          Probe(404, query = Map("id" -> fx.folder, "parentId" -> fx.myRootFolder)),
          Probe(
            200,
            query = Map("id" -> fx.myFolder, "parentId" -> fx.folder),
            why = "`parentId` is not read: the dialog is the folder's")
        )
    }.needs(Permission.Organize),
    probed(GET, "/htmx/folder/r/:repoId/dialogs/delete-folder") {
      fx =>
        List(
          Probe(404, query = Map("id" -> fx.folder, "parentId" -> fx.myRootFolder)),
          Probe(
            200,
            query = Map("id" -> fx.myFolder, "parentId" -> fx.folder),
            why = "`parentId` is not read: the dialog is the folder's")
        )
    }.needs(Permission.Organize),
    none(GET, "/htmx/folder/r/:repoId/dialogs/move-to-folder").needs(Permission.Organize),
    probed(POST, "/htmx/folder/r/:repoId/add") {
      fx =>
        List(
          Probe(
            200,
            body = json(Api.Field.Folder.NAME -> "Added", Api.Field.Folder.PARENT_ID -> fx.folder),
            why = "the dialog's form again, with the parent's field error, as for a name refused"
          ))
    }.needs(Permission.Organize),
    probed(PUT, "/htmx/folder/r/:repoId/rename") {
      fx => List(Probe(404, body = json(Api.Field.ID -> fx.folder, Api.Field.Folder.NAME -> "Renamed")))
    }.needs(Permission.Organize),
    probed(PUT, "/htmx/folder/r/:repoId/move") {
      fx =>
        List(
          Probe(404, query = Map("movedFolderId" -> fx.folder, "newParentId" -> fx.myFolder)),
          Probe(
            400,
            query = Map("movedFolderId" -> fx.myFolder, "newParentId" -> fx.folder),
            why = "a destination that is no folder of the repository is a bad request, as an unknown one is"
          )
        )
    }.needs(Permission.Organize),
    probed(DELETE, "/htmx/folder/r/:repoId")(fx => List(Probe(404, query = Map("id" -> fx.folder)))).needs(Permission.Organize),
    // Albums
    none(GET, "/api/album/r/:repoId/list"),
    probed(PUT, "/api/album/r/:repoId/assets") {
      fx =>
        List(
          Probe(404, body = json(Api.Field.Album.ALBUM_ID -> fx.album, Api.Field.ASSET_IDS -> ids(fx.myAsset))),
          Probe(
            200,
            body = json(Api.Field.Album.ALBUM_ID -> fx.myAlbum, Api.Field.ASSET_IDS -> ids(fx.asset)),
            why = "assets that are not the repository's are left out, and the count says none was added"
          )
        )
    }.needs(Permission.Organize),
    probed(DELETE, "/api/album/r/:repoId/assets") {
      fx =>
        List(
          Probe(404, body = json(Api.Field.Album.ALBUM_ID -> fx.album, Api.Field.ASSET_IDS -> ids(fx.asset))),
          Probe(
            200,
            body = json(Api.Field.Album.ALBUM_ID -> fx.myAlbum, Api.Field.ASSET_IDS -> ids(fx.asset)),
            why = "assets that are not the repository's are left out, and the count says none was removed"
          )
        )
    }.needs(Permission.Organize),
    none(GET, "/htmx/album/r/:repoId/tab"),
    none(GET, "/htmx/album/r/:repoId/options").needs(Permission.Organize),
    none(GET, "/htmx/album/r/:repoId/dialogs/add-album").needs(Permission.Organize),
    probed(GET, "/htmx/album/r/:repoId/dialogs/rename-album")(fx => List(Probe(404, query = Map("id" -> fx.album))))
      .needs(Permission.Organize),
    probed(GET, "/htmx/album/r/:repoId/dialogs/delete-album")(fx => List(Probe(404, query = Map("id" -> fx.album))))
      .needs(Permission.Organize),
    none(POST, "/htmx/album/r/:repoId/add").needs(Permission.Organize),
    probed(PUT, "/htmx/album/r/:repoId/rename") {
      fx => List(Probe(404, body = json(Api.Field.ID -> fx.album, Api.Field.Album.NAME -> "Renamed")))
    }.needs(Permission.Organize),
    none(GET, "/htmx/album/r/:repoId/dialogs/add-to-album").needs(Permission.Organize),
    probed(PUT, "/htmx/album/r/:repoId/assets") {
      fx =>
        List(
          Probe(
            200,
            body = json(Api.Field.TARGET_ID -> fx.album, Api.Field.ASSET_IDS -> fx.myAsset),
            why = "the dialog's form again, with the album's field error"),
          Probe(
            200,
            body = json(Api.Field.TARGET_ID -> fx.myAlbum, Api.Field.ASSET_IDS -> fx.asset),
            why = "assets that are not the repository's are left out, and the success says none was added"
          ),
          Probe(
            200,
            body = text(ofBrowse + (Api.Field.TARGET_ID -> fx.album)),
            why = "the dialog's form of a whole search again, with the album's field error")
        ) ++ wholeSearchProbes(fx, ofBrowse + (Api.Field.TARGET_ID -> fx.myAlbum))
    }.needs(Permission.Organize),
    probed(DELETE, "/htmx/album/r/:repoId")(fx => List(Probe(404, query = Map("id" -> fx.album)))).needs(Permission.Organize),
    // Locations
    none(GET, "/api/location/r/:repoId/list"),
    probed(PUT, "/api/location/r/:repoId/assets") {
      fx =>
        List(
          Probe(404, body = json(Api.Field.Location.LOCATION_ID -> fx.location, Api.Field.ASSET_IDS -> ids(fx.myAsset))),
          Probe(
            200,
            body = json(Api.Field.Location.LOCATION_ID -> fx.myLocation, Api.Field.ASSET_IDS -> ids(fx.asset)),
            why = "assets that are not the repository's are left out, and the count says none was added"
          )
        )
    }.needs(Permission.Organize),
    probed(DELETE, "/api/location/r/:repoId/assets") {
      fx =>
        List(
          Probe(404, body = json(Api.Field.Location.LOCATION_ID -> fx.location, Api.Field.ASSET_IDS -> ids(fx.asset))),
          Probe(
            200,
            body = json(Api.Field.Location.LOCATION_ID -> fx.myLocation, Api.Field.ASSET_IDS -> ids(fx.asset)),
            why = "assets that are not the repository's are left out, and the count says none was removed"
          )
        )
    }.needs(Permission.Organize),
    none(GET, "/htmx/location/r/:repoId/tab"),
    none(GET, "/htmx/location/r/:repoId/dialogs/add-location").needs(Permission.Organize),
    none(GET, "/htmx/location/r/:repoId/dialogs/add-category").needs(Permission.Organize),
    none(GET, "/htmx/location/r/:repoId/dialogs/set-location").needs(Permission.Organize),
    probed(GET, "/htmx/location/r/:repoId/dialogs/rename-location")(fx => List(Probe(404, query = Map("id" -> fx.location))))
      .needs(Permission.Organize),
    probed(GET, "/htmx/location/r/:repoId/dialogs/delete-location")(fx => List(Probe(404, query = Map("id" -> fx.location))))
      .needs(Permission.Organize),
    probed(GET, "/htmx/location/r/:repoId/dialogs/move-location")(fx => List(Probe(404, query = Map("id" -> fx.location))))
      .ignoring(Api.Field.Location.CATEGORY_ID -> "written into the form as the Location's category, not read")
      .needs(Permission.Organize),
    probed(POST, "/htmx/location/r/:repoId/add") {
      fx =>
        List(
          Probe(
            200,
            body = json(
              Api.Field.Location.NAME -> "Added",
              Api.Field.Location.LATITUDE -> "1",
              Api.Field.Location.LONGITUDE -> "1",
              Api.Field.Location.CATEGORY_ID -> fx.category),
            why = "the dialog's form again, with the category's field error"
          ))
    }.needs(Permission.Organize),
    none(POST, "/htmx/location/r/:repoId/add-category")
      .ignoring(Api.Field.Location.CATEGORY_ID -> SCRUBBED_CATEGORY)
      .needs(Permission.Organize),
    probed(PUT, "/htmx/location/r/:repoId/rename") {
      fx => List(Probe(404, body = json(Api.Field.ID -> fx.location, Api.Field.Location.NAME -> "Renamed")))
    }.ignoring(Api.Field.Location.CATEGORY_ID -> SCRUBBED_CATEGORY).needs(Permission.Organize),
    probed(PUT, "/htmx/location/r/:repoId/move") {
      fx =>
        List(
          Probe(404, body = json(Api.Field.ID -> fx.location)),
          Probe(
            200,
            body = json(Api.Field.ID -> fx.myLocation, Api.Field.Location.CATEGORY_ID -> fx.category),
            why = "the dialog's form again, with the category's field error"
          )
        )
    }.needs(Permission.Organize),
    probed(PUT, "/htmx/location/r/:repoId/assets") {
      fx =>
        List(
          Probe(
            200,
            body = json(Api.Field.TARGET_ID -> fx.location, Api.Field.ASSET_IDS -> fx.myAsset),
            why = "the dialog's form again, with the Location's field error"
          ),
          Probe(
            200,
            body = json(Api.Field.TARGET_ID -> fx.myLocation, Api.Field.ASSET_IDS -> fx.asset),
            why = "assets that are not the repository's are left out, and the success says none was added"
          ),
          Probe(
            200,
            body = text(ofBrowse + (Api.Field.TARGET_ID -> fx.location)),
            why = "the dialog's form of a whole search again, with the Location's field error"),
          Probe(
            200,
            body = json(
              Api.Field.TARGET_ID -> "",
              Api.Field.ASSET_IDS -> fx.myAsset,
              Api.Field.Location.NAME -> "Mine",
              Api.Field.Location.LATITUDE -> "1",
              Api.Field.Location.LONGITUDE -> "2",
              Api.Field.Location.CATEGORY_ID -> fx.category
            ),
            why = "the dialog's form again, with the Category's field error"
          )
        ) ++ wholeSearchProbes(fx, ofBrowse + (Api.Field.TARGET_ID -> fx.myLocation))
    }.needs(Permission.Organize),
    probed(DELETE, "/htmx/location/r/:repoId")(fx => List(Probe(404, query = Map("id" -> fx.location))))
      .needs(Permission.Organize),
    probed(POST, "/htmx/location/r/:repoId/rows") {
      fx =>
        List(
          Probe(
            200,
            body = json(Api.Field.ASSET_IDS -> ids((fx.asset :: fx.recycled :: fx.frames)*)),
            why = "assets that are not the repository's are answered the hidden empty row (LocationActionControllerTests)"
          ))
    }.forMembers,
    // Map
    probed(GET, "/api/map/r/:repoId/cells") {
      fx =>
        val viewport = Map("viewport" -> "-90,-180,90,180", "zoom" -> "3")
        List("folderId" -> fx.folder, "personId" -> fx.person, "albumId" -> fx.album, "locationId" -> fx.location).map {
          filter =>
            Probe(
              200,
              query = viewport + filter,
              why = "a scope the repository does not hold matches nothing, so the map is empty")
        }
    },
    probed(GET, "/api/map/r/:repoId/bounds") {
      fx =>
        List("folderId" -> fx.folder, "personId" -> fx.person, "albumId" -> fx.album, "locationId" -> fx.location).map {
          filter =>
            Probe(200, query = Map(filter), why = "a scope the repository does not hold matches nothing, so there are no bounds")
        }
    },
    none(GET, "/api/map/r/:repoId/geocode").needs(Permission.Organize),
    // Custom fields
    none(GET, "/htmx/custom-fields/r/:repoId/tab"),
    probed(GET, "/api/custom-field/r/:repoId/list") {
      fx =>
        val filters = List(
          "folderId" -> fx.folder,
          "personId" -> fx.person,
          "albumId" -> fx.album,
          "locationId" -> fx.location,
          "fieldValues" -> s"${fx.customField}:true")
        filters.map {
          filter => Probe(200, query = Map(filter), why = "the repository's own fields, counted in a scope that matches nothing")
        }
    },
    probed(PUT, "/api/custom-field/r/:repoId/values") {
      fx =>
        def give(fieldId: String, assetId: String) =
          json(
            Api.Field.CustomField.FIELD_ID -> fieldId,
            Api.Field.CustomField.VALUE -> "Calm",
            Api.Field.ASSET_IDS -> ids(assetId))
        List(Probe(404, body = give(fx.customField, fx.myAsset)), Probe(404, body = give(fx.myCustomField, fx.asset)))
    }.needs(Permission.EditMetadata),
    probed(GET, "/htmx/custom-fields/r/:repoId/options")(fx => List(Probe(404, query = Map("fieldId" -> fx.customField))))
      .needs(Permission.EditMetadata),
    probed(PUT, "/htmx/asset/r/:repoId/asset/:assetId/value") {
      fx =>
        List(fx.asset, fx.myAsset).map {
          assetId =>
            Probe(
              404,
              path = Map("assetId" -> assetId),
              body = json(Api.Field.CustomField.FIELD_ID -> fx.customField, Api.Field.CustomField.VALUE -> "5"))
        }
    }.needs(Permission.EditMetadata),
    probed(DELETE, "/htmx/asset/r/:repoId/asset/:assetId/value") {
      fx =>
        List(fx.asset, fx.myAsset).map {
          assetId => Probe(404, path = Map("assetId" -> assetId), query = Map("fieldId" -> fx.customField, "value" -> "5"))
        }
    }.needs(Permission.EditMetadata),
    probed(DELETE, "/htmx/asset/r/:repoId/asset/:assetId/values") {
      fx =>
        List(fx.asset, fx.myAsset).map {
          assetId => Probe(404, path = Map("assetId" -> assetId), query = Map("fieldId" -> fx.customField))
        }
    }.needs(Permission.EditMetadata),
    none(GET, "/custom-fields/r/:repoId").needs(Permission.ManageMetadata),
    none(GET, "/htmx/custom-fields/r/:repoId/list").needs(Permission.ManageMetadata),
    none(GET, "/htmx/custom-fields/r/:repoId/dialogs/add").needs(Permission.ManageMetadata),
    none(POST, "/htmx/custom-fields/r/:repoId/add")
      .ignoring(PRESET_ID -> "a new field has no Preset yet, so each row of its form is a new one")
      .needs(Permission.ManageMetadata),
    probed(GET, "/htmx/custom-fields/r/:repoId/dialogs/edit")(fx => List(Probe(404, query = Map("id" -> fx.customField))))
      .needs(Permission.ManageMetadata),
    probed(GET, "/htmx/custom-fields/r/:repoId/values")(fx => List(Probe(404, query = Map("id" -> fx.customField))))
      .needs(Permission.ManageMetadata),
    probed(PUT, "/htmx/custom-fields/r/:repoId/edit")(
      fx => List(Probe(404, body = json(Api.Field.CustomField.ID -> fx.customField))))
      .ignoring(PRESET_ID -> "within the rows of the form, and looked up among the Presets of the field alone")
      .needs(Permission.ManageMetadata),
    probed(GET, "/htmx/custom-fields/r/:repoId/dialogs/delete")(fx => List(Probe(404, query = Map("id" -> fx.customField))))
      .needs(Permission.ManageMetadata),
    probed(DELETE, "/htmx/custom-fields/r/:repoId/field") {
      fx => List(Probe(404, query = Map("id" -> fx.customField, "confirmed" -> "0")))
    }.needs(Permission.ManageMetadata),
    // Search, Triage and the nav
    probed(GET, "/htmx/search/r/:repoId") {
      fx =>
        List("folderId" -> fx.folder, "personId" -> fx.person, "albumId" -> fx.album, "locationId" -> fx.location)
          .map(filter => Probe(404, query = Map(filter))) ++
          List("folderId" -> fx.folder, "personId" -> fx.person, "locationId" -> fx.location).map {
            filter =>
              Probe(
                200,
                query = Map(filter, "takenFrom" -> "2024-06-01"),
                why = "a filtered search's title names its filters by what they name in the repository, so an ID it does not " +
                  "hold has no chip and matches nothing, as one that no longer exists does"
              )
          }
    },
    probed(GET, "/api/search/r/:repoId/strong-matches") {
      fx =>
        val filters = List(
          "folderId" -> fx.folder,
          "personId" -> fx.person,
          "locationId" -> fx.location,
          "fieldValues" -> s"${fx.customField}:true")
        filters.map {
          filter =>
            Probe(
              200,
              query = Map("describe" -> "a cactus", filter),
              why = "a filter the repository does not hold matches nothing, so the list is empty")
        } :+ Probe(
          400,
          query = Map("describe" -> "a cactus", "albumId" -> fx.album),
          why = "a description cannot be combined with an album, so the search is refused before the ID is read"
        )
    },
    none(GET, "/htmx/search/r/:repoId/options/folders"),
    none(GET, "/htmx/search/r/:repoId/options/people"),
    none(GET, "/htmx/search/r/:repoId/options/locations"),
    probed(GET, "/htmx/search/r/:repoId/panel") {
      fx =>
        List("folderId" -> fx.folder, "personId" -> fx.person, "locationId" -> fx.location).map {
          filter =>
            Probe(
              200,
              query = Map(filter),
              why = "an ID the repository does not hold is dropped from the form, as one that no longer exists is")
        } :+ Probe(
          200,
          query = Map("albumId" -> fx.album),
          why = "the form has no album, so the ID is parsed as a search's and never read in the repository")
    },
    none(GET, "/htmx/triage/r/:repoId/summary").forMembers,
    probed(POST, "/htmx/triage/r/:repoId/todos") {
      fx =>
        List(
          Probe(
            200,
            body = json(Api.Field.ASSET_IDS -> ids((fx.asset :: fx.recycled :: fx.frames)*)),
            why = "assets that are not the repository's are answered with nothing of theirs (placeholders: TriageControllerTests)"
          ))
    }.forMembers,
    probed(POST, "/htmx/triage/r/:repoId/sort") {
      fx =>
        wholeSearchProbes(fx, ofTriage) ++ List(
          targetBesidePickedProbe(fx),
          Probe(
            200,
            body = text(Map(Api.Field.ASSET_IDS -> fx.frames.mkString(","))),
            why = "picked assets that are not the repository's are left out of a sort, as when they are gone"
          )
        )
    }.needs(Permission.Organize),
    // Batch ops on a whole search or on picked assets. The dialog's Permission is that of the op the body names, which no
    // decorator reads, so the gate is the member's and the route checks the op's Permissions itself (`BatchControllerTests`)
    probed(POST, "/htmx/batch/r/:repoId/dialogs/confirm") {
      fx =>
        def of(op: BatchOp, named: (String, String)*): Map[String, String] =
          Map(Api.Field.OP -> op.apiValue) ++ ofBrowse ++ named
        wholeSearchProbes(fx, of(BatchOp.Recycle)) ++
          // A move that names no folder is answered with the Library's whole tree
          wholeSearchProbes(fx, of(BatchOp.Move)) ++
          wholeSearchProbes(fx, of(BatchOp.ShiftDate)) ++
          wholeSearchProbes(fx, of(BatchOp.SetDate)) ++
          wholeSearchProbes(fx, of(BatchOp.EditFields)) ++
          wholeSearchProbes(fx, of(BatchOp.RemoveFromAlbum, albumOf(fx)), target = Some(ALBUM)) ++
          wholeSearchProbes(fx, of(BatchOp.RemoveFromLocation, locationOf(fx)), target = Some(LOCATION)) ++
          List(
            Probe(404, body = text(of(BatchOp.Move, Api.Field.TARGET_ID -> fx.folder))),
            Probe(404, body = text(of(BatchOp.AddToAlbum, Api.Field.TARGET_ID -> fx.album))),
            Probe(404, body = text(of(BatchOp.SetLocation, Api.Field.TARGET_ID -> fx.location))),
            Probe(
              200,
              body = text(of(BatchOp.SetLocation, Api.Field.Location.CATEGORY_ID -> fx.category)),
              why = "the Category chosen for a new Location is only looked for among the repository's own"
            ),
            Probe(404, body = text(of(BatchOp.RemoveFromLocation, LOCATION -> fx.category))),
            pickedInTrashProbe(fx, Map(Api.Field.OP -> BatchOp.Purge.apiValue)),
            pickedInTrashProbe(fx, Map(Api.Field.OP -> BatchOp.Restore.apiValue)),
            Probe(
              200,
              body = text(Map(Api.Field.OP -> BatchOp.ShiftDate.apiValue, Api.Field.ASSET_IDS -> fx.asset)),
              why = "picked assets that are not the repository's are left out of the dialog of a date shift"
            ),
            Probe(
              200,
              body = text(Map(Api.Field.OP -> BatchOp.SetDate.apiValue, Api.Field.ASSET_IDS -> fx.asset)),
              why = "picked assets that are not the repository's are left out of the dialog of a set date"
            ),
            Probe(
              200,
              body = text(Map(Api.Field.OP -> BatchOp.EditFields.apiValue, Api.Field.ASSET_IDS -> fx.asset)),
              why = "picked assets that are not the repository's are left out of the dialog of a change of fields"
            ),
            Probe(404, body = text(of(BatchOp.EditFields, Api.Field.CustomField.FIELD_ID -> fx.customField)))
          )
    }.forMembers,
    probed(POST, "/htmx/batch/r/:repoId/move") {
      fx =>
        wholeSearchProbes(fx, ofBrowse + (Api.Field.TARGET_ID -> fx.myFolder)) ++ List(
          Probe(404, body = text(ofBrowse + (Api.Field.TARGET_ID -> fx.folder))),
          Probe(404, body = text(Map(Api.Field.ASSET_IDS -> fx.myAsset, Api.Field.TARGET_ID -> fx.folder))),
          Probe(
            200,
            body = text(Map(Api.Field.ASSET_IDS -> s"${fx.asset},${fx.recycled}", Api.Field.TARGET_ID -> fx.myFolder)),
            why = "picked assets that are not the repository's are left out of a move, as when they are gone"
          )
        ) ++ List(ofBrowse, Map(Api.Field.ASSET_IDS -> fx.myAsset)).map(
          moved =>
            Probe(
              200,
              body = text(moved ++ Map(Api.Field.TARGET_ID -> fx.folder, Api.Field.Folder.NAME -> "Added")),
              why = "the dialog's form again, with the parent's field error, as the explorer's add of a folder answers"
            ))
    }.needs(Permission.Organize).ignoring(Api.Field.ID -> "the ID of the folder it added, written into its answer"),
    probed(POST, "/htmx/batch/r/:repoId/recycle") {
      fx =>
        wholeSearchProbes(fx, ofBrowse) ++ List(
          targetBesidePickedProbe(fx),
          Probe(
            200,
            body = text(Map(Api.Field.ASSET_IDS -> fx.asset)),
            why = "picked assets that are not the repository's are left out of a recycle, as when they are gone"
          )
        )
    }.needs(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll),
    probed(POST, "/htmx/batch/r/:repoId/restore") {
      fx =>
        wholeSearchProbes(fx, ofTrash) ++ List(
          Probe(404, body = text(Map(Api.Field.ASSET_IDS -> s"${fx.recycled},${fx.myAsset}"))),
          targetBesidePickedProbe(fx)
        )
    }.needs(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll),
    probed(POST, "/htmx/batch/r/:repoId/purge") {
      fx =>
        // As sent by a dialog that counted no assets, over every recycle: if another repository's asset matched, the purge
        // would be refused
        val counted = Map(Api.Field.CONFIRMED_DIGEST -> Sha256.hex(Array[Byte]()), Api.Field.RECYCLED_UP_TO -> "2999-01-01T00:00")
        wholeSearchProbes(fx, ofTrash ++ counted) ++ List(
          pickedInTrashProbe(fx),
          targetBesidePickedProbe(fx)
        )
    }.needs(Permission.Purge),
    probed(POST, "/htmx/batch/r/:repoId/shift-date") {
      fx =>
        val shift = Map(Api.Field.SHIFT_FROM -> "2024-07-04T08:09", Api.Field.SHIFT_TO -> "2024-07-04T09:09")
        wholeSearchProbes(fx, ofBrowse ++ shift) ++ List(
          targetBesidePickedProbe(fx),
          Probe(
            200,
            body = text(shift + (Api.Field.ASSET_IDS -> fx.asset)),
            why = "picked assets that are not the repository's are left out of a date shift, as when they are gone"
          )
        )
    }.needs(Permission.EditMetadata),
    probed(POST, "/htmx/batch/r/:repoId/set-date") {
      fx =>
        val taken = Map(Api.Field.TAKEN_DATE -> "2024-07-04", Api.Field.TAKEN_TIME -> "08:09")
        wholeSearchProbes(fx, ofBrowse ++ taken) ++ List(
          targetBesidePickedProbe(fx),
          Probe(
            200,
            body = text(taken + (Api.Field.ASSET_IDS -> fx.asset)),
            why = "picked assets that are not the repository's are left out of a set date, as when they are gone"
          )
        )
    }.needs(Permission.EditMetadata),
    probed(POST, "/htmx/batch/r/:repoId/edit-fields") {
      fx =>
        def clearing(fieldId: String) =
          Api.Field.CustomField.CHANGES -> ujson.write(ujson.Arr(ujson.Obj("fieldId" -> fieldId, "action" -> "clear")))
        wholeSearchProbes(fx, ofBrowse + clearing(fx.myCustomField)) ++ List(
          targetBesidePickedProbe(fx, clearing(fx.myCustomField)),
          Probe(404, body = text(Map(clearing(fx.myCustomField), Api.Field.ASSET_IDS -> fx.asset))),
          Probe(404, body = text(Map(clearing(fx.customField), Api.Field.ASSET_IDS -> fx.myAsset))),
          Probe(404, body = text(ofBrowse + clearing(fx.customField) + (Api.Field.CustomField.FIELD_ID -> fx.customField)))
        )
    }.needs(Permission.EditMetadata),
    probed(POST, "/htmx/batch/r/:repoId/remove-from-album") {
      fx => wholeSearchProbes(fx, ofBrowse + albumOf(fx), target = Some(ALBUM))
    }.needs(Permission.Organize),
    probed(POST, "/htmx/batch/r/:repoId/remove-from-location") {
      fx =>
        wholeSearchProbes(fx, ofBrowse + locationOf(fx), target = Some(LOCATION)) ++
          List(
            Probe(404, body = text(Map(Api.Field.ASSET_IDS -> fx.myAsset, Api.Field.TARGET_ID -> fx.location))),
            Probe(
              200,
              body = text(Map(Api.Field.ASSET_IDS -> fx.asset, Api.Field.TARGET_ID -> fx.myLocation)),
              why = "picked assets that are not the repository's are left out of a removal, as when they are gone"
            )
          )
    }.needs(Permission.Organize),
    // Export, which needs no Permission: a Guest exports what Browse shows it (`ExportControllerTests`)
    probed(POST, "/htmx/export/r/:repoId/dialog")(fx => exportProbes(fx, nothing = 200))
      .onlyReading("a dialog, whose Exclusions or picked assets may be too many for a URL"),
    // Nothing to export is a 409, whatever the IDs
    probed(POST, "/htmx/export/r/:repoId/check") {
      fx => exportProbes(fx, nothing = 409).map(_.copy(sentAs = scope => ujson.Obj(Api.Field.Export.SCOPE -> ujson.write(scope))))
    }.onlyReading("a check, whose Exclusions or picked assets may be too many for a URL"),
    probed(POST, "/export/r/:repoId/archive") {
      fx =>
        exportProbes(fx, nothing = 409).map(
          _.copy(sentAs = scope =>
            Map(
              Api.Field.Export.SCOPE -> ujson.write(scope),
              Api.Field.Export.LAYOUT -> ExportLayout.Files.apiValue,
              Api.Field.Export.FORMAT -> ArchiveFormat.Zip.apiValue)))
    }.onlyReading("a download, whose Exclusions or picked assets may be too many for a URL"),
    probed(GET, "/export/r/:repoId/file/:assetId") {
      fx => List(fx.asset, fx.recycled).map(assetId => Probe(404, path = Map("assetId" -> assetId)))
    },
    none(GET, "/htmx/nav/r/:repoId"),
    none(DELETE, "/htmx/trash/r/:repoId/purge").needs(Permission.Purge),
    none(GET, "/htmx/view-settings/r/:repoId/dialogs/view-settings"),
    none(POST, "/htmx/settings/r/:repoId").forAdmins,
    none(POST, "/htmx/settings/r/:repoId/features").forAdmins,
    none(POST, "/htmx/settings/r/:repoId/library").forAdmins,
    none(POST, "/htmx/backup/r/:repoId").forAdmins,
    none(POST, "/htmx/backup/r/:repoId/start").forAdmins,
    none(GET, "/htmx/backup/r/:repoId/status").forAdmins,
    none(GET, "/htmx/backup/r/:repoId/list").forAdmins,
    none(GET, "/htmx/statistics/r/:repoId/breakdown").forMembers,
    probed(GET, "/htmx/library-history/r/:repoId/entries")(
      _ => List(adminOnly(query = Map(HISTORY_ENTRY -> randomId)))).forAdmins,
    probed(GET, "/htmx/user-history/r/:repoId/entries")(_ => List(Probe(404, query = Map(HISTORY_ENTRY -> randomId)))).forMembers,
    none(GET, "/htmx/library/r/:repoId/dialogs/new").forLibraryCreators,
    none(POST, "/htmx/library/r/:repoId/new").forLibraryCreators,
    none(GET, "/htmx/library/r/:repoId/dialogs/rename").forAdmins,
    none(POST, "/htmx/library/r/:repoId/rename").forAdmins,
    none(GET, "/htmx/library/r/:repoId/dialogs/delete").forAdmins,
    none(POST, "/htmx/library/r/:repoId/delete").forAdmins,
    none(GET, "/htmx/library/r/:repoId/unreachable-reason").forAdmins,
    none(GET, "/htmx/library/r/:repoId/dialogs/take-over-files").forAdmins,
    none(POST, "/htmx/library/r/:repoId/take-over-files").forAdmins,
    // Users, and an account's own password
    none(GET, "/users/r/:repoId").forAccountCreators,
    none(GET, "/htmx/users/r/:repoId/accounts").forAccountCreators,
    none(GET, "/htmx/users/r/:repoId/dialogs/add").forAccountCreators,
    Row(POST, "/htmx/users/r/:repoId/add", Ids.NotEntity(Set("accountId", "libraryIds"), ACCOUNT_FORM)).forAccountCreators,
    Row(GET, "/htmx/users/r/:repoId/dialogs/edit", Ids.NotEntity(Set("accountId"), ACCOUNT)).forAdmins,
    Row(PUT, "/htmx/users/r/:repoId/edit", Ids.NotEntity(Set("accountId", "libraryIds"), ACCOUNT_FORM)).forAdmins,
    Row(GET, "/htmx/users/r/:repoId/dialogs/set-password", Ids.NotEntity(Set("accountId"), ACCOUNT)).forAdmins,
    Row(PUT, "/htmx/users/r/:repoId/password", Ids.NotEntity(Set("accountId"), ACCOUNT)).forAdmins,
    Row(PUT, "/htmx/users/r/:repoId/deactivate", Ids.NotEntity(Set("accountId"), ACCOUNT)).forAdmins,
    Row(PUT, "/htmx/users/r/:repoId/reactivate", Ids.NotEntity(Set("accountId"), ACCOUNT)).forAdmins,
    Row(GET, "/htmx/users/r/:repoId/dialogs/delete", Ids.NotEntity(Set("accountId"), ACCOUNT)).forAdmins,
    Row(DELETE, "/htmx/users/r/:repoId/account", Ids.NotEntity(Set("accountId"), ACCOUNT)).forAdmins,
    none(GET, "/htmx/account/dialogs/password"),
    none(PUT, "/htmx/account/password"),
    none(GET, "/htmx/account/r/:repoId/dialogs/info"),
    none(GET, "/htmx/account/shortcuts"),
    none(GET, "/htmx/account/dialogs/shortcut"),
    none(PUT, "/htmx/account/shortcuts/change"),
    none(PUT, "/htmx/account/shortcuts/reset"),
    none(GET, "/htmx/account/dialogs/reset-shortcuts"),
    none(DELETE, "/htmx/account/shortcuts"),
    // Curation
    none(GET, "/api/curation/r/:repoId/count").needs(Permission.CurateOwn, Permission.CurateAll),
    probed(POST, "/api/curation/r/:repoId/resolve") {
      fx =>
        List(
          Probe(404, body = json(Api.Field.Curation.KEEP_IDS -> ids(fx.frames.head), Api.Field.Curation.RECYCLE_IDS -> ids())),
          Probe(
            404,
            body = json(Api.Field.Curation.KEEP_IDS -> ids(fx.myAsset), Api.Field.Curation.RECYCLE_IDS -> ids(fx.frames*))),
          Probe(
            200,
            body = json(
              Api.Field.Curation.KEEP_IDS -> ids(fx.myAsset),
              Api.Field.Curation.RECYCLE_IDS -> ids(),
              Api.Field.Curation.SEQUENCE_ID -> fx.sequence),
            why =
              "the Sequence a set was read as only narrows what it recycles, and another repository's holds none of its frames"
          )
        )
    }.needs(Permission.CurateOwn, Permission.CurateAll),
    probed(POST, "/api/curation/r/:repoId/recycle") {
      fx =>
        List(
          Probe(
            200,
            body = json(Api.Field.ASSET_IDS -> ids(fx.frames*)),
            why = "recycling leaves out assets that are not the repository's, so its Undo names none of them"))
    }.needs(Permission.CurateOwn, Permission.CurateAll),
    // Its body is an Undo, sealed for the Library and account it was answered in: one of another Library is refused as no longer
    // valid (`CurationServiceTests`)
    none(POST, "/api/curation/r/:repoId/reopen").needs(Permission.CurateOwn, Permission.CurateAll),
    none(GET, "/htmx/curation/r/:repoId").needs(Permission.CurateOwn, Permission.CurateAll),
    none(GET, "/htmx/curation/r/:repoId/queue").needs(Permission.CurateOwn, Permission.CurateAll),
    probed(GET, "/htmx/curation/r/:repoId/sequence/:sequenceId") {
      fx =>
        List(
          Probe(
            204,
            path = Map("sequenceId" -> fx.sequence),
            why = "a Sequence with too few frames of the repository is passed over, as one gone from the queue is"))
    }.needs(Permission.CurateOwn, Permission.CurateAll),
    probed(POST, "/htmx/curation/r/:repoId/selection") {
      fx =>
        List(
          Probe(
            200,
            body = json(Api.Field.ASSET_IDS -> fx.frames.mkString(",")),
            why = "assets that are not the repository's are left out, and the set says too few frames are left"
          ))
    }.needs(Permission.CurateOwn, Permission.CurateAll),
    none(GET, "/htmx/duplicate/r/:repoId/sets").needs(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll),
    none(GET, "/htmx/duplicate/r/:repoId/notice").needs(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll),
    none(GET, "/htmx/duplicate/r/:repoId/dialogs/accept-all")
      .needs(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll),
    none(GET, "/htmx/duplicate/r/:repoId/dialogs/dismiss-all")
      .needs(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll),
    probed(POST, "/api/duplicate/r/:repoId/dismiss") {
      fx =>
        val sets = ujson.Arr(ujson.Obj(Api.Field.ASSET_IDS -> ids(fx.myAsset, fx.asset)))
        List(Probe(404, body = json(Api.Field.Duplicate.SETS -> sets)))
    }.needs(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll),
    probed(POST, "/api/duplicate/r/:repoId/accept") {
      fx =>
        List(fx.myAsset -> fx.asset, fx.asset -> fx.myAsset).map {
          (keepId, trashId) =>
            val sets = ujson.Arr(ujson.Obj(Api.Field.Duplicate.KEEP_ID -> keepId, Api.Field.Duplicate.TRASH_IDS -> ids(trashId)))
            Probe(
              409,
              body = json(Api.Field.Duplicate.SETS -> sets),
              why = "assets that are not a Duplicate set of the repository are refused as a set that has changed"
            )
        }
    }.needs(Permission.Recycle, Permission.CurateOwn, Permission.CurateAll),
    // People
    none(GET, "/htmx/people/r/:repoId/tab"),
    none(GET, "/htmx/people/r/:repoId/list"),
    probed(GET, "/htmx/people/r/:repoId/assignable")(fx => List(Probe(404, query = Map("faceId" -> fx.face))))
      .needs(Permission.EditMetadata),
    probed(GET, "/htmx/people/r/:repoId/p/:personId/title")(fx => List(Probe(404, path = Map("personId" -> fx.person)))),
    probed(GET, "/htmx/people/r/:repoId/modals/choose-person-cover-face") {
      fx => List(Probe(404, query = Map("personId" -> fx.person)))
    }.needs(Permission.Organize),
    probed(PUT, "/htmx/people/r/:repoId/p/:personId/cover-image") {
      fx =>
        List(
          Probe(404, path = Map("personId" -> fx.person), query = Map("faceId" -> fx.myFace)),
          Probe(404, path = Map("personId" -> fx.myPerson), query = Map("faceId" -> fx.face))
        )
    }.needs(Permission.Organize),
    probed(GET, "/htmx/people/r/:repoId/dialogs/rename-person")(fx => List(Probe(404, query = Map("personId" -> fx.person))))
      .needs(Permission.EditMetadata),
    probed(PUT, "/htmx/people/r/:repoId/p/:personId/rename") {
      fx => List(Probe(404, path = Map("personId" -> fx.person), body = json(Api.Field.Person.NAME -> "Renamed")))
    }.needs(Permission.EditMetadata),
    probed(GET, "/htmx/people/r/:repoId/modals/merge") {
      fx =>
        List(
          Probe(404, query = Map("mergeSourceId" -> fx.person, "mergeDestId" -> fx.myPerson)),
          Probe(404, query = Map("mergeSourceId" -> fx.myPerson, "mergeDestId" -> fx.person))
        )
    }.needs(Permission.Organize),
    probed(PUT, "/htmx/people/r/:repoId/src/:srcPersonId/dest/:destPersonId") {
      fx =>
        List(
          Probe(404, path = Map("srcPersonId" -> fx.person, "destPersonId" -> fx.myPerson)),
          Probe(404, path = Map("srcPersonId" -> fx.myPerson, "destPersonId" -> fx.person))
        )
    }.needs(Permission.Organize),
    probed(PUT, "/htmx/people/r/:repoId/p/:personId/hide")(fx => List(Probe(404, path = Map("personId" -> fx.person))))
      .needs(Permission.Organize),
    probed(PUT, "/htmx/people/r/:repoId/p/:personId/show")(fx => List(Probe(404, path = Map("personId" -> fx.person))))
      .needs(Permission.Organize),
    probed(GET, "/htmx/people/r/:repoId/p/:personId/merge-suggestions") {
      fx => List(Probe(404, path = Map("personId" -> fx.person)))
    }.needs(Permission.Organize),
    probed(PUT, "/htmx/people/r/:repoId/p/:personId/distinct/:otherId") {
      fx =>
        List(
          Probe(404, path = Map("personId" -> fx.person, "otherId" -> fx.myPerson)),
          Probe(404, path = Map("personId" -> fx.myPerson, "otherId" -> fx.person))
        )
    }.needs(Permission.Organize),
    probed(DELETE, "/htmx/people/r/:repoId/p/:personId/distinct/:otherId") {
      fx =>
        List(
          Probe(
            204,
            path = Map("personId" -> fx.myPerson, "otherId" -> fx.person),
            why = "an undo with no pair to delete in this repository succeeds"
          ))
    }.needs(Permission.Organize),
    probed(DELETE, "/htmx/people/r/:repoId/p/:personId")(fx => List(Probe(404, path = Map("personId" -> fx.person))))
      .needs(Permission.Organize)
  )

  /**
   * A route of the app as cask registers it: the method, the path, the names of the endpoint's parameters, whether one of them is
   * the whole query string (`cask.QueryParams`), and the controller class and method that answer it
   */
  private case class Endpoint(
      method: String,
      path: String,
      params: List[String],
      takesQuery: Boolean,
      controller: String,
      handler: String,
      decorators: Seq[cask.router.Decorator[?, ?, ?, ?]]) {
    def key: (String, String) = (method, path)

    /**
     * Who the route's decorators let call it, read off the instances cask builds from its annotations: the gate past the login,
     * else `requireLogin` (or `requireLoginOrSignature`), else nothing
     */
    def declared: Option[Access] =
      decorators
        .collectFirst {
          case _: requireAdmin => Access.Admin
          case _: requireLibraryCreator => Access.LibraryCreator
          case _: requireAccountCreator => Access.AccountCreator
          case gate: requirePermission => Access.Holder(gate.anyOf)
          case _: requireMember => Access.Member
        }
        .orElse(decorators.collectFirst { case _: requireLogin | _: requireLoginOrSignature => Access.Login })

    /** Any method under `/r/:repoId` but GET and a WebSocket's handshake, which only opens a feed */
    def changesLibrary: Boolean = method != GET && method != WEBSOCKET && path.contains(LIBRARY_PATH)

    /** The parameters that name a row: `id`, or any `...Id` but the repository's, which the path's own check covers */
    def idParams: Set[String] = params.filter(RouteTableTests.isIdName).toSet - "repoId"

    /**
     * The ID fields the route reads by name, from its body or, where it takes the whole query string ([[takesQuery]]), from that:
     * those its code names through `Api.Field` that are not parameters
     */
    def namedIdFields: Set[String] = RouteTableTests.idFieldsOf(controller, handler) -- params
  }

  private val migrationRoutes: Seq[cask.Routes] =
    MigrationApp(migrate = () => (), adminOf = (_, _) => None, needsBackup = false, assets = 0, tellFeed = _ => ()).allRoutes

  private def endpoints: List[Endpoint] =
    (App.allRoutes ++ migrationRoutes).toList.flatMap {
      routes =>
        routes.caskMetadata.value.flatMap {
          metadata =>
            val arguments = metadata.entryPoint.argSignatures.flatten
            metadata.endpoint.methods.map {
              method =>
                Endpoint(
                  method.toUpperCase,
                  metadata.endpoint.path,
                  arguments.map(_.name).toList,
                  arguments.exists(_.reads.unknownQueryParams),
                  routes.getClass.getSimpleName,
                  metadata.entryPoint.name,
                  metadata.decorators
                )
            }
        }
    }

  /** Every route `Urls` declares, read off its groups by reflection, so a route added to one is checked with no list to keep */
  private def declaredUrls: List[Urls.Route] =
    for {
      group <- Urls.getClass.getFields.toList.map(_.getType)
      member <- group.getMethods
      if member.getParameterCount == 0 && classOf[Urls.Route].isAssignableFrom(member.getReturnType)
      // The compiler leaves the group's field in `Urls` null; its instance is its own class's
    } yield member.invoke(group.getField("MODULE$").get(null)).asInstanceOf[Urls.Route]

  private val pathParam: Regex = ":([A-Za-z]+)".r

  /** The URL of `path` in `repoId`, its other path parameters filled from `values` */
  private def url(host: String, path: String, repoId: String, values: Map[String, String]): String =
    host + pathParam.replaceAllIn(
      path,
      m => Regex.quoteReplacement(if m.group(1) == "repoId" then repoId else values(m.group(1))))

  /** The status a route answers a request with no body and `values` as its path parameters; 101 for an opened WebSocket */
  private def statusOf(
      host: String,
      row: Row,
      repoId: String,
      values: Map[String, String],
      cookies: Map[String, java.net.HttpCookie]): Int =
    if (row.method == WEBSOCKET)
      handshake(host, cookies, path = url("", row.path, repoId, values)).left.getOrElse(101)
    else send(host, row, Probe(0, path = values), repoId, cookies).statusCode

  private def send(
      host: String,
      row: Row,
      probe: Probe,
      repoId: String,
      cookies: Map[String, java.net.HttpCookie]): requests.Response = {
    // Identity, because the client cannot read a compressed empty body (a 204)
    val headers = Map("Accept-Encoding" -> "identity") ++
      (if probe.json then Map("Accept" -> "application/json") else Map.empty)
    val requester = requests.send(row.method)
    val target = url(host, row.path, repoId, probe.path)
    probe.body match {
      case Some(body) =>
        requester(
          target,
          params = probe.query,
          headers = headers,
          data = probe.sentAs(body),
          cookies = cookies,
          check = false,
          maxRedirects = 0)
      case None =>
        requester(target, params = probe.query, headers = headers, cookies = cookies, check = false, maxRedirects = 0)
    }
  }

  /** IDs that stand for the fixtures where only the shape of the probes matters */
  private lazy val placeholders: Fixtures = {
    def id = UUID.randomUUID.toString
    val repository = Repository(id = Some(id), name = "placeholder", rootFolderId = id, fileStoreType = "")
    Fixtures(
      mine = repository,
      theirs = repository,
      myAsset = id,
      myRootFolder = id,
      myFolder = id,
      myAlbum = id,
      myLocation = id,
      myPerson = id,
      myFace = id,
      myCustomField = id,
      asset = id,
      assetFileName = "",
      frames = List(id, id),
      recycled = id,
      folder = id,
      album = id,
      location = id,
      category = id,
      person = id,
      face = id,
      sequence = id,
      anImport = id,
      watchFolder = id,
      externalFolder = id,
      customField = id
    )
  }

  private def keysIn(value: ujson.Value): Iterable[String] = value match {
    case ujson.Obj(fields) => fields.keys ++ fields.values.flatMap(keysIn)
    case ujson.Arr(values) => values.flatMap(keysIn)
    case _ => Nil
  }

  test("The table covers every route and probes every named ID parameter and field") {

    /**
     * Setup:
     *
     * The routes of `App.allRoutes` and `MigrationApp.allRoutes`, as cask registers them, the table, and the controllers'
     * sources, parsed with Scalameta.
     *
     * Assertions:
     *
     * Every route is a row and every row a route. Each ID parameter of a route, in its path or query, is sent by a probe or the
     * row says why it names no row. Each ID field the route's code names through `Api.Field` and does not take as a parameter is
     * sent in a probe's body, or the row says why it names no row or why the route ignores it. A row taking no entity ID has none
     * of these. Every probe that expects other than a 404 says why.
     *
     * Edge cases:
     *
     * A route that takes the whole query string reads such a field from it, so a probe may send the field in its query. A field
     * the row says the route does not act on is one its code names, so the row's reason cannot outlive the code.
     */
    val routes = endpoints
    val rows = table.map(row => row.key -> row).toMap

    table.map(_.key).diff(table.map(_.key).distinct) shouldBe empty
    withClue("Routes the table does not list: ")(routes.map(_.key).filterNot(rows.contains) shouldBe empty)
    withClue("Rows that are not routes: ")(table.map(_.key).filterNot(routes.map(_.key).toSet.contains) shouldBe empty)

    for (route <- routes; row <- rows.get(route.key)) withClue(s"[${route.method} ${route.path}]: ") {
      row.ignored.keySet.diff(route.namedIdFields) shouldBe empty
      row.ignored.values.filter(_.isEmpty) shouldBe empty
      val namedIdFields = route.namedIdFields -- row.ignored.keySet

      row.ids match {
        case Ids.NoEntity => (route.idParams ++ namedIdFields) shouldBe empty
        case Ids.NotEntity(params, reason) =>
          (route.idParams ++ namedIdFields) shouldBe params
          reason should not be empty
        case Ids.Probed(probes) =>
          val built = probes(placeholders)
          built should not be empty
          route.idParams.diff(built.flatMap(probe => probe.path.keySet ++ probe.query.keySet).toSet) shouldBe empty
          val inQuery = if (route.takesQuery) built.flatMap(_.query.keySet) else Nil
          namedIdFields.diff((built.flatMap(_.body).flatMap(keysIn) ++ inQuery).toSet) shouldBe empty
          built.filter(_.status != 404).filter(_.why.isEmpty) shouldBe empty
      }
    }
  }

  test("Every route but the public ones refuses an anonymous request") {

    /**
     * Setup:
     *
     * An instance with a repository, and no login.
     *
     * Assertions:
     *
     * Every route of the table that is not public answers a request with no session with a redirect to the login (302) or a 401,
     * whatever its path parameters hold.
     *
     * Edge cases:
     *
     * The public routes are the login, logout, setup, the health check and the app's own static files. A WebSocket refuses an
     * anonymous handshake.
     */
    val repoId = testContext.persistRepository().persistedId

    withServer(App) {
      host =>
        for (row <- table if !row.access.isInstanceOf[Access.Public]) withClue(s"[${row.method} ${row.path}]: ") {
          val values = pathParam.findAllMatchIn(row.path).map(_.group(1) -> UUID.randomUUID.toString).toMap
          List(302, 401) should contain(statusOf(host, row, repoId, values, cookies = Map.empty))
        }
    }
  }

  test("Bad JSON bodies never cause a server error") {

    /**
     * Setup:
     *
     * A logged-in Admin's repository.
     *
     * Assertions:
     *
     * Every route of the table that takes a body, sent one that is not JSON and an empty JSON object, with random IDs as its path
     * parameters, answers with a status below 500: the client's mistake is its own refusal, never the server's failure.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)

    withServer(App) {
      host =>
        val failed = for {
          row <- table if Set(POST, PUT, DELETE).contains(row.method)
          body <- List("{", "{}")
          values = pathParam.findAllMatchIn(row.path).map(_.group(1) -> UUID.randomUUID.toString).toMap
          status = requests
            .send(row.method)(
              url(host, row.path, repoId, values),
              headers = Map("Content-Type" -> "application/json", "Accept-Encoding" -> "identity"),
              data = body,
              cookies = testContext.cookies,
              check = false,
              maxRedirects = 0
            )
            .statusCode
          if status >= 500
        } yield s"${row.method} ${row.path} [$body]: $status"

        failed shouldBe empty
    }
  }

  test("The route table agrees with the access decorators, and every Library mutation requires an access gate") {

    /**
     * Setup:
     *
     * The routes of `App.allRoutes` and `MigrationApp.allRoutes`, with the decorators cask builds from their annotations, and the
     * table.
     *
     * Assertions:
     *
     * The access of every row is what its route's decorators declare. A route that changes something in a Library (any method but
     * GET under `/r/:repoId`, unless its row says why it only reads) declares a gate past the login.
     *
     * Edge cases:
     *
     * A public row, and a route that checks who calls it itself (`/` and the WebSockets), have none of these decorators.
     */
    val rows = table.map(row => row.key -> row).toMap

    for (route <- endpoints; row <- rows.get(route.key)) withClue(s"[${route.method} ${route.path}]: ") {
      route.declared shouldBe row.access.declared
      // A gate past the login: neither nothing nor `requireLogin` alone
      if (route.changesLibrary && row.onlyReads.isEmpty) withClue("a route changing a Library declares a gate: ") {
        route.declared.exists(_ != Access.Login) shouldBe true
      }
    }
  }

  test("Every route the server links to is registered, and its URL fills each parameter of its path") {

    /**
     * Setup:
     *
     * The routes of `DevApp`, which are the app's and the Dev menu's, those of `MigrationApp`, every route `Urls` declares, read
     * off its groups, and a Library in the request's context.
     *
     * Assertions:
     *
     * The path of each declared route is a registered one's, so no page links to an address nothing answers. Its URL is that path
     * with the Library's ID and then the values given in place of its parameters, in their order, and none left over.
     *
     * Edge cases:
     *
     * A route of a Library gives the URL in another Library when its ID is given.
     */
    val registered = (DevApp.allRoutes ++ migrationRoutes).flatMap(_.caskMetadata.value).map(_.endpoint.path).toSet
    val library = testContext.persistRepository()

    def filled(path: String, values: String*): String = {
      pathParam.findAllIn(path).size shouldBe values.size
      values.foldLeft(path)((url, value) => pathParam.replaceFirstIn(url, value))
    }

    declaredUrls should not be empty
    RequestContext.repository.withValue(Some(library)) {
      for (route <- declaredUrls) withClue(s"[${route.path}]: ") {
        registered should contain(route.path)
        route match {
          case fixed: Urls.Fixed => fixed() shouldBe filled(route.path)
          case inLibrary: Urls.InLibrary =>
            inLibrary() shouldBe filled(route.path, library.persistedId)
            inLibrary("another") shouldBe filled(route.path, "another")
          case ofItem: Urls.OfItem => ofItem("one") shouldBe filled(route.path, library.persistedId, "one")
          case ofTwo: Urls.OfTwo => ofTwo("one", "two") shouldBe filled(route.path, library.persistedId, "one", "two")
        }
      }
    }
  }

  test("Every whole-search Batch op submits to a registered route with the required Permissions") {

    /**
     * Setup:
     *
     * The routes of `App.allRoutes`, with the decorators cask builds from their annotations, and the Batch ops on a whole search,
     * the sort, the two adds and the export included.
     *
     * Assertions:
     *
     * Each op's submit path belongs to a route, a PUT for the adds and a POST for the rest, whose gate lets through a holder of
     * any one of the op's Permissions and no one else. So the dialog, which checks the op's Permissions, and its submit never
     * disagree on who may run the op.
     *
     * Edge cases:
     *
     * An op with no Permission submits to a route that any account with access to the Library may call.
     */
    val routes = endpoints.map(route => route.key -> route).toMap

    for (op <- BatchOp.values) withClue(s"$op: ") {
      val access = if (op.anyOf.isEmpty) Access.Login else Access.Holder(op.anyOf.toSet)
      routes.get((submitMethodOf(op), op.submitUrl.path)).flatMap(_.declared) shouldBe Some(access)
    }
  }

  test("Every route returns 403 for the accounts denied by its table entry") {

    /**
     * Setup:
     *
     * A Library and, logged in to it, an Admin, a Guest, a User holding no Permission, a User holding every Permission with and
     * without the Create Libraries flag, and, for each row that needs a Permission, a User holding all but the row's and a User
     * holding each of the row's alone.
     *
     * Assertions:
     *
     * Each account's request to each route is a 403 exactly when the row refuses the account. A route that needs any of several
     * Permissions lets each of them through alone and refuses the User holding none of them. A route any account with access
     * calls refuses no one.
     *
     * Edge cases:
     *
     * The requests carry no body and random IDs, so an account let through may get a 400 or a 404, but never a 403. A WebSocket
     * handshake is refused with a 403 or succeeds.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId

    withServer(App) {
      host =>
        // One account, logged in, per account type, Permissions and flag
        val sessions = scala.collection.mutable.Map.empty[(AccountType, Permissions, Boolean), Map[String, HttpCookie]]
        def session(accountType: AccountType, permissions: Permissions, canCreateLibraries: Boolean = false) =
          sessions.getOrElseUpdate(
            (accountType, permissions, canCreateLibraries), {
              val account = testContext.persistUser(
                Some(testContext.makeUser().copy(accountType = accountType, canCreateLibraries = canCreateLibraries)))
              if (accountType != AccountType.Admin) testContext.grant(account, library, permissions)
              cookiesOf(host, account)
            }
          )

        // A User holding every Permission but `anyOf`, and one holding each of them alone
        def holding(anyOf: Set[Permission]): List[(AccountType, Permissions, Boolean)] =
          (AccountType.User, Permissions(Permissions.all.mask & ~Permissions.of(anyOf.toSeq*).mask), false) ::
            anyOf.toList.map(permission => (AccountType.User, Permissions.of(permission), false))

        for (row <- table) withClue(s"[${row.method} ${row.path}] ") {
          val holders: List[(AccountType, Permissions, Boolean)] = row.access match {
            case Access.Holder(anyOf) => holding(anyOf)
            case Access.HolderInRoute(anyOf, _) => holding(anyOf)
            case Access.AccountCreator => holding(Access.creates)
            case _ => Nil
          }
          val callers = List(
            (AccountType.Admin, Permissions.all, false),
            (AccountType.Guest, Permissions.none, false),
            (AccountType.User, Permissions.none, false),
            (AccountType.User, Permissions.all, false),
            (AccountType.User, Permissions.all, true)
          ) ++ holders

          for ((accountType, permissions, canCreateLibraries) <- callers)
            withClue(s"as a $accountType holding $permissions${if (canCreateLibraries) " with the flag" else ""}: ") {
              val values = pathParam.findAllMatchIn(row.path).map(_.group(1) -> UUID.randomUUID.toString).toMap
              val cookies = session(accountType, permissions, canCreateLibraries)
              val status = statusOf(host, row, repoId, values, cookies)
              (status == 403) shouldBe !row.access.allows(accountType, permissions, canCreateLibraries)
              // A logout has ended the session, so the account's next request takes a new one
              if (row.path.endsWith("/logout")) sessions.remove((accountType, permissions, canCreateLibraries))
            }
        }
    }
  }

  test("An account with no grant in a Library gets 404 from every route for that Library") {

    /**
     * Setup:
     *
     * A Library, and a User logged in who holds every Permission in another Library and no grant in this one.
     *
     * Assertions:
     *
     * Every route whose path names a Library answers the User's request in this Library with a 404, as for a Library that does
     * not exist, whatever Permission the route needs.
     */
    val library = testContext.persistRepository()
    val elsewhere = testContext.persistRepository()
    val stranger = testContext.persistUser()
    testContext.grant(stranger, elsewhere)

    withServer(App) {
      host =>
        val cookies = cookiesOf(host, stranger)
        for (row <- table if row.path.contains(LIBRARY_PATH)) withClue(s"[${row.method} ${row.path}]: ") {
          val values = pathParam.findAllMatchIn(row.path).map(_.group(1) -> UUID.randomUUID.toString).toMap
          statusOf(host, row, library.persistedId, values, cookies) shouldBe 404
        }
    }
  }

  /**
   * The `my*` rows in the user's repository, and a row of every kind a route takes an ID of in their other repository, each named
   * with `MARK`. The context is the user's repository again when it returns.
   */
  private def fixtures(mine: Repository): Fixtures = {
    val myAsset = testContext.insertAsset(testContext.makeAsset(repository = Some(mine)))
    val myFolder = testApp.service.folder.add("Mine")
    val myAlbum = testApp.service.album.add("Mine")
    val myLocation = testApp.service.location.addLocation("Mine", 1.0, 1.0)
    val myPerson = testApp.service.person.addPerson(Person())
    val myFace = testContext.addTestFace(myPerson, myAsset, TestContext.unitVector(1))
    val myCustomField = testApp.service.customField.add("Mine", CustomFieldType.Keyword)

    // The user's too: the foreign IDs are refused by the scoping of the Library in the path, not by the login's gate
    val theirs = testContext.persistRepository()
    testContext.grant(testContext.user, theirs)
    testApp.service.repository.switchContextToRepository(theirs)
    val asset = testContext.persistAsset(repository = Some(theirs))
    testContext.setAssetCoordinates(asset.persistedId, 48.8566, 2.3522)
    val folder = testApp.service.folder.add(s"$MARK folder")
    val album = testApp.service.album.add(s"$MARK album")
    testApp.service.album.addAssets(album.persistedId, Set(asset.persistedId))
    val category = testApp.service.location.addCategory(s"$MARK category")
    val location = testApp.service.location.addLocation(s"$MARK place", 48.8566, 2.3522, Some(category.persistedId))
    testApp.service.location.setLocation(location.persistedId, Set(asset.persistedId))
    val person = testApp.service.person.addPerson(Person(name = Some(s"$MARK Eve")))
    val face = testContext.addTestFace(person, asset, TestContext.unitVector(2), withFiles = true)
    val frames = List.fill(2)(testContext.insertAsset(testContext.makeAsset(repository = Some(theirs), isTriaged = true)))
    val sequence = UUID.randomUUID.toString
    testContext.setAssetSequence(frames, sequence)
    val recycled = testContext.insertAsset(testContext.makeAsset(repository = Some(theirs)))
    testApp.service.library.recycleAssets(Set(recycled.persistedId))
    val anImport = testApp.service.imports.open(ImportSource.Upload, name = Some(s"$MARK upload"))
    // Written through the DAO, on a nonexistent path, and paused: the server's own scans leave its row as it is
    val watchFolder = testApp.txManager.withTransaction {
      testApp.DAO.watchFolder.add(
        WatchFolder(
          name = s"$MARK watch",
          path = s"/nonexistent/$MARK-${UUID.randomUUID}",
          isPaused = true,
          accountId = testContext.user.persistedId))
    }
    // Paused as well, on a directory of its own
    val owner = testContext.persistAdmin()
    val externalFolder = RequestContext.account.withValue(Some(owner))(addExternalFolder(s"$MARK archive"))
    val customField = testContext.addFieldWithPresets(s"$MARK field", CustomFieldType.Keyword, isMultiple = true, s"$MARK preset")
    testApp.service.customFieldValue.add(Set(asset.persistedId), customField, Seq(s"$MARK preset"))
    testApp.service.externalFolder.pause(externalFolder.persistedId)
    testApp.service.repository.switchContextToRepository(mine)

    Fixtures(
      mine = mine,
      theirs = theirs,
      myAsset = myAsset.persistedId,
      myRootFolder = mine.rootFolderId,
      myFolder = myFolder.persistedId,
      myAlbum = myAlbum.persistedId,
      myLocation = myLocation.persistedId,
      myPerson = myPerson.persistedId,
      myFace = myFace.persistedId,
      myCustomField = myCustomField.persistedId,
      asset = asset.persistedId,
      assetFileName = asset.fileName,
      frames = frames.map(_.persistedId),
      recycled = recycled.persistedId,
      folder = folder.persistedId,
      album = album.persistedId,
      location = location.persistedId,
      category = category.persistedId,
      person = person.persistedId,
      face = face.persistedId,
      sequence = sequence,
      anImport = anImport.persistedId,
      watchFolder = watchFolder.persistedId,
      externalFolder = externalFolder.persistedId,
      customField = customField
    )
  }

  private val uuid: Regex = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}".r

  /** A 404's message is written for people, so it repeats no ID that the request sent */
  private def notRepeatingIds(probe: Probe, response: requests.Response): Unit =
    if (response.statusCode == 404) {
      val text = response.text()
      for (id <- uuid.findAllIn(probe.sent)) (text should not).include(id)
    }

  test("Every route treats IDs from another Library as unknown and neither discloses nor changes anything") {

    /**
     * Setup:
     *
     * A logged-in User holding every Permission in their repository, with an asset, a folder, an album, a Location and a Person
     * with a Face, and in a second repository holding a row of every kind a route takes an ID of, each named with a mark.
     *
     * Assertions:
     *
     * Through the first repository, every probe answers the second repository's IDs with the table's status, a 404 unless the row
     * says why, and answers IDs that do not exist the same way. No answer carries the mark, the imported asset's file name, or an
     * ID of the second repository the request did not send, and no 404 repeats an ID the request sent. No row of either
     * repository changes.
     *
     * Edge cases:
     *
     * The rows that expect another status by design: a dialog's form with a field error, a batch operation or Curation's
     * selection that leaves out the foreign assets, a search, map, panel or Sequence where a foreign ID matches nothing, as it
     * does in a Batch op on a whole search, among its Exclusions too, and in its dialog, a Batch op on picked assets and its
     * dialog, which take none of them, a folder move to a foreign parent (400), and pages that do not read the ID.
     */
    val mine = testApp.service.repository.getById(loginAs(AccountType.User, Permissions.all))

    withServer(App) {
      host =>
        val fx = fixtures(mine)
        val mineBefore = testContext.rowsOf(fx.mine)
        val theirsBefore = testContext.rowsOf(fx.theirs)
        val unknown = fx.unknown

        for (row <- table) row.ids match {
          case Ids.Probed(probes) =>
            for ((probe, unknownProbe) <- probes(fx).zip(probes(unknown))) {
              withClue(s"[${row.method} ${row.path}] [${probe.sent}]: ") {
                val response = send(host, row, probe, mine.persistedId, testContext.cookies)
                response.statusCode shouldBe probe.status
                val text = response.text()
                (text should not).include(MARK)
                (text should not).include(fx.assetFileName)
                for (id <- fx.theirIds if !probe.sent.contains(id)) (text should not).include(id)
                notRepeatingIds(probe, response)

                testContext.rowsOf(fx.mine) shouldBe mineBefore
                testContext.rowsOf(fx.theirs) shouldBe theirsBefore
              }
              withClue(s"[${row.method} ${row.path}] unknown [${unknownProbe.sent}]: ") {
                val response = send(host, row, unknownProbe, mine.persistedId, testContext.cookies)
                response.statusCode shouldBe probe.status
                notRepeatingIds(unknownProbe, response)
                testContext.rowsOf(fx.mine) shouldBe mineBefore
              }
            }
          case _ =>
        }
    }
  }

  /**
   * Two Recoverable assets of an External folder of the context repository, as a removal leaves them, the first with a Face of a
   * Person with its crop. In the probes of `fx` to the context repository, their IDs replace those of the other repository's
   * asset, recycled asset and frames, and the Face replaces its Face; the other IDs are unknown ones.
   */
  private def recoverableIn(fx: Fixtures): Fixtures = {
    val externalFolder = addExternalFolder("Archive")
    val List(first, second) = List.fill(2)(addExternalAsset(externalFolder)): @unchecked
    val person = testApp.service.person.addPerson(Person())
    val face = testContext.addTestFace(person, first, TestContext.unitVector(3), withFiles = true)
    // Paused, so that no scan of the server's finds the files again while the probes compare the rows
    testApp.service.externalFolder.pause(externalFolder.persistedId)
    val assetIds = Set(first.persistedId, second.persistedId)
    val files = testContext.externalMemory(externalFolder).filter(_.assetId.exists(assetIds.contains)).map(_.persistedId)
    testApp.service.externalAsset.removeExternalAssets(externalFolder.persistedId)(assetIds)(
      _ => testApp.DAO.externalFile.forget(files.toSet))
    fx.unknown.copy(
      asset = first.persistedId,
      assetFileName = first.fileName,
      recycled = second.persistedId,
      frames = List(first.persistedId, second.persistedId),
      face = face.persistedId
    )
  }

  test("Every route treats Recoverable asset IDs as unknown and neither discloses nor changes anything") {

    /**
     * Setup:
     *
     * A logged-in User holding every Permission in their repository, as above, which also holds two Recoverable assets of an
     * External folder, the first with a Face with its crop.
     *
     * Assertions:
     *
     * Every probe sends the Recoverable assets' IDs where it sends an asset's, and the Face's where it sends a Face's, and is
     * answered with the table's status, as it is for IDs that do not exist: Asset detail, its Preview, original and Face crop,
     * its versions, its Faces, its restore. No answer carries the first one's file name, or an ID of either that the request did
     * not send, and no row of the repository changes.
     */
    val mine = testApp.service.repository.getById(loginAs(AccountType.User, Permissions.all))

    withServer(App) {
      host =>
        val fx = recoverableIn(fixtures(mine))
        val recoverableIds = (fx.asset :: fx.face :: fx.frames).distinct
        val before = testContext.rowsOf(fx.mine)

        for (row <- table) row.ids match {
          case Ids.Probed(probes) =>
            for (probe <- probes(fx)) withClue(s"[${row.method} ${row.path}] [${probe.sent}]: ") {
              val response = send(host, row, probe, mine.persistedId, testContext.cookies)
              response.statusCode shouldBe probe.status
              val text = response.text()
              (text should not).include(fx.assetFileName)
              for (id <- recoverableIds if !probe.sent.contains(id)) (text should not).include(id)
              testContext.rowsOf(fx.mine) shouldBe before
            }
          case _ =>
        }
    }
  }
}

object RouteTableTests {

  /** A parameter or field that names a row: `id`, or a name ending in `Id`, or `Ids` for a list of them */
  private def isIdName(name: String): Boolean = name == "id" || name.endsWith("Id") || name.endsWith("Ids")

  /** A member of a controller's source, a method or a field, and the controller class it is in */
  private case class Member(name: String, owner: Option[String], tree: Tree)

  private lazy val sourceRoot: Path = Paths.get(sys.env("ALTITUDE_SOURCE_DIR")).resolve("altitude/core")

  private def parse(path: Path): Tree =
    dialects.Scala3(Input.VirtualFile(path.toString, Files.readString(path))).parse[Source].get

  private def ancestors(tree: Tree): List[Tree] =
    Iterator.iterate(tree.parent)(_.flatMap(_.parent)).takeWhile(_.isDefined).flatten.toList

  /** The string constants of `Api` by their path, `Api.Field.Album.ALBUM_ID` being `List("Api", "Field", "Album", "ALBUM_ID")` */
  private lazy val apiConstants: Map[List[String], String] =
    parse(sourceRoot.resolve("Api.scala"))
      .collect {
        case value: Defn.Val =>
          val objects = ancestors(value).collect { case obj: Defn.Object => obj.name.value }.reverse
          (value.pats, value.rhs) match {
            case (List(name: Pat.Var), Lit.String(constant)) => Some((objects :+ name.name.value) -> constant)
            case _ => None
          }
      }
      .flatten
      .toMap

  /** A member of a class or an object: a method or a field defined in its body, not in another member */
  private def isMember(tree: Tree): Boolean =
    ancestors(tree).find(t => t.is[Template] || t.is[Defn.Def] || t.is[Defn.Val] || t.is[Term]).exists(_.is[Template])

  private def membersOf(tree: Tree): List[Member] = {
    def owner(member: Tree) = ancestors(member).collectFirst { case cls: Defn.Class => cls.name.value }
    tree.collect {
      case method: Defn.Def if isMember(method) => List(Member(method.name.value, owner(method), method))
      case field: Defn.Val if isMember(field) =>
        field.pats.collect { case name: Pat.Var => Member(name.name.value, owner(field), field) }
    }.flatten
  }

  /** Every member of the sources under `routes`, which a controller's method may reach */
  private lazy val routeMembers: List[Member] = {
    val walk = Files.walk(sourceRoot.resolve("routes"))
    try
      walk.iterator.asScala
        .filter(path => Files.isRegularFile(path) && path.toString.endsWith(".scala"))
        .toList
        .flatMap(path => membersOf(parse(path)))
    finally walk.close()
  }

  /** The names of a select chain such as `Api.Field.Album.ALBUM_ID`, none for one that does not start from a name */
  private def selectPath(term: Term): Option[List[String]] = term match {
    case Term.Name(name) => Some(List(name))
    case Term.Select(qual, Term.Name(name)) => selectPath(qual).map(_ :+ name)
    case _ => None
  }

  /**
   * The ID-shaped `Api.Field` values the controller's method names, in its body and in every member of the controller,
   * `BaseController` or an object under `routes` that it reaches by name, transitively. A field aliasing part of `Api` (`private
   * val fields = Api.Field.Curation`) is followed, as the alias of the class or object that names it. Reading by name
   * over-approximates, so a field the route names without acting on it is one its row says it ignores.
   */
  def idFieldsOf(controller: String, method: String): Set[String] = {
    val members = routeMembers.filter(member => member.owner.forall(Set(controller, "BaseController").contains))
    val byName = members.groupBy(_.name)
    // Keyed by the owner too: controllers and their companion objects each name their own alias `fields`
    val aliases: Map[(Option[String], String), List[String]] = members.flatMap {
      case Member(name, owner, field: Defn.Val) =>
        selectPath(field.rhs).filter(path => path.headOption.contains("Api")).map((owner, name) -> _)
      case _ => None
    }.toMap

    // An alias is the one of the class or object the naming member is in, else the controller's, else `BaseController`'s or
    // an object's. Any other order would let another owner's alias of the same name stand in, by the order the files are read
    def resolve(owner: Option[String])(path: List[String]): Option[String] = {
      val owners = List(owner, Some(controller), Some("BaseController"), None).distinct
      val alias = owners.flatMap(from => aliases.get((from, path.head))).headOption
      apiConstants.get(alias.fold(path)(_ ++ path.tail))
    }

    @tailrec
    def reached(pending: List[Member], seen: Set[Member]): Set[Member] = pending match {
      case Nil => seen
      case member :: rest if seen.contains(member) => reached(rest, seen)
      case member :: rest =>
        val names = member.tree.collect { case name: Term.Name => name.value }.toSet
        reached(rest ++ names.toList.flatMap(byName.getOrElse(_, Nil)), seen + member)
    }

    val start = members.filter(member => member.name == method && member.owner.contains(controller))
    require(start.nonEmpty, s"No method $method in $controller")
    reached(start, Set.empty)
      .flatMap {
        member => member.tree.collect { case select: Term.Select => selectPath(select).flatMap(resolve(member.owner)) }.flatten
      }
      .filter(isIdName)
  }
}
