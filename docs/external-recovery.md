# External folders: recovery and history

What the Library keeps of an External asset that it removed, how that comes back, when it is purged, and the record of
all of it: **Recoverable asset**, **Recovery window** and **External folder history** (`CONTEXT.md`). What a scan
decides is gone, and why, is in [external-folders.md](external-folders.md). The dialogs of the history are under
**External folders in the explorer** (`docs/ui/explorer.md`).

## Do

- **Show no Recoverable asset, and write none**, but in the work that this guide names (**Who reads and writes one**). A
  new read of assets leaves out what is marked for purging, or reads by `getById`; a new write that names assets reads
  them by ID first, or leaves them out in its own statement. `RecoverableAssetTests` names every read that could show
  one and every write that could reach one: a new one joins its tables.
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
- **Record a change in the External folder history in the transaction of the change**, through `ExternalHistory`, after
  all that the change locks. Never update an entry (**The External folder history**).
- **Give every route of the history `@requireAdmin`**, and a 404 for an External folder that the Library never had or an
  entry that it does not have. The services ask nothing of who calls them.

## What a Recoverable asset is

The state of an asset marked for purging (**The purge queue**, `docs/library-operations.md`) with a flag: recycled,
`is_purged`, `recycled_at` as the time of its removal, and `asset.is_recoverable`. So every read and lock that leaves
out what is marked for purging leaves it out as it is, the Trash's included, and its content is free for another asset
(`asset_01`).

Beside the row, in other tables:

| Table | Holds | Goes |
|---|---|---|
| `recoverable_asset` | Where its file was: its External folder, path, size and volume, as the memory had them | With the flag, both ways; with the asset |
| `recoverable_membership` | The albums and Locations that its removal took it out of, and those of each asset in the Trash (`docs/library-operations.md`) | With the asset, or with the album or Location, so a return or a restore puts back those still there. The Undo of an album's or a Location's delete adds the row again (`MembershipDao.keepAssets`) |
| `recoverable_cover` | Each cover moved off one of its Faces: the Person, the Face, and the cover they were given or none; and those of each asset in the Trash (`docs/faces.md`) | When it comes back or leaves the Trash; with the Person or either Face |

Its Faces are recycled with it and stay, with their people, and so do its Edit and Search document, and its Preview,
edited images and face images in the store, until the purge queue takes it.

A removal keeps the places (`ExternalFileDao.keepPlaces`) before its caller forgets the files. The External folder
suites check the flag against the rows after each kind of change (`unheld`): a new one joins them.

## Who reads and writes one

A read by ID does not find one (`AssetDao.getById`, `getByIds`, `FaceDao.getById`), so whatever a request names is a 404
or is left out. A route that serves what is stored of an asset without reading it asks
`AssetService.requireNotMarkedForPurging`. The work that goes on with one reads it by `getIncludingRecoverable`,
`queryAll` or a statement of its own.

| Writer | Does |
|---|---|
| A removal (`ExternalAssetService.removeExternalAssets`) | Makes it one, with what is kept of it |
| A return (`ExternalReturns`, `returnExternalAsset`) | Locks it while it is one and brings it back |
| A Restore (`restoreExternalAssets`) | Locks those that the deletion took and brings them back |
| The end of the window and Purge now (`ExternalPurges`, `purgeRecoverable`) | Lock them so and clear the flag, for the purge queue (`endRecovery`) |
| The daily job's repair of covers | Locks them so, and moves covers off their Faces |
| An account write | Rewrites the owner and importer record of every asset of the account (`reassignOwner`, `rewriteImporterRecords`) |
| A merge of people | Moves its Faces to the destination with the Person's others, as for a Face in the Trash |
| A change of a Stack (`StackService`) | Locks it with the primary that it names (`lockStacks`), and has it name the new one |
| A delete of a Custom field or a Preset (`CustomFieldService.delete`, `saveForm`) | Counts it among the assets that the delete is confirmed for, locks it with them (`lockInAnyState`) and deletes its values, which would come back with it |
| Presets turned on or off for a Custom field (`CustomFieldService.saveForm`) | Locks it so, and has its values name their Presets, or hold them as its own. A Preset that it has is not among the unused ones, which have to be confirmed to turn Presets off |

The purge queue leaves one alone: neither a start nor the daily job queues it (`getPurgePending`), its first stage drops
it before a cover moves or a file goes, and its last locks no row of one (`lockPurged`).

## A removal

What a scan removes unasked, what an Admin removes on a Removal hold, and the deletion of the External folder all go
through `removeExternalAssets`: one transaction under the tree's turn, with one statement for each table however many
assets. Keep it so: everything that sorts, moves or imports waits meanwhile. `LiveAssets.leave` has the steps in their
order.

**The covers move off in a transaction of their own once the outermost transaction has committed**
(`PersonService.moveCoversOffRecoverable`): the removal writes those people's counts, and a second write of their rows
would break **A transaction writes a row once** (`docs/concurrency.md`). Each move is kept in `recoverable_cover`, as
nothing tells a cover that a user chose from one picked for them. A failure is logged at ERROR and the removal stands;
the daily job moves off what a failure or a crash left (`PersonDao.coveredRecoverable`).

## A return

Before a scan offers a new file to the import, it asks whose file it is among the Recoverable assets of its own External
folder (`ExternalReturns.Recoverables`): by content first, the checksum that the asset was made from; then by the file
name (`NameKey`) and the picture. The picture alone is no proof: the frames of a burst can share it. Where more than one
asset fits either way, none comes back. The return cannot wait for the import's completion: by then a new asset has the
content.

The return (`ExternalReturns.take`) is a transaction of its own, as a completion is:

1. Before it, the file is asked to be as the walk found it (`requireAsRead`).
2. The tree's turn and the External folder open for files (`requireOpenFor`), then the asset, locked while it is a
   Recoverable asset. The scan's read of them is a snapshot, so this asks again.
3. The contents that it would have must be free: the one it was made from, and for a return by picture the file's, which
   nothing else checks, as `asset_01` guards only the content that the asset keeps.
4. `ExternalAssetService.returnExternalAsset`: the folder that mirrors the file's directory, then `LiveAssets.rejoin`.
5. The file becomes its original (`ExternalOriginals.linkReturned`): `indexed` after a return by content; after one by
   picture `changed` with its own content and as the same picture, so the scans refresh the asset from it as from any
   rewritten file (**A file that was rewritten**, `docs/external-folders.md`).
6. Its file joins the scan's entry of the history.

Once it has committed, the covers come back (**Covers and people with no Face**, `docs/faces.md`) and an Edit that did
not render is queued again.

**What brings none back** is `ExternalReturns.Why`, each written to the scan's entry with the assets it names, and the
file is offered to the import as any new file. Where another live asset has the content, the file is a `duplicate`, read
again once the content is free (`rereadFreed`), which holds up the purge. An import takes no turn, so the return's write
waits at `asset_01` for one of the asset's content and fails at its commit (**The one exception**,
`docs/concurrency.md`).

A file that cannot be compared, as the stored Preview of a Video of its name cannot be read, is left for a later scan
with no attempt counted. Never offer it to the import, which would claim the content of an asset that may be the file's.

A file that was renamed and rewritten both, or that went to another External folder, is a new asset, and nothing records
the Recoverable asset that it may be. That and the gap of a return by picture, beside an import of the file's new
content that has not committed, are in the [Data safety backlog](READINESS.md#data-safety).

## The end of the window

A window ends on its date: `recycled_at` and the Setting's days, in UTC (`RecoveryWindow`). A change of the Setting
moves the end of every window, also of an asset removed before it. A deleted External folder has one too, from its
`removed_at`.

The daily job purges what has ended (`ExternalFolderService.endRecoveryWindows`), and a start does once each scan of its
first round has ended (**Startup**, `docs/runtime.md`): until a scan of this server has walked a directory, a file may
have come back to it unseen. **It waits while the file may still be there unseen** (`WindowOpen`), asked in this order:

| Of the External folder (`ExternalPurges.whyOpen`) | Of the asset (`Losses.whyOpen`, over what the last walk left remembered) |
|---|---|
| Paused, Unavailable, on a Removal hold, on an edited path not proven yet | The volume that had the file is away, has none of its files, or is below another one |
| No walk since the last gap in its scans (`ExternalMemory.isWalkedSinceGap`), or none since the window ended (`last_scan_at`) | A directory that may have it cannot be looked into |
| | A file there that the next scans read again may bring it back: of its content, or of its name, while neither content is taken |
| | A file of its content's size or of its name, found within a day, is not read yet |

- A deleted External folder is scanned no more, so its assets are purged by the clock alone.
- An empty directory is Unavailable while any asset of it is recoverable (**Scans**, `docs/external-folders.md`). So one
  emptied on purpose stays so until an Admin purges its assets now.

One transaction for each External folder locks its Recoverable assets that are to go, in ID order, then reads its row
again, and purges nothing unless that is as first read. A deleted one's row is locked there (`lockRemoved`) and must
have the same `removed_at`, as a Restore writes it after its assets. The row of a live one is not locked, so that a
scan's walk does not wait: what changed since is decided on by the next run.

## Purge now

An Admin purges at once, whatever holds the purge up and whatever the directory has (`PurgeNowTarget`): one file's
asset, what an entry of the history keeps recoverable, or a deleted External folder with all of its. The entry of a
deletion stands for the deleted External folder while that deletion stands.

- **It is held to what the Admin was shown.** `toPurgeNow` answers `bound`, a digest of the assets' IDs, and
  `purgeNow(target, bound)` refuses the whole where the assets it locks are not those (`PURGE_NOW_CHANGED`).
- **An External folder whose row is gone is refused as purged already where the history names its deletion**
  (`ExternalHistory.noRowOf`), so that an Admin who acted on a page read before is told why. Any other that the Library
  does not have is a `NotFoundException`.
- The locks are those of the end of the window, but the purge of a deleted External folder is decided on under the
  tree's turn, taken first, as by its deletion and its Restore. Its row is marked `is_purged` in the transaction, and
  `finishRemovals` deletes it once the purge queue has taken its assets, or at once where it has none.

## Deletion and Restore

`ExternalFolderService.remove` deletes an External folder, as an Admin asks, so neither a Removal hold nor an
unavailable directory stands in the way. It is a removal of every live asset, with one time for the folder and its
assets, that sends its folders to the Trash, where no list of folders has one. **It forgets no file**: its memory is how
a Restore knows what the deletion took, and what its entry lists.

From the commit on, only an Admin's routes of the history and the daily job find it (`getIncludingDeleted`,
`findRemoved`). Its name is free, and its path for another External folder of the Library. **Until its row goes it is
among `everywhere()`**, so its path is not free for a Watch folder of any Library, and no Watch folder deletes a file of
its directory (**Beside an External folder**, `docs/watch-folders.md`). After that nothing protects the directory, and
nothing should.

**Its row waits for its window, then follows the purge.** `ExternalFolderDao.cleared` takes one with no asset, no Import
open, and its own window ended or `is_purged`. `finishRemovals` deletes each with its folders and memory (**Tables and
folders**, `docs/external-folders.md`), and asks again once it holds the row (`isCleared`), as a Restore, or a Setting
raised since, may have come first. Each round of scans asks it too, so the next start finishes what a stop cut off.

**A Restore** (`restore`) is an Admin's, within the window, from the entry of the deletion. It brings back what was, and
no more:

- The assets that the deletion took, by `recoverableRemembered`, in their folders, which come back with the top folder
  under its name (`FolderService.restoreExternal`). Those that scans removed before stay Recoverable assets.
- Its Removal hold, an Admin's pause and an unproven path, as they were. If its owner can no longer own it, the Admin
  who restores it takes it over, and a pause made for that owner ends, as after a resume. An Admin's pause has no
  status reason, which is how the two are told apart, so a demotion or a deactivation of the owner must write none over it.
- Its memory is as old as the deletion, so the first walk counts anew for every file that is gone (`countAnew`; **What
  counts as gone**, `docs/external-folders.md`). Do not mark the path unproven: after weeks some files are surely gone,
  so it would never prove itself.
- One whose content another asset has now stays a Recoverable asset, its file a `duplicate`, and comes back once the
  content is free. The answer and the entry name each with the holder.

It is refused once its window has ended, even if not purged yet, after Purge now, and where it is not deleted
(`IllegalOperationException`). So it is where another holds its path or its name, as an add would be (a
`ValidationException` by field). A drive that is away refuses nothing. An import of a content it brings back whose
insert has not committed refuses the whole of it (`LiveAssets.rejoin`). Its locks are an add's, then the assets, then
the row (`lockRemoved`), where the window is asked again: the daily job takes the row after the assets too, so of the
two the second finds the first done.

## The External folder history

`external_history` has an entry for each change, `external_history_file` its files. Neither has a key to the External
folder, an asset or an account, so both outlive them; an entry keeps the folder's name and path as the change left them,
and who acted as an `AccountSnapshot`, none for a scan and the daily job.

- **Append-only.** A trigger refuses any update of either (**A new table or column**, `docs/database.md`). What became
  of a file is worked out as it is shown, from its asset as it is now and the entries after its own that name it.
- **Written in the transaction of its change**, so a change that rolls back records nothing, and one whose record fails
  is not made. The one entry written in parts is a scan's returns: the first file that may be a Recoverable asset's
  opens it, and each after that is added in its own transaction.
- **A reason is the case name of the enum that decided it**, with its fields as parameters (`ExternalHistoryReason.of`):
  `HoldReason`, `WindowOpen`, `ExternalReturns.Why`, `Losses.Kept`, `ExternalHistoryCause`. Renaming a case leaves the
  stored entries with the old name, which the page shows as stored (`includes/external_history_reason`): give a new case
  its words there.
- **The reads** go by the page, each from after the last of the page before, with no cap, and cost what they show, by
  the order of an index. Bind each end of `created_at` once, by the tighter of the filter's day and the cursor or the
  entry read through, as SQLite seeks by one bound at each end.
- **The prune** (`ExternalHistory.prune`), daily and at a start, deletes entries older than
  `external_folder.history_days`, but never one with a file whose asset is still a Recoverable asset, nor a deletion
  while its External folder has one. The history keeps account emails and file names until then (`docs/READINESS.md`).

## The Settings

`external_folder.recovery_days` and `external_folder.history_days` (0 keeps the history forever) are both Live. A
`CrossRule` keeps the history at 0 or at least the window, so a test that raises the window past the default of the
history raises the history too, or sets it to 0.
