# Failure scenarios: how the scans and the Library would deal with each

## Goals

- For each of fifteen failures of a directory, a volume, the process or the database, know what Altitude does today:
  what it detects and how, what it changes in the Library, what an Admin is told, and what happens once the failure is
  undone.
- Find the gaps, where a file's asset could be lost, purged early, misattributed, or where a Watch folder could delete a
  file it should not, and propose a fix for each.

The answers come from reading the code, not from running anything: no scratch Library, directory, volume or test with
real data. Each answer names the classes, methods, constants and guide sections it rests on, and says how sure it is and
what would settle it.

## Where this comes from

`resilience.md`, the design note on file indexers, lists failures that an indexer of files it does not own must survive.
The External folders work and the recovery window (`docs/external-folders.md`, `docs/external-recovery.md`) answer many
of them by design; this plan checks each against the code as it is, for both kinds of directory the app scans:

- **External folders**: indexed in place, never written to; a file that goes is removed only after two scans with no gap
  between them, under the rules of `Losses` and the Removal hold, and its asset is then a Recoverable asset for the
  Recovery window.
- **Watch folders** (`docs/watch-folders.md`): imported from, and their files deleted from disk only past every check.

## The scenarios

1. Unmount a NAS, leaving an empty mount directory.
2. Disconnect a NAS during a full sweep.
3. Mount a different volume at the same path.
4. Redirect a symbolic link to a different folder.
5. Revoke read permissions on the watched root.
6. Revoke permissions on a populated subdirectory.
7. Delete all files in a watched folder.
8. Gradually delete files in small batches.
9. Delete and restore a document that carries user metadata.
10. Corrupt a previously indexed document.
11. Force-kill the service during a sweep.
12. Overflow the filesystem event buffer.
13. Recreate a deleted file during a sweep.
14. Run out of database disk space.
15. Apply an exclusion filter that matches everything. An indexer done wrong compares the filtered scan with the database
    and concludes that all 1,000 files were deleted. This tests whether the system tells a file deleted from the
    filesystem from a file excluded from indexing by a change of configuration. Altitude has no exclusion filter that
    an Admin sets; find what does exclude files or directories from a scan (the file names that scans pass over,
    `docs/import.md`; the directories of the app's own, `OwnDirectories`; a path edited to a subdirectory or a parent;
    a Watch folder overlapping an External folder) and whether any of it can make files look gone.

## Where to look

- The guides: the root `AGENTS.md` routes to them; `CONTEXT.md` for the terms; `docs/external-folders.md` (what counts
  as gone, the Removal hold, Unavailable, volumes, closed directories), `docs/external-recovery.md` (Recoverable assets,
  returns, the end of the window, the history), `docs/watch-folders.md`, `docs/runtime.md` (the start, the stop),
  `docs/database.md`, `docs/concurrency.md` (what a crash leaves), `docs/READINESS.md` (known gaps).
- The scans, under `altitude/src/altitude/core/service/scan/`: `DirectoryWalk` and `Listing` (what a walk sees and
  when it cannot vouch for a path), `DirectoryWatch` and `ExternalWatchers` (events, their overflow), `Availability`
  (Unavailable, the emptied directory), `RealPaths` and `PathRules` (symbolic links, a path's real place),
  `ExternalMemory` (what the files were, `goneAt`, `maybeSeenAt`, the gaps between scans), `Losses` (when a file is
  gone, the hold, what holds a window open), `ExternalRemovals`, `ExternalReturns`, `ExternalPurges`, `ShownFiles`, and
  `WatchFolderService` (what a Watch folder deletes, and when it keeps a file).
- The start's tasks (`App`, `LibraryService.requeuePurgePending`, the reconcile, the dangling imports) for scenarios
  11 and 14, and how a failed transaction is handled (`TransactionManager`).

## What to deliver

A checklist, one item per scenario, marked `[x]` where the code handles it safely, `[~]` where it does so at a cost or
with a caveat worth knowing, and `[ ]` where it could lose or misattribute data:

- [ ] **Scenario N: title.** What happens, for an External folder and, where it differs, a Watch folder. Confidence:
  high, medium or low, and what would settle it. Based on: the classes, methods and sections. Gaps or risks.

Then the gaps, most serious first, each with a proposed fix, and the items of `docs/READINESS.md` that the answers
confirm, contradict or add. A gap that needs a change is a plan of its own.

## Out of scope

- Running any scenario for real, on any volume or database. A test that one of the answers calls for is written by the
  plan that fixes its gap.
- Failures of the Library's own storage (the Previews, the edited images, the originals that uploads and Watch folders
  keep): this plan is about the directories that the scans read.
