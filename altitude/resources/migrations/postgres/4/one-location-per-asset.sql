DROP INDEX location_asset_01;
DROP INDEX location_asset_02;
CREATE INDEX location_asset_01 ON location_asset (location_id, asset_id);
CREATE UNIQUE INDEX location_asset_02 ON location_asset (asset_id) INCLUDE (location_id);
CREATE UNIQUE INDEX recoverable_membership_04 ON recoverable_membership (asset_id) WHERE location_id IS NOT NULL;
