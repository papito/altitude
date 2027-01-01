# Concurrency: locks, time limits and threads

Only what no single file shows: the order that all writers share, and why some may break it. What one writer locks is in
its code.

## Do

- A deadlock (`40P01`) is a bug in the **Lock order**: fix it, never add a retry. `withTransactionRetryingDeadlocks` is
  only a safety net.
- Test each pair of writers that can meet with two threads on PostgreSQL, and see it fail without the fix (**Lock-order
  tests**, `docs/testing-patterns.md`). To find them, search for the callers of every DAO method that locks or writes
  the same rows, foreign key cascades included.

## Lock order

Every PostgreSQL transaction takes its locks from the top down, and the rows of a kind in ID order unless stated. SQLite
has one writer, so the lock helpers do nothing there.

1. Turns (`advisoryLock`): `lockPaths`, `lockSequences`, `lockTree`, then names.
2. Accounts, then their sessions. An account write takes the active Admins, then its target. A transaction that locks
   other rows and stores a reference to an account share-locks that account before its first write.
3. Assets, in one pass, a primary with those it hides. An asset's versions come anywhere after it: lock the asset before
   you write one. The delete of an account empties a column of the versions that it made, so it locks their assets with
   those it owned (`lockOfAccount`).
4. Stat rows, by dimension name.
5. People, then their Faces, then `person_distinct` by `person_id` and `other_person_id`.
6. Albums, then Locations, share-locked or locked for a delete. Then memberships, by album, then
   asset.
7. Custom fields, all that a change takes at once, then Presets, then values.
8. Watch folders, then External folders. Then an External folder's files, the files that an Import already has, Imports,
   and a Watch folder's files or a file that the Import adds.
9. `location` rows that enter Browse: the Locations, then the Categories. They can come last, as their `FOR NO KEY UPDATE`
   passes the share locks of step 6. A return to Triage locks `FOR UPDATE`, so take it before the memberships.

A rename of a Library, or its delete by an Admin, writes the `repository` row last. As that changes `name_key`, it waits for
every transaction that has stored a row of the Library, so take no other lock after it, and limit the wait: it holds the
Admins (**Write timeouts**).

Folder rows have no place: whoever writes one holds `lockTree`. Folder names are taken only under `lockTree`, so in any
order, also after assets.

Nor have rows of `near_duplicate_pair`. An insert or update holds both assets (step 3), a delete by a check or a purge
at least the one asset whose pairs go. Two such deletes share one pair at most, so they cannot deadlock.

An account write reaches every asset of the account, unfinished and marked for purging included. So whatever writes
those keeps the order too.

**These look wrong and are safe:**

- An account write takes several Watch folders and External folders in no order: such writes take turns at the accounts.
- `LibraryRemovalService` deletes the `repository` row before the rows that cascade from it. Only work that was under way when
  the Library was deleted can still want those: in a deadlock that work fails, as it must, or the removal does and is retried.
- Setup takes the `system` row first: nothing holds it with another lock.
- The delete of a removed External folder takes its files after its Imports: a scan writes a file only beside an Import
  in progress, and the folder is deleted only once it has none.
- The prune of the Import history takes Imports, then their files: all are settled. `closeInterrupted` writes Imports in
  no order, so run it at startup only.
- A Location set to a new one writes that row before the memberships: it already holds the assets.
- A Custom field's form may write a Preset's row twice: the field is locked, and nothing locks the Library's row.
- Accepting Duplicate sets share-locks the albums and Locations of its assets before People: the kept photos join them only
  once the copies have left. A writer that waits for those locks (a delete, a rename, an Undo) never holds or takes
  People, or it holds `lockTree`, which the accept has too.
- The Undo of an accept locks Locations `FOR UPDATE` before People. Whoever takes People and then memberships counts before
  both, and the Undo holds all stat rows by then.

**These look needless and are not:**

- The Undo of a Location set or clear takes `lockTree`: two of them could add deleted Locations again in different orders.
- The Undo of a Category's delete takes its Locations before it adds the Category: the reverse can deadlock with a rename
  of one to the Category's name.
- Accepting Duplicate sets locks all stat rows at once (`StatsService.lockAll`): it counts twice, first the kept photos that
  leave Triage, then the copies that go to the Trash. Count by count, the rows would come out of order. Its Undo does the same.
- An add of values that may make Presets takes the field `FOR NO KEY UPDATE` from the start: with only a share, the
  second of two adds of one new value fails as a duplicate.
- Deleting a parent row can clear a column of its Imports (`ON DELETE SET NULL`) in the database's order. So lock the
  parent, then those Imports (`lockDeliveredBy`, `lockOfWatchFolder`).

### Why the turns and the accounts come first

A turn stands for rows that cannot be locked: one not there yet, or the folders of a delete, which are only marked. So
take `lockTree` before you read:

- a folder that you give something as its destination;
- which folders are spent;
- what a removal, move, return or refresh of External assets, or Purge now of a deleted External folder, decides on;
- whether a folder or Location may be made triaged again. Else a sort under way can leave it triaged with a sorted asset
  in it.

**These take no turn**, so never count on `lockTree` to hold them off:

- For assets given by ID: a recycle (except Curation's), a purge, a shift or a set of dates, a change of Custom field
  values, an album add or removal, a Location set, clear or removal. On a whole search each holds `lockTree`.
- The Undo of any of these but a recycle or a Location set or clear, and of an album's or Location's delete.
- The end of the Recovery windows.

### The one exception

An import's completion (`completeImport`) locks its own asset before its turn, and its burst's frames after it, out of ID
order. An account write meets it at the owner, which it share-locks first. This is safe only while no holder of a turn
waits on an unfinished asset. **So an operation that holds a turn must not lock, or wait for, an unfinished asset.**

- Keep the locking selects of library operations (`AssetDao.lockWhere`, `lockLiveFrames`) to completed rows.
- `shareLockLive` and `lockInAnyState` do not test completion: under a turn, give them completed assets only.

One wait is allowed: a writer that brings an asset back among the live ones may wait under a turn for an import's
uncommitted insert of the same content, at `asset_01` or at the lock of **A content belongs to one live asset**. The
insert takes no turn, and once it has its row it waits for nothing that the writer holds. When it commits, the write at
`asset_01` fails (`ContentImportedMeanwhileException`), and the one at the lock leaves the asset out.

### A content belongs to one live asset

Whichever version has it. `asset_01` compares the latest versions alone, so for older ones:

- An import first locks the assets that once had the content (`getAssetsOnceWith`), so that none leaves the Trash until
  it commits. The other way round, it waits and is then a duplicate.
- A way back asks which contents are live only once it has locked its rows.
- Write the content of a live asset through `AssetService.setOfFile` or `setLatestVersion`, under the tree's turn, which
  keeps the ways back out.
- Look for another live holder after the write (`requireOwnContent`), as the write may have waited for one.

### A transaction writes a row once

On PostgreSQL a second write of a row in one transaction checks all its foreign keys again, with a `FOR KEY SHARE` lock on
each row they name. Those locks come out of order, and deadlock with a writer that holds such a row `FOR UPDATE`.

- Put all changes of a row in one statement, or the second in a transaction of its own.
- If a row must be written twice, first share-lock, in the order, every row its keys name that you do not hold.
- An insert and then an update is fine: the insert already holds those rows.

### Adding a lock

- An `UPDATE` or `DELETE` of several rows locks them in its scan's order. So lock them first, with a `SELECT … ORDER BY id`
  of its own: as a subquery of the write, PostgreSQL may run it again for each row.
- Decide on the rows as locked, not as read before. If the set to lock has changed, give the locks back
  (`TransactionManager.undoingIf`) and take them all again.
- `lockUnfinished` is `FOR UPDATE` so that an image discard waits for an import's new Faces, which hold the asset by their
  keys alone.
- `lockActiveAdmins` is `FOR NO KEY UPDATE` so that an Admin's import does not wait for another Admin's write of a third
  account.
- A lock out of order needs a reason why no holder of the later lock ever waits on the earlier one. Add it above.

## Write timeouts

A write has no time limit by default, so it can commit after its client gave up. Run one that a client waits on in
`TransactionManager.withTransactionWithin`, with a limit below the client's. SQLite does not cut a running statement
short, so keep such a write small.

## Thread handoffs

Another thread, a pooled one included, inherits neither `RequestContext` nor the transaction. Bind what the work reads,
with `PipelineUtils.withContext` or `RepositoryService.forEachRepository`: unbound Permissions read as none, so
`AssetRules` refuses. A thread started inside a transaction sees none of its writes, and can wait on its
locks.

Actors and WebSocket handlers bind nothing: put all they need into the message.
