# Watch folders and the scanning of directories

**Watch folders** (`CONTEXT.md`) are server directories that the app imports from and, where an Admin says so, deletes
imported files from. Nowhere else does the app delete a file outside its own directories. External folders share the
scanning code, and what they remember of their files decides what a Watch folder may delete (**Do**,
`docs/external-folders.md`).

## Do

Before a file is deleted:

- **Delete in `WatchFolderService.deleteSource` alone**, once every condition of **Deletion** holds. No other code
  deletes, moves or writes a file of a scanned directory. Copy a file out, never move it, so a failed import can be
  retried.
- **When in doubt, keep the file**: an I/O error, a silent directory, a partial listing, an unforeseen case. It can go
  later, and a wrong delete may take the last copy.
- **Never delete a file that an External folder may have, by any path.** The only evidence is a listing of its directory
  with no file like it (`ShownFiles`), never a comparison of paths (**Two paths to one directory**).
- **Never delete a file whose content the Library does not store itself.** A duplicate of an External asset is `final`,
  even as a separate copy.
- **Never delete on the memory's word alone.** Check an older import against the Library anew: switching deletion on
  turns `handled` files into `seen`, and `recheck` matches by checksum.
- **Ask the store for the asset's original before each delete, outside any transaction** (`isStored`). A row is no proof
  of a file, and a store may be slow.
- **Commit what became of a file, then delete it**, so a stop never leaves a file gone and unrecorded.
- **Follow no symbolic link**, at the file or above it. Read with `NOFOLLOW_LINKS`, and ask `DirectoryWalk.isWithin` and
  `Found.isAsFound` right before the delete.
- **Add each directory that the app stores into or empties to `OwnDirectories.of`**, or a Watch folder can import and
  delete the app's own files.
- **Make only a completed import, or a duplicate of a completed asset, `InLibrary`**, as that is what gets deleted.
  `WatchFolderService.whatBecame` maps each `DropCause.Kind` and names no cause (**Failures**, `docs/import.md`).

In any scan:

- **Never take a file for gone because a walk missed it** (**What a walk vouches for**).
- **Never wait for another directory in use inside a transaction, or on a thread that others need** (**A directory that
  hangs**).
- **Decide a write by the row as you locked it, or in its own `WHERE`**, never by what was read before the walk, which
  may be hours old (**Status and owner**).
- **Name no other directory in a status reason.** Every holder of Import reads the reason on the card, and the other
  scanned directory may be of a Library they cannot open. Only what an Admin alone sees names it and its Library: the
  path field's error (`PathRules.OverlapWords`) and, on an Admin's card, the deleted External folder that holds up
  deletions.
- **Scan any directory with `service/scan/`, and copy none of it** (**Shared by every scanned directory**).

## Deletion

A file goes only if all of this holds:

| Condition | Asked by | Otherwise |
|---|---|---|
| Its import completed, or it duplicates a completed asset that is not in the Trash | `whatBecame`, `whatCopyBecame` | The state for its outcome (**The states of a file**) |
| That asset is not External | `whatCopyBecame` | `final` |
| Its path does not look like a stored file's (**What may be a stored file**) | `isStored` | `final` |
| It is not that asset's own stored file, reached by another path or a hard link | `isStored` | `final` |
| The store has the asset's original, at the asset's size | `isStored` | `imported` (**Without a whole original**) |
| No External folder may have it (**Beside an External folder**) | `settled` if the server has none, else `isToGo` | `final`, or `imported` while unknown |
| The asset still exists and is not marked for purging | `judge`, after the store and the listings | Stays `imported`, then is imported anew |
| The Watch folder exists, deletes imported files and is not paused | `settle`, and `judge` again | Stays. A pause leaves the memory as it was |
| It is below the directory's real path, with no symbolic link above it | `DirectoryWalk.isWithin` | `handled` |
| It is a regular file with the staged size and modified time | `Found.isAsFound` | Stays, and the next scan finds it changed |
| It is not in or below one of the app's own directories | `OwnDirectories.at` | `handled` |

After a delete, the directories left empty go too, up to the watched one. A `handled` file that is still there, as after
a failed delete, is not tried again until it changes or deletion is switched off and on.

Not checked, so rely on none of it: that the stored original still has the imported content (its size counts), that the
file still has it (size and modified time count), and that no directory above it becomes a symbolic link between the
last check and the delete.

### What may be a stored file

A Watch folder may read a store of Altitude's, such as a mounted bucket or a copy of a Data directory, where a delete
can take a Library's only original. So a file whose name begins with an ID, in a directory named by the ID's first two
characters, is imported if new and never deleted, whichever Library or server it is of (`FileStoreService.looksStored`).
A person's own file that looks so stays too. Known gap: a store directory mounted alone under another name is not
recognized, and its files are deleted.

### Without a whole original

While the original is missing, has another size or cannot be read, the file stays `imported`. No attempt is counted, the
Import history still says imported or duplicate, and only the log names the file (WARN once). Every scan asks the store
again. If the original is lost for good, moving the asset to the Trash has the file imported again.

### Beside an External folder

With an External folder anywhere on the server, `WatchFolderService` judges on a thread of its own, one file at a time,
so no import or scan waits for an External directory. The rule: delete only if a walk of each External folder's own
path, begun once the file is there, finds nothing that looks like it. Keep each part:

- Ask every External folder of every Library: paused, unavailable, never scanned, and deleted ones until their rows are
  gone (`ExternalFolderService.everywhere`).
- "Looks like it" is the same size, plus either the name (case and accents aside) or the modified time within 2 seconds.
  Never require both: protocols differ in both, and a false match only keeps a file.
- Begin the listing `REST_TO_DELETE_SECONDS` (90) or more after a scan first found the file, as a network mount can show
  an old listing. Keep that under the shortest scan interval (2 minutes).
- Every file can match, ignored ones too, so `Listing` has a walk of its own, not `DirectoryWalk`'s.

No file of any Watch folder is deleted while one External directory has no listing (`Listing`, `Listings`), when it:

- is missing, is no directory, cannot be listed, or its walk reaches no new entry for a minute;
- is unreadable in some part, for another reason than a missing permission (what permission denies is passed over);
- changes while it is listed, twice in a row;
- has no file but ignored and empty ones, as a mount point without its volume does;
- has lost a remembered file, not moved elsewhere, and that file's directory has none left that was found as early. Its
  volume may be away or swapped, and files found later prove nothing.

A single file stays if the External folder remembers a lost one like it or with its content, or if it has the name of an
entry that cannot be looked into: unreadable, empty, or a symbolic link, which a share may show as its target
(`Listing.doubtOn`).

**The price is accepted**: one External folder that is away, emptied, rewritten or given another path can stop every
deletion on the server for as long as that lasts, even a month. Never end the wait by a timeout or by leaving an
External folder out. An Admin who will not wait deletes that folder and purges it (**Purge now**,
`docs/external-recovery.md`).

## The states of a file

`watch_folder_file` remembers each file by path, size and modified time (`WatchFileState`):

| State | When | Read again |
|---|---|---|
| `seen` | New or changed; an Admin retries the failed files; deletion was switched on; the Library lost the content of a kept file | Once it has rested for 5 seconds |
| `handled` | Imported or a duplicate. Deleted where the Watch folder deletes | Once it changes, or deletion is switched on |
| `imported` | The same, still to be judged where the Watch folder deletes, or kept for now | Looked at by every scan |
| `final` | Unsupported or undecodable; maybe an External folder's file; a duplicate of an External asset; the asset's own stored file, or maybe one the app stores | Once it changes, or an Admin retries |
| `retry` | Failed with attempts left; or its folder has the name of an External folder, which counts no attempt | By the next scan; by the first that finds the name free |
| `parked` | Failed `MAX_ATTEMPTS` times | Once it changes, or an Admin retries |

- A file that is read again has to pass **Deletion** again: `final` protects it only until then.
- Write a state only over the size and modified time that it is about (`ScannedFileDao.asIs`), or the outcome of one
  content lands on another.
- A failure that says nothing of the file (a `Blocked` scan, a refusing queue, `DropCause.Kind.NoFaultOfFile`) leaves
  the memory as it was.

## Shared by every scanned directory

`service/scan/`, `ScannedDirectoryDao` and `ScannedFileDao` serve Watch folders and External folders, with differences
as parameters.

- Work through many files with `ScanRun.oneByOne` or `offerAll`: the import dispatcher has few threads.
- A scan's Background task and its one write of the directory's row: **A scan** (`docs/progress.md`) and **A transaction
  writes a row once** (`docs/concurrency.md`).

Overlaps that are refused. A new kind of scanned directory joins both `WatchFolderService.inUse` and
`ExternalFolderService.directoriesInUse`:

- A Watch folder, deleting or not, overlaps no Watch folder and no External folder of any Library.
- An External folder overlaps no Watch folder of any Library and no other External folder of its own Library. Two
  Libraries may show one directory.

### Two paths to one directory

Nothing reliably tells that two paths are one directory. `Place` catches equal real paths, bind mounts and macOS
firmlinks. It misses a share mounted twice, a subdirectory mounted apart, and on Windows (no file key) anything but the
real path. So **the overlap check is only an early refusal**, never what keeps a file. Add no mount list, remembered key
or stored real path to it: each was tried and could be led astray, and a false overlap makes an unrelated Watch folder
unavailable.

### The app's own directories

`OwnDirectories` knows them by file key, so also under a second path. Only the walk finds a store *inside* the watched
directory under a second path: it then stops, and nothing it found is remembered or read. A store on a share mounted
twice under two identities goes unrecognized, though its files are still not deleted (**What may be a stored file**).

**The Backups' destination** is one of them but may hang or be away, so never read it: take its `Place` from
`RealPaths`. While it is away or silent, only its path is compared and Watch folders still delete, on purpose, or an
unplugged backup drive would stop all deletion. Known gap: that drive mounted elsewhere, inside a Watch folder, is not
recognized.

### A directory that hangs

A call into a mount whose server is gone may never return, and nothing can interrupt it.

- Ask another directory in use through `DirectoryCalls`, as `RealPaths`, `Listings` and `ExternalOriginals` do.
- Ask them, and the Backups' destination, before you open the transaction (`RealPaths.askAhead`).
- Open gap, do not widen it: the path being added, edited or scanned is asked directly, with no limit. While it hangs,
  an add or edit holds the paths' turn and SQLite's one write connection, and a scan holds an import dispatcher thread.

### What a walk vouches for

`DirectoryWalk` goes on past what it cannot read, follows no link, and passes over ignored names (`util/IgnoredFiles`),
empty files and too long paths. So a file that is not in `Walked.files` may be there.

- Ask `Walked.isGone`. Before you move or remove what is gone, also ask `Walked.foundLike` and compare content: where
  the file system ignores case or accent spelling, a renamed file's old path still opens it. Never decide by
  `Files.exists`.
- A Watch folder forgets a file only once it has been absent for the Import history days (30 where history is kept
  forever), and never one that its last scan found (`forgetAbsent`).

### Not scanned while its files cannot be reached

While a Library's Object store is not Reachable (**Object stores**, `docs/runtime.md`), or not checked yet, none of its
Watch folders and External folders is scanned (`Availability.heldBack`), and nothing is remembered or deleted for them.

- All of them are scanned once it becomes Reachable (`scanLibrary`).
- A running scan ends before its next file. The files it offered fail with no attempt counted.
- It is no status: cards and the explorer show what they showed. Scan now is refused with a 503.

## Status and owner

The owner owns what the scans import, so a directory whose owner is no active Admin is paused (`OwnerRules`). For
account changes see **Account management** (`docs/requests-and-access.md`), and for a Server restore **What differs on
the restored server** (`docs/backup.md`).

- An add, edit or resume calls `lockEditor` after its turns and before it touches the row (**Lock order**,
  `docs/concurrency.md`).
- A demotion or deactivation gives no reason to a directory that an Admin had paused. A new kind of scanned directory
  joins both `UserService.pauseScannedFor` and `UserService.delete`.
- A resume takes over from an owner who is no active Admin, decided on the locked row: an edit committed meanwhile made
  its editor the owner, and that stands.
- An edit writes no pause (`WatchFolderDao.update`), so a pause or resume that commits while it waits stands.
- Call `changed()` after anything that changes what a card shows.

A scan writes only what holds for what it read, as an Admin may edit, pause or remove the directory meanwhile:

- It remembers nothing if the row is gone or has another path.
- It writes why a directory is unavailable only while the row has the path it looked at and is not paused.
- It pauses a directory for its owner only after it share-locks and re-reads the account, and while that account still
  owns it.
- It reads the Watch folder again before each file, and ends if it was paused or removed, its path, destination or owner
  changed, or its destination went to the Trash.
