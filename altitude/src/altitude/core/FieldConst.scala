package altitude.core

object FieldConst:
  val ID = "id"
  val REPO_ID = "repository_id"
  val VALUE = "value"
  val DATA = "data"
  val CREATED_AT = "created_at"
  val UPDATED_AT = "updated_at"

  object SystemMetadata:
    val VERSION = "version"
    val IS_INITIALIZED = "is_initialized"
    val SIGNING_KEY = "signing_key"
    val SERVER_ID = "server_id"
    val UPGRADING_TO = "upgrading_to"

  object MigrationStep:
    val VERSION = "version"
    val KEY = "key"
    val POSITION = "position"
    val DONE = "done"
    val TOTAL = "total"
    val STARTED_AT = "started_at"
    val ENDED_AT = "ended_at"

  object SqlDebug:
    val NUMBER = "number"
    val EXPLAINED_AT = "explained_at"
    val ORIGIN = "origin"
    val CALLER = "caller"
    val STATEMENT = "statement"
    val RUNNABLE = "runnable"
    val PLAN = "plan"

  object Backup:
    val DESTINATION = "destination"
    val MARKER_ID = "marker_id"
    val FORMAT = "format"
    val LEAVES_OUT_PREVIEWS = "leaves_out_previews"
    val INCLUDES_JSON_COPY = "includes_json_copy"
    val SCHEDULE_KIND = "schedule_kind"
    val SCHEDULE_WEEKDAY = "schedule_weekday"
    val SCHEDULE_MINUTE = "schedule_minute"
    val KEEP_COUNT = "keep_count"
    val SCHEDULE_SAVED_AT = "schedule_saved_at"
    val IS_RESTORED = "is_restored"
    val LAST_STARTED_AT = "last_started_at"
    val LAST_ENDED_AT = "last_ended_at"
    val LAST_OUTCOME = "last_outcome"
    val LAST_ERROR = "last_error"
    val LAST_MISSING_FILES = "last_missing_files"

  object Setting:
    val NAME = "name"
    val DEFAULT_VALUE = "default_value"

  object Repository:
    val NAME = "name"
    val NAME_KEY = "name_key"
    val ROOT_FOLDER_ID = "root_folder_id"
    val FILE_STORE_TYPE = "file_store_type"
    val FILES_STORE_CONFIG = "file_store_config"
    val OBJECT_STORE = "store"
    val IS_DELETED = "is_deleted"

  object User:
    val EMAIL = "email"
    val NAME = "name"
    val PASSWORD_HASH = "password_hash"
    val ACCOUNT_TYPE = "account_type"
    val LAST_ACTIVE_REPO_ID = "last_active_repo_id"
    val EMAIL_KEY = "email_key"
    val USERNAME = "username"
    val USERNAME_KEY = "username_key"
    val IS_ACTIVE = "is_active"
    val CAN_CREATE_LIBRARIES = "can_create_libraries"
    val GRANTS_NEW_LIBRARIES = "grants_new_libraries"
    val NEW_LIBRARY_PERMISSIONS = "new_library_permissions"
    val CREATED_BY_ACCOUNT_ID = "created_by_account_id"
    val LAST_LOGIN_AT = "last_login_at"
    val SHORTCUTS = "shortcuts"
    val PASSWORD = "password"
    val CURRENT_PASSWORD = "current_password"
    val GRANTS = "grants"
    val OPENED_STATE = "opened_state"

  object RepositoryGrant:
    val ACCOUNT_ID = "account_id"
    val PERMISSIONS = "permissions"

  object AccountSession:
    val TOKEN_HASH = "token_hash"
    val ACCOUNT_ID = "account_id"
    val EXPIRES_AT = "expires_at"

  object AuditEvent:
    val EVENT = "event"
    val ACTOR = "actor"
    val TARGET = "target"
    val DETAIL = "detail"
    val CLIENT_IP = "client_ip"

  object Face:
    val X1 = "x1"
    val Y1 = "y1"
    val WIDTH = "width"
    val HEIGHT = "height"
    val ASSET_ID = "asset_id"
    val PERSON_ID = "person_id"
    val DETECTION_SCORE = "detection_score"
    val FEATURES = "features"
    val CHECKSUM = "checksum"
    val QUALITY = "quality"
    val IS_ENROLLED = "is_enrolled"
    val FRAME_TIME_MS = "frame_time_ms"
    val SHARPNESS = "sharpness"
    val EYE_OPENNESS = "eye_openness"

  object Person:
    val NAME = "name"
    val NAME_KEY = "name_key"
    val NAME_SORT = "name_sort"
    val COVER_FACE_ID = "cover_face_id"
    val NUM_OF_FACES = "num_of_faces"
    val IS_HIDDEN = "is_hidden"
    val IS_DELETED = "is_deleted"
    val IS_BAD_MATCH = "is_bad_match"
    val IS_NAMED = "is_named"
    val FACES = "faces"

  object Asset:
    val OWNER_USER_ID = "owner_user_id"
    val ORIGINAL_OWNER = "original_owner"
    val CHECKSUM = "checksum"
    val ASSET_TYPE = "asset_type"
    val FOLDER_ID = "folder_id"
    val EXTERNAL_FOLDER_ID = "external_folder_id"
    val WIDTH = "width"
    val HEIGHT = "height"
    val AREA_SIZE = "area_size"
    val SIZE_BYTES = "size_bytes"
    val FILENAME = "filename"
    val FILENAME_SORT = "filename_sort"
    val EXTRACTED_METADATA = "extracted_metadata"
    val PUBLIC_METADATA = "public_metadata"
    val RECYCLED_AT = "recycled_at"
    val IS_RECYCLED = "is_recycled"
    val IS_TRIAGED = "is_triaged"
    val IS_PURGED = "is_purged"
    val IS_RECOVERABLE = "is_recoverable"
    val IS_PIPELINE_PROCESSED = "is_pipeline_processed"
    val IS_FACE_SCANNED = "is_face_scanned"
    val ORIGINAL_CREATED_AT = "original_created_at"
    val ORIGINAL_CREATED_AT_SOURCE = "original_created_at_source"
    val LATITUDE = "latitude"
    val LONGITUDE = "longitude"
    val DURATION_MS = "duration_ms"
    val SHARPNESS = "sharpness"
    val LUMINANCE = "luminance"
    val CLIPPED_HIGHLIGHTS = "clipped_highlights"
    val CRUSHED_SHADOWS = "crushed_shadows"
    val IMAGE_QUALITY = "image_quality"
    val PERCEPTUAL_HASH = "perceptual_hash"
    val HISTOGRAM = "histogram"
    val DINOV2_EMBEDDING = "dinov2_embedding"
    val SIGLIP2_EMBEDDING = "siglip2_embedding"
    val SEQUENCE_ID = "sequence_id"
    val STACK_PRIMARY_ID = "stack_primary_id"
    val EDIT_REV = "edit_rev"
    val VERSION = "version"
    val FILE_KEY = "file_key"
    val STORED_BYTES = "stored_bytes"
    val NEEDS_PREVIEW = "needs_preview"
    val NEEDS_CLEANUP = "needs_cleanup"

  object AssetEdit:
    val ASSET_ID = "asset_id"
    val RECIPE = "recipe"
    val EDIT_VERSION = "edit_version"
    val RENDERED_VERSION = "rendered_version"
    val LAST_REV = "last_rev"
    val IS_EDITED = "is_edited"
    val WIDTH = "width"
    val HEIGHT = "height"
    val UPDATED_BY_ACCOUNT_ID = "updated_by_account_id"

  object AssetVersion:
    val ASSET_ID = "asset_id"
    val VERSION = "version"
    val FILE_KEY = "file_key"
    val CHECKSUM = "checksum"
    val SIZE_BYTES = "size_bytes"
    val WIDTH = "width"
    val HEIGHT = "height"
    val SOURCE = "source"
    val RESTORED_FROM = "restored_from"
    val COMMENT = "comment"
    val CREATED_BY_ACCOUNT_ID = "created_by_account_id"

  object PublicMetadata:
    val DEVICE_MODEL = "device_model"
    val F_NUMBER = "f_number"
    val EXPOSURE_TIME = "exposure_time"
    val ISO = "iso"
    val FOCAL_LENGTH = "focal_length"
    val DATE_TIME_ORIGINAL = "date_time_original"

  object AssetType:
    val MIME_TYPE = "mime_type"
    val MEDIA_TYPE = "media_type"
    val MEDIA_SUBTYPE = "media_subtype"

  object Folder:
    val NAME = "name"
    val NAME_KEY = "name_key"
    val PARENT_ID = "parent_id"
    val NUM_OF_ASSETS = "num_of_assets"
    val NUM_OF_CHILDREN = "num_of_children"
    val CHILDREN = "children"
    val IS_RECYCLED = "is_recycled"
    val IS_TRIAGED = "is_triaged"
    val EXTERNAL_FOLDER_ID = "external_folder_id"

    object Name:
      val ROOT = "root"

    object Alias:
      val ROOT = "root"

  object Album:
    val NAME = "name"
    val NAME_KEY = "name_key"
    val NAME_SORT = "name_sort"
    val NUM_OF_ASSETS = "num_of_assets"
    val ALBUM_ID = "album_id"
    val ASSET_ID = "asset_id"

  object CustomField:
    val NAME = "name"
    val NAME_KEY = "name_key"
    val NAME_SORT = "name_sort"
    val FIELD_TYPE = "field_type"
    val COLOR = "color"
    val IS_MULTIPLE = "is_multiple"
    val HAS_PRESETS = "has_presets"

  object CustomFieldPreset:
    val FIELD_ID = "field_id"
    val POSITION = "position"

  object CustomFieldValue:
    val ASSET_ID = "asset_id"
    val FIELD_ID = "field_id"
    val PRESET_ID = "preset_id"
    val VALUE_TEXT = "value_text"
    val VALUE_NUMBER = "value_number"
    val VALUE_DATE = "value_date"
    val VALUE_BOOLEAN = "value_boolean"
    val VALUE_KEY = "value_key"

  object Import:
    val SOURCE = "source"
    val NAME = "name"
    val WATCH_FOLDER_ID = "watch_folder_id"
    val EXTERNAL_FOLDER_ID = "external_folder_id"
    val ACCOUNT_ID = "account_id"
    val DEST_FOLDER_ID = "dest_folder_id"
    val DEST_PATH = "dest_path"
    val EXPECTED_FILES = "expected_files"
    val IS_COMPLETE = "is_complete"
    val CLOSED_AT = "closed_at"

  object ImportFile:
    val IMPORT_ID = "import_id"
    val REL_PATH = "rel_path"
    val REL_PATH_SORT = "rel_path_sort"
    val OUTCOME = "outcome"
    val REASON = "reason"
    val ASSET_ID = "asset_id"
    val SIZE_BYTES = "size_bytes"

  object ScannedDirectory:
    val PATH = "path"
    val IS_PAUSED = "is_paused"
    val ACCOUNT_ID = "account_id"
    val STATUS_REASON = "status_reason"
    val LAST_SCAN_AT = "last_scan_at"

  object WatchFolder:
    export ScannedDirectory.*
    val NAME = "name"
    val NAME_SORT = "name_sort"
    val DEST_FOLDER_ID = "dest_folder_id"
    val DELETES_IMPORTED = "deletes_imported"

  object ScannedFile:
    val REL_PATH = "rel_path"
    val SIZE_BYTES = "size_bytes"
    val MODIFIED_AT = "modified_at"
    val STATE = "state"
    val ATTEMPTS = "attempts"

  object WatchFolderFile:
    export ScannedFile.*
    val WATCH_FOLDER_ID = "watch_folder_id"
    val LAST_SEEN_AT = "last_seen_at"

  object ExternalFolder:
    export ScannedDirectory.*
    val NAME = "name"
    val FOLDER_ID = "folder_id"
    val SCAN_NOTE = "scan_note"
    val HELD_UP_TO = "held_up_to"
    val IS_PATH_UNPROVEN = "is_path_unproven"
    val IS_REMOVED = "is_removed"
    val REMOVED_AT = "removed_at"
    val IS_PURGED = "is_purged"

  object ExternalFile:
    export ScannedFile.*
    val EXTERNAL_FOLDER_ID = "external_folder_id"
    val FOUND_AT = "found_at"
    val GONE_AT = "gone_at"
    val MAYBE_SEEN_AT = "maybe_seen_at"
    val CHANGED_AT = "changed_at"
    val VOLUME = "volume"
    val CHECKSUM = "checksum"
    val NEW_CHECKSUM = "new_checksum"
    val IS_SAME_PICTURE = "is_same_picture"
    val ACCEPTED_CHECKSUM = "accepted_checksum"
    val ASSET_ID = "asset_id"

  object ExternalClosedDirectory:
    val EXTERNAL_FOLDER_ID = "external_folder_id"
    val REL_PATH = "rel_path"
    val LOOK = "look"
    val FOUND_AT = "found_at"

  object ExternalRemoval:
    val EXTERNAL_FOLDER_ID = "external_folder_id"
    val REMOVED_AT = "removed_at"
    val LOST_AT = "lost_at"
    val ASSETS = "assets"
    val FILES = "files"

  object RecoverableAsset:
    val ASSET_ID = "asset_id"
    val EXTERNAL_FOLDER_ID = "external_folder_id"
    val REL_PATH = "rel_path"
    val SIZE_BYTES = "size_bytes"
    val VOLUME = "volume"

  object PersonDistinct:
    val PERSON_ID = "person_id"
    val OTHER_PERSON_ID = "other_person_id"

  object RecoverableMembership:
    val ASSET_ID = "asset_id"
    val ALBUM_ID = "album_id"
    val LOCATION_ID = "location_id"

  object RecoverableCover:
    val PERSON_ID = "person_id"
    val FACE_ID = "face_id"
    val GIVEN_FACE_ID = "given_face_id"

  object ExternalHistory:
    val EXTERNAL_FOLDER_ID = "external_folder_id"
    val NAME = "name"
    val PATH = "path"
    val KIND = "kind"
    val ACTOR = "actor"
    val REASON = "reason"
    val PARAMS = "params"
    val ASSETS = "assets"

  object ExternalHistoryFile:
    val ENTRY_ID = "entry_id"
    val REL_PATH = "rel_path"
    val ASSET_ID = "asset_id"
    val REASON = "reason"
    val PARAMS = "params"

  object LibraryHistory:
    val ACTION = "action"
    val ACTOR_ID = "actor_id"
    val ACTOR = "actor"
    val ASSETS = "assets"
    val NAMES = "names"
    val DETAIL = "detail"
    val UNDOES_ID = "undoes_id"

  object Location:
    val CATEGORY_ID = "category_id"
    val KIND = "kind"
    val NAME = "name"
    val NAME_KEY = "name_key"
    val NAME_SORT = "name_sort"
    val LATITUDE = "latitude"
    val LONGITUDE = "longitude"
    val IS_TRIAGED = "is_triaged"
    val LOCATION_ID = "location_id"
    val ASSET_ID = "asset_id"
    val NUM_OF_ASSETS = "num_of_assets"
    val CATEGORY_NAME = "category_name"

  object MimedData:
    val MIME_TYPE = "mime_type"
    val DATA = "data"
    val ASSET_ID = "asset_id"

  object Stat:
    val DIMENSION = "dimension"
    val DIM_VAL = "dim_val"

  object SearchToken:
    val ASSET_ID = "asset_id"
