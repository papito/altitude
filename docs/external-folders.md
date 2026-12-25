# External folders

**External folders** (`CONTEXT.md`) are directories on the server that a Library shows as they are, each as a folder at
its top level. Their files are read where they are. Read this before you change `ExternalFolderService`,
`ExternalOriginals`, the External classes of `service/scan/`, `Losses`, `Relocation`, the watch or the two External
DAOs. Read it too before a change elsewhere that reads an asset's original, writes folders, or takes assets out of their
folder or the Library.

The path rules, the walk, the rounds and the owner's rules are shared with the Watch folders (**Shared by every scanned
directory**, `docs/watch-folders.md`). The stages of an import and of a refresh are in [import.md](import.md). What a
removal keeps of an asset, how it comes back, when it is purged, Restore, Purge now and the External folder history
are in [external-recovery.md](external-recovery.md).

## Do

- **Never write to the directory.** No code writes, moves, renames, touches or deletes a file or a directory in it,
  whatever becomes of the import or the asset. New code that is given such a path only reads it (**What keeps the
  directory as it is**).
- **Remove an asset only where its file is surely gone, and have every doubt keep it.** A removal takes the asset out
  of the Library at once. It is kept whole as a Recoverable asset and comes back only with its file, found again in the
  directory; once its Recovery window has ended, or on Purge now, it is purged with its albums, Locations, metadata
  values, Edit and Faces. An asset that is kept wrongly is only a stale entry. One whose file is there stays, whatever
  the file has now.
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
  since (**What is under way**).
- **Ask the disk before the transaction, not in it**, as both completions do with `requireAsRead` (**A directory that
  hangs**, `docs/watch-folders.md`).
- **Rely on no file event.** The rounds have to find everything without one (**A change starts a scan early**).
- **Work through many files with `ScanRun.oneByOne` or `offerAll`**, which make each file a task of its own. The import
  dispatcher has few threads, and a scan may have hours of reading to do.
- **Read no asset whole for each file.** A program may touch a whole library at once, and an asset's metadata is several
  KB. Give what is asked of the assets of many files a read of the columns it needs (`AssetDao.getSizes`,
  `getContentHolders`, `getWork`). `ExternalFolderScaleTests` spoils the metadata and fails on a whole read.
- **Count no attempt for what is no fault of the file's** (`DropCause.Kind.NoFaultOfFile`; **Failures**,
  `docs/import.md`), or a few pauses or a full disk park a good file. `ExternalScan.settle` and
  `ExternalRefreshes.failed` map a kind and name no cause.
- **Add a new time that the scans stamp to `ExternalFile.isOfLater` and `ExternalFileDao.clockWasSetBack`**, or a clock
  that is set back makes it evidence that a file is gone.
- **Put `@requireAdmin` on every route.** The service refuses an editor who is no active Admin, as they become the
  owner, and asks nothing else of who calls it (**Status and who is told**).

## What keeps the directory as it is

- No stage of a pipeline is given the file to move or to delete (**Whose the file is**, `docs/import.md`). What the
  stages make is stored under the asset's ID in the app's own store, which has an External asset's Preview, edited
  images and face images and never an original. So a discard, a purge and a render write and delete there alone.
- The walk and the watch list directories and read the attributes of their entries. The library behind the watch would
  read every file to tell one event from another. `TreeWatch` switches that off (`fileHashing(false)`), and it has to
  stay off.
- The one thing that deletes files of a directory on the server is a Watch folder, of its own directory. The overlap
  rule is only an early refusal. What protects an External folder's files is the check before each delete (**Deletion**,
  `docs/watch-folders.md`).
- `ExternalFolderDeletionTests` takes a directory through the whole life of an External folder and compares every name,
  size, modified time and byte after each step, then once more where the server may write to none of it. A feature that
  does something new with the files adds its step there.

## Tables and folders

`external_folder` is the configuration and `external_file` the memory of each file of the directory.
`external_closed_directory` and `external_removal` serve the judgment of what is gone. `ExternalFolderService` and its
classes alone write all four, and the comments in `all.sql` say what each column is. The tables `recoverable_*` and
`external_history*` are under [external-recovery.md](external-recovery.md).

- **The External folder and its top folder refer to each other**, so that key is checked at the commit. Insert the
  configuration first, under a folder ID made for it, and the folder second. Delete the assets, then the folders, and
  the row last. The name is the top folder's alone.
- **Which External folder a folder is in is fixed as the folder is added** (`folder.external_folder_id`). No write
  changes it, so a folder of the Library's own never becomes an External folder's, nor the other way round, and neither
  kind lies below the other. So what `requireManaged` finds stays true. `FolderService` is the one writer of these
  folders too.
- **`asset.external_folder_id` makes an asset an External one.** A `CHECK` keeps it out of Triage, out of Sequences, and
  out of the Trash unless it is marked for purging. So Curation, the sort and whatever reads the Trash have no test of
  their own for it, and a write that changes several of these does it in one statement (`sortInto`,
  `AssetDao.setRemoved`).
- **An original keeps the checksum and the volume of the content that its asset was made from** for as long as the asset
  is not refreshed. What the file has now is beside it (`new_checksum`). The old content tells where a file was moved
  to, and the right volume once that is back, so never overwrite it for a file that merely changed.
- A file's row goes with its asset, so one that is still in the directory after a purge is new to the next scan.

The name of an External folder must be free at the top level. A live holder refuses it, a Triaged folder too, which an
ordinary add in Browse would adopt. A recycled holder moves aside and is never restored, as it would bring assets of the
Library's own into the External folder. An add and an edit check the path before they take the tree's turn, so that no
slow directory holds up the imports that wait for it (**Lock order**, `docs/concurrency.md`).

## The folders are read-only

The folders mirror the directory, so nothing that a user does changes one or puts anything into one. `requireManaged`
refuses every such write, in one message (`EXTERNAL_FOLDER_READ_ONLY`).

- What goes around it is the External folder's own work: its top folder's add and rename (`addExternal`,
  `renameExternal`), what the scans do with the assets (`placeExternalAssets`, `removeExternalAssets`), and its removal.
- `ensurePath(parentId, names, externalFolderId)` stays in folders of one kind all the way: those of the External folder
  that is named, or with none the Library's own. It never enters or restores one of the other kind (**Sorted on
  arrival**, `docs/import.md`).
- A list of destinations leaves them out (`FolderService.getDestinationTree`, `SearchService.destinationOptions`). Every
  other list has them, the folders to search in among them.
- A directory is mirrored only while it has an indexed file. `recycleEmptied` puts the folders of the others in the
  Trash, and the next file brings them back.

## What a user does with its assets

What the Library itself holds of an External asset is changed as any asset's is: albums, Locations, Faces and people,
metadata values, the Edit, a shift of its Date Taken. What its file says is not: where it is, whether it is there, and
what it is called.

- **A move and a recycle leave the External assets** in their folder, albums and Locations, take the rest, and say how
  many stayed. `getExternalIds` needs no lock, as a live External asset stays one.
- A move to a new folder is refused where External assets are all there is, so that no folder is added, adopted or
  restored for nothing.
- The confirmation of an op over a whole search counts both kinds from one snapshot
  (`LibrarySearchService.countManaged`), for the ops that `BatchOp.leavesExternal` names.
- The asset API answers the IDs of those it left, since a picked asset need not have a cell in the grid. A Batch op's
  submit answers their number alone: its header cannot hold thousands of IDs. The dialogs' words are in
  `docs/ui/user-facing-messages.md`.

## The original of an asset

`AssetService.openOriginal` is the one place that says where an original is. It gives no path but an `OpenOriginal`: the
size, and a stream of any part. An External asset's is the file at the path that `external_file` remembers for the
asset's ID, below the directory's path as that is now. So no request reaches the disk with a path of its own.

- **It is the file that was found.** `openOriginal` follows no link in the file's place, and looks for the file again
  once it is open. What is served, its size too, is the open file's, so nothing that comes to the path later is served.
- **It may have another content than the asset was made from**, from when the file is rewritten until the asset is
  refreshed. `isOfItsOriginal` says so as far as the scans know. Ask it after the read, so that the answer is about what
  was read. What the browser may keep meanwhile is under **Serving** (`docs/import.md`).
- **An Export takes External assets as any other**, and each file as it is when its turn comes. One that is away is left
  out. One that was rewritten is exported as it is now and, until the asset is refreshed, without its Edit, which was
  made on the old content (**An export only reads**, `docs/library-operations.md`).
- `isOriginalUnavailable` asks the disk whether it is there now, within a time limit and for one asset. For a page of
  assets ask `ExternalFolderService.unreadable`, one statement over what the last scan left.
- An original that is not there is no fault of an External asset (`ORIGINAL_UNAVAILABLE`, where any other is
  `ORIGINAL_MISSING`): the drive can be back at any time. Have the work wait for it, as an Edit's render does, which a
  scan queues again once it finds the original (`EditRenderService.enqueueWaiting`).
- A stored original that cannot be read is a `StorageException`. It is neither missing nor undecodable: catch it apart
  from those two, and record nothing about the asset because of it.

## Status and who is told

`ExternalFolderService.statusOf` is the one place that works out the status. The first that holds is the answer: paused,
unavailable, on a Removal hold, scanning, available. On a server with Import off each is paused (**Import off**,
`docs/runtime.md`). Ask `externalFolder.isPaused` for whether a Resume would change anything.

- An edit, a pause and the removal can be asked for in every status. A paused one refuses a scan (`scanNow`) and both
  decisions on a hold. A scan that runs refuses those two as well, and an unavailable directory refuses `removeGone`.
- **The status is for everyone who sees the Library**, Guests too, and so is which originals cannot be read. The folder
  tree's JSON, which Guests read, has `externalFolderId` and, in the top folder, `externalFolderStatus`, and nothing
  more. The path on the server, the owner and the status reason come from an Admin's route alone
  (`ExternalFolderController`).
- A problem that leaves the directory readable goes into the scan's note and is no status reason: the External folder is
  available.
- One that was removed is in no list, and whatever names it finds nothing (`ExternalFolderDao.find`) but its history,
  its Purge now and its Restore (`findRemoved`), though its row is there until its window has ended or it was purged
  now, and its assets are purged.

## Scans

A scan looks at the whole directory, on the import dispatcher, one scan of an External folder at a time. What it decides
and what it writes are apart:

| Question | Decided by | Written by |
|---|---|---|
| Is the directory looked at | `Availability.heldBack`, `ExternalRuns.walk` | `Availability` |
| What is there, and what was missed | `DirectoryWalk` | `ExternalMemory.remember` |
| Which file is which asset's | `Relocation` | `ExternalMoves`, with `ExternalAssetService.placeExternalAssets` |
| Whose Recoverable asset a file that is read is | `ExternalReturns.Recoverables` | `ExternalReturns`, with `ExternalAssetService.returnExternalAsset` |
| What a new file becomes | the import pipeline | `IntakeService.completeImport`, or `ExternalScan.settled` where the file was dropped |
| What is removed, held, accepted or refreshed | `Losses` | `ExternalRemovals`, with `ExternalAssetService.removeExternalAssets` |
| What a rewritten file makes of its asset | the refresh queue | `ExternalAssetService.completeRefresh`, or `ExternalRefreshes.failed` |

`Relocation` and `Losses` only judge what is remembered and what the walk found. They ask no disk and no database, so
test a rule of theirs in `RelocationTests` or `LossesTests`, with no directory.

The order within a scan (`ExternalScan.scan`) is what keeps the assets:

1. **Held back or not.** One that is removed or paused is not scanned, nor any of a Library whose files cannot be
   reached (**Not scanned while its files cannot be reached**, `docs/watch-folders.md`), and one whose owner is no
   active Admin is paused.
2. **The walk**, or why the directory is unavailable. One with no entry at all is unavailable while any file of it is
   an asset's original, or any asset of it is a Recoverable asset (`ExternalFileDao.hasOriginals`): the folder that a
   volume is mounted on looks so while the volume is away. While the directory is unavailable, nothing that is
   remembered changes.
3. **What was found is remembered**, in one transaction that locks the External folder's row first and writes it last,
   and only while its path is the one walked (**A transaction writes a row once**, `docs/concurrency.md`). A file that
   is gone is stamped. Nothing is forgotten here, and no asset is touched.
4. **Assets follow their files**, before any file is offered, or a file that was moved would be imported as a new one.
   So each file that may be a moved original is read first.
5. **The due files are read** and offered to the import queue: those found as they are at least `REST` ago, and those
   that failed with attempts left. One that is the file of a Recoverable asset of the External folder is not offered:
   the asset comes back with it, unless `ExternalReturns` tells why it cannot.
6. **What is gone is judged**, once every due file was read that could be it.
7. **Rewritten originals go to the refresh queue**, those that the judgment lets through.

- **No file is offered to either queue again** until what became of it is recorded (`FilesInFlight`). Read that before
  the rows: a file leaves it only once its row is written, so the other order could offer it twice. No state in the
  database says that a file is in a queue, so the first scan after a crash reads it again.
- **The first file offered opens the scan's Import**, so a scan that finds nothing new leaves no line in the Import
  history. Moves, returns, refreshes and removals are in no Import.
- **Where nothing is gone, changed or held the scan is quiet** (`Remembered.isQuiet`) and skips 4, 6 and 7. A new kind
  of work that a scan leaves for the next one has to make that one not quiet, or nothing finishes it. A Recoverable
  asset that comes back with a rewritten file is left to 7 so: its file is remembered `changed`.
- **One scan shows little**: a new file is read by one that comes after its rest, and a file is gone only for a later
  one that misses it too. So a scan that somebody asked for, or that a change started, is followed by two more at most,
  each where it has something to find (`LookAgain`). A round's is followed by none.
- **A scan that finds another running**, unless it is a round's, starts when that one ends, as one scan for all that
  waited. The one that runs may have begun before the edit, the resume or the retry.
- A scan shows as a Background task while it walks, if somebody asked for it, and while it reads the files of 4
  (**A scan**, `docs/progress.md`). The refresh of 7's assets shows as another until the last is settled (**A refresh**,
  same guide).

### The import of a file

A file goes through the stages of any import, as an asset of the External folder's owner.

- Its checksum is read before there is an Import file (`ExternalOriginals.describe`, then `toImport`), since it says
  what is to be done with the file.
- **The stages read the file several times.** So the completion asks first whether it is as the walk found it
  (`requireAsRead`), and as it links the file to the asset, whether the memory still has it so (`linkOriginal`). A file
  that changed fails with a `FileChangedException`, and no checksum is stored of bytes that were not the ones read.
- The completion sorts the asset into the folder that mirrors the file's directory, and makes the file its original in
  the same transaction.
- **A content has one asset**, whether the Library keeps its original or an External folder does. So a file whose
  content is live is a `duplicate`, until no asset out of the Trash has it, and an upload of what an External folder
  shows is one too.

## A change starts a scan early

`ExternalWatchers` has the directory of each External folder that is scanned watched by the system's file events. Any
event has the whole directory scanned, as a round does, and no scan takes a path or a kind of change from one.

- **A watch follows the scans.** One that has walked the directory has it watched, or watched anew where it found
  something that the watch does not see. A pause, an edit of the path, a removal, and a scan that finds the directory
  unavailable end it (`drop`), and so must anything new that keeps an External folder from being scanned.
- `ScanPace` says how often: soon after a change, then ever less often, and 30 times as long off as a scan takes. So the
  scans that changes start take a tenth of the time at most, however long a directory is written to.
- **Nothing waits for a watch**, no request and no scan. To register or to close one asks something of a file system
  that may hang, so each has daemon threads of its own, and one that hangs is left behind.
- One tree after another is registered, over all External folders (`takeTurn`). At the limit of the system two at once
  would take from each other what either needs, and both fail.
- **A watch that stands promises nothing.** A network mount often takes one and tells nothing of what other machines
  change. On Linux it is of the directory and not of its path: it goes on where the directory is renamed, and knows
  nothing of a volume that is mounted over it. So the dialog speaks only of a directory that is not watched
  (`WatchProblem`).

## A file that was rewritten

It is the same asset with new content, as where a program has written tags or a picture was edited in another one. The
asset is **refreshed**: what an import reads off a file is read off this one (**Refresh of an External asset**,
`docs/import.md`), and the rest stays.

| Of the asset | A refresh |
|---|---|
| ID, file name, folder, owner, importer record, time of the import; albums, Locations, metadata values; Search document | Keeps it |
| What is read off the file, the Preview, the bytes in the stats | Replaces it, with nothing where the file says nothing |
| A Date Taken that a user shifted (`CaptureDateSource.Shifted`) | Keeps it. Once the shift is undone, the next refresh replaces the date with the file's, unless an earlier shift still applies |
| The Edit | Keeps its recipe and version, works out its size on the new picture and has it rendered again. The old images are shown until then |
| Faces | Keeps every one, with its person and its corrections, where a still image has the same picture. Otherwise they are detected again, and a Video's always are |

- **The same picture** (`AssetService.hasPictureOf`) tells new tags from another picture. Such a file is refreshed
  however many there are and whatever else is gone or held, so a program may write its tags into a whole library and no
  Admin is asked. Only an unproven path keeps it waiting (**An edit of the path**).
- **Another picture may mean another volume at the path**, and a refresh forgets the old content, by which the right
  file would be told. So it waits for one that is on a hold or may come to be, whose volume may be away, or whose old
  content a new file may have (`Losses.toRefresh`).
- **The Preview has the content's key in its name**, so the new one is stored beside the old, and the commit that gives
  the asset the new checksum replaces it (**Versions of an image**, `docs/import.md`). A refresh that a stop cuts off
  has changed nothing of the asset, and a file that is put back as it was needs none.
- **A refresh that is dropped leaves the asset as it was** and the file `changed`, for a later scan to judge anew. A
  content that another asset has by now, and a store or a database that fails, count no attempt.
- **A file that no import takes any more, or that could not be read `MAX_ATTEMPTS` times, is given up**
  (`ExternalFile.isGivenUp`) until it changes or an Admin has it read again. Its asset stays, and the scan's note says
  which files these are.
- **A file overwritten by a copy of another asset's** has no content for its own asset, as a content has one. The asset
  is neither removed nor refreshed, and stays as it was beside a file with another picture. A few are taken so with no
  question (`Losses.toAccept`), and many are for an Admin to see first. Once the file gets a content of its own the
  asset is refreshed, and once it is deleted the asset goes as any does.

## Files that moved, changed or are gone

### An asset goes with its content

The checksum that the asset was made from tells its original, whatever the name is (`Relocation`). Its folder, its file
name and its Search document follow, and nothing is derived again. The class comment has the cases in their order. What
they keep to:

- **An asset that parts from its Stack's primary leaves the Stack**, and where the primary goes alone the next asset
  takes its place (**Stacks**, `docs/library-operations.md`).
- **A new file says by itself that it was moved. A copy that was there before does not**, so it takes the asset only
  once the original is surely gone: a program may delete a file and save it anew.
- **A rewritten file stays its asset's, whatever copy there is of what it was**, as the path says so. The asset goes to
  a file with its old content only where its own has another picture now, or a copy of another asset's. Two files that
  swapped their names or contents swap their assets.
- **A file that may be a moved original is read at once, without its rest** (`readAtOnce`). By the next scan a program
  may have rewritten it, and then nothing tells any more that it was moved. What it has counts only where it is the
  content of such an original, as the file may be half written.
- A move that cannot be written, as into a directory whose name no folder can have, leaves that asset where it was and
  holds up no other. The asset is not removed while the file is there.

### What counts as gone

- **A file is gone once a scan misses it `GONE_REST_SECONDS` (90) or more after the first that did, with no gap in the
  scans between them.** A program that deletes a file and writes it anew, and a network mount that lists a directory as
  it was a minute ago, make one scan miss a file that is there.
- **The count starts anew** (`maybe_seen_at`) where a scan finds that another file changed or went that may have been
  the missing one until then, or that a directory is open now that may have had it. So a file that was moved, and is
  missed at its new path for a moment, is looked for by two more scans.
- **It starts anew after a gap too, for every file that is gone**: with the first walk after a start, a resume, a
  Restore, a walk that could not look at the directory, or a scan that was passed over as the Library's files could not
  be reached (`ExternalMemory.countAnew`). Nobody looked meanwhile, so a file that one scan missed before a stop is not
  removed by the first scan after it. Whatever new lets the scans of an External folder go on after they stopped asks
  `countAnew` too.

### Hold, wait or remove

`Losses.decision` judges the files that are gone, together with the originals that have another picture:

| When | Then |
|---|---|
| They are many: as many as `external_folder.removal_limit`, or more than half of the files there were, or of the originals | Hold |
| They were on a volume in the directory that is not there now or has none of the files it had, or another one is mounted over their place | Hold, however few |
| An edit of the path led to the directory, and it is not proven | Hold, a single file too |
| One may be there: a file could be it that was not read yet or has its content, or it may be in a directory that cannot be looked into | That one waits, and is held after a day (`DOUBT_HOURS`) |
| With those gone for less long, and those changed and not read yet, they would be many | Wait, and hold after a day |
| None of these | Remove |

- **What the scans removed unasked in the last 24 hours counts with them** (`external_removal`), as a directory that is
  moved to another disk goes a few files at a time. What an Admin removed does not.
- **Those there were are the files found before the first of all these went.** Files that came later say nothing, as
  they may be another volume's.
- **An original with the same picture is never counted**, since another volume has other pictures. Nor is one that was
  accepted, or one that was given up, which would be counted for good.
- **Every doubt has to end**, or it holds a removal up for good. The class comment of `Losses` lists each state of a
  file that may be the one that is gone, with what ends it: a new state joins that list.
- A directory that was closed before the file went, and is as it was then, is no doubt. So `lost+found` at the root of a
  volume holds nothing up.
- **The directory is walked once more right before a removal**, as hours may have passed since the scan's walk, and only
  what is judged gone by that walk too is removed.
- Files that are no asset's are forgotten by the same rules, but that none of them is in doubt. One that is elsewhere in
  the directory, by its content or by its size and time, is forgotten at once and counts for nothing.

What these rules cannot tell is in [READINESS.md](READINESS.md).

### A Removal hold

A **Removal hold** (`CONTEXT.md`) is `external_folder.held_up_to`. It holds every file that was gone by then, whatever
its state (`ExternalFolder.holds`), and the originals with another picture, which are not refreshed meanwhile.

- While one held file is gone, the scans remove nothing, and hold what they find gone besides. They import, follow and
  remember files as ever, so a file that is back is its asset's again, and the hold ends by itself once none is left.
- **An Admin decides on what they were shown.** Both decisions are given its `bound`, and do nothing where anything is
  not as it was then, the contents of the changed files among that (`EXTERNAL_HOLD_CHANGED`). The answer is then the
  dialog with the new list and not the confirmation, so that the list is read before anybody confirms again.
- **`removeGone` removes what is surely gone and leaves the rest on hold**, with why (`Losses.whyKept`). It walks the
  directory first and has the assets follow, so a file that is back keeps its asset. It reads no file, as that may take
  hours. So a file that the next scan reads, or that has the content of the one that is gone, always keeps the asset.
  One that cannot be read, or a directory that cannot be looked into, does so for a day only: after that no scan is
  going to tell, and the Admin has.
- **`acceptChanges` takes the originals with another picture as they are**, and removes nothing. It accepts the content
  that was shown, file by file (`accepted_checksum`): a file that changed since is for the next scans to judge.
- Either runs in the place of a scan, and ends the hold only where nothing is left to decide on.

## An edit of the path

The directory was moved, or the path was wrong, or the new one is. So the edit forgets nothing, and **a wrong path costs
no asset**. It marks the path as unproven (`is_path_unproven`), and what the scans had missed in the old directory
counts as gone no more, but for the files of a Removal hold.

- The scans find each file again by its path, size and time, or by its content. A copy that gave every file a new time
  is read once: no asset is refreshed for it, and no Admin is asked.
- **The path is proven** by the first scan that finds every original there, at its path or moved, with the picture that
  its asset was made from (`Losses.isWhole`). One in a directory that cannot be listed leaves the question open.
- **Until then whatever is lost is held**, and no asset is refreshed, not even for other metadata: the directory may be
  an older copy of the right one. New files are imported as ever.
- An Admin's decision on the hold proves the path too, unless a file is left to decide on (`ExternalFile.isUndecided`).
- It is a column, so it outlasts a restart. Another edit of the path marks it anew, also back to the old one, and an
  edit of the name leaves it as it is.
- **What is under way** as the path is edited, or as the External folder is paused or removed, ends before it writes an
  asset. The scan hands over, moves and removes nothing more, and where the directory is another one by now, or the
  External folder is removed, it remembers nothing either. A file in either queue fails at its completion, with no
  attempt counted. The edit and the removal take the tree's turn and then the row's lock, so whoever asks under either
  sees them done or not begun.

## Removing an External folder

`remove` deletes it, as an Admin asks, so neither a Removal hold nor an unavailable directory stands in the way. One
transaction marks it as removed with the time (`removed_at`, which a `CHECK` ties to `is_removed`), puts its folders in
the Trash, where no list or count of folders has one and nothing in the Trash restores one, and keeps every asset it
shows as a Recoverable asset stamped with that time (`removeExternalAssets`). It forgets no file: by that memory a
Restore knows what the deletion took. From the commit on no scan looks at it, and only an Admin's routes of the
External folder history find it, while its row is there. Its name is free, and its path for another External folder.
Its Restore, its Purge now and the end of its window are under **Deletion and Restore** (`docs/external-recovery.md`).

- **The rows go last**, as they refer to each other and to the assets: once its window has ended or it was purged now,
  and nothing of it is left to purge (`finishRemovals`), its folders, its memory and its row, in the order of
  **Tables and folders**. It is asked after each purge, by the daily job and by each round, so the next start finishes
  what a stop cut off.
- Until the row is gone, `everywhere()` has it, and no Watch folder deletes a file of its directory. After that nothing
  protects the directory, and nothing is to.
- Its Imports stay in the history, with the path they went to in place of the folder.

## What an Admin is told

The dialog of an External folder (`overview`) reads no directory, since listing one on a network mount can take minutes.
So it is as old as the last scan. What the page does with it is under **External folders in the explorer**
(`docs/ui/explorer.md`).

- **Why a hold is** is what the last scan judged by its walk, kept in memory while the hold, the limit and the path are
  as they were then. After a restart, or once a part was decided on, it is judged by what is remembered alone
  (`Losses.asRemembered`). That knows of no volume without a remembered file, so where it finds no reason it says
  `Unknown`. Say `Undecided`, that the scans would not ask any more, only where a walk has shown it.
- `AssetWork` counts what goes with the assets: how many are in an album, at a Location or edited, and how many named
  people are on them. Metadata values are not counted, since no page takes one yet. A page that does has to add them.
- A removal that keeps some files answers the dialog with which and why, and announces its success all the same
  (`dialogOutcomeResponse`).
