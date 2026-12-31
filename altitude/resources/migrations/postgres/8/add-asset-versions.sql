ALTER TABLE asset
  ADD COLUMN version INT NOT NULL DEFAULT 1,
  ADD COLUMN file_key VARCHAR(16) COLLATE "C" NOT NULL DEFAULT '',
  ADD COLUMN stored_bytes BIGINT,
  ADD COLUMN needs_cleanup BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE asset
   SET stored_bytes = size_bytes, file_key = CASE WHEN external_folder_id IS NULL THEN '' ELSE LEFT(checksum, 16) END,
       needs_cleanup = id IN (SELECT asset_id FROM asset_edit);
ALTER TABLE asset ALTER COLUMN stored_bytes SET NOT NULL;
DROP TABLE asset_edit;

CREATE INDEX asset_needs_cleanup ON asset (repository_id, id) WHERE needs_cleanup;

DROP TRIGGER asset_updated_at ON asset;
CREATE TRIGGER asset_updated_at BEFORE UPDATE OF
  filename, folder_id, is_triaged, is_recycled, version, is_pipeline_processed
  ON asset FOR EACH ROW EXECUTE FUNCTION set_updated_at();
ALTER TABLE asset DROP COLUMN edit_rev;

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

INSERT INTO asset_version (
  repository_id, asset_id, version, file_key, checksum, media_type, media_subtype, mime_type, filename, size_bytes, width, height,
  source, created_by_account_id, created_at
)
SELECT asset.repository_id, asset.id, 1, '', checksum, media_type, media_subtype, mime_type, filename, size_bytes, width,
       height, 'import', account.id, asset.created_at
  FROM asset
       LEFT JOIN account ON account.id = asset.original_owner->>'id'
 WHERE asset.external_folder_id IS NULL;

CREATE INDEX asset_version_01 ON asset_version (repository_id, checksum);
CREATE INDEX asset_version_02 ON asset_version (created_by_account_id) WHERE created_by_account_id IS NOT NULL;
