CREATE EXTENSION IF NOT EXISTS vector;

-- COLLATE "C" on IDs and on text that is indexed or sorted: a system upgrade can change a locale's order, which corrupts the
-- indexes built on it. SQLite also sorts by bytes.
CREATE TABLE _core (
  created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
  updated_at TIMESTAMP WITH TIME ZONE DEFAULT NULL
);

-- Not now(): that is the start of the transaction, which can be earlier than a created_at the app wrote during it
CREATE FUNCTION set_updated_at() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
  NEW.updated_at = clock_timestamp();
  RETURN NEW;
END $$;

CREATE FUNCTION refuse_update() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END $$;

CREATE TABLE system (
  id INT PRIMARY KEY DEFAULT 1 CHECK (id = 1),
  version INT NOT NULL,
  is_initialized BOOL NOT NULL DEFAULT FALSE,
  signing_key CHAR(44),
  server_id CHAR(36),
  upgrading_to INT,
  updated_at TIMESTAMP WITH TIME ZONE DEFAULT NULL,
  CHECK (upgrading_to > version)
);

CREATE TRIGGER system_updated_at BEFORE UPDATE ON system FOR EACH ROW EXECUTE FUNCTION set_updated_at();

INSERT INTO system (version, is_initialized) VALUES (0, False);

CREATE TABLE migration_step (
  version INT NOT NULL,
  key TEXT COLLATE "C" NOT NULL,
  position TEXT,
  done INT NOT NULL DEFAULT 0 CHECK (done >= 0),
  total INT CHECK (total >= 0),
  started_at TIMESTAMP WITH TIME ZONE NOT NULL,
  ended_at TIMESTAMP WITH TIME ZONE,
  updated_at TIMESTAMP WITH TIME ZONE DEFAULT NULL,
  PRIMARY KEY (version, key),
  CHECK (position IS NULL OR total IS NOT NULL),
  CHECK (done = 0 OR position IS NOT NULL)
);

CREATE TRIGGER migration_step_updated_at BEFORE UPDATE ON migration_step FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE backup (
  id INT PRIMARY KEY DEFAULT 1 CHECK (id = 1),
  destination TEXT,
  marker_id CHAR(36) COLLATE "C",
  format TEXT NOT NULL DEFAULT 'incremental' CHECK (format IN ('incremental', 'archive')),
  leaves_out_previews BOOL NOT NULL DEFAULT FALSE,
  includes_json_copy BOOL NOT NULL DEFAULT FALSE,
  schedule_kind TEXT NOT NULL DEFAULT 'off' CHECK (schedule_kind IN ('off', 'daily', 'weekly')),
  schedule_weekday INT NOT NULL DEFAULT 7 CHECK (schedule_weekday BETWEEN 1 AND 7),
  schedule_minute INT NOT NULL DEFAULT 180 CHECK (schedule_minute BETWEEN 0 AND 1439),
  keep_count INT NOT NULL DEFAULT 7 CHECK (keep_count >= 1),
  schedule_saved_at TIMESTAMP WITH TIME ZONE,
  is_restored BOOL NOT NULL DEFAULT FALSE,
  last_started_at TIMESTAMP WITH TIME ZONE,
  last_ended_at TIMESTAMP WITH TIME ZONE,
  last_outcome TEXT CHECK (last_outcome IN ('succeeded', 'failed')),
  last_error TEXT,
  last_missing_files INT CHECK (last_missing_files >= 0),
  updated_at TIMESTAMP WITH TIME ZONE DEFAULT NULL,
  CHECK (
    (destination IS NULL AND marker_id IS NULL AND schedule_saved_at IS NULL)
    OR (destination IS NOT NULL AND marker_id IS NOT NULL AND schedule_saved_at IS NOT NULL)
  ),
  CHECK (schedule_kind = 'off' OR (destination IS NOT NULL AND is_restored = FALSE)),
  CHECK (
    (last_ended_at IS NULL AND last_outcome IS NULL AND last_error IS NULL AND last_missing_files IS NULL)
    OR (
      last_started_at IS NOT NULL AND last_ended_at IS NOT NULL AND last_outcome IS NOT NULL
      AND (last_outcome = 'failed') = (last_error IS NOT NULL)
      AND (last_outcome = 'succeeded') = (last_missing_files IS NOT NULL)
    )
  )
);

CREATE TRIGGER backup_updated_at BEFORE UPDATE ON backup FOR EACH ROW EXECUTE FUNCTION set_updated_at();

INSERT INTO backup (id) VALUES (1);

CREATE TABLE setting (
  name TEXT COLLATE "C" NOT NULL PRIMARY KEY,
  value TEXT NOT NULL,
  default_value TEXT NOT NULL,
  updated_at TIMESTAMP WITH TIME ZONE DEFAULT NULL
);

CREATE TRIGGER setting_updated_at BEFORE UPDATE ON setting FOR EACH ROW EXECUTE FUNCTION set_updated_at();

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
  ('duplicate.max_difference', '4', '4'),
  ('duplicate.match_raw', 'false', 'false'),
  ('search.describe.min_probability', '0.00009', '0.00009'),
  ('search.describe.max_results', '15000', '15000'),
  ('search.describe.weaker_match_ratio', '0.75', '0.75'),
  ('map.tile.url', 'https://tile.openstreetmap.org/{z}/{x}/{y}.png', 'https://tile.openstreetmap.org/{z}/{x}/{y}.png'),
  ('map.tile.attribution', '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors', '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'),
  ('map.geocoder.enabled', 'true', 'true'),
  ('map.geocoder.url', 'https://nominatim.openstreetmap.org/search', 'https://nominatim.openstreetmap.org/search'),
  ('db.postgres.read_statement_timeout', '30', '30'),
  ('pipeline.shutdown_timeout', '30', '30'),
  ('import.parallelism', '0', '0'),
  ('import.history.days', '90', '90'),
  ('watch_folder.scan_interval', '10', '10'),
  ('external_folder.scan_interval', '10', '10'),
  ('external_folder.removal_limit', '50', '50'),
  ('external_folder.recovery_days', '30', '30'),
  ('external_folder.history_days', '90', '90'),
  ('library.history_days', '90', '90');

CREATE TABLE account (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  email TEXT NOT NULL,
  email_key TEXT COLLATE "C" NOT NULL,
  username TEXT NOT NULL,
  username_key TEXT COLLATE "C" NOT NULL,
  name TEXT NOT NULL,
  account_type TEXT NOT NULL
    CHECK (account_type IN ('Admin', 'User', 'Guest')),
  password_hash TEXT NOT NULL,
  is_active BOOLEAN NOT NULL DEFAULT TRUE,
  can_create_libraries BOOLEAN NOT NULL DEFAULT FALSE,
  grants_new_libraries BOOLEAN NOT NULL DEFAULT FALSE,
  new_library_permissions INT NOT NULL DEFAULT 0 CHECK (new_library_permissions >= 0),
  created_by_account_id CHAR(36) COLLATE "C" REFERENCES account (id) ON DELETE SET NULL,
  last_login_at TIMESTAMP WITH TIME ZONE,
  last_active_repo_id CHAR(36) COLLATE "C",
  shortcuts jsonb NOT NULL DEFAULT '{}'
) INHERITS (_core);

CREATE TRIGGER account_updated_at BEFORE UPDATE ON account FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX account_01 ON account (email_key);
CREATE UNIQUE INDEX account_02 ON account (username_key);
CREATE INDEX account_03 ON account (created_by_account_id) WHERE created_by_account_id IS NOT NULL;

CREATE TABLE repository (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  name TEXT NOT NULL,
  name_key TEXT COLLATE "C" NOT NULL,
  description TEXT,
  root_folder_id CHAR(36) COLLATE "C" NOT NULL,
  file_store_type VARCHAR NOT NULL,
  file_store_config jsonb NOT NULL,
  is_deleted BOOLEAN NOT NULL DEFAULT FALSE
) INHERITS (_core);

CREATE TRIGGER repository_updated_at BEFORE UPDATE ON repository FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX repository_01 ON repository (name_key);

CREATE TABLE repository_grant (
  account_id CHAR(36) COLLATE "C" NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  permissions INT NOT NULL DEFAULT 0 CHECK (permissions >= 0),
  updated_at TIMESTAMP WITH TIME ZONE DEFAULT NULL,
  PRIMARY KEY (account_id, repository_id)
);

CREATE TRIGGER repository_grant_updated_at BEFORE UPDATE ON repository_grant FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX repository_grant_01 ON repository_grant (repository_id);

CREATE TABLE account_session (
  token_hash CHAR(64) COLLATE "C" PRIMARY KEY,
  account_id CHAR(36) COLLATE "C" NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
);

CREATE TRIGGER account_session_append_only BEFORE UPDATE ON account_session FOR EACH ROW EXECUTE FUNCTION refuse_update();

CREATE INDEX account_session_01 ON account_session (account_id);

CREATE TABLE audit_event (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  event TEXT NOT NULL,
  actor jsonb,
  target jsonb,
  detail jsonb,
  client_ip TEXT
) INHERITS (_core);

CREATE TRIGGER audit_event_updated_at BEFORE UPDATE ON audit_event FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX audit_event_01 ON audit_event (created_at);

CREATE TABLE stats (
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  dimension VARCHAR(60) COLLATE "C" NOT NULL,
  dim_val BIGINT NOT NULL DEFAULT 0 CHECK (dim_val >= 0),
  updated_at TIMESTAMP WITH TIME ZONE DEFAULT NULL
);

CREATE TRIGGER stats_updated_at BEFORE UPDATE ON stats FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX stats_01 ON stats (repository_id, dimension);

CREATE TABLE setting_override (
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  name TEXT COLLATE "C" NOT NULL,
  value TEXT NOT NULL,
  PRIMARY KEY (repository_id, name)
) INHERITS (_core);

CREATE TRIGGER setting_override_updated_at BEFORE UPDATE ON setting_override FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE folder (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  name VARCHAR(255) NOT NULL,
  name_key TEXT COLLATE "C" NOT NULL,
  parent_id CHAR(36) COLLATE "C" NOT NULL,
  is_recycled BOOLEAN NOT NULL DEFAULT FALSE,
  is_triaged BOOLEAN NOT NULL DEFAULT FALSE,
  external_folder_id CHAR(36) COLLATE "C",
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id, parent_id) REFERENCES folder (repository_id, id)
) INHERITS (_core);

CREATE TRIGGER folder_updated_at BEFORE UPDATE ON folder FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX folder_02 ON folder (repository_id, parent_id, name_key);
CREATE INDEX folder_03 ON folder (parent_id, is_recycled);
CREATE INDEX folder_04 ON folder (external_folder_id) WHERE external_folder_id IS NOT NULL;

-- toast_tuple_target: by default PostgreSQL stops moving columns out of a row at 2 KB, which leaves metadata in the rows that
-- every search reads
CREATE TABLE asset (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  owner_user_id CHAR(36) COLLATE "C" NOT NULL REFERENCES account (id),
  -- MAIN keeps it in the row despite the low toast_tuple_target: most reads select it, and each would need a TOAST lookup
  original_owner jsonb STORAGE MAIN NOT NULL,
  checksum CHAR(64) COLLATE "C" NOT NULL,
  media_type VARCHAR(64) NOT NULL,
  media_subtype VARCHAR(64) NOT NULL,
  mime_type VARCHAR(64) NOT NULL,
  width INT NOT NULL DEFAULT 0,
  height INT NOT NULL DEFAULT 0,
  area_size BIGINT NOT NULL,
  public_metadata jsonb,
  extracted_metadata jsonb,
  folder_id CHAR(36) COLLATE "C",
  external_folder_id CHAR(36) COLLATE "C",
  filename TEXT NOT NULL,
  filename_sort BYTEA NOT NULL,
  size_bytes BIGINT NOT NULL,
  is_triaged BOOLEAN NOT NULL DEFAULT FALSE,
  is_recycled BOOLEAN NOT NULL DEFAULT FALSE,
  is_purged BOOLEAN NOT NULL DEFAULT FALSE,
  recycled_at TIMESTAMP WITH TIME ZONE,
  is_recoverable BOOLEAN NOT NULL DEFAULT FALSE,
  is_pipeline_processed BOOLEAN NOT NULL DEFAULT FALSE,
  is_face_scanned BOOLEAN NOT NULL DEFAULT FALSE,
  original_created_at TIMESTAMP WITHOUT TIME ZONE,
  original_created_at_source VARCHAR(32),
  latitude DOUBLE PRECISION,
  longitude DOUBLE PRECISION,
  duration_ms BIGINT,
  sharpness DOUBLE PRECISION,
  luminance DOUBLE PRECISION,
  clipped_highlights DOUBLE PRECISION,
  crushed_shadows DOUBLE PRECISION,
  image_quality INT,
  perceptual_hash BIGINT,
  histogram BYTEA,
  dinov2_embedding vector(768),
  siglip2_embedding vector(768),
  sequence_id CHAR(36) COLLATE "C",
  stack_primary_id CHAR(36) COLLATE "C",
  version INT NOT NULL DEFAULT 1,
  file_key VARCHAR(16) COLLATE "C" NOT NULL DEFAULT '',
  stored_bytes BIGINT NOT NULL,
  needs_preview BOOLEAN NOT NULL DEFAULT FALSE,
  needs_cleanup BOOLEAN NOT NULL DEFAULT FALSE,
  needs_duplicate_check BOOLEAN NOT NULL DEFAULT TRUE,
  CHECK (
    external_folder_id IS NULL
    OR (is_triaged = FALSE AND sequence_id IS NULL AND (is_recycled = FALSE OR is_purged = TRUE))
  ),
  CHECK (
    is_recoverable = FALSE
    OR (external_folder_id IS NOT NULL AND is_recycled = TRUE AND is_purged = TRUE AND recycled_at IS NOT NULL)
  ),
  CHECK (stack_primary_id <> id),
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id, folder_id) REFERENCES folder (repository_id, id),
  FOREIGN KEY (repository_id, stack_primary_id) REFERENCES asset (repository_id, id)
) INHERITS (_core) WITH (toast_tuple_target = 128);

CREATE TRIGGER asset_updated_at BEFORE UPDATE OF
  filename, folder_id, is_triaged, is_recycled, version, is_pipeline_processed
  ON asset FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX asset_01 ON asset (repository_id, checksum) WHERE NOT is_recycled;
CREATE INDEX asset_search_date_taken ON asset (
  repository_id, is_recycled, is_pipeline_processed, (original_created_at::date), original_created_at
) INCLUDE (id, folder_id, is_triaged, created_at, stack_primary_id);
CREATE INDEX asset_search_created ON asset (repository_id, is_recycled, is_pipeline_processed, created_at)
  INCLUDE (id, is_triaged, original_created_at, stack_primary_id);
CREATE INDEX asset_triage_created ON asset (repository_id, is_recycled, is_pipeline_processed, created_at)
  INCLUDE (id, stack_primary_id) WHERE is_triaged;
CREATE INDEX asset_triage_date_taken ON asset (
  repository_id, is_recycled, is_pipeline_processed, (original_created_at::date), original_created_at
) INCLUDE (id, folder_id, stack_primary_id) WHERE is_triaged;
CREATE INDEX asset_triage_undated ON asset (repository_id, owner_user_id, width, height, created_at, id)
  WHERE is_triaged AND original_created_at IS NULL;
CREATE INDEX asset_folder ON asset (folder_id);
CREATE INDEX asset_external ON asset (external_folder_id) WHERE external_folder_id IS NOT NULL;
CREATE INDEX asset_geo ON asset (repository_id, is_recycled, is_pipeline_processed, latitude, longitude)
  INCLUDE (id, original_created_at, is_triaged, stack_primary_id) WHERE latitude IS NOT NULL;
CREATE INDEX asset_sequence ON asset (repository_id, sequence_id) WHERE sequence_id IS NOT NULL;
CREATE INDEX asset_stack ON asset (repository_id, stack_primary_id, is_recycled, id) WHERE stack_primary_id IS NOT NULL;
CREATE INDEX asset_face_scan ON asset (repository_id, created_at, id) WHERE is_face_scanned = FALSE;
CREATE INDEX asset_owner ON asset (owner_user_id);
CREATE INDEX asset_needs_preview ON asset (repository_id, id) WHERE needs_preview;
CREATE INDEX asset_needs_cleanup ON asset (repository_id, id) WHERE needs_cleanup;
CREATE INDEX asset_needs_duplicate_check ON asset (repository_id, id) WHERE needs_duplicate_check;
CREATE INDEX asset_importer ON asset (((original_owner->>'id') COLLATE "C"));
CREATE INDEX asset_describe ON asset USING hnsw ((siglip2_embedding::halfvec(768)) halfvec_cosine_ops);

CREATE TABLE asset_version (
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  asset_id CHAR(36) COLLATE "C" NOT NULL,
  version INT NOT NULL,
  file_key VARCHAR(16) COLLATE "C" NOT NULL,
  checksum CHAR(64) COLLATE "C" NOT NULL,
  media_type VARCHAR(64) NOT NULL,
  media_subtype VARCHAR(64) NOT NULL,
  mime_type VARCHAR(64) NOT NULL,
  filename TEXT NOT NULL,
  size_bytes BIGINT NOT NULL,
  width INT NOT NULL,
  height INT NOT NULL,
  source TEXT NOT NULL CHECK (source IN ('import', 'edit', 'upload', 'restored')),
  restored_from INT,
  comment TEXT,
  created_by_account_id CHAR(36) COLLATE "C" REFERENCES account (id) ON DELETE SET NULL,
  CHECK ((source = 'restored') = (restored_from IS NOT NULL)),
  PRIMARY KEY (repository_id, asset_id, version),
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE
) INHERITS (_core);

CREATE TRIGGER asset_version_updated_at BEFORE UPDATE ON asset_version FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX asset_version_01 ON asset_version (repository_id, checksum);
CREATE INDEX asset_version_02 ON asset_version (created_by_account_id) WHERE created_by_account_id IS NOT NULL;

CREATE TABLE near_duplicate_pair (
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  asset_id CHAR(36) COLLATE "C" NOT NULL,
  other_asset_id CHAR(36) COLLATE "C" NOT NULL,
  score DOUBLE PRECISION NOT NULL,
  is_dismissed BOOLEAN NOT NULL DEFAULT FALSE,
  CHECK (asset_id < other_asset_id),
  PRIMARY KEY (asset_id, other_asset_id),
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, other_asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE
) INHERITS (_core);

CREATE TRIGGER near_duplicate_pair_updated_at BEFORE UPDATE ON near_duplicate_pair FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX near_duplicate_pair_01 ON near_duplicate_pair (other_asset_id);
CREATE INDEX near_duplicate_pair_02 ON near_duplicate_pair (repository_id);

CREATE SEQUENCE person_label;

CREATE TABLE person (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  name TEXT NOT NULL,
  name_key TEXT COLLATE "C" NOT NULL,
  name_sort BYTEA NOT NULL,
  cover_face_id CHAR(36) COLLATE "C",
  num_of_faces INT NOT NULL DEFAULT 0,
  is_named BOOLEAN NOT NULL DEFAULT FALSE,
  is_hidden BOOLEAN NOT NULL DEFAULT FALSE,
  is_deleted BOOLEAN NOT NULL DEFAULT FALSE,
  is_bad_match BOOLEAN NOT NULL DEFAULT FALSE,
  UNIQUE (id, repository_id)
) INHERITS (_core);

CREATE TRIGGER person_updated_at BEFORE UPDATE ON person FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX person_01 ON person (repository_id, name_key)
    WHERE is_deleted = FALSE AND is_bad_match = FALSE;

CREATE UNIQUE INDEX person_02 ON person (cover_face_id)
    WHERE is_deleted = FALSE;

CREATE INDEX person_03 ON person (repository_id, is_bad_match, num_of_faces, is_hidden, is_named)
    WHERE is_deleted = FALSE;
CREATE INDEX person_04 ON person (cover_face_id);

CREATE TABLE person_distinct (
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  person_id CHAR(36) COLLATE "C" NOT NULL,
  other_person_id CHAR(36) COLLATE "C" NOT NULL,
  CHECK (person_id < other_person_id),
  FOREIGN KEY (repository_id, person_id) REFERENCES person (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, other_person_id) REFERENCES person (repository_id, id) ON DELETE CASCADE
) INHERITS (_core);

CREATE TRIGGER person_distinct_updated_at BEFORE UPDATE ON person_distinct FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX person_distinct_01 ON person_distinct (person_id, other_person_id);
CREATE INDEX person_distinct_02 ON person_distinct (other_person_id);

CREATE TABLE face (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  asset_id CHAR(36) COLLATE "C" NOT NULL,
  person_id CHAR(36) COLLATE "C" NOT NULL,
  x1 INT NOT NULL,
  y1 INT NOT NULL,
  width INT NOT NULL,
  height INT NOT NULL,
  detection_score FLOAT NOT NULL,
  features vector(512) NOT NULL,
  checksum CHAR(64) COLLATE "C" NOT NULL,
  frame_time_ms BIGINT,
  quality FLOAT NOT NULL,
  is_enrolled BOOLEAN NOT NULL,
  sharpness DOUBLE PRECISION,
  eye_openness DOUBLE PRECISION,
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, person_id) REFERENCES person (repository_id, id) ON DELETE CASCADE
) INHERITS (_core);

CREATE TRIGGER face_updated_at BEFORE UPDATE ON face FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- A single column: with a composite key, SET NULL would also clear repository_id, which is NOT NULL
ALTER TABLE person ADD CONSTRAINT person_cover_face FOREIGN KEY (cover_face_id) REFERENCES face (id) ON DELETE SET NULL;

CREATE UNIQUE INDEX face_01 ON face (asset_id, repository_id, checksum) INCLUDE (person_id);
CREATE INDEX face_02 ON face (person_id, detection_score) INCLUDE (asset_id);
CREATE INDEX face_03 ON face USING hnsw ((features::halfvec(512)) halfvec_cosine_ops) WHERE is_enrolled;

CREATE TABLE album (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  name VARCHAR(255) NOT NULL,
  name_key TEXT COLLATE "C" NOT NULL,
  name_sort BYTEA NOT NULL,
  UNIQUE (id, repository_id)
) INHERITS (_core);

CREATE TRIGGER album_updated_at BEFORE UPDATE ON album FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX album_01 ON album (repository_id, name_key);

CREATE TABLE album_asset (
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  album_id CHAR(36) COLLATE "C" NOT NULL,
  asset_id CHAR(36) COLLATE "C" NOT NULL,
  FOREIGN KEY (repository_id, album_id) REFERENCES album (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE
) INHERITS (_core);

CREATE TRIGGER album_asset_updated_at BEFORE UPDATE ON album_asset FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX album_asset_01 ON album_asset (album_id, asset_id);
CREATE INDEX album_asset_02 ON album_asset (asset_id, album_id);

CREATE TABLE location (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  category_id CHAR(36) COLLATE "C",
  kind VARCHAR(16) NOT NULL,
  name VARCHAR(255) NOT NULL,
  name_key TEXT COLLATE "C" NOT NULL,
  name_sort BYTEA NOT NULL,
  latitude DOUBLE PRECISION,
  longitude DOUBLE PRECISION,
  is_triaged BOOLEAN NOT NULL DEFAULT FALSE,
  CHECK (kind IN ('category', 'location')),
  CHECK (kind <> 'category' OR (category_id IS NULL AND latitude IS NULL AND longitude IS NULL)),
  CHECK (kind <> 'location' OR (latitude IS NOT NULL AND longitude IS NOT NULL)),
  CHECK (latitude BETWEEN -90 AND 90),
  CHECK (longitude BETWEEN -180 AND 180),
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id, category_id) REFERENCES location (repository_id, id)
) INHERITS (_core);

CREATE TRIGGER location_updated_at BEFORE UPDATE ON location FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX location_01 ON location (repository_id, name_key);
CREATE INDEX location_02 ON location (category_id, repository_id);

CREATE TABLE location_asset (
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  location_id CHAR(36) COLLATE "C" NOT NULL,
  asset_id CHAR(36) COLLATE "C" NOT NULL,
  FOREIGN KEY (repository_id, location_id) REFERENCES location (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE
) INHERITS (_core);

CREATE TRIGGER location_asset_updated_at BEFORE UPDATE ON location_asset FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX location_asset_01 ON location_asset (location_id, asset_id);
CREATE UNIQUE INDEX location_asset_02 ON location_asset (asset_id) INCLUDE (location_id);

CREATE TABLE custom_field (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  name TEXT NOT NULL,
  name_key TEXT COLLATE "C" NOT NULL,
  name_sort BYTEA NOT NULL,
  field_type TEXT NOT NULL CHECK (field_type IN ('keyword', 'text', 'date', 'number', 'boolean', 'url')),
  color TEXT CHECK (color IN ('red', 'orange', 'yellow', 'green', 'teal', 'blue', 'purple', 'pink')),
  is_multiple BOOLEAN NOT NULL,
  has_presets BOOLEAN NOT NULL,
  CHECK (field_type <> 'text' OR color IS NULL),
  CHECK (field_type NOT IN ('text', 'boolean') OR (is_multiple = FALSE AND has_presets = FALSE)),
  UNIQUE (id, repository_id)
) INHERITS (_core);

CREATE TRIGGER custom_field_updated_at BEFORE UPDATE ON custom_field FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX custom_field_01 ON custom_field (repository_id, name_key);

CREATE TABLE custom_field_preset (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  field_id CHAR(36) COLLATE "C" NOT NULL,
  position INT NOT NULL,
  value_text TEXT,
  value_number DECIMAL,
  value_date DATE,
  value_key TEXT COLLATE "C" NOT NULL,
  CHECK (
    (value_text IS NOT NULL AND value_number IS NULL AND value_date IS NULL)
    OR (value_text IS NULL AND value_number IS NOT NULL AND value_date IS NULL)
    OR (value_text IS NULL AND value_number IS NULL AND value_date IS NOT NULL)
  ),
  UNIQUE (id, field_id, repository_id),
  FOREIGN KEY (repository_id, field_id) REFERENCES custom_field (repository_id, id) ON DELETE CASCADE
) INHERITS (_core);

CREATE TRIGGER custom_field_preset_updated_at BEFORE UPDATE ON custom_field_preset FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX custom_field_preset_01 ON custom_field_preset (field_id, value_key);

CREATE TABLE custom_field_value (
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  asset_id CHAR(36) COLLATE "C" NOT NULL,
  field_id CHAR(36) COLLATE "C" NOT NULL,
  preset_id CHAR(36) COLLATE "C",
  value_text TEXT,
  value_number DECIMAL,
  value_date DATE,
  value_boolean BOOLEAN,
  value_key TEXT COLLATE "C",
  CHECK (
    (preset_id IS NOT NULL AND value_text IS NULL AND value_number IS NULL AND value_date IS NULL AND value_boolean IS NULL)
    OR (preset_id IS NULL AND value_text IS NOT NULL AND value_number IS NULL AND value_date IS NULL AND value_boolean IS NULL)
    OR (preset_id IS NULL AND value_text IS NULL AND value_number IS NOT NULL AND value_date IS NULL AND value_boolean IS NULL)
    OR (preset_id IS NULL AND value_text IS NULL AND value_number IS NULL AND value_date IS NOT NULL AND value_boolean IS NULL)
    OR (preset_id IS NULL AND value_text IS NULL AND value_number IS NULL AND value_date IS NULL AND value_boolean IS NOT NULL)
  ),
  CHECK ((value_key IS NULL) = (preset_id IS NOT NULL) OR value_text IS NOT NULL),
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, field_id) REFERENCES custom_field (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, field_id, preset_id) REFERENCES custom_field_preset (repository_id, field_id, id) ON DELETE CASCADE
) INHERITS (_core);

CREATE TRIGGER custom_field_value_updated_at BEFORE UPDATE ON custom_field_value FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX custom_field_value_01 ON custom_field_value (asset_id, preset_id);
CREATE UNIQUE INDEX custom_field_value_02 ON custom_field_value (field_id, asset_id, value_key);
-- Without field_id, PostgreSQL can read every value of the field for each deleted Preset while the table has no statistics
CREATE INDEX custom_field_value_03 ON custom_field_value (preset_id, field_id, asset_id) WHERE preset_id IS NOT NULL;
CREATE UNIQUE INDEX custom_field_value_04 ON custom_field_value (asset_id, field_id) WHERE preset_id IS NULL AND value_key IS NULL;

CREATE TABLE search_document (
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  asset_id CHAR(36) COLLATE "C" NOT NULL,
  body TEXT NOT NULL,
  tsv TSVECTOR GENERATED ALWAYS AS (to_tsvector('simple', body)) STORED,
  updated_at TIMESTAMP WITH TIME ZONE DEFAULT NULL,
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER search_document_updated_at BEFORE UPDATE ON search_document FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX search_document_01 ON search_document (asset_id, repository_id);
CREATE INDEX search_document_02 ON search_document USING gin (tsv);

CREATE TABLE import_watch_folder (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  name TEXT NOT NULL,
  name_sort BYTEA NOT NULL,
  path TEXT COLLATE "C" NOT NULL UNIQUE,
  dest_folder_id CHAR(36) COLLATE "C",
  deletes_imported BOOLEAN NOT NULL DEFAULT FALSE,
  is_paused BOOLEAN NOT NULL DEFAULT FALSE,
  account_id CHAR(36) COLLATE "C" NOT NULL REFERENCES account (id),
  status_reason TEXT,
  last_scan_at TIMESTAMP WITH TIME ZONE,
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id, dest_folder_id) REFERENCES folder (repository_id, id)
) INHERITS (_core);

CREATE TRIGGER import_watch_folder_updated_at BEFORE UPDATE ON import_watch_folder FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX import_watch_folder_01 ON import_watch_folder (repository_id);
CREATE INDEX import_watch_folder_02 ON import_watch_folder (account_id);

CREATE TABLE watch_folder_file (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  watch_folder_id CHAR(36) COLLATE "C" NOT NULL,
  rel_path TEXT COLLATE "C" NOT NULL,
  size_bytes BIGINT NOT NULL,
  modified_at BIGINT NOT NULL,
  state TEXT NOT NULL DEFAULT 'seen'
    CHECK (state IN ('seen', 'handled', 'imported', 'final', 'retry', 'parked')),
  attempts INT NOT NULL DEFAULT 0 CHECK (attempts >= 0),
  last_seen_at TIMESTAMP WITH TIME ZONE NOT NULL,
  FOREIGN KEY (repository_id, watch_folder_id) REFERENCES import_watch_folder (repository_id, id) ON DELETE CASCADE
) INHERITS (_core);

CREATE TRIGGER watch_folder_file_updated_at BEFORE UPDATE ON watch_folder_file FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX watch_folder_file_01 ON watch_folder_file (watch_folder_id, rel_path);

CREATE TABLE external_folder (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  folder_id CHAR(36) COLLATE "C" NOT NULL,
  path TEXT COLLATE "C" NOT NULL,
  is_path_unproven BOOLEAN NOT NULL DEFAULT FALSE,
  is_paused BOOLEAN NOT NULL DEFAULT FALSE,
  account_id CHAR(36) COLLATE "C" NOT NULL REFERENCES account (id),
  status_reason TEXT,
  last_scan_at TIMESTAMP WITH TIME ZONE,
  scan_note TEXT,
  held_up_to TIMESTAMP WITH TIME ZONE,
  is_removed BOOLEAN NOT NULL DEFAULT FALSE,
  removed_at TIMESTAMP WITH TIME ZONE,
  is_purged BOOLEAN NOT NULL DEFAULT FALSE,
  CHECK ((is_removed = FALSE AND removed_at IS NULL) OR (is_removed = TRUE AND removed_at IS NOT NULL)),
  CHECK (is_removed = TRUE OR is_purged = FALSE),
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id, folder_id) REFERENCES folder (repository_id, id) DEFERRABLE INITIALLY DEFERRED
) INHERITS (_core);

CREATE TRIGGER external_folder_updated_at BEFORE UPDATE ON external_folder FOR EACH ROW EXECUTE FUNCTION set_updated_at();

ALTER TABLE folder ADD CONSTRAINT folder_external_folder
  FOREIGN KEY (repository_id, external_folder_id) REFERENCES external_folder (repository_id, id);
ALTER TABLE asset ADD CONSTRAINT asset_external_folder
  FOREIGN KEY (repository_id, external_folder_id) REFERENCES external_folder (repository_id, id);

CREATE UNIQUE INDEX external_folder_01 ON external_folder (repository_id, path) WHERE NOT is_removed;
CREATE INDEX external_folder_02 ON external_folder (account_id);
CREATE UNIQUE INDEX external_folder_03 ON external_folder (folder_id);

CREATE TABLE external_file (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  external_folder_id CHAR(36) COLLATE "C" NOT NULL,
  rel_path TEXT COLLATE "C" NOT NULL,
  size_bytes BIGINT NOT NULL,
  modified_at BIGINT NOT NULL,
  found_at TIMESTAMP WITH TIME ZONE NOT NULL,
  gone_at TIMESTAMP WITH TIME ZONE,
  maybe_seen_at TIMESTAMP WITH TIME ZONE,
  changed_at TIMESTAMP WITH TIME ZONE,
  volume TEXT COLLATE "C",
  checksum CHAR(64) COLLATE "C",
  new_checksum CHAR(64) COLLATE "C",
  is_same_picture BOOLEAN,
  accepted_checksum CHAR(64) COLLATE "C",
  state TEXT COLLATE "C" NOT NULL DEFAULT 'seen'
    CHECK (state IN ('seen', 'indexed', 'changed', 'duplicate', 'final', 'retry', 'parked', 'gone')),
  attempts INT NOT NULL DEFAULT 0 CHECK (attempts >= 0),
  asset_id CHAR(36) COLLATE "C",
  CHECK (asset_id IS NOT NULL OR state NOT IN ('indexed', 'changed', 'gone')),
  FOREIGN KEY (repository_id, external_folder_id) REFERENCES external_folder (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE
) INHERITS (_core);

CREATE TRIGGER external_file_updated_at BEFORE UPDATE ON external_file FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX external_file_01 ON external_file (external_folder_id, rel_path);
CREATE UNIQUE INDEX external_file_02 ON external_file (asset_id) WHERE asset_id IS NOT NULL;
CREATE INDEX external_file_03 ON external_file (external_folder_id, state) WHERE state <> 'indexed';

CREATE TABLE external_closed_directory (
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  external_folder_id CHAR(36) COLLATE "C" NOT NULL,
  rel_path TEXT COLLATE "C" NOT NULL,
  look BIGINT NOT NULL,
  found_at TIMESTAMP WITH TIME ZONE NOT NULL,
  FOREIGN KEY (repository_id, external_folder_id) REFERENCES external_folder (repository_id, id) ON DELETE CASCADE
) INHERITS (_core);

CREATE TRIGGER external_closed_directory_updated_at BEFORE UPDATE ON external_closed_directory FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX external_closed_directory_01 ON external_closed_directory (external_folder_id, rel_path);

CREATE TABLE external_removal (
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  external_folder_id CHAR(36) COLLATE "C" NOT NULL,
  removed_at TIMESTAMP WITH TIME ZONE NOT NULL,
  lost_at TIMESTAMP WITH TIME ZONE NOT NULL,
  assets INT NOT NULL CHECK (assets >= 0),
  files INT NOT NULL CHECK (files >= assets),
  FOREIGN KEY (repository_id, external_folder_id) REFERENCES external_folder (repository_id, id) ON DELETE CASCADE
) INHERITS (_core);

CREATE TRIGGER external_removal_updated_at BEFORE UPDATE ON external_removal FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX external_removal_01 ON external_removal (external_folder_id, removed_at);

CREATE TABLE recoverable_asset (
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  asset_id CHAR(36) COLLATE "C" NOT NULL PRIMARY KEY,
  external_folder_id CHAR(36) COLLATE "C" NOT NULL,
  rel_path TEXT COLLATE "C" NOT NULL,
  size_bytes BIGINT NOT NULL,
  volume TEXT COLLATE "C",
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, external_folder_id) REFERENCES external_folder (repository_id, id)
) INHERITS (_core);

CREATE TRIGGER recoverable_asset_updated_at BEFORE UPDATE ON recoverable_asset FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX recoverable_asset_01 ON recoverable_asset (external_folder_id);

CREATE TABLE recoverable_membership (
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  asset_id CHAR(36) COLLATE "C" NOT NULL,
  album_id CHAR(36) COLLATE "C",
  location_id CHAR(36) COLLATE "C",
  CHECK ((album_id IS NULL) <> (location_id IS NULL)),
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, album_id) REFERENCES album (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, location_id) REFERENCES location (repository_id, id) ON DELETE CASCADE
) INHERITS (_core);

CREATE TRIGGER recoverable_membership_updated_at BEFORE UPDATE ON recoverable_membership FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX recoverable_membership_01 ON recoverable_membership (asset_id);
CREATE UNIQUE INDEX recoverable_membership_02 ON recoverable_membership (album_id, asset_id) WHERE album_id IS NOT NULL;
CREATE UNIQUE INDEX recoverable_membership_03 ON recoverable_membership (location_id, asset_id) WHERE location_id IS NOT NULL;
CREATE UNIQUE INDEX recoverable_membership_04 ON recoverable_membership (asset_id) WHERE location_id IS NOT NULL;

CREATE TABLE recoverable_cover (
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  person_id CHAR(36) COLLATE "C" NOT NULL,
  face_id CHAR(36) COLLATE "C" NOT NULL,
  given_face_id CHAR(36) COLLATE "C",
  FOREIGN KEY (repository_id, person_id) REFERENCES person (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, face_id) REFERENCES face (repository_id, id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, given_face_id) REFERENCES face (repository_id, id) ON DELETE CASCADE
) INHERITS (_core);

CREATE TRIGGER recoverable_cover_updated_at BEFORE UPDATE ON recoverable_cover FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX recoverable_cover_01 ON recoverable_cover (face_id, person_id);
CREATE INDEX recoverable_cover_02 ON recoverable_cover (person_id);
CREATE INDEX recoverable_cover_03 ON recoverable_cover (given_face_id) WHERE given_face_id IS NOT NULL;

CREATE TABLE external_history (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  external_folder_id CHAR(36) COLLATE "C" NOT NULL,
  name TEXT NOT NULL,
  path TEXT COLLATE "C" NOT NULL,
  kind TEXT NOT NULL
    CHECK (kind IN ('removed', 'removed_gone', 'hold_begun', 'hold_ended', 'changes_accepted', 'path_edited', 'path_proven',
                    'paused', 'resumed', 'unavailable', 'available', 'deleted', 'restored', 'purged_now', 'returned',
                    'window_ended')),
  actor jsonb,
  reason TEXT,
  params jsonb,
  assets INT CHECK (assets >= 0),
  created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
  CHECK (reason IS NOT NULL OR params IS NULL),
  UNIQUE (id, repository_id)
);

CREATE TRIGGER external_history_append_only BEFORE UPDATE ON external_history FOR EACH ROW EXECUTE FUNCTION refuse_update();

CREATE INDEX external_history_01 ON external_history (repository_id, created_at, id);
CREATE INDEX external_history_02 ON external_history (external_folder_id, created_at, id);

CREATE TABLE external_history_file (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  entry_id CHAR(36) COLLATE "C" NOT NULL,
  rel_path TEXT COLLATE "C" NOT NULL,
  asset_id CHAR(36) COLLATE "C",
  reason TEXT,
  params jsonb,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
  CHECK (reason IS NOT NULL OR params IS NULL),
  FOREIGN KEY (repository_id, entry_id) REFERENCES external_history (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER external_history_file_append_only BEFORE UPDATE ON external_history_file FOR EACH ROW EXECUTE FUNCTION refuse_update();

CREATE INDEX external_history_file_01 ON external_history_file (entry_id, rel_path, id);
CREATE INDEX external_history_file_02 ON external_history_file (asset_id);

CREATE TABLE library_history (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  action TEXT COLLATE "C" NOT NULL,
  actor_id CHAR(36) COLLATE "C",
  actor jsonb,
  assets INT CHECK (assets >= 0),
  names TEXT NOT NULL,
  detail jsonb NOT NULL,
  undoes_id CHAR(36) COLLATE "C",
  created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
  CHECK ((actor_id IS NULL) = (actor IS NULL)),
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id, undoes_id) REFERENCES library_history (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER library_history_append_only BEFORE UPDATE ON library_history FOR EACH ROW EXECUTE FUNCTION refuse_update();

CREATE INDEX library_history_01 ON library_history (repository_id, created_at, id);
CREATE INDEX library_history_02 ON library_history (repository_id, actor_id, created_at, id);
CREATE INDEX library_history_03 ON library_history (repository_id, action, created_at, id);
CREATE INDEX library_history_04 ON library_history (undoes_id) WHERE undoes_id IS NOT NULL;

CREATE TABLE import (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  source TEXT NOT NULL
    CHECK (source IN ('upload', 'watch_folder', 'external_folder')),
  name TEXT,
  -- Single columns, this one and the next: with a composite key, SET NULL would also clear repository_id, which is NOT NULL
  watch_folder_id CHAR(36) COLLATE "C" REFERENCES import_watch_folder (id) ON DELETE SET NULL,
  external_folder_id CHAR(36) COLLATE "C" REFERENCES external_folder (id) ON DELETE SET NULL,
  account_id CHAR(36) COLLATE "C" REFERENCES account (id) ON DELETE SET NULL,
  dest_folder_id CHAR(36) COLLATE "C",
  dest_path TEXT,
  expected_files INT CHECK (expected_files >= 0),
  is_complete BOOLEAN NOT NULL DEFAULT FALSE,
  closed_at TIMESTAMP WITH TIME ZONE,
  pending INT NOT NULL DEFAULT 0 CHECK (pending >= 0),
  imported INT NOT NULL DEFAULT 0 CHECK (imported >= 0),
  duplicate INT NOT NULL DEFAULT 0 CHECK (duplicate >= 0),
  unsupported INT NOT NULL DEFAULT 0 CHECK (unsupported >= 0),
  failed INT NOT NULL DEFAULT 0 CHECK (failed >= 0),
  UNIQUE (id, repository_id),
  CHECK (dest_folder_id IS NULL OR dest_path IS NULL),
  FOREIGN KEY (repository_id, dest_folder_id) REFERENCES folder (repository_id, id)
) INHERITS (_core);

CREATE TRIGGER import_updated_at BEFORE UPDATE ON import FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX import_01 ON import (repository_id, created_at);
CREATE INDEX import_02 ON import (watch_folder_id) WHERE watch_folder_id IS NOT NULL;
CREATE INDEX import_03 ON import (repository_id, created_at) WHERE closed_at IS NULL;
CREATE INDEX import_04 ON import (account_id) WHERE account_id IS NOT NULL;
CREATE INDEX import_05 ON import (dest_folder_id) WHERE dest_folder_id IS NOT NULL;
CREATE INDEX import_06 ON import (external_folder_id) WHERE external_folder_id IS NOT NULL;

CREATE TABLE import_file (
  id CHAR(36) COLLATE "C" PRIMARY KEY,
  repository_id CHAR(36) COLLATE "C" NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
  import_id CHAR(36) COLLATE "C" NOT NULL,
  rel_path TEXT COLLATE "C" NOT NULL,
  -- Not indexed: a long path's key can exceed the size limit of a btree entry (about 2.7 KB), and the insert would fail
  rel_path_sort BYTEA NOT NULL,
  outcome TEXT COLLATE "C" NOT NULL DEFAULT 'pending'
    CHECK (outcome IN ('pending', 'imported', 'duplicate', 'unsupported', 'failed')),
  reason TEXT,
  -- A single column: with a composite key, SET NULL would also clear repository_id, which is NOT NULL
  asset_id CHAR(36) COLLATE "C" REFERENCES asset (id) ON DELETE SET NULL,
  size_bytes BIGINT NOT NULL,
  FOREIGN KEY (repository_id, import_id) REFERENCES import (repository_id, id) ON DELETE CASCADE
) INHERITS (_core);

CREATE TRIGGER import_file_updated_at BEFORE UPDATE ON import_file FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX import_file_01 ON import_file (import_id, outcome);
CREATE INDEX import_file_02 ON import_file (asset_id) WHERE asset_id IS NOT NULL;
