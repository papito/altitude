package altitude.core

object Const:

  /** CONFIGURATION */
  object Conf:
    val TEST_DIR = "test.dir"
    val SERVER_HOST = "server.host"
    val SERVER_PORT = "server.port"
    val SERVER_SECURE_COOKIES = "server.secure_cookies"
    val FS_DATA_DIR = "fs.data.dir"
    val OBJECT_STORES = "storage.object_stores"
    val DB_ENGINE = "db.engine"
    val POSTGRES_USER = "db.postgres.user"
    val POSTGRES_PASSWORD = "db.postgres.password"
    val POSTGRES_URL = "db.postgres.url"
    val POSTGRES_POOL_SIZE = "db.postgres.pool_size"
    val POSTGRES_OPTIONS = "db.postgres.options"
    val REL_SQLITE_DB_PATH = "db.sqlite.rel_db_path"
    val SQLITE_URL = "db.sqlite.url"
    val SQLITE_READ_POOL_SIZE = "db.sqlite.read_pool_size"
    val SQLITE_WRITE_CONNECTION_TIMEOUT = "db.sqlite.write_connection_timeout"
    val DB_POOL_LEAK_DETECTION_THRESHOLD = "db.pool.leak_detection_threshold"

    val FACE_DEBUG_ENABLED = "face.debug.enabled"

    // Off, nothing new comes into any Library (`Altitude.isImportEnabled`)
    val IMPORT_ENABLED = "import.enabled"

    // Caps the `import.parallelism` Setting, for an operator who ships a config but never logs in (`util.ImportParallelism`)
    val IMPORT_PARALLELISM_MAX = "import.parallelism.max"

    // The root of the model files; empty is the per-user cache
    val MODELS_DIR = "models.dir"

    // DEV-only: when both are set, unauthenticated requests log in as this user
    val DEV_USER = "dev.user"
    val DEV_PASSWORD = "dev.password"
    // DEV-only: explain each new query once, into sql-debug.log
    val DEV_SQL_EXPLAIN = "dev.sql_explain"
    // DEV-only: a pipeline queue whose stream fails restarts it after a backoff
    val DEV_RESTART_PIPELINE = "dev.restart_pipeline"

  object FaceRecognition:
    val MIN_FACES_THRESHOLD = 3

  object Sequence:
    // Undated frames have no capture time to bound the candidate scan. The cap bounds embedding reads while import completion
    // holds the Sequence lock or SQLite write connection.
    val UNDATED_CANDIDATES = 10000

  object Stack:
    // The most assets of one Stack, so that a dialog, a step in Asset detail and an operation's answer can name every one
    val MAX_ASSETS = 500

  object Curation:
    // With fewer frames left there is no Curation set, and a Sequence is not in the queue
    val MIN_FRAMES = 2
    // The most IDs a selection opens Curation on: one fragment reads every frame's Faces and memberships
    val MAX_SELECTION = 100
    // The most frames of a Sequence a set reads, first in capture order, for the same cost: Sequences chain transitively, so a
    // static 1 s time-lapse is one Sequence of any length
    val MAX_SEQUENCE_FRAMES = 100
    // The most IDs a resolve (its Picks and the frames to recycle) or a Curation recycling names: no set holds more, and the cap
    // keeps the work of a write small, as `WRITE_LIMIT` cuts short no statement under way on SQLite
    val MAX_SET_FRAMES: Int = Math.max(MAX_SELECTION, MAX_SEQUENCE_FRAMES)
    // How long an outcome's Undo can be taken back: Curation holds it while open, and one held past this is refused
    val UNDO_LIFETIME: java.time.Duration = java.time.Duration.ofDays(1)
    // Keep this below the client's `Const.http.requestTimeoutMs` so Curation receives a timeout before the browser abandons the
    // request.
    val WRITE_LIMIT: java.time.Duration = java.time.Duration.ofSeconds(45)

  object Undo:
    // Of an account in a Library. As many as the snackbar keeps messages: keep in sync with `MAX_KEPT` in
    // `static/js/common/snackbar.js`
    val MAX_CHANGES = 3
    // The server never learns that a message has gone, so without a limit it would keep the last changes until a restart
    val LIFETIME: java.time.Duration = java.time.Duration.ofHours(1)
    // An Undo keeps the former values of Custom fields in memory. A change with more text than this has none
    val MAX_FORMER_CHARACTERS = 20_000_000L

  object Edit:
    // The Display image's longest edge, at most; a smaller edited image keeps its own size
    val DISPLAY_LONG_EDGE = 3840
    // WebP quality on the encoder's 0–100 scale.
    val DISPLAY_WEBP_QUALITY = 90
    // JPEG quality, on the encoder's 0–100 scale, of an edited photo in an Export
    val EXPORT_JPEG_QUALITY = 95
    // An Edit's render is queued this long after its last save; each save restarts the wait
    val RENDER_DEBOUNCE_MS = 1500

  object Export:
    // The most assets an Export downloads as separate files, each a download of its own to the browser
    val MAX_SEPARATE_FILES = 25

  object AssetView:
    val PREVIEW_BOX_PIXELS = 200
    // The encoder's separate alpha quality defaults to 100, preserving transparent padding.
    val PREVIEW_WEBP_QUALITY = 80

  object DbEngineName:
    val SQLITE = "sqlite"
    val POSTGRES = "postgres"

    /** What a person knows the engine by */
    def displayName(engine: String): String = if engine == SQLITE then "SQLite" else "PostgreSQL"

  object StorageEngineName:
    val FS = "fs"
    val S3 = "s3"

  object Search:
    val DEFAULT_RPP = 50
    // A flat page holds full asset rows, and a grouped one a count per group. Its client copy is `Const.search.maxRpp` in
    // static/js/constants.js
    val MAX_RPP = 500

    // A first page's total counts matches up to this many, past which it shows as a lower bound. It also bounds the Describe
    // result limit Setting, so a Describe search's total is always exact
    val TOTAL_CAP = 10000

    // A Search text group with at most this many hits is answered from them; one with more is matched over the whole library
    val TEXT_PROBE_LIMIT = 5000

    val SORT_FIELDS: Set[String] = Set(
      FieldConst.Asset.ORIGINAL_CREATED_AT,
      FieldConst.CREATED_AT,
      FieldConst.UPDATED_AT,
      FieldConst.Asset.FILENAME,
      FieldConst.Asset.SIZE_BYTES,
      FieldConst.Asset.AREA_SIZE
    )

    // How well an asset matches the Search text, best first. The whole `sort` value, with no direction digit.
    val SORT_RELEVANCE = "relevance"

    // How much a still image looks like the description, most alike first: the whole `sort` value, a Describe search's
    // default, and refused without a description
    val SORT_SIMILARITY = "similarity"

    // Its client copy is `Const.search.maxDescriptionLength` in static/js/constants.js
    val MAX_DESCRIPTION_LENGTH = 300

    // Up to this many matches, a Describe search on PostgreSQL ranks each embedding exactly; past it, it ranks through the
    // vector index with its filters applied during the scan. An unmeasured estimate for a million embedded assets: an index
    // visit costs ~14 µs (a full scan ~14 s), and filling 1,000 results from filters leaving n assets visits ~10^9 / n rows over
    // a ~0.2 s base; an exact rank costs ~5 µs an embedding. They cross near 75,000, ~0.4 s each. The deciding count, which
    // reads up to one past this many matches, is not measured either.
    val DESCRIBE_EXACT_LIMIT = 75000

    // The most options an advanced search combobox is offered for the text typed so far
    val MAX_FILTER_OPTIONS = 50

    // The most assets one request for rows of cells names, so an answer holds no more rows than the largest page holds cells;
    // the client asks for more in batches (`Const.search.maxRowAssets`)
    val MAX_ROW_ASSETS: Int = MAX_RPP

    object Layout:
      val GRID = "grid"
      val MAP = "map"

    object View:
      // Matches `Const.views.repository` in static/js/constants.js; the client sends it verbatim
      val DEFAULT = "repository"
      val TRIAGE = "triage"
      val TRASHBIN = "trashbin"

  // The Import history and an expanded Import's files: how many each shows at first and adds per step, the most each shows,
  // and the IDs of an Import's elements, which the status feed and the page's script address
  object ImportHistory:
    val IMPORTS_STEP = 20
    val MAX_IMPORTS = 500
    val FILES_STEP = 50
    val MAX_FILES = 500

    def statusId(importId: String): String = s"importStatus-$importId"
    def titleId(importId: String): String = s"importTitle-$importId"
    def filesId(importId: String): String = s"importFiles-$importId"
    def fileListId(importId: String): String = s"importFileList-$importId"

  object ExternalHistory:
    // The entries of a page of it. A page is read from the last entry of the one before, however many there are, so each costs
    // the entries it shows: as many as an Admin reads through at a time, and few enough to render
    val ENTRIES_PAGE = 500
    // The files of an entry on a page. A page is read from the last file of the one before, however many there are, so a file's
    // Purge now is reachable on any page
    val FILES_PAGE = 50

    // The control that opens an entry's files, by which a dialog that comes back with the entry open puts the focus on it, and
    // the entry itself, which has the focus in its place where it lists no files
    def filesId(entryId: String): String = s"externalHistoryFiles-$entryId"
    def entryElementId(entryId: String): String = s"externalHistoryEntry-$entryId"

  object ScannedDirectory:
    // The longest path of such a directory and of a file under it, in UTF-8 bytes, that their indexes take on PostgreSQL. A btree
    // row holds at most 2704 bytes: `watch_folder_file_01` spends 8 on the row's header, 40 on the Watch folder's ID (37 and its
    // padding) and 4 on the path's length, leaving 2652 for `rel_path`, as `external_folder_01` does for `path` beside the
    // Library's ID; `external_history_file_01` spends 37 more on a file's ID after the path, leaving 2615;
    // `import_watch_folder.path`'s index leaves 2692. The index's compression is no bound to rely on, so the cap leaves a margin
    // below them all.
    val MAX_PATH_BYTES = 2600

    // Why a scan of a paused one does not start, when no reason is stored
    val PAUSED = "Paused"
    // Why one is paused for its owner, who must be an active Admin
    val OWNER_DEACTIVATED = "its owner was deactivated"
    val OWNER_DEMOTED = "its owner is no longer an Admin"
    // Why none of a Library whose Object store cannot be reached is scanned. For the log alone: it is no status of one
    val FILES_UNREACHABLE = "the Library's files cannot be reached"
    val PATH_MISSING = "the path does not exist"
    val PATH_NOT_DIRECTORY = "the path is not a directory"
    val PATH_UNREADABLE = "the path is not readable"
    val PATH_OVERLAPS_DATA = "the path overlaps a directory where the app keeps its own files"
    val PATH_HOLDS_DATA = "this path contains a directory used by Altitude (%s)"

    def statusWords(reason: String): String = reason match
      case PATH_OVERLAPS_DATA => "this path overlaps a directory used by Altitude"
      case other => other

    // The directories a scan could not read and went past: the one, or how many and the first
    val DIRECTORY_UNREADABLE = "Altitude could not read %s. The rest of the scan continued"
    val DIRECTORIES_UNREADABLE = "Altitude skipped %d unreadable directories. The first was %s"
    // The files a scan skipped for a path too long to remember: the one, or how many and the first, shortened to
    // SHOWN_PATH_LENGTH characters
    val PATH_TOO_LONG = "Altitude skipped %2$s because its path exceeds %1$d bytes"
    val PATHS_TOO_LONG = "Altitude skipped %d files with paths longer than %d bytes. The first affected file was %s"
    val SHOWN_PATH_LENGTH = 100
    // The files a scan skipped for a name that reads as another file's (bytes no text in the JVM's file name encoding): the one,
    // or how many and the first, by its path's bytes percent-encoded
    val NAME_READS_AS_ANOTHER = "Altitude skipped %s because its name conflicts with another file’s name"
    val NAMES_READ_AS_OTHERS =
      "Altitude skipped %d files because their names conflict with other file names. The first affected file was %s"

    // A scan reads a file only when an earlier scan, at least this long before, saw the same size and modified time. A shorter
    // rest would take a file a slow copy is still writing. Far shorter than the scan interval, so two scheduled scans always span
    // it, and manual scans in quick succession cannot shorten it
    val REST_SECONDS = 5
    val REST: java.time.Duration = java.time.Duration.ofSeconds(REST_SECONDS)
    // How many times in all a file whose import fails is read before it is parked
    val MAX_ATTEMPTS = 3
    val UNREADABLE_FILE = "Cannot read the file"

  object WatchFolder:
    // The days a file absent from its directory stays remembered when the Import history is kept forever
    // (`import.history.days` at 0); otherwise it stays as long as an Import does
    val FORGET_AFTER_DAYS = 30
    // How long a file has been there before a listing of an External folder's directory says whether that has it, so that it may
    // be deleted (`WatchFolderService`)
    val REST_TO_DELETE_SECONDS = 90
    export ScannedDirectory.*
    // Why a Watch folder alone is paused, as its card shows it
    val DESTINATION_LOST = "destination folder is in the Trash"
    val SERVER_RESTORED = "the server was restored from a Backup"
    // Why a Watch folder's directory alone is unavailable, as its card shows it
    val PATH_UNWRITABLE = "the path is not writable, so imported files cannot be deleted"
    // Why a Watch folder whose directory overlaps another's is unavailable. Which one it is is not said, here or of an External
    // folder: the reason is shown to every holder of Import, and the other may be of a Library they cannot open
    val PATH_OVERLAPS = "the path overlaps another Watch folder"

    def menuButtonId(watchFolderId: String): String = s"watchFolderMenuBtn-$watchFolderId"
    def menuId(watchFolderId: String): String = s"watchFolderMenu-$watchFolderId"

  object ExternalFolder:
    export ScannedDirectory.*
    // Why a Watch folder whose directory overlaps an External folder's is unavailable
    val PATH_OVERLAPS = "the path overlaps an External folder"
    // Why an External folder is unavailable whose directory overlaps a Watch folder's, or another External folder's
    val PATH_OVERLAPS_WATCH_FOLDER = "the path overlaps a Watch folder"
    val PATH_OVERLAPS_ANOTHER = "the path overlaps another External folder"
    val DIRECTORY_EMPTIED = "this directory used to contain files but is now empty. Check that the drive is mounted"
    // A file is taken for gone once two scans at least this many seconds apart, with no gap in the scans between them, have found
    // it so. A program that saves a file may delete it first, and a network mount may list a directory as it was for a while after
    // it changed, so that a file which moved is for that long at neither path. It is as long as a file rests that a Watch folder
    // is to delete, for the same mounts
    val GONE_REST_SECONDS = WatchFolder.REST_TO_DELETE_SECONDS
    // For how long a file that is gone may wait for files that could be it and are not read yet, or for a directory that may have
    // it and cannot be read, before an Admin is asked
    val DOUBT_HOURS = 24
    // For how long what the scans removed unasked counts with what is gone, for an Admin to be asked
    val REMOVALS_COUNT_HOURS = 24
    val SHOWN_GONE = 20
    // Why it cannot be told which files are in one's directory: the listing of it failed, gets no further, or finds it changed
    // each time; it has no file; or it, or a directory in it, has none of the files it had, as where a volume is mounted that is
    // away or another one's
    val NOT_LISTED_WHOLE = "it could not be listed whole: %s"
    val NO_ANSWER = "it does not answer"
    val CHANGES_MEANWHILE = "it changes while it is listed"
    val NO_FILES = "it has no file: its volume may not be mounted"
    val FILES_LOST = "it, or a directory in it, has none of the files it had: a volume may not be mounted there"
    // Why it cannot be told of one file: one like it is no longer where it was, an entry has its name that cannot be looked into,
    // or a mount may not show yet what is so new
    val FILE_LOST = "it had a file like it, which is not where it was"
    val ENTRY_CLOSED = "it has an entry of its name that cannot be looked into, such as a link"
    val FILE_TOO_NEW = "the file is so new that it may not show it yet"
    // What the note of a scan says of assets whose files changed into something that cannot be read: each is as it was
    val ORIGINAL_GIVEN_UP = "the file at %s has changed and can no longer be read as an image or video"
    val ORIGINALS_GIVEN_UP = "Altitude could no longer read %d changed files as images or videos. The first affected file was %s"
    // The same of assets whose files have become copies of other assets', and of those that a link or an empty file covers
    val ORIGINAL_COPIED = "the file at %s now duplicates another asset. The existing asset remains unchanged"
    val ORIGINALS_COPIED =
      "%d changed files now duplicate other assets. The existing assets remain unchanged. The first affected file was %s"
    val ORIGINAL_COVERED = "Altitude skipped %s because the file is empty or accessed through a symbolic link"
    val ORIGINALS_COVERED =
      "Altitude skipped %d files because they were empty or accessed through symbolic links. The first affected file was %s"
    // Why a file stays on a Removal hold though an Admin has asked for the removal of what it holds
    val KEPT_UNTOLD =
      "Altitude could not verify this file. The file or a parent directory may be unreadable or a symbolic link, or the file may be empty."
    val KEPT_UNREAD = "Altitude has not yet read a possible match at %s."
    val KEPT_FOUND = "Matching file at %s. Couldn’t link it to this asset."
    val KEPT_CLOSED = "This file may have moved to an unreadable directory at %s."
    // Why a file failed whose name the server cannot spell as it is on the disk, so that nothing would find it again by its path
    val UNREADABLE_NAME = "Cannot read the file's name"

  /** The shared nav's entries, by the key a page marks its own entry with: the main page's three views, then a page each */
  object NavEntry:
    val BROWSE: String = Search.View.DEFAULT
    val TRIAGE: String = Search.View.TRIAGE
    val TRASH: String = Search.View.TRASHBIN
    val IMPORT = "import"
    val DEFAULTS = "defaults"
    val LIBRARY_OVERRIDES = "library-overrides"
    val BACKUP = "backup"
    val STATISTICS = "statistics"
    val PREFERENCES = "preferences"
    val USERS = "users"
    val CUSTOM_FIELDS = "custom-fields"
    val STYLE_GUIDE = "style-guide"

    /** The settings pages, which the nav's Settings menu lists */
    val SETTINGS_PAGES: Set[String] = Set(DEFAULTS, LIBRARY_OVERRIDES, STATISTICS, CUSTOM_FIELDS, BACKUP, PREFERENCES)

  /**
   * The MDC keys of a request's log lines. The logback patterns read them (`%X{REQUEST_ID}`, `%X{USER}`) and the JSON format
   * writes them in its `mdc` object.
   */
  object LogContext:
    /** A random ID per request, which `decorators.requestResponseLogger` sets */
    val REQUEST_ID = "REQUEST_ID"

    /** The ID of the request's account, never its name, username or email address: `UserService.switchContextToUser` sets it */
    val USER = "USER"

  object Security:
    val MEMBER_ME_COOKIE_EXPIRATION_DAYS = 7

  object DataStore:
    val CONTENT = "content"
    val PREVIEW = "preview"
    val DISPLAY = "display"
    val FILE = "file"
    val FILES = "files"
    val FACE = "face"
    val FACES = "faces"
    val REPOSITORIES = "repositories"
    val STAGING = "staging"
    val MODELS = "models"

  /** The People tab's buckets; a listing is the union of the buckets asked for */
  object PeopleBucket:
    val MATCHED = "matched"
    val UNMATCHED = "unmatched"
    val HIDDEN = "hidden"
    val ALL: Set[String] = Set(MATCHED, UNMATCHED, HIDDEN)

  /** The People tab's two panes, as the browser names them (`Const.people.panes` in constants.js) */
  object PeoplePane:
    val MAIN = "main"
    val DUPLICATE = "duplicate"
    val ALL: Set[String] = Set(MAIN, DUPLICATE)

  /** MESSAGES */
  object Msg:

    object Err:
      val VALUE_REQUIRED = "This field is required"
      val ASSET_SELECTION_REQUIRED = "Select at least one asset."
      val VALUE_TOO_LONG = "Use no more than %s characters"
      val VALUE_TOO_SHORT = "Use at least %s characters"
      // A name within its length whose name key passes `NameKey.MAX_KEY_BYTES`: NFKC expands compatibility characters
      val NAME_KEY_TOO_LONG = "Enter a shorter value."
      val VALUE_NOT_AN_EMAIL = "Enter a valid email address"
      val VALUE_NOT_A_UUID = "This is not a valid UUID"
      val VALIDATION_ERROR = "Validation error"
      val VALIDATION_ERRORS = "There are validation errors in: %s"
      val EMPTY_REQUEST_BODY = "Empty request body"
      // A choice that no form offers, or none where the field needs one
      val CHOICE_UNKNOWN = "Choose one of the options"
      val TIME_INVALID = "Enter a time, such as 03:00"
      val DATE_INVALID = "Enter a date, such as 2024-06-01"
      val NUMBER_INVALID = "Enter a number in decimal notation, such as 0.001"
      val NUMBER_TOO_LONG = "Use no more than %s digits"
      val URL_INVALID = "Use an HTTP or HTTPS URL."
      // A text of several lines, which keeps its tabs and line breaks
      val TEXT_CONTROL_CHARACTERS = "Remove control characters."
      val INCORRECT_VALUE_TYPE = "Incorrect value type"
      val PASSWORDS_DO_NOT_MATCH = "Passwords do not match"
      // A Setup submission to an instance set up already, refused by the server's flag or by the system row
      val ALREADY_INITIALIZED = "Altitude is already set up. Log in instead."
      // `User.validUsername`; the bounds are Api.Constraints.MIN_/MAX_USERNAME_LENGTH
      val USERNAME_RULE = "Use 3 to 32 letters, digits, dots, underscores or hyphens"
      val LIBRARY_REQUIRED = "Choose at least one Library"
      val ACCOUNT_TYPE_REQUIRED = "Choose an account type"
      val EMAIL_TAKEN = "Another account has this email address"
      val USERNAME_TAKEN = "Another account has this username"
      val PASSWORD_LENGTH = "Use %s to %s characters"
      val WRONG_PASSWORD = "The current password is incorrect"
      // Any refused login: it never says whether the login is unknown, the password wrong or the account deactivated
      val LOGIN_FAILED = "Wrong email, username or password"
      // Every request for the app while its database is migrated
      val UPGRADING = "Altitude is unavailable until its database is upgraded."
      // Any refused login on the Start form: like `LOGIN_FAILED`, it never says why
      val UPGRADE_REFUSED =
        "The upgrade did not start. Check your email or username and your password. Only an Admin can start it."
      // A Start on PostgreSQL, where a Migration makes no copy of the database, without the backup confirmed
      val BACKUP_NOT_CONFIRMED = "The upgrade did not start. Confirm that you have a backup of the database."
      // An Admin's edit of an account changed since the form was opened, by another Admin or a new Library's grant
      val ACCOUNT_CHANGED = "Account updated. Reopen the form."
      // A file whose importing account is gone or deactivated by the time the import inserts it
      val IMPORTER_GONE = "The account that imported this file no longer exists"
      val IMPORTER_DEACTIVATED = "The account that imported this file is deactivated"
      val PATH_EMPTY_NAME = "The path has an empty name"
      val PATH_PARENT = "The path holds \"..\""
      val PATH_IGNORED = "\"%s\" is a name imports ignore"
      // PostgreSQL cannot store a NUL in text.
      val PATH_HOLDS_NUL = "File path contains a null character."
      val EMPTY_FILE = "Empty files are not imported"
      // A file sent to, or a close of, an upload's Import by an account other than its opener, or of an Import that is no upload
      val FORBIDDEN_UPLOAD = "an upload takes files from the account that opened it"
      val EXPECTED_FILES_INVALID = "expectedFiles must be a whole number of files, 0 or more"
      // A file dropped as a duplicate of a copy that is no longer in the Library when it settles: the copy's import failed, or
      // the asset was recycled meanwhile
      val COPY_NOT_IN_LIBRARY = "Matching copy unavailable in the Library."
      val SAME_PERSON_DETECTED_TWICE = "Same person detected twice."
      // An Import file's reason for a cause that `DropCause.of` does not name, or names without a reason of its own
      val UNKNOWN_FAILURE = "Unknown error"
      // A restore or a move out of the Trash whose content an import committed meanwhile; tried again, the asset stays a duplicate
      val CONTENT_IMPORTED_MEANWHILE =
        "An identical asset was imported during the operation. Nothing was restored. Please try again."
      val DESTINATION_IN_TRASH = "The destination folder is in the Trash"
      // The same for every reason, so that it never reveals an Undo of another account or Library
      val UNDO_GONE = "Undo is no longer available."
      // Any write to a folder of an External folder, or of something into one, but for an edit of the External folder itself
      val EXTERNAL_FOLDER_READ_ONLY = "This External folder is read-only and can’t be changed or moved."
      // A move of External assets alone to a folder that was to be made for it
      val NOTHING_TO_MOVE_BUT_EXTERNAL = "Assets in External folders cannot be moved."
      // Why a file of an External folder that takes no more files fails, and for a paused one why no scan of it starts
      val EXTERNAL_FOLDER_PAUSED = "The External folder is paused"
      val EXTERNAL_FOLDER_REMOVED = "The External folder was removed"
      val EXTERNAL_FOLDER_MOVED = "The External folder's path was changed"
      // Why an Admin's decision on a Removal hold does nothing: what they were shown is not what there is now, or it cannot be told
      val EXTERNAL_HOLD_CHANGED =
        "The files that are gone changed since they were shown, so nothing was done: look at them again, then decide"
      val EXTERNAL_FOLDER_UNAVAILABLE = "The External folder is unavailable, so nothing was done: %s"
      val EXTERNAL_FOLDER_SCANNING = "The External folder is being scanned: try again when the scan is over"
      // Why Purge now purges nothing: none of the assets it names is a Recoverable asset any more, as the entry it was asked from
      // shows; the External folder it names as deleted is not, as a Restore has brought it back since that deletion, or was purged
      // now already (which refuses its Restore too); what its confirmation counted is not what it would purge now
      val RECOVERABLE_GONE =
        "These assets have already been recovered or permanently deleted."
      val EXTERNAL_FOLDER_RESTORED = "The External folder was restored after this deletion, so nothing was purged"
      val EXTERNAL_FOLDER_PURGED = "This External folder has already been permanently deleted."
      val PURGE_NOW_CHANGED =
        "The assets have changed since they were counted. Nothing was purged."
      // Why a Restore of a deleted External folder restores nothing: it is in the Library, as a Restore brought it back already;
      // its Recovery window has ended, whether or not the daily job has purged its assets yet
      val EXTERNAL_FOLDER_NOT_DELETED = "This External folder has already been restored."
      val RECOVERY_WINDOW_ENDED = "The External folder's Recovery window has ended, so it can no longer be restored"
      val FILE_CHANGED = "The file changed or was removed while it was read"
      // A sort of everything a search matches, asked of a search outside the Triage view
      val SORT_OUTSIDE_TRIAGE = "Run this search in Triage to move all matches out."
      // An operation on everything a Describe search matches: a likeness ranking ends where its threshold and limit say, so only
      // the assets picked among its results are acted on
      val WHOLE_SEARCH_DESCRIBED = "Select individual Describe search results."
      // Why assets make no Stack (`StackService.stack`)
      val STACK_TOO_FEW = "Select at least two assets to stack."
      val STACK_TOO_MANY = "A stack holds up to %s assets."
      val STACK_OF_FOLDERS = "Assets in different folders can’t be stacked. Move them to one folder first."
      // With Folders off, where nobody can move them
      val STACK_OF_HIDDEN_FOLDERS = "Assets in different folders can’t be stacked, and this Library has Folders turned off."
      val STACK_WITH_TRIAGE = "Assets in Triage can’t be stacked with assets outside it."
      // Another change took the asset out of its Stack since it was shown
      val NOT_IN_STACK = "This asset is no longer in a stack."
      val SHIFTED_OUT_OF_YEARS = "The shift would move a date outside the years 1 to 9999."
      // An export with nothing in it, of assets that are gone by then or whose originals the last scan could not read
      val NOTHING_TO_EXPORT = "There is nothing to export."
      val EXPORT_UNREADABLE_ONE = "This asset can’t be read right now."
      val EXPORT_UNREADABLE = "None of these assets can be read right now."
      // A purge of a whole search that would take other assets than its confirmation counted
      val PURGE_CHANGED = "The results have changed. Nothing was deleted. Search again before purging."
      // A change of a Custom field or a Preset that would reach other assets than were confirmed, with how many it would reach now
      val FIELD_ASSETS_CHANGED = "The affected assets have changed. Nothing was done. Assets affected now: %s."
      // Presets not turned off, as the number of unused ones that would be lost is not the one confirmed, with the number now
      val UNUSED_PRESETS_CHANGED = "The unused Presets have changed. Nothing was done. Unused Presets now: %s."
      // A save refused because the field or its Presets changed after the form was opened
      val FIELD_CHANGED = "This Custom field has changed. Nothing was saved. Reopen the form."
      val FIELD_NAME_EXISTS = "A Custom field with this name already exists"
      val PRESET_REPEATED = "This Preset is already in the list"
      // A Custom field that cannot go back to one value, with "3 assets have" or "1 asset has"
      val FIELD_HAS_SEVERAL_VALUES = "This Custom field can’t be limited to one value because %s more than one."
      // A file under a folder name the folder rule refuses, with the rule's own words
      val DESTINATION_FOLDER_NAME = "Couldn’t create a destination folder (%s)"
      // That reason for a folder whose name another folder took by the time it is added
      val FOLDER_NAME_TAKEN = "its name is taken"
      val SERVER_PATH_INVALID = "Enter a valid path"
      val SERVER_PATH_RELATIVE = "Enter the folder’s full path on the server."
      val SERVER_PATH_TOO_LONG = "Path limit is %s bytes."
      val SERVER_PATH_MISSING = "This directory does not exist on the server"
      val SERVER_PATH_NOT_DIRECTORY = "This is not a directory"
      val SERVER_PATH_UNREADABLE = "The server cannot read this directory"
      val SERVER_PATH_OVERLAPS_DATA = "This path overlaps a directory used by Altitude"
      // Follows what such a path overlaps when that is of another Library
      val SERVER_PATH_OTHER_LIBRARY = " of the Library \"%s\""
      val WATCH_PATH_UNWRITABLE = "The server cannot write to this directory, so it cannot delete imported files"
      val BACKUP_PATH_UNWRITABLE = "Choose a directory the server can write to"
      // A drive that hangs, as a network share whose server is gone
      val BACKUP_PATH_NO_ANSWER =
        "Backup directory access timed out. Check the drive and try again."
      val BACKUPS_UNREADABLE = "Couldn’t list Backups. Check the drive and reload the page."
      // Why Back up now starts none
      val BACKUP_UNDER_WAY = "A backup is already under way."
      val BACKUP_NOT_SAVED = "Choose and save a backup destination first."
      val BACKUP_RESTORED = "This server was restored from a Backup. Save this page before you start a backup."
      val BACKUP_STOPPING = "The server is stopping. No backup can start."
      // Such a path against a Watch folder's: the Watch folder's name and path, then its Library when it is another one's
      val WATCH_PATH_SAME = "“%s”%s already watches this path."
      val WATCH_PATH_INSIDE = "This path is inside the Watch folder \"%s\" (%s)%s"
      val WATCH_PATH_CONTAINS = "This path contains Watch folder “%s” (%s)%s."
      // Such a path against an External folder's: its name and path, then its Library when it is another one's
      val EXTERNAL_PATH_SAME = "This path is the External folder \"%s\"%s"
      val EXTERNAL_PATH_INSIDE = "This path is inside the External folder \"%s\" (%s)%s"
      val EXTERNAL_PATH_CONTAINS = "The External folder \"%s\" (%s) is inside this path%s"
      // The same of one that was deleted and that no list has any more, while its row is still there: through its Recovery window,
      // and then until its purge is done. Its name, path and Library as above, then what is left of it: within its window, the
      // instant it ends, until which it can be restored, which the form shows as a day, and that Purge now frees the path sooner;
      // once it was purged now or its window has ended, that it is being purged
      val EXTERNAL_PATH_DELETED_SAME = "This path is reserved for the deleted External folder \"%s\"%s"
      val EXTERNAL_PATH_DELETED_INSIDE = "This path is inside the deleted External folder \"%s\" (%s)%s"
      val EXTERNAL_PATH_DELETED_CONTAINS = "The deleted External folder \"%s\" (%s) is inside this path%s"
      val EXTERNAL_PATH_RESTORABLE =
        ". You can restore the folder until %s. To use this path sooner, select Purge now in the External folder history."
      val EXTERNAL_PATH_BEING_PURGED = ". The folder is being purged. Try again shortly."
      // Keeping the folder structure with no folder chosen, in the Watch folder dialog and the upload sections
      val DESTINATION_REQUIRED = "Choose a destination folder"
      // A Watch folder's destination in an External folder, in place of EXTERNAL_FOLDER_READ_ONLY
      val WATCH_DESTINATION_EXTERNAL = "External folders are read-only and cannot be used as import destinations."
      val WATCH_FOLDER_PAUSED = "The Watch folder is paused"
      val OWN_ACCOUNT = "You cannot deactivate, delete or demote your own account"
      val INVALID_CONTENT_TYPE = "Invalid content type"
      val MALFORMED_JSON = "The request body is not a JSON object"
      val PIN_REQUIRED = "Place the pin on the map"
      val SEARCH_TIMED_OUT = "The search took too long"
      // For a search in one that is no longer in the Library. The page shows this and searches again without it
      // (`SearchResultsController`)
      val FOLDER_GONE = "This folder is no longer in the Library"
      val ALBUM_GONE = "This album is no longer in the Library"
      val LOCATION_GONE = "This Location is no longer in the Library"
      // The rows of cells read on demand, which refresh cells after a change rather than answer a search
      val TODOS_TIMED_OUT = "Triage to-dos took too long to load."
      val LOCATIONS_TIMED_OUT = "Locations took too long to load."
      val LIBRARY_BUSY = "The library is busy: nothing was saved. Try again in a moment"
      // Everybody who sees the Library reads it, so it says nothing of the Object store or of what is wrong with it
      val FILES_UNREACHABLE = "This Library’s files can’t be reached right now."
      // The form of an unnamed Person's name, which no Person may be given
      val RESERVED_PERSON_NAME = "Names such as \"Unknown 42\" are reserved."
      // A rename to a name another live Person holds, spelled as that Person's name is stored
      val PERSON_NAME_TAKEN = "%s already exists."
      val PERSON_NAME_TAKEN_BY_HIDDEN = "A hidden person named %s already exists."
      // A rename a unique index refused with no live holder of the name to offer (merged away meanwhile, or another
      // constraint), and a name for a Face's Person that another live Person holds
      val PERSON_NAME_ALREADY_EXISTS = "A person with this name already exists"
      // `Repository.validName`, shared by setup and the New library dialog; the bounds are
      // Api.Constraints.MIN_/MAX_REPOSITORY_NAME_LENGTH
      val LIBRARY_NAME_REQUIRED = "Enter a name for the library"
      val LIBRARY_NAME_TOO_SHORT = "Use at least %s characters"
      val LIBRARY_NAME_TOO_LONG = "Use at most %s characters"
      val CONTROL_CHARACTERS = "Remove tabs, line breaks, or other control characters."
      // A Library name whose name key another Library holds (`repository_01`), shown as submitted, once normalized
      val LIBRARY_NAME_TAKEN = "A library named “%s” already exists"
      // The Storage field of the same two forms: none chosen, one that the config file no longer has, and an Object store that
      // failed its check, with the `cause` of its `ObjectStoreException.Reason`
      val STORAGE_REQUIRED = "Choose where to keep the Library’s files"
      val STORAGE_GONE = "“%s” is no longer available. Choose another."
      val STORAGE_CHECK_FAILED = "Nothing was created: %s."
      // `/` for an account that sees no Library
      val NO_LIBRARY = "No Libraries available to your account."
      // One text for a Library that does not exist and one the account cannot see
      val LIBRARY_NOT_FOUND = "Library not found"
      // With the label of the Feature, "Albums"
      val FEATURE_OFF = "This Library has %s turned off."
      // What a 404 says where its raiser wrote nothing for people (`NotFoundException.userMessage`)
      val NOT_FOUND = "Not found."
      // Why a route refused an account with 403. FORBIDDEN_PERMISSION names the Permissions any one of which would do.
      val FORBIDDEN_PERMISSION = "Requires %s in this Library."
      val FORBIDDEN_ADMIN = "Admin only"
      val FORBIDDEN_GUEST = "Unavailable to Guests."
      val FORBIDDEN_LIBRARY_CREATOR = "Enable Create Libraries on this account."
      val FORBIDDEN_ACCOUNT_CREATOR = "needs the Create Users or Create Guests Permission in a Library"
      // An account deactivated since its login, whose write is refused
      val FORBIDDEN_INACTIVE = "the account is deactivated"
      // A non-Admin creator giving what it may not: the Admin type, the Create Libraries flag or the new-Library grant, a Library
      // where it holds no Create Users (for a User) or Create Guests (for a Guest), or a Permission it does not hold there
      val FORBIDDEN_CEILING = "Grant only the access you’re allowed to share."
      // Assets the account's Permissions do not reach (`AssetRules`): the action and how many
      val FORBIDDEN_ASSETS = "You can’t %s."
      // A Face correction onto the Face's own Person: a move, or a merge of the Face's Person into themselves
      val FACE_ALREADY_THEIRS = "Face already assigned to this person."
      val FACE_TARGET_REQUIRED = "Name one person, by ID or by name"
      // A Face correction on a trashed asset, whose Faces the panel shows read-only
      val FACE_OF_RECYCLED_ASSET = "The faces of an asset in the trash cannot be changed"
      // A change to a trashed asset's values in Custom fields, which the panel shows read-only
      val FIELDS_OF_RECYCLED_ASSET = "The fields of an asset in the trash cannot be changed"
      // Naming or merging a Face's Person, offered only for an unnamed Person, who was named since the panel was shown
      val FACE_PERSON_NAMED_SINCE = "This person has a name now"
      val MERGE_INTO_NAMELESS = "Merge into a person with a name"
      // A Face correction whose Face, Person or destination moved or went since the panel was shown
      val PERSON_GONE = "The person linked to this face is no longer available"
      val MERGE_DEST_GONE = "The person you chose is no longer available"
      val FACE_GONE = "This face was reassigned or removed"
      val DISTINCT_FROM_THEMSELVES = "Choose two different people"
      val KEEP_NAME_OF_NEITHER = "Keep the name of one of the two people"
      // A cover that is another Person's Face, or a Face on an asset marked for purging, whose Faces are about to go
      val COVER_FACE_NOT_THEIRS = "This face belongs to someone else."
      val COVER_FACE_IN_TRASH = "The face is on an asset in the Trash"
      val EDIT_NOT_STILL = "Only a still image can be edited"
      val EDIT_RECYCLED = "An asset in the trash cannot be edited"
      val ORIGINAL_MISSING = "The original file of this asset is missing"
      // The message is visible to all viewers of the asset, so omit directory and file details.
      val ORIGINAL_UNAVAILABLE = "The original of this asset is unavailable"
      val EDIT_CONFLICT = "This photo was changed elsewhere"
      // A content URL's `v` (an edited image's revision) that is no whole number, or missing for a Display image
      val REVISION_NOT_A_NUMBER = "The revision must be a whole number"
      val REVISION_REQUIRED = "A Display image is asked for by its revision"
      // A save whose `base` is not a whole number from 0, or with no Edit
      val EDIT_WHOLE_NUMBER = "%s must be a whole number, 0 or more"
      val EDIT_RECIPE_REQUIRED = "recipe must be the Edit"
      val AUTO_STRAIGHTEN_BUSY = "Auto-straighten is busy with other photos; try again in a moment"
      val ORIGINAL_UNREADABLE = "The original file of this photo cannot be read"
      val PARENT_FOLDER_NOT_FOUND = "The parent folder does not exist"
      // A folder added under a parent in the Trash, from a dialog opened before the delete
      val PARENT_FOLDER_IN_TRASH = "The parent folder is in the Trash"
      val FOLDER_NAME_EXISTS = "A folder with this name already exists here"
      // A name refused because a Triaged folder, or a Triaged Location of either kind, holds it: Browse may not list the holder
      val FOLDER_NAME_TRIAGED = "A Triaged folder with this name already exists here"
      // A name refused because an External folder has it, which the Move to folder dialog does not list
      val FOLDER_NAME_EXTERNAL = "An External folder with this name already exists here"
      // A name that an earlier field of the same add has
      val FOLDER_NAME_REPEATED = "This name is already in the list"
      val LOCATION_NAME_TRIAGED = "A Triaged Location already has this name"
      val CATEGORY_NAME_TRIAGED = "A Triaged Category already has this name"

    // What a Face correction did, for the snackbar
    object FaceCorrection:
      val MOVED = "Moved to %s"
      val REMOVED = "Removed face for %s."
      val PERSON_REMOVED = "%s had no other faces and was removed"
      // The old name, then the new one
      val NAMED = "%s is now %s"
      // The merged Person's name, then the name of the Person merged into
      val MERGED = "%s merged into %s"

  // Dialog titles
  object UI:
    val RENAME_FOLDER_DIALOG_TITLE = "Rename folder"
    val DELETE_FOLDER_DIALOG_TITLE = "Delete folder"
    val RENAME_ALBUM_DIALOG_TITLE = "Rename album"
    val DELETE_ALBUM_DIALOG_TITLE = "Delete album"
    val ADD_LOCATION_DIALOG_TITLE = "Add location"
    val RENAME_LOCATION_DIALOG_TITLE = "Rename location"
    val DELETE_LOCATION_DIALOG_TITLE = "Delete location"
    val RENAME_CATEGORY_DIALOG_TITLE = "Rename category"
    val DELETE_CATEGORY_DIALOG_TITLE = "Delete category"
    val MOVE_LOCATION_DIALOG_TITLE = "Move to category"
    val ADD_TO_LOCATION_DIALOG_TITLE = "Add to location"
    val ADD_TO_ALBUM_DIALOG_TITLE = "Add to album"
    // The Add to album dialog's last option, which reveals a new album's name field
    val NEW_ALBUM_OPTION = "New album…"
    val RENAME_PERSON_DIALOG_TITLE = "Rename person"
    val MERGE_PEOPLE_DIALOG_TITLE = "Merge people"
    // Offered by the rename dialog: merge the renamed Person into the one holding the name
    val MERGE_INTO_PERSON = "Merge into %s…"
    // The Merge people modal: the legend of the choice between two names and its info notice, and the warning notice of the
    // name a destination with none takes
    val MERGE_KEEP_NAME = "Keep the name"
    val MERGE_CHOOSE_NAME = "Choose the name to keep."
    val MERGE_TAKES_NAME = "The merged person will be named %s."
    val CHANGE_PERSON_COVER_IMAGE_DIALOG_TITLE = "Change cover image"
    // The confirmations of a Batch op on everything the results hold, and Purge's and Restore's of one on picked assets too.
    // Move's is also the dialog its folder is chosen in, of picked assets too; the adds' are their own dialogs above
    val MOVE_ASSETS_DIALOG_TITLE = "Move to folder"
    val RECYCLE_ASSETS_DIALOG_TITLE = "Move to Trash"
    val RESTORE_ASSETS_DIALOG_TITLE = "Restore assets"
    val PURGE_ASSETS_DIALOG_TITLE = "Purge assets"
    val REMOVE_FROM_ALBUM_DIALOG_TITLE = "Remove from album"
    val REMOVE_FROM_LOCATION_DIALOG_TITLE = "Remove from location"
    val SORT_ASSETS_DIALOG_TITLE = "Move out of Triage"
    val SHIFT_DATE_DIALOG_TITLE = "Shift created date"
    val EDIT_FIELDS_DIALOG_TITLE = "Edit fields"
    val EXPORT_DIALOG_TITLE = "Export"
    val ADD_FIELD_DIALOG_TITLE = "Add field"
    val EDIT_FIELD_DIALOG_TITLE = "Edit %s"
    val DELETE_FIELD_DIALOG_TITLE = "Delete field?"
    // What both dialogs that confirm a move say over no asset: the shared one, and the one its folder is chosen in
    val NOTHING_TO_MOVE = "There is nothing to move."
    val NEW_LIBRARY_DIALOG_TITLE = "New library"
    val TAKE_OVER_FILES_DIALOG_TITLE = "Use files on this server"
    // The nav's Library menu's last entry, for an Admin
    val NEW_LIBRARY_OPTION = "New library…"
    // The Storage that is no Object store, beside those that the operator has named
    val THIS_SERVER = "This server"
    // The account dialogs; an edit, a set password and a delete are titled by the account's name
    val ADD_USER_DIALOG_TITLE = "Add User"
    val EDIT_USER_DIALOG_TITLE = "Edit %s"
    val SET_PASSWORD_DIALOG_TITLE = "Set password for %s"
    val DELETE_USER_DIALOG_TITLE = "Delete %s"
    val CHANGE_PASSWORD_DIALOG_TITLE = "Change password"
    val CHANGE_SHORTCUT_DIALOG_TITLE = "Change shortcut"
    val RESET_SHORTCUTS_DIALOG_TITLE = "Reset all shortcuts?"
    val ACCOUNT_INFO_DIALOG_TITLE = "Your account"
    // An edit and a removal are titled by the Watch folder's name
    val ADD_WATCH_FOLDER_DIALOG_TITLE = "Add Watch folder"
    val EDIT_WATCH_FOLDER_DIALOG_TITLE = "Edit %s"
    val REMOVE_WATCH_FOLDER_DIALOG_TITLE = "Remove %s"
    // An External folder's dialogs; a delete and a Restore are titled by its name
    val ADD_EXTERNAL_FOLDER_DIALOG_TITLE = "Add External folder"
    val EDIT_EXTERNAL_FOLDER_DIALOG_TITLE = "Edit External folder"
    val EXTERNAL_FOLDER_DIALOG_TITLE = "External folder"
    val DELETE_EXTERNAL_FOLDER_DIALOG_TITLE = "Delete %s"
    val RESTORE_EXTERNAL_FOLDER_DIALOG_TITLE = "Restore %s"
    // The History dialog, opened from an External folder's ⋯ menu or its dialog: its history, or in "All" every External
    // folder's, deleted ones included; or from the root folder's ⋯ menu, in "All" alone
    val EXTERNAL_HISTORY_DIALOG_TITLE = "External folder history"
    // The folder, album and Location tabs' warning for an account without Organize: "folders", "albums" or "Locations"
    val CANNOT_ORGANIZE = "Creating %s requires Organize."
