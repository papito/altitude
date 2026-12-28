# External folders: recovery and history

**Recoverable asset**, **Recovery window** and **External folder history** are defined in `CONTEXT.md`. Scans and what
they remove: [external-folders.md](external-folders.md). The history dialogs: **External folders in the explorer**
(`docs/ui/explorer.md`).

## Do

- **Show no Recoverable asset, and write none**, but as in **Who reads and writes one**. A new read of assets leaves out
  what is marked for purging, or reads by `getById`. A new write reads the assets it names by ID first, or leaves them
  out in its own statement. Add each new read or write that could reach one to the tables of `RecoverableAssetTests`.
- **Write `is_recoverable` and the `recoverable_asset` row in one transaction**, both ways: only code ties them.
- **Before you take an asset out of this state, lock it by `AssetDao.lockRecoverable` or `lockRecoverableAmong`**, which
  ask the flag again under the lock, and take it out in one write of its row. So it comes back or is purged, never both.
- **Purge only through `PurgeService.purgeRecoverable`**, which queues once the cleared flag is committed. The purge
  queue must leave a flagged asset alone: `getPurgePending` skips it, the first stage drops it before a cover moves or a
  file goes, and `lockPurged` does not lock its row.
- **Count a window by `RecoveryWindow` alone**: from `recycled_at` (a deleted External folder: `removed_at`), by the
  Setting as it is now, so a change moves the end of every window.
- **Where the file may still be there unseen, hold up the purge, never the window.** A new reason is a case of
  `WindowOpen`, asked in `ExternalPurges.whyOpen` or `Losses.whyOpen`, with its words in `htmx/external_history_files`.
  It must end by itself or by what an Admin does, or it keeps the asset for good. A deleted External folder's assets
  wait for nothing, as it is scanned no more.
- **Bring back what a deletion took by `ExternalFileDao.recoverableRemembered`**, never by `recycled_at`, which two
  removals may share.
- **Record a change in the history through `ExternalHistory`, in the transaction of the change**, after all that the
  change locks. Never update an entry.
- **Put `@requireAdmin` on every history route**, and answer 404 for an External folder that the Library never had or an
  unknown entry. Of the services, only a Restore checks the caller.

## What a Recoverable asset is

An asset marked for purging (**The purge queue**, `docs/library-operations.md`) with `asset.is_recoverable` set. It is
also recycled, and `recycled_at` is the time of its removal. So whatever leaves out assets marked for purging leaves it
out, in the Trash too, and `asset_01` lets another asset have its content.

Kept beside the row:

- `recoverable_asset`: where its file was. Written and deleted with the flag.
- `recoverable_membership` and `recoverable_cover`: its albums, Locations and covers, as for the Trash (**Library stats
  and purging**, `docs/library-operations.md`; **Covers and people with no Face**, `docs/faces.md`).
- Its Faces (recycled, still with their people), Edit, Search document and stored files stay until the purge queue takes
  it.

The External folder suites check the flag against the rows after each kind of change (`unheld`): add a new kind to them.

## Who reads and writes one

A read by ID does not find one (`AssetDao.getById`, `getByIds`, `FaceDao.getById`), so a request that names one gets a
404 or has it left out. Work that goes on with one reads it by `getIncludingRecoverable`, `queryAll` or its own
statement.

| Writer | What it does to one |
|---|---|
| Removal (`removeExternalAssets`) | Makes it |
| Return (`returnExternalAsset`), Restore (`restoreExternalAssets`) | Brings it back |
| End of the window, Purge now (`ExternalPurges`, `purgeRecoverable`) | Clears the flag (`endRecovery`) for the purge queue |
| Daily job's repair of covers (`PersonDao.coveredRecoverable`) | Moves off the covers that a failed or cut-off removal left on its Faces |
| Account write (`reassignOwner`, `rewriteImporterRecords`) | Rewrites its owner and importer record, as for every asset of the account |
| Merge of people | Moves its Faces with the Person's others |
| Stack change (`StackService`) | Locks it with the primary it names (`lockStacks`) and has it name the new one |
| Delete of a Custom field or Preset (`CustomFieldService.delete`, `saveForm`) | Counts it for the confirmation, locks it (`lockInAnyState`) and deletes its values |
| Presets turned on or off (`saveForm`) | Locks it and has its values name their Presets, or hold them as its own. A Preset it has does not count as unused |
| Undo of an album's or Location's delete (`undoDelete`) | Adds its kept membership again (`MembershipDao.keepAssets`) |

## A removal

`removeExternalAssets`, which the deletion of an External folder uses too, holds the tree's turn: keep one statement per
table however many assets. `LiveAssets.leave` copies where the files were from the memory, so forget the files only
after it.

## A return

A scan looks for each new file among the Recoverable assets of its own External folder before it offers it to the import
(`ExternalReturns.Recoverables`): by content (the checksum that the asset was made from), else by file name (`NameKey`)
and picture. The picture alone is no proof, as frames of a burst can share it. If several assets fit, none comes back.
Do not move this to the import's completion: by then a new asset has the content.

In `ExternalReturns.take`:

- The content that the asset was made from must be free. A return by picture must also check the file's content, which
  `asset_01` does not guard, as the asset does not keep it.
- A return by picture leaves the file `changed` with the same picture, so a scan refreshes the asset from it (**A file
  that was rewritten**, `docs/external-folders.md`).
- After the commit, the covers come back and an Edit that did not render is queued again.

When none comes back:

- The scan's history entry gets the `ExternalReturns.Why`, and the file is imported as any new file.
- If a live asset has the content, the file becomes a `duplicate`, read again once the content is free (`rereadFreed`),
  which holds up the purge.
- An uncommitted import of the asset's content makes the return fail at its commit (**The one exception**,
  `docs/concurrency.md`). A return by picture does not stop such an import of the file's new content.
- A file that cannot be compared (the stored Preview of a Video of its name cannot be read) waits for a later scan, with
  no attempt counted. Never offer it to the import, which would claim the content of what may be the asset's file.

## The end of the window

`ExternalFolderService.endRecoveryWindows` purges what has ended: daily, and at a start only once each first scan has
ended, as a file may have come back unseen while the server was down.

- An empty directory is Unavailable while it has a Recoverable asset (**Scans**, `docs/external-folders.md`), so one
  emptied on purpose keeps them until an Admin purges them now.
- One transaction per External folder locks the assets, then reads the folder's row again, and purges nothing unless it
  is as first read (a deleted one: locked by `lockRemoved`, same `removed_at`). Do not lock a live folder's row, or a
  scan's walk would wait. The next run decides on what changed.

## Purge now

An Admin purges at once, whatever holds the purge up (`PurgeNowTarget`).

- **It purges only what the Admin was shown.** `toPurgeNow` answers `bound`, a digest of the asset IDs, and `purgeNow`
  refuses the whole where the assets it locks differ (`PURGE_NOW_CHANGED`).
- For an External folder with no row, throw `ExternalHistory.noRowOf`: "purged already" if the history names its
  deletion, so an Admin on a stale page is told why, else `NotFoundException`.

## Deletion and Restore

`ExternalFolderService.remove` removes every live asset, even on a Removal hold or with the directory unavailable, with
one time for the folder and its assets, and sends its folders to the Trash, where no list shows them. **It forgets no
file**: the memory is how a Restore and the deletion's entry know what the deletion took.

From then on only an Admin's history routes and the daily job find it (`getIncludingDeleted`, `findRemoved`). Its name
is free, and so is its path for another External folder. But until its row goes it stays in `everywhere()`: no Watch
folder may have the path or delete a file there (**Beside an External folder**, `docs/watch-folders.md`).

`finishRemovals` deletes the row once `ExternalFolderDao.cleared` takes it, and asks `isCleared` again under the row's
lock, as a Restore or a raised Setting may have come first.

**A Restore** (`restore`) is an Admin's, within the window, from the entry of the deletion:

- The assets that the deletion took come back, with their folders. Those that scans removed before stay Recoverable
  assets.
- The Removal hold, an Admin's pause and an unproven path come back as they were. If the owner can no longer own the
  folder, the restoring Admin takes it over, and a pause made for that owner ends. Only an Admin's pause has no status
  reason, which tells the two apart: a demotion or deactivation of the owner must not write one over it.
- Call `ExternalMemory.countAnew`, as the memory is as old as the deletion (**What counts as gone**,
  `docs/external-folders.md`). Do not mark the path unproven: after weeks some files are surely gone, so it would never
  prove itself.
- An asset whose content another asset has now stays a Recoverable asset, its file a `duplicate`. The answer and the
  entry name it with the holder.
- It is refused once the window has ended (even if nothing is purged yet) and after a Purge now. A drive that is away
  does not refuse it.
- Keep the second window check, after `lockRemoved`: the end of the window locks the assets and then the row too, so of
  the two the second finds the first done.

## The External folder history

- `external_history` and `external_history_file` have no key to the External folder, an asset or an account, so they
  outlive them.
- What became of a file is not stored. It is worked out when shown, from its asset and the later entries that name it.
- A reason is stored as the case name of the enum that decided it, with its fields as parameters
  (`ExternalHistoryReason.of`): `HoldReason`, `ExternalReturns.Match` and `Why`, `Losses.Kept`, `ExternalHistoryCause`,
  `PurgeNowTarget`. A renamed case leaves old entries with the old name, which the page shows raw, and
  `ExternalReturns.CAME_BACK` holds `Match` names as strings. Give a new case its words in
  `includes/external_history_reason`.
- Reads are paged by cursor with no cap, and must cost only what they show, by an index's order
  (`ExternalFolderHistoryReadTests` checks the plans).
- The prune deletes entries older than `external_folder.history_days` (0: never), but keeps one that a Recoverable asset
  still needs: an entry that lists it, or its External folder's deletion.
- A `CrossRule` keeps the history days at 0 or at least `external_folder.recovery_days`. So a test that raises the
  window past 90, the history's default, raises the history too or sets it to 0.
