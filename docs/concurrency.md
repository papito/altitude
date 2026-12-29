# Concurrency: locks, time limits and threads

Connections and the transaction wrappers: **Connections and transactions** (`docs/database.md`).

## Do

- Take locks in the **Lock order**. A deadlock (`40P01`) is a bug in the order: fix it, never add a retry. The retries
  that exist (`withTransactionRetryingDeadlocks`: import completion, refresh, missed-faces scan, `endTriage`) are only a
  safety net.
- Take a turn before the first row lock, and before you read what you decide on.
- Lock the rows of a kind in one statement, in ID order. An `UPDATE` or `DELETE` of several rows locks them in its scan's
  order, so lock them first (**Adding a lock**).
- Write each row once in a transaction (**A transaction writes a row once**).
- A transaction that locks other rows and stores a reference to an account share-locks that account before its first
  write.
- Test each pair of writers that can meet with two threads on PostgreSQL, and see it fail without the fix (**Lock-order
  tests**, `docs/testing-patterns.md`).
- Run a write that a client waits on in `TransactionManager.withTransactionWithin`, with a limit below the client's
  (**Write timeouts**).
- Bind on another thread whatever the work reads: neither the request's context nor the transaction goes with it
  (**Thread handoffs**).

## Lock order

PostgreSQL transactions take their locks in this order. On SQLite the one write connection serializes the writers, and
the lock helpers do nothing. An account write reaches every asset of the account, unfinished and marked for purging
included, so whatever writes those (a discard, a purge's delete) keeps the order too.

| Rule | What | Taken with | Order within |
|---|---|---|---|
| 1 | Turns (`BaseDao.advisoryLock`) | `WatchFolderDao.lockPaths`, `AssetDao.lockSequences`, `FolderService.lockTree`, then a name's: `FolderDao.lockName`, `PersonDao.lockName` (`docs/faces.md`) | as listed |
| 2 | Accounts | an account write: `UserDao.lockActiveAdmins`, then `lockById` (its target) or `lockGrantees`. A write that refers to one: `UserDao.shareLock`, through `UserService.lockImporter`, `shareLock` or `lockActor` (`OwnerRules.lockEditor`) | ID |
| 3 | Assets | `AssetDao.lockWhere` (behind `getAssetsTo*`, `lockCompleted`, `lockWithPrimaries`, `lockLiveStacks`, `lockSequenceFrames`), `lockStacks`, `lockLiveFrames`, `shareLockLive`, `shareLockRemaining`, `lockInAnyState`, `lockRecoverableAmong`; one asset: `lockUnpurged`, `lockPurged`, `lockUnfinished`, `lockRecoverable` | ID, in one pass, a primary with the assets it hides |
| 3b | Stat rows | `StatsService.transition` | dimension name |
| 4 | People, then their Faces (`docs/faces.md`) | `PersonService.lockLive`, `lockAssetPeople` | ID |
| 5 | Rows that hang off those | the next table | the next table |

Folder rows are not in the order: whoever writes one holds `lockTree`.

**Rule 5 in detail.** A transaction that takes several of these takes them from the top down:

| Rows | Their place |
|---|---|
| An account's sessions (`account_session`) | after the account; delete several only while you hold it |
| An asset's Edit (`AssetEditDao.getForUpdate`) | after its asset |
| Pairs of people kept as different (`person_distinct`) | after the people, by `person_id`, then `other_person_id` (`PersonDao.deleteFaceless`) |
| Albums, then Locations: share-locked as memberships are kept aside or put back (`AssetDao.keepMemberships`, `returnMemberships`; `MembershipDao.shareLock` for the Undo of a removal or delete), or one locked for its delete (`lockById`) | after the people, before the memberships, each in ID order. An entry into Browse and a move into a Category lock `location` rows `FOR NO KEY UPDATE`, which the share lock passes, so they keep those last. A set to a new Location writes its row and the flags before its memberships: safe, as it already holds the assets. A return to Triage locks `FOR UPDATE`, so the Undo of a Location set takes its `location` rows before it deletes memberships |
| Album and Location memberships | after the assets: a write for an album share-locks them, one for a Location locks them `FOR NO KEY UPDATE` (`lockInAnyState`). Written in asset ID order, several albums in ID order |
| A Custom field, then its Presets, then assets' values in it | after the assets. A change of several fields locks them all in ID order before it writes any Preset or value. Every writer of a Preset or value locks the field first; one that holds it `FOR UPDATE` may write them in any order |
| Watch folders, then External folders (`ScannedDirectoryDao.lock`) | before their files and Imports. Only account writes take both, or several of a kind, in no order: safe, as they take turns at rule 2 |
| An External folder's files | after its row, before the Imports |
| Imports (`ImportDao.lockInIdOrder`) | in ID order, by a statement of their own before any is written. A file that an Import already has comes before it (`ImportService.settle`) |
| A Watch folder's files | after its row and its Imports |
| `location` rows | last: the Locations, then the Categories, each in ID order (`LocationDao.lockWithLocations`) |

### What each writer takes

Each takes what is listed from left to right. "Share" is `FOR KEY SHARE`.

- "Covers off": once committed, a second transaction takes the assets that have a cover, if still as the first left them,
  then the people whose covers move.
- "Covers back": the transaction takes the moved covers (`takeMovedCovers`); once committed, a second one takes the people
  who get them back.

| Writer | Takes |
|---|---|
| Import: insert (`IntakeService.persistAndIndex`) | share of the importer, the new asset |
| Import: completion (`completeImport`) | share of the asset's owner, its asset, `lockSequences` (for Triage) or `lockTree` and folder names (for a folder; the root folder with Triage off), its burst's frames, stats, its External file, its Import file, the Import (**The one exception**) |
| Import: discard (`discardImport`) | the unfinished asset, people; once committed and its files are gone, as a purge's delete |
| Refresh (`completeRefresh`) | `lockTree`, asset, stats, people, Edit, External file |
| Scan for missed faces (`FaceScanService.store`) | asset, people |
| Recycle, purge | assets, stats; a recycle then people, share of their albums and Locations, memberships, covers off (`moveCoversOffInTrash`) |
| Move, restore, Undo of a recycle (`undoRecycle`) | `lockTree`, assets, stats, people, covers back (assets leaving the Trash), share of their albums and Locations, memberships, a restore's folder names. A move to a new folder takes its name before the assets |
| Undo of a move (`undoMove`) | `lockTree`, its assets, those they hide, and the primaries of those that the move took out of a Stack; then, for assets going back to the Trash, what a recycle takes; then folder names, folders |
| Undo of a folder's move (`FolderService.undoMove`) | `lockTree`, folder names, folders |
| Undo of a folder's delete (`undoFolderDelete`) | `lockTree`, folder names, folders, then as the Undo of a recycle |
| Sort; Triage turned off (`endTriage`, the Trash's assets too) | `lockTree`, assets, stats, folders' flags, Locations, Categories |
| Undo of a sort (`undoSort`) | `lockSequences`, `lockTree`, its assets, those they hide, and the primaries of those that the sort took out of a Stack; then stats, folders' flags, the Locations with all others of their Categories, the Categories |
| Date shift and its Undo (`shiftDates`, `undoShift`) | its assets and those they hide |
| Stack made, changed, ended (`StackService`) | `lockTree`, its assets, Trashed and Recoverable too (`lockStacks`) |
| Folder delete; Curation recycle | `lockTree`, then as a recycle |
| Operation on a whole search (`onMatching`) | `lockTree`, then as for a selection |
| Album add, removal | share of the assets, memberships |
| Location set, removal (`setLocation`, `removeAssets`) | the assets (`lockInAnyState`); a set then share of the Location and of those it takes assets out of, in one pass; memberships; a set then the Location and its Category |
| Location set to a new one (`setNewLocation`) | the assets (`lockInAnyState`); share of the Locations it takes assets out of and of the Triaged Location it adopts, in one pass; then the adopted Location and its Category, or share of the new Location's Category, the row added and, for a Location of Browse, that Category; memberships; a new Location made in Triage that takes a sorted asset, then its Category |
| Album, Location or Category delete (`delete`) | its row, then its memberships; a Category's Locations before its row |
| Undo of an album add (`undoAdd`) | share of its assets, the album if the add made it, memberships |
| Undo of a Location set (`undoSet`) | `lockTree`, its assets (`lockInAnyState`); in one pass, the Location if the set made it, and what the set took into Browse: the Locations, with all others of a Category among them, then the Categories; share of the Location and the earlier ones, in one pass; memberships; the delete of a Location that the set made; then each earlier Location in ID order, as the Undo of a removal. Without the turn, two of them could add deleted Locations again in different orders |
| Undo of a removal (`undoRemoval`) | its assets, as the removal locks them; share of the album or Location or, if that is gone, share of the Location's Category, the row added again and, for a Location of Browse, its Category; then as an add |
| Undo of an album's or Location's delete (`undoDelete`) | its assets, Trashed and Recoverable too (share for an album, `lockInAnyState` for a Location), then as the Undo of a removal |
| Undo of a Category's delete (`undoCategoryDelete`) | its Locations at the top level, then the Category added again. The reverse can deadlock with a rename of one to the Category's name |
| Custom field values added, removed, cleared (`CustomFieldValueService.writeAll`) | live assets with those they hide (`lockLiveStacks`) or one asset (`lockCompleted`), share of each field in ID order, the values (each shares its Preset by the foreign key), then those assets' stamp and Search documents. An add that may make new Presets takes the field `FOR NO KEY UPDATE` from the start and Presets before values: with only a share, the second of two adds of one new value fails as a duplicate |
| Undo of a change of values (`undoChange`) | its assets, share of its fields in ID order, then as the change |
| Custom field delete (`CustomFieldService.lockedWithAssets`) | assets with a value in it, in any state (`lockInAnyState`), the field `FOR UPDATE`, its Presets and values, the Search documents that hold or held them. It reads the assets again under the field's lock and refuses the change if one is not locked |
| Custom field form save (`saveForm`) | as the delete, over all assets with a value if Presets are turned on or off, else those with a Preset that it deletes; with neither, the field alone. It may write a Preset's row twice: safe, as the field is locked and nothing locks the Library's row. Turning on many Presets ends with an `ANALYZE` lock (`gatherStatistics`), which only a like change waits on |
| Preset added (`addPreset`) | the field `FOR NO KEY UPDATE` (lets values be added), its Presets |
| Curation resolve, stack | `lockSequences`, `lockTree`, the set with its Picks' Sequences and the assets it hides, stats, people, share of the albums and Locations of the frames it recycles, memberships |
| Curation reopen | `lockSequences`, `lockTree`, the Picks with the frames it restores and their primaries, then as a restore |
| Purge's delete (`deletePurgedAsset`) | the marked asset with those that still name it as primary, people, the pairs of those it deletes |
| Two people kept as different (`markAsDistinct`) | both people, then the pair's row. `unmarkAsDistinct` locks neither |
| Edit save; a render's write | share of the saver (a save only), asset, Edit |
| Account write | active Admins, target, its sessions where it ends them, its assets, Watch folders, External folders, and for a delete its Imports. A deactivation or demotion first locks the External folders whose pause it records, in the statement that records it in the External folder history |
| Account creation; change of one's own password | the creator alone; that account alone. No Admins |
| New Library; Setup | active Admins, then the grantees in one pass. Setup takes the `system` row first (safe: nothing holds it with another lock). A new Library's rows are nobody else's yet |
| Login; logout | account, then its sessions; a logout the session alone |
| Backup page save (`BackupService.save`) | `lockPaths`, the row of `backup` |
| Watch folder add, edit | `lockPaths`, `lockTree` (with a destination), share of the editor, row, files |
| External folder add, edit | `lockPaths`, `lockTree`, the name, share of the editor, row, its top folder, files |
| Watch or External folder: resume; scan's pause for its owner | share of the editor or owner, then the row |
| Watch or External folder: a scan's `remember`, `retryFailed`, `forgetAbsent`, a Removal hold | row, files |
| Watch folder removal | row (`toDelete`), Imports, then files with the row |
| External assets removal, External folder deletion included (`removeExternalAssets`) | `lockTree`, assets, stats, people, share of their albums and Locations, memberships, folders, the External folder's row, its files, covers off (`moveCoversOffRecoverable`) |
| External assets move (`placeExternalAssets`) | `lockTree`, assets, folder names, files |
| Return of an External asset (`ExternalReturns`, `returnExternalAsset`) | `lockTree`, the Recoverable asset, folder names, stats, people, covers back, share of its albums and Locations, memberships, External file |
| End of the Recovery window, Purge now (`ExternalPurges`, `purgeRecoverable`) | `lockTree` for Purge now of a deleted External folder only, the Recoverable assets (`lockRecoverableAmong`), then a deleted External folder's row (`lockRemoved`; Purge now writes it); after commit the purge queue takes them. The daily repair of covers on Recoverable assets: those assets, then their people |
| External folder Restore (`restore`, `restoreExternalAssets`) | `lockPaths`, `lockTree`, the name, share of the editor, the Recoverable assets (`lockRecoverableAmong`), stats, people, covers back, share of their albums and Locations, memberships, its folders, row (`lockRemoved`), files |
| Delete of what is left of an External folder (`finishRemovals`) | `lockTree`, row, Imports, folders, then files with the row |
| External folder history entry (`ExternalHistory`), in the change's transaction, after all that the change takes | share of the Library's `repository` row, which nothing writes; share of the entry for each file it adds. Reads the External folder's row and top folder unlocked |
| Sweep of spent folders (`FolderService.deleteSpent`) | `lockTree`, closed Imports, folders |
| Prune of the Import history (`deleteClosedBefore`) | closed Imports, with their files |
| Prune of the External folder history (`ExternalHistoryDao.prune`) | old entries with their files, in no order: nothing else locks an entry that old |

### Why the turns and the accounts come first

A turn stands for rows that cannot be locked: one not there yet, or the folders of a delete, which are only marked. So
take `lockTree` before you read:

- a folder that you give something as its destination (an Import as it opens, a Watch folder add or edit);
- which folders are spent (the sweep);
- what a removal, move, return or refresh of External assets, or Purge now of a deleted External folder, decides on;
- whether a folder or Location may be made triaged again. Else a sort under way can leave it triaged with a sorted asset
  in it.

Folder names are locked only under `lockTree`, so several may be taken in any order, and after asset rows.

`lockActiveAdmins` is `FOR NO KEY UPDATE`, which share locks and foreign key checks pass, so an Admin's import does not
wait for another Admin's write of a third account. The target's `FOR UPDATE` (`lockById`) stops them.

**These take no turn**, so never count on `lockTree` to hold them off:

- For assets given by ID: a recycle (except Curation's), a purge, a date shift, a change of Custom field values, an album
  add or removal, a Location set or removal. On a whole search each holds `lockTree`. What a recycle must therefore look
  for again: **Stacks** (`docs/library-operations.md`).
- The Undo of a date shift, of a change of values, of an album add, and of an album or Location removal or delete. That
  of a Location set does take it.
- The end of the Recovery windows.

### The Imports

- Deleting a parent row can clear a column of each of its Imports (`ON DELETE SET NULL`) in the database's order. So lock
  the parent, then those Imports in ID order (`lockDeliveredBy`, `lockOfWatchFolder`). A Watch folder removal that took
  Imports before its row would deadlock with an account's delete.
- The delete of a removed External folder takes its files after its Imports, against the order: safe, as a scan writes a
  file only beside an Import in progress, and the folder is deleted only once it has none.
- After writing an Import in progress, take only a file that it adds or a file of its Watch folder.
- Exceptions: the prune takes closed Imports, then their files, all settled; `closeInterrupted` writes many in no order,
  so it runs at startup only.

### The one exception

A completion (`completeImport`) locks its own asset before its turn (`lockSequences` or `lockTree`), and its burst's
frames after it, out of ID order. It share-locks the asset's owner first, so an account write, which takes all of these in
ID order, meets it at the account. Taking the asset before the turn is safe only while no holder of a turn waits on an
unfinished asset:

- Keep the locking selects of library operations (`AssetDao.lockWhere`, `lockLiveFrames`) to completed rows.
- `shareLockLive` does not test completion: under a turn, give it completed assets only, such as a search's matches.
- What does reach unfinished rows takes no turn: an account write (`reassignOwner`, `rewriteImporterRecords`), an Edit
  save (`lockUnpurged`), a discard (`lockUnfinished`).

**So a new operation that holds a turn must not lock, or wait for, an unfinished asset.**

One wait is allowed: a writer that brings an asset back among the live ones may wait under a turn, at `asset_01`, for an
import's uncommitted insert of the same content. The insert takes no turn and waits for nothing that the writer holds.
When the insert commits, the waiting write fails (`ContentImportedMeanwhileException`).

### A transaction writes a row once

On PostgreSQL a second write of a row in one transaction checks all its foreign keys again, with a `FOR KEY SHARE` lock on
each row they name (account, asset, folder, External folder). Those locks come out of order, and deadlock with a writer
that holds such a row `FOR UPDATE`.

- Put all changes of a row in one statement, as `AssetDao.moveTo`, `putBack` and `setStackPrimaries` do, and
  `ScannedDirectoryDao.scanned` (the row locked first, written last).
- Or write it in a transaction of its own, as `ExternalMemory.remember` does after the clock was set back.
- If a row must be written twice, first share-lock, in the order, every row its keys name that you do not hold.
  `completeImport` does so for the owner the row has by then (a delete of the importer may have changed it).
- An insert and then an update is fine: the insert already holds those rows.

### Adding a lock

- Take the weakest lock that does: `BaseDao.forKeyShare` for a row you refer to, `forNoKeyUpdate` for a write that leaves
  the key, `forUpdate` for a delete or to hold off references, `advisoryLock` where there is no row. `lockUnfinished` is
  `FOR UPDATE` so that an image discard waits for an import's new Faces, which hold the asset by their keys alone.
- Lock several rows with `SELECT … ORDER BY id` and the lock, as a statement of its own (`ImportDao.lockInIdOrder`). As a
  subquery of the write (`AssetDao.inIdOrder`, `LocationDao.clearTriaged`), PostgreSQL may run it again for each row.
- Decide on the rows as locked, not as read before. If the set to lock has changed, give the locks back
  (`TransactionManager.undoingIf`) and take them all again.
- Add it to the tables. A lock out of order needs what **The one exception** has: why no holder of the later lock ever
  waits on the earlier one.

## Write timeouts

A write has no time limit by default (on SQLite it queues for the one write connection up to
`db.sqlite.write_connection_timeout`), so it can commit after its client gave up.
`TransactionManager.withTransactionWithin(limit)` gives up first, and nothing is saved.

- One deadline from the call covers the wait for a connection, every lock wait and statement, and the commit. DAOs do
  nothing for it.
- Only the outermost transaction has a limit: a call inside another adds none.
- SQLite does not cut a running statement short, so keep a bounded write small (`MAX_SET_FRAMES`).
- A limit run out is a `LibraryBusyException`, which `answering` and `answeringJson` make a 409.
- Curation's writes use `Const.Curation.WRITE_LIMIT` (**Two limits in order**, `docs/ui/curation.md`).

## Thread handoffs

`RequestContext`'s values are `ThreadVariable`s: another thread, a pooled one included, inherits none. Unbound,
`getRepository` and `getAccount` throw, and the account, Permissions and grants read directly are empty, so `AssetRules`
refuses.

| Work | Binds |
|---|---|
| A pipeline stage, a purge's flows, an Edit render, a Preview after a Server restore, an Export's archive (written on the request's thread after its context is cleared) | the `PipelineContext` it carries, through `PipelineUtils.withContext`: Library, account, Permissions and grants |
| A Watch or External folder scan | the same way: the Library alone until its walk ends, then the owner too (`ScanRun.asOwner`) |
| A startup or scheduled task, a backup's read of the originals | each Library in turn (`RepositoryService.forEachRepository`) |
| Writers of Face images on an Object store (`ObjectStoreService.storeFaceImages`), a delete waiting out a backup's hold (`PurgePipelineService.onceReleased`) | the caller's Library alone |
| Object store checks (`Reachability`), the wait between upload tries (`FileStores.retrying`) | nothing: what listens or is tried again binds what it needs |
| Import status and progress actors, WebSocket handlers | nothing; they read none, so the sender puts all they need into the message |

The connection (`RequestContext.conn`) is a `ThreadVariable` too, bound by `TransactionManager` alone. So a thread started
inside a transaction is outside it: it sees none of its writes, and can wait on its locks.
