package altitude.core

object Const:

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

    val IMPORT_ENABLED = "import.enabled"

    val IMPORT_PARALLELISM_MAX = "import.parallelism.max"

    val MODELS_DIR = "models.dir"

    val UI_LOOK = "ui.look"

    val DEV_USER = "dev.user"
    val DEV_PASSWORD = "dev.password"
    val DEV_SQL_EXPLAIN = "dev.sql_explain"
    val DEV_RESTART_PIPELINE = "dev.restart_pipeline"

  object FaceRecognition:
    val MIN_FACES_THRESHOLD = 3

  object Sequence:
    val UNDATED_CANDIDATES = 10000

  object Stack:
    val MAX_ASSETS = 500

  object Curation:
    val MIN_FRAMES = 2
    val MAX_SELECTION = 100
    val MAX_SEQUENCE_FRAMES = 100
    val MAX_SET_FRAMES: Int = Math.max(MAX_SELECTION, MAX_SEQUENCE_FRAMES)
    val UNDO_LIFETIME: java.time.Duration = java.time.Duration.ofDays(1)
    val WRITE_LIMIT: java.time.Duration = java.time.Duration.ofSeconds(45)

  object NearDuplicate:
    val PREVIEW_BOX_PIXELS = 180
    val LEAST_PREVIEW_SHARE = 0.3

  object Undo:
    val ALWAYS_KEPT = 3
    val MAX_ASSETS = 100_000
    val LIFETIME: java.time.Duration = java.time.Duration.ofHours(1)
    val MAX_FORMER_CHARACTERS = 20_000_000L

  object Edit:
    val JPEG_QUALITY = 95

  object Export:
    val MAX_SEPARATE_FILES = 25

  object AssetView:
    val PREVIEW_BOX_PIXELS = 200
    val LARGE_PREVIEW_BOX_PIXELS = 384
    val PREVIEW_WEBP_QUALITY = 80

  object DbEngineName:
    val SQLITE = "sqlite"
    val POSTGRES = "postgres"

    def displayName(engine: String): String = if engine == SQLITE then "SQLite" else "PostgreSQL"

  object StorageEngineName:
    val FS = "fs"
    val S3 = "s3"

  object Search:
    val DEFAULT_RPP = 50
    val MAX_RPP = 500

    val TOTAL_CAP = 10000
    val MAX_DESCRIBE_RESULTS = 15000

    val TEXT_PROBE_LIMIT = 5000

    val SORT_FIELDS: Set[String] = Set(
      FieldConst.Asset.ORIGINAL_CREATED_AT,
      FieldConst.CREATED_AT,
      FieldConst.UPDATED_AT,
      FieldConst.Asset.FILENAME,
      FieldConst.Asset.SIZE_BYTES,
      FieldConst.Asset.AREA_SIZE
    )

    val SORT_RELEVANCE = "relevance"

    val SORT_SIMILARITY = "similarity"

    val MAX_DESCRIPTION_LENGTH = 300

    val DESCRIBE_EXACT_LIMIT = 75000

    val MAX_FILTER_OPTIONS = 50

    val MAX_ROW_ASSETS: Int = MAX_RPP

    object Layout:
      val GRID = "grid"
      val MAP = "map"

    object View:
      val DEFAULT = "repository"
      val TRIAGE = "triage"
      val TRASHBIN = "trashbin"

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
    val ENTRIES_PAGE = 500
    val FILES_PAGE = 50

    def filesId(entryId: String): String = s"externalHistoryFiles-$entryId"
    def entryElementId(entryId: String): String = s"externalHistoryEntry-$entryId"

  object LibraryHistory:
    val ENTRIES_PAGE = 25
    val MAX_AUTHORS = 100
    val MAX_NAME_LENGTH = 250

  object ScannedDirectory:
    // A PostgreSQL btree row holds at most 2704 bytes, IDs and headers included: a longer path cannot be indexed.
    val MAX_PATH_BYTES = 2600

    val PAUSED = "Paused"
    val OWNER_DEACTIVATED = "its owner was deactivated"
    val OWNER_DEMOTED = "its owner is no longer an Admin"
    val FILES_UNREACHABLE = "the Library's files cannot be reached"
    val PATH_MISSING = "the path does not exist"
    val PATH_NOT_DIRECTORY = "the path is not a directory"
    val PATH_UNREADABLE = "the path is not readable"
    val PATH_OVERLAPS_DATA = "the path overlaps a directory where the app keeps its own files"
    val PATH_HOLDS_DATA = "this path contains a directory used by Altitude (%s)"

    def statusWords(reason: String): String = reason match
      case PATH_OVERLAPS_DATA => "this path overlaps a directory used by Altitude"
      case other => other

    val DIRECTORY_UNREADABLE = "Altitude could not read %s. The rest of the scan continued"
    val DIRECTORIES_UNREADABLE = "Altitude skipped %d unreadable directories. The first was %s"
    val PATH_TOO_LONG = "Altitude skipped %2$s because its path exceeds %1$d bytes"
    val PATHS_TOO_LONG = "Altitude skipped %d files with paths longer than %d bytes. The first affected file was %s"
    val SHOWN_PATH_LENGTH = 100
    val NAME_READS_AS_ANOTHER = "Altitude skipped %s because its name conflicts with another file’s name"
    val NAMES_READ_AS_OTHERS =
      "Altitude skipped %d files because their names conflict with other file names. The first affected file was %s"

    val REST_SECONDS = 5
    val REST: java.time.Duration = java.time.Duration.ofSeconds(REST_SECONDS)
    val MAX_ATTEMPTS = 3
    val UNREADABLE_FILE = "Cannot read the file"

  object WatchFolder:
    val FORGET_AFTER_DAYS = 30
    // A network mount can list a directory as it was for a while after a change. With a shorter wait, a stale listing could get
    // a file deleted or taken for gone.
    val REST_TO_DELETE_SECONDS = 90
    export ScannedDirectory.*
    val DESTINATION_LOST = "destination folder is in the Trash"
    val SERVER_RESTORED = "the server was restored from a Backup"
    val PATH_UNWRITABLE = "the path is not writable, so imported files cannot be deleted"
    val PATH_OVERLAPS = "the path overlaps another Watch folder"

    def menuButtonId(watchFolderId: String): String = s"watchFolderMenuBtn-$watchFolderId"
    def menuId(watchFolderId: String): String = s"watchFolderMenu-$watchFolderId"

  object ExternalFolder:
    export ScannedDirectory.*
    val PATH_OVERLAPS = "the path overlaps an External folder"
    val PATH_OVERLAPS_WATCH_FOLDER = "the path overlaps a Watch folder"
    val PATH_OVERLAPS_ANOTHER = "the path overlaps another External folder"
    val DIRECTORY_EMPTIED = "this directory used to contain files but is now empty. Check that the drive is mounted"
    val GONE_REST_SECONDS = WatchFolder.REST_TO_DELETE_SECONDS
    val DOUBT_HOURS = 24
    val REMOVALS_COUNT_HOURS = 24
    val SHOWN_GONE = 20
    val NOT_LISTED_WHOLE = "it could not be listed whole: %s"
    val NO_ANSWER = "it does not answer"
    val CHANGES_MEANWHILE = "it changes while it is listed"
    val NO_FILES = "it has no file: its volume may not be mounted"
    val FILES_LOST = "it, or a directory in it, has none of the files it had: a volume may not be mounted there"
    val FILE_LOST = "it had a file like it, which is not where it was"
    val ENTRY_CLOSED = "it has an entry of its name that cannot be looked into, such as a link"
    val FILE_TOO_NEW = "the file is so new that it may not show it yet"
    val ORIGINAL_GIVEN_UP = "the file at %s has changed and can no longer be read as an image or video"
    val ORIGINALS_GIVEN_UP = "Altitude could no longer read %d changed files as images or videos. The first affected file was %s"
    val ORIGINAL_COPIED = "the file at %s now duplicates another asset. The existing asset remains unchanged"
    val ORIGINALS_COPIED =
      "%d changed files now duplicate other assets. The existing assets remain unchanged. The first affected file was %s"
    val ORIGINAL_COVERED = "Altitude skipped %s because the file is empty or accessed through a symbolic link"
    val ORIGINALS_COVERED =
      "Altitude skipped %d files because they were empty or accessed through symbolic links. The first affected file was %s"
    val KEPT_UNTOLD =
      "Altitude could not verify this file. The file or a parent directory may be unreadable or a symbolic link, or the file may be empty."
    val KEPT_UNREAD = "Altitude has not yet read a possible match at %s."
    val KEPT_FOUND = "Matching file at %s. Couldn’t link it to this asset."
    val KEPT_CLOSED = "This file may have moved to an unreadable directory at %s."
    val UNREADABLE_NAME = "Cannot read the file's name"

  object NavEntry:
    val BROWSE: String = Search.View.DEFAULT
    val TRIAGE: String = Search.View.TRIAGE
    val TRASH: String = Search.View.TRASHBIN
    val DUPLICATES = "duplicates"
    val IMPORT = "import"
    val DEFAULTS = "defaults"
    val LIBRARY_FEATURES = "library-features"
    val LIBRARY_OVERRIDES = "library-overrides"
    val LIBRARIES = "libraries"
    val BACKUP = "backup"
    val STATISTICS = "statistics"
    val PREFERENCES = "preferences"
    val LIBRARY_HISTORY = "library-history"
    val USER_HISTORY = "user-history"
    val USERS = "users"
    val CUSTOM_FIELDS = "custom-fields"
    val HELP = "help"
    val STYLE_GUIDE = "style-guide"
    val SQL_DEBUG = "sql-debug"

    val SETTINGS_PAGES: Set[String] =
      Set(
        DEFAULTS,
        CUSTOM_FIELDS,
        LIBRARY_FEATURES,
        LIBRARY_OVERRIDES,
        STATISTICS,
        LIBRARY_HISTORY,
        LIBRARIES,
        BACKUP,
        PREFERENCES,
        USER_HISTORY)

    val DEV_PAGES: Set[String] = Set(STYLE_GUIDE, SQL_DEBUG)

  object LogContext:
    val REQUEST_ID = "REQUEST_ID"

    val USER = "USER"

  object Security:
    val MEMBER_ME_COOKIE_EXPIRATION_DAYS = 7

  object DataStore:
    val CONTENT = "content"
    val PREVIEW = "preview"
    val LARGE_PREVIEW = "large-preview"
    val CAMERA = "camera"
    val FILE = "file"
    val FILES = "files"
    val FACE = "face"
    val FACES = "faces"
    val REPOSITORIES = "repositories"
    val STAGING = "staging"
    val MODELS = "models"

  object PeopleBucket:
    val MATCHED = "matched"
    val UNMATCHED = "unmatched"
    val HIDDEN = "hidden"
    val ALL: Set[String] = Set(MATCHED, UNMATCHED, HIDDEN)

  object PeoplePane:
    val MAIN = "main"
    val DUPLICATE = "duplicate"
    val ALL: Set[String] = Set(MAIN, DUPLICATE)

  object Msg:

    object Err:
      val VALUE_REQUIRED = "This field is required"
      val ASSET_SELECTION_REQUIRED = "Select at least one asset."
      val VALUE_TOO_LONG = "Use no more than %s characters"
      val VALUE_TOO_SHORT = "Use at least %s characters"
      val NAME_KEY_TOO_LONG = "Enter a shorter value."
      val VALUE_NOT_AN_EMAIL = "Enter a valid email address"
      val VALUE_NOT_A_UUID = "This is not a valid UUID"
      val VALIDATION_ERROR = "Validation error"
      val VALIDATION_ERRORS = "There are validation errors in: %s"
      val EMPTY_REQUEST_BODY = "Empty request body"
      val CHOICE_UNKNOWN = "Choose one of the options"
      val TIME_INVALID = "Enter a time, such as 03:00"
      val DATE_INVALID = "Enter a date, such as 2024-06-01"
      val NUMBER_INVALID = "Enter a number in decimal notation, such as 0.001"
      val NUMBER_TOO_LONG = "Use no more than %s digits"
      val URL_INVALID = "Use an HTTP or HTTPS URL."
      val TEXT_CONTROL_CHARACTERS = "Remove control characters."
      val INCORRECT_VALUE_TYPE = "Incorrect value type"
      val PASSWORDS_DO_NOT_MATCH = "Passwords do not match"
      val ALREADY_INITIALIZED = "Altitude is already set up. Log in instead."
      val USERNAME_RULE = "Use 3 to 32 letters, digits, dots, underscores or hyphens"
      val LIBRARY_REQUIRED = "Choose at least one Library"
      val ACCOUNT_TYPE_REQUIRED = "Choose an account type"
      val EMAIL_TAKEN = "Another account has this email address"
      val USERNAME_TAKEN = "Another account has this username"
      val PASSWORD_LENGTH = "Use %s to %s characters"
      val WRONG_PASSWORD = "The current password is incorrect"
      val LOGIN_FAILED = "Wrong email, username or password"
      val UPGRADING = "Altitude is unavailable until its database is upgraded."
      val UPGRADE_REFUSED =
        "The upgrade did not start. Check your email or username and your password. Only an Admin can start it."
      val BACKUP_NOT_CONFIRMED = "The upgrade did not start. Confirm that you have a backup of the database."
      val ACCOUNT_CHANGED = "Account updated. Reopen the form."
      val IMPORTER_GONE = "The account that imported this file no longer exists"
      val IMPORTER_DEACTIVATED = "The account that imported this file is deactivated"
      val PATH_EMPTY_NAME = "The path has an empty name"
      val PATH_PARENT = "The path holds \"..\""
      val PATH_IGNORED = "\"%s\" is a name imports ignore"
      val PATH_HOLDS_NUL = "File path contains a null character."
      val EMPTY_FILE = "Empty files are not imported"
      val FORBIDDEN_UPLOAD = "an upload takes files from the account that opened it"
      val EXPECTED_FILES_INVALID = "expectedFiles must be a whole number of files, 0 or more"
      val COPY_NOT_IN_LIBRARY = "Matching copy unavailable in the Library."
      val SAME_PERSON_DETECTED_TWICE = "Same person detected twice."
      val UNKNOWN_FAILURE = "Unknown error"
      val CONTENT_IMPORTED_MEANWHILE =
        "An identical asset was imported during the operation. Nothing was restored. Please try again."
      val DESTINATION_IN_TRASH = "The destination folder is in the Trash"
      val DUPLICATES_CHANGED = "These duplicates have changed. Nothing was done."
      val UNDO_GONE = "Undo is no longer available."
      val EXTERNAL_FOLDER_READ_ONLY = "This External folder is read-only and can’t be changed or moved."
      val NOTHING_TO_MOVE_BUT_EXTERNAL = "Assets in External folders cannot be moved."
      val EXTERNAL_FOLDER_PAUSED = "The External folder is paused"
      val EXTERNAL_FOLDER_REMOVED = "The External folder was removed"
      val EXTERNAL_FOLDER_MOVED = "The External folder's path was changed"
      val EXTERNAL_HOLD_CHANGED =
        "The files that are gone changed since they were shown, so nothing was done: look at them again, then decide"
      val EXTERNAL_FOLDER_UNAVAILABLE = "The External folder is unavailable, so nothing was done: %s"
      val EXTERNAL_FOLDER_SCANNING = "The External folder is being scanned: try again when the scan is over"
      val RECOVERABLE_GONE =
        "These assets have already been recovered or permanently deleted."
      val EXTERNAL_FOLDER_RESTORED = "The External folder was restored after this deletion, so nothing was purged"
      val EXTERNAL_FOLDER_PURGED = "This External folder has already been permanently deleted."
      val PURGE_NOW_CHANGED =
        "The assets have changed since they were counted. Nothing was purged."
      val EXTERNAL_FOLDER_NOT_DELETED = "This External folder has already been restored."
      val RECOVERY_WINDOW_ENDED = "The External folder's Recovery window has ended, so it can no longer be restored"
      val FILE_CHANGED = "The file changed or was removed while it was read"
      val SORT_OUTSIDE_TRIAGE = "Run this search in Triage to move all matches out."
      val WHOLE_SEARCH_DESCRIBED = "Select individual Describe search results."
      val STACK_TOO_FEW = "Select at least two assets to stack."
      val STACK_TOO_MANY = "A stack holds up to %s assets."
      val STACK_OF_FOLDERS = "Assets in different folders can’t be stacked. Move them to one folder first."
      val STACK_OF_HIDDEN_FOLDERS = "Assets in different folders can’t be stacked, and this Library has Folders turned off."
      val STACK_WITH_TRIAGE = "Assets in Triage can’t be stacked with assets outside it."
      val NOT_IN_STACK = "This asset is no longer in a stack."
      val SHIFTED_OUT_OF_YEARS = "The shift would move a date outside the years 1 to 9999."
      val NOTHING_TO_EXPORT = "There is nothing to export."
      val EXPORT_UNREADABLE_ONE = "This asset can’t be read right now."
      val EXPORT_UNREADABLE = "None of these assets can be read right now."
      val PURGE_CHANGED = "The results have changed. Nothing was deleted. Search again before purging."
      val FIELD_ASSETS_CHANGED = "The affected assets have changed. Nothing was done. Assets affected now: %s."
      val FIELD_CHANGED = "This Custom field has changed. Nothing was saved. Reopen the form."
      val FIELD_NAME_EXISTS = "A Custom field with this name already exists"
      val PRESET_REPEATED = "This Preset is already in the list"
      val FIELD_HAS_SEVERAL_VALUES = "This Custom field can’t be limited to one value because %s more than one."
      val DESTINATION_FOLDER_NAME = "Couldn’t create a destination folder (%s)"
      val FOLDER_NAME_TAKEN = "its name is taken"
      val SERVER_PATH_INVALID = "Enter a valid path"
      val SERVER_PATH_RELATIVE = "Enter the folder’s full path on the server."
      val SERVER_PATH_TOO_LONG = "Path limit is %s bytes."
      val SERVER_PATH_MISSING = "This directory does not exist on the server"
      val SERVER_PATH_NOT_DIRECTORY = "This is not a directory"
      val SERVER_PATH_UNREADABLE = "The server cannot read this directory"
      val SERVER_PATH_OVERLAPS_DATA = "This path overlaps a directory used by Altitude"
      val SERVER_PATH_OTHER_LIBRARY = " of the Library \"%s\""
      val WATCH_PATH_UNWRITABLE = "The server cannot write to this directory, so it cannot delete imported files"
      val BACKUP_PATH_UNWRITABLE = "Choose a directory the server can write to"
      val BACKUP_PATH_NO_ANSWER =
        "Backup directory access timed out. Check the drive and try again."
      val BACKUPS_UNREADABLE = "Couldn’t list Backups. Check the drive and reload the page."
      val BACKUP_UNDER_WAY = "A backup is already under way."
      val BACKUP_NOT_SAVED = "Choose and save a backup destination first."
      val BACKUP_RESTORED = "This server was restored from a Backup. Save this page before you start a backup."
      val BACKUP_STOPPING = "The server is stopping. No backup can start."
      val WATCH_PATH_SAME = "“%s”%s already watches this path."
      val WATCH_PATH_INSIDE = "This path is inside the Watch folder \"%s\" (%s)%s"
      val WATCH_PATH_CONTAINS = "This path contains Watch folder “%s” (%s)%s."
      val EXTERNAL_PATH_SAME = "This path is the External folder \"%s\"%s"
      val EXTERNAL_PATH_INSIDE = "This path is inside the External folder \"%s\" (%s)%s"
      val EXTERNAL_PATH_CONTAINS = "The External folder \"%s\" (%s) is inside this path%s"
      val EXTERNAL_PATH_DELETED_SAME = "This path is reserved for the deleted External folder \"%s\"%s"
      val EXTERNAL_PATH_DELETED_INSIDE = "This path is inside the deleted External folder \"%s\" (%s)%s"
      val EXTERNAL_PATH_DELETED_CONTAINS = "The deleted External folder \"%s\" (%s) is inside this path%s"
      val EXTERNAL_PATH_RESTORABLE =
        ". You can restore the folder until %s. To use this path sooner, select Purge now in the External folder history."
      val EXTERNAL_PATH_BEING_PURGED = ". The folder is being purged. Try again shortly."
      val DESTINATION_REQUIRED = "Choose a destination folder"
      val WATCH_DESTINATION_EXTERNAL = "External folders are read-only and cannot be used as import destinations."
      val WATCH_FOLDER_PAUSED = "The Watch folder is paused"
      val OWN_ACCOUNT = "You cannot deactivate, delete or demote your own account"
      val INVALID_CONTENT_TYPE = "Invalid content type"
      val MALFORMED_JSON = "The request body is not a JSON object"
      val PIN_REQUIRED = "Place the pin on the map"
      val SEARCH_TIMED_OUT = "The search took too long"
      val FOLDER_GONE = "This folder is no longer in the Library"
      val ALBUM_GONE = "This album is no longer in the Library"
      val LOCATION_GONE = "This Location is no longer in the Library"
      val TODOS_TIMED_OUT = "Triage to-dos took too long to load."
      val LOCATIONS_TIMED_OUT = "Locations took too long to load."
      val LIBRARY_BUSY = "The library is busy: nothing was saved. Try again in a moment"
      val FILES_UNREACHABLE = "This Library’s files can’t be reached right now."
      val RESERVED_PERSON_NAME = "Names such as \"Unknown 42\" are reserved."
      val PERSON_NAME_TAKEN = "%s already exists."
      val PERSON_NAME_TAKEN_BY_HIDDEN = "A hidden person named %s already exists."
      val PERSON_NAME_ALREADY_EXISTS = "A person with this name already exists"
      val LIBRARY_NAME_REQUIRED = "Enter a name for the library"
      val LIBRARY_NAME_TOO_SHORT = "Use at least %s characters"
      val LIBRARY_NAME_TOO_LONG = "Use at most %s characters"
      val CONTROL_CHARACTERS = "Remove tabs, line breaks, or other control characters."
      val LIBRARY_NAME_TAKEN = "A library named “%s” already exists"
      val STORAGE_REQUIRED = "Choose where to keep the Library’s files"
      val STORAGE_GONE = "“%s” is no longer available. Choose another."
      val STORAGE_CHECK_FAILED = "Nothing was created: %s."
      val LIBRARY_NAME_MISMATCH = "Type the Library’s name exactly as shown"
      val LAST_LIBRARY = "You can’t delete the only Library"
      val NO_LIBRARY = "No Libraries available to your account."
      val LIBRARY_NOT_FOUND = "Library not found"
      val FEATURE_OFF = "This Library has %s turned off."
      val NOT_FOUND = "Not found."
      val FORBIDDEN_PERMISSION = "Requires %s in this Library."
      val FORBIDDEN_ADMIN = "Admin only"
      val FORBIDDEN_GUEST = "Unavailable to Guests."
      val FORBIDDEN_LIBRARY_CREATOR = "Enable Create Libraries on this account."
      val FORBIDDEN_ACCOUNT_CREATOR = "needs the Create Users or Create Guests Permission in a Library"
      val FORBIDDEN_INACTIVE = "the account is deactivated"
      val FORBIDDEN_CEILING = "Grant only the access you’re allowed to share."
      val FORBIDDEN_ASSETS = "You can’t %s."
      val FACE_ALREADY_THEIRS = "Face already assigned to this person."
      val FACE_TARGET_REQUIRED = "Name one person, by ID or by name"
      val FACE_OF_RECYCLED_ASSET = "The faces of an asset in the trash cannot be changed"
      val FIELDS_OF_RECYCLED_ASSET = "The fields of an asset in the trash cannot be changed"
      val DATE_OF_RECYCLED_ASSET = "The Date Taken of an asset in the trash cannot be changed"
      val FACE_PERSON_NAMED_SINCE = "This person has a name now"
      val MERGE_INTO_NAMELESS = "Merge into a person with a name"
      val PERSON_GONE = "The person linked to this face is no longer available"
      val MERGE_DEST_GONE = "The person you chose is no longer available"
      val FACE_GONE = "This face was reassigned or removed"
      val DISTINCT_FROM_THEMSELVES = "Choose two different people"
      val KEEP_NAME_OF_NEITHER = "Keep the name of one of the two people"
      val COVER_FACE_NOT_THEIRS = "This face belongs to someone else."
      val COVER_FACE_IN_TRASH = "The face is on an asset in the Trash"
      val EDIT_NOT_STILL = "Only a still image can be edited"
      val EDIT_UNRENDERABLE = "This photo can’t be rendered with the Edit."
      val EDIT_RECYCLED = "An asset in the trash cannot be edited"
      val EDIT_EXTERNAL = "An External asset cannot be edited"
      val ORIGINAL_MISSING = "The original file of this asset is missing"
      val ORIGINAL_UNAVAILABLE = "The original of this asset is unavailable"
      val VERSION_UNDER_WAY = "This asset is being changed. Try again shortly."
      val VERSION_CONFLICT = "The latest version has changed since you opened this asset."
      val VERSION_EXTERNAL = "An External asset has no versions."
      val VERSION_RECYCLED = "The versions of an asset in the Trash can’t be changed."
      val VERSION_UNFINISHED = "This asset is still being imported."
      val VERSION_OTHER_KIND = "Choose a file of the same kind as this asset: a still image, an animated image or a video."
      val VERSION_OF_ANOTHER_ASSET = "Another asset already has this file."
      val VERSION_IS_LATEST = "The latest version already has this file."
      val VERSION_ONE_STAYS = "Version 1 can’t be deleted."
      val WHOLE_NUMBER = "%s must be a whole number, 0 or more"
      val EDIT_RECIPE_REQUIRED = "recipe must be the Edit"
      val PARENT_FOLDER_NOT_FOUND = "The parent folder does not exist"
      val PARENT_FOLDER_IN_TRASH = "The parent folder is in the Trash"
      val ALBUM_NAME_EXISTS = "Album already exists"
      val FOLDER_NAME_EXISTS = "A folder with this name already exists here"
      val FOLDER_NAME_TRIAGED = "A Triaged folder with this name already exists here"
      val FOLDER_NAME_EXTERNAL = "An External folder with this name already exists here"
      val FOLDER_NAME_REPEATED = "This name is already in the list"
      val LOCATION_NAME_TRIAGED = "A Triaged Location already has this name"
      val CATEGORY_NAME_TRIAGED = "A Triaged Category already has this name"

    object FaceCorrection:
      val MOVED = "Moved to %s"
      val PERSON_REMOVED = "%s had no other faces and was removed"
      val NAMED = "%s is now %s"
      val MERGED = "%s merged into %s"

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
    val SET_LOCATION_DIALOG_TITLE = "Set location"
    val ADD_TO_ALBUM_DIALOG_TITLE = "Add to album"
    val NEW_ALBUM_OPTION = "New album…"
    val NEW_LOCATION_OPTION = "New location…"
    val NO_LOCATION_OPTION = "None (clear existing)"
    val RENAME_PERSON_DIALOG_TITLE = "Rename person"
    val MERGE_PEOPLE_DIALOG_TITLE = "Merge people"
    val MERGE_INTO_PERSON = "Merge into %s…"
    val MERGE_KEEP_NAME = "Keep the name"
    val MERGE_CHOOSE_NAME = "Choose the name to keep."
    val MERGE_TAKES_NAME = "The merged person will be named %s."
    val CHANGE_PERSON_COVER_IMAGE_DIALOG_TITLE = "Change cover image"
    val MOVE_ASSETS_DIALOG_TITLE = "Move to folder"
    val RECYCLE_ASSETS_DIALOG_TITLE = "Move to Trash"
    val RESTORE_ASSETS_DIALOG_TITLE = "Restore assets"
    val PURGE_ASSETS_DIALOG_TITLE = "Purge assets"
    val REMOVE_FROM_ALBUM_DIALOG_TITLE = "Remove from album"
    val REMOVE_FROM_LOCATION_DIALOG_TITLE = "Remove from location"
    val SORT_ASSETS_DIALOG_TITLE = "Move out of Triage"
    val SHIFT_DATE_DIALOG_TITLE = "Shift date taken"
    val SET_DATE_DIALOG_TITLE = "Set date taken"
    val EDIT_FIELDS_DIALOG_TITLE = "Edit fields"
    val EXPORT_DIALOG_TITLE = "Export"
    val ADD_FIELD_DIALOG_TITLE = "Add field"
    val EDIT_FIELD_DIALOG_TITLE = "Edit %s"
    val DELETE_FIELD_DIALOG_TITLE = "Delete field?"
    val NOTHING_TO_MOVE = "There is nothing to move."
    val NEW_LIBRARY_DIALOG_TITLE = "New library"
    val TAKE_OVER_FILES_DIALOG_TITLE = "Use files on this server"
    val NEW_LIBRARY_OPTION = "New library…"
    val RENAME_LIBRARY_DIALOG_TITLE = "Rename library"
    val DELETE_LIBRARY_DIALOG_TITLE = "Delete library"
    val MANAGE_LIBRARIES_OPTION = "Manage libraries"
    val THIS_SERVER = "This server"
    val ADD_USER_DIALOG_TITLE = "Add User"
    val EDIT_USER_DIALOG_TITLE = "Edit %s"
    val SET_PASSWORD_DIALOG_TITLE = "Set password for %s"
    val DELETE_USER_DIALOG_TITLE = "Delete %s"
    val CHANGE_PASSWORD_DIALOG_TITLE = "Change password"
    val CHANGE_SHORTCUT_DIALOG_TITLE = "Change shortcut"
    val RESET_SHORTCUTS_DIALOG_TITLE = "Reset all shortcuts?"
    val ACCOUNT_INFO_DIALOG_TITLE = "Your account"
    val ADD_WATCH_FOLDER_DIALOG_TITLE = "Add Watch folder"
    val EDIT_WATCH_FOLDER_DIALOG_TITLE = "Edit %s"
    val REMOVE_WATCH_FOLDER_DIALOG_TITLE = "Remove %s"
    val ADD_EXTERNAL_FOLDER_DIALOG_TITLE = "Add External folder"
    val EDIT_EXTERNAL_FOLDER_DIALOG_TITLE = "Edit External folder"
    val EXTERNAL_FOLDER_DIALOG_TITLE = "External folder"
    val DELETE_EXTERNAL_FOLDER_DIALOG_TITLE = "Delete %s"
    val RESTORE_EXTERNAL_FOLDER_DIALOG_TITLE = "Restore %s"
    val EXTERNAL_HISTORY_DIALOG_TITLE = "External folder history"
    val CANNOT_ORGANIZE = "Creating %s requires Organize."
