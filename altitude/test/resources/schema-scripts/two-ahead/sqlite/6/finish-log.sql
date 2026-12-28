-- SQLite can add a constraint only to a new table
CREATE TABLE new_step_log (
  id INT PRIMARY KEY,
  step TEXT NOT NULL,
  item INT NOT NULL CHECK (item >= 0),
  found_version INT NOT NULL,
  upgrading_to INT NOT NULL
);

INSERT INTO new_step_log SELECT * FROM step_log;
DROP TABLE step_log;
ALTER TABLE new_step_log RENAME TO step_log;

INSERT INTO step_log (id, step, item, found_version, upgrading_to)
     SELECT (SELECT COUNT(*) FROM step_log) + 1, 'finish-log', 0, version, upgrading_to FROM system;
