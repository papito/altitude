# Migrations: schema versions and the code that runs them

How the database and the stored files of an older Altitude become what this build needs. The code is
`service/migration/`, `App.prepareDatabase` and `MigrationApp`.

## Do

A version:

- **Make each schema change twice**: in both `all.sql` files, and in the steps of a new version at the end of
  `Migrations.VERSIONS`. A fresh database gets its schema from `all.sql` alone, so an upgraded one must end with the same
  tables, columns, constraints, indexes, triggers and seeds, such as the row of a new Setting. A Server restore also loads
  the rows of an upgraded database into the tables of `all.sql`. No test compares the two.
- **Never edit, reorder or remove a step that has shipped, or change its key.** A database that has done the step never
  does it again, so the change would reach only some databases. A fix goes into a later version. `make check` compares the
  branch with `origin/trunk`, so fetch first. The one exception is a step that fails for some users: it may be corrected
  if its result stays the same, and joins `CORRECTED` in `scripts/checks/schema.test.mjs`.
- **Never change or delete an original.**
- **On SQLite, write each value in the form that the app stores**: a flag as 0 or 1, a time as
  `SqliteOverrides.DATETIME_FORMATTER` writes it. SQLite accepts others, but then a backup with a JSON copy fails.
- **Keep what the code reads from an older database** (**What must stay readable**).
- **Write a `StepMessage` that anyone may read**, as the migration page and its feed need no login: no table, path or
  Library. Only the step's key is stored, so a message can be reworded later.
- **Leave `asset.updated_at` as it was**: it decides the Date Updated sort. If a step writes a column that the table's
  trigger names, put the old value back in a statement that sets `updated_at` alone, which does not set the trigger off.

A script, one for each engine (`altitude/resources/migrations/<engine>/<version>/<key>.sql`):

- **Write nothing that ends its transaction or cannot run in one.** It shares the transaction with the record that it ran,
  so one that is cut off leaves nothing behind.
- **Rebuild a SQLite table in this order** if `ALTER TABLE` cannot make the change, such as a new constraint:
  1. Create the new table under another name. Keep each unique key that other tables refer to, such as
     `UNIQUE (id, repository_id)`. Never make a table with a vector column `WITHOUT ROWID`: sqlite-vector refuses it,
     and no connection opens after that.
  2. Copy the rows, naming the columns on both sides. A column that an earlier version added may be at another place in
     the old table.
  3. Drop the old table. If it were renamed instead, the references of other tables would follow it.
  4. Give the new table the old one's name.
  5. Create its indexes and triggers again. The old ones went with the old table, and their names were taken until
     then.
- **Leave every reference whole, in every table.** SQLite's foreign keys are off during a script, so the drop sets off
  no cascade. The whole database is checked before the commit instead (`TransactionManager.withTableRebuilds`), and a
  reference that was broken before the script fails the step too.

A data step:

- **Use only what `StepContext` gives**, never a service, a DAO or `App.altitude`. They are written for the newest
  schema, and the step runs on the schema that the steps before it left.
- **Never commit, roll back or close the connection**, and write SQL that runs on both engines: the context does not
  say which one it is.
- **Take the items in an order that never changes**, such as by ID, and that the step's own work does not change. The next
  batch goes on after `Batch.position`, maybe in another process. A batch that ends where it began fails the step.
- **End the step by `nextBatch` answering `None`.** `count` is asked once and decides only the progress shown.
- **Keep a batch to a few seconds.** A stop waits for it no longer than `ServerShutdown.MIGRATION_GRACE`, and the next
  start repeats a batch that was cut off.
- **Make a batch that touches files safe to repeat.** A crash can come between its files and its commit, and two
  servers on one database can both do the same batch. Delete no file that the database still needs if the batch is
  undone.
- **Let a bad item fail the step**, unless the step skips it on purpose. Count a skipped item in `Batch.done` and
  log it.

The code that runs the steps:

- **Name the columns in each statement that runs during a Migration**, never `SELECT *` or a DAO's generic read. Once a
  step adds a column, PostgreSQL fails a cached `SELECT *`, and a generic read names every column of the newest schema.

## What must stay readable

These statements run on a database of any older schema version. A later version keeps the names and the meaning of what
they use, or changes the statement so that it works on the old schema and the new one. So a statement cannot name a column
that a later version adds.

| Statement | What it uses |
|---|---|
| `SystemMetadataDao.getById` (for `MigrationService.state`), `setUpgradingTo`, `updateVersion` | `system`: `id`, `version`, `is_initialized`, `upgrading_to` |
| `MigrationStepDao`: `getAll` (for `statusOf`), `deleteUpTo`, `begin`, `saveBatch`, `end` | `migration_step`: `version`, `key`, `position`, `done`, `total`, `started_at`, `ended_at` |
| `MigrationService.adminOf` | `account`: `id`, `username_key`, `email_key`, `password_hash`, `account_type`, `is_active` |
| `MigrationService.assetCount` | `asset`: the number of its rows |
| `ServerRestore.adapt` | `system`: `version`, `server_id`<br>`import_watch_folder`: `is_paused`, `status_reason`<br>`backup`: `schedule_kind`, `is_restored`, `last_started_at`, `last_ended_at`, `last_outcome`, `last_error`, `last_missing_files`<br>`asset_edit`: `rendered_version`<br>`account_session`: the table, which it empties<br>`repository`: `name`, `file_store_type` |
| `ServerRestore.markWithoutPreview` | `asset`: `id`, `repository_id`, `is_pipeline_processed`, `is_purged`, `needs_preview` |
| `ServerRestore.NAMES_OF_ORIGINAL` | `asset`: `id`, `repository_id`, `filename`, `is_pipeline_processed`, `is_purged`<br>`repository`: `id`, `name` |

A Server restore runs the last three on the database it has just loaded, which no start has migrated yet
(**The Server restore**, [backup.md](backup.md)).

## How a Migration runs

`MigrationService.state` alone judges a database, by `system.version` and `system.upgrading_to`. What a start does with
each kind, and how one HTTP server goes from `MigrationApp` to the app, is in **Startup** ([runtime.md](runtime.md)); what
is answered meanwhile, and who may start the Migration, in **Route Layout**
([requests-and-access.md](requests-and-access.md)); the page in **Migration page** ([ui/pages.md](ui/pages.md)).

`MigrationService.migrate` keeps this order:

1. It finds every version up to this build's and reads every script, before anything is written.
2. On SQLite it copies the database, unless it resumes a Migration, as the database is half changed by then.
3. It sets `system.upgrading_to` to this build's version, also on a resume, as an older build may have begun the
   Migration. Until the stamp of that version clears it, each start resumes the Migration without an Admin, and an
   older build refuses the database.
4. It does the steps that have not ended. A script commits together with its row in `migration_step`, so one that was
   cut off runs again from its start. Each batch of a data step commits with its position and count, so the step goes on
   after the last batch saved, also when an Admin tries again after a failure.
5. It stamps `system.version` after the last step of each version.

- **No lock keeps two servers on one database apart.** The first to begin a step, save a batch, end a step or stamp a
  version wins. The other one's transaction fails, which undoes its work in the database, and its page shows a failure.
- **No statement has a time limit on PostgreSQL**, as a script can take hours: the Migration's `TransactionManager` has no
  Settings, which lifts it.
- **A stop** ends `migrate` with `MigrationStopped`. It is no failure, so catch failures with `NonFatal`, which lets it
  through.

**The copy before a Migration** (`DatabaseSnapshot`) is no Backup: it holds no stored files, so going back to it does not
undo what a step did to them. If it cannot be made, nothing is changed. Altitude never deletes one. PostgreSQL has none:
the Admin confirms a backup on the page instead.

## The migration feed

`MigrationWsActor` sends the migration page the whole `MigrationStatus` over `/migration/feed`, every time. How a step
reports its counts is in **A Migration step** ([progress.md](progress.md)).

- **`MigrationService` knows no actor.** It runs each step through a `StepReporter` (`MigrationFeed`, or
  `StepReporter.none` for a Migration without a page), while `MigrationApp` tells the actor the state of the Migration.
- **Count an item once its batch is saved, and report the total last**: `MigrationFeed` passes on no report without a
  total, and a resumed step starts by counting the items saved before.
- **Put only what anyone may see into the feed**: no account, Library or path, and no reason for a failure. The log has
  the reason.

What the page has to expect:

- The Migration can be `failed` with no failed step, if it stopped before, between or after the steps.
- The `total` of a data step is null until its items are counted.
- After Try again, the failed step still says `failed` until it goes on.
- A key names a step only together with its `version`, which is null for the copy of the database.
- After a restart, the copy has no times.
- The times of a resumed step include the time that it did not run, so measure its speed from `resumed_at` and
  `resumed_from`.

## Trying a Migration

- **`make migration-demo`** shows the page and a whole Migration on a throwaway database.
- **`TestMigrations`** has the two versions after the app's, with their scripts in
  `altitude/test/resources/schema-scripts/two-ahead/`. Its `beforeSave` can slow a batch down, hold it or make it fail.
  Each new schema version takes one of their numbers, so renumber them, and `one-ahead/`, when you add it.
- **`schema-scripts/version-1/`** has the frozen `all.sql` files of version 1, from which `MigrationTests` upgrades a
  database with the app's own versions. Never change these files.
- **`LaterApp`** runs the whole server with those versions. A test starts it in a JVM of its own, as `App` starts only
  once in a process.
