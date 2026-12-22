# Recovery window: crash checks and random scans

## Goals

Two checks of the Recovery window that its tests do not make, each run once as a verification and not kept in the code:

- **Crashes.** A kill of the process at each point where the recovery leaves work for after a commit leaves nothing
  half-done once the next start has run its tasks.
- **Random scans.** Thousands of random sequences of moves, deletions, rewrites and returns lose no asset, misplace
  none, and bring each file that comes back to the asset it was.

The tests of the recovery (`docs/external-recovery.md`) stand in for a crash with a statement that the database
refuses: the transaction rolls back and the app runs on. A kill is different. What lives in memory is lost (the gaps of
the scans that `ExternalMemory` counts, what `Availability` knows), and what runs after a commit never runs: the covers
moved off a removed asset's Faces and back on a returned one's, the purge queued at the end of a window, an Edit render
queued again on a return.

## Rules for both

- What is added to run them (a halt hook in the code, a harness, a temporary suite) goes once they have run. Back up
  every file touched first, put each back byte for byte after (`cmp`), delete what was added, and compare
  `git status --porcelain` with how it was at the start. Nothing of either is committed.
- The one lasting change allowed is the fix of a real bug one of them finds, with a regular test that is red without
  it, on both engines, in the suite that owns it.
- Build and test with an isolated Mill output folder and leave the dev servers alone (the memory notes of this
  repository say how). Never `make test-with-slow`.

## Crashes

The points, each a temporary hook that calls `Runtime.getRuntime.halt` (no shutdown hooks, as a `kill -9`), chosen by a
system property of the child JVM:

1. After a removal's transaction committed, before its covers move off (`LibraryService.removeExternalAssets`).
2. Inside a return's transaction, before its commit (`ExternalReturns`).
3. After a return committed, before its covers come back and its Edit render is queued.
4. Inside the daily job's transaction, after the flags are cleared (`ExternalPurges`).
5. After the daily job committed, before the purge is queued (`LibraryService.purgeRecoverable`).
6. Between a removal and a return: a kill once the removal's whole work is done, then a start, then the file put back.

For each: a first JVM (`ChildJvm.run`, `docs/testing-patterns.md`) on a database and a data directory in the
scratchpad, with an External folder whose assets have albums, Locations, Faces with named people who have them as their
covers, and an Edit with a render, driven to the point. Then a second JVM on the same data runs the start's tasks as
`App` runs them (`docs/runtime.md`, **Startup**: the purge's requeue, the reconcile, the dangling imports, the history's
prune, the first scans, and after them the end of the windows with its repair of covers), and the scans that bring a
file back where the case needs one. It then checks every asset:

- every Recoverable asset has its `recoverable_asset` row, and no other asset has one;
- no Recoverable asset's Face is a Person's cover once the repair ran;
- no asset is live and holds `recoverable_membership` rows;
- an asset that came back has its albums, Locations, Faces and Edit;
- the stats are what a reconcile makes of the assets;
- an asset whose window was ended by a committed transaction is purged once the requeue ran, its row, Preview, edited
  images and face images gone, and nothing that should have stayed recoverable was purged;
- no Edit render is left unqueued;
- the External folder history has no entry for a change that did not commit.

On SQLite, and on PostgreSQL with a Library of its own on the test database while no test bundle runs.

## Random scans

A temporary suite of the integration tests, tagged `Slow`, run focused, using the External folder helpers
(`ExternalDirectories`, `ServerDirectories`: images with a chosen picture and content, `scanAndSettle`,
`letExternalFilesRest`, `letDaysPass`, `confirmedPurge`, the daily job).

- Each seed: a new External folder with a few images, distinct pictures among them, some of one name in different
  directories, and burst-like pairs of one picture under different names; then 10 to 30 steps drawn from: move or
  rename a file or a directory; delete a file or a directory; put a deleted file back, at its path or another, with its
  content or with its tags rewritten so that the picture stays; rewrite a file's tags in place; copy a file; let
  seconds, the 90-second rest, days or more than the window pass; scan once or twice; run the daily job; an Admin's
  decision on a Removal hold that is up; Purge now of one Recoverable asset; delete the External folder and Restore it.
- A model follows what each asset should be, each original known by an ID in its picture. After each scan: every file
  that the scans have read is the original of one live asset, or a known duplicate; every live asset's original is at
  its path; no asset is both live and recoverable; every Recoverable asset has its place; a file put back within the
  window brought back the asset it was, by content or by name and picture, never another, never a burst frame's, with
  its album; nothing was purged before its window ended but by Purge now; the history has no entry twice.
- As many seeds on SQLite as run in about 45 minutes, and a few hundred on PostgreSQL. A failure prints its seed and its
  steps; it is shrunk to the fewest steps that fail, and its cause found and fixed under the rules above.

## What to deliver

For the crashes, each point: what the kill left, what the next start did, and each check's result. For the random
scans: the seeds run on each engine, each failure with its seed, its fewest steps, its cause and its fix, and what the
steps did not cover. The bugs found and their fixes, each with its test.

## Out of scope

- Keeping either in the code as a test that runs again: both are one-off verifications. A test that a found bug calls
  for stays, in the suite that owns it.
- The failures of a volume or a directory that `failure-scenarios.md` explores from the code.
