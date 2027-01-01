INSERT INTO setting (name, value, default_value) VALUES
  ('duplicate.max_difference', '4', '4'),
  ('duplicate.match_raw', 'false', 'false');

ALTER TABLE asset ADD COLUMN needs_duplicate_check BOOLEAN NOT NULL DEFAULT TRUE;

CREATE INDEX asset_needs_duplicate_check ON asset (repository_id, id) WHERE needs_duplicate_check;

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
