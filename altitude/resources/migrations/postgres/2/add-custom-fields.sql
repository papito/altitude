-- PostgreSQL refuses to drop a column that a trigger names
DROP TRIGGER asset_updated_at ON asset;
ALTER TABLE asset DROP COLUMN user_metadata;
CREATE TRIGGER asset_updated_at BEFORE UPDATE OF
  filename, folder_id, is_triaged, is_recycled, edit_rev, is_pipeline_processed
  ON asset FOR EACH ROW EXECUTE FUNCTION set_updated_at();

DROP TABLE metadata_parameter;
DROP TABLE metadata_field;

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
CREATE INDEX custom_field_value_03 ON custom_field_value (preset_id, field_id, asset_id) WHERE preset_id IS NOT NULL;
CREATE UNIQUE INDEX custom_field_value_04 ON custom_field_value (asset_id, field_id) WHERE preset_id IS NULL AND value_key IS NULL;
