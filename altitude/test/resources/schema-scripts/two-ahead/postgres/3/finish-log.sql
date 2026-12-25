ALTER TABLE step_log ADD CHECK (item >= 0);

INSERT INTO step_log (id, step, item, found_version, upgrading_to)
     SELECT (SELECT COUNT(*) FROM step_log) + 1, 'finish-log', 0, version, upgrading_to FROM system;
