-- SQLite refuses to drop a column that a trigger names
DROP TRIGGER asset_updated_at;
ALTER TABLE asset DROP COLUMN user_metadata;
CREATE TRIGGER asset_updated_at AFTER UPDATE OF
  filename, folder_id, is_triaged, is_recycled, edit_rev, is_pipeline_processed
ON asset BEGIN
  UPDATE asset SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

DROP TABLE metadata_parameter;
DROP TABLE metadata_field;

CREATE TABLE custom_field (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  name TEXT NOT NULL,
  name_key TEXT NOT NULL,
  name_sort BLOB NOT NULL,
  field_type TEXT NOT NULL CHECK (field_type IN ('keyword', 'text', 'date', 'number', 'boolean', 'url')),
  color TEXT CHECK (color IN ('red', 'orange', 'yellow', 'green', 'teal', 'blue', 'purple', 'pink')),
  is_multiple TINYINT NOT NULL,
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
  value_text TEXT,
  value_number DECIMAL,
  value_date DATE,
  value_key TEXT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  updated_at DATETIME DEFAULT NULL,
  CHECK (
    (value_text IS NOT NULL AND value_number IS NULL AND value_date IS NULL)
    OR (value_text IS NULL AND value_number IS NOT NULL AND value_date IS NULL)
    OR (value_text IS NULL AND value_number IS NULL AND value_date IS NOT NULL)
  ),
  UNIQUE (id, field_id, repository_id),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, field_id) REFERENCES custom_field (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER custom_field_preset_updated_at AFTER UPDATE ON custom_field_preset BEGIN
  UPDATE custom_field_preset SET updated_at = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', 'now'), '0'), '.') WHERE rowid = new.rowid;
END;

CREATE UNIQUE INDEX custom_field_preset_01 ON custom_field_preset (field_id, value_key);

CREATE TABLE custom_field_value (
  repository_id CHAR(36) NOT NULL,
  asset_id CHAR(36) NOT NULL,
  field_id CHAR(36) NOT NULL,
  preset_id CHAR(36),
  value_text TEXT,
  value_number DECIMAL,
  value_date DATE,
  value_boolean TINYINT,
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

CREATE UNIQUE INDEX custom_field_value_01 ON custom_field_value (asset_id, preset_id);
CREATE UNIQUE INDEX custom_field_value_02 ON custom_field_value (field_id, asset_id, value_key);
CREATE INDEX custom_field_value_03 ON custom_field_value (preset_id, field_id, asset_id) WHERE preset_id IS NOT NULL;
CREATE UNIQUE INDEX custom_field_value_04 ON custom_field_value (asset_id, field_id) WHERE preset_id IS NULL AND value_key IS NULL;

-- A change of tokenizer needs a new full-text table. The triggers that fill it are on search_document, so they stay.
DROP TABLE search_document_fts;
CREATE VIRTUAL TABLE search_document_fts USING fts5 (
  body,
  content='search_document',
  content_rowid='id',
  tokenize="unicode61 remove_diacritics 0 tokenchars '/'",
  prefix='2 3 4'
);
INSERT INTO search_document_fts (rowid, body) SELECT id, body FROM search_document;
