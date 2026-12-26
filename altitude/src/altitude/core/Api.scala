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

    // An Import's name is an uploaded folder's, which no file system lets pass 255
    val MAX_IMPORT_NAME_LENGTH = 255
    val MAX_WATCH_FOLDER_NAME_LENGTH = 80

    val MAX_CUSTOM_FIELD_NAME_LENGTH = 80
    // The values of Custom fields. A URL is measured in its ASCII form
    val MAX_KEYWORD_LENGTH = 250
    val MAX_TEXT_LENGTH = 10000
    val MAX_URL_LENGTH = 2048
    // The most digits that SQLite keeps exactly in a DECIMAL column
    val MAX_NUMBER_DIGITS = 15

    // A year of daily ones. The file lists of all that are kept are read after each backup
    val MAX_BACKUPS_KEPT = 365

  object Field:
    val USER_ID = "userId"
    val ASSET_ID = "assetId"
    val ASSET_IDS = "assetIds"
    // The Exclusions of an operation on a whole search, separated by commas as a batch dialog's hidden `ASSET_IDS` is
    val EXCEPT_IDS = "exceptIds"
    // Keep the operation's target separate from search filters such as `FOLDER_ID`. For a move into a new folder, this identifies
    // the new folder's parent.
    val TARGET_ID = "targetId"
    // What the dialog of a purge of a whole search counted, which its submit hands back to hold the purge to it (`PurgeBound`)
    val CONFIRMED_DIGEST = "confirmedDigest"
    val RECYCLED_UP_TO = "recycledUpTo"
    // The date the dialog of a date shift opened with, and the one it was left at: the shift is the difference
    val SHIFT_FROM = "shiftFrom"
    val SHIFT_TO = "shiftTo"
    // A Batch op by its `BatchOp.apiValue`, as a request for its confirmation dialog and that dialog's success detail name it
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
    // JSON a dialog's operation adds to its declared success detail (`BaseController.dialogSuccessResponse`)
    val SUCCESS_DETAIL_HEADER = "App-Success-Detail"
    // On a search's 404, the parameter that names a folder, an album or a Location no longer in the Library, so that the page can
    // search again without it (`SearchResultsController`)
    val NOT_FOUND_HEADER = "App-Not-Found"
    // The success detail of the dialog that adds a Location or a Category (`BaseController.addedDetail`): whether the add took a
    // triaged one of the name into Browse instead of adding one (`service.Added`), and the name the row is stored under
    val ADOPTED = "adopted"
    val ADDED_NAME = "name"
    // What an add of folders says in its success detail (`FolderForm.adoptedNames`), by the Add folder dialog or with a move
    // (`Batch.NEW_FOLDER`): the Triaged folders it took into Browse instead of adding some of their names, as they are stored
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
      // Whether the user has set IS_MULTIPLE, which a change of a new field's type then leaves as it is
      val CHOSE_MULTIPLE = "choseMultiple"
      val HAS_PRESETS = "hasPresets"
      // The rows of the form's Presets, as JSON text (`CustomFieldActionController`). `presetAt` is the key of an error in one
      val PRESETS = "presets"
      val PRESET_ID = "presetId"
      val VALUE_IN_USE = "valueInUse"
      val TEXT = "text"
      val IS_DELETED = "isDeleted"
      val CONFIRMED = "confirmed"
      def presetAt(place: Int): String = s"$PRESETS.$place"
      // How many unused Presets the user was told will be deleted by turning Presets off
      val CONFIRMED_UNUSED = "confirmedUnused"
      // The field's state when its edit form was opened (`CustomFieldService.openForEdit`)
      val OPENED_STATE = "openedState"
      // What the dialog that changes the fields of many assets sends (`FieldChangeForm`), and the keys of each change
      val CHANGES = "changes"
      val ACTION = "action"
      val VALUES = "values"
      val TYPED = "typed"

    object Library:
      val NAME = "name"

    // Of a form with checkboxes: the names of the flags whose box it showed checked, comma-separated. A browser sends nothing for
    // an unchecked box, so a flag that the body lacks is off only where it is named here
    val FLAGS_SHOWN = "flagsShown"

    // Of the New library dialog and Setup: a `Storage` by its name
    val STORAGE = "storage"

    // The account forms. `permissions` holds a "<Library ID>:<Permission>" per Permission given in a Library,
    // `newLibraryPermissions` the Permission names of the new-Library grant.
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
      // The state an Admin's edit form was opened over (`UserService.editState`), which its save carries back
      val OPENED_STATE = "openedState"

    object Location:
      val LOCATION_ID = "locationId"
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
      // How many assets a move, a recycle and a sort of a selection took, and which External ones the first two left
      val MOVED = "moved"
      val RECYCLED = "recycled"
      val SORTED = "sorted"
      val EXTERNAL = "external"
      // What the URLs of an External asset's original and unedited Preview carry of its content (`Asset.contentKey`)
      val CONTENT_KEY = "contentKey"
      // In the asset detail of an External asset whose original cannot be read now, and of no other
      val ORIGINAL_UNAVAILABLE = "originalUnavailable"

    // A Stack in an answer: its primary's ID, and those of all its assets, the primary's first
    object Stack:
      val STACK = "stack"
      val PRIMARY_ID = "primaryId"
      val IDS = "ids"
      // How many assets no Stack hides any more
      val SHOWN = "shown"

    // Shared Batch op success fields. The counts distinguish assets taken, duplicates left in the Trash, and External assets left
    // in place.
    object Batch:
      val TAKEN = "taken"
      val DUPLICATES = "duplicates"
      val EXTERNAL = "external"
      // What the folder, album or Location of the op is called, which its confirmation dialog declares beside those; a move's
      // submit answers it too, as the folder is called by then. The root folder has none
      val TARGET_NAME = "name"
      // The folder a move's submit added to move the assets into, beside those: its `ID`, and its name among the
      // `ADOPTED_NAMES` where it was adopted. A move to a folder that was there answers none
      val NEW_FOLDER = "newFolder"

    object Curation:
      val KEEP_IDS = "keepIds"
      val RECYCLE_IDS = "recycleIds"
      val SEQUENCE_OF = "sequenceOf"
      // The Sequence a set was read as; a selection's resolve has none
      val SEQUENCE_ID = "sequenceId"
      val RECYCLED = "recycled"
      val COUNT = "count"

    object Undo:
      // What a change answers and its Undo sends back: an ID (`UndoService`), or for a Curation outcome its sealed content
      // (`UndoSigner`)
      val UNDO = "undo"
      // What an Undo did (`Undone`)
      val KIND = "kind"
      val IS_UNDONE = "isUndone"
      val BACK = "back"
      val LEFT = "left"

    object Edit:
      // The edit version a save was built on
      val BASE = "base"
      val RECIPE = "recipe"
      // Counts saves independently of the Edit recipe's format version.
      val EDIT_VERSION = "editVersion"
      val RENDERED_VERSION = "renderedVersion"
      // The revision of the edited images, their URLs' cache key
      val REV = "rev"
      val EDITED = "edited"
      val WIDTH = "width"
      val HEIGHT = "height"
      // The upright original's size: the space of the Edit's geometry and of its Faces' boxes
      val UPRIGHT_WIDTH = "uprightWidth"
      val UPRIGHT_HEIGHT = "uprightHeight"
      // A 409's current state, beside its error
      val STATE = "state"
      val ANGLE = "angle"
      // The asset detail's Edit, whether the account may edit the asset, and, for a holder of Edit images, why it cannot
      val EDIT = "edit"
      val EDITABLE = "editable"
      val REFUSAL = "editRefusal"

    object Export:
      // "true" where the search is of the folder that `FOLDER_ID` names, from whose menu the export was opened
      val FROM_FOLDER = "fromFolder"
      // In the archive's form: what the dialog's request named, picked assets or a search, as the same JSON object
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
      // Additional folder names on the same form as `NAME`. Keep the names in field order.
      val ADDITIONAL_NAMES: List[String] = List("name2", "name3", "name4", "name5")
      val EXISTING_NAME = "existingName"
      val PARENT_ID = "parentId"
      val MOVED_FOLDER_ID = "movedFolderId"
      val NEW_PARENT_ID = "newParentId"
      val ROOT_FOLDER = "rootFolder"

    object Person:
      val PERSON = "person"
      val FACES = "faces"
      val PEOPLE = "people"
      val NAME = "name"
      val NEW_NAME = "newName"
      // The People tab pane a rename dialog was opened from, which its form sends back
      val PANE = "pane"
      val MERGE_SOURCE_ID = "mergeSourceId"
      val MERGE_DEST_ID = "mergeDestId"
      val MERGE_SOURCE_PERSON = "mergeSourcePerson"
      val MERGE_DEST_PERSON = "mergeDestPerson"
      // The ID of the person, of the two merged, whose name the merged person keeps
      val KEEP_NAME_OF = "keepNameOf"
      val DEST_PERSON_ID = "destPersonId"

    object Shortcut:
      // The keys a Change shortcut dialog sends; in the dialog's URL, the keys it opens on as pressed
      val KEYS = "keys"
      val MESSAGE = "message"
      // The shortcut a change was of, in its success detail, whose keys take the focus back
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
      // How several people combine: `all` (the default) or `any`
      val PEOPLE_MATCH = "peopleMatch"
      // The Date Taken and Date Imported ranges, each end an ISO date
      val TAKEN_FROM = "takenFrom"
      val TAKEN_TO = "takenTo"
      val IMPORTED_FROM = "importedFrom"
      val IMPORTED_TO = "importedTo"
      val SUBSET = "subset"
      val BBOX = "bbox"
      val LAYOUT = "layout"
      val VIEW = "view"
      val TRIAGED = "triaged"
      // Of a request for the folder options: the field picks a destination folder, not a folder to search in
      val PICKS_DESTINATION = "picksDestination"
      val SORT = "sort"
      val IS_CONTINUOUS_SCROLL = "isContinuousScroll"
      val GROUP_BY = "groupBy"
      val GROUP_DIRECTION = "groupDirection"
      val AFTER = "after"

    // The map's own parameters: `viewport` clips cells and pins, unlike the `bbox` search filter, which the map ignores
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
      // On, the files are sorted under the destination folder; off, they land in Triage
      val KEEPS_STRUCTURE = "keepsStructure"
      val DEST_FOLDER_ID = "destFolderId"
      val DELETES_IMPORTED = "deletesImported"
      // In the success detail of a write, as `ExternalFolder.PENDING`
      val PENDING = "pending"

    object ExternalFolder:
      val EXTERNAL_FOLDER_ID = "externalFolderId"
      val NAME = "name"
      val PATH = "path"
      // What a Removal hold held as the Admin who decides on it was shown it (`RemovalHold.bound`)
      val SHOWN = "shown"
      // In the success detail of a write: assets have left the Library, so the page reads its results and every count again
      val ASSETS_LEFT = "assetsLeft"
      // There too: assets have come back to the Library, as a Restore brings them, so the page reads them again as well
      val ASSETS_CAME = "assetsCame"
      val KEPT = "kept"
      // There too: the scan or read that the message is about is still to come, so it shows as information, not as a
      // success
      val PENDING = "pending"
      val ENTRY_ID = "entryId"
      // "true" where Purge now is of the deleted External folder that an entry of its deletion stands for
      // (`PurgeNowTarget.Deleted`)
      val DELETED = "deleted"
      // Where a page of an entry's files begins: after the file of this path and ID (`ExternalHistoryFiles.After`)
      val AFTER_PATH = "afterPath"
      val AFTER_ID = "afterId"
      // What the History dialog shows, which its reads and its confirmations carry (`HistoryState`): the External folder that
      // opened it, none where the root folder's ⋯ menu did, "true" in `all` where it shows the whole Library's history rather than
      // that External folder's alone, a kind of change by its `ExternalHistoryKind.dbValue`, once for each kind kept, and the
      // first and the last day of a range, as 2024-06-01
      val HISTORY_FOLDER_ID = "historyFolderId"
      val ALL = "all"
      val KIND = "kind"
      val FROM = "from"
      val TO = "to"
      // Where a page of the history begins: before the entry of this time, as `LocalDateTime` writes it, and ID
      // (`ExternalHistoryPage.Before`)
      val BEFORE_AT = "beforeAt"
      val BEFORE_ID = "beforeId"

    // A message of the import status feed, as `hx-ws` reads it: markup, its target and swap, and the Import it is about; or,
    // alone, that the socket is connected
    object ImportStatus:
      val TARGET = "target"
      val SWAP = "swap"
      val CONTENT = "content"
      val IMPORT_ID = "importId"
      val IS_CLOSED = "closed"
      val CONNECTED = "connected"
      // Alone in a message: the Library's Watch folders changed, and the page reads them again
      val WATCH_FOLDERS = "watchFolders"

    // A message of the migration feed. It has no `content`, so `hx-ws` swaps nothing.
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

    // A message of the progress feed. It has no `content`, so `hx-ws` swaps nothing.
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
