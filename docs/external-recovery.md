# External folders: recovery and history

What the Library keeps of an External asset that it removed, how that comes back, when it is purged, and the record of
all of it: **Recoverable asset**, **Recovery window** and **External folder history** (`CONTEXT.md`). Read this before
you change `ExternalReturns`, `ExternalPurges` or `ExternalHistory` in `service/scan/`, the deletion, Restore or Purge
now of an External folder (`ExternalFolderService.remove`, `restore`, `purgeNow`, `finishRemovals`), the
`ExternalAssetService` and `PurgeService` methods named below, the tables `recoverable_*` and `external_history*`, or
any read or write that could reach a Recoverable asset.

What a scan decides is gone, and why, is in [external-folders.md](external-folders.md); the dialogs of the history are
under **External folders in the explorer** (`docs/ui/explorer.md`), and their words in `docs/ui/user-facing-messages.md`.

## Do

- **Show no Recoverable asset, and write none**, but in the work that this guide names (**Who reads and writes one**).
  A new read of assets leaves out what is marked for purging, or reads by `getById`; a new write that names assets
  reads them by ID first, or leaves them out in its own statement. `RecoverableAssetTests` names every read that could
  show one and every write that could reach one: a new one joins its tables.
- **Write the flag and the row of where the file was in one transaction**, both ways: `is_recoverable` and
  `recoverable_asset` are tied by code alone (**What a Recoverable asset is**).
- **Lock a Recoverable asset only while it is one**, by `AssetDao.lockRecoverable` or `lockRecoverableAmong`, which ask
  the flag again under the lock, and take it out of that state in one write of its row. So an asset either comes back or
  is purged, never both.
- **Hand a Recoverable asset to the purge queue only once its flag is cleared and committed**
  (`PurgeService.purgeRecoverable`). The queue drops one that still has it.
- **Count a window by `RecoveryWindow` alone**, from the Setting as it is now.
- **Hold up the purge, never the window, where the file may still be there unseen**: a new reason is a case of
  `WindowOpen`, asked in `ExternalPurges.whyOpen` or `Losses.whyOpen`, and it has to end by itself or by what an Admin
  does, or it keeps the asset for good.
- **Bring back what a deletion took by the files that its External folder still remembers**
  (`ExternalFileDao.recoverableRemembered`), never by `recycled_at`, which two removals may share.
- **Record a change in the External folder history in the transaction of the change**, through `ExternalHistory`,
  after all that the change locks. Never update an entry, and store a reason as the case of the enum that decided it
  (`ExternalHistoryReason.of`) (**The External folder history**).
- **Give every route of the history `@requireAdmin`**, a 404 for an External folder that the Library never had or an
  entry that it does not have, and a row in the table of routes of `ExternalFolderControllerTests`, which fails on one it
  lacks. The services ask nothing of who calls them.

## What a Recoverable asset is

The state of an asset marked for purging (**The purge queue**, `docs/library-operations.md`) with a flag: recycled,
`is_purged`, `recycled_at` as the time of its removal, and `asset.is_recoverable`. So every read and lock that leaves
out what is marked for purging leaves it out as it is, the Trash's included, and its content is free for another asset
(`asset_01`). A `CHECK` lets only an External asset in that state have the flag (**Schema guards**, `docs/database.md`).

Beside the row, in other tables:

| Table | Holds | Goes |
|---|---|---|
| `recoverable_asset` | Where its file was: its External folder, path, size and volume, as the memory had them | With the flag, both ways; with the asset |
| `recoverable_membership` | The albums and Locations that its removal took it out of, and those of each asset in the Trash (`docs/library-operations.md`) | With the asset, or with the album or Location, so a return or a restore puts back those still there. The Undo of an album's or a Location's delete adds the row again (`MembershipDao.keepAssets`) |
| `recoverable_cover` | Each cover moved off one of its Faces: the Person, the Face, and the cover they were given or none; and those of each asset in the Trash (`docs/faces.md`) | When it comes back or leaves the Trash; with the Person or either Face |

Its Faces are recycled with it and stay, with their people, and so do its Edit and Search document,
and its Preview, edited images and face images in the store, until the purge queue takes it.

- **The flag and its `recoverable_asset` row are written together.** A removal sets one (`AssetDao.setRemoved`, with
  the trash state in the same statement) and inserts the other (`ExternalFileDao.keepPlaces`, before its caller forgets
  the files); a return, a Restore and the end of the window clear the flag (`setReturned`, `setRestored`, `endRecovery`)
  and delete the row (`dropPlaces`). The External folder suites check both ways after each kind of change (`unheld`).
- The index of that table by External folder (`recoverable_asset_01`) is how a scan, the daily job and Purge now find
  the Recoverable assets of one, and `hasRecoverable` asks it before anything else is read.

## Who reads and writes one

A read by ID does not find one (`AssetDao.getById`, `getByIds`, `FaceDao.getById`): its ID is answered as an unknown
one, so whatever a request names is a 404 or is left out. A route that serves what is stored of an asset without
reading it asks `AssetService.requireNotMarkedForPurging`. The work that goes on with one reads it by
`getIncludingRecoverable`, `queryAll` or a statement of its own.

| Writer | Does |
|---|---|
| A removal (`ExternalAssetService.removeExternalAssets`) | Makes it one, with what is kept of it |
| A return (`ExternalReturns`, `returnExternalAsset`) | Locks it while it is one (`lockRecoverable`) and brings it back |
| A Restore (`restoreExternalAssets`) | Locks those that the deletion took (`lockRecoverableAmong`) and brings them back |
| The end of the window and Purge now (`ExternalPurges`, `purgeRecoverable`) | Lock them so and clear the flag, for the purge queue (`endRecovery`) |
| The daily job's repair of covers | Locks them so, and moves covers off their Faces |
| An account write | Rewrites the owner and importer record of every asset of the account (`reassignOwner`, `rewriteImporterRecords`) |
| A merge of people | Moves its Faces to the destination with the Person's others, as for a Face in the Trash |
| A delete of a Custom field or a Preset (`CustomFieldService.delete`, `deletePreset`, `saveForm`) | Counts it among the assets that the delete is confirmed for, locks it with them (`lockInAnyState`) and deletes its values, which would come back with it |
| Presets turned on or off for a Custom field (`CustomFieldService.turnPresetsOn`, `turnPresetsOff`, `saveForm`) | Locks it so, and has its values name their Presets, or hold them as its own. A Preset that it has is not among the unused ones, which have to be confirmed to turn Presets off |

The purge queue leaves one alone: neither a start nor the daily job queues it (`getPurgePending`), its first stage
drops it before a cover moves or a file goes, and its last locks no row of one (`lockPurged`).

## A removal

Every removal goes through the window: what a scan removes unasked, what an Admin removes on a Removal hold, and the
deletion of the External folder. The limit and the hold's rules come before it, unchanged.

- `removeExternalAssets` writes all of it in one transaction under the tree's turn, one statement for each table
  however many assets. `LiveAssets.leave` writes the rows, the stats, the Faces out of their people's counts, the
  memberships kept and taken out, and the places kept. Then comes the caller's `after`, which forgets the files of a
  scan's removal or marks the External folder deleted, and writes the entry of the history. The removal queues
  nothing. The Scaladoc of `removeExternalAssets` has what 100,000 assets cost.
- **The covers move off in a transaction of their own once the outermost transaction has committed**
  (`PersonService.moveCoversOffRecoverable`), each move kept in `recoverable_cover`: the removal writes those people's
  counts, and a second write of their rows would break **A transaction writes a row once** (`docs/concurrency.md`). One
  statement finds every Person's next cover and one batch writes them (`PersonDao.coverMoves`), as a removal may take
  those of thousands of people. An asset that a Restore brought back in between is none to move covers off. A failure is
  logged at ERROR and the removal stands; the daily job moves off what a failure or a crash left
  (`PersonDao.coveredRecoverable`).
- An Edit render left pending ends `Waiting`, and the return queues it again (`EditRenderService.enqueueUnrendered`).

## A return

A scan reads each new file (step 5 of **Scans**, `docs/external-folders.md`), and before it offers one to the import
it asks whose file it is among the Recoverable assets of its own External folder (`ExternalReturns.Recoverables`): read
once a scan, on its first look, by the index and only the columns that tell a file, and not at all where there is
none. By content first, the checksum that the asset was made from; then by the file name (`NameKey`) and the picture
(`AssetService.picturesOf`, the test of a rewritten file), so the file is decoded only where an asset has its name.
The picture alone is no proof: the frames of a burst can share it. More than one asset either way and none comes back.

The return (`ExternalReturns.take`) is a transaction of its own, as a completion is:

1. Before it, the file is asked to be as the walk found it (`requireAsRead`).
2. The tree's turn and the External folder open for files (`requireOpenFor`), then the asset, locked while it is a
   Recoverable asset. The scan's read of them is a snapshot, so this asks again.
3. The contents that it would have must be free: the one it was made from, and for a return by picture the file's.
4. `ExternalAssetService.returnExternalAsset`: the folder that mirrors the file's directory, then `LiveAssets.rejoin`,
   which asks again whether the content it was made from is free and brings the asset back among the live ones, its row
   written once (`setReturned`).
5. The file becomes its original (`ExternalOriginals.linkReturned`): `indexed` after a return by content; after one by
   picture `changed` with its own content and as the same picture, so the scans refresh the asset from it as from any
   rewritten file (**A file that was rewritten**, `docs/external-folders.md`).
6. Its file joins the scan's entry of the history.

Once it has committed, the covers come back (**The covers**) and an Edit that did not render is queued again. No Import
file is written, as for a moved file.

**What brings none back** (`ExternalReturns.Why`), each written to the scan's entry with the assets it names, and the
file offered to the import as any new file:

- `Several`: more than one Recoverable asset of the External folder has its content, or its name and picture.
- `ContentTaken`: another live asset has a content that it would have, whatever has it (a copy that this or another
  External folder indexed, an upload). The file is then a `duplicate` of that asset, read again once the content is
  free (`rereadFreed`), which holds up the purge (**The end of the window**); or a new asset, where only the content
  that the asset was made from is taken.
- `ImportedMeanwhile`: an import of the content it was made from committed as it came back. The import's insert takes no
  turn, so the return's write waits at `asset_01` for it and fails at its commit (**The one exception**,
  `docs/concurrency.md`).
- `NoLongerRecoverable`: it came back with another file of the scan, or was purged meanwhile.

A file that cannot be compared, as the stored Preview of a Video of its name cannot be read, is neither returned nor
offered: it is left for a later scan, with no attempt counted, and the scan goes on with the next file.

The [Data safety backlog](READINESS.md#data-safety) records two limits:

- A file that went to another External folder is a new asset there, and nothing records the Recoverable asset that it
  may be: a scan looks among its own External folder's alone, and no index finds those of a Library by content.
- A return by picture asks only that the file's new content be free, not that no import of it is under way. An
  import of that content whose insert has not committed is not caught by `asset_01`, as the asset keeps its old content
  until it is refreshed. The two then commit, and the refresh takes the file as an original rewritten with another
  asset's content: the returned asset keeps the content it was made from, and the new asset has the file's.

Nor does a file come back that was renamed and rewritten both, another frame with an asset's picture under another
name, an upload, or a Watch folder's file: each is a new asset, and one with an asset's content then holds it.

## The end of the window

A window ends on its date: `recycled_at` and the Setting's days, in UTC (`RecoveryWindow`). It is counted by the
Setting as it is now, so a change moves the end of every window, also of an asset removed before it. A deleted
External folder has one too, from its `removed_at`.

The daily job purges what has ended (`ExternalFolderService.endRecoveryWindows`, after the sweep of spent folders), and
a start does once each scan of its first round has ended (**Startup**, `docs/runtime.md`): until a scan of this server
has walked a directory, a file may have come back to it unseen. **It waits while the file may still be there unseen**
(`WindowOpen`), asked in this order:

| Of the External folder (`ExternalPurges.whyOpen`) | Of the asset (`Losses.whyOpen`, over what the last walk left remembered) |
|---|---|
| Paused, Unavailable, on a Removal hold, on an edited path not proven yet | The volume that had the file is away, has none of its files, or is below another one |
| No walk since the last gap in its scans (`ExternalMemory.isWalkedSinceGap`), or none since the window ended (`last_scan_at`) | A directory that may have it cannot be looked into |
| | A file there that the next scans read again may bring it back: of its content, or of its name, while neither content is taken |
| | A file of its content's size or of its name, found within a day, is not read yet |

- A deleted External folder is scanned no more, so its assets are purged by the clock alone.
- An empty directory is Unavailable while any asset of it is recoverable (`ExternalFileDao.hasOriginals`), as a mount
  point looks so while its drive is away. So one emptied on purpose stays so until an Admin purges its assets now.
- Each reason ends by itself or by an Admin. `ExternalPurges.heldOpen` answers them for the assets of a page of the
  history, which shows why one that has ended is still there.

One transaction for each External folder: its Recoverable assets that are to go, locked as such in ID order, then its
row read again, and nothing purged unless it is as first read; a deleted one's row is locked there (`lockRemoved`) and
must have the same `removed_at`, as a Restore writes it after its assets. Then `purgeRecoverable` clears the flags and
the places, the history gets one entry for the folder, and the purge queue takes them after the commit, its first stage
moving the covers off as for any purge. The row of a live External folder is not locked, so a scan's walk does not
wait: what changed since is decided on by the next run.

## Purge now

An Admin purges at once, whatever holds the purge up and whatever the directory has (`PurgeNowTarget`): one file's
asset, what an entry of the history keeps recoverable, or a deleted External folder with all of its. An entry is
resolved before the transaction, as no entry changes; the entry of a deletion stands for the deleted External folder
while that deletion stands.

- **It is held to what the Admin was shown.** `toPurgeNow` reads, from one snapshot, the work that goes with the
  assets (`AssetDao.getWork`, which counts the albums and Locations kept aside), until when the last could come back,
  and `bound`, a digest of their IDs. `purgeNow(target, bound)` refuses the whole where the assets it locks are not
  those (`PURGE_NOW_CHANGED`).
- Refused too: where none is a Recoverable asset any more (`RECOVERABLE_GONE`), and for a deleted one, where it was
  restored (`EXTERNAL_FOLDER_RESTORED`) or purged already (`EXTERNAL_FOLDER_PURGED`). So is any target once its External
  folder's row is gone where the history names its deletion (`ExternalHistory.noRowOf`): the row goes only after a
  purge, and an Admin who acted on a page of the history read before is told why. An External folder that the Library
  never had, or an entry that it does not have, is a `NotFoundException`.
- The locks are the end of the window's, but a deleted External folder's is decided on under the tree's turn, taken
  first, which its deletion and its Restore take. Its row is marked `is_purged` in the transaction, and
  `finishRemovals` deletes it once the purge queue has taken its assets, or at once where it has none.

## Deletion and Restore

`ExternalFolderService.remove` is a removal of every live asset of the External folder, at one time for the folder and
its assets: `after` marks it removed with that time (`setRemoved`; `removed_at` with `is_removed`, a `CHECK`), sends its
folders to the Trash, where no list of folders has one, and writes its entry, which counts the assets and lists no
file. **It forgets no file**: its memory is how a Restore knows what the deletion took, and what its entry lists.

From the commit on, only an Admin's routes of the history and the daily job find it (`getIncludingDeleted`,
`findRemoved`). Its name is free, and its path for another External folder of the Library, but not for a Watch folder
of any: it is among `everywhere()` until its row goes (**Beside an External folder**, `docs/watch-folders.md`).

**Its row waits for its window, then follows the purge.** `ExternalFolderDao.cleared` takes one with no asset, no
Import open, and its own window ended or `is_purged`. `finishRemovals` deletes each, and asks again once it holds the
row (`isCleared`), as a Restore, or a Setting raised since, may have come first. It runs after each purge of an
External asset, by the daily job, by each round of scans and after Purge now of a deleted one. One whose asset cannot
be purged waits alone.

**A Restore** (`restore`) is an Admin's, within the window, from the entry of the deletion, as is its Purge now. The
History of the root folder reaches that entry where the Library has no External folder left. A Restore brings back
what was, and no more:

- The assets that the deletion took, whole, by `recoverableRemembered`, in their folders, which come back with the top
  folder under its name (`FolderService.restoreExternal`); one statement for each table however many. Those that scans
  removed before stay Recoverable assets.
- Its Removal hold, an Admin's pause and an unproven path, as they were. A pause for an owner who can own it no longer
  ends, and the Admin owns it, as after a resume. An Admin's pause has no status reason, which is how the two are told
  apart, so a demotion or a deactivation of the owner writes none over it. A scan starts once the Restore has committed,
  unless the External folder is paused. It counts as asked for (**A scan**, `docs/progress.md`).
- Its memory is as old as the deletion, so the first walk counts anew for every file that is gone (`countAnew`;
  **What counts as gone**, `docs/external-folders.md`). The path is not marked unproven: after weeks some files are
  surely gone, so it would never prove itself.
- One whose content another asset has now stays a Recoverable asset, its file a `duplicate`, and comes back once the
  content is free. The answer and the entry name each with the holder.

It is refused where its window has ended, though the daily job may not have purged it yet, after Purge now, its row gone
since or not, and where it is not deleted (`IllegalOperationException`); and where another holds its path or its name as
an add would refuse them (a `ValidationException` by field): the path by `PathRules.overlap` against the app's own
directories, the Watch folders and the Library's live External folders; the name by a live or Triaged holder at the top
level, while a recycled one moves aside. A drive that is away refuses nothing. An import of a content it brings back
whose insert has not committed refuses the whole of it (`LiveAssets.rejoin`). Its locks are an add's,
then the assets, then the row (`lockRemoved`), where the window is asked again: the daily job takes the row after the
assets too, so of the two the second finds the first done.

## The covers

No cover rests on a Face of a Recoverable asset, as on none in the Trash (**Covers and people with no Face**,
`docs/faces.md`): it would show a hidden asset on the People tab. Each move off is kept: nothing tells a cover that a
user chose from one picked for them.

- Off: after the removal commits, in a transaction of its own (**A removal**).
- Back: after a return or a Restore commits, in a transaction of its own (`PersonService.restoreCovers`), where the
  Person still has the cover they were given, or none, and the Face is still theirs on an asset outside the Trash.
  Best effort: a failure or a crash leaves the cover that the move gave.
- At the end of the window the purge queue moves them off as for any purge, and the kept rows go by cascade.

What a Person counts meanwhile is under **The count of a Person** (`docs/faces.md`).

## The External folder history

`external_history` has an entry for each change, `external_history_file` its files, with a reason each where the kind
does not say it. Neither has a key to the External folder, an asset or an account, so both outlive them; an entry keeps
the folder's name and path as the change left them, and who acted as an `AccountSnapshot`, none for a scan and the
daily job. They go with the Library.

- **Append-only.** A trigger refuses any update of either (**A new table or column**, `docs/database.md`). What became
  of a file is read as it is shown, from its asset as it is now (`AssetDao.standingOf`) and the entries after its own
  that name it; the counts of an entry's files are counted as it is read.
- **Written in the transaction of its change**, after all that the change locks, so a change that rolls back records
  nothing, and one whose record fails is not made. An entry is one statement, and so are 50,000 of its files: all in one
  would be more JSON than PostgreSQL takes in a value, from about a million on. The one entry written in parts is a
  scan's returns: the first file that may be a Recoverable asset's opens it, and each after that is added in its own
  transaction.
- **Its writers** are named by `ExternalHistoryKind`, one case each. The pause of a demoted or deactivated owner's
  External folders is recorded in the account write, by one statement across Libraries (`ExternalHistory.pausedFor`).
- **A reason is the case name of the enum that decided it**, with its fields as parameters (`ExternalHistoryReason.of`):
  `HoldReason`, `WindowOpen`, `ExternalReturns.Why`, `Losses.Kept`, `ExternalHistoryCause`. Renaming a case leaves the
  stored entries with the old name, which the page shows as stored (`includes/external_history_reason`): give a new
  case its words there.
- **The reads** go by the page, each from after the last of the page before, with no cap, and cost what they show, by
  the order of an index: the entries 500 at a time newest first, by `(created_at, id)`, of an External folder by
  `external_history_02` or of the whole Library by `external_history_01`, and an entry's files 50 at a time by path, so
  that one file's Purge now is on some page. A filter (`ExternalHistoryFilter`) narrows the entries to kinds, tested on
  the rows read, so a page of rare kinds reads past the others, and to whole days of the server's time zone, as
  search's Date Imported (`DateRange.boundsIn`), on the bare `created_at`: each end of it is bound once, by the tighter
  of the range's day and the cursor or the entry read through, as SQLite seeks by one bound at each end. Purge now and
  Restore come back with a read through their entry: the entry by its key, then every entry that the filter keeps from
  the newest down to it, in one statement. The entry of a deletion has the files that the deleted External folder
  remembers while its window runs.
- **The prune** (`ExternalHistory.prune`), daily and at a start, deletes entries older than
  `external_folder.history_days`, with their files, one statement for each Library: never one with a file whose asset
  is still a Recoverable asset, nor a deletion while its External folder has one. It keeps account emails and file names
  until then (`docs/READINESS.md`).

## The Settings

`external_folder.recovery_days` (30 to 365, 30 by default) and `external_folder.history_days` (90 by default; 0 keeps
the history forever), both Live. A `CrossRule` keeps the history at 0 or at least the window, reported on the field
whose value the save changed (**Settings**, `docs/runtime.md`): a test that raises the window past 90 raises the history
too, or sets it to 0.
