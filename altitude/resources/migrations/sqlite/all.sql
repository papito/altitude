-- A repository's table holds repository_id NOT NULL, and a reference between its rows is a foreign key over
-- (repository_id, <ref>_id), so the database refuses a reference into another repository. Each referenced table has
-- UNIQUE (id, repository_id), led by the ID so it never competes with the indexes that lead with the repository. The exceptions
-- are single columns: a person's cover, an Import file's asset, and an Import's Watch folder and External folder.
--
-- updated_at is when the row was last updated, whatever the update set, but on asset (its trigger names its columns); NULL until
-- the first. The table's own trigger, <table>_updated_at, writes it, with a second update of the row: SQLite has no trigger
-- that changes a row as it is written. Only on asset does the app write it too. The trigger does not fire itself,
-- recursive_triggers being off, SQLite's default, which no connection changes. Its text is the canonical form
-- SqliteOverrides.DATETIME_FORMATTER writes, a fraction with no trailing zeros, in milliseconds where PostgreSQL's stamp has
-- microseconds. An append-only table, whose rows are written once and never again, has no updated_at: its trigger,
-- <table>_append_only, refuses an update.
--
-- Where this schema keeps less than PostgreSQL's, the code keeps it:
-- - A created_at default (datetime('now'), UTC) is whole seconds at the statement's time, PostgreSQL's now() microseconds at
--   the transaction's start. An insert whose time is listed or compared binds it to the microsecond itself (AssetDao.add,
--   ImportDao.add, AuditEventDao.add), in the canonical form SqliteOverrides.DATETIME_FORMATTER writes.
-- - A VARCHAR(n) holds any length and a boolean column any value, with no CHECK: the services hold names to their lengths
--   (Validators.validName), and the writes bind a boolean as 0 or 1.
-- - Text compares and orders by its bytes, as PostgreSQL's COLLATE "C" columns do, and a BLOB by memcmp, as PostgreSQL's BYTEA
--   does: a *_sort column, the SortKey of a name a list shows, orders alike on both engines.

CREATE TABLE system (
  id INT PRIMARY KEY DEFAULT 1 CHECK (id = 1), -- the one and only row: the key rejects a second, the check pins its id
  version INT NOT NULL,
  is_initialized TINYINT NOT NULL DEFAULT FALSE,
  -- The HMAC-SHA256 key of signed content URLs (Base64 of 32 random bytes), stored so a signed URL survives a restart
  signing_key CHAR(44),
  -- Which server this is, for the markers of Libraries on Object stores. NULL until first needed, and again after a Server restore
  server_id CHAR(36),
  -- The schema version that a Migration under way leads to; NULL when there is none
  upgrading_to INT,
  updated_at DATETIME DEFAULT NULL,
  -- Stamping the target version must clear upgrading_to in the same write
  CHECK (upgrading_to > version)
);

CREATE TRIGGER system_updated_at AFTER UPDATE ON system BEGIN
  UPDATE system SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- Version 0 until the current one (Altitude.schemaVersion) is stamped in the script's transaction
INSERT INTO system (version, is_initialized) VALUES (0, 0);

-- The Migration steps that have begun. Finished ones are kept, so that a Migration that was cut off resumes where it stopped.
-- The next Migration deletes them
CREATE TABLE migration_step (
  -- The schema version that the step belongs to
  version INT NOT NULL,
  key TEXT NOT NULL,
  -- A data step's own marker of the last item done, usually its ID; NULL until the first batch is saved
  position TEXT,
  done INT NOT NULL DEFAULT 0 CHECK (done >= 0),
  -- How many items a data step has; NULL for a script
  total INT CHECK (total >= 0),
  started_at DATETIME NOT NULL,
  ended_at DATETIME,
  updated_at DATETIME DEFAULT NULL,
  PRIMARY KEY (version, key),
  -- A script has no position, and a step with items done always has one to resume from
  CHECK (position IS NULL OR total IS NOT NULL),
  CHECK (done = 0 OR position IS NOT NULL)
);

CREATE TRIGGER migration_step_updated_at AFTER UPDATE ON migration_step BEGIN
  UPDATE migration_step SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- What an Admin saved on the Backup page, and the last backup run
CREATE TABLE backup (
  id INT PRIMARY KEY DEFAULT 1 CHECK (id = 1), -- the one and only row, as in system
  -- The directory on the server that the Backups go to; NULL until an Admin saves the page
  destination TEXT,
  -- The ID in the marker file of that directory, without which it is not written to
  marker_id CHAR(36),
  format TEXT NOT NULL DEFAULT 'incremental' CHECK (format IN ('incremental', 'archive')),
  leaves_out_previews TINYINT NOT NULL DEFAULT FALSE,
  includes_json_copy TINYINT NOT NULL DEFAULT FALSE,
  schedule_kind TEXT NOT NULL DEFAULT 'off' CHECK (schedule_kind IN ('off', 'daily', 'weekly')),
  -- The day of a weekly schedule, 1 for Monday to 7 for Sunday
  schedule_weekday INT NOT NULL DEFAULT 7 CHECK (schedule_weekday BETWEEN 1 AND 7),
  -- Minutes after midnight, in the server's time zone
  schedule_minute INT NOT NULL DEFAULT 180 CHECK (schedule_minute BETWEEN 0 AND 1439),
  -- How many Backups stay once a new one is made
  keep_count INT NOT NULL DEFAULT 7 CHECK (keep_count >= 1),
  schedule_saved_at DATETIME,
  -- A Server restore turned the schedule off, and no Admin has saved it since
  is_restored TINYINT NOT NULL DEFAULT FALSE,
  last_started_at DATETIME,
  -- NULL while the run is under way, or once it was cut off, until the next start marks it failed
  last_ended_at DATETIME,
  last_outcome TEXT CHECK (last_outcome IN ('succeeded', 'failed')),
  last_error TEXT,
  -- How many originals the run did not find whole on the disk
  last_missing_files INT CHECK (last_missing_files >= 0),
  updated_at DATETIME DEFAULT NULL,
  -- One save writes the three
  CHECK (
    (destination IS NULL AND marker_id IS NULL AND schedule_saved_at IS NULL)
    OR (destination IS NOT NULL AND marker_id IS NOT NULL AND schedule_saved_at IS NOT NULL)
  ),
  CHECK (schedule_kind = 'off' OR (destination IS NOT NULL AND is_restored = FALSE)),
  -- A run that ended has its outcome, with the error of a failure or the count of a success, and one under way has none of them
  CHECK (
    (last_ended_at IS NULL AND last_outcome IS NULL AND last_error IS NULL AND last_missing_files IS NULL)
    OR (
      last_started_at IS NOT NULL AND last_ended_at IS NOT NULL AND last_outcome IS NOT NULL
      AND (last_outcome = 'failed') = (last_error IS NOT NULL)
      AND (last_outcome = 'succeeded') = (last_missing_files IS NOT NULL)
    )
  )
);

CREATE TRIGGER backup_updated_at AFTER UPDATE ON backup BEGIN
  UPDATE backup SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

INSERT INTO backup (id) VALUES (1);

-- The Settings an Admin tunes, seeded with their defaults; the registry is models/Settings.scala
CREATE TABLE setting (
  name TEXT NOT NULL PRIMARY KEY,
  value TEXT NOT NULL,
  default_value TEXT NOT NULL,
  updated_at DATETIME DEFAULT NULL
);

CREATE TRIGGER setting_updated_at AFTER UPDATE ON setting BEGIN
  UPDATE setting SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

INSERT INTO setting (name, value, default_value) VALUES
  ('feature.triage.enabled', 'true', 'true'),
  ('feature.folders.enabled', 'true', 'true'),
  ('feature.albums.enabled', 'true', 'true'),
  ('feature.locations.enabled', 'true', 'true'),
  ('feature.people.enabled', 'true', 'true'),
  ('face.yunet.confidence_threshold', '0.85', '0.85'),
  ('face.yunet.nms_threshold', '0.3', '0.3'),
  ('face.detection.bounding_box_size', '1280', '1280'),
  ('face.detection.min_face_size', '50', '50'),
  ('face.recognition.cosine_distance_threshold', '0.55', '0.55'),
  ('face.recognition.match_count', '5', '5'),
  ('face.recognition.hnsw_ef_search', '100', '100'),
  ('face.suggestion.cosine_distance_threshold', '0.60', '0.60'),
  ('face.quality.enroll_threshold', '19.0', '19.0'),
  ('face.quality.keep_threshold', '17.0', '17.0'),
  ('video.faces.sample_interval_ms', '1000', '1000'),
  ('video.faces.max_sampled_frames', '120', '120'),
  ('video.faces.min_cluster_frames', '2', '2'),
  ('video.preview.min_luminance', '40', '40'),
  ('sequence.max_gap_ms', '60000', '60000'),
  ('sequence.dinov2.min_similarity', '0.80', '0.80'),
  ('sequence.siglip2.min_similarity', '0.90', '0.90'),
  ('sequence.max_hash_distance', '10', '10'),
  ('curation.blur_ratio', '0.5', '0.5'),
  ('curation.face_quality_gap', '2.0', '2.0'),
  ('curation.eyes_closed_limit', '0.15', '0.15'),
  ('curation.clipped_fraction', '0.05', '0.05'),
  ('curation.crushed_fraction', '0.05', '0.05'),
  ('curation.dark_luminance', '0.15', '0.15'),
  ('curation.bright_luminance', '0.75', '0.75'),
  ('curation.luminance_gap', '0.1', '0.1'),
  ('search.describe.min_probability', '0.00009', '0.00009'),
  ('search.describe.max_results', '1000', '1000'),
  ('search.describe.weaker_match_ratio', '0.75', '0.75'),
  ('map.tile.url', 'https://tile.openstreetmap.org/{z}/{x}/{y}.png', 'https://tile.openstreetmap.org/{z}/{x}/{y}.png'),
  ('map.tile.attribution', '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors', '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'),
  ('map.geocoder.enabled', 'false', 'false'),
  ('map.geocoder.url', 'https://nominatim.openstreetmap.org/search', 'https://nominatim.openstreetmap.org/search'),
  ('db.postgres.read_statement_timeout', '30', '30'),
  ('pipeline.shutdown_timeout', '30', '30'),
  ('import.parallelism', '0', '0'),
  ('import.history.days', '90', '90'),
  ('watch_folder.scan_interval', '10', '10'),
  ('external_folder.scan_interval', '10', '10'),
  ('external_folder.removal_limit', '50', '50'),
  ('external_folder.recovery_days', '30', '30'),
  ('external_folder.history_days', '90', '90');

-- email_key and username_key are name keys (NameKey.of), folded in Scala so both engines fold alike: SQLite's lower() folds
-- ASCII only
CREATE TABLE account (
  id CHAR(36) PRIMARY KEY,
  email TEXT NOT NULL,
  email_key TEXT NOT NULL,
  username TEXT NOT NULL,
  username_key TEXT NOT NULL,
  name TEXT NOT NULL,
  account_type TEXT NOT NULL
    CHECK (account_type IN ('Admin', 'User', 'Guest')),
  password_hash TEXT NOT NULL,
  -- A deactivated account can do nothing until it is reactivated
  is_active TINYINT NOT NULL DEFAULT 1,
  -- Only an Admin sets it
  can_create_libraries TINYINT NOT NULL DEFAULT 0,
  -- When on, every Library created later grants the account new_library_permissions (a Permission bitmask)
  grants_new_libraries TINYINT NOT NULL DEFAULT 0,
  new_library_permissions INT NOT NULL DEFAULT 0 CHECK (new_library_permissions >= 0),
  -- The account that created this one; NULL for the setup Admin, and once the creator is deleted
  created_by_account_id CHAR(36) REFERENCES account (id) ON DELETE SET NULL,
  last_login_at DATETIME,
  last_active_repo_id CHAR(36),
  -- The account's changes to the keyboard shortcuts' defaults: a shortcut's ID to its keys (models/Shortcuts.scala)
  shortcuts TEXT NOT NULL DEFAULT '{}',
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL
);

CREATE TRIGGER account_updated_at AFTER UPDATE ON account BEGIN
  UPDATE account SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- One account per email address and per username, in any case or Unicode form; a login compares the key column
CREATE UNIQUE INDEX account_01 ON account (email_key);
CREATE UNIQUE INDEX account_02 ON account (username_key);
-- The accounts an account created, whose creator its delete clears
CREATE INDEX account_03 ON account (created_by_account_id) WHERE created_by_account_id IS NOT NULL;

CREATE TABLE repository (
  id CHAR(36) PRIMARY KEY,
  name TEXT NOT NULL,
  name_key TEXT NOT NULL,
  description TEXT,
  -- No key: the repository's row is written before its root folder
  root_folder_id CHAR(36) NOT NULL,
  file_store_type VARCHAR NOT NULL,
  file_store_config TEXT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL
);

CREATE TRIGGER repository_updated_at AFTER UPDATE ON repository BEGIN
  UPDATE repository SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- A Library's name is unique instance-wide under its name key (Repository.nameKey, folded in Scala as account's keys are)
CREATE UNIQUE INDEX repository_01 ON repository (name_key);

-- An account's Permissions in a Library, a Permission bitmask (0 for a Guest, who only looks). An Admin reaches every Library
-- with no row.
CREATE TABLE repository_grant (
  account_id CHAR(36) NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  repository_id CHAR(36) NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  permissions INT NOT NULL DEFAULT 0 CHECK (permissions >= 0),
  updated_at DATETIME DEFAULT NULL,
  -- An account's grants, the lookup of a login and of the gate, and one row per pair
  PRIMARY KEY (account_id, repository_id)
);

CREATE TRIGGER repository_grant_updated_at AFTER UPDATE ON repository_grant BEGIN
  UPDATE repository_grant SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- A Library's grants, and the cascade from a deleted Library
CREATE INDEX repository_grant_01 ON repository_grant (repository_id);

-- The logins in force: a session's row is written at the login and deleted at the logout, and a session whose row is gone is over
CREATE TABLE account_session (
  -- SHA-256 of the session's token in hex. The token itself is kept nowhere, so a copy of the database logs nobody in
  token_hash CHAR(64) PRIMARY KEY,
  account_id CHAR(36) NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  expires_at DATETIME NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now'))
);

CREATE TRIGGER account_session_append_only BEFORE UPDATE ON account_session BEGIN
  SELECT RAISE(ABORT, 'account_session is append-only');
END;

-- An account's sessions, which its password change and its deactivation end, and the cascade from a deleted account
CREATE INDEX account_session_01 ON account_session (account_id);

-- Append-only account events (AuditEventType). The actor and target are snapshots of the accounts (id, name, username, email),
-- since accounts are deleted; the actor is NULL for a failed login.
CREATE TABLE audit_event (
  id CHAR(36) PRIMARY KEY,
  event TEXT NOT NULL,
  actor TEXT,
  target TEXT,
  detail TEXT,
  client_ip TEXT,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL
);

CREATE TRIGGER audit_event_updated_at AFTER UPDATE ON audit_event BEGIN
  UPDATE audit_event SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

CREATE INDEX audit_event_01 ON audit_event (created_at);

CREATE TABLE stats (
  repository_id CHAR(36) NOT NULL,
  dimension VARCHAR(60) NOT NULL,
  dim_val BIGINT NOT NULL DEFAULT 0 CHECK (dim_val >= 0),
  updated_at DATETIME DEFAULT NULL,
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE
);

CREATE TRIGGER stats_updated_at AFTER UPDATE ON stats BEGIN
  UPDATE stats SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

CREATE UNIQUE INDEX stats_01 ON stats (repository_id, dimension);

-- A Library's own value of a Library-scoped Setting; with no row, the Library follows the Default
CREATE TABLE setting_override (
  repository_id CHAR(36) NOT NULL,
  name TEXT NOT NULL,
  value TEXT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  PRIMARY KEY (repository_id, name),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE
);

CREATE TRIGGER setting_override_updated_at AFTER UPDATE ON setting_override BEGIN
  UPDATE setting_override SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

CREATE TABLE asset (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  -- The importer, until deleted, then the deleting Admin. No delete action, so an account with assets cannot be deleted before
  -- that move.
  owner_user_id CHAR(36) NOT NULL REFERENCES account (id),
  -- SHA-256 of the file, 64 lowercase hex characters (Sha256.hex)
  checksum CHAR(64) NOT NULL,
  media_type VARCHAR(64) NOT NULL,
  media_subtype VARCHAR(64) NOT NULL,
  mime_type VARCHAR(64) NOT NULL,
  width INT NOT NULL DEFAULT 0,
  height INT NOT NULL DEFAULT 0,
  -- area size of the image in pixels (width * height), past 2^31 for an image over 46,341 × 46,341: an INT is 64 bits here
  area_size INT NOT NULL,
  -- NULL for an asset in no folder: a triaged one
  folder_id CHAR(36),
  -- The External folder the asset's original is a file of (external_file); NULL for an asset whose original the Library keeps. No
  -- delete action: the assets of an External folder go before it does
  external_folder_id CHAR(36),
  filename TEXT NOT NULL,
  size_bytes BIGINT NOT NULL,
  is_recycled TINYINT NOT NULL DEFAULT 0,
  is_triaged TINYINT NOT NULL DEFAULT 0,
  is_purged TINYINT NOT NULL DEFAULT 0,
  -- When the recycle that put the asset in the trash ran, one stamp for all it recycled, UTC; NULL out of the trash. An Undo
  -- restores only the assets still carrying the stamp of its own recycle, so it never undoes a later one.
  recycled_at DATETIME,
  -- A Recoverable asset: an External asset whose file is gone, removed as any is, but kept whole until its file comes back in its
  -- External folder or its Recovery window ends: its Faces, Edit and Preview stay with it, and its albums and Locations are kept
  -- aside (recoverable_membership). Where its file was (recoverable_asset) is written and deleted with this flag
  is_recoverable TINYINT NOT NULL DEFAULT 0,
  is_pipeline_processed TINYINT NOT NULL DEFAULT 0,
  -- Whether faces were looked for in the asset's file as it is now, whatever was found. False for one that was imported, or whose
  -- file was rewritten, while the Library had People off (FaceScanService)
  is_face_scanned TINYINT NOT NULL DEFAULT 0,
  -- Camera wall-clock time, with no zone. NULL means unknown and forms the native-position "No date" group.
  original_created_at DATETIME,
  -- CaptureDateSource.dbValue: which metadata rung won; NULL when no capture time was resolved.
  original_created_at_source TEXT,
  -- WGS84 decimal degrees, parsed from the file's GPS metadata (GeoLocationResolver) at import, and again when the
  -- rewritten file of an External asset is refreshed. NULL when it carried none.
  latitude REAL,
  longitude REAL,
  -- How long a Video or an animated GIF plays; NULL for a still image.
  duration_ms INTEGER,
  -- Image quality (ImageQuality): the metrics and the 0 to 100 score of a still image, measured at import. The five are NULL
  -- together for a Video, an animated image, or a still image the pipeline did not measure.
  sharpness REAL,
  luminance REAL,
  clipped_highlights REAL,
  crushed_shadows REAL,
  image_quality INTEGER,
  -- The DCT perceptual hash of a still image, 64 bits as a signed integer, compared by Hamming distance; NULL as the five are.
  perceptual_hash BIGINT,
  -- The Sequence the image is in while in triage: the id its members share. A Sequence has no table; it exists while some
  -- asset carries its id. NULL for a sorted asset, a Video or an animated image.
  sequence_id CHAR(36),
  -- The primary of the Stack that hides the asset; NULL for a primary and for an asset in no Stack. A Stack has no table: it is
  -- a primary and the live assets that name it. An asset in the trash keeps it, for a restore to put the Stack back together
  stack_primary_id CHAR(36),
  -- The revision of the edited Preview and Display image, carried in their URLs as a cache key; 0 when there are none, so the
  -- original's are shown
  edit_rev INTEGER NOT NULL DEFAULT 0,
  -- The Preview is still to be made from the original, as a Server restore did not have it (PreviewService)
  needs_preview TINYINT NOT NULL DEFAULT 0,
  -- The importer record (AccountSnapshot) as JSON, written at import, which outlives the account
  original_owner TEXT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  -- SortKey.of(filename), which the file name sort orders by: natural order (SortKey). Read by that sort alone, so after
  -- the columns every read selects, ahead of the bulky ones
  filename_sort BLOB NOT NULL,
  -- The bulky columns come last, the most read first: a row past the page size (4 KB) spills into overflow pages, and reading
  -- a column walks the overflow of every large value before it. So: the metadata JSON every general read selects,
  -- the Histogram (1 KB, read only for a Curation set), the Scene embeddings (about 6 KB, read by the Sequence candidates and a
  -- Describe scan), then the raw extracted metadata, the largest and least read.
  public_metadata TEXT,
  -- The Histogram of a still image: luminance, red, green and blue, 64 bins each of the pixel fraction, as 1,024 bytes of
  -- little-endian float32; NULL as the five Image quality columns are.
  histogram BLOB,
  -- The Scene embeddings of a still image, unit vectors the Sequence rule compares by cosine, as 768 little-endian float32
  -- values each: DINOv2 ViT-B/14's pooled CLS token and SigLIP 2 ViT-B/16's pooled image output. NULL for a Video, an animated
  -- image, or a still image the model could not embed. Only the Sequence candidates' statement selects them. A Describe search
  -- also ranks by SigLIP 2's in the database: sqlite-vector scans the column, which each connection registers as it opens.
  dinov2_embedding BLOB,
  siglip2_embedding BLOB,
  extracted_metadata TEXT,
  -- An External asset is sorted as it is imported, so it is never triaged nor in a Sequence, and goes to the trash only as it is
  -- marked for purging, never to be found or restored there
  CHECK (
    external_folder_id IS NULL
    OR (is_triaged = FALSE AND sequence_id IS NULL AND (is_recycled = FALSE OR is_purged = TRUE))
  ),
  -- Only an External asset is recoverable, and only as its removal leaves it: recycled and marked for purging, so every read that
  -- leaves those out leaves it out too, and stamped with the time of its removal, from which its Recovery window is counted
  CHECK (
    is_recoverable = FALSE
    OR (external_folder_id IS NOT NULL AND is_recycled = TRUE AND is_purged = TRUE AND recycled_at IS NOT NULL)
  ),
  CHECK (stack_primary_id <> id),
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  -- No delete action: a deleted folder is recycled, and its row goes only once no asset is in it (FolderDao.getSpent)
  FOREIGN KEY (repository_id, folder_id) REFERENCES folder (repository_id, id),
  -- No delete action: the purge of a primary first takes it off the assets that still name it (AssetDao.lockPurged)
  FOREIGN KEY (repository_id, stack_primary_id) REFERENCES asset (repository_id, id),
  FOREIGN KEY (repository_id, external_folder_id) REFERENCES external_folder (repository_id, id)
);

-- Only a change to the asset itself stamps it, as the Date Updated sort shows it, so the trigger names the columns: its name
-- and folder, its way out of Triage and in and out of the trash, a render of its Edit, and the completion of its import, so
-- every asset a search finds has a stamp. The app's bookkeeping (the owner, the importer record, the Sequence) is left out: an
-- account's change would otherwise stamp everything it imported at once. So is the Stack, as an album is.
CREATE TRIGGER asset_updated_at AFTER UPDATE OF
  filename, folder_id, is_triaged, is_recycled, edit_rev, is_pipeline_processed
ON asset BEGIN
  UPDATE asset SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- One live asset per content in a repository; the recycle bin may hold any number of copies of it. A statement that binds the
-- flag as a number matches the predicate; one that binds it as text does not.
CREATE UNIQUE INDEX asset_01 ON asset (repository_id, checksum) WHERE is_recycled = FALSE;
-- Capture-day grouping: the camera date, then the raw timestamp (both camera-local wall-clock text), so a day range or
-- day-count probe seeks directly and a grouped, date-sorted page reads in index order. Its trailing columns carry the ID and the
-- folder (a pass testing text membership, a folder or a day reads the index, not the table), the triage flag (the repository
-- view leaves triaged assets out), the import time (a Date Taken page within a Date Imported range tests the range on the
-- index) and the Stack's primary, as every index below that a search reads alone does: every page and count leaves out the
-- assets that a Stack hides.
CREATE INDEX asset_search_date_taken ON asset (
  repository_id, is_recycled, is_pipeline_processed, date(original_created_at), original_created_at, id, folder_id, is_triaged,
  created_at, stack_primary_id
);
-- The default flat sort, Date Imported, read from the index alone: its trailing columns carry the ID, the triage flag, the
-- capture time, so a page within a Date Taken range tests the range on the index, and the Stack's primary
CREATE INDEX asset_search_created ON asset (
  repository_id, is_recycled, is_pipeline_processed, created_at, id, is_triaged, original_created_at, stack_primary_id
);
-- The triage view: only triaged assets, by Date Imported and by capture day, so a small triage set in a large library is read
-- without passing over the library. Neither carries the other date: only the triage view reads them, where a date range tests
-- a triage set, not the library. The capture-day one also carries the folder, so the Triage summary reads it alone, not the
-- table: the ID the Location and people to-dos test, the folder No folder tests and the capture time No Date Taken tests. A
-- statement that binds the flag as a number matches the predicate; one that binds it as text does not.
CREATE INDEX asset_triage_created ON asset (
  repository_id, is_recycled, is_pipeline_processed, created_at, id, stack_primary_id
) WHERE is_triaged = TRUE;
CREATE INDEX asset_triage_date_taken ON asset (
  repository_id, is_recycled, is_pipeline_processed, date(original_created_at), original_created_at, id, folder_id,
  stack_primary_id
) WHERE is_triaged = TRUE;
-- The undated Sequence candidates: triaged assets with no capture time, by owner and size in Date Imported order, so an undated
-- import walks its owner's frames of its size backwards from the newest and stops at its cap, whatever else triage holds
CREATE INDEX asset_triage_undated ON asset (repository_id, owner_user_id, width, height, created_at, id)
  WHERE is_triaged = TRUE AND original_created_at IS NULL;
-- Folder browsing and the folder source of Search text; it also lets an OR of text sources be planned as a multi-index OR
CREATE INDEX asset_folder ON asset (folder_id);
-- The assets of an External folder: whether any is left, and the key's check when it is deleted
CREATE INDEX asset_external ON asset (external_folder_id) WHERE external_folder_id IS NOT NULL;
-- Map viewport queries: a bounding-box range over the located assets of a repository only. It carries the ID and the capture
-- time a map cell is ranked by, the triage flag and the Stack's primary, so a viewport's own points are read from the index
-- alone.
CREATE INDEX asset_geo ON asset (
  repository_id, is_recycled, is_pipeline_processed, latitude, longitude, id, original_created_at, is_triaged, stack_primary_id
) WHERE latitude IS NOT NULL;
-- A Library's Sequences and their members: the Curation queue and its count, a Sequence's frames and their count, their
-- repointing when Sequences merge, and the pages grouped by Sequence. Led by the Library, so none of these reads another
-- Library's Sequences.
CREATE INDEX asset_sequence ON asset (repository_id, sequence_id) WHERE sequence_id IS NOT NULL;
-- The assets that name a Stack's primary, whose number is the Library's hidden assets and not its size: the sizes and members
-- of the Stacks on a page, the members an operation locks with their primary, the hidden assets under a whole search, those an
-- album's or a Location's count leaves out, and the key's check as a primary is purged
CREATE INDEX asset_stack ON asset (repository_id, stack_primary_id, is_recycled, id) WHERE stack_primary_id IS NOT NULL;
-- The assets in which nobody has looked for faces, oldest first (FaceScanService)
CREATE INDEX asset_face_scan ON asset (repository_id, created_at, id) WHERE is_face_scanned = FALSE;
-- An account's assets in every Library, for the account key's check on delete
CREATE INDEX asset_owner ON asset (owner_user_id);
-- The assets whose Previews the start makes. It carries the ID, so that the read of them all skips the wide rows
CREATE INDEX asset_needs_preview ON asset (repository_id, id) WHERE needs_preview = TRUE;
-- The assets an account imported, in every Library, by importer record ID: rewriting the records when the account changes
CREATE INDEX asset_importer ON asset (json_extract(original_owner, '$.id'));

-- An asset's Edit, its edit version and the edit version its edited images were rendered from. No row until the first save;
-- the original is never written.
CREATE TABLE asset_edit (
  repository_id CHAR(36) NOT NULL,
  asset_id CHAR(36) NOT NULL PRIMARY KEY,
  -- The Edit (EditRecipe's JSON), the identity once reverted to the original
  recipe TEXT NOT NULL,
  -- 1 at the first save, one more at each save; a save names the one it was built on. Not the recipe's format `version`
  edit_version INTEGER NOT NULL,
  -- The edit version whose edited images are stored; NULL before the first render, and again once the original is
  -- replaced
  rendered_version INTEGER,
  -- The highest revision that a render has taken for edited images of the asset, so none is ever used twice (asset.edit_rev)
  last_rev INTEGER NOT NULL DEFAULT 0,
  -- The Edit is not the identity: it changes a pixel
  is_edited BOOLEAN NOT NULL,
  -- The edited size (EditRecipe.editedSize)
  width INTEGER NOT NULL,
  height INTEGER NOT NULL,
  updated_by_account_id CHAR(36) REFERENCES account (id) ON DELETE SET NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER asset_edit_updated_at AFTER UPDATE ON asset_edit BEGIN
  UPDATE asset_edit SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- The startup requeue of the renders: the Edits whose edit version is not rendered
CREATE INDEX asset_edit_01 ON asset_edit (repository_id) WHERE rendered_version IS NOT edit_version;
-- The Edits an account saved last, for the key's delete action when the account is deleted
CREATE INDEX asset_edit_02 ON asset_edit (updated_by_account_id) WHERE updated_by_account_id IS NOT NULL;

CREATE TABLE person_label (
  id INTEGER PRIMARY KEY AUTOINCREMENT
);

CREATE TABLE person (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  -- An unnamed person's is "Unknown <n>", n drawn from person_label
  name TEXT NOT NULL,
  name_key TEXT NOT NULL,
  -- SortKey.of(name), which the list orders by: natural order (SortKey), case and accents aside
  name_sort BLOB NOT NULL,
  -- One of the person's own Faces, which the code checks; the key refuses a non-Face. NULL for a person with no Face. A single
  -- column: a composite key's SET NULL would clear the person's repository_id too. Every path that deletes a cover Face picks
  -- another cover, before the delete or in its transaction, so the delete action only backs that up.
  cover_face_id CHAR(36) REFERENCES face (id) ON DELETE SET NULL,
  -- The assets outside the trash the person has a face on, triaged ones included (what a search for the person finds with
  -- triaged items shown); not the face rows
  num_of_faces INT NOT NULL DEFAULT 0,
  is_named TINYINT NOT NULL DEFAULT 0,
  is_hidden TINYINT NOT NULL DEFAULT 0,
  is_bad_match TINYINT NOT NULL DEFAULT 0,
  is_deleted TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE
);

CREATE TRIGGER person_updated_at AFTER UPDATE ON person BEGIN
  UPDATE person SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- The partial person indexes cover the live people, which every person query reads; a merged-away person keeps its name and
-- cover face, which another person may take. The predicates are written as the queries write them: SQLite uses a partial index
-- only for a query whose own terms imply it, and `is_deleted = FALSE` does not imply `is_deleted = 0`.
-- person_01: name_key is the person's name key (PersonService.nameKey, folded in Scala), an unnamed person's "unknown 42", so a
-- live name is unique under that fold: case in any script, canonical and compatibility forms
CREATE UNIQUE INDEX person_01 ON person (repository_id, name_key)
    WHERE is_deleted = FALSE AND is_bad_match = FALSE;

CREATE UNIQUE INDEX person_02 ON person (cover_face_id)
    WHERE is_deleted = FALSE;

CREATE INDEX person_03 ON person (repository_id, is_bad_match, num_of_faces, is_hidden, is_named)
    WHERE is_deleted = FALSE;
-- Every person whose cover is a Face, a merged-away one included, for the cover's key when the Face is deleted
CREATE INDEX person_04 ON person (cover_face_id);

-- Two people marked as different, so never suggested for a merge (PersonService.mergeSuggestions). The lesser ID is always
-- person_id, so a pair has one row
CREATE TABLE person_distinct (
  repository_id CHAR(36) NOT NULL,
  person_id CHAR(36) NOT NULL,
  other_person_id CHAR(36) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  CHECK (person_id < other_person_id),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, person_id) REFERENCES person (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, other_person_id) REFERENCES person (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER person_distinct_updated_at AFTER UPDATE ON person_distinct BEGIN
  UPDATE person_distinct SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- One row per pair; with the next index, serves the cascade from a deleted Person
CREATE UNIQUE INDEX person_distinct_01 ON person_distinct (person_id, other_person_id);
CREATE INDEX person_distinct_02 ON person_distinct (other_person_id);

CREATE TABLE face (
  id CHAR(36) PRIMARY KEY,
  asset_id CHAR(36) NOT NULL,
  x1 INT NOT NULL,
  y1 INT NOT NULL,
  repository_id CHAR(36) NOT NULL,
  person_id CHAR(36) NOT NULL,
  width INT NOT NULL,
  height INT NOT NULL,
  detection_score FLOAT NOT NULL,
  features BLOB NOT NULL,
  -- SHA-256 of the raw crop PNG, 64 lowercase hex characters (Sha256.hex)
  checksum CHAR(64) NOT NULL,
  -- The Frame time of a Face in a Video, where its crop and box were taken from; NULL for a Face in an image.
  frame_time_ms INTEGER,
  -- L2 norm of the raw ArcFace embedding: higher is a more recognizable face. See face.quality.* in Settings.scala.
  quality FLOAT NOT NULL,
  -- An enrolled Face can start a Person and is a candidate in the vector search; a match-only Face can only join one.
  is_enrolled BOOLEAN NOT NULL,
  -- How much fine detail the box holds at the measurement scale (ImageMeasurement), comparable only between Faces of one Person
  -- at a similar size; NULL for a Face in a Video, a box too small to say, or an image that could not be measured
  sharpness REAL,
  -- How far apart the eyelids are, as a fraction of the eye's width, the mean of both eyes (EyeOpenness), comparable only
  -- between Faces of one Person; NULL for a Face in a Video, a face turned too far, eyes too small to say, or a face the mesh
  -- could not read
  eye_openness REAL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id, person_id) REFERENCES person (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE
);

CREATE TRIGGER face_updated_at AFTER UPDATE ON face BEGIN
  UPDATE face SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- A crop is unique within its asset: two assets may share a byte-identical frame (a trimmed video copy, a re-exported photo).
-- Leading with the asset, it serves the purge cascade.
CREATE UNIQUE INDEX face_01 ON face (asset_id, repository_id, checksum);
-- A person's faces, best first; the asset rides along, so the person source of Search text reads the index alone
CREATE INDEX face_02 ON face (person_id, detection_score, asset_id);
-- An asset's people, read from the index alone: the per-asset probes of Search text. PostgreSQL's face_01 includes the person;
-- here a trailing column of face_01 would make the crop unique per person instead of per asset.
CREATE INDEX face_04 ON face (asset_id, repository_id, person_id);

CREATE TABLE folder (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  name VARCHAR(255) NOT NULL,
  name_key TEXT NOT NULL,
  -- The root folder is its own parent, which its insert satisfies: the key is checked once the row is in. No delete action: a
  -- deleted folder is recycled, and its row goes only once nothing refers to it (FolderDao.getSpent).
  parent_id CHAR(36) NOT NULL,
  is_recycled TINYINT NOT NULL DEFAULT 0,
  -- Whether it is a Triaged folder (CONTEXT.md)
  is_triaged TINYINT NOT NULL DEFAULT 0,
  -- The External folder it is in, as its top folder or one of those that mirror its directory; NULL for one of the Library's own.
  -- No delete action: the folders of an External folder go before it does
  external_folder_id CHAR(36),
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, parent_id) REFERENCES folder (repository_id, id),
  FOREIGN KEY (repository_id, external_folder_id) REFERENCES external_folder (repository_id, id)
);

CREATE TRIGGER folder_updated_at AFTER UPDATE ON folder BEGIN
  UPDATE folder SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- A folder's name is unique among its siblings; it also lists a repository's folders
CREATE UNIQUE INDEX folder_02 ON folder (repository_id, parent_id, name_key);
-- A folder's children, live or recycled
CREATE INDEX folder_03 ON folder (parent_id, is_recycled);
-- The folders of an External folder: the key's check when it is deleted
CREATE INDEX folder_04 ON folder (external_folder_id) WHERE external_folder_id IS NOT NULL;

CREATE TABLE album (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  name VARCHAR(255) NOT NULL,
  name_key TEXT NOT NULL,
  -- SortKey.of(name), which the list orders by: natural order (SortKey), case and accents aside
  name_sort BLOB NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE
);

CREATE TRIGGER album_updated_at AFTER UPDATE ON album BEGIN
  UPDATE album SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

CREATE UNIQUE INDEX album_01 ON album (repository_id, name_key);

CREATE TABLE album_asset (
  repository_id CHAR(36) NOT NULL,
  album_id CHAR(36) NOT NULL,
  asset_id CHAR(36) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, album_id) REFERENCES album (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER album_asset_updated_at AFTER UPDATE ON album_asset BEGIN
  UPDATE album_asset SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

CREATE UNIQUE INDEX album_asset_01 ON album_asset (album_id, asset_id);
-- An asset's albums, read from the index alone: the purge cascade and the per-asset probes of Search text
CREATE INDEX album_asset_02 ON album_asset (asset_id, album_id);

-- A user-defined place. Categories (kind 'category') are pure containers, one level deep; Locations (kind 'location') are a pin
-- and hold assets through location_asset. Both kinds share one name pool per repository.
CREATE TABLE location (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  -- NULL = top level. No cascade: deleting a Category moves its Locations to the top level first (LocationService).
  category_id CHAR(36),
  kind VARCHAR(16) NOT NULL,
  name VARCHAR(255) NOT NULL,
  name_key TEXT NOT NULL,
  -- SortKey.of(name), which the list orders by: natural order (SortKey), case and accents aside
  name_sort BLOB NOT NULL,
  latitude REAL,
  longitude REAL,
  -- Whether it is a Triaged Location (CONTEXT.md), which either kind can be
  is_triaged TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  CHECK (kind IN ('category', 'location')),
  CHECK (kind <> 'category' OR (category_id IS NULL AND latitude IS NULL AND longitude IS NULL)),
  CHECK (kind <> 'location' OR (latitude IS NOT NULL AND longitude IS NOT NULL)),
  CHECK (latitude BETWEEN -90 AND 90),
  CHECK (longitude BETWEEN -180 AND 180),
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, category_id) REFERENCES location (repository_id, id)
);

CREATE TRIGGER location_updated_at AFTER UPDATE ON location BEGIN
  UPDATE location SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

CREATE UNIQUE INDEX location_01 ON location (repository_id, name_key);
-- A category's Locations: moving them to the top level, and the check that keeps a deleted category from orphaning one
CREATE INDEX location_02 ON location (category_id, repository_id);

CREATE TABLE location_asset (
  repository_id CHAR(36) NOT NULL,
  location_id CHAR(36) NOT NULL,
  asset_id CHAR(36) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, location_id) REFERENCES location (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER location_asset_updated_at AFTER UPDATE ON location_asset BEGIN
  UPDATE location_asset SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

CREATE UNIQUE INDEX location_asset_01 ON location_asset (location_id, asset_id);
-- An asset's Locations, read from the index alone: the purge cascade and the per-asset probes of Search text
CREATE INDEX location_asset_02 ON location_asset (asset_id, location_id);

CREATE TABLE custom_field (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  name TEXT NOT NULL,
  name_key TEXT NOT NULL,
  -- SortKey.of(name), which the list orders by: natural order (SortKey), case and accents aside
  name_sort BLOB NOT NULL,
  field_type TEXT NOT NULL CHECK (field_type IN ('keyword', 'text', 'date', 'number', 'boolean', 'url')),
  color TEXT CHECK (color IN ('red', 'orange', 'yellow', 'green', 'teal', 'blue', 'purple', 'pink')),
  is_multiple TINYINT NOT NULL,
  -- Whether the field takes only its Presets. Stored, not worked out from them, or deleting the last would open it to any value
  has_presets TINYINT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  CHECK (field_type <> 'text' OR color IS NULL),
  CHECK (field_type NOT IN ('text', 'boolean') OR (is_multiple = FALSE AND has_presets = FALSE)),
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE
);

CREATE TRIGGER custom_field_updated_at AFTER UPDATE ON custom_field BEGIN
  UPDATE custom_field SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

CREATE UNIQUE INDEX custom_field_01 ON custom_field (repository_id, name_key);

CREATE TABLE custom_field_preset (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  field_id CHAR(36) NOT NULL,
  position INT NOT NULL,
  -- The value, in the column of the field's type: a keyword or a URL, a number, or a day
  value_text TEXT,
  value_number DECIMAL,
  value_date DATE,
  -- Two values of a field that have the same key are the same value
  value_key TEXT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  CHECK (
    (value_text IS NOT NULL AND value_number IS NULL AND value_date IS NULL)
    OR (value_text IS NULL AND value_number IS NOT NULL AND value_date IS NULL)
    OR (value_text IS NULL AND value_number IS NULL AND value_date IS NOT NULL)
  ),
  -- With the field, so that a foreign key to a Preset can require that it belongs to a given field
  UNIQUE (id, field_id, repository_id),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, field_id) REFERENCES custom_field (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER custom_field_preset_updated_at AFTER UPDATE ON custom_field_preset BEGIN
  UPDATE custom_field_preset SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- A field has each value as a Preset only once. The index also serves reading a field's Presets and the cascade from a deleted field
CREATE UNIQUE INDEX custom_field_preset_01 ON custom_field_preset (field_id, value_key);

CREATE TABLE custom_field_value (
  repository_id CHAR(36) NOT NULL,
  asset_id CHAR(36) NOT NULL,
  field_id CHAR(36) NOT NULL,
  -- The Preset that is the value, or NULL for a value of the asset's own, in the column of the field's type
  preset_id CHAR(36),
  value_text TEXT,
  value_number DECIMAL,
  value_date DATE,
  value_boolean TINYINT,
  -- Two values of the asset's own in a field that have the same key are the same value. NULL for a Preset, which has the key
  -- itself, and in a text field, where an asset has only one value
  value_key TEXT,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  CHECK (
    (preset_id IS NOT NULL AND value_text IS NULL AND value_number IS NULL AND value_date IS NULL AND value_boolean IS NULL)
    OR (preset_id IS NULL AND value_text IS NOT NULL AND value_number IS NULL AND value_date IS NULL AND value_boolean IS NULL)
    OR (preset_id IS NULL AND value_text IS NULL AND value_number IS NOT NULL AND value_date IS NULL AND value_boolean IS NULL)
    OR (preset_id IS NULL AND value_text IS NULL AND value_number IS NULL AND value_date IS NOT NULL AND value_boolean IS NULL)
    OR (preset_id IS NULL AND value_text IS NULL AND value_number IS NULL AND value_date IS NULL AND value_boolean IS NOT NULL)
  ),
  CHECK ((value_key IS NULL) = (preset_id IS NOT NULL) OR value_text IS NOT NULL),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, field_id) REFERENCES custom_field (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, field_id, preset_id) REFERENCES custom_field_preset (repository_id, field_id, id) ON DELETE CASCADE
);

CREATE TRIGGER custom_field_value_updated_at AFTER UPDATE ON custom_field_value BEGIN
  UPDATE custom_field_value SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- An asset has a Preset only once. The index also serves reading an asset's values, the purge cascade and, from the index alone,
-- the per-asset probes of Search text
CREATE UNIQUE INDEX custom_field_value_01 ON custom_field_value (asset_id, preset_id);
-- An asset has a value of its own only once in a field. Led by the field, the index also serves the cascade from a deleted field
CREATE UNIQUE INDEX custom_field_value_02 ON custom_field_value (field_id, asset_id, value_key);
-- Serves reading a Preset's assets for Search text, from the index alone, and the cascade from a deleted Preset. Without the
-- field here, PostgreSQL can read all the values of the field for each deleted Preset while the table has no statistics
CREATE INDEX custom_field_value_03 ON custom_field_value (preset_id, field_id, asset_id) WHERE preset_id IS NOT NULL;
-- An asset has only one value in a text field. A text has no key for custom_field_value_02 to compare
CREATE UNIQUE INDEX custom_field_value_04 ON custom_field_value (asset_id, field_id) WHERE preset_id IS NULL AND value_key IS NULL;

-- id is the declared key the full-text index follows: an implicit rowid may be renumbered by VACUUM
CREATE TABLE search_document (
  id INTEGER PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  asset_id CHAR(36) NOT NULL,
  body TEXT NOT NULL,
  updated_at DATETIME DEFAULT NULL,
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER search_document_updated_at AFTER UPDATE ON search_document BEGIN
  UPDATE search_document SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- An asset has one document. Leading with the asset, it serves the purge cascade and the per-asset probes of Search text; the
-- upsert's ON CONFLICT (repository_id, asset_id) still finds it, since a conflict target names a set of columns.
CREATE UNIQUE INDEX search_document_01 ON search_document (asset_id, repository_id);

-- The full-text index over search_document.body. It stores no text of its own (external content) and is kept in step by the
-- triggers below. body holds words already split by the application, so the tokenizer takes them as they are. The slash is part of
-- the word "/x", which the application puts between two texts so that no phrase matches across them.
CREATE VIRTUAL TABLE search_document_fts USING fts5 (
  body,
  content='search_document',
  content_rowid='id',
  tokenize="unicode61 remove_diacritics 0 tokenchars '/'",
  prefix='2 3 4'
);

CREATE TRIGGER search_document_after_insert AFTER INSERT ON search_document BEGIN
  INSERT INTO search_document_fts (rowid, body) VALUES (new.id, new.body);
END;

-- An external-content index is told what to forget with the text it was given: a 'delete' command carrying the old row
CREATE TRIGGER search_document_after_delete AFTER DELETE ON search_document BEGIN
  INSERT INTO search_document_fts (search_document_fts, rowid, body) VALUES ('delete', old.id, old.body);
END;

-- Of the body alone: the update time's trigger updates the row again, which changes no text
CREATE TRIGGER search_document_after_update AFTER UPDATE OF body ON search_document BEGIN
  INSERT INTO search_document_fts (search_document_fts, rowid, body) VALUES ('delete', old.id, old.body);
  INSERT INTO search_document_fts (rowid, body) VALUES (new.id, new.body);
END;

-- A directory on the server scanned for one Library, importing the files that arrive in it. Files are only copied out of it,
-- and deleted from it when it deletes imported files.
CREATE TABLE import_watch_folder (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  name TEXT NOT NULL,
  -- SortKey.of(name), which the list orders by: natural order (SortKey), case and accents aside
  name_sort BLOB NOT NULL,
  -- The absolute path as entered. Unique in the instance; the code also refuses an overlap, in any Library
  path TEXT NOT NULL UNIQUE,
  -- The folder its files go into, the directory's tree mirrored under it; NULL = Triage
  dest_folder_id CHAR(36),
  -- Whether a file is deleted from the directory once it is imported, or is a duplicate of an asset of the Library
  deletes_imported TINYINT NOT NULL DEFAULT 0,
  -- Paused by an Admin, because its owner was deactivated or is no Admin any more, or by a Server restore
  is_paused TINYINT NOT NULL DEFAULT 0,
  -- The Admin who added or last edited it, who owns what it imports. No delete action: a deleted Admin's Watch folders pass
  -- to the deleting Admin first, as its assets do
  account_id CHAR(36) NOT NULL REFERENCES account (id),
  -- Why it is paused, unless an Admin paused it; otherwise why its directory is unavailable, as its last scan found it
  status_reason TEXT,
  -- When its directory was last walked; NULL until the first scan that finds it available
  last_scan_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  -- No delete action: a deleted folder is recycled, and its row goes only once no Watch folder imports into it
  -- (FolderDao.getSpent)
  FOREIGN KEY (repository_id, dest_folder_id) REFERENCES folder (repository_id, id)
);

CREATE TRIGGER import_watch_folder_updated_at AFTER UPDATE ON import_watch_folder BEGIN
  UPDATE import_watch_folder SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- A Library's Watch folders: its list, and the cascade from a deleted Library
CREATE INDEX import_watch_folder_01 ON import_watch_folder (repository_id);
-- An Admin's Watch folders in every Library: pausing them, passing them on when the Admin is deleted, and the key's check
CREATE INDEX import_watch_folder_02 ON import_watch_folder (account_id);

-- A Watch folder's memory of a file, by its path: what the last scan saw and what became of it. A file is read once a scan
-- finds the size and modified time a scan saw at least 5 seconds before, and not again while they stay.
CREATE TABLE watch_folder_file (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  watch_folder_id CHAR(36) NOT NULL,
  -- The file's path under the watched directory, its names separated by "/"
  rel_path TEXT NOT NULL,
  size_bytes BIGINT NOT NULL,
  -- The file's modified time in milliseconds since the epoch: compared for equality, never shown
  modified_at BIGINT NOT NULL,
  -- seen: not read yet, or changed since; handled: imported, or a duplicate of an asset of the Library; imported: the same, and
  -- to be deleted once the store has its original whole and no External folder can have it; final: unsupported or undecodable, or
  -- an External folder's, until the file changes; retry: failed, to be read again; parked: failed `attempts` times, left alone
  state TEXT NOT NULL DEFAULT 'seen'
    CHECK (state IN ('seen', 'handled', 'imported', 'final', 'retry', 'parked')),
  attempts INT NOT NULL DEFAULT 0 CHECK (attempts >= 0),
  -- When a scan last found the file, to the day (a scan moves it once it is a day old); an absent file is forgotten once this
  -- passes the retention period. For a file not read yet, when it was first seen as it is, from which its rest is counted
  last_seen_at DATETIME NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, watch_folder_id) REFERENCES import_watch_folder (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER watch_folder_file_updated_at AFTER UPDATE ON watch_folder_file BEGIN
  UPDATE watch_folder_file SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- A Watch folder's memory, which a scan reads whole, and a file of it by its path; the cascade from a removed Watch folder
CREATE UNIQUE INDEX watch_folder_file_01 ON watch_folder_file (watch_folder_id, rel_path);

-- An External folder (CONTEXT.md): a directory on the server that one Library shows as it is, as a folder at its top level. Its
-- files are read where they are, and never written, moved or deleted.
CREATE TABLE external_folder (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  -- Its top folder, which has its name. The two rows refer to each other, so this key is checked at the commit: this row is
  -- inserted first and deleted last
  folder_id CHAR(36) NOT NULL,
  -- The absolute path as entered. Unique in the Library, as another one may show the same directory; the code also refuses an
  -- overlap with an External folder of the Library or a Watch folder of any
  path TEXT NOT NULL,
  -- An Admin's edit led it to another directory, which no scan has found to have every original yet: whatever is gone from it or
  -- is another picture there is held, however few they are, as the path may be wrong
  is_path_unproven TINYINT NOT NULL DEFAULT 0,
  -- Paused by an Admin, or because its owner was deactivated or is no Admin any more
  is_paused TINYINT NOT NULL DEFAULT 0,
  -- The Admin who added or last edited it, who owns the assets its scans add. No delete action: a deleted Admin's External
  -- folders pass to the deleting Admin first, as its assets do
  account_id CHAR(36) NOT NULL REFERENCES account (id),
  -- Why it is paused, when its owner is why; otherwise why its directory is unavailable, as its last scan found it
  status_reason TEXT,
  -- When its directory was last walked; NULL until the first scan that finds it available
  last_scan_at DATETIME,
  -- What that scan went past in a directory it could otherwise read: directories that could not be read, files it skipped. NULL
  -- for nothing. Unlike status_reason it does not make the External folder unavailable
  scan_note TEXT,
  -- On a Removal hold (CONTEXT.md) while not NULL: the files that were gone by this time (external_file.gone_at) are held, and a
  -- scan removes none until an Admin has decided or they are back
  held_up_to DATETIME,
  -- An Admin removed it: it is in no list any more, and its name and path are free. Its assets are Recoverable assets, and
  -- the row goes once its Recovery window has ended or it was purged now, and they are purged
  -- (ExternalFolderService.finishRemovals). Until then an Admin may restore it (ExternalFolderService.restore)
  is_removed TINYINT NOT NULL DEFAULT 0,
  -- When it was removed, from which its Recovery window is counted, as are those of the assets it removed (asset.recycled_at);
  -- NULL while it is not
  removed_at DATETIME,
  -- An Admin purged it now as it was removed (ExternalFolderService.purgeNow): its Recoverable assets are purged, and the row goes
  -- once they are, before its Recovery window ends
  is_purged TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  -- One that was removed has the time of it, and no other has one
  CHECK ((is_removed = FALSE AND removed_at IS NULL) OR (is_removed = TRUE AND removed_at IS NOT NULL)),
  -- Only one that was removed is purged now, and it stays removed
  CHECK (is_removed = TRUE OR is_purged = FALSE),
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, folder_id) REFERENCES folder (repository_id, id) DEFERRABLE INITIALLY DEFERRED
);

CREATE TRIGGER external_folder_updated_at AFTER UPDATE ON external_folder BEGIN
  UPDATE external_folder SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- A Library's External folders, by their paths: one to a path, but for those that were removed and wait for their rows to go
CREATE UNIQUE INDEX external_folder_01 ON external_folder (repository_id, path) WHERE is_removed = FALSE;
-- An Admin's External folders in every Library: pausing them, passing them on when the Admin is deleted, and the key's check
CREATE INDEX external_folder_02 ON external_folder (account_id);
-- The External folder a folder is the top of, one at most: the key is checked as the folder is deleted (FolderDao.getSpent)
CREATE UNIQUE INDEX external_folder_03 ON external_folder (folder_id);

-- An External folder's memory of a file of its directory, by its path: what the last scan saw, and the asset it is the original
-- of. An External asset's original is found by it alone.
CREATE TABLE external_file (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  external_folder_id CHAR(36) NOT NULL,
  -- The file's path under the directory, its names separated by "/"
  rel_path TEXT NOT NULL,
  size_bytes BIGINT NOT NULL,
  -- The file's modified time in milliseconds since the epoch: compared for equality, never shown
  modified_at BIGINT NOT NULL,
  -- When a scan first found the file with this size and modified time, from which its rest is counted: a file that is still being
  -- written is not read
  found_at DATETIME NOT NULL,
  -- When a scan first found the file gone, which no scan has found since; NULL for one that is there as far as the scans can tell
  gone_at DATETIME,
  -- For a file that is gone, when a scan last found that it may have been there until then: another file changed or went that may
  -- have been it (it had its content, or was not read and had its size), a directory that may have had it was opened, or the scans
  -- had a gap before that one (a start, a resume, a walk that could not look). NULL for none. The scans that miss the file count
  -- from the later of the two
  maybe_seen_at DATETIME,
  -- When a scan first found an asset's original to be other than the asset was made from, however often it changed since; NULL
  -- for one that is as it was
  changed_at DATETIME,
  -- The directory below the one walked that a volume is mounted on which has the file, as the last scan that found it saw; NULL for
  -- a file of the directory's own volume. An original that changed keeps the one its asset was made on
  volume TEXT,
  -- SHA-256 of the file as it was last read (Sha256.hex); NULL until it has been. An asset's original keeps that of the content
  -- its asset was made from
  checksum CHAR(64),
  -- SHA-256 of the content that a changed original has now; NULL until it has been read, and for any other file
  new_checksum CHAR(64),
  -- Whether that content is the picture its asset was made from still, with other metadata alone; NULL until a scan has looked
  is_same_picture TINYINT,
  -- SHA-256 of a content with which a changed original is to be taken as it is: an Admin was asked and said so, or it is another
  -- asset's content, which this one cannot have too. NULL for none
  accepted_checksum CHAR(64),
  -- seen: not read yet, or changed since; indexed: an asset's original; changed: an asset's original of another size or modified
  -- time than was read; duplicate: its content is another asset's; final: unsupported or undecodable, until the file changes;
  -- retry: failed, to be read again; parked: failed `attempts` times, left alone; gone: an asset's original that a scan no longer
  -- finds, kept under a Removal hold. One that changed stays so when it cannot be read again: `attempts` says whether it is tried
  state TEXT NOT NULL DEFAULT 'seen'
    CHECK (state IN ('seen', 'indexed', 'changed', 'duplicate', 'final', 'retry', 'parked', 'gone')),
  attempts INT NOT NULL DEFAULT 0 CHECK (attempts >= 0),
  -- The asset it is the original of; NULL for a file that is none's. It goes with its asset, so a purge leaves no file that says
  -- it is indexed: one still in the directory is new to the next scan
  asset_id CHAR(36),
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  CHECK (asset_id IS NOT NULL OR state NOT IN ('indexed', 'changed', 'gone')),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, external_folder_id) REFERENCES external_folder (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER external_file_updated_at AFTER UPDATE ON external_file BEGIN
  UPDATE external_file SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- An External folder's memory, which a scan reads whole, and a file of it by its path; the cascade from a deleted External folder
CREATE UNIQUE INDEX external_file_01 ON external_file (external_folder_id, rel_path);
-- The file that is an asset's original, one at most: what serves it, and the cascade from a purged asset
CREATE UNIQUE INDEX external_file_02 ON external_file (asset_id) WHERE asset_id IS NOT NULL;
-- The files of an External folder that are not simply an asset's original, by state: few beside those that are. A statement says
-- `state <> 'indexed'` beside the state it asks for, or SQLite does not match the predicate
CREATE INDEX external_file_03 ON external_file (external_folder_id, state) WHERE state <> 'indexed';

-- A directory below an External folder's that its last scan could not look into whole, as the server may not list it. A file that
-- went since a scan first found it closed may have been moved there
CREATE TABLE external_closed_directory (
  repository_id CHAR(36) NOT NULL,
  external_folder_id CHAR(36) NOT NULL,
  -- Its path under the directory, '' for that itself, of which an entry could not be read
  rel_path TEXT NOT NULL,
  -- What tells whether something came into it since (DirectoryWalk): compared for equality, never shown
  look BIGINT NOT NULL,
  -- When a scan first found it closed and of this look
  found_at DATETIME NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, external_folder_id) REFERENCES external_folder (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER external_closed_directory_updated_at AFTER UPDATE ON external_closed_directory BEGIN
  UPDATE external_closed_directory SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

CREATE UNIQUE INDEX external_closed_directory_01 ON external_closed_directory (external_folder_id, rel_path);

-- What a scan removed of an External folder with no Admin asked. It is kept for a day, as the removals of a day count together:
-- a directory that is moved elsewhere goes a few files at a time
CREATE TABLE external_removal (
  repository_id CHAR(36) NOT NULL,
  external_folder_id CHAR(36) NOT NULL,
  removed_at DATETIME NOT NULL,
  -- When the first of the files was lost
  lost_at DATETIME NOT NULL,
  assets INT NOT NULL CHECK (assets >= 0),
  -- The files with those that were no asset's
  files INT NOT NULL CHECK (files >= assets),
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, external_folder_id) REFERENCES external_folder (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER external_removal_updated_at AFTER UPDATE ON external_removal BEGIN
  UPDATE external_removal SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

CREATE INDEX external_removal_01 ON external_removal (external_folder_id, removed_at);

-- Where the file of a Recoverable asset was, one row for each, written and deleted with its flag (asset.is_recoverable), as the
-- External folder's memory forgets a file that a scan removes. The end of the Recovery window waits while the directory may still
-- have the file unseen: on a volume that is away, in a directory that could not be looked into, or as a file not read yet
CREATE TABLE recoverable_asset (
  repository_id CHAR(36) NOT NULL,
  asset_id CHAR(36) NOT NULL PRIMARY KEY,
  -- The asset's own. No delete action: the assets of an External folder go before it does
  external_folder_id CHAR(36) NOT NULL,
  -- The file's path under the directory, its names separated by "/", and its size, as the External folder remembered them
  rel_path TEXT NOT NULL,
  size_bytes BIGINT NOT NULL,
  -- The directory below the one walked that a volume is mounted on which had the file (external_file.volume); NULL for a file of
  -- the directory's own volume
  volume TEXT,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, external_folder_id) REFERENCES external_folder (repository_id, id)
);

CREATE TRIGGER recoverable_asset_updated_at AFTER UPDATE ON recoverable_asset BEGIN
  UPDATE recoverable_asset SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- An External folder's Recoverable assets, few beside its live ones but where it was removed: those a file that comes back is
-- looked for among, those whose window may end, and the key's check when the External folder is deleted
CREATE INDEX recoverable_asset_01 ON recoverable_asset (external_folder_id);

-- An album or Location membership that an asset left for the Trash or as a Recoverable asset: put back when it leaves the Trash
-- or comes back. It goes with its album or Location, so only those still there are put back
CREATE TABLE recoverable_membership (
  repository_id CHAR(36) NOT NULL,
  asset_id CHAR(36) NOT NULL,
  -- The album or the Location the asset was in, one of the two
  album_id CHAR(36),
  location_id CHAR(36),
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  CHECK ((album_id IS NULL) <> (location_id IS NULL)),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, album_id) REFERENCES album (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, location_id) REFERENCES location (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER recoverable_membership_updated_at AFTER UPDATE ON recoverable_membership BEGIN
  UPDATE recoverable_membership SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- An asset's: what a restore or a return puts back, and the cascade from a purged asset
CREATE INDEX recoverable_membership_01 ON recoverable_membership (asset_id);
-- One to an album and an asset, as in album_asset; the cascade from a deleted album
CREATE UNIQUE INDEX recoverable_membership_02 ON recoverable_membership (album_id, asset_id) WHERE album_id IS NOT NULL;
-- One to a Location and an asset, as in location_asset; the cascade from a deleted Location
CREATE UNIQUE INDEX recoverable_membership_03 ON recoverable_membership (location_id, asset_id) WHERE location_id IS NOT NULL;

-- A cover moved off a Face of an asset in the Trash or of a Recoverable asset, as a purge moves one (PersonService.moveCoversOff)
-- so that it can come back with the asset: the Person, the cover they had and the one they were given. Every move is kept, as
-- nothing tells a cover a user chose from one picked for them. A way out of the Trash or a return gives the cover back only where
-- the Person still has the one they were given (or none) and the Face is still theirs. It goes with the Person and with either
-- Face, after which it could not come back
CREATE TABLE recoverable_cover (
  repository_id CHAR(36) NOT NULL,
  person_id CHAR(36) NOT NULL,
  -- The cover they had, a Face on the Recoverable asset
  face_id CHAR(36) NOT NULL,
  -- The cover they were given in its place; NULL for none, where they had no Face on an asset not marked for purging
  given_face_id CHAR(36),
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, person_id) REFERENCES person (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, face_id) REFERENCES face (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, given_face_id) REFERENCES face (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER recoverable_cover_updated_at AFTER UPDATE ON recoverable_cover BEGIN
  UPDATE recoverable_cover SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- One to a Face and a Person: no cover rests on a Face of an asset in the Trash, so one moves off it once while its asset is
-- there, and its way back takes the row. What that gives back, by its asset's Faces, and the cascade from a deleted Face
CREATE UNIQUE INDEX recoverable_cover_01 ON recoverable_cover (face_id, person_id);
-- The cascade from a deleted Person
CREATE INDEX recoverable_cover_02 ON recoverable_cover (person_id);
-- The cascade from a deleted Face that was given
CREATE INDEX recoverable_cover_03 ON recoverable_cover (given_face_id) WHERE given_face_id IS NOT NULL;

-- The External folder history (ExternalHistoryKind): an entry for each change of an External folder that an Admin may look back
-- on, written in the transaction of that change, so one that rolls back leaves none. It keeps the External folder's name and
-- path as they were, and has no key to the External folder, an asset or an account, so it outlives each of them; it goes with
-- its Library, or once it is older than external_folder.history_days and none of its assets is a Recoverable asset any more.
-- Each change is an entry of its own, written once with its files and never again: append-only
CREATE TABLE external_history (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  external_folder_id CHAR(36) NOT NULL,
  -- Its top folder's
  name TEXT NOT NULL,
  path TEXT NOT NULL,
  kind TEXT NOT NULL
    CHECK (kind IN ('removed', 'removed_gone', 'hold_begun', 'hold_ended', 'changes_accepted', 'path_edited', 'path_proven',
                    'paused', 'resumed', 'unavailable', 'available', 'deleted', 'restored', 'purged_now', 'returned',
                    'window_ended')),
  -- The Admin who made the change, a snapshot of the account (id, name, username, email) as in audit_event, since accounts change
  -- and are deleted; NULL for a scan and the daily job
  actor TEXT,
  -- Why, where there is something to say: a code (ExternalHistoryReason) with its parameters, a JSON object, NULL for none
  reason TEXT,
  params TEXT,
  -- How many assets it took or brought back that are not among its files: a deletion's, and a Restore's; NULL for one that lists
  -- its assets as files, which are counted as it is read
  assets INT CHECK (assets >= 0),
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  CHECK (reason IS NOT NULL OR params IS NULL),
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE
);

CREATE TRIGGER external_history_append_only BEFORE UPDATE ON external_history BEGIN
  SELECT RAISE(ABORT, 'external_history is append-only');
END;

-- A Library's history newest first, that of its deleted External folders included, a page at a time; and the prune by age
CREATE INDEX external_history_01 ON external_history (repository_id, created_at, id);
-- An External folder's history newest first, a page at a time
CREATE INDEX external_history_02 ON external_history (external_folder_id, created_at, id);

-- A file of an entry of the External folder history, by its path under the directory: one that the change took, left or brought
-- back, with its asset and why. No key to the asset, so it outlives it: what became of the file is read from its asset and the
-- entries after its own. Append-only, as its entry is
CREATE TABLE external_history_file (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  entry_id CHAR(36) NOT NULL,
  -- Its names separated by "/"
  rel_path TEXT NOT NULL,
  -- The asset that it was or that was taken for it; NULL for none, as for a file that several Recoverable assets may be, which
  -- its reason names
  asset_id CHAR(36),
  -- Why, as an entry's reason; NULL where the entry's kind says it
  reason TEXT,
  params TEXT,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  CHECK (reason IS NOT NULL OR params IS NULL),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, entry_id) REFERENCES external_history (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER external_history_file_append_only BEFORE UPDATE ON external_history_file BEGIN
  SELECT RAISE(ABORT, 'external_history_file is append-only');
END;

-- An entry's files by path, a page at a time from the last one shown, by the ID where two have one path (as two Recoverable
-- assets may); whether any of an entry's assets is still recoverable, which keeps it from the prune; the cascade from the entry
CREATE INDEX external_history_file_01 ON external_history_file (entry_id, rel_path, id);
-- The files that name an asset, from which what became of one is read in the entries after its own
CREATE INDEX external_history_file_02 ON external_history_file (asset_id);

-- One delivery of files to a Library: a browser upload, or a scan of a Watch folder or an External folder that found files. The
-- five counters count its files by outcome, kept by the write that sets an outcome, so a listing reads no file.
CREATE TABLE import (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  source TEXT NOT NULL
    CHECK (source IN ('upload', 'watch_folder', 'external_folder')),
  -- The uploaded folder's, the Watch folder's or the External folder's name; NULL for an upload of files
  name TEXT,
  -- NULL for an upload, and once the Watch folder is removed (its Imports stay in the history). A single column: a composite
  -- key's SET NULL would clear repository_id too, so the code checks that the Watch folder is the Library's.
  watch_folder_id CHAR(36) REFERENCES import_watch_folder (id) ON DELETE SET NULL,
  -- The External folder it is a scan of; NULL for any other, and once that one is deleted. A single column for the same reason
  external_folder_id CHAR(36) REFERENCES external_folder (id) ON DELETE SET NULL,
  -- The account that delivered it; NULL once that account is deleted
  account_id CHAR(36) REFERENCES account (id) ON DELETE SET NULL,
  -- The folder its files are sorted into; NULL for Triage, and once that folder is deleted (dest_path)
  dest_folder_id CHAR(36),
  -- The path the folder had when it was deleted, as the Import history shows one; NULL while it is there, and for Triage
  dest_path TEXT,
  -- The files the upload or scan announced; NULL when not told. Read only while it takes files, to show those yet to come
  expected_files INT CHECK (expected_files >= 0),
  -- No more files will be added: the upload closed it, or the scan offered its last file
  is_complete TINYINT NOT NULL DEFAULT 0,
  -- Set once the Import is complete and none of its files is pending; NULL while it is in progress
  closed_at DATETIME,
  pending INT NOT NULL DEFAULT 0 CHECK (pending >= 0),
  imported INT NOT NULL DEFAULT 0 CHECK (imported >= 0),
  duplicate INT NOT NULL DEFAULT 0 CHECK (duplicate >= 0),
  unsupported INT NOT NULL DEFAULT 0 CHECK (unsupported >= 0),
  failed INT NOT NULL DEFAULT 0 CHECK (failed >= 0),
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  UNIQUE (id, repository_id),
  -- A folder, or the path of one deleted, never both
  CHECK (dest_folder_id IS NULL OR dest_path IS NULL),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  -- No delete action: a deleted folder is recycled, and its row goes only once no Import in progress goes into it
  -- (FolderDao.getSpent) and the closed ones have let go of it (dest_path)
  FOREIGN KEY (repository_id, dest_folder_id) REFERENCES folder (repository_id, id)
);

CREATE TRIGGER import_updated_at AFTER UPDATE ON import BEGIN
  UPDATE import SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- A Library's Import history by age: the closed Imports of its listing, its count, and the prune past import.history.days
CREATE INDEX import_01 ON import (repository_id, created_at);
-- A Watch folder's Imports: the counts its card shows, and the key's delete action when it is removed
CREATE INDEX import_02 ON import (watch_folder_id) WHERE watch_folder_id IS NOT NULL;
-- A Library's Imports in progress, read without the history: few, they head the listing, and a start closes them
-- (ImportDao.closeInterrupted)
CREATE INDEX import_03 ON import (repository_id, created_at) WHERE closed_at IS NULL;
-- An account's Imports in every Library, for the key's delete action when the account is deleted
CREATE INDEX import_04 ON import (account_id) WHERE account_id IS NOT NULL;
-- The Imports into a folder: the closed ones let go of it before it is deleted (ImportDao.releaseDestinations), one in progress
-- keeps it (FolderDao.getSpent), and the key is checked as the folder is deleted
CREATE INDEX import_05 ON import (dest_folder_id) WHERE dest_folder_id IS NOT NULL;
-- An External folder's Imports, for the key's delete action when it is deleted
CREATE INDEX import_06 ON import (external_folder_id) WHERE external_folder_id IS NOT NULL;

-- An Import file: one file of an Import with its outcome. rel_path is the file's path as it was delivered, its name for an
-- upload of files.
CREATE TABLE import_file (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  import_id CHAR(36) NOT NULL,
  rel_path TEXT NOT NULL,
  -- SortKey.of(rel_path), which an Import's files are listed by
  rel_path_sort BLOB NOT NULL,
  outcome TEXT NOT NULL DEFAULT 'pending'
    CHECK (outcome IN ('pending', 'imported', 'duplicate', 'unsupported', 'failed')),
  -- Why the file has its outcome, where there is something to say: where the asset a duplicate matches is, why a file failed
  reason TEXT,
  -- The asset an imported file became, or a duplicate matches, until that asset is purged. A single column: a composite key's
  -- SET NULL would clear repository_id too, so the code checks that the asset is the Library's.
  asset_id CHAR(36) REFERENCES asset (id) ON DELETE SET NULL,
  size_bytes BIGINT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, import_id) REFERENCES import (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER import_file_updated_at AFTER UPDATE ON import_file BEGIN
  UPDATE import_file SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

-- An Import's files by outcome, the pending ones a restart fails among them, and the cascade from a pruned Import
CREATE INDEX import_file_01 ON import_file (import_id, outcome);
-- The files that point at an asset, for the key's delete action when the asset is purged
CREATE INDEX import_file_02 ON import_file (asset_id) WHERE asset_id IS NOT NULL;
