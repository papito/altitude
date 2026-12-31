-- A rebuild, as ADD COLUMN puts a column after the large ones, where each read of it walks their overflow pages
CREATE TABLE new_asset (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  owner_user_id CHAR(36) NOT NULL REFERENCES account (id),
  checksum CHAR(64) NOT NULL,
  media_type VARCHAR(64) NOT NULL,
  media_subtype VARCHAR(64) NOT NULL,
  mime_type VARCHAR(64) NOT NULL,
  width INT NOT NULL DEFAULT 0,
  height INT NOT NULL DEFAULT 0,
  area_size INT NOT NULL,
  folder_id CHAR(36),
  external_folder_id CHAR(36),
  filename TEXT NOT NULL,
  size_bytes BIGINT NOT NULL,
  is_recycled TINYINT NOT NULL DEFAULT 0,
  is_triaged TINYINT NOT NULL DEFAULT 0,
  is_purged TINYINT NOT NULL DEFAULT 0,
  recycled_at DATETIME,
  is_recoverable TINYINT NOT NULL DEFAULT 0,
  is_pipeline_processed TINYINT NOT NULL DEFAULT 0,
  is_face_scanned TINYINT NOT NULL DEFAULT 0,
  original_created_at DATETIME,
  original_created_at_source TEXT,
  latitude REAL,
  longitude REAL,
  duration_ms INTEGER,
  sharpness REAL,
  luminance REAL,
  clipped_highlights REAL,
  crushed_shadows REAL,
  image_quality INTEGER,
  perceptual_hash BIGINT,
  sequence_id CHAR(36),
  stack_primary_id CHAR(36),
  version INTEGER NOT NULL DEFAULT 1,
  file_key VARCHAR(16) NOT NULL DEFAULT '',
  stored_bytes BIGINT NOT NULL,
  needs_preview TINYINT NOT NULL DEFAULT 0,
  needs_cleanup TINYINT NOT NULL DEFAULT 0,
  original_owner TEXT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  filename_sort BLOB NOT NULL,
  public_metadata TEXT,
  histogram BLOB,
  dinov2_embedding BLOB,
  siglip2_embedding BLOB,
  extracted_metadata TEXT,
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
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, folder_id) REFERENCES folder (repository_id, id),
  FOREIGN KEY (repository_id, stack_primary_id) REFERENCES asset (repository_id, id),
  FOREIGN KEY (repository_id, external_folder_id) REFERENCES external_folder (repository_id, id)
);

INSERT INTO new_asset (
  id, repository_id, owner_user_id, checksum, media_type, media_subtype, mime_type, width, height, area_size, folder_id,
  external_folder_id, filename, size_bytes, is_recycled, is_triaged, is_purged, recycled_at, is_recoverable,
  is_pipeline_processed, is_face_scanned, original_created_at, original_created_at_source, latitude, longitude, duration_ms,
  sharpness, luminance, clipped_highlights, crushed_shadows, image_quality, perceptual_hash, sequence_id, stack_primary_id,
  needs_preview, original_owner, created_at, updated_at, filename_sort, public_metadata, histogram, dinov2_embedding,
  siglip2_embedding, extracted_metadata, file_key, stored_bytes, needs_cleanup
)
SELECT
  id, repository_id, owner_user_id, checksum, media_type, media_subtype, mime_type, width, height, area_size, folder_id,
  external_folder_id, filename, size_bytes, is_recycled, is_triaged, is_purged, recycled_at, is_recoverable,
  is_pipeline_processed, is_face_scanned, original_created_at, original_created_at_source, latitude, longitude, duration_ms,
  sharpness, luminance, clipped_highlights, crushed_shadows, image_quality, perceptual_hash, sequence_id, stack_primary_id,
  needs_preview, original_owner, created_at, updated_at, filename_sort, public_metadata, histogram, dinov2_embedding,
  siglip2_embedding, extracted_metadata,
  CASE WHEN external_folder_id IS NULL THEN '' ELSE substr(checksum, 1, 16) END, size_bytes,
  id IN (SELECT asset_id FROM asset_edit)
  FROM asset;

DROP TABLE asset_edit;
DROP TABLE asset;
ALTER TABLE new_asset RENAME TO asset;

CREATE TRIGGER asset_updated_at AFTER UPDATE OF
  filename, folder_id, is_triaged, is_recycled, version, is_pipeline_processed
ON asset BEGIN
  UPDATE asset SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

CREATE UNIQUE INDEX asset_01 ON asset (repository_id, checksum) WHERE is_recycled = FALSE;
CREATE INDEX asset_search_date_taken ON asset (
  repository_id, is_recycled, is_pipeline_processed, date(original_created_at), original_created_at, id, folder_id, is_triaged,
  created_at, stack_primary_id
);
CREATE INDEX asset_search_created ON asset (
  repository_id, is_recycled, is_pipeline_processed, created_at, id, is_triaged, original_created_at, stack_primary_id
);
CREATE INDEX asset_triage_created ON asset (
  repository_id, is_recycled, is_pipeline_processed, created_at, id, stack_primary_id
) WHERE is_triaged = TRUE;
CREATE INDEX asset_triage_date_taken ON asset (
  repository_id, is_recycled, is_pipeline_processed, date(original_created_at), original_created_at, id, folder_id,
  stack_primary_id
) WHERE is_triaged = TRUE;
CREATE INDEX asset_triage_undated ON asset (repository_id, owner_user_id, width, height, created_at, id)
  WHERE is_triaged = TRUE AND original_created_at IS NULL;
CREATE INDEX asset_folder ON asset (folder_id);
CREATE INDEX asset_external ON asset (external_folder_id) WHERE external_folder_id IS NOT NULL;
CREATE INDEX asset_geo ON asset (
  repository_id, is_recycled, is_pipeline_processed, latitude, longitude, id, original_created_at, is_triaged, stack_primary_id
) WHERE latitude IS NOT NULL;
CREATE INDEX asset_sequence ON asset (repository_id, sequence_id) WHERE sequence_id IS NOT NULL;
CREATE INDEX asset_stack ON asset (repository_id, stack_primary_id, is_recycled, id) WHERE stack_primary_id IS NOT NULL;
CREATE INDEX asset_face_scan ON asset (repository_id, created_at, id) WHERE is_face_scanned = FALSE;
CREATE INDEX asset_owner ON asset (owner_user_id);
CREATE INDEX asset_needs_preview ON asset (repository_id, id) WHERE needs_preview = TRUE;
CREATE INDEX asset_needs_cleanup ON asset (repository_id, id) WHERE needs_cleanup = TRUE;
CREATE INDEX asset_importer ON asset (json_extract(original_owner, '$.id'));

CREATE TABLE asset_version (
  repository_id CHAR(36) NOT NULL,
  asset_id CHAR(36) NOT NULL,
  version INTEGER NOT NULL,
  file_key VARCHAR(16) NOT NULL,
  checksum CHAR(64) NOT NULL,
  media_type VARCHAR(64) NOT NULL,
  media_subtype VARCHAR(64) NOT NULL,
  mime_type VARCHAR(64) NOT NULL,
  filename TEXT NOT NULL,
  size_bytes BIGINT NOT NULL,
  width INTEGER NOT NULL,
  height INTEGER NOT NULL,
  source TEXT NOT NULL CHECK (source IN ('import', 'edit', 'upload', 'restored')),
  restored_from INTEGER,
  comment TEXT,
  created_by_account_id CHAR(36) REFERENCES account (id) ON DELETE SET NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  CHECK ((source = 'restored') = (restored_from IS NOT NULL)),
  PRIMARY KEY (repository_id, asset_id, version),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, asset_id) REFERENCES asset (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER asset_version_updated_at AFTER UPDATE ON asset_version BEGIN
  UPDATE asset_version SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

INSERT INTO asset_version (
  repository_id, asset_id, version, file_key, checksum, media_type, media_subtype, mime_type, filename, size_bytes, width, height,
  source, created_by_account_id, created_at
)
SELECT asset.repository_id, asset.id, 1, '', checksum, media_type, media_subtype, mime_type, filename, size_bytes, width,
       height, 'import', account.id, asset.created_at
  FROM asset
       LEFT JOIN account ON account.id = json_extract(asset.original_owner, '$.id')
 WHERE asset.external_folder_id IS NULL;

CREATE INDEX asset_version_01 ON asset_version (repository_id, checksum);
CREATE INDEX asset_version_02 ON asset_version (created_by_account_id) WHERE created_by_account_id IS NOT NULL;
