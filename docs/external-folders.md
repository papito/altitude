# External folders

Recoverable assets, their return and purge, deletion, Restore and the history are in
[external-recovery.md](external-recovery.md). What Watch folders share is under **Shared by every scanned directory**
(`docs/watch-folders.md`).

## Do

- **Never write to the directory**: no write, move, rename, touch or delete, whatever becomes of the import or asset. A
  new feature that does something with the files adds its step to the lifecycle in `ExternalFolderDeletionTests`, which
  compares every name, size, modified time and byte after each step.
- **Remove an asset only where its file is surely gone: every doubt keeps it.** A wrong removal can lose all that users
  gave the asset; a wrong keep is only a stale entry. A file that is there keeps its asset, whatever it has now.
- **Take a file for gone by `Walked.isGone` and `ExternalFile.missedSince` alone** (**What counts as gone**).
- **Remove through `ExternalAssetService.removeExternalAssets` alone**, and decide in its `choose`, which runs under the
  tree's turn: an earlier judgment may be out of date.
- **Forget a remembered file only by the rules that remove an asset, and never on an edit.** A Watch folder deletes
  source files on the word of this memory (**Deletion**, `docs/watch-folders.md`).
- **Put a new reason to hold files into `Losses.reasonsToAsk`**, with a `HoldReason` and its words in the dialog. A rule
  elsewhere makes the dialog say that nothing holds, and an Admin removes on that.
- **Read an original through `AssetService.openOriginal` or `readOriginal`**, never by a path. Before you store what was
  made of it, ask `isOfItsOriginal` (**The original of an asset**).
- **Ask `FolderService.requireManaged` of each folder that a new write names, and `requireDestination` of one that takes
  assets or files.** Leave External folders out of a new list of destinations.
- **Take assets out of their folder or their place in the Library through `getAssetsToMove` or `getAssetsToRecycle`**,
  which read no External one, and name those you left (`getExternalIds`).
- **Ask again before you write what came of reading files**, under the tree's turn or the External folder's row lock
  (`requireOpenFor`, `ExternalRun.goesOn`, `ExternalFolderDao.find`): a pause, path edit or removal may have come. Work
  under way then writes no asset and counts no attempt. A path edit and a removal take the tree's turn, then the row's
  lock.
- **Ask the disk before the transaction, never in it**, as both completions do with `requireAsRead` (**A directory that
  hangs**, `docs/watch-folders.md`).
- **Rely on no file event.** A network mount often reports none, so the scan rounds must find everything without a
  watch.
- **Give each of many files a task of its own** (`ScanRun.oneByOne`, `offerAll`): the import dispatcher has few threads.
- **Read no asset whole for each file**, as its metadata is several KB and a program may touch a whole library at once.
  Read only the columns (as `AssetDao.getSizes`, `getContentHolders`, `getWork`).
- **Count no attempt for a failure that is not the file's** (`DropCause.Kind.NoFaultOfFile`; **Failures**,
  `docs/import.md`), or pauses and a full disk park good files. `ExternalScan.settle` and `ExternalRefreshes.failed` map
  a kind, never a cause.
- **Add a new time that scans stamp to `ExternalFile.isOfLater` and `ExternalFileDao.clockWasSetBack`**, or a clock that
  is set back makes it proof that a file is gone.
- **Put `@requireAdmin` on every route.** The services check only that whoever becomes the owner (add, edit, resume,
  Restore) is an active Admin.

## Tables and folders

- Only `ExternalFolderService` and its classes write `external_folder`, `external_file`, `external_closed_directory`
  and `external_removal`.
- An External folder and its top folder refer to each other, a key checked at the commit. Insert the configuration
  first, under a folder ID made for it, then the folder. Delete the assets, then the folders, then the row.
- `folder.external_folder_id` is set as a folder is added and never written later: `requireManaged` relies on it.
  Neither kind of folder lies below the other (`FolderService.ensurePath`).
- `asset.external_folder_id` makes an asset External. A `CHECK` keeps it out of Triage, Sequences and the Trash (unless
  marked for purging), so Curation of a Sequence, the sort and readers of the Trash do not test for it. Curation of
  picked assets does (`CurationService.selectionSet`). Write several of these columns in one statement
  (`IntakeService.sortInto`, `AssetDao.setRemoved`).
- An original's `external_file` row keeps the `checksum` and `volume` that its asset was made from until a refresh;
  `new_checksum` is what the file has now. The old content tells where a file went and which volume is the right one:
  never overwrite it for a file that merely changed.
- The top folder's name must be free at the top level, among Triaged folders too, as an add in Browse would adopt one
  (`FolderService.externalName`). A recycled holder moves aside (**Sorted on arrival**, `docs/import.md`): restoring it
  would bring the Library's own assets into the External folder.
- Only the External folder's own work goes around `requireManaged`. Destination lists (`getDestinationTree`,
  `SearchService.destinationOptions`) leave External folders out; every other list has them.
- A folder is recycled once no live asset is in or below it (`recycleEmptied`).

## What a user does with its assets

- What leaves the file as it is (albums, Locations, People, the Edit, a Date shift) works as on any asset.
- A move and a recycle leave External assets in place, take the rest and say how many stayed. The asset API answers
  their IDs; a Batch op's submit answers only their number, as a header cannot hold thousands of IDs.
- A move to a new folder that would move only External assets is refused, so no folder is added for nothing.
- A confirmation that states a number counts both kinds from one snapshot (`LibrarySearchService.countManaged`), for the
  ops in `BatchOp.leavesExternal`.

## The original of an asset

`AssetService.openOriginal` alone says where an original is. An External one is the file that `external_file` remembers
for the asset's ID, below the current path, so no request reaches the disk with a path of its own.

- Serve the open file it returns, its size too, never the path again: the link check covers only the open file.
- The file may differ from what the asset was made from until the refresh, so ask `isOfItsOriginal` after the read. For
  browser caching, see **Serving** (`docs/import.md`).
- An Export takes each file as it is at its turn and leaves out one that is away. A rewritten, not yet refreshed file
  goes without its Edit, made on the old content; an edited raw asset keeps it, as that needs only the Camera picture.
- `isOriginalUnavailable` asks the disk, for one asset, within a time limit. For a page of assets ask
  `ExternalFolderService.unreadable`, one statement over what the last scan left.
- `ORIGINAL_UNAVAILABLE` (a missing External original) is no fault of the asset: the drive may come back. Have the work
  wait, as an Edit's render does until a scan queues it again (`EditRenderService.enqueueWaiting`).
- A stored original that cannot be read is a `StorageException`, neither missing nor undecodable. Catch it apart from
  those two, and record nothing about the asset.

## Status and who is told

- `ExternalFolderService.statusOf` alone works out the status. With Import off all show as paused (**Import off**,
  `docs/runtime.md`), so to know whether a Resume would change anything, ask `externalFolder.isPaused`.
- Guests too see the status and which originals cannot be read (folder tree JSON: `externalFolderId`, and
  `externalFolderStatus` on the top folder). Give the path, the owner and the status reason to Admin routes alone.
- Edit, pause and removal are allowed in every status.
- A problem that leaves the directory readable goes into the scan's note, not the status reason.
- The dialog's `overview` reads no directory, as listing a network mount can take minutes.
- Give a hold's reason as `HoldReason.Undecided` (the scans will not ask any more) only where a walk has shown it. The
  memory alone misses a volume with no remembered file, so where it gives no reason, say `Unknown`.

## Scans

One scan of an External folder runs at a time, on the import dispatcher, over the whole directory. `Relocation` and
`Losses` ask no disk and no database: keep them so, and test them in `RelocationTests` and `LossesTests`.

The order in `ExternalScan.scan` protects the assets:

1. Hold the scan back if it must not run (`Availability.heldBack`).
2. Walk. An empty directory is unavailable while the memory has an original or an asset is recoverable, as a mount point
   looks so while its volume is away. While a directory is unavailable, nothing remembered changes.
3. Remember what was found and stamp what is gone, forgetting nothing and touching no asset. One transaction locks the
   External folder's row first and writes it last, only while its path is the one walked (**A transaction writes a row
   once**, `docs/concurrency.md`).
4. Move assets with their files, before any file is offered, or a moved file is imported as a new one. So first read
   each file that may be a moved original.
5. Read the due files and offer them to the import queue, unless one brings a Recoverable asset back (**A return**,
   `docs/external-recovery.md`).
6. Judge what is gone, once every due file that could be it was read.
7. Send the rewritten originals that the judgment lets through to the refresh queue.

Also:

- Offer no file to either queue again until what became of it is recorded (`FilesInFlight`, read before the rows).
- A scan with nothing gone, changed or held, and no unproven path, is quiet (`Remembered.isQuiet`) and skips 4, 6 and 7.
  Work that a scan leaves for the next one must make that one not quiet, or nothing finishes it.
- A new file is read only once it has rested, and a file is gone only for a later scan. So after a change, start a scan
  with `scanNow`, not `scan`: it is followed by up to two more (`LookAgain`), and where a scan is running, which may
  have begun before the change, another starts when that ends.
- A watch follows the scans (`ExternalWatchers`). Whatever keeps an External folder from being scanned calls `drop`, as
  pause, path edit and removal do. No request or scan may wait for a watch to be registered or closed, as its file
  system may hang.
- The import reads a file several times, so the completion checks it against the walk (`requireAsRead`) and, as it links
  the asset, against the memory (`linkOriginal`). Store no checksum of bytes that were not the ones read.
- A content has one asset, kept or External: a file whose content is live is a `duplicate`, read again once no asset out
  of the Trash has it.

## A file that was rewritten

It is the same asset with new content, so the asset is **refreshed** (**Refresh of an External asset**,
`docs/import.md`):

| Of the asset | A refresh |
|---|---|
| ID, file name, folder, owner, importer record, time of the import, albums, Locations, metadata values, Search document | Keeps it |
| What is read off the file, the Preview, the Camera picture, the bytes in the stats | Replaces it, with nothing where the file says nothing |
| A shifted Date Taken (`CaptureDateSource.Shifted`) | Keeps it while the source is `Shifted` |
| The Edit | Keeps its recipe and version, sizes it for the new picture and renders it again; old images show until then |
| Faces | Keeps all, with people and corrections, for a still image with the same picture. Otherwise, and for every Video, detects anew |

- A file with the same picture (`AssetService.hasPictureOf`), as after new tags, is refreshed however many there are and
  whatever else is gone or held, with no Admin asked. Only an unproven path makes it wait.
- Another picture may mean another volume at the path, and a refresh loses the old content that tells the right file. So
  it waits while any file of the folder is held or may come to be, its volume may be away, or an unread file may have
  its old content (`Losses.toRefresh`).
- A dropped refresh leaves the file `changed`. One dropped because another asset has that content by now counts no
  attempt.
- A file that no import takes, or that could not be read `MAX_ATTEMPTS` times, is given up (`ExternalFile.isGivenUp`)
  until it changes or an Admin has it read again. Its asset stays, and the scan's note names it.
- An original overwritten by a copy of another asset's file is neither removed nor refreshed. A few such files are
  accepted with no question (`Losses.toAccept`); many wait for an Admin.

## Files that moved, changed or are gone

### An asset goes with its content

The checksum that the asset was made from finds its original, whatever its name. Its folder, file name and Search
document follow, and nothing is derived again (`Relocation.of`). A move can change a Stack (**Stacks**,
`docs/library-operations.md`).

- A file found only since the loss takes the asset at once. A copy that was there before takes it only once the original
  is surely gone: a program may delete a file and save it anew.
- A rewritten file stays its asset's, whatever copies of the old content exist. The asset follows the old content only:
  - to another changed original's path, as where two files changed names
  - to a file that appeared since, where its own now has another picture
  - to any free file, where its own now is a copy of another asset's
- Read a file that may be a moved original at once, without its rest (`readAtOnce`): a later rewrite would hide the
  move. What it has counts only where it is the content of such an original, as the file may be half written.
- A move that cannot be written, as into a directory whose name no folder can have, leaves that asset where it was and
  holds up no other. The asset is not removed while the file is there.

### What counts as gone

- A file is gone once a scan misses it `GONE_REST_SECONDS` or more after the first that did, with no gap in the scans
  between: a program that rewrites a file, or a stale network listing, makes one scan miss a file that is there.
- The count starts anew (`maybe_seen_at`) where a file that may have been the missing one changed or went, or a
  directory that may have had it is open now.
- It also starts anew for every gone file after a gap: a start, a resume, a Restore, a walk that could not look, or a
  scan passed over as the Library's files could not be reached. New code that lets stopped scans go on calls
  `ExternalMemory.countAnew`.

### Hold, wait or remove

`Losses.decision` judges the gone files, together with the originals that have another picture:

| When | Then |
|---|---|
| They are many: as many as `external_folder.removal_limit`, or more than half of the files or of the originals | Hold |
| Their volume is not there or has none of its files, or another is mounted over their place | Hold, even one |
| The path was edited and is not proven | Hold, even one |
| One may still be there (a file not read yet or one with its content could be it, or a closed directory may have it) | That one waits; hold after `DOUBT_HOURS` |
| They would be many with those gone less long, and those changed and not read yet | Wait; hold after `DOUBT_HOURS` |
| None of these | Remove |

- What the scans removed unasked in the last 24 hours counts too (`external_removal`), as a directory that is moved to
  another disk goes a few files at a time. What an Admin removed does not.
- "Half" is of the files found before the first of these went: later files may be another volume's.
- Never counted: originals with the same picture (another volume has other pictures), accepted ones, and given-up ones,
  which would count for good.
- Every doubt must end, or it holds up a removal for good: give a new state of a doubtful file an end of its own. A
  directory closed before the file went, and unchanged since, is no doubt.
- Walk again right before a removal, as hours may have passed: remove only what that walk too judges gone.
- Files that are no asset's follow the same rules but are never in doubt. One found elsewhere, by content or by size and
  time, is forgotten at once and counts for nothing.

### A Removal hold

`external_folder.held_up_to` holds every file that was gone by then, whatever its state (`ExternalFolder.holds`), and
the originals with another picture, which are not refreshed meanwhile.

- While a held file is gone, the scans remove nothing and add new losses to the hold, but import, follow and remember
  files as ever. The hold ends by itself once nothing is left to ask about.
- An Admin decides only on what was shown: both decisions take its `bound` and do nothing where anything differs, a
  changed file's content included (`EXTERNAL_HOLD_CHANGED`). Answer with the dialog and its new list, not the
  confirmation.
- `removeGone` removes what is surely gone and keeps the rest on hold, with why (`Losses.whyKept`). It walks and moves
  assets first, and reads no file, as that can take hours. A file that the next scan reads, or one with the gone file's
  content, always keeps the asset. An unreadable file or a closed directory keeps it for a day only: after that no scan
  will tell, and the Admin has decided.
- `acceptChanges` removes nothing. It accepts, file by file, the content that was shown (`accepted_checksum`). A file
  that changed since is for later scans to judge.
- Either runs in the place of a scan, so a pause and a running scan refuse it, and an unavailable directory refuses
  `removeGone`. The hold ends only where nothing is left to decide on.

## An edit of the path

The edit forgets nothing, so a wrong path costs no asset. It marks the path unproven (`is_path_unproven`), and what the
scans had missed in the old directory no longer counts as gone, except files on a Removal hold.

- The scans find each file again by path, size and time, or by content.
- The path is proven by the first scan that finds every original, at its path or moved, with its asset's picture
  (`Losses.isWhole`). A directory that cannot be listed leaves it open. An Admin's decision on the hold proves it too,
  unless a file is left to decide on (`ExternalFile.isUndecided`).
- Until then every loss is held and only what an Admin accepted is refreshed, as the directory may be an older copy. New
  files are imported as ever. Another edit marks the path unproven anew, also back to the old one.
