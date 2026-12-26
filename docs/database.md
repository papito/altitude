# Database: DAOs, transactions and the schema

How services and DAOs reach SQLite and PostgreSQL. Lock order, write timeouts and thread handoffs are in
[concurrency.md](concurrency.md), the search statements in [search.md](search.md).

## Do

- **Make every schema change with a new schema version**: in the original `CREATE` statements of both `all.sql` files,
  and in the steps of the version (**Do**, [migrations.md](migrations.md)). What the change needs besides is in **A new
  table or column**: the tests find only part of it.
- **Put `repository_id = ?` in every hand-written statement on a Library's table**, in both arms of a recursive one and
  in the `SELECT` of one that picks the rows it writes. Without it the statement reaches every Library
  (**Repository scoping**).
- **Wrap DAO access in the public service method itself**, in `withTransaction`, or `asReadOnly` when it only reads,
  even when every caller already has a transaction (**Transaction boundaries**).
- **Make an atomic operation one service method under one wrapper**, never a loop of wrapped calls, each of which
  commits on its own. No test sees such a loop.
- **Never call a method that writes inside `asReadOnly`.** It joins the read, which refuses the write on both engines.
- **Bind a set that can grow with `$inIdSet` and `idSet`**, never an `IN (?, …)` built per element: PostgreSQL's
  driver refuses more than 65,535 parameters, and a folder or the Trash can hold more assets than that.
- **Read an ID that a request names through the scoped `getById`, in the write's transaction**, before storing it as a
  reference, and check a Permission only over rows read so. A foreign ID is then a 404 that names nothing, never a 403.
- **Turn 0 changed rows into a `NotFoundException`.** `BaseService`'s writes by ID do. A service that calls a DAO write
  itself passes the count to `BaseService.requireFound`, or a write to a row that is gone is a silent success.
- **Check in code what the database would refuse.** A constraint failure other than a unique one is a 500.
- **Run a DAO's SQL through `BaseDao`'s helpers or `Db`**, and never put a bound value into a log line or an exception:
  it can be a password hash or an email address.
- **Tell a unique violation by its index** (`BaseDao.violates`), never by searching the message (**Raw statements**).
- **Write and delete stored files outside a transaction**, a read's included: the store refuses it inside one.
  - Write a file before the transaction that stores its row, under a name of its own. However the transaction ends,
    delete the file unless the database has the row by then, as `FaceRecognitionService.discardImages` and
    `AssetService.discardImages` do. Where the write is tried again, that is after the last try.
  - Delete the file of a deleted row in `afterCommit`. Only a purge and the discard of an import delete the files before
    the row.
- **Run every other delete of a stored file through `FileStoreService.deleteOrLog`**, and one of several files or rows
  through `deleteEach` in it. A delete that fails throws, and neither the user's action nor the other files may suffer
  for a file that is left.
- **Put what must not happen unless the change does into `afterCommit`**, such as a log line.

## DAO / Service Layer

One hand-written statement in `dao/jdbc/` serves both engines. What differs is a member of `BaseDao`, which
`PostgresOverrides` and `SqliteOverrides` fill in and its comment explains. Spelled by hand, most of these still run,
but scan a table, or compare wrongly on SQLite:

| For | Use |
|---|---|
| A key of a JSON column, the day of a capture time | `jsonText`, `dayOf`: another spelling than the index's scans the table |
| A JSON text to bind | `jsonFunc` as the placeholder |
| A flag | `nativeBool`: SQLite uses a partial index on a flag only for a number |
| A set of IDs or other strings | `column $inIdSet` with `idSet(ids)`; `Columns.isInSet` in a typed statement |
| A vector | `vectorPlaceholder`, `vectorBind`, `getVectorField` |
| An instant, a wall-clock time, a day | `nativeUtcTimestamp`, `nativeLocalDateTime`, `nativeLocalDate`, and `getDateTimeField` to read: SQLite compares stored text, which orders as the times do in one form only |
| A row lock or a turn | `forUpdate`, `forNoKeyUpdate`, `forKeyShare`, `advisoryLock` |
| Many rows just added, which a statement of the same transaction looks up | `gatherStatistics`: PostgreSQL plans by the statistics from before, and can read all those rows for each lookup |
| Rows from memory, however many | `jsonRows` and its companions, as `ExternalHistoryDao.addFiles` does |
| A new ID for each row of an `INSERT … SELECT` | `newId`: `BaseDao.genId` gives one ID for the whole statement |

- A `Query.IN` of strings binds as one parameter, so `getByIds` and `updateByQuery` take any number of IDs. One of other
  values binds a parameter each: for small sets alone.
- **Never put a `None` in a `Query`.** It renders `= NULL`, which matches no row, so a read finds nothing and an update
  or a delete changes nothing, with no error. In the data of `updateByQuery` it is right, and writes NULL.
- Stream a read that drops most of its rows or folds them into something else (`collectBySqlQuery`,
  `foreachBySqlQuery`). `manyBySqlQuery` holds every row.
- Build a recursive statement over `folder.parent_id` with the parts of `FolderDao.Acyclic`, so that a cycle stored in
  the tree cannot make it run for good.

**Instants in models.** A model holds an instant as a `LocalDateTime` that is its UTC wall clock, on both engines and
whatever the JVM's zone. Convert it with `Util.instantOf`, never through the JVM's zone, and take a stamp to bind from
`Util.utcNow`, which has the precision that PostgreSQL keeps. An import time alone is shown in the server's zone
(`Util.inServerZone`), in which a search by Date Imported cuts its days.

### Raw statements

A failed statement is rethrown without its bound values (`BaseDao.statementFailed`), but PostgreSQL's own message can
still quote one, and an email address may hold any index's name. So never search a message to tell one failure from
another.

- A new `BaseDao.UniqueIndex` also joins the list in `BaseDaoTests`, which checks it against both schemas.
- Never decide by `getErrorCode`: SQLite gives all constraint failures one code. (`StatDao` may, as its one statement
  can break its `CHECK` alone.)
- On SQLite the row count of an update that binds no value also counts the rows its `updated_at` trigger wrote, so an
  update whose count is read binds at least one value.

### Repository scoping

Every DAO is scoped to the context repository by default (`BaseDao.repositoryScoped`), so to its generic reads and
writes another repository's row looks exactly like a missing one. With no repository in the context they throw. A DAO
opts out only where its table has no `repository_id`, but for `RepositoryGrantDao`, which is used with no Library in the
context.

Exactly eight statements reach a Library's table without its Library, and no other may:

- For an account write, in its transaction (**Account management**, `docs/requests-and-access.md`):
  `AssetDao.countOwnedBy`, `reassignOwner` and `rewriteImporterRecords`, `ImportDao.lockDeliveredBy`,
  `ScannedDirectoryDao.pauseOwnedBy` and `reassignOwner`, and `ExternalHistoryDao.addPausedFor`.
- `ScannedDirectoryDao.everywhere`, because overlap checks and Watch folder deletion safeguards reach across
  Libraries. See [Shared by every scanned directory](watch-folders.md#shared-by-every-scanned-directory).

A Server restore writes to every Library too (`ServerRestore.adapt`), as no server runs on the database yet.

### Transaction boundaries

Only services open transactions. A DAO never names the transaction manager, and pipeline flows and controllers neither
open a transaction nor reach a DAO. In a service, a DAO reference in a method that is not `private` sits inside a wrapper
in that same method. `TransactionBoundaryTests` (unit) checks all of this from the sources. It knows the wrappers by name,
so a new one in `TransactionManager` joins its `Wrappers`.

## Connections and transactions

The comment on `TransactionManager` describes the pools and the isolation of each engine. What it means for a service:

- A transaction started inside another on the same thread joins it, and commits or fails with it. A thread started
  inside one is outside it (**Thread handoffs**, `docs/concurrency.md`).
- A read is one snapshot. A write on PostgreSQL is `READ COMMITTED`, so each of its statements sees what others have
  committed by then: read what a write decides by under a lock.
- On SQLite a write holds the one write connection from its start, so a long one holds up every other writer
  (**Write timeouts**, `docs/concurrency.md`).
- A read that PostgreSQL cancels at the `db.postgres.read_statement_timeout` Setting is a `QueryTimeoutException`.
  `BaseController.answering` makes it a 503. A route outside it, or under `answeringJson`, that runs a search or a count
  catches it itself, as `MapController` does. A cancelled write stays an `SQLException`.
- A copy of the whole database runs in `withSnapshot`, on a connection outside the pools with no time limit, which
  `endSnapshots` cuts off for a stop. A Server restore loads one in `withLoading`, which commits at its end. Neither is
  the thread's transaction, so call no DAO in them.

**Vector search wrappers.** A statement that searches a vector column runs under the wrapper that sets its transaction
up: `withFaceVector` for the few Faces nearest one, `withFaceVectorReadOnly` for the same where nothing is stored, which
leaves SQLite's write connection free, and `withVectorSearch(limit)` for the `limit` rows nearest a vector (**Describe
search**, `docs/search.md`; **Merge suggestions**, `docs/faces.md`). SQLite scans only the columns a connection has
registered, so a new vector column joins `TransactionManager.registerVectorColumns`.

**A vector search of a limit.** pgvector stops a scan at 20,000 tuples or `work_mem` of memory, so a search whose filters
drop many rows, such as one in a small Library of a large instance, would silently return fewer rows than its limit while
more exist. `withVectorSearch` lifts both caps: a search that cannot finish is a 503, never a short result.
`withFaceVector` and `withFaceVectorReadOnly` keep them.

## Schema migrations

The two `all.sql` files create the newest schema in an empty database. Write a change there as if it had always been so,
never as an `ALTER` of an earlier definition. (PostgreSQL's few `ALTER TABLE … ADD CONSTRAINT` are keys between tables that
refer to each other.) An existing database gets the change from a new version's steps ([migrations.md](migrations.md)).

`Altitude`'s constructor never migrates, as `App` has done that (**Startup**, [runtime.md](runtime.md)). Its
`MigrationService.ensureSchema` runs `all.sql` in an empty database, and refuses one at another schema version, with an
unfinished Migration, or with tables but no Altitude schema. No start ever empties a database.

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

A reference with no `ON DELETE` refuses the delete, so the code clears or deletes what names the row first. A purge takes
`asset.stack_primary_id` off the assets that still name its asset (`AssetDao.lockPurged`), and a deleted External
folder's Recoverable assets go before its row (`finishRemovals`). `external_folder.folder_id` is checked at the commit,
since an External folder and its top folder refer to each other.

A `CHECK` holds a state that several columns make, such as that of an External asset, a Recoverable asset
(`is_recoverable`, only on an External asset that is recycled, marked for purging and stamped), a deleted External folder
or a backup's run. So a write that changes one of the columns writes the others in the same statement: read the table's
`CHECK`s in `all.sql` first.

What spans two rows no `CHECK` can hold, but code and a test do:

- A Recoverable asset has its `recoverable_asset` row and no other asset has one: every writer writes both in one
  transaction (**What a Recoverable asset is**, `docs/external-recovery.md`).
- A live asset that names a Stack's primary is beside it (**Stacks**, `docs/library-operations.md`). A suite about
  Stacks extends `Stacks`, which checks that after each test.

### A new table or column

Both files change together. A new table needs:

1. `created_at` and `updated_at`. On PostgreSQL `INHERITS (_core)` gives both; a table without `created_at` declares
   `updated_at` itself. No statement of the app writes `updated_at`, but for the two stamps of `asset` below.
2. The trigger `<table>_updated_at` on both engines, as PostgreSQL does not inherit one. An append-only table, such as
   `account_session`, declares `created_at` alone and has `<table>_append_only` instead, which refuses any update of a
   row. A test writes such a row with the time it needs, as it cannot age it.
3. A row class in `dao/sql/tables/`, in the list that `RowColumnTests` renders. Its fields are named as the columns, and
   are an `Option` where the column is nullable, and for `created_at`.
4. For a Library's table, the guards above, each new reference in the test of `RepositoryIsolationTests` that has the
   database refuse it, and a place in `TestContext.SCOPED_TABLES`. For any other table, a DAO with
   `repositoryScoped = false`.
5. On PostgreSQL `COLLATE "C"` on every ID, and on every text column that an index holds or a list orders by, so both
   engines order alike and no locale upgrade reorders an index.
6. An index led by each column that references an account, or an account's delete scans the table while it holds the
   Admins' locks. An index has one name on both engines.

`make check` finds a missing trigger, and `RowColumnTests` (unit) most of 3 to 6 and what one engine lacks. **Nothing finds
a missing guard, an ID without its collation, or a column missing from the list of `asset`'s trigger.**

A backup's JSON copy needs one form of a value from both engines, by the column's type (**The JSON copy**,
[backup.md](backup.md)). So on SQLite declare a flag as `TINYINT` or `BOOLEAN`, and nothing else as either, a time as
`DATETIME`, a day as `DATE`, a vector as `BLOB`, and what is `JSONB` on PostgreSQL as `TEXT`. A type that no column has yet
needs a line in `JsonCopy.FORMS`, or every backup with a JSON copy fails.

What follows from the trigger:

- On SQLite it updates the row a second time, so an update of many wide rows costs about twice the writes. Another
  trigger on the table's updates names its columns, as `search_document`'s `AFTER UPDATE OF body` does, or it runs again
  for the stamp.
- `asset`'s alone names its columns, the same on both engines, as the Date Updated sort shows when the asset itself
  changed. **A new column that a person changes joins that list in both files.** The app's bookkeeping stays out, or a
  change of an account would put all that it imported first in the sort. Two changes stamp the row themselves: a date
  shift (`AssetDao.shiftDates`), as a refresh writes the capture date too, and a change of Custom field values, which are
  in another table (`AssetDao.stampUpdated`).

An insert whose `created_at` is listed or compared binds it, since SQLite's default has whole seconds.

## SQL explain log

With `dev.sql_explain=true` in `application-dev.conf`, each new query shape is explained as it first runs, and the plan
goes to `sql-debug.log` in the project root, which each start empties.

- Most statements that bind no value are missing from it (`ExplainingConnection`).
- PostgreSQL runs each new read one extra time (`EXPLAIN ANALYZE`). A write is explained without being run.
- Statements are logged with their values, so a new column that holds a secret joins `SqlExplainer.SECRET_COLUMN`.
