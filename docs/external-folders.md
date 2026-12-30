# External folders

What the code cannot show: the rules for new code, and why the present code must not be simplified. Terms are in
`CONTEXT.md`. Return, purge, deletion, Restore and history: [external-recovery.md](external-recovery.md). What Watch
folders share: **Shared by every scanned directory** (`docs/watch-folders.md`).

## Do

- **Never write to the directory**, whatever becomes of the import or asset. A new feature that does something with the
  files adds its step to the lifecycle in `ExternalFolderDeletionTests`.
- **Every doubt keeps the asset.** A wrong removal can lose all that users gave it; a wrong keep is a stale entry. But
  every doubt must end by itself, or it holds up removals for good: give a new one its end.
- **Judge a file gone by `Walked.isGone` and `ExternalFile.missedSince` alone, and remove only through
  `ExternalAssetService.removeExternalAssets`**, deciding in its `choose`: an earlier judgment may be out of date.
- **Forget a remembered file only by the rules that remove an asset, never on a path edit.** A Watch folder deletes
  source files on the word of this memory (**Deletion**, `docs/watch-folders.md`).
- **Put a new reason to hold files into `Losses.reasonsToAsk`**, with a `HoldReason`. A rule elsewhere makes the dialog
  say that nothing holds, and an Admin removes on that.
- **Read an original through `AssetService.openOriginal` or `readOriginal`**, never by a path, and ask `isOfItsOriginal`
  before you store what was made of it.
- **Ask `requireManaged` of each folder that a new write names, `requireDestination` of one that takes assets or
  files.** Leave External folders out of a new list of destinations.
- **After reading files, ask again before you write**, under the tree's turn or the row lock (`requireOpenFor`,
  `goesOn`): a pause, path edit or removal may have come. Ask the disk before the transaction, never in it.
- **Rely on no file event**: network mounts often report none.
- **Read only the columns you need for each file**: metadata is several KB, and a program may touch a whole library.
- **Count no attempt for a failure that is not the file's** (`DropCause.Kind.NoFaultOfFile`), or pauses and a full disk
  park good files.
- **Add a new time that scans stamp to `ExternalFile.isOfLater` and `ExternalFileDao.clockWasSetBack`**, or a clock set
  back makes it proof that a file is gone.
- **Put `@requireAdmin` on every route**: the services check only that a new owner is an active Admin. Guests may see
  the status, never the path, owner or status reason.

## Tables

- An External folder and its top folder refer to each other. Insert the configuration first, then the folder; delete
  the assets, the folders, then the row.
- Never write `folder.external_folder_id` after the insert: `requireManaged` relies on it.
- Never overwrite an original's `checksum` or `volume` for a file that merely changed: the old content tells where the
  file went and which volume is the right one.
- An External asset has no `asset_version` row. Its own row still says what to name its images by (`file_key`) and count
  (`stored_bytes`), so whatever writes its checksum or size writes these too.
- A recycled folder that holds the top folder's name moves aside. Restoring it instead would bring the Library's own
  assets into the External folder.

## What a user does with its assets

A move or a recycle leaves External assets in place, takes the rest and says how many stayed. Select through
`getAssetsToMove` or `getAssetsToRecycle`, which skip them. A Batch op's submit answers only their number, as a header
cannot hold thousands of IDs.

## The original of an asset

- Serve the open file that `openOriginal` returns, its size too, never the path again: the link check covers only the
  open file.
- `ORIGINAL_UNAVAILABLE` is no fault of the asset, as the drive may come back: have the work wait. A stored original's
  `StorageException` is neither missing nor undecodable: catch it apart and record nothing about the asset.
- `isOriginalUnavailable` asks the disk. For a page of assets use `ExternalFolderService.unreadable`.
- An Export leaves the Edit off a rewritten, not yet refreshed file, as it was made on the old content. A raw asset
  keeps it, as that needs only the Camera picture.

## Scans

- Keep the order in `ExternalScan.scan`: move assets with their files before any file is offered, or a moved file is
  imported as new; judge what is gone only once every due file that could be it was read.
- An empty directory is unavailable while the memory has an original or an asset is recoverable: a mount point looks so
  while its volume is away.
- A quiet scan (`Remembered.isQuiet`) skips the moves, the judgment and the refreshes. Work left for the next scan must
  make that one not quiet, or nothing finishes it.
- After a change, call `scanNow`, not `scan`: a new file must rest, and a gone one be missed twice, so one scan is not
  enough.
- Whatever keeps a folder from being scanned calls `ExternalWatchers.drop`. No request or scan may wait for a watch to
  open or close: its file system may hang.
- Let the dialog's `overview` read no directory: listing a network mount can take minutes.
- Keep `Relocation` and `Losses` free of disk and database.

## A file that was rewritten

- A refresh keeps all that the Library itself holds, a shifted Date Taken included. The Edit keeps its recipe and is
  rendered again. Faces stay, with people and corrections, only for a still image with the same picture; otherwise, and
  for every Video, they are detected anew.
- The same picture, as after new tags, is refreshed unasked. Another picture may mean another volume at the path, and a
  refresh loses the old content that tells the right file, so it waits while anything is held or in doubt.
- Read a file that may be a moved original at once, without its rest: a later rewrite would hide the move.
- A copy that was there before the loss takes the asset only once the original is surely gone: a program may delete a
  file and save it anew.

## What counts as gone

- One missed scan proves nothing: a program that rewrites a file, or a stale network listing, hides a file that is
  there. Nor do two with a gap between them: code that lets stopped scans go on calls `ExternalMemory.countAnew`.
- Removals of the last 24 hours count toward the limit, as a directory moved to another disk goes a few files at a time.
  An Admin's do not.
- "More than half" is of the files found before the first loss: later ones may be another volume's.
- Walk again right before a removal: hours may have passed.
- An Admin decides only on what was shown (`bound`). On `EXTERNAL_HOLD_CHANGED`, answer with the dialog and its new
  list, not the confirmation.
- Give `HoldReason.Undecided` only where a walk has shown it. The memory alone misses a volume with no remembered file,
  so there say `Unknown`.
- After a path edit every loss is held until the path is proven, as the directory may be an older copy. An edit back to
  the old path is no proof either.
