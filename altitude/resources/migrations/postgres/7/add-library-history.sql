INSERT INTO setting (name, value, default_value) VALUES ('library.history_days', '90', '90');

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
