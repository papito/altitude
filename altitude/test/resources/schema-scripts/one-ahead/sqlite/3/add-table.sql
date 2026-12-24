-- The next version's script, with none for a later version (StartupTests): a Migration that lacks a later script or version
-- must fail before this runs
CREATE TABLE migrated_ahead (
  id INT PRIMARY KEY
);
