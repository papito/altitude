# Folder management: Watch folders, External folders and External recovery

Reviewed at commit `30cc7aad`. Finding ids: `WE-n`. All file references are paths from the repo root.

## 1. Executive summary

This is the most carefully built part of the application I have read. The two invariants that matter most hold up under
reading and under execution:

- **Nothing writes to an External folder's directory.** The only two calls in the server that delete outside the app's
  own directories are in `WatchFolderService.deleteSource` and `removeEmptied`. Every move or discard of a pipeline
  file is guarded twice, by `AssetWithData.ownFile` and by `StagingService.holds`.
- **A Watch folder deletes only what the Library has.** The deletion path keeps the file on every doubt I could
  construct: a kill of the server mid-import, a directory that is emptied and comes back, a duplicate of an External
  asset, a changed file, a removed or edited Watch folder.

I found **one way to lose a user's file**, confirmed on a running instance (WE-1): a video that is still being written,
whose writer pauses for longer than the gap between two scans, is imported truncated as a complete asset, and a Watch
folder that deletes then deletes the file under the writer. It is narrow (videos in a container that decodes while
incomplete, and a stalled writer), but it is a real loss and no guide, plan or READINESS item records it. Images are
not affected: every truncated image I tried was refused.

Everything else I found is Low: missing names in the ignore list, a slow return from Unavailable, an unbounded walk on
a request thread, and two things an Admin is not told. The HTTP surface answered 46 malformed requests without one 500.

This quality comes at the price of complexity. `service/scan/` is 5,600 lines of rules that interlock (two-scan evidence,
gaps, doubts, holds, volumes, windows), and the tests for the feature are about 20,000 lines. The rules are documented
unusually well, but a new maintainer cannot hold them all, and a change to one is hard to judge without the guides. I
would not simplify it by rewriting; I would finish the two verification plans the owner has already written
(`plans/todo/recovery-crash-and-random-scan-checks.md`, `plans/todo/failure-scenarios.md`), since a model-based random
test is the right tool for rules of this kind.

## 2. Architecture overview

**Shared by both kinds of directory** (`altitude/src/altitude/core/service/scan/`):

- `PathRules`, `Place`, `RealPaths`, `OwnDirectories`: what path may be scanned. The overlap is an early refusal only.
- `DirectoryWalk`: one walk, following no symbolic link, that also records what it could *not* see (`Unsure`,
  `closed`, `mounts`), so that "not found" is never read as "gone" (`Walked.isGone`).
- `ScanRounds`, `ScanRun`: one scan of a directory at a time, files offered to the import queue one task each.
- `Availability`, `OwnerRules`: status and owner, decided on the locked row.

**Watch folders** (`WatchFolderService`, 1,043 lines). A scan remembers each file by path, size and modified time
(`watch_folder_file`). A file found unchanged by a second scan at least 5 seconds later is copied into staging and
imported. The pipeline's last stage calls `settled`, which records the outcome and, where the Watch folder deletes,
deletes the source: at once where the server has no External folder, otherwise after a 90-second rest and a listing of
every External folder's directory (`ShownFiles`, `Listing`) on a thread of its own. A file kept `imported` is hashed
again and compared with the Library before it goes (`recheck`).

**External folders** (`ExternalFolderService` and the `External*` classes). A scan walks, remembers
(`ExternalMemory`), lets assets follow moved files (`Relocation`, `ExternalMoves`), reads due files, returns
Recoverable assets (`ExternalReturns`), judges what is gone (`Losses`, `ExternalRemovals`) and queues refreshes
(`ExternalRefreshes`). A file counts as gone only after two scans at least 90 seconds apart with no gap between them.
Many losses, a volume that is away, or an unproven path put the folder on a Removal hold for an Admin. Originals are
served from the path the scan recorded (`ExternalOriginals`), never from a request.

**External recovery**. Every removal makes Recoverable assets (`LibraryService.removeExternalAssets`). They return
with their file, are purged at the end of the Recovery window unless something says the file may be there unseen
(`ExternalPurges.whyOpen`), or are purged now by an Admin, held to a digest of what the Admin was shown. Each change
is an append-only entry of the External folder history.

**Where the complexity lies**: in the evidence rules (`Losses`, `Listing.Walk`, `ExternalMemory.written`), which
encode many file-system behaviors each; in what is kept only in memory and so resets at a start (`gaps`, `inFlight`,
`keeping`, `judged`); and in the lock order across the tree's turn, the folder row, the assets and the account.

## 3. Bugs and correctness concerns

### WE-1. A video still being written is imported truncated, and a deleting Watch folder then deletes it under its writer

- **Severity**: Critical (a user's file is lost). Likelihood is low to moderate: it needs a stalled writer and a video
  container that decodes while incomplete.
- **Confidence**: High. **Confirmed by running the app.**
- **Files**: `altitude/src/altitude/core/Const.scala:206-210` (`REST_SECONDS = 5`);
  `altitude/src/altitude/core/service/WatchFolderService.scala:696-708` (a `seen` file is read once a second scan finds
  the same size and modified time), `:737-762` (`take`), `:838-858` (`settle`), `:955-961` (`recheck`), `:1002-1017`
  (`deleteSource`); `altitude/src/altitude/core/service/VideoService.scala:137-151` (a video is accepted when FFmpeg
  opens it, it has a video stream and one frame decodes).
- **Problem**: The only test that a file is complete is that its size and modified time are the same in two scans.
  The scans are 5 seconds apart at the least (an Admin's "Scan now", or a start followed by a round) and one scan
  interval apart otherwise (2 to 360 minutes, 10 by default). A writer that pauses for longer passes the test. The
  import then accepts whatever decodes. For images that is safe, as a truncated image does not decode. A video does:
  an MP4 or MOV with its index at the front ("faststart") opens and yields frames however much of its data is missing.
  The asset is completed, and `deleteSource` checks only that the size and modified time are still those of the staged
  copy, which they are while the writer is still paused. On POSIX the delete succeeds with the file open, and the
  writer finishes writing to a file that no longer has a name.
- **Reproduction** (scratch instance on port 8106, SQLite, a Watch folder with "Delete imported files" on; an External
  folder existed on the server, so the delete came after the 90-second rest, and with none it comes at once):
  1. `ffmpeg -f lavfi -i testsrc=duration=20:size=640x360:rate=25 -vf hue=h=90 -c:v libx264 -pix_fmt yuv420p -movflags +faststart whole3.mp4`
     (122,293 bytes).
  2. A writer opens `watch/holiday-video.mp4`, writes the first 61,146 bytes, syncs, sleeps 125 s, then writes the
     rest and closes.
  3. `PUT /htmx/watch-folders/r/<repo>/scan` at 2 s, 9 s and 105 s.
  4. Observed before the writer resumed: `watch_folder_file` has `holiday-video.mp4|handled`, the file is gone from
     the directory, and `asset` has `holiday-video.mp4|61146|is_pipeline_processed=1`.
  5. Observed after: the writer reports `finished; file exists at its path: False`. The Library keeps the 61,146-byte
     half as a complete asset. The whole video exists nowhere.

  What I tried that is **not** affected: a JPEG cut at half and 2,000 bytes before its end, a JPEG preallocated to its
  full size with a zero tail, a PNG, a GIF and a TIFF cut at two thirds (all "Cannot decode image", kept as `final`
  and imported correctly once complete), and an MP4 with its index at the end ("Cannot decode video").
- **Realistic scenarios**: a screen or camera recorder that writes fragmented MP4, MKV or MPEG-TS into the folder and
  is paused; a copy over a share from a laptop that sleeps and resumes on a durable handle; a download or sync tool
  that writes in place under the final name and stalls; an Admin who clicks "Scan now" twice while a large video
  copies over a slow link.
- **Impact**: With deletion on, the rest of the file is lost and the Library shows a shortened video with nothing to
  say so. If the client was moving the file, it deletes its own copy after a write that reported success. With
  deletion off nothing is lost, but the truncated asset stays in the Library beside the complete one that a later
  scan imports (the changed file is a new file with another checksum).
- **Recommended solution**, in order of value:
  1. Require more evidence for a deletion than for an import. Record every file of a deleting Watch folder as `imported` (the
     state that the External folders' path already uses) and delete it in `recheck`, at a later scan, only once its
     modified time is older than a set quiet time (I suggest the larger of 15 minutes and two scan intervals).
     `recheck` already hashes the file and compares it with the Library, which also closes part of the READINESS item
     on files rewritten under the same size and time. The import itself stays as fast as it is.
  2. Refuse a container whose own sizes show that it is incomplete: for ISO BMFF (MP4, MOV, HEIC), walk the top-level boxes and
     require each declared size to fit in the file. Treat a failure like an undecodable file (`final` until it
     changes). This also keeps truncated videos out of the Library where nothing is deleted.
  3. WE-2 below.
- **Effort**: M.

### WE-2. The ignore list misses common names of files still being written

- **Severity**: Low. **Confidence**: High. **Confirmed by reading.**
- **Files**: `altitude/src/altitude/core/util/IgnoredFiles.scala:14-16`.
- **Problem**: Scans pass over dot files and `.part`, `.tmp`, `.crdownload`. Not covered: Safari's `<name>.download`
  package (a directory that holds the partial file under its real name), `.partial` (Edge), `.filepart` (WinSCP),
  `.!qB` and `.aria2` (downloaders), `.opdownload`, `~`-prefixed office lock files.
- **Scenario**: A Safari download into a Watch folder stalls; `clip.mp4.download/clip.mp4` is found, rests, and is
  read as in WE-1.
- **Impact**: Widens WE-1; otherwise such files only fail to decode and are read again when they change.
- **Solution**: Add the suffixes, and ignore a directory named `*.download`. The browser's copy of the list
  (`IgnoredFiles.toJson`) follows by itself.
- **Effort**: S.

### WE-3. An Unavailable External folder is not looked at again until the next round

- **Severity**: Low. **Confidence**: High. **Confirmed by running the app.**
- **Files**: `altitude/src/altitude/core/service/scan/ExternalScan.scala:63-67` (a blocked scan drops the watch);
  `altitude/src/altitude/core/service/ExternalFolderService.scala:881-899` (further looks follow only a `Scanned`
  result), `:830-839` (rounds); `altitude/src/altitude/core/models/Settings.scala:609-616` (interval 2 to 360 minutes).
- **Problem**: Once a scan finds the directory unavailable, nothing asks again until the next round. The watch that
  would notice the drive coming back was dropped.
- **Observed**: I moved the directory away and put an empty one in its place (status: Unavailable, "used to contain
  files but is now empty", correct), then moved it back. The status was still Unavailable 105 seconds later and
  changed only on a manual "Scan now". With the interval at its maximum that is up to six hours.
- **Impact**: The folder shows Unavailable, new files are not indexed, and a Recoverable asset whose file is back
  does not return, for up to one interval after the drive is there. Originals are served meanwhile, as that asks the
  disk. Watch folder deletions are not affected: they list the directory itself, which I also observed.
- **Solution**: Probe an Unavailable folder cheaply (exists, listable, not empty, through `DirectoryCalls` with its
  limit) every minute or two, and start a scan when the probe passes.
- **Effort**: S.

### WE-4. The file count of the deletion notice walks any directory on the request thread, with no limit

- **Severity**: Low. **Confidence**: High for the path, **Confirmed by reading**; the cost on a large directory was
  not measured.
- **Files**: `altitude/src/altitude/core/routes/web/partial/WatchFolderController.scala:135-142`, `:215`;
  `altitude/src/altitude/core/service/WatchFolderService.scala:382-391`;
  `altitude/static/js/alpine/components/watch-folder-form.js` (`loadNotice`, on each change of the path).
- **Problem**: `fileCount` runs `DirectoryWalk.walk` over the whole directory an Admin typed, synchronously, and
  builds the full list of files to answer one number. It runs on each change of the path field while deletion is on,
  and each time the edit dialog of a deleting Watch folder opens.
- **Scenario**: An Admin types the path of a share with a million files, or one on a mount that hangs: the request
  thread is held for the whole walk, or for good. READINESS records the hang for an add, an edit and a scan, not for
  this route, which is the first to touch the path.
- **Impact**: A slow dialog and a held request thread; Admin only.
- **Solution**: Count through `DirectoryCalls` with a limit of a few seconds and stop at a cap ("more than 10,000
  files"), without building the list.
- **Effort**: S.

### WE-5. An Admin is not told that a deleting Watch folder also removes emptied subdirectories

- **Severity**: Low. **Confidence**: High. **Confirmed by running the app** (the behavior) and **by reading** (the
  words).
- **Files**: `altitude/src/altitude/core/service/WatchFolderService.scala:1031-1043` (`removeEmptied`);
  `altitude/views/includes/watch_folder_deletion_notice.scala.html`.
- **Problem**: After a delete, each directory it leaves empty is removed, up to the watched one. I saw `trip/day1/`
  and `crash/` go. The notice lists what is deleted and what is kept, and does not mention directories. A directory
  that was there before the Watch folder was set up goes too.
- **Scenario**: A scanner, a camera or a sync client uploads into fixed subfolders (`inbox/CameraA/`). After the
  first import the subfolder is gone, and a client that does not create it again fails from then on.
- **Impact**: A broken ingest that looks unrelated to the app. No file is lost.
- **Solution**: Say it in the notice and in `docs/ui/user-facing-messages.md`. If that is not enough, keep the
  directories directly under the watched one.
- **Effort**: S.

### WE-6. A Watch folder's server path is shown to every holder of Import (design consistency)

- **Severity**: Low, a design preference. **Confirmed by reading.**
- **Files**: `altitude/views/htmx/watch_folders.scala.html:113-117`;
  `altitude/src/altitude/core/routes/web/partial/WatchFolderController.scala:84-88`.
- **Problem**: The card renders the absolute path and the status reason outside the `isAdmin` block, on a route
  gated by `Permission.Import`. For External folders the guide is strict that the path and the reason are an Admin's
  alone (`docs/external-folders.md`, **Status and who is told**). `docs/watch-folders.md` shows the choice was
  deliberate for the Watch folder's own path, so this is an inconsistency to decide on, not a defect.
- **Solution**: Show the path to an Admin only, or record the decision next to the External folders' rule.
- **Effort**: S.

### Already known, not counted as findings

- Deletion on the database's word, no flush before the delete, same size and time with another content, a directory
  swapped for a symbolic link: `docs/READINESS.md` (Data safety) and `docs/watch-folders.md` (**Deletion**).
- A hanging directory holds a dispatcher thread or a transaction: `docs/READINESS.md`.
- A second path to an External folder that the listing cannot tell (six cases): `docs/READINESS.md`.
- A directory emptied on purpose stays Unavailable until Purge now; what the Recovery window costs: `docs/READINESS.md`.
- The History dialog's leftovers: `plans/todo/external-history-dialog-leftovers.md`.

## 4. Improvement opportunities

- **Deletion as a second step for every deleting Watch folder** (WE-1, solution 1). It removes the special case "at
  once where the server has no External folder" (`settle`, `isAtOnce`), so there is one deletion path instead of two,
  and every delete gets the re-hash that only the External path has today.
- **Finish the two verification plans.** The random-scan model test is the best defense for `Losses`, `Relocation`
  and `ExternalReturns`. I would add Watch folders to the crash plan: my one manual kill mid-import recovered
  correctly, but it is not a kept test.
- **A probe for Unavailable folders** (WE-3) would also let the Recovery windows of such a folder move again sooner.
- **Surface the files a deleting Watch folder keeps.** Files kept as `final` (a duplicate of an External asset, a
  file an External folder may have) stay in the directory for good. The Import history lists them as duplicates, but
  the card says nothing. A count on the card ("2 files kept") would answer "why is this still here".
- **Maintainability**: the state that lives only in memory (`ExternalMemory.gaps`, `FilesInFlight`,
  `WatchFolderService.keeping`, `ExternalRemovals.judged`) is each documented where it is, but nowhere as one list.
  A short section "What a restart forgets" in `docs/external-folders.md` would help whoever adds the next one.

### Worth preserving

- `AssetWithData.ownFile` together with `StagingService.holds`: two independent guards before any move or delete.
- One place that deletes (`deleteSource`), with every doubt keeping the file.
- Evidence from the directory itself (`ShownFiles`, `Listing`) instead of comparing two paths.
- `imported` then `recheck`: never deleting on the memory's word alone.
- `Walked.isGone` and the gap counting (`countAnew`): "not found" is not "gone".
- Decisions held to a digest of what the Admin was shown (`shown`, `bound`), for hold decisions and Purge now.
- The append-only history, written in the transaction of its change.
- Strict image decoding: every truncated image I tried was refused.
- Controllers that turn every bad input into a 400, 404 or 409.

## 5. Testing gaps

- A video that decodes while truncated, in a Watch folder with and without deletion, with the writer finishing
  after the import (WE-1). No fixture or test covers an incomplete but decodable file. `TestVideos` can make one.
- Fragmented MP4, MKV and MPEG-TS that are still growing or paused (not tried by me either).
- A file inside a `*.download` directory, and the other in-progress names (WE-2).
- The time from a directory coming back to the folder being Available without a round or a manual scan (WE-3).
- `fileCount` on a large directory and on one that hangs (WE-4); `RealPathsTests` has the stand-ins for a hang.
- A kill of the process while Watch folder files are in the pipeline, as a kept test.
- A device that writes again into a subdirectory the Watch folder removed (WE-5).

## 6. Recommended priorities

1. **WE-1**: delay and re-verify every Watch folder deletion, and refuse incomplete containers. It is the only way to lose a file that I found.
2. **WE-2**: extend the ignore list. An hour, and it narrows WE-1 at once.
3. Run `plans/todo/recovery-crash-and-random-scan-checks.md`, with Watch folders added to the crash points.
4. **WE-3** and **WE-4**: small, and both improve an Admin's first impression of a slow or absent drive.
5. **WE-5** and **WE-6**: a wording change and a decision.

## 7. Remaining uncertainties

**Verified by execution**

- Focused SQLite probe (reverted): three variants of a half-written JPEG in a deleting Watch folder; all refused,
  then imported and deleted correctly once complete.
- A scratch instance (port 8106, SQLite, data and directories in my scratch folder):
  - path rules over HTTP: inside, containing, the same directory through `/tmp` and in another letter case, the Data
    directory, `/`, a relative path; all refused with the right words;
  - a deleting Watch folder beside an External folder: five files imported, kept for 90 s, then deleted with their
    emptied directory; two duplicates of External assets kept as `final`;
  - an External folder changed on disk with no manual scan (the watch started the scans): a case-only rename of a
    directory and of a file, a move between directories, a rewrite with the same picture, accented names, a
    deletion (Recoverable after about 100 s), a storm of 120 files;
  - a directory emptied and brought back (Unavailable, then the Recoverable asset returned with its ID);
  - delete, the History dialog from the root, Restore (17 assets back), the Purge now dialog;
  - 46 malformed requests to both controllers: no 500;
  - `kill -9` during an import of 20 Watch folder files and 12 External files: after the restart 8 dangling assets
    were pruned, all 32 files were imported once, and each of the 20 deleted sources has a stored original with the
    same SHA-256;
  - WE-1, and truncated PNG, GIF, TIFF and non-faststart MP4 (refused).

**Not verified**

- PostgreSQL: not run, by the rules of this review. The lock order was read, not exercised.
- Network mounts, Linux (inotify limits, bind mounts), Windows: everything ran on macOS, APFS, local disk.
- I read `WatchFolderService`, `ExternalFolderService`, `ExternalOriginals`, `DirectoryWalk`, `Listing`,
  `ShownFiles`, `Losses`, `ExternalRemovals`, `ExternalPurges`, `ExternalMemory`, `ExternalScan`, `ExternalRun`, the
  shared helpers and both controllers in full. I did **not** read line by line: `Relocation`, `ExternalMoves`,
  `ExternalReturns`, `ExternalRefreshes`, `ExternalHistory`, `ExternalWatchers`, `DirectoryWatch`, `ScanPace`, the
  DAOs of the External tables, and `LibraryService.removeExternalAssets`, `returnExternalAsset` and
  `restoreExternalAssets`. Their behavior was checked only through the runs above.
- The Admin UI was exercised over HTTP only, not in a browser. Focus, layout and the htmx swaps are not verified.
- Performance on large directories was not measured. The figures in the class comments were not reproduced.
- Purge now and the end of a Recovery window were not carried out on the instance (the dialogs were opened).
- Whether a recorder's fragmented MP4 or MKV passes the rest test in practice depends on the recorder; I showed the
  mechanism with a faststart MP4 and a stalled writer.

**Cleanup**

- Every experiment is reverted: the probe test in `WatchFolderServiceTests`, the scratch `application-dev.conf`.
  `git status --short` prints nothing.
- The scratch instance was stopped by its PID, and the worktree's Mill daemon was shut down.
- Nothing was committed. All temporary files are in my scratch folder.
