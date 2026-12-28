# Database: DAOs, transactions and the schema

Lock order, write timeouts and thread handoffs are in [concurrency.md](concurrency.md), search statements in
[search.md](search.md).

## Do

- **Make every schema change with a new schema version** (**Do**, `docs/migrations.md`), and write it into the original
  `CREATE` statements of both `all.sql` files. `ALTER` serves only a PostgreSQL key to a table that the file creates
  later. A table or column needs more (**A new table or column**).
- **Put `repository_id = ?` in every hand-written statement on a Library's table**, in both arms of a recursive one and
  in the `SELECT` that picks the rows of a write (**Repository scoping**).
- **Wrap DAO access in the public service method itself**, in `withTransaction`, or `asReadOnly` when it only reads,
  even when every caller already has a transaction.
- **Make an atomic operation one service method under one wrapper**, never a loop of wrapped calls: each commits on its
  own, and no test sees it.
- **Bind a set that can grow as one parameter** (`column $inIdSet` with `idSet(ids)`, or `Columns.isInSet` in a typed
  statement), never as `IN (?, …)`: PostgreSQL takes at most 65,535 parameters, and a folder or the Trash can hold more
  assets. `getByIds` and a `Query.IN` of strings already do; a `Query.IN` of other values binds one each.
- **Read an ID that a request names through the scoped `getById`, in the write's transaction**, before you store it as a
  reference (**Do**, `docs/requests-and-access.md`).
- **Turn 0 changed rows into a `NotFoundException`.** `BaseService`'s writes by ID do. A service that calls a DAO write
  itself passes the count to `BaseService.requireFound`, or a write to a row that is gone succeeds silently.
- **Check in code what the database would refuse.** A constraint failure other than a unique one is a 500.
- **Run a DAO's SQL through `BaseDao`'s helpers or `Db`**, and never put a bound value into a log line or an exception:
  it can be a password hash or an email address.
- **Tell a unique violation by its index** (`BaseDao.violates`), never by its message: PostgreSQL's can quote a value,
  and an email address may hold an index's name. A new `BaseDao.UniqueIndex` joins the list in `BaseDaoTests`.
- **Write and delete stored files outside any transaction**, a read-only one too: the store refuses it inside one.
  - Write a file under a name of its own before the transaction that stores its row. However that ends, delete the file
    unless the database has the row, as `AssetService.discardImages` and `FaceRecognitionService.discardImages` do. A
    retried transaction does so after its last try.
  - Delete the file of a deleted row in `afterCommit`. Only a purge and the discard of an import delete files first.
  - Run every other delete through `FileStoreService.deleteOrLog`, and several through `deleteEach` inside it: a failed
    delete throws, and must not stop the user's action or the other deletes.
- **Do what must happen only on a commit in `afterCommit`**, such as a log line.

## DAO / Service Layer

Write one statement in `dao/jdbc/` for both engines, and take what differs from a member of `BaseDao`
(`PostgresOverrides`, `SqliteOverrides`). Spelled by hand, most of these still run, but scan a table or compare wrongly
on SQLite:

| For | Use |
|---|---|
| A key of a JSON column, the day of a capture time | `jsonText`, `dayOf`: the index matches only this spelling |
| A JSON text to bind | `jsonFunc` as the placeholder |
| A flag to bind | `nativeBool` |
| A vector | `vectorPlaceholder`, `vectorBind`, `getVectorField` |
| An instant, a wall-clock time, a day | `nativeUtcTimestamp`, `nativeLocalDateTime`, `nativeLocalDate`, and `getDateTimeField` to read |
| Many rows just added, which the same transaction looks up | `gatherStatistics`, or PostgreSQL plans by the old statistics |
| Rows from memory, however many | `jsonRows` and its companions, as in `ExternalHistoryDao.addFiles` |
| A new ID for each row of an `INSERT … SELECT` | `newId` (`BaseDao.genId` gives one for the whole statement) |

- **Never put a `None` in a `Query`.** It renders `= NULL`, so a read, update or delete matches nothing, with no error.
  In the data of `updateByQuery` it writes NULL, as intended.
- `manyBySqlQuery` holds every row. Stream a read that drops or folds most of them (`collectBySqlQuery`,
  `foreachBySqlQuery`).
- Build a recursive statement over `folder.parent_id` with the parts of `FolderDao.Acyclic`, so that a stored cycle
  cannot make it run for good.
- On SQLite the row count of an update that binds no value includes the rows its `updated_at` trigger wrote. Bind at
  least one value where the count is read.
- An insert whose `created_at` is listed or compared binds it: SQLite's default has whole seconds.
- A model holds an instant as its UTC wall clock in a `LocalDateTime`. Convert it with `Util.instantOf`, never through
  the JVM's zone, and take a stamp to bind from `Util.utcNow`, which has PostgreSQL's precision.

### Repository scoping

A DAO's generic reads and writes are scoped to the context repository (`BaseDao.repositoryScoped`): another Library's
row looks missing, and with no repository in the context they throw. A DAO opts out only where its table has no
`repository_id`, or, as `RepositoryGrantDao`, it is used with no Library in the context.

Only these DAO statements may reach a Library's table without its `repository_id`:

- Account writes, in their transaction (**Account management**, `docs/requests-and-access.md`): `AssetDao.countOwnedBy`,
  `reassignOwner` and `rewriteImporterRecords`, `ImportDao.lockDeliveredBy`, `ScannedDirectoryDao.pauseOwnedBy` and
  `reassignOwner`, and `ExternalHistoryDao.addPausedFor`.
- `ScannedDirectoryDao.everywhere`, for the overlap checks and deletion safeguards that span Libraries
  ([Shared by every scanned directory](watch-folders.md#shared-by-every-scanned-directory)).

### Transaction boundaries

Only services open transactions. DAOs never name the transaction manager, and pipeline flows and controllers neither
open a transaction nor reach a DAO (`TransactionBoundaryTests`). A new wrapper of `TransactionManager` joins that test's
`Wrappers`.

## Connections and transactions

- A transaction started inside another on the same thread joins it, and commits or fails with it. So a write called
  inside `asReadOnly` is refused. A thread started inside one is outside it (**Thread handoffs**,
  `docs/concurrency.md`).
- A read is one snapshot. A write on PostgreSQL is `READ COMMITTED`: read what it decides by under a lock.
- SQLite has one write connection, which a write holds from its start, so a long write stalls all other writes.
- A PostgreSQL read past `db.postgres.read_statement_timeout` is cancelled with a `QueryTimeoutException`, which
  `answering` makes a 503. A route outside it, or under `answeringJson`, that runs a search or a count catches it itself,
  as `MapController` does.
- `withSnapshot` (a copy of the database, which `endSnapshots` cuts off for a stop) and `withLoading` (a Server restore,
  committed at its end) use a connection outside the pools, with no time limit. Neither is the thread's transaction, so
  call no DAO in them.

**Vector search wrappers.** Search a vector column under `withVectorSearch(limit)` for the `limit` nearest rows,
`withFaceVector` for the few Faces nearest one, or `withFaceVectorReadOnly` for the same with nothing stored, which
leaves SQLite's write connection free. SQLite scans only registered columns: add a new vector column to
`TransactionManager.registerVectorColumns`.

**A vector search of a limit.** pgvector silently ends a scan at default caps (20,000 tuples, `work_mem`), so a filtered
search can return fewer rows than its limit while more match. Only `withVectorSearch` raises them.

## Schema guards

The database refuses a reference across Libraries. A scoped table has `repository_id NOT NULL`, a referenced one
`UNIQUE (id, repository_id)`, and a reference is a foreign key over `(repository_id, <ref>_id)`, which does not check a
NULL. An asset in no folder has a NULL `folder_id`, which `AssetDao` maps to and from the model's `""`.

An `ON DELETE SET NULL` reference between a Library's rows takes a single-column key (a composite one would clear
`repository_id` too), an index for the delete action, and a check of its repository in code: `person.cover_face_id`
(`PersonService.setFaceAsCover`), `import_file.asset_id`, `import.watch_folder_id` and `import.external_folder_id`
(`ImportService.settle`, `open`, `openExternal`).

`CHECK`s tie columns of a row together, as for External and Recoverable assets. Columns that must change together are
written in one statement, so read the table's `CHECK`s in `all.sql` first.

## A new table or column

Change both `all.sql` files, and do each of these that applies:

1. `created_at` and `updated_at`. On PostgreSQL `INHERITS (_core)` gives both; a table without `created_at` declares
   `updated_at` itself.
2. The trigger `<table>_updated_at` on both engines, as PostgreSQL does not inherit one. An append-only table, such as
   `account_session`, declares `created_at` alone and has `<table>_append_only` instead, which refuses any update.
3. A row class in `dao/sql/tables/`, added to the list that `RowColumnTests` renders. Its fields are named as the
   columns, and are an `Option` where the column is nullable, and for `created_at`.
4. For a Library's table, the guards above, each new reference in the test of `RepositoryIsolationTests` where the
   database refuses it, and a place in `TestContext.SCOPED_TABLES`. For any other, a DAO with
   `repositoryScoped = false`.
5. On PostgreSQL, `COLLATE "C"` on every ID and on every text column that an index holds or a list orders by.
6. An index led by each column that references an account, or an account's delete scans the table under the Admins'
   locks. An index has one name on both engines.

`make check` finds a missing trigger, and `RowColumnTests` most of 3 to 6 and what one engine lacks. **Nothing finds a
missing guard, an ID without its collation, or a column missing from `asset`'s trigger.**

A Backup's JSON copy takes the form of a value from its column type (**The JSON copy**, `docs/backup.md`). So on SQLite
declare a flag as `TINYINT` or `BOOLEAN` (and nothing else as either), a time as `DATETIME`, a day as `DATE`, a vector
as `BLOB`, and what is `JSONB` on PostgreSQL as `TEXT`. A type that no column has yet needs a line in `JsonCopy.FORMS`,
or every backup with a JSON copy fails.

The `updated_at` triggers:

- Only `asset`'s names its columns, the same in both files, as the Date Updated sort shows when the asset itself
  changed. **Add a new column that a person changes to that list in both.** Leave bookkeeping out, or a change of an
  account would put all that it imported first in that sort.
- Only two statements of the app write `updated_at`: `AssetDao.shiftDates`, as `original_created_at` is not in the list
  (a refresh writes it too), and `AssetDao.stampUpdated`, for Custom field values, which are in another table.
- On SQLite, another update trigger on a table names its columns (as `search_document`'s `AFTER UPDATE OF body`), or the
  stamp's own update runs it again.

## SQL explain log

`dev.sql_explain=true` in `application-dev.conf` explains each new query shape, listed at `/sql-debug/r/<repoId>`. It
stores bound values, so a new column that holds a secret joins `SqlExplainer.SECRET_COLUMN`. Most statements that bind
no value are missing from it.
