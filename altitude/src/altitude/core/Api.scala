package altitude.core

object Api:

  object Constraints:
    val MAX_EMAIL_LENGTH = 80
    val MIN_EMAIL_LENGTH = 3

    val MAX_NAME_LENGTH = 80
    val MIN_NAME_LENGTH = 2

    val MAX_USERNAME_LENGTH = 32
    val MIN_USERNAME_LENGTH = 3

    val MAX_PASSWORD_LENGTH = 50
    val MIN_PASSWORD_LENGTH = 8

    val MAX_REPOSITORY_NAME_LENGTH = 80
    val MIN_REPOSITORY_NAME_LENGTH = 2

    val MAX_FOLDER_NAME_LENGTH = 250
    val MIN_FOLDER_NAME_LENGTH = 1

    val MAX_ALBUM_NAME_LENGTH = 250
    val MIN_ALBUM_NAME_LENGTH = 1

    val MAX_LOCATION_NAME_LENGTH = 250
    val MIN_LOCATION_NAME_LENGTH = 1

    val MAX_IMPORT_NAME_LENGTH = 255
    val MAX_WATCH_FOLDER_NAME_LENGTH = 80

    val MAX_CUSTOM_FIELD_NAME_LENGTH = 80
    val MAX_KEYWORD_LENGTH = 250
    val MAX_TEXT_LENGTH = 10000
    val MAX_URL_LENGTH = 2048
    // An upload has its comment in its URL, percent-encoded. nginx refuses a request line of over 8 KB by default.
    val MAX_VERSION_COMMENT_LENGTH = 500
    // SQLite stores a DECIMAL with a fraction as a double, which keeps no more digits exactly.
    val MAX_NUMBER_DIGITS = 15

    val MAX_BACKUPS_KEPT = 365

  object Field:
    val USER_ID = "userId"
    val ASSET_ID = "assetId"
    val ASSET_IDS = "assetIds"
    val EXCEPT_IDS = "exceptIds"
    val TARGET_ID = "targetId"
    val IS_COUNTED = "isCounted"
    val CONFIRMED_DIGEST = "confirmedDigest"
    val RECYCLED_UP_TO = "recycledUpTo"
    val SHIFT_FROM = "shiftFrom"
    val SHIFT_TO = "shiftTo"
    val TAKEN_DATE = "takenDate"
    val TAKEN_TIME = "takenTime"
    val OP = "op"
    val REPO_ID = "repoId"
    val FOLDER_ID = "folderId"
    val PERSON_ID = "personId"
    val FACE_ID = "faceId"
    val ERROR = "error"
    val STACKTRACE = "stacktrace"
    val VALIDATION_ERROR = "validationError"
    val VALIDATION_ERRORS = "validationErrors"
    val MULTI_VALUE_DELIM = "+"
    val USER_TEST_HEADER_ID = "TEST-user-id"
    val REPO_TEST_HEADER_ID = "TEST-repo-id"
    val SUCCESS_DETAIL_HEADER = "App-Success-Detail"
    val NOT_FOUND_HEADER = "App-Not-Found"
    val ADOPTED = "adopted"
    val ADDED_NAME = "name"
    val ADOPTED_NAMES = "adoptedNames"

    val ID = "id"
    val DATA = "data"
    val PATH = "path"
    val DIRECTORIES = "directories"
    val FILES = "files"
    val CURRENT_PATH = "currentPath"
    val CURRENT_PATH_BREADCRUMBS = "pathBreadcrumbs"
    val PATH_POS = "pos"
    val CHILD_DIR = "dir"

    object Album:
      val ALBUM_ID = "albumId"
      val NAME = "name"

    object CustomField:
      val ID = "id"
      val FIELD_ID = "fieldId"
      val NAME = "name"
      val COLOR = "color"
      val VALUE = "value"
      val TYPE = "fieldType"
      val IS_MULTIPLE = "isMultiple"
      val CHOSE_MULTIPLE = "choseMultiple"
      val HAS_PRESETS = "hasPresets"
      val PRESETS = "presets"
      val PRESET_ID = "presetId"
      val VALUE_IN_USE = "valueInUse"
      val TEXT = "text"
      val IS_DELETED = "isDeleted"
      val CONFIRMED = "confirmed"
      def presetAt(place: Int): String = s"$PRESETS.$place"
      val CONFIRMED_UNUSED = "confirmedUnused"
      val OPENED_STATE = "openedState"
      val CHANGES = "changes"
      val ACTION = "action"
      val VALUES = "values"
      val TYPED = "typed"

    object Library:
      val NAME = "name"

    val FLAGS_SHOWN = "flagsShown"

    val STORAGE = "storage"

    object User:
      val ACCOUNT_ID = "accountId"
      val NAME = "name"
      val USERNAME = "username"
      val EMAIL = "email"
      val PASSWORD = "password"
      val PASSWORD2 = "password2"
      val ACCOUNT_TYPE = "accountType"
      val LIBRARY_IDS = "libraryIds"
      val PERMISSIONS = "permissions"
      val CAN_CREATE_LIBRARIES = "canCreateLibraries"
      val GRANTS_NEW_LIBRARIES = "grantsNewLibraries"
      val NEW_LIBRARY_PERMISSIONS = "newLibraryPermissions"
      val CURRENT_PASSWORD = "currentPassword"
      val NEW_PASSWORD = "newPassword"
      val NEW_PASSWORD2 = "newPassword2"
      val OPENED_STATE = "openedState"

    object Location:
      val LOCATION_ID = "locationId"
      val ALONE = "alone"
      val NONE = "none"
      val NAME = "name"
      val CATEGORY_ID = "categoryId"
      val LATITUDE = "latitude"
      val LONGITUDE = "longitude"

    object Asset:
      val ASSET = "asset"
      val FOLDER_ID = "folderId"
      val ASSETS = "assets"
      val RESTORED = "restored"
      val DUPLICATES = "duplicates"
      val MOVED = "moved"
      val RECYCLED = "recycled"
      val SORTED = "sorted"
      val EXTERNAL = "external"
      val ORIGINAL_UNAVAILABLE = "originalUnavailable"
      val SHOWN_URL = "shownUrl"

    object Stack:
      val STACK = "stack"
      val PRIMARY_ID = "primaryId"
      val IDS = "ids"
      val SHOWN = "shown"

    object Batch:
      val TAKEN = "taken"
      val DUPLICATES = "duplicates"
      val EXTERNAL = "external"
      val TARGET_NAME = "name"
      val NEW_FOLDER = "newFolder"

    object Curation:
      val KEEP_IDS = "keepIds"
      val RECYCLE_IDS = "recycleIds"
      val SEQUENCE_OF = "sequenceOf"
      val SEQUENCE_ID = "sequenceId"
      val RECYCLED = "recycled"
      val COUNT = "count"

    object Duplicate:
      val SETS = "sets"
      val KEEP_ID = "keepId"
      val TRASH_IDS = "trashIds"
      val AFTER = "after"
      val SHOWN = "shown"
      val ASSETS = "assets"
      val RECYCLED = "recycled"

    object Undo:
      val UNDO = "undo"
      val KIND = "kind"
      val IS_UNDONE = "isUndone"
      val BACK = "back"
      val LEFT = "left"

    object Edit:
      val RECIPE = "recipe"
      val EDITABLE = "editable"
      val REFUSAL = "editRefusal"

    object Version:
      val VERSION = "version"
      val FILE_KEY = "fileKey"
      val SEEN_VERSION = "seenVersion"
      val SEEN_FILE_KEY = "seenFileKey"
      val COMMENT = "comment"
      val FILE_NAME = "fileName"
      val FILE_SIZE = "fileSize"
      val WIDTH = "width"
      val HEIGHT = "height"
      val UPRIGHT_WIDTH = "uprightWidth"
      val UPRIGHT_HEIGHT = "uprightHeight"
      val LATEST_VERSION = "latestVersion"
      val ORIGINAL_URL = "originalUrl"
      val STATE = "state"

    object Export:
      val FROM_FOLDER = "fromFolder"
      val SCOPE = "scope"
      val LAYOUT = "layout"
      val FORMAT = "format"

    object Folder:
      val FOLDER = "folder"
      val FOLDERS = "folders"
      val HIERARCHY = "hierarchy"
      val ASSET_IDS = "assetIds"
      val PATH = "path"
      val NAME = "name"
      val ADDITIONAL_NAMES: List[String] = List("name2", "name3", "name4", "name5")
      val EXISTING_NAME = "existingName"
      val PARENT_ID = "parentId"
      val MOVED_FOLDER_ID = "movedFolderId"
      val NEW_PARENT_ID = "newParentId"
      val ONLY_EMPTY = "onlyEmpty"
      val ROOT_FOLDER = "rootFolder"

    object SqlDebug:
      val KIND = "kind"
      val MINUTES = "minutes"

    object Person:
      val PERSON = "person"
      val FACES = "faces"
      val PEOPLE = "people"
      val NAME = "name"
      val NEW_NAME = "newName"
      val PANE = "pane"
      val MERGE_SOURCE_ID = "mergeSourceId"
      val MERGE_DEST_ID = "mergeDestId"
      val MERGE_SOURCE_PERSON = "mergeSourcePerson"
      val MERGE_DEST_PERSON = "mergeDestPerson"
      val KEEP_NAME_OF = "keepNameOf"
      val DEST_PERSON_ID = "destPersonId"

    object Shortcut:
      val KEYS = "keys"
      val MESSAGE = "message"
      val SHORTCUT = "shortcut"

    object Search:
      val PERSON = "person"
      val QUERY_TEXT = "q"
      val DESCRIBE = "describe"
      val RESULTS_PER_PAGE = "rpp"
      val RESULTS = "results"
      val FOLDER_ID = "folderId"
      val PERSON_ID = "personId"
      val ALBUM_ID = "albumId"
      val LOCATION_ID = "locationId"
      val PEOPLE_MATCH = "peopleMatch"
      val FIELD_VALUES = "fieldValues"
      val TAKEN_FROM = "takenFrom"
      val TAKEN_TO = "takenTo"
      val IMPORTED_FROM = "importedFrom"
      val IMPORTED_TO = "importedTo"
      val SUBSET = "subset"
      val BBOX = "bbox"
      val LAYOUT = "layout"
      val VIEW = "view"
      val TRIAGED = "triaged"
      val PICKS_DESTINATION = "picksDestination"
      val SORT = "sort"
      val IS_CONTINUOUS_SCROLL = "isContinuousScroll"
      val GROUP_BY = "groupBy"
      val GROUP_DIRECTION = "groupDirection"
      val AFTER = "after"

    object Map:
      val VIEWPORT = "viewport"
      val ZOOM = "zoom"

    object SearchSort:
      val DIRECTION = "direction"
      val FIELD = "field"

      val BY_ASSET_CREATED_AT = "created_at"

    object Setup:
      val ADMIN_EMAIL = "adminEmail"
      val ADMIN_NAME = "adminName"
      val ADMIN_USERNAME = "adminUsername"
      val REPOSITORY_NAME = "repositoryName"
      val PASSWORD = "password"
      val PASSWORD2 = "password2"

    object Sort:
      val DIRECTION = "direction"

    object Import:
      val NAME = "name"
      val DEST_FOLDER_ID = "destFolderId"
      val EXPECTED_FILES = "expectedFiles"
      val REL_PATH = "relPath"
      val SIZE_BYTES = "sizeBytes"
      val OUTCOME = "outcome"
      val REASON = "reason"

    object WatchFolder:
      val WATCH_FOLDER_ID = "watchFolderId"
      val NAME = "name"
      val PATH = "path"
      val KEEPS_STRUCTURE = "keepsStructure"
      val DEST_FOLDER_ID = "destFolderId"
      val DELETES_IMPORTED = "deletesImported"
      val PENDING = "pending"

    object ExternalFolder:
      val EXTERNAL_FOLDER_ID = "externalFolderId"
      val NAME = "name"
      val PATH = "path"
      val SHOWN = "shown"
      val ASSETS_LEFT = "assetsLeft"
      val ASSETS_CAME = "assetsCame"
      val KEPT = "kept"
      val PENDING = "pending"
      val ENTRY_ID = "entryId"
      val DELETED = "deleted"
      val AFTER_PATH = "afterPath"
      val AFTER_ID = "afterId"
      val HISTORY_FOLDER_ID = "historyFolderId"
      val ALL = "all"
      val KIND = "kind"
      val FROM = "from"
      val TO = "to"
      val BEFORE_AT = "beforeAt"
      val BEFORE_ID = "beforeId"

    object LibraryHistory:
      val WHO = "who"
      val KIND = "kind"
      val FROM = "from"
      val TO = "to"
      val NAME = "name"
      val BEFORE = "before"
      val ENTRY_ID = "entryId"

    object ImportStatus:
      val TARGET = "target"
      val SWAP = "swap"
      val CONTENT = "content"
      val IMPORT_ID = "importId"
      val IS_CLOSED = "closed"
      val CONNECTED = "connected"
      val WATCH_FOLDERS = "watchFolders"

    object Migration:
      val STATE = "state"
      val NOW = "now"
      val SNAPSHOT = "snapshot"
      val STEPS = "steps"
      val KEY = "key"
      val VERSION = "version"
      val MESSAGE = "message"
      val TITLE = "title"
      val DETAIL = "detail"
      val DONE = "done"
      val TOTAL = "total"
      val STARTED_AT = "started_at"
      val ENDED_AT = "ended_at"
      val RESUMED_AT = "resumed_at"
      val RESUMED_FROM = "resumed_from"

    object Progress:
      val RUNNING = "running"
      val DONE = "done"
      val TOTAL = "total"
      val UNKNOWN = "unknown"
      val CLASSES = "classes"
      val CLASS = "class"
      val TASKS = "tasks"
      val ID = "id"
      val LABEL = "label"
      val PHASE = "phase"
      val STATE = "state"
      val FILES = "files"
      val DUPLICATE_CHECK = "duplicate_check"
