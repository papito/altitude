-- What each script and each batch of the test's versions found as it ran (TestMigrations)
CREATE TABLE step_log (
  id INT PRIMARY KEY,
  step TEXT NOT NULL,
  -- The last item of a batch, 0 for a script
  item INT NOT NULL,
  found_version INT NOT NULL,
  upgrading_to INT NOT NULL
);

-- Refers to the log, to which the next version adds a constraint
CREATE TABLE step_note (
  log_id INT PRIMARY KEY REFERENCES step_log (id) ON DELETE CASCADE
);

-- The table that a Migration reads its own state from may change too
ALTER TABLE system ADD COLUMN step_count INT;

INSERT INTO step_log (id, step, item, found_version, upgrading_to) SELECT 1, 'add-log', 0, version, upgrading_to FROM system;
INSERT INTO step_note (log_id) VALUES (1);
