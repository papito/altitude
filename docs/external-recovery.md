# External folders: recovery and history

What the code cannot show: the rules for new code, and why the present code must not be simplified. Terms are in
`CONTEXT.md`. Scans and what they remove: [external-folders.md](external-folders.md).

## Do

- **Show no Recoverable asset, and write none by accident.** A new read leaves out what is marked for purging; a new
  write first reads the assets it names by ID, or leaves them out in its own statement. Add either to the tables of
  `RecoverableAssetTests`.
- **Write `is_recoverable` and the `recoverable_asset` row in one transaction**, both ways: only code ties them. Have
  the test of a new kind of change check `unheld`.
- **Take an asset out of this state only under `lockRecoverable` or `lockRecoverableAmong`, in one write of its row**, so
  that it comes back or is purged, never both. Purge only through `PurgeService.purgeRecoverable`.
- **Where the file may still be there unseen, hold up the purge, never the window.** A new reason is a case of
  `WindowOpen`. It must end by itself or by what an Admin does, or it keeps the asset for good.
- **Bring back what a deletion took by `ExternalFileDao.recoverableRemembered`**, never by `recycled_at`, which two
  removals may share.
- **Record a change in the history in the transaction of the change**, after all that the change locks. Never update an
  entry.

## A return

- A scan looks among the Recoverable assets before it offers a file to the import. Do not move this to the import's
  completion: by then a new asset has the content.
- The picture alone is no proof, as frames of a burst can share it: the file name must match too. If several assets fit,
  none comes back.
- A return by picture must itself check that the file's new content is free: `asset_01` does not guard it, as the asset
  keeps its old checksum.
- A file that cannot be compared, as the stored Preview of a Video of its name cannot be read, waits for a later scan.
  Never offer it to the import, which would claim the content of what may be the asset's file.

## The end of the window

- At a start, windows end only after each first scan: a file may have come back while the server was down.
- An External folder emptied on purpose looks like a drive that is away, so its assets stay until an Admin purges them
  now.
- Do not lock a live folder's row to end its windows, or a scan's walk would wait. Read it again after the assets are
  locked, and leave a changed one to the next run.

## Purge now

It purges only what the Admin was shown (`bound`), whatever holds the purge up.

## Deletion and Restore

- A deletion forgets no file: a Restore and the deletion's entry know only from that memory what it took.
- Until its row goes, a deleted External folder stays in `everywhere()`, though its path is free for another External
  folder: no Watch folder may have the path or delete a file there.
- Only an Admin's pause has no status reason. A demotion or deactivation of the owner must not write one over it, or a
  Restore by another Admin ends that pause.
- A Restore calls `ExternalMemory.countAnew`, as the memory is as old as the deletion. Do not mark the path unproven
  instead: after weeks some files are surely gone, so it would never prove itself.
- Keep the second window check in `restore`, after `lockRemoved`. The end of the window locks the assets, then the row,
  so it may have purged them while the Restore waited.

## The External folder history

- `external_history` and `external_history_file` have no key to the External folder, an asset or an account on purpose:
  they outlive them.
- Reasons are stored by the names of enum cases and their fields (`ExternalHistoryReason.of`). After a rename, old
  entries keep the old name, which the page shows raw. `ExternalReturns.CAME_BACK` repeats two of the names as strings.
  Give a new case its words in `includes/external_history_reason`.
- A read must cost only what it shows, by an index's order. No test checks the query plans: look at them on both engines
  when you change a read.
