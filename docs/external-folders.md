# External folders

**External folders** (`CONTEXT.md`) are directories on the server that a Library shows as they are, each as a folder at
its top level, their files read in place. This guide covers their folders, files, scans and removals. What a removal
keeps of an asset, its return, its purge, Restore and the history are in [external-recovery.md](external-recovery.md);
what Watch folders share is under **Shared by every scanned directory** (`docs/watch-folders.md`).

## Do

- **Never write to the directory.** No code writes, moves, renames, touches or deletes a file or a directory in it,
  whatever becomes of the import or the asset. New code that is given such a path only reads it (**What keeps the
  directory as it is**).
- **Remove an asset only where its file is surely gone, and have every doubt keep it.** A removed asset comes back only
  with its file, and once its Recovery window has ended it is purged with its albums, Locations, metadata values, Edit
  and Faces. An asset that is kept wrongly is only a stale entry. One whose file is there stays, whatever the file has
  now.
- **Take a file for gone by `Walked.isGone` and `ExternalFile.missedSince` alone**, never because one walk did not find
  it (**What counts as gone**).
- **Remove through `ExternalAssetService.removeExternalAssets` alone**, and decide in its `choose`, which runs under the
  tree's turn. What was judged before that may have changed.
- **Forget a remembered file by the same rules as an asset's, and never on an edit.** A Watch folder deletes source
  files on the word of this memory (**Deletion**, `docs/watch-folders.md`).
- **Put a new rule for holding files into `Losses.reasonsToAsk`**, with a `HoldReason` and words for it in the dialog.
  The scans and the dialog both ask there. A rule elsewhere would have the dialog say that nothing holds, and an Admin
  removes assets on that.
- **Read an original through `AssetService.openOriginal` or `readOriginal`**, never by a path. Before you store what was
  made of it, ask `isOfItsOriginal` (**The original of an asset**).
- **Ask `FolderService.requireManaged` of each folder that a new write names, and `requireDestination` of one that
  assets or files are to go into.** Leave the External folders out of a new list of destinations (**The folders are
  read-only**).
- **Take assets out of their folder or their place in the Library through `getAssetsToMove` or `getAssetsToRecycle`**,
  which read no External one, and name those you left (`getExternalIds`).
- **Ask again before you write what came of reading the files**, under the tree's turn or the External folder's row
  lock: `requireOpenFor`, `ExternalRun.goesOn`, `ExternalFolderDao.find`. It may have been paused, edited or removed
  since.
- **Ask the disk before the transaction, not in it**, as both completions do with `requireAsRead` (**A directory that
  hangs**, `docs/watch-folders.md`).
- **Rely on no file event.** A watch only starts a scan early, and one that stands promises nothing: a network mount
  often tells nothing of what other machines change. The rounds have to find everything without one.
- **Work through many files with `ScanRun.oneByOne` or `offerAll`**, which make each file a task of its own. The import
  dispatcher has few threads, and a scan may have hours of reading to do.
- **Read no asset whole for each file.** A program may touch a whole library at once, and an asset's metadata is several
  KB. Add a read of the columns you need (as `AssetDao.getSizes`, `getContentHolders`, `getWork`).
- **Count no attempt for what is no fault of the file's** (`DropCause.Kind.NoFaultOfFile`; **Failures**,
  `docs/import.md`), or a few pauses or a full disk park a good file. `ExternalScan.settle` and
  `ExternalRefreshes.failed` map a kind and name no cause.
- **Add a new time that the scans stamp to `ExternalFile.isOfLater` and `ExternalFileDao.clockWasSetBack`**, or a clock
  that is set back makes it evidence that a file is gone.
- **Put `@requireAdmin` on every route.** The service refuses an editor who is no active Admin, as they become the
  owner, and asks nothing else of who calls it (**Status and who is told**).

## What keeps the directory as it is

- No stage of a pipeline is given the file to move or to delete (**Whose the file is**, `docs/import.md`). What the
  stages make is stored under the asset's ID in the app's own store, never an original of an External asset, so a
  discard, a purge and a render write and delete there alone.
- The walk and the watch list directories and read the attributes of their entries alone. `TreeWatch` has to keep
  `fileHashing(false)`, or the library behind it reads every file.
- Only a Watch folder deletes files of a directory on the server, its own. The overlap rule is only an early refusal:
  what protects an External folder's files is the check before each delete (**Deletion**, `docs/watch-folders.md`).
- A feature that does something new with the files adds its step to the life of the directory in
  `ExternalFolderDeletionTests`, which compares every name, size, modified time and byte after each step.

## Tables and folders

`ExternalFolderService` and its classes alone write `external_folder`, `external_file`, `external_closed_directory` and
`external_removal`. The comments in `all.sql` say what each column is.

- **The External folder and its top folder refer to each other**, so that key is checked at the commit. Insert the
  configuration first, under a folder ID made for it, and the folder second. Delete the assets, then the folders, and
  the row last.
- **Which External folder a folder is in is fixed as the folder is added** (`folder.external_folder_id`), and neither
  kind of folder lies below the other. Never write that column later: what `requireManaged` finds is taken to stay true.
- **`asset.external_folder_id` makes an asset an External one.** A `CHECK` keeps it out of Triage, out of Sequences, and
  out of the Trash unless it is marked for purging. So Curation, the sort and whatever reads the Trash have no test of
  their own for it, and a write that changes several of these does it in one statement (`IntakeService.sortInto`,
  `AssetDao.setRemoved`).
- **An original keeps the checksum and the volume of the content that its asset was made from** until the asset is
  refreshed; what the file has now is beside it (`new_checksum`). The old content tells where a file was moved to, and
  the right volume once that is back, so never overwrite it for a file that merely changed.

The name of an External folder must be free at the top level. A live holder refuses it, a Triaged folder too, which an
ordinary add in Browse would adopt. A recycled holder moves aside and is never restored, as it would bring assets of the
Library's own into the External folder (`FolderService.externalName`).

## The folders are read-only

The folders mirror the directory, so nothing that a user does changes one or puts anything into one. What goes around
`requireManaged` is the External folder's own work alone.

- `FolderService.ensurePath` stays in folders of one kind all the way: those of the External folder that is named, or
  with none the Library's own. It never enters or restores one of the other kind (**Sorted on arrival**,
  `docs/import.md`).
- A list of destinations leaves them out (`FolderService.getDestinationTree`, `SearchService.destinationOptions`). Every
  other list has them, the folders to search in among them.
- A directory is mirrored only while it has an indexed file (`recycleEmptied`).

## What a user does with its assets

What the Library itself holds of an External asset is changed as any asset's is: albums, Locations, Faces and people,
the Edit, a shift of its Date Taken. What its file says is not: where it is, whether it is there, and what it is called.

- **A move and a recycle leave the External assets** in their folder, albums and Locations, take the rest, and say how
  many stayed. The asset API answers the IDs of those it left. A Batch op's submit answers their number alone: its
  header cannot hold thousands of IDs.
- A move to a new folder is refused where External assets are all there is, so that no folder is added, adopted or
  restored for nothing.
- The confirmation of an op over a whole search counts both kinds from one snapshot
  (`LibrarySearchService.countManaged`), for the ops that `BatchOp.leavesExternal` names.

## The original of an asset

`AssetService.openOriginal` is the one place that says where an original is. An External asset's is the file that
`external_file` remembers for the asset's ID, below the directory's path as that is now, so no request reaches the disk
with a path of its own.

- **It is the file that was found.** `ExternalOriginals.openOriginal` follows no link in the file's place, and looks for
  the file again once it is open. Serve the open file, its size too, and never the path again.
- **It may have another content than the asset was made from**, from when the file is rewritten until the asset is
  refreshed. Ask `isOfItsOriginal` after the read, so that the answer is about what was read. What the browser may keep
  meanwhile is under **Serving** (`docs/import.md`).
- **An Export takes External assets as any other**, and each file as it is when its turn comes. One that is away is left
  out. One that was rewritten is exported as it is now and, until the asset is refreshed, without its Edit, which was
  made on the old content (**An export only reads**, `docs/library-operations.md`). An edited raw asset is exported with
  its Edit in both cases, as that needs only the Camera picture.
- `isOriginalUnavailable` asks the disk whether it is there now, within a time limit and for one asset. For a page of
  assets ask `ExternalFolderService.unreadable`, one statement over what the last scan left.
- An External original that is not there is `ORIGINAL_UNAVAILABLE` and no fault of the asset: the drive can be back at
  any time. Have the work wait for it, as an Edit's render does, which a scan queues again
  (`EditRenderService.enqueueWaiting`).
- A stored original that cannot be read is a `StorageException`. It is neither missing nor undecodable: catch it apart
  from those two, and record nothing about the asset because of it.

## Status and who is told

`ExternalFolderService.statusOf` is the one place that works out the status. With Import off every External folder shows
as paused (**Import off**, `docs/runtime.md`), so ask `externalFolder.isPaused` for whether a Resume would change
anything.

- **The status is for everyone who sees the Library**, Guests too, and so is which originals cannot be read. The folder
  tree's JSON, which Guests read, has `externalFolderId` and, in the top folder, `externalFolderStatus`, and nothing
  more. The path on the server, the owner and the status reason come from an Admin's route alone
  (`ExternalFolderController`).
- An edit, a pause and the removal can be asked for in every status. A pause and a running scan each refuse both
  decisions on a Removal hold, and an unavailable directory refuses `removeGone`.
- A problem that leaves the directory readable goes into the scan's note and is no status reason.
- The dialog's `overview` reads no directory, since listing one on a network mount can take minutes, so it is as old as
  the last scan.
- Give a hold's reason as `HoldReason.Undecided`, that the scans would not ask any more, only where a walk has shown it.
  The memory alone knows of no volume without a remembered file, so where it gives no reason, the reason is `Unknown`.

## Scans

One scan of an External folder runs at a time, on the import dispatcher, over the whole directory. What it decides and
what it writes are apart:

| Question | Decided by | Written by |
|---|---|---|
| Is the directory looked at | `Availability.heldBack`, `ExternalRuns.walk` | `Availability` |
| What is there, and what was missed | `DirectoryWalk` | `ExternalMemory.remember` |
| Which file is which asset's | `Relocation` | `ExternalMoves`, with `ExternalAssetService.placeExternalAssets` |
| Whose Recoverable asset a file that is read is | `ExternalReturns.Recoverables` | `ExternalReturns`, with `ExternalAssetService.returnExternalAsset` |
| What a new file becomes | the import pipeline | `IntakeService.completeImport`, or `ExternalScan.settled` where the file was dropped |
| What is removed, held, accepted or refreshed | `Losses` | `ExternalRemovals`, with `ExternalAssetService.removeExternalAssets` |
| What a rewritten file makes of its asset | the refresh queue | `ExternalAssetService.completeRefresh`, or `ExternalRefreshes.failed` |

`Relocation` and `Losses` ask no disk and no database, so test a rule of theirs in `RelocationTests` or `LossesTests`.

The order within a scan (`ExternalScan.scan`) is what keeps the assets:

1. **Held back or not.** One that is paused is not scanned, nor any of a Library whose files cannot be reached (**Not
   scanned while its files cannot be reached**, `docs/watch-folders.md`), and one whose owner is no active Admin is
   paused.
2. **The walk**, or why the directory is unavailable. One with no entry at all is unavailable while any file of it is an
   asset's original, or any asset of it is a Recoverable asset (`ExternalFileDao.hasOriginals`): a mount point looks so
   while its volume is away. While the directory is unavailable, nothing that is remembered changes.
3. **What was found is remembered**, in one transaction that locks the External folder's row first and writes it last,
   and only while its path is the one walked (**A transaction writes a row once**, `docs/concurrency.md`). A file that
   is gone is stamped. Nothing is forgotten here, and no asset is touched.
4. **Assets follow their files**, before any file is offered, or a file that was moved would be imported as a new one.
   So each file that may be a moved original is read first.
5. **The due files are read** and offered to the import queue, unless one brings a Recoverable asset of the External
   folder back (**A return**, `docs/external-recovery.md`).
6. **What is gone is judged**, once every due file was read that could be it.
7. **Rewritten originals go to the refresh queue**, those that the judgment lets through.

- **No file is offered to either queue again** until what became of it is recorded (`FilesInFlight`). Read that before
  the rows: a file leaves it only once its row is written, so the other order could offer it twice.
- **Where nothing is gone, changed or held the scan is quiet** (`Remembered.isQuiet`) and skips 4, 6 and 7. A new kind
  of work that a scan leaves for the next one has to make that one not quiet, or nothing finishes it.
- **One scan shows little**: a new file is read by one that comes after its rest, and a file is gone only for a later
  one that misses it too. So a scan that somebody asked for, or that a change started, is followed by two more at most
  (`LookAgain`). A round's is followed by none.
- **A scan that finds another running**, unless it is a round's, starts when that one ends, as one scan for all that
  waited. The one that runs may have begun before the edit, the resume or the retry.
- **A watch follows the scans** (`ExternalWatchers`). Anything new that keeps an External folder from being scanned ends
  its watch (`drop`), as a pause, an edit of the path and a removal do. No request and no scan may wait for a watch to
  be registered or closed, as its file system may hang.

**The import of a file.** The stages read the file several times, so the completion asks first whether it is as the walk
found it (`requireAsRead`), and as it links the file to the asset, whether the memory still has it so (`linkOriginal`).
No checksum is stored of bytes that were not the ones read. A content has one asset, whether the Library keeps its
original or an External folder does, so a file whose content is live is a `duplicate`, read again once no asset out of
the Trash has it.

## A file that was rewritten

It is the same asset with new content, as where a program has written tags or a picture was edited in another one. The
asset is **refreshed** (**Refresh of an External asset**, `docs/import.md`):

| Of the asset | A refresh |
|---|---|
| ID, file name, folder, owner, importer record, time of the import; albums, Locations, metadata values; Search document | Keeps it |
| What is read off the file, the Preview, the Camera picture, the bytes in the stats | Replaces it, with nothing where the file says nothing |
| A Date Taken that a user shifted (`CaptureDateSource.Shifted`) | Keeps it. Once the shift is undone, the next refresh replaces the date with the file's, unless an earlier shift still applies |
| The Edit | Keeps its recipe and version, works out its size on the new picture and has it rendered again. The old images are shown until then |
| Faces | Keeps every one, with its person and its corrections, where a still image has the same picture. Otherwise they are detected again, and a Video's always are |

- **The same picture** (`AssetService.hasPictureOf`) tells new tags from another picture. Such a file is refreshed
  however many there are and whatever else is gone or held, so a program may write its tags into a whole library and no
  Admin is asked. Only an unproven path keeps it waiting (**An edit of the path**).
- **Another picture may mean another volume at the path**, and a refresh forgets the old content, by which the right
  file would be told. So it waits for one that is on a hold or may come to be, whose volume may be away, or whose old
  content a new file may have (`Losses.toRefresh`).
- **The Preview and the Camera picture have the content's key in their names**, so the new ones are stored beside the old,
  and the commit that gives the asset the new checksum replaces them (**Versions of an image**, `docs/import.md`). A
  refresh that is cut off or dropped has changed nothing of the asset, and leaves the file `changed` for a later scan to
  judge anew. A content that another asset has by now, and a store or a database that fails, count no attempt.
- **A file that no import takes any more, or that could not be read `MAX_ATTEMPTS` times, is given up**
  (`ExternalFile.isGivenUp`) until it changes or an Admin has it read again. Its asset stays, and the scan's note says
  which files these are.
- **A file overwritten by a copy of another asset's** has no content for its own asset, as a content has one. The asset
  is neither removed nor refreshed, and stays beside a file with another picture. A few are taken so with no question
  (`Losses.toAccept`), and many are for an Admin to see first.

## Files that moved, changed or are gone

### An asset goes with its content

The checksum that the asset was made from tells its original, whatever the name is. Its folder, its file name and its
Search document follow, and nothing is derived again. The comment of `Relocation.of` has the cases in their order. What
they keep to:

- **An asset that parts from its Stack's primary leaves the Stack**, and where the primary goes alone the next asset
  takes its place (**Stacks**, `docs/library-operations.md`).
- **A new file says by itself that it was moved. A copy that was there before does not**, so it takes the asset only
  once the original is surely gone: a program may delete a file and save it anew.
- **A rewritten file stays its asset's, whatever copy there is of what it was**, as the path says so. The asset goes to
  a file with its old content only where its own has another picture now, or a copy of another asset's.
- **A file that may be a moved original is read at once, without its rest** (`readAtOnce`). By the next scan a program
  may have rewritten it, and then nothing tells any more that it was moved. What it has counts only where it is the
  content of such an original, as the file may be half written.
- A move that cannot be written, as into a directory whose name no folder can have, leaves that asset where it was and
  holds up no other. The asset is not removed while the file is there.

### What counts as gone

- **A file is gone once a scan misses it `GONE_REST_SECONDS` or more after the first that did, with no gap in the scans
  between them.** A program that deletes a file and writes it anew, and a network mount that lists a directory as it was
  a minute ago, make one scan miss a file that is there.
- **The count starts anew** (`maybe_seen_at`) where a scan finds that another file, which until then may have been the
  missing one, changed or went, or that a directory that may have had it is open now.
- **It starts anew after a gap too, for every file that is gone**: with the first walk after a start, a resume, a
  Restore, a walk that could not look at the directory, or a scan that was passed over as the Library's files could not
  be reached. Nobody looked meanwhile. New code that lets the scans of an External folder go on after they stopped calls
  `ExternalMemory.countAnew` too.

### Hold, wait or remove

`Losses.decision` judges the files that are gone, together with the originals that have another picture:

| When | Then |
|---|---|
| They are many: as many as `external_folder.removal_limit`, or more than half of the files there were, or of the originals | Hold |
| They were on a volume in the directory that is not there now or has none of the files it had, or another one is mounted over their place | Hold, however few |
| An edit of the path led to the directory, and it is not proven | Hold, a single file too |
| One may be there: a file not read yet, or one with its content, could be it, or it may be in a directory that cannot be looked into | That one waits, and is held after a day (`DOUBT_HOURS`) |
| With those gone for less long, and those changed and not read yet, they would be many | Wait, and hold after a day |
| None of these | Remove |

- **What the scans removed unasked in the last 24 hours counts with them** (`external_removal`), as a directory that is
  moved to another disk goes a few files at a time. What an Admin removed does not.
- **Those there were are the files found before the first of all these went.** Files that came later may be another
  volume's.
- **An original with the same picture is never counted**, since another volume has other pictures. Nor is one that was
  accepted, or one that was given up, which would be counted for good.
- **Every doubt has to end**, or it holds a removal up for good. The class comment of `Losses` lists each state of a
  file that may be the one that is gone, with what ends it: a new state joins that list. A directory that was closed
  before the file went, and is as it was then, is no doubt.
- **The directory is walked once more right before a removal**, as hours may have passed since the scan's walk, and only
  what is judged gone by that walk too is removed.
- Files that are no asset's are forgotten by the same rules, but that none of them is in doubt. One that is elsewhere in
  the directory, by its content or by its size and time, is forgotten at once and counts for nothing.

### A Removal hold

A **Removal hold** (`CONTEXT.md`) is `external_folder.held_up_to`. It holds every file that was gone by then, whatever
its state (`ExternalFolder.holds`), and the originals with another picture, which are not refreshed meanwhile.

- While one held file is gone, the scans remove nothing, and hold what they find gone besides. They import, follow and
  remember files as ever, and the hold ends by itself once none is left.
- **An Admin decides on what they were shown.** Both decisions are given its `bound`, and do nothing where anything is
  not as it was then, the contents of the changed files among that (`EXTERNAL_HOLD_CHANGED`). The answer is then the
  dialog with the new list and not the confirmation, so that the list is read before anybody confirms again.
- **`removeGone` removes what is surely gone and leaves the rest on hold**, with why (`Losses.whyKept`). It walks the
  directory first and has the assets follow, so a file that is back keeps its asset. It reads no file, as that may take
  hours: a file that the next scan reads, or that has the content of the one that is gone, always keeps the asset. One
  that cannot be read, or a directory that cannot be looked into, keeps it for a day only: after that no scan is going
  to tell, and the Admin has decided.
- **`acceptChanges` takes the originals with another picture as they are**, and removes nothing. It accepts the content
  that was shown, file by file (`accepted_checksum`): a file that changed since is for the next scans to judge.
- Either runs in the place of a scan, and ends the hold only where nothing is left to decide on.

## An edit of the path

The directory was moved, or the path was wrong, or the new one is. So the edit forgets nothing, and **a wrong path costs
no asset**. It marks the path as unproven (`is_path_unproven`), and what the scans had missed in the old directory
counts as gone no more, but for the files of a Removal hold.

- The scans find each file again by its path, size and time, or by its content.
- **The path is proven** by the first scan that finds every original there, at its path or moved, with the picture that
  its asset was made from (`Losses.isWhole`). One in a directory that cannot be listed leaves the question open. An
  Admin's decision on the hold proves it too, unless a file is left to decide on (`ExternalFile.isUndecided`).
- **Until then whatever is lost is held**, and no asset is refreshed, not even for other metadata: the directory may be
  an older copy of the right one. New files are imported as ever.
- Another edit of the path marks it anew, also back to the old one.
- **What is under way** as the path is edited, or as the External folder is paused or removed, ends before it writes an
  asset. The scan hands over, moves and removes nothing more, and where the directory is another one by now, or the
  External folder is removed, it remembers nothing either. A file in either queue fails at its completion, with no
  attempt counted. The edit and the removal take the tree's turn and then the row's lock, so whoever asks under either
  sees them done or not begun.

The deletion of an External folder is under **Deletion and Restore** (`docs/external-recovery.md`).
