# Migrations: schema versions and the code that runs them

The code is `service/migration/`, `App.prepareDatabase`, `MigrationApp`, `MigrationFeed` and `MigrationWsActor`.

## Do

A version:

- **Make each schema change twice**: in both `all.sql` files, and in the steps of a new version at the end of
  `Migrations.VERSIONS`. An upgraded database must end with the same tables, columns, constraints, indexes, triggers and
  seeds as a fresh one, such as a new Setting's row. A Server restore also loads its rows into the tables of `all.sql`.
  No test compares the two; `.claude/skills/make-migration/compare-schemas.sh` does, but runs no data step.
- **Never edit, reorder or remove a shipped step, or change its key.** A database never does a step twice, so put a fix
  into a later version. Only a step that fails for some users may be corrected, if its result stays the same; a script
  then joins `CORRECTED` in `scripts/checks/schema.test.mjs`. `make check` compares with `origin/trunk`, so fetch first.
- **On SQLite, write each value as the app stores it**: a flag as 0 or 1, a time as
  `SqliteOverrides.DATETIME_FORMATTER` writes it. SQLite accepts others, but then a Backup with a JSON copy fails.
- **Keep what the code reads from an older database** (**What must stay readable**).
- **The migration page and its feed need no login.** Put no account, Library, table, path or reason for a failure into a
  `StepMessage` or the feed; the log has the reason. Only a step's key is stored, so its message can be reworded.
- **Leave `asset.updated_at` as it was**, as the Date Updated sort uses it. If a step writes a column that the
  `asset_updated_at` trigger names, put the old value back in a statement that sets `updated_at` alone.

A script (`altitude/resources/migrations/<engine>/<version>/<key>.sql`, one for each engine):

- **Write nothing that ends its transaction or cannot run in one.** It commits together with the record that it ran.
- **If `ALTER TABLE` cannot make a change on SQLite**, such as a new constraint, rebuild the table in this order:
  1. Create the new table under another name, with each unique key that other tables refer to, such as
     `UNIQUE (id, repository_id)`. A table with a vector column must not be `WITHOUT ROWID`: sqlite-vector refuses it,
     and then no connection opens.
  2. Copy the rows, naming the columns on both sides, as an upgraded table may have them in another order.
  3. Drop the old table. Do not rename it instead: other tables' references would follow it.
  4. Give the new table the old name.
  5. Create its indexes and triggers again.
- **On SQLite nothing cascades during a script**, as foreign keys are off: delete or change referring rows yourself. A
  broken reference anywhere in the database fails the step, even one from before the script
  (`TransactionManager.withTableRebuilds`).

A data step:

- **Use only what `StepContext` gives**, never a service, a DAO or `App.altitude`: they expect the newest schema.
- **Never commit, roll back or close the connection.** Write SQL that runs on both engines, as the context does not say
  which one it is.
- **Take the items in a fixed order**, such as by ID, that the step's own work does not change: the next batch starts
  after `Batch.position`, maybe in another process. A batch that ends where it began fails the step.
- **Keep a batch to a few seconds.** A stop waits no longer than `ServerShutdown.MIGRATION_GRACE`, and a batch that was
  cut off runs again.
- **Make a batch that touches files safe to repeat.** A crash can come between its files and its commit, and two servers
  can both do it. Delete no file that the database still needs if the batch is undone.
- **Never change or delete an original.**
- **Let a bad item fail the step**, unless the step skips it on purpose: then count it in `Batch.done` and log it.

The code that runs the steps:

- **Name the columns in each statement that runs during a Migration**, never `SELECT *` or a DAO's generic read. Once a
  step adds a column, PostgreSQL fails a cached `SELECT *`, and a generic read names columns that do not exist yet.

## What must stay readable

These statements run on a database of any older schema version. Do not rename, drop or redefine what they use, unless
you change the statement to work on the old schema and the new one. So none can name a column that a later version adds.

- `system`: `SystemMetadataDao.getById`, `setUpgradingTo`, `updateVersion`.
- `migration_step`: every statement of `MigrationStepDao`.
- `account` and `asset`: `MigrationService.adminOf` and `assetCount`.
- A Server restore, on the database it has loaded and no start has migrated: `ServerRestore.adapt`, `markWithoutPreview`
  (with `COMPLETE_ASSETS`) and `NAMES_OF_ORIGINAL`. They use `system`, `import_watch_folder`, `backup`, `asset_edit`,
  `account_session`, `repository` and `asset`.

## How a Migration runs

What a start does is in **Startup**, `docs/runtime.md`; what is answered meanwhile and who may start the Migration, in
**Route Layout**, `docs/requests-and-access.md`; the page, in **Migration page**, `docs/ui/pages.md`.

- **`MigrationService.state` alone judges a database**, by `system.version` and `system.upgrading_to`.
- **`migrate` reads every script before it writes anything.** On SQLite it then copies the database, but not on a
  resume, as the database is half changed by then.
- **It sets `system.upgrading_to` on a resume too**, as an older build may have begun. While it is set, each start
  resumes without an Admin, and an older build refuses the database.
- **No lock keeps two servers on one database apart.** A write of progress or of the version fails if the other server
  made it first, which undoes that transaction. Keep it so.
- **Give the Migration's `TransactionManager` no Settings.** That lifts PostgreSQL's statement time limit, as a script
  can take hours.
- **A stop throws `MigrationStopped`**, which is no failure: catch failures with `NonFatal`, which lets it through.

**The copy before a Migration** (`DatabaseSnapshot`) is no Backup: it holds no stored files, so going back to it does
not undo what a step did to them. Altitude never deletes one. PostgreSQL has none; the Admin confirms a backup on the
page.

## The migration feed

`MigrationWsActor` sends the whole `MigrationStatus` over `/migration/feed`, every time.

- **`MigrationService` knows no actor.** It reports steps through a `StepReporter`; `MigrationApp` tells the actor the
  state of the Migration.
- **Count an item once its batch is saved, and report the total last**: `MigrationFeed` drops a report with no total,
  and a resumed step first counts the items saved before.

What the page has to expect:

- A `failed` Migration with no failed step, if it stopped before, between or after the steps.
- A data step with a null `total` until its items are counted.
- After Try again, the failed step still `failed` until it goes on.
- A step's `key` names it only together with its `version`, which is null for the copy of the database.
- After a restart, no times for the copy.
- A resumed step's times include the time it did not run, so measure its speed from `resumed_at` and `resumed_from`.

## Trying a Migration

- `make migration-demo` shows the page and a whole Migration on a throwaway database.
- `TestMigrations` has the two versions after the app's, with scripts in
  `altitude/test/resources/schema-scripts/two-ahead/`. Its `beforeSave` can slow, hold or fail a batch. A new schema
  version takes one of their numbers, so renumber them, `one-ahead/` and the version numbers written into the tests.
- `schema-scripts/version-1/` has the frozen `all.sql` files of version 1, which `MigrationTests` upgrades with the
  app's own versions. Never change them.
- `LaterApp` runs the whole server with the test versions. A test starts it in a JVM of its own, as `App` starts only
  once in a process.
