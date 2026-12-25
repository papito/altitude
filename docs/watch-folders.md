# Watch folders and the scanning of directories

**Watch folders** (`CONTEXT.md`) are directories on the server from which the app imports the files that arrive, and
deletes them there once they are imported, where an Admin told it to. Nowhere else does the app delete a file outside its
own directories. Read this before you change `WatchFolderService`, a class in `service/scan/`, `ScannedDirectoryDao`,
`ScannedFileDao` or the stage that settles a scanned file (`SettleImportFileFlow`).

External folders ([external-folders.md](external-folders.md)) share the path rules, the walk, the rounds of scans and
the owner's rules described here. What they remember of their files decides what a Watch folder may delete.

## Do

Before a file is deleted:

- **Delete a file of a scanned directory in `WatchFolderService.deleteSource` alone**, once every condition of
  **Deletion** holds. No other code deletes, moves or writes one. A file is copied out of the directory, never moved:
  while it is there, a failed import can be tried again.
- **Where something cannot be told, keep the file.** An I/O error, a directory that does not answer, a listing that is
  not whole and a case that nobody thought of all keep it. A file kept for nothing can still go later, and one deleted
  by mistake may have been the last copy.
- **Never delete a file that an External folder may have, by whatever path it was reached.** The evidence is a listing
  of that External folder's directory with no file like it (`ShownFiles`), never a comparison of two paths
  (**Two paths to one directory**).
- **Never delete a file whose content the Library does not keep itself.** A duplicate of an External asset is `final`,
  a separate copy as well as a hard link: the External folder's file may go any day, and this one would be the last.
- **Never delete on the memory's word alone.** Compare a file that was imported some time ago with the Library anew, as
  an edit that switches deletion on does (`handled` files become `seen`), and `recheck` by the content's checksum.
- **Ask the store for the asset's original before each delete, and in no transaction** (`isStored`). A row is no proof
  of a file, and a store may be slow.
- **Commit what became of a file before you delete it.** A stop in between then leaves a file too many, never one that
  is gone with nothing recorded.
- **Follow no symbolic link**, neither in the place of the file nor of a directory above it. Read with
  `NOFOLLOW_LINKS`, and ask `DirectoryWalk.isWithin` and `Found.isAsFound` right before the delete.
- **Add a directory that the app stores into or empties to `OwnDirectories.of`.** A Watch folder could otherwise import
  the app's own files and delete them.
- **Have `WatchFolderService.whatBecame` map a kind of drop (`DropCause.Kind`) and name no cause** (**Failures**,
  `docs/import.md`). Only an import that completed and a duplicate of a completed asset are `InLibrary`, as that is
  what gets deleted. A cause that `DropCause.of` does not name counts as an attempt, and the third parks the file.

In any scan:

- **Take no file for gone because a walk did not find it.** Ask `Walked.isGone`, and before you move or remove what is
  gone, `Walked.foundLike` (**What a walk vouches for**).
- **Forget nothing that an External folder remembers** but by the rules by which its scans remove an asset (**Files
  that moved, changed or are gone**, `docs/external-folders.md`). That memory alone tells a directory that was emptied
  from the mount point of a drive that is away.
- **Never wait for another directory in use inside a transaction, or on a thread that others need**
  (**A directory that hangs**).
- **Decide a write by the row as you locked it, or in its own `WHERE`**, never by what the scan read before its walk,
  which may be hours old (**Status and owner**).
- **Name no other directory in a status reason.** A Watch folder's card shows it to every holder of Import, and the
  other directory may be of a Library they cannot open. Only what an Admin alone sees names the directory and its
  Library: the error of the form's path field (`PathRules.OverlapWords`), and on an Admin's card the deleted External
  folder that holds up its deletions, which no Library shows any more.
- **Build on `service/scan/` for any directory that the app scans, and copy none of it** (**Shared by every scanned
  directory**).

## Deletion

A file goes only if all of this holds:

| Condition | Asked by | Otherwise |
|---|---|---|
| Its import completed, or it is a duplicate of a completed asset that is not in the Trash | `whatBecame`, `whatCopyBecame` | The state of its outcome (**The states of a file**) |
| That asset is no External asset | `whatCopyBecame` | `final` |
| Its path is not that of a file that the app stores (**What may be a stored file**) | `isStored` | `final` |
| The file is not that asset's own stored file, by a hard link on This server | `isStored` | `final` |
| The store has that asset's original, with the asset's size | `isStored` | Stays for now, as `imported` (**Without a whole original**) |
| That asset is still there, and not marked for purging | `judge`, after the store and the listings | Stays, as `imported`, and is imported again |
| The Watch folder is there, deletes imported files and is not paused | `settle`, and `judge` again after the store and the listings | Stays. A pause leaves the memory as it was, so the file is looked at again after it |
| No External folder may have it | `settled` where there is none on the server, else `isToGo` | `final`, or `imported` while it cannot be told |
| It is below the directory's real path, and no directory above it is a symbolic link | `DirectoryWalk.isWithin` | Stays, as `handled` |
| It is a regular file of the size and modified time it was staged with | `Found.isAsFound` | Stays, and the next scan finds it changed |
| It is not in or below one of the app's own directories, by the file system's identity of each | `OwnDirectories.at` | Stays, as `handled` |

Then the directories that it leaves empty go too, up to the watched one, which stays. A `handled` file that is still
there, as after a failed delete, is not tried again until it changes or deletion is switched off and on.

Three things are not checked yet, so rely on none of them ([READINESS.md](READINESS.md), Data safety):

- That the stored original still has the content that was imported. With the same size, it counts.
- That the file still has the content that was imported. With the same size and modified time, it goes.
- That no directory above it is swapped for a symbolic link between the last check and the delete.

Each file is first written `imported`, then judged and deleted (`judge`).

### What may be a stored file

A Watch folder may come to read a store of Altitude's: a mount of the bucket, of a parent or a part of it, or a copy of
a Data directory. Each file there is then a duplicate or a new import, and a delete of it may delete the one original
that some Library has, or a Preview or a Face image that nothing makes anew. Neither the file system nor the store can
tell, so the path alone does, for every store and every Library, on this server or not: a file whose name begins with an
ID, whatever follows, in a directory named by the first two characters of that ID (`FileStoreService.looksStored`). It
is imported if it is new, and never deleted. One line at WARN names it. A person's own file that happens to look so is
kept as well.

The files are still imported as new photos, and one of those directories that is mounted alone under another name is not
told. So the setup guide has the operator point no Watch folder at a mount of a bucket.

### Without a whole original

While the asset's original is missing, has another size or cannot be read, the file stays `imported`: it may be the last
copy. No attempt is counted, and the Import history has it as imported or a duplicate all the same. The log names the
file and the asset once at WARN, then at DEBUG until the next start. The Watch folder's card says nothing of it.

Each scan has the file read whole for its checksum and asks the store again, with no Import opened. So the first scan
after the original is back deletes the file. Where the original is lost for good, moving the asset to the Trash has the
file imported again: the Library then has its content no longer, and the next scan makes it `seen`.

### Beside an External folder

With no External folder on the server, the stage that settles a file judges it. With one, in any Library, a thread of
the service's own does, one file at a time. So no import and no scan waits for an External folder's directory.

The evidence rests on this: if the file is in that directory, then a walk of it by the External folder's own path, begun
once the file is there, comes to a file that looks like it. Nothing has to be known of the two paths. Each part is needed:

- **Every External folder of every Library is asked**: a paused one, an unavailable one, one that was never scanned, and
  one that was deleted, through its Recovery window and until its rows are gone (`ExternalFolderService.everywhere`).
- **A file looks like it** that has its size and either its name, but for case and accents, or its modified time to 2
  seconds. Never ask for both: protocols and file systems tell names and times differently, and a false match only keeps
  a file.
- **The listing begins 90 seconds or more after a scan first found the file** (`REST_TO_DELETE_SECONDS`). A network mount
  shows a directory as it was for a while: up to a minute for NFS, about half of one for SMB on Linux. Keep it under the
  shortest scan interval, 2 minutes, so that two scheduled scans span it. The import does not wait for it.
- **Every file counts as a possible match**, also one that a scan passes over, as in an ignored directory. So `Listing`
  has a walk of its own, which `DirectoryWalk`'s cannot replace.

A directory has no listing, and then **no file of any Watch folder is deleted**, when:

| The External folder's directory | Why its files cannot be told |
|---|---|
| Is missing, is no directory, cannot be listed, or its walk comes to no further entry for a minute | Nothing is known of it |
| Cannot be read in some part, for another reason than a missing permission | What is there is not known. What the server may not read, such as `lost+found`, is passed over: it could not read that by the Watch folder's path either |
| Changes as it is listed, twice in a row | A volume may be going away, or a directory was moved to where the walk had been |
| Has no file but ignored and empty ones, whatever is remembered of it | So does a mount point without its volume, and an External folder that was never scanned remembers nothing to tell it by |
| Has lost a remembered file, and the directory which had it has none left that was found as early as that one (`Listing.Walk`) | The volume mounted there may be away, or another be in its place. A file found later proves nothing, as it may be of the other volume |

**A single file stays** where the External folder remembers one like it, or one of its content, that is not where it was:
it may be on the volume that is away. So does one with the name of an entry that cannot be looked into (`Listing.doubtOn`).
A share may show a symbolic link as the file it leads to, and to delete that deletes the link.

**The price is accepted.** One External folder whose drive is away for a month stops every deletion on the server for a
month. One with a directory that was emptied or rewritten whole, or whose path was edited, does so until its scans have
caught up, or an Admin has decided on the Removal hold. The files wait as `imported`, each scan has them looked at again,
and the Watch folder's card says so, naming to an Admin a deleted External folder among those they wait for, and
until when it may hold them up (`keptFor`, `WatchFolderCard.heldUpBy`). Never end the wait by a timeout, nor by leaving
an External folder out: an Admin who does not want to wait deletes that External folder and purges it now. Deleted
alone, it holds the deletions up, and keeps its path from a Watch folder, through its Recovery window, as a Restore
would bring its assets back, and until the daily job has purged them; purged now, until the purge queue has taken its
assets and its rows are gone (**Purge now**, `docs/external-recovery.md`).

`WatchFolderDeletionTests` has a directory of hard links, or of copies with the same names, sizes and times, stand for a
second mount, as the server sees no more in common there.

## The states of a file

`watch_folder_file` remembers each file by its path, size and modified time, in one of these states (`WatchFileState`):

| State | When | Read again |
|---|---|---|
| `seen` | New or changed; an Admin retries the failed files; deletion was switched on; the Library no longer has the content of a file that was kept | Once it has rested for 5 seconds |
| `handled` | Imported, or a duplicate. It is deleted where the Watch folder deletes | Once it changes, or deletion is switched on |
| `imported` | The same, still to be judged where the Watch folder deletes, or kept for now | Looked at by every scan |
| `final` | Unsupported or undecodable; maybe an External folder's file; a duplicate of an External asset; the matched asset's own stored file, or one that may be a file the app stores | Once it changes, or an Admin retries |
| `retry` | Failed with attempts left; or its folder has the name of an External folder, which counts as no attempt | By the next scan; by the first that finds the name free |
| `parked` | Failed `MAX_ATTEMPTS` times | Once it changes, or an Admin retries |

- A file that is read again has to pass every condition of **Deletion** again: `final` keeps it only until then.
- Write a state only over the size and modified time that it is about (`ScannedFileDao.asIs`), or the outcome of one
  content lands on another.
- A failure that says nothing of the file leaves the memory as it was: a scan that is `Blocked`, a stop, a queue that
  refuses, a destination in the Trash, and the app's own store, staging or database failing, as on a full disk
  (`DropCause.Kind.NoFaultOfFile`). The file is read again, and is a duplicate where it had been imported.

## Shared by every scanned directory

`service/scan/` and the two shared DAO traits serve Watch folders and External folders alike, with what differs as a
parameter. The classes named `External…`, the watch (`DirectoryWatch`, `ScanPace`), `FilesInFlight`, `Relocation` and
`Losses` are the External folders' alone.

| Piece | Use it for | Mind |
|---|---|---|
| `PathRules` | A path as typed, a directory that can be listed, the overlap | The feature says which directories are in use (`InUse`) and adds its own rule, as a Watch folder that deletes needs a writable one |
| `DirectoryWalk`, `Compared` | What a directory has, and what of it is new, changed or the same | What each feature makes of that is its own (`remember`). A scan that somebody asked for shows its walk as a Background task (**A scan**, `docs/progress.md`) |
| `ScanRounds` | When scans run, and one at a time for a directory | An instance for each feature, so their rounds run side by side and stop apart |
| `ScanRun` | Handing files to the import queue, as the owner | Work on each of many files goes through `oneByOne`, and no thread of the import dispatcher waits for the queue: the stages need those threads to make room in it |
| `Availability`, `OwnerRules`, `ScannedDirectoryDao`, `ScannedFileDao` | Whether a directory is scanned, its owner, and the columns that the tables of both kinds share | **Status and owner**. A scan writes its directory's row once (**A transaction writes a row once**, `docs/concurrency.md`) |

A Watch folder may overlap no other Watch folder and no External folder, of any Library, whether or not it deletes. An
External folder may overlap no Watch folder of any Library and no other External folder of its own, while two Libraries may
show one directory. A new kind of scanned directory joins the list of each (`WatchFolderService.inUse`,
`ExternalFolderService.directoriesInUse`). The Backups' destination may overlap none of them, and is one of the app's own
directories to all of them (**What an Admin enters**, [backup.md](backup.md)).

### Two paths to one directory

Two paths may lead to one directory, and nothing that the server can ask says so reliably. `toRealPath` resolves symbolic
links alone. The overlap also compares what the file system knows each directory and each one above it by (`Place`), which
tells a bind mount and a macOS firmlink: `/System/Volumes/Data/Users` is `/Users`. Neither tells:

- a share that is mounted twice, by two protocols or under two names;
- a directory that is mounted on its own, apart from the one it lies in, as a container may be given both;
- anything but the real path on Windows, which has no file key.

So **the overlap is an early refusal**, for an Admin to see what they are about to do, and never what keeps a file. Add
no list of mounts, remembered key or stored real path to it. Each was tried, each could be led astray, and a false overlap
makes an unrelated Watch folder unavailable.

### The app's own directories

`OwnDirectories` tells them by file key, so under a second path too. It is asked by the path rules, by the walk and
before a delete. The walk is the one that finds a store *inside* the watched directory under a second path. It then
stops, and nothing that it found is remembered or read. A store on a share that is mounted twice under two identities is
not told (READINESS.md); its files are still not deleted (**What may be a stored file**).

**The Backups' destination** is one of them (`BackupService.destination`), but may be on a drive that hangs or is away:

- `OwnDirectories` never reads it. `OwnDirectories.of` takes its `Place` from `RealPaths`, which waits for a limited time, and
  an add, an edit and a Restore ask for it before their transaction (`askAhead`).
- While it is away or does not answer, only its path is compared, and **files of Watch folders are still deleted**. Keeping
  them all would stop every deletion whenever the backup drive is unplugged. A second path to a drive that hangs hangs as
  well, so nothing on it is deleted. But a backup drive that is mounted at another place, inside a Watch folder, is not
  recognized (READINESS.md).
- The check of a destination leaves out the present one (`withoutDestination`), so that it can be saved again.

### A directory that hangs

A call to a directory on a mount whose server is gone may never return, and nothing can interrupt it (a hard NFS mount).

- Ask another directory in use through `DirectoryCalls`, as `RealPaths`, `Listings` and `ExternalOriginals` do: each call
  has a thread of that class, there is one at a time for a directory, and whoever asks waits for a limit once.
- Ask them before you open the transaction (`RealPaths.askAhead`). The transaction asks again, as one may have been added
  meanwhile, and does not wait again for one that had its time.
- The path being added, edited or scanned is asked directly, with no limit. While it hangs, an add or an edit holds the
  paths' turn and SQLite's one write connection, and a scan holds a thread of the import dispatcher. This gap is open
  (READINESS.md): do not widen it.

### What a walk vouches for

A walk goes on past what it cannot read, follows no symbolic link, and passes over ignored names (`util/IgnoredFiles`,
one list for uploads, the Import page and every scan), empty files and paths too long to remember. So a file that is not
among `Walked.files` may be there all the same.

- `Walked.isGone(relPath)` is true only where the walk looked. It is false below a directory that was not listed to its
  end, at an entry that the walk passed over, for a name that the server cannot read as text, and for everything once the
  walk met one of the app's own directories.
- A path that is gone may still open: where the file system ignores case or how an accent is spelled, `Trips/a.png` opens
  the file that a rename made `trips/a.png`. What the directories list decides, never `Files.exists`. `Walked.foundLike`
  answers the files whose paths are the same but for that, and the content says whether one of them is the file.

A Watch folder forgets nothing by a scan, but files that have been absent for as long as an Import is kept, and never one
that its last scan found: one that is not scanned forgets nothing (`forgetAbsent`).

### Not scanned

None of a Library's Watch folders and External folders is scanned while the Library has Import off (**Features**,
`docs/runtime.md`), or while its files are on an Object store that is not Reachable (**Object stores**, same guide): each
scan would read every new file, and every one that is kept, for nothing. `Availability.whyNoneIsScanned` answers for both.
Nothing is remembered, forgotten or deleted.

- As Import is turned on or the Library becomes Reachable, all of them are scanned at once (`scanLibrary`).
- A scan that is under way ends before its next file.
- For an External folder it is a gap in its scans (**What counts as gone**, `docs/external-folders.md`). So Import turned
  off asks for a scan too: that one is held back, which notes the gap and ends the watch.

| | Import off | Files not Reachable |
|---|---|---|
| The files offered already | Are imported. Their sources stay, as in a pause | Fail with no attempt counted |
| Shown as | Paused, in the explorer and the External folder's dialog, which says why. The Import page with the cards is gone | What it was before: an outage is no status |
| Scan now | A 409 in words | A 503 in words |
| Also | A Recovery window does not end meanwhile (`docs/external-recovery.md`) | One that is not checked yet is passed over too, as a wait would hold an import thread for each scan |

## Status and owner

The owner owns the assets that the scans import, so a directory whose owner is no active Admin is paused.

- `OwnerRules` has all of it. A write that makes the acting Admin the owner, or may (an add, an edit, a resume), calls
  `lockEditor` after its turns and before it touches the row (**Lock order**, `docs/concurrency.md`).
- A demotion or a deactivation pauses the account's directories in every Library, but for those that an Admin has paused,
  which stay so with no reason, and a delete passes them to the Admin who
  deletes it (**Account management**, `docs/requests-and-access.md`). `UserService` names each kind there
  (`pauseScannedFor`, `delete`), so a new kind joins both.
- A Server restore pauses the Watch folders of every Library that are not paused already, with a reason of its own
  (**What differs on the restored server**, [backup.md](backup.md)). A resume by an Admin ends it as any other pause.
- A resume takes over from such an owner, decided on the row as locked: an edit that was committed meanwhile made its
  editor the owner, and that stands.

A scan reads its directory's row, then walks for minutes or hours, while an Admin may edit, pause or remove it. So what a
scan writes holds only for what it read:

- It remembers nothing where the row is gone or its path is another by then (`REMOVED`, `PATH_CHANGED`). The files that it
  found are the old directory's.
- It writes why a directory is unavailable only while the row has the path that it looked at, and is not paused. The reason
  of a pause is the pause's.
- It pauses a directory for its owner only after it has share-locked and read the account again, and while that account
  still owns it.
- It reads the Watch folder again before each file, and ends where that was paused, removed or edited.

An edit writes no pause (`WatchFolderDao.update`), so a pause or a resume that commits while the edit waits for its locks
stands. An edit of a paused one leaves it paused, for an Admin to resume.

Whatever changes what a card shows calls `changed()`, which tells the page after the commit (**Import history and the
status feed**, `docs/import.md`).
