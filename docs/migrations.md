# Migrations

Only what the code, its tests and `make check` do not show. The order of work is in the `make-migration` skill.

## Do

- **Never change what a shipped data step does.** `make check` compares only its key.
- **On SQLite, write a flag as 0 or 1 and a time as `SqliteOverrides.DATETIME_FORMATTER` does.** SQLite accepts others,
  but then a Backup with a JSON copy fails.
- **Leave `asset.updated_at` as it was**, as the Date Updated sort uses it. If a step writes a column that the
  `asset_updated_at` trigger names, put the old value back in a statement that sets `updated_at` alone.
- **Put no account, Library, table, path or reason for a failure into a `StepMessage` or the feed**: anyone can read them
  without a login.

A script that rebuilds a SQLite table:

- **Create the new table under another name, copy, drop the old one, then rename.** Renaming the old one first takes other
  tables' references along.
- **Name the columns on both sides of the copy**: an upgraded table may have them in another order.
- **Never make a table with a vector column `WITHOUT ROWID`**: sqlite-vector refuses it, and then no connection opens.
- **Delete or change referring rows yourself**: foreign keys are off, so nothing cascades.

A data step:

- **Use only what `StepContext` gives**, never a service, a DAO or `App.altitude`: they expect the newest schema.
- **Take the items in an order that the step's own work does not change**, such as by ID: the next batch starts after
  `Batch.position`, maybe in another process.
- **Keep a batch to a few seconds.** A stop cuts it off after `ServerShutdown.MIGRATION_GRACE`, and it runs again.
- **Make a batch that touches files safe to repeat**: a crash can come between its files and its commit, and two servers
  can both run it. Delete no file that the database still needs if the batch is undone.
- **Never change or delete an original.**
- **Leave out a Library on an Object store that is not this server's**: `system.server_id` is empty, as after a Server
  restore, or the Library's marker names another server. An Admin can take its files over only once the app runs, so a
  step that stops there locks the server out. Check the marker in each batch, before the first write. An outage or a
  missing marker stops the step.
- **Leave out an External file that is missing or changed**: its drive may be away, and only a scan, once the app runs,
  can tell that it is gone for good.
- **Let a bad item fail the step.** If the step skips it on purpose, count it in `Batch.done` and log it.

The code that runs the steps:

- **Set `system.upgrading_to` on a resume too**: an older build may have begun the Migration.
- **Give the Migration's `TransactionManager` no Settings.** That lifts PostgreSQL's statement time limit, as a script can
  take hours.

## What must stay readable

These run on a database of any older schema version. Do not rename, drop or redefine what they use, unless the statement
then works on both schemas. Name their columns, never `SELECT *` or a DAO's generic read, and none that a later version
adds.

- `SystemMetadataDao`: `getById`, `setUpgradingTo`, `updateVersion`.
- `MigrationStepDao`: every statement.
- `MigrationService`: `adminOf`, `assetCount`.
- `ServerRestore`, whose database no start has migrated yet: `adapt`, `markWithoutPreview`, `listLeftOut`. Where no
  statement works on both schemas, choose it by the Backup's schema version, as `completeVersions` does.
