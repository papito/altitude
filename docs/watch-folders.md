# Watch folders and the scanning of directories

What the code and its tests cannot show: the rules for new code, the accepted gaps, and why the present code must not be
simplified. Terms are in `CONTEXT.md`.

## Do

- **Delete in `WatchFolderService.deleteSource` alone.** No other code deletes, moves or writes a file of a scanned
  directory. Copy a file out, never move it, so a failed import can be retried.
- **When in doubt, keep the file.** It can go later, and a wrong delete may take the last copy.
- **Add each directory that the app stores into or empties to `OwnDirectories`**, or a Watch folder can import and
  delete the app's own files.
- **Scan any directory with `service/scan/`**, and pass differences as parameters.
- **Never wait for another directory in use inside a transaction, or on a thread that others need** (**A directory that
  hangs**).
- **Decide a write by the row as you locked it, or in its own `WHERE`**: a walk may take hours, and an Admin may edit,
  pause or remove the directory meanwhile.
- **Name no other directory in a status reason.** Every holder of Import reads it, and that directory may be of a
  Library they cannot open. Only what an Admin alone sees may name it.

## Deletion

- A row is no proof of a file: ask the store before each delete, outside any transaction, for the file of the version that
  has the content, which need not be the latest. Right before the delete, ask whether that version is still there.
- Commit what became of a file, then delete it, so a stop never leaves a file gone and unrecorded.
- Make only a completed import, or a duplicate of a completed asset, `InLibrary`: that is what gets deleted. A duplicate
  of an External asset never is, as the Library does not store its content.
- Not checked, so rely on none of it: that the stored original still has the imported content (its size counts), that
  the file still has it (size and modified time count), and that no directory above it becomes a symbolic link between
  the last check and the delete.
- `looksStored` is there because a Watch folder may read a mounted bucket or a copy of a Data directory, where a delete
  can take a Library's only original. Known gap: a store directory mounted alone under another name is not recognized,
  and its files are deleted.

### Beside an External folder

- Ask every External folder of every Library: paused, unavailable, never scanned, and deleted ones until their rows are
  gone. Those of a deleted Library count too, until its removal takes their rows.
- Keep `REST_TO_DELETE_SECONDS` under the shortest scan interval (2 minutes).
- Every file can match, ignored ones too, so `Listing` has a walk of its own, not `DirectoryWalk`'s.
- **The price is accepted**: one External folder that is away, emptied, rewritten or given another path can stop every
  deletion on the server, even for a month. Never end the wait by a timeout or by leaving an External folder out. An
  Admin who will not wait deletes that folder and purges it (**Purge now**, `docs/external-recovery.md`).

## The states of a file

- `final` protects a file only until it is read again, so every new reading has to pass every check of a deletion again.
- Write a state only over the size and modified time that it is about, or the outcome of one content lands on another.
- A failure that says nothing of the file (a refusing queue, `DropCause.Kind.NoFaultOfFile`) counts no attempt.

## Shared by every scanned directory

A new kind of scanned directory joins `WatchFolderService.inUse`, `ExternalFolderService.directoriesInUse`,
`UserService.pauseScannedFor` and `UserService.delete`.

### Two paths to one directory

**The overlap check is only an early refusal**, never what keeps a file: it misses a share mounted twice, a subdirectory
mounted apart, and on Windows anything but the real path. Add no mount list, remembered key or stored real path to it:
each was tried and could be led astray, and a false overlap makes an unrelated Watch folder unavailable.

### The Backups' destination

It may hang or be away, so never read it: take its `Place` from `RealPaths`. While it is away, only its path is compared
and Watch folders still delete, on purpose, or an unplugged backup drive would stop all deletion. Known gap: that drive
mounted elsewhere, inside a Watch folder, is not recognized.

### A directory that hangs

A call into a mount whose server is gone may never return, and nothing can interrupt it.

- Ask another directory in use through `DirectoryCalls`, and before you open the transaction (`RealPaths.askAhead`).
- Open gap, do not widen it: the path being added, edited or scanned is asked directly, with no limit. While it hangs,
  an add or edit holds the paths' turn and SQLite's one write connection, and a scan holds an import dispatcher thread.

### What a walk vouches for

A file that is not in `Walked.files` may still be there: ask `Walked.isGone`, never `Files.exists`. Before you move or
remove what is gone, also ask `Walked.foundLike` and compare content.

## Status and owner

The owner owns what the scans import, so a directory whose owner is no active Admin is paused.

- Call `lockEditor` after the other turns and before you touch the row (**Lock order**, `docs/concurrency.md`).
- An edit must not write the pause, or it undoes a pause or resume that commits while it waits.
- Call `changed()` after anything that changes what a card shows.
