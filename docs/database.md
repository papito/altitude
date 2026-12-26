# Database: DAOs, transactions and the schema

How services and DAOs reach SQLite and PostgreSQL. Read it before changing a DAO, a service method that reads or writes,
hand-written SQL or either `all.sql`. Lock order, write timeouts and thread handoffs are in
[concurrency.md](concurrency.md), the search statements in [search.md](search.md).

## Do

- **Never add a migration or raise the schema version.** A schema change edits the original `CREATE` statements in both
  `altitude/resources/migrations/postgres/all.sql` and `sqlite/all.sql`. The registry of versions (`Migrations.VERSIONS`)
  stays empty, which keeps `Altitude.schemaVersion` at 1, and a database is recreated from scratch (**Schema
  migrations**).
- **Put `repository_id = ?` in every hand-written statement on a Library's table**, in both arms of a recursive one and
  in the `SELECT` of one that picks the rows it writes. Without it the statement reaches every Library
  (**Repository scoping**).
- **Open transactions in services alone.** Every public service method that reaches a DAO wraps it itself, in
  `withTransaction`, or `asReadOnly` when it only reads, even when every caller already has one: joining costs one
  check.
- **Make an atomic operation one service method under one wrapper**, never a loop of wrapped calls, each of which
  commits on its own. No test sees such a loop.
- **Never call a method that writes inside `asReadOnly`.** It joins the read, which refuses the write on both engines.
- **Bind a set that can grow with `$inIdSet` and `idSet`**, never an `IN (?, …)` built per element: PostgreSQL's
  driver refuses more than 65,535 parameters, and a folder or the Trash can hold more assets than that.
- **Give a new table `updated_at` and its trigger on both engines**, or the trigger that refuses an update where its
  rows are never written again, and add a new column of `asset` that a person changes to the list its trigger names.
  No test notices a missing trigger. **A new table or column** has the rest of what it needs.
- **Read an ID that a request names through the scoped `getById`, in the write's transaction**, before storing it as a
  reference, and check a Permission only over rows read so. A foreign ID is then a 404 that names nothing, never a 403.
- **Turn 0 changed rows into a `NotFoundException`.** `BaseService`'s writes by ID do. A service that calls a DAO write
  itself passes the count to `BaseService.requireFound`, so a write to a row that is gone is no silent success.
- **Check in code what the database would refuse.** A constraint failure other than a unique one is a 500.
- **In a DAO, run SQL through `BaseDao`'s helpers or `Db`**, and never put a bound value into a log line or an
  exception: it can be a password hash or an email address.
- **Tell a unique violation by its index** (`BaseDao.violates`), never by searching the message (**Raw statements**).
- **Write and delete stored files outside a transaction**, a read's included: the store refuses it inside one
  (`FileStoreService`). Write a file before the transaction that stores its row, under a name of its own. However the
  transaction ends, delete the file unless the database has the row by then, as `FaceRecognitionService.discardImages`
  and `AssetService.discardImages` do. Where the write is tried again, that is after the last try. Delete the file of a
  deleted row in `afterCommit`. Only a purge and the discard of an import delete the files before the row.
- **Run every other delete of a stored file through `FileStoreService.deleteOrLog`**, and one of several files or rows
  through `deleteEach` in it. A delete that fails throws, and neither the user's action nor the other files may suffer
  for a file that is left.
- **Put what must not happen unless the change does into `afterCommit`**, such as a log line. It runs once the outermost
  transaction has committed, with none open.
- **Take locks in the one order** of **Lock order** (`docs/concurrency.md`), and write each row once.

## DAO / Service Layer

Controllers call services and services call DAOs; no layer is skipped. `PostgresOverrides` and `SqliteOverrides` fill in
the members of `BaseDao` that differ by engine, so one hand-written statement in `dao/jdbc/` serves both:

| For | Use | Why not by hand |
|---|---|---|
| A key of a JSON column, the day of a capture time | `jsonText(column, key)`, `dayOf(column)` | Spelled as their indexes are; another spelling scans the table |
| A JSON text to bind | `jsonFunc` as the placeholder | PostgreSQL needs the cast |
| A flag | `nativeBool` | SQLite uses a partial index on a flag only for a number |
| A set of IDs or other strings | `column $inIdSet` with `idSet(ids)`; `Columns.isInSet` in a typed statement | One parameter whatever the size, and the column's index is used |
| A vector | `vectorPlaceholder`, `vectorBind`, `getVectorField` | A pgvector literal or a BLOB |
| An instant, a wall-clock time, a day | `nativeUtcTimestamp`, `nativeLocalDateTime`, `nativeLocalDate`; `getDateTimeField` to read | SQLite compares stored text, which orders as the times do in one form only |
| A row lock or a turn | `forUpdate`, `forNoKeyUpdate`, `forKeyShare`, `advisoryLock(key)` | Empty on SQLite, whose one write connection serializes the writers |
| Rows from memory in one statement, however many | `FROM ${jsonRows(alias, columns, json)}`, each column read as `jsonRowColumn(alias, column)`, or an instant as `jsonRowInstant`, with `jsonRowsBind(rows)` (`ExternalHistoryDao.addFiles`) | One parameter, a JSON array of an object for each row, where a multi-row `VALUES` binds one for each value |
| A new ID for each row that an `INSERT … SELECT` writes | `newId` | `BaseDao.genId` gives one ID for the statement |

- The generic path takes sets too: a `Query.IN` of strings binds as one parameter, so `getByIds` and `updateByQuery`
  take any number of IDs. A `Query.IN` of other values binds one parameter each, for small sets alone.
- **Never put a `None` in a `Query`.** It renders `= NULL`, which matches no row, so a read finds nothing and an update
  or a delete changes nothing, with no error. The same `None` is right in the data of `updateByQuery`, where it writes
  NULL.
- `BaseDao.query` answers every match in no order. A list shown a page at a time is read by the search (`SearchQuery`,
  `SearchDao`).
- A read that drops most of its rows, or folds them into something else, streams: `collectBySqlQuery` or
  `foreachBySqlQuery`. `manyBySqlQuery` holds every row.
- A recursive statement over `folder.parent_id` is built with the parts of `FolderDao.Acyclic`, so a cycle stored in the
  tree ends it rather than run for good.

**Instants in models.** A model holds an instant as a `LocalDateTime` that is its UTC wall clock, on both engines and
whatever the JVM's zone. It goes through `Util.instantOf` before it goes to the browser: a conversion through the JVM's
zone would shift a time in a repeated autumn hour. A stamp a DAO binds is `Util.utcNow`, cut to the microsecond that
PostgreSQL keeps. An import time alone is shown in the server's zone (`Util.inServerZone`), in which a search by Date
Imported cuts its days.

### Raw statements

A failed statement is rethrown with the driver's message, its SQLState and the statement, and without the bound values
(`BaseDao.statementFailed`). PostgreSQL's own message can still quote one: a unique violation's key, the whole row that
a NOT NULL or a CHECK refused, a value of the wrong type. So never search a message to tell one failure from another:
an email address may hold any index's name.

- `BaseDao.violates(e, index)` says whether a failure broke that index, a `BaseDao.UniqueIndex` defined beside the DAO
  of its table (`UserDao.EMAIL_KEY_INDEX`). A new one joins the list in `BaseDaoTests`, which checks its name and its
  columns, in order, against both schemas.
- `BaseDao.newDuplicateExceptionOrRethrow` makes any unique violation a `DuplicateException` and leaves every other
  failure as it is. SQLite gives all constraint failures one error code, so never decide by `getErrorCode`
  (`StatDao` may, as its one statement can break its `CHECK` alone).
- On SQLite the row count of an update that binds no value also counts the rows its `updated_at` trigger wrote, so an
  update whose count is read binds at least one value.

### Repository scoping

Every DAO is scoped to the context repository by default (`BaseDao.repositoryScoped`), so to its generic reads and
writes another repository's row looks exactly like a missing one. With no repository in the context they throw. Ten opt
out: `RepositoryDao`, `UserDao`, `AccountSessionDao`, `SettingDao`, `SystemMetadataDao`, `MigrationStepDao`, `BackupDao`
and `SqlDebugDao`, whose tables have no `repository_id`, and `RepositoryGrantDao` and `AuditEventDao`, which are used
with no Library in the context.

Exactly eight statements reach a Library's table without its Library, and no other may:

- `AssetDao.countOwnedBy`, `reassignOwner` and `rewriteImporterRecords`, `ImportDao.lockDeliveredBy`,
  `ScannedDirectoryDao.pauseOwnedBy` and `reassignOwner`, and `ExternalHistoryDao.addPausedFor`, which records each
  External folder that the pause takes, for an account write, in its transaction (**Account management**,
  `docs/requests-and-access.md`).
- `ScannedDirectoryDao.everywhere`, because overlap checks and Watch folder deletion safeguards reach across
  Libraries. See [Shared by every scanned directory](watch-folders.md#shared-by-every-scanned-directory).

A Server restore writes to every Library too (`ServerRestore.adapt`), as no server runs on the database yet.

`RouteTableTests` discovers ID fields from the controllers' sources. Follow [Permissions on
routes](requests-and-access.md#permissions-on-routes) when adding a route. When adding helpers under `routes/`:

- Give a member of an object under `routes/` a name of its own (`AccountForm.submittedIn`), not a common method's:
  members are followed by name, and every `ujson.read` would reach one called `read`.
- Spell the field names out in such an object (`SearchRequestParser.searchParameters`) rather than alias them, since
  aliases of one name in two objects resolve to one of them.

### Transaction boundaries

A DAO never names the transaction manager, and pipeline flows and controllers neither open a transaction nor reach a
DAO. `TransactionBoundaryTests` (unit) enforces this from the sources, which the build names to it in
`ALTITUDE_SOURCE_DIR`. A DAO reference in a service method that is not `private` must sit inside a wrapper in that same
method. The test knows the wrappers by name, so a new one in `TransactionManager` joins its `Wrappers`.

## Connections and transactions

The comment on `TransactionManager` describes the pools and the isolation of each engine. What it means for a service:

- A transaction started inside another on the same thread joins it, and commits or fails with it. A thread started
  inside one is outside it (**Thread handoffs**, `docs/concurrency.md`).
- A read is one snapshot. A write on PostgreSQL is `READ COMMITTED`, so each of its statements sees what others have
  committed by then: a decision it writes by is read under a lock.
- On SQLite a write holds the one write connection from its start, so a long one holds up every other writer
  (**Write timeouts**, `docs/concurrency.md`). Nothing that writes the file may run on a read connection, a
  `PRAGMA optimize` included.
- A read that PostgreSQL cancels at the `db.postgres.read_statement_timeout` Setting is a `QueryTimeoutException`, which
  a route answers with a 503 that says so. `BaseController.answering` does that. A route outside it, or under
  `answeringJson`, that runs a search or a count catches it itself, as `MapController` does. A cancelled write stays an
  `SQLException`.
- A copy of the whole database runs in `withSnapshot`, on a connection outside the pools with no time limit, and
  `endSnapshots` cuts it off for a stop. It is no transaction of the thread, so no DAO is called in it. A Server restore
  loads one in `withLoading`, which is alike but writes, and commits at its end.
- A Migration's script runs in `withTableRebuilds`, with SQLite's foreign keys off (**Do**, [migrations.md](migrations.md)).

**Vector search wrappers.** A statement that searches a vector column runs under the wrapper that sets its transaction
up: `withFaceVector` for the few Faces nearest one, `withFaceVectorReadOnly` for the same where nothing is stored, which
leaves SQLite's write connection free, and `withVectorSearch(limit)` for the `limit` rows nearest a vector (**Describe
search**, `docs/search.md`; **Merge suggestions**, `docs/faces.md`). SQLite scans only the columns a connection has
registered, so a new vector column joins `TransactionManager.registerVectorColumns`.

**A vector search of a limit.** pgvector stops an iterative scan at 20,000 tuples or `work_mem` of memory and returns
only what it has visited. A search whose filters drop many rows, such as one in a small Library of a large instance,
would return fewer rows than its limit while more exist. `withVectorSearch` lifts the first cap and raises the second
out of reach, so a search ends at its limit, at the end of the index or at the read time limit: one that cannot finish
is a 503, never a short result. `withFaceVector` and `withFaceVectorReadOnly` keep the caps.

## Schema migrations

Until the schema freezes, a changed schema is written as if it had always been so, in both `all.sql` files, and never as
an `ALTER` of an earlier definition. PostgreSQL's few `ALTER TABLE … ADD CONSTRAINT` are keys between tables that refer
to each other, added once both exist. A database made before the change has to be recreated. `make clear-db` does so for
the dev database and deletes the stored files with it, and `TestDatabase.reset` for a test. What has to come before
anyone has real data is in [READINESS.md](READINESS.md).

What brings an older database to a later schema version, and the rules for a version after the freeze, are in
[migrations.md](migrations.md).

`Altitude`'s constructor never migrates: `App` has already done that (**Startup**, [runtime.md](runtime.md)). Once the DAOs
are built and before the Settings load, it calls `MigrationService.ensureSchema`:

- An empty database gets the whole of `all.sql` in one transaction with its version stamp.
- A database at another schema version, or with an unfinished Migration, is refused.
- A database that holds tables but no Altitude schema is refused too (`requireEmpty`). No start ever empties a database.

### Schema guards

The database refuses a reference across repositories. Each scoped table has `repository_id NOT NULL`, each referenced
table `UNIQUE (id, repository_id)`, and each reference is a foreign key over `(repository_id, <ref>_id)`. A NULL
reference is not checked: an asset in no folder has a NULL `folder_id`, which `AssetDao` maps to and from the model's
`""`.

Four references are single-column keys, because they are `ON DELETE SET NULL` and a composite key's would clear
`repository_id` too. Each has an index for its delete action, and the code checks its repository instead:

- `person.cover_face_id`: `PersonService.setFaceAsCover`. A path that deletes a cover Face picks another cover, before
  the delete or in its transaction.
- `import_file.asset_id`, `import.watch_folder_id` and `import.external_folder_id`: `ImportService.settle`, `open` and
  `openExternal`.

`asset.stack_primary_id` refers to another row of its own table and has no delete action: a purge takes the pointer off
the assets that still name its asset before it deletes the row (`AssetDao.lockPurged`).

`external_folder.folder_id` is checked at the commit (`DEFERRABLE INITIALLY DEFERRED`), since an External folder and its
top folder refer to each other. `recoverable_asset.external_folder_id` has no delete action: a deleted External folder's
Recoverable assets go before its row (`finishRemovals`).

A `CHECK` holds a state that several columns make, so that no write leaves half of it, and a write that changes one of
them writes the others in the same statement:

- `asset`: an External asset is in no Triage or Sequence, and in the Trash only marked for purging; a Recoverable asset
  (`is_recoverable`) is an External asset that is recycled, marked for purging and stamped (`recycled_at`).
- `external_folder`: `removed_at` is there exactly while `is_removed`, and `is_purged` only with it, so a Restore clears
  them in its one write and cannot bring back one that was purged now.
- `recoverable_membership` names an album or a Location, never both.
- `backup`: the destination, its marker's ID and the time of the save are there together or not at all; a schedule that
  is on has them and is not `is_restored`; a run that ended has an outcome, with an error exactly when it failed and a
  count of missing originals exactly when it succeeded.
- `system`: a Migration under way (`upgrading_to`) leads to a version later than `version`, so the stamp of that version
  clears it.
- `migration_step`: only a data step has a `total`, only a step with a `total` can have a `position`, and a step with items
  done always has one.

What no `CHECK` can hold, as it spans two rows, code and a test do:

- A Recoverable asset has its `recoverable_asset` row and no other asset has one: every writer writes both in one
  transaction, and the External folder suites check both ways (**What a Recoverable asset is**,
  `docs/external-recovery.md`).
- A live asset that names a Stack's primary is beside it (**Stacks**, `docs/library-operations.md`). A suite about
  Stacks extends `Stacks`, which checks that after each test.

### A new table or column

Both files change together. A new table needs:

1. `created_at` and `updated_at`. On PostgreSQL `INHERITS (_core)` gives both; a table without `created_at` declares
   `updated_at` itself. No statement of the app writes `updated_at`.
2. The trigger `<table>_updated_at`, right after the `CREATE TABLE`, on both engines: PostgreSQL does not inherit one.
   An append-only table, whose rows are written once and never again (the External folder history's,
   `account_session`), declares `created_at` alone and has `<table>_append_only` instead, which refuses any update of a
   row (`refuse_update()` on PostgreSQL). A test writes such a row as of the time it needs, as it cannot age it.
3. A row class in `dao/sql/tables/`, in the list that `RowColumnTests` renders. Its fields are named as the columns, and
   are an `Option` where the column is nullable, and for `created_at`.
4. For a Library's table, the guards above, each new reference in the test of `RepositoryIsolationTests` that has the
   database refuse it, and a place in `TestContext.SCOPED_TABLES`, by which the tests compare repositories. For any
   other table, a DAO with `repositoryScoped = false`.
5. On PostgreSQL `COLLATE "C"` on every ID, and on every text column that an index holds or a list orders by, so both
   engines order alike and no locale upgrade reorders an index.
6. An index led by each column that references an account, or an account's delete scans the table while it holds the
   Admins' locks. An index has one name on both engines.

`RowColumnTests` (unit) fails on a table, column, index or NOT NULL that one engine lacks, but for the few listed there
with why. Of the list above it checks most of 3 to 6, but no guard and no ID's collation.

Backups take in a new table or column with no change to their code. In the JSON copy, the type of a column decides the form
of its values, and both engines have to give the same one (**The JSON copy**, [backup.md](backup.md)). So on SQLite, declare
a flag as `TINYINT` or `BOOLEAN`, and nothing else as either, a time as `DATETIME`, a vector as `BLOB`, and what is `JSONB`
on PostgreSQL as `TEXT`. A type that no column has yet needs a line in `JsonCopy.FORMS`, or every backup with a JSON copy
fails.

What follows from the trigger:

- On SQLite it updates the row a second time, so an update of many wide rows costs about twice the writes. Another
  trigger on the table's updates names its columns, as `search_document`'s `AFTER UPDATE OF body` does, or it runs again
  for the stamp.
- `asset`'s alone names its columns, the same on both engines, as the Date Updated sort shows when the asset itself
  changed. A new column that holds a change a person makes to an asset joins that list in both files. The capture date is
  not on the list, because a refresh writes it too, so a date shift stamps the row itself (`AssetDao.shiftDates`). The
  app's bookkeeping stays out: a change of an account rewrites the importer record of all it imported, and would put all of
  that first in the sort.

An insert whose `created_at` is listed or compared binds it, since SQLite's default has whole seconds.

## SQL explain log

With `dev.sql_explain=true` in `application-dev.conf`, each new query shape is explained as it first runs, and the plan
goes to the table `dev_sql_debug`, along with where the statement came from. An Admin can read it on the SQL Debug page,
in the nav's Dev menu.

- `SqlDebugService.start`, which only a dev start calls, drops the table and, with the log on, creates it again. The table
  is therefore in neither `all.sql`, and changing its columns needs no Migration. Backups leave it out
  (`MigrationService.IS_OURS`), except SQLite's copy of the whole file.
- The thread that runs a query only explains it. Another thread saves the entry in its own transaction: the query's may
  be read-only or roll back, and on SQLite may hold the only write connection. Entries logged before the table exists
  wait in memory.
- Statements on the table itself are not explained, nor are those of a request for the SQL Debug page
  (`RequestContext.isForSqlDebug`), which would otherwise top the list at every load.
- The table records only a query's first run. The time of its last run is kept in memory (`SqlExplainer.lastRuns`), which
  saves a write on every repeat. Both start anew with the server.
- The page lists the 150 queries that ran last, and can narrow the log by type and by time.
- Clear on the page empties the table and forgets the queries seen, so the next run of each is explained and saved anew.
- Most statements that bind no value are missing from the log: `BaseDao`'s raw helpers and ScalaSql's updates send them
  as plain statements, which are never explained.
- PostgreSQL runs each new read one extra time (`EXPLAIN ANALYZE`). A write is explained without being run.
- Statements are logged with their values. A column that holds a secret joins `SqlExplainer.SECRET_COLUMN`, as
  `password_hash` and `signing_key` do, which masks the text values of every statement that names it.
