# Database

Only what the code, the schemas and their tests do not show. Most mistakes below fail silently.

## Do

- **Turn 0 changed rows into a `NotFoundException`** (`BaseService.requireFound`) where a service calls a DAO's write
  itself, or a write to a row that is gone succeeds.
- **Never put a bound value into a log line or an exception**: it can be a password hash or an email address. A new
  column that holds a secret joins `SqlExplainer.SECRET_COLUMN`.
- **Tell a unique violation by its index** (`BaseDao.violates`), never by its message, which can quote a user's value.
- **Write a stored file under a new name before the transaction that stores its row.** However that ends, after the last
  try, delete the file unless the database has the row (`AssetService.discardImages`).
- **Delete the file of a deleted row in `afterCommit`**, through `FileStoreService.deleteOrLog`. Only a purge and the
  discard of an import delete files first.

## DAO / Service Layer

- Take SQL that differs by engine from `BaseDao`'s members (`jsonText`, `dayOf`, `nativeBool`, `nativeUtcTimestamp`).
  Spelled by hand, most of it runs, but misses the index or compares wrongly on SQLite.
- Bind a set that can grow with `$inIdSet` and `idSet`, or `Columns.isInSet`. A `Query.IN` of anything but strings binds
  one parameter each, and PostgreSQL takes at most 65,535.
- Never filter a `Query` by a `None`: it renders `= NULL` and matches nothing.
- Call `gatherStatistics` after adding many rows that the same transaction looks up, or PostgreSQL plans by the old
  statistics.
- Build a recursive statement over `folder.parent_id` with `FolderDao.Acyclic`, or a stored cycle runs for good.
- On SQLite the row count of an update that binds no value includes the rows its `updated_at` trigger wrote. Bind a
  value where the count is read.
- Bind `created_at` where it is listed or compared: SQLite's default has whole seconds.
- A model's `LocalDateTime` for an instant is in UTC. Convert it with `Util.instantOf`, never through the JVM's zone.

### Repository scoping

Generic DAO statements are scoped for you. In handwritten SQL, put `repository_id = ?` in both arms of a recursive
statement and in the `SELECT` that picks the rows of a write. Only account writes and `ScannedDirectoryDao.everywhere`
may span Libraries.

In handwritten SQL that lists or joins `repository`, leave out rows with `is_deleted`: a deleted Library's rows stay until
`LibraryRemovalService` has removed its files. Only `ScannedDirectoryDao.everywhere` marks them instead, for the Watch folders
(**Beside an External folder**, `docs/watch-folders.md`).

### Transaction boundaries

An atomic operation is one service method under one wrapper. In a loop of wrapped calls each commits on its own, and no
test sees it.

## Connections and transactions

- A write on PostgreSQL is `READ COMMITTED`: read what it decides by under a lock.
- SQLite has one write connection, held from a write's start, so a long write stalls all others.

## A new table or column

`make check` and `RowColumnTests` find most omissions. **Nothing finds these:**

- **A reference that can cross Libraries.** Make it a foreign key over `(repository_id, <ref>_id)`, and add it to
  `RepositoryIsolationTests`. An `ON DELETE SET NULL` one needs a single-column key, so check its repository in code.
- **An ID column without `COLLATE "C"`** on PostgreSQL, where no index holds it.
- **A column missing from the `asset_updated_at` trigger** of either engine. Its list drives the Date Updated sort: add
  what a person changes, and leave bookkeeping out.
- **A SQLite type that the JSON copy misreads**, which fails backups. Declare a flag as `TINYINT` or `BOOLEAN` and
  nothing else as either, a time as `DATETIME`, a day as `DATE`, a vector as `BLOB`, and PostgreSQL's `JSONB` as `TEXT`.
  A type new to the schema needs a line in `JsonCopy.FORMS`.

On SQLite, another update trigger on a table must name its columns, or the `updated_at` stamp runs it again.
