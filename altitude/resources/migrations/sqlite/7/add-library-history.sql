INSERT INTO setting (name, value, default_value) VALUES ('library.history_days', '90', '90');

CREATE TABLE library_history (
  id CHAR(36) PRIMARY KEY,
  repository_id CHAR(36) NOT NULL,
  action TEXT NOT NULL,
  actor_id CHAR(36),
  actor TEXT,
  assets INT CHECK (assets >= 0),
  names TEXT NOT NULL,
  detail TEXT NOT NULL,
  undoes_id CHAR(36),
  created_at DATETIME NOT NULL DEFAULT (datetime('now')),
  CHECK ((actor_id IS NULL) = (actor IS NULL)),
  UNIQUE (id, repository_id),
  FOREIGN KEY (repository_id) REFERENCES repository (id) ON DELETE CASCADE,
  FOREIGN KEY (repository_id, undoes_id) REFERENCES library_history (repository_id, id) ON DELETE CASCADE
);

CREATE TRIGGER library_history_append_only BEFORE UPDATE ON library_history BEGIN
  SELECT RAISE(ABORT, 'library_history is append-only');
END;

CREATE INDEX library_history_01 ON library_history (repository_id, created_at, id);
CREATE INDEX library_history_02 ON library_history (repository_id, actor_id, created_at, id);
CREATE INDEX library_history_03 ON library_history (repository_id, action, created_at, id);
CREATE INDEX library_history_04 ON library_history (undoes_id) WHERE undoes_id IS NOT NULL;
