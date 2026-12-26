# Concurrency: locks, time limits and threads

The rules for locking rows, for a write that a client waits on, and for work handed to another thread. Read it before
you add or reorder a lock, write several rows at once, or start a `Future`. Connections, pools and the transaction
wrappers: **Connections and transactions** (`docs/database.md`).

## Do

- Take locks in the **Lock order**. A deadlock (`40P01`) is a bug in the order: fix the order, never add a retry
  instead.
- Take a turn before the first row lock, and before you read what you decide on.
- Lock the rows of a kind all in one statement, in ID order. An `UPDATE` or a `DELETE` of several rows locks them in its
  scan's order, so lock them first (**Adding a lock**).
- Write each row once in a transaction (**A transaction writes a row once**).
- In a transaction that locks other rows and stores a reference to an account, share-lock that account before the first
  write.
- Give each pair of writers that can meet a two-thread PostgreSQL test, in the suite of the service that locks, and see
  it fail without the fix (**Lock-order tests** in `docs/testing-patterns.md`).
- Hold no lock while a stored file is written or deleted: the store refuses either inside a transaction (**Do**,
  `docs/database.md`). A writer that also writes files is tested with `contendOutside`, or by its transaction alone.
- Run a write that a client waits on with a limit of its own in `TransactionManager.withTransactionWithin`, with a limit
  below the client's (**Write timeouts**).
- Bind what work reads on another thread (**Thread handoffs**). Neither the request's context nor the caller's
  transaction goes with it.

## Lock order

On PostgreSQL a transaction that takes several locks takes them in this order, so no two wait on each other in a cycle.
On SQLite the one write connection serializes the writers, and the locking helpers do nothing.

| Rule | What | Taken with | Order within |
|---|---|---|---|
| 1 | Turns (`BaseDao.advisoryLock`) | `WatchFolderDao.lockPaths`, `AssetDao.lockSequences`, `FolderService.lockTree`, then a name's: `FolderDao.lockName`, `PersonDao.lockName` (`docs/faces.md`) | as listed |
| 2 | Accounts | an account write: `UserDao.lockActiveAdmins`, then `lockById` (its target) or `lockGrantees`. A write that refers to one: `UserDao.shareLock`, through `UserService.lockImporter`, `shareLock` or `lockActor` (`OwnerRules.lockEditor`) | ID |
| 3 | Assets | `AssetDao.lockWhere` (behind `getAssetsTo*`, `lockCompleted`, `lockWithPrimaries`, `lockLiveStacks`, `lockSequenceFrames`), `lockStacks`, `lockLiveFrames`, `shareLockLive`, `shareLockRemaining`, `lockInAnyState`, `lockRecoverableAmong`; one asset: `lockUnpurged`, `lockPurged`, `lockUnfinished`, `lockRecoverable` | ID, in one pass, a primary with the assets it hides |
| 3b | Stat rows | `StatsService.transition` | dimension name |
| 4 | People, then their Faces (`docs/faces.md`) | `PersonService.lockLive`, `lockAssetPeople` | ID |
| 5 | Rows that hang off those | the next table | the next table |

Folder rows have no place in it: whoever writes one holds the tree's turn.

**Rule 5 in detail.** Where a transaction takes several of these, it takes them from the top down:

| Rows | Their place | Why |
|---|---|---|
| An account's sessions (`account_session`) | after the account | only a transaction that holds the account deletes several, and a logout takes one and nothing after it |
| An asset's Edit (`AssetEditDao.getForUpdate`) | after its asset | a purge's delete takes the asset, then the Edit by cascade |
| Pairs of people kept as different (`person_distinct`) | after the people, by `person_id`, then `other_person_id` (`PersonDao.deleteFaceless`) | a pair goes by cascade with either of its people. Two deletes that meet at several pairs would otherwise reach them in the order of the people each deletes |
| Albums, then Locations, share-locked as memberships are kept aside or put back (`AssetDao.keepMemberships`, `returnMemberships`; `MembershipDao.shareLock` for the Undo of a removal or a delete), or one locked for its delete (`lockById`) | after the people, before the memberships, each in ID order | a delete of one that commits meanwhile would fail the write at its key, and a delete takes the memberships after it. An entry into Browse and a move into a Category lock `FOR NO KEY UPDATE`, which the share lock lets through, so for them `location` rows stay last. A return to Triage locks `FOR UPDATE`, so the Undo of an add takes its `location` rows before it deletes memberships |
| Album and Location memberships | after the assets: an add and a removal share-lock those first. Written in asset ID order, several albums in ID order | two adds meet at the rows in one order. A removal and a recycle delete the same rows, each in the order of its own plan, so they must meet at the assets |
| A Custom field, then its Presets, then the values that assets have in it | after the assets. A change of several fields locks them all in ID order before it writes the Presets or the values of any | a purge's delete takes the asset, then its values by cascade. A value refers to its field, and a delete of the field takes its Presets and values by cascade, so every writer of a Preset or a value locks the field first. One that holds it `FOR UPDATE` may write Presets and values in any order, as no other transaction can write either meanwhile |
| Watch folders, then External folders (`ScannedDirectoryDao.lock`) | before their files and Imports | only an account write takes both, or several of a kind. It writes those in no order, which is safe because account writes take turns at rule 2 |
| An External folder's files | after its row, before the Imports | a completion links the file, then settles its Import file |
| Imports (`ImportDao.lockInIdOrder`) | in ID order alone, by a statement of their own before any is written. A file that an Import has already comes before it | an account's Imports may be in every Library. `ImportService.settle` writes the file, then the Import |
| A Watch folder's files | after its row and its Imports | a scan that records a file it cannot read writes the Import first |
| `location` rows | last: the Locations, then the Categories, each in ID order | every writer of more than one keeps to it: an entry into Browse, a return to Triage (`LocationDao.lockWithLocations`), a Category's delete and its Undo, a move or an add into a Category |

### What each writer takes

Each takes what is listed from left to right. "Share" is `FOR KEY SHARE`.

| Writer | Takes |
|---|---|
| Import: the insert (`IntakeService.persistAndIndex`) | share of the importer, the new asset |
| Import: the completion (`completeImport`) | share of the asset's owner, its own asset, then `lockSequences` (for Triage) or `lockTree` and folder names (for a folder, the root folder with Triage off), its burst's frames, stats, its External file, its Import file, the Import. See **The one exception** |
| Import: the discard (`discardImport`) | the unfinished asset, people; once committed and its files are gone, as a purge's delete |
| Refresh (`completeRefresh`) | `lockTree`, the asset, stats, people, the Edit, the External file |
| Scan for missed faces (`FaceScanService.store`) | the asset, people |
| Recycle, purge | assets, stats; a recycle then people, share of their albums and Locations, memberships; once committed, in a transaction of its own, those still in the Trash that have a cover (`getAssetsToRestore`), then the people whose covers move off their Faces (`moveCoversOffInTrash`) |
| Move, restore, the Undo of a recycle (`undoRecycle`) | `lockTree`, assets, stats, people, the covers moved off the Faces of those out of the Trash, share of their albums and Locations, memberships, the folder names of a restore; once committed, in a transaction of its own, the people whose covers it gives back. A move to a new folder takes its name before the assets |
| The Undo of a move (`undoMove`) | `lockTree`, its assets, those they hide, and the primaries of those that the move took out of a Stack; then, for the assets that go back to the Trash, what a recycle takes; then folder names and folders |
| The Undo of a folder's move (`FolderService.undoMove`) | `lockTree`, folder names, folders |
| The Undo of a folder's delete (`undoFolderDelete`) | `lockTree`, folder names, folders, then as the Undo of a recycle |
| Sort; Triage turned off (`endTriage`), whose assets are those in the Trash too | `lockTree`, assets, stats, the folders' flags, Locations, Categories |
| The Undo of a sort (`undoSort`) | `lockSequences`, `lockTree`, its assets, those they hide, and the primaries of those that the sort took out of a Stack; then stats, the folders' flags, the Locations with all others of their Categories, the Categories |
| Date shift and its Undo (`shiftDates`, `undoShift`) | its assets and those they hide |
| A Stack: made, changed, ended (`StackService`) | `lockTree`, its assets, in the Trash and Recoverable ones too (`lockStacks`) |
| Folder delete | `lockTree`, then as a recycle |
| Any operation on a whole search (`onMatching`) | `lockTree`, then as for a selection |
| Album or Location add, removal | share of the assets, memberships; a Location add then the Location and its Category |
| Album, Location or Category delete (`delete`) | its row, then its memberships; a Category's Locations before its row |
| The Undo of an add (`undoAdd`) | share of its assets, the album if the add made it, memberships. If the add took its Location into Browse: `lockTree`, share of its assets, the Location with all others of its Category, the Category, memberships |
| The Undo of a removal (`undoRemoval`) | share of its assets; share of the album or the Location or, if that is gone, share of the Location's Category, the row added again and, for a Location of Browse, its Category; then as an add |
| The Undo of an album's or a Location's delete (`undoDelete`) | share of its assets, in the Trash and Recoverable ones too, then as the Undo of a removal |
| The Undo of a Category's delete (`undoCategoryDelete`) | its Locations at the top level, then the Category added again. The other way round could deadlock with a rename of one of them to the Category's name, which holds the Location and waits for the name |
| Values in one Custom field or several: added, removed, cleared (`CustomFieldValueService.writeAll`) | the live assets with those they hide (`lockLiveStacks`), or one asset alone (`lockCompleted`), share of each field in ID order, the values, each with a share of its Preset by the foreign key, then the stamp and the Search documents of those assets. An add that may make new Presets takes the field `FOR NO KEY UPDATE` from the start, and the Presets before the values. With only a share, two adds of the same new value would both find no Preset, and the second would fail as a duplicate |
| The Undo of a change of values (`undoChange`) | its assets, share of its fields in ID order, then as the change of values |
| Custom field or Preset: a delete. Presets turned on or off (`CustomFieldService.lockedWithAssets`) | the assets that have a value in the field, or have the Preset, in any state (`lockInAnyState`), the field `FOR UPDATE`, its Presets and values, then the Search documents that hold or held the values. Under the field's lock no asset can get a value, so the assets are read again there, and the change is refused if one of them is not locked. Turning on many Presets also takes the lock of an `ANALYZE` on the table of Presets (`BaseDao.gatherStatistics`). It holds off no write of rows, only another change like this one, in any Library, until the commit. No deadlock comes of it, as this writer waits for no other lock after it |
| Custom field: the save of a whole form (`saveForm`) | as the row above, over all the assets that have a value in the field if Presets are turned on or off, else over those that have a Preset that it deletes. It writes a Preset's row more than once, which is safe: of the two rows that its foreign keys name, the field is already locked, and nothing locks the Library's |
| Custom field: several values to one (`setMultiple`); a rename | the field alone, `FOR UPDATE`. The change to one value writes no value, but has to keep every add out from its count to its commit. A rename writes a column of a unique index, for which PostgreSQL takes that lock anyway |
| Custom field: any other change. A Preset: added, changed, moved | the field `FOR NO KEY UPDATE`, which lets values be added meanwhile, then its Presets |
| Curation resolve | `lockSequences`, `lockTree`, the set with its Picks' Sequences and the assets it hides, stats, people, share of the albums and Locations of the frames it recycles, memberships |
| Curation recycle | `lockTree`, then as a recycle |
| Curation reopen | `lockSequences`, `lockTree`, the Picks with the frames it restores and their primaries, then as a restore |
| A purge's delete (`deletePurgedAsset`) | the marked asset with those that still name it as their primary, people, the pairs of those it deletes |
| Two people kept as different (`markAsDistinct`) | the two people, then the pair's row. Its undo (`unmarkAsDistinct`) locks neither |
| Edit: a save; a render's write | share of the saver (a save alone), the asset, the Edit |
| Edit: the revision that a render takes (`AssetEditDao.takeRev`) | the Edit alone |
| A Preview made after a Server restore (`PreviewService.make`) | the asset alone, once the image is stored |
| Images: the discard of those that a write stored and the database does not have (`AssetService.discardImages`, `FaceRecognitionService.discardImages`) | the asset alone, to wait for a commit still under way. An import's new Faces hold it by their keys alone, so the discard of their images takes it `FOR UPDATE` |
| An account's keyboard shortcuts: a change, a reset, Reset all | its account (`lockShortcuts`, `FOR NO KEY UPDATE`) |
| Login; logout | its account, then its sessions; a logout its session alone |
| Account write | active Admins, its target, its sessions where it ends them, the account's assets, its Watch folders, its External folders, and for a delete its Imports. A deactivation or a demotion locks those External folders whose pause it records in the External folder history in the statement that records it, before the pause writes them all |
| New Library; Setup | active Admins, then the grantees in one pass; Setup the `system` row before all. The rows of the new Library are nobody else's yet |
| The Backup page's save (`BackupService.save`) | `lockPaths`, the row of `backup` |
| Watch folder: add, edit | `lockPaths`, `lockTree` (with a destination), share of the editor, its row, its files |
| External folder: add, edit | `lockPaths`, `lockTree`, the name, share of the editor, its row, its top folder, its files |
| Either: a resume; a scan's pause for its owner | share of the editor; share of the owner; then its row |
| Either: a scan's `remember`, `retryFailed`, `forgetAbsent`, a Removal hold | its row, its files |
| Watch folder: removal | its row (`toDelete`), its Imports, then its files with the row |
| External assets: removal, the External folder's deletion included (`removeExternalAssets`) | `lockTree`, assets, stats, people, share of their albums and Locations, memberships, folders, the External folder's row, its files; once committed, in a transaction of its own, those still Recoverable assets that have a cover (`lockRecoverableAmong`), then the people whose covers move off their Faces (`moveCoversOffRecoverable`) |
| External assets: move (`placeExternalAssets`) | `lockTree`, assets, folder names, the files |
| External assets: a return as its file comes back (`ExternalReturns`, `returnExternalAsset`) | `lockTree`, the Recoverable asset, folder names, stats, people, the covers moved off its Faces, share of its albums and Locations, memberships, the External file; once committed, in a transaction of its own, the people whose covers it gives back |
| External assets: the end of the Recovery window, Purge now (`ExternalPurges`, `purgeRecoverable`) | `lockTree` for Purge now of a deleted External folder alone, the Recoverable assets (`lockRecoverableAmong`), then a deleted External folder's row (`lockRemoved`; Purge now writes it); once committed, the purge queue takes them. The daily job's repair of covers left on Recoverable assets: those assets (`lockRecoverableAmong`), then their people |
| External folder: a Restore (`restore`, `restoreExternalAssets`) | `lockPaths`, `lockTree`, the name, share of the editor, the Recoverable assets (`lockRecoverableAmong`), stats, people, the covers moved off their Faces, share of their albums and Locations, memberships, its folders, then its row (`lockRemoved`) and its files; once committed, in a transaction of its own, the people whose covers it gives back |
| External folder: delete of what is left of it (`finishRemovals`) | `lockTree`, its row, its Imports, its folders, then its files with the row |
| An entry of the External folder history (`ExternalHistory`), in the transaction of the change it records, after all that the change takes | share of the Library's row (`repository`), which nothing writes; then, for each file it adds, share of its entry. An entry reads the External folder's row and its top folder unlocked. The returns of a scan add to an entry that an earlier transaction committed |
| Sweep of spent folders (`FolderService.deleteSpent`) | `lockTree`, closed Imports, folders |
| Prune of the Import history (`deleteClosedBefore`) | closed Imports, with their files |
| Prune of the External folder history (`ExternalHistoryDao.prune`) | the entries past the Setting, with their files, in no order: nothing else locks an entry that old |

### Why the turns and the accounts come first

- A turn stands for rows that cannot be locked: one that is not there yet, or the folders of a delete, which only marks
  them. So what is given a folder as its destination (an Import as it is opened, a Watch folder's add or edit) takes the
  tree's turn before it reads that folder, and the sweep before it reads which folders are spent.
- A removal, a move, a return and a refresh of External assets take it before they read what they decide on, so an edit
  of the path, or the External folder's removal, is done or has not begun. The end of the Recovery windows takes none:
  its assets stay where they are, and a return locks one only while it is a Recoverable asset, so the second of the two
  finds the first done. Purge now of a deleted External folder takes it, as the deletion and the Restore do.
- A recycle but for Curation's, a purge, a date shift, a change of values in Custom fields and an album or Location add or
  removal take no turn for assets given by ID, but have the tree's on a whole search, as every operation on one does. Nor
  does the Undo of a date shift, of a change of values, or of an album or Location add, removal or delete, take one, except for an add that took its Location into Browse. Two Undos
  that bring back the same album meet at its insert, and the second then finds it there. What a recycle must then look for
  again is under **Stacks** (`docs/library-operations.md`).
- Whatever makes a folder or a Location triaged again takes the tree's turn, as a sort does. Without it, the check could
  read the asset of a sort under way as still triaged while the sort reads the Location as already in Browse, and the
  Location would end up triaged with a sorted asset in it.
- Folder names are locked only under the tree's turn, which one transaction has at a time. So several may be taken in
  any order, and after asset rows too, as a restore, a completion, and a move and a return of External assets do.
- A write that share-locks an account first waits for a write of that account or is waited for, never both.
- The active Admins' lock lets a share lock and a foreign key check through (`FOR NO KEY UPDATE`), so an Admin's import
  does not wait for another Admin's write of a third account. The target's `FOR UPDATE` does not.
- A creation locks its creator alone, and a change of one's own password that account alone, without the Admins. Setup
  may take the `system` row first, as no other transaction holds it beside another lock.

### Why assets are locked in one pass

- Recycle, move, sort, restore and purge take no `lockSequences`, so that turn holds off none of them. Each Sequence
  writer therefore locks all it writes in its one pass: an assignment its matches with every member a merge repoints, a
  resolve its set with its Picks' Sequences, a reopen its Picks with the frames it restores, the Undo of a sort its assets
  (**Locking** in `docs/sequences.md`).
- An account write reaches every asset of the account, one still importing and one marked for purging included, which no
  library operation sees. So a purge's delete and a discard lock their asset before the people of its Faces.

### The Imports

- Deleting a parent row clears a column of each of its Imports (`ON DELETE SET NULL`) in an order of the database's. So
  an account's delete (`lockDeliveredBy`) and a Watch folder's removal (`lockOfWatchFolder`) lock them in ID order
  first. Each holds the parent row for its delete by then, so no Import of it is opened in between. A removal that took
  its Imports before its row would deadlock with an account's delete, which passes the Watch folder on first.
- The delete of a removed External folder needs no such lock: each of its Imports went into its top folder, so
  `releaseDestinations` has them all locked by the time its row goes. Its files go after the Imports, against the table,
  which is safe: a scan writes a file beside an Import in progress alone, and the External folder is deleted only once
  it has none.
- The sweep reads every folder it will delete at once, so it takes their Imports in one pass. A pass for each level of a
  tree would break the order.
- A write of one Import in progress takes nothing after it but a file that it adds, which nobody can wait for yet, or a
  file of its Watch folder. A file that the Import has already is written first, as `ImportService.settle` does: the
  other way round it would deadlock with a completion.
- The prune alone takes an Import and then the files it has, and of closed Imports only, whose files are all settled.
- `closeInterrupted` writes many in no order, at startup alone, before there is another writer.

### The one exception

A completion (`completeImport`) locks its own asset before its turn (`lockSequences` or `lockTree`), and its burst's
frames after it, out of ID order. An account write takes all of these in ID order, so the completion share-locks the
asset's owner before everything: the one waits for the other at the account.

The asset before the turn is safe because a holder of a turn never waits on that row:

- The locking select of every library operation (`AssetDao.lockWhere`, `lockLiveFrames`) reads completed rows alone, and
  the completing row is not one until its commit.
- The share locks of an album or Location add or removal (`shareLockLive`) do not test completion. Under a turn they are
  taken on a search's matches, which are completed rows.
- The writers that do reach an unfinished row take no turn: an account write (`reassignOwner`,
  `rewriteImporterRecords`), an Edit save (`lockUnpurged`) and a discard (`lockUnfinished`).

So a new operation that holds a turn must not lock, or wait for, an unfinished asset.

A return of a Recoverable asset is the one writer under a turn that may wait for a row of an import: on PostgreSQL its
write of the asset back out of the Trash (`AssetDao.setReturned`) waits at `asset_01` for an import's insert of the same
content that has not committed. The insert takes no turn and waits for nothing that the return holds, so the wait ends
at its commit, and the return fails then, as the content is taken.

### A transaction writes a row once

On PostgreSQL a write of a row that the transaction has written already checks every foreign key of the row anew, each
with a `FOR KEY SHARE` lock on the row it names: the owner's account, the asset, the folder, the External folder. The
first write checks only a key it changes. So the second takes locks that the order puts before what the transaction
holds by then. A write of that account, a removal or a purge holds such a row `FOR UPDATE` while it waits for one of
this transaction's, and the two deadlock.

- Put all that changes of a row in one statement, as these do: a scan its directory's row, locked first and written last
  (`ScannedDirectoryDao.scanned`), and each file it remembers (`ScannedFileDao.changed`, `ExternalFileDao.foundAgain`);
  a move the folder, the way out of the Trash and the stamp (`AssetDao.moveTo`), and the Undo of a move or a sort
  everything that the change wrote to the row (`AssetDao.putBack`); a set stacked in Curation the primary and the
  Sequence (`AssetDao.setStackPrimaries`); a file failed before the pipeline (`ImportDao.addSettled`, not `addPending`
  and `fileSettled`); the end of a Removal hold (`ExternalFolderDao.settled`).
- What does not fit one statement may go in a transaction of its own, as a memory of a time to come does where the clock
  was set back (`ExternalMemory.remember`).
- Where a row must be written twice, share-lock first, in the order, every row its keys name that the transaction does
  not hold. A completion writes its asset again as it places it, so it share-locks the owner the row has by then, whom a
  delete of the importer may have made another Admin.
- An insert and then an update of the row is no such case: the insert's own checks hold those rows until the commit.

### Retried deadlocks

Only an import's completion and a refresh's run again as a deadlock's victim (`withTransactionRetryingDeadlocks`), with
a WARN for each retry. A failed import discards the asset and fails its file, so this is a safety net there, not a fix.
It works only as the outermost transaction, so a lock-order test, whose writers each have one of their own, still sees
the deadlock.

### Adding a lock

- Take the weakest lock that does: `BaseDao.forKeyShare` for a row you refer to (it waits for `FOR UPDATE` alone),
  `forNoKeyUpdate` for a write that leaves the key (foreign key checks pass it), `forUpdate` for a delete or to hold
  those off, `advisoryLock` for what has no row to lock.
- Lock several rows with `SELECT … ORDER BY id` and the lock, as a statement of its own (`ImportDao.lockInIdOrder`) or
  as the subquery of the write (`AssetDao.inIdOrder`, `LocationDao.clearTriaged`). PostgreSQL may run the subquery again
  for each row when it expects only a few, so the statement of its own is the safe choice.
- Decide on the rows as locked, not as read before. Where the set to lock has changed by then, give the locks back
  (`TransactionManager.undoingIf`) and take all of them again: more locks on top would be out of order.
- Test it with `contend` for two writers, `whileHolding` for an interleaving of three, `workWhileHolding` for a scan.
- Add it to the tables. A lock out of order needs what **The one exception** has: why no holder of the later lock ever
  waits on the earlier one.

## Write timeouts

A write has no time limit of its own. PostgreSQL's `lock_timeout` and `statement_timeout` are not set for one (the read
statement timeout is for reads alone), and on SQLite a writer queues for the one write connection up to
`db.sqlite.write_connection_timeout`, 10 minutes. So a write can commit long after its client has given up on it. One
transaction that deletes a Custom field, or turns its Presets on or off, can write the Search document of every asset with
a value in the field, and so can a change of values in a whole search. On SQLite every other write waits for it.

`TransactionManager.withTransactionWithin(limit)` gives up first, and then nothing is saved. The limit is one deadline
from the call, shared by the wait for a connection, every wait on a row or a turn, and the commit, however many there
are. It binds every statement of the transaction (`DeadlineConnection`), so a DAO does nothing for it.

- Only the outermost transaction has a limit. Joined to another, a bounded write is bounded as that one is.
- On SQLite the deadline ends the wait for the write connection and is checked before each statement and the commit, but
  a statement under way is not cut short. Keep the work of a bounded write small, as `MAX_SET_FRAMES` keeps Curation's.
- A limit run out is a `LibraryBusyException` (`LIBRARY_BUSY`: nothing was saved), which `answering` and `answeringJson`
  answer with a 409, apart from the 503 of a stop.
- Curation's three writes use `Const.Curation.WRITE_LIMIT` (45 s), under the modal's `Const.http.requestTimeoutMs` (60
  s, `static/js/constants.js`). Keep that margin when you change either.

## Thread handoffs

`RequestContext`'s values are `ThreadVariable`s, not `DynamicVariable`s: a thread started while one is set, a pooled one
included, inherits nothing. Until work on another thread binds them, reading the Library throws (`getRepository`) rather
than answer that of whichever request created the thread, and so does `getAccount`. The account, the Permissions and the
grants read directly are none, so a rule that reads them (`AssetRules`) refuses.

| Work | Binds |
|---|---|
| A pipeline stage, a purge's flows, an Edit render, a Preview made after a Server restore, and an Export's archive, which is written on the request's thread once the request's context is cleared | the `PipelineContext` it carries, through `PipelineUtils.withContext`: Library, account, Permissions and the grants these make |
| A scan of a Watch folder or an External folder | the same way: the Library alone up to the end of its walk, then its owner too (`ScanRun.asOwner`) |
| A startup or scheduled task (the prune of the Import history, the rounds of scans), a backup's read of the originals | each Library in turn, through `RepositoryService.forEachRepository` |
| The writers of Face images on an Object store (`ObjectStoreService.storeFaceImages`) | the Library alone. The caller waits for them all, also after one has failed |
| The wait between two tries of an upload (`FileStores.retrying`), on a virtual thread for each | nothing. Each try runs where the first did, and binds what it needs itself |
| The checks of the Libraries on an Object store (`Reachability`), four at a time for each | nothing: a check is given the Library's ID, and what listens to a change binds the Library itself. A thread that waits for a check waits on the Library's own monitor in `Reachability`, which is held neither during a request nor while the listeners are called |
| A delete that waits for the end of a backup's hold (`PurgePipelineService.onceReleased`), on the backup's thread | the caller's Library alone |
| The import status and progress actors, the WebSocket handlers | nothing, and they read none. The thread that sends an actor a message puts all it needs into it: a listener puts in the committed Import or its `Report`, a task's handle its `Report` (from the work's thread or, when its timer fires, one of the actor system's), and a handshake the socket's account and what it may see |

The database connection is a `ThreadVariable` too (`RequestContext.conn`), bound by `TransactionManager` alone, for as
long as the thread's outermost transaction lasts. So a thread started inside a transaction is outside it: it sees none
of the transaction's writes, and can wait for its locks.
