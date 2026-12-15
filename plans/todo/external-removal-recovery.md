# Removed External assets: a recovery window and a history

## Goals

From a comparison of the External folders work with `resilience.md`, a design note on file indexers, two gaps were
chosen to close:

- **No recovery window after removal.** An External asset whose file is gone is removed with its albums, Locations,
  Faces and Edit, and purged at once. A file that comes back later is a new asset, and nothing of that work returns.
  The safeguards all come before the removal: two scans at least 90 seconds apart, a day of doubt, the Removal hold.
  `resilience.md` asks for soft deletes and a retention period between deciding that a file is gone and destroying
  what the index holds of it (its section 7).
- **No history an Admin can browse.** What a scan or an Admin removed, and why, is in the server's log as counts. The
  Removal hold dialog shows what is at stake before a decision, and nothing after it. `resilience.md` asks for a log
  that says why every deletion was proposed, approved and executed (its section 15).

Closing the first also closes most of an open item of `docs/READINESS.md`: files that are gone for longer than two scans
and then come back, as where a program moves them out of the directory to work on them, lose their assets. It closes
part of another: of a directory that is moved to another disk slowly, the assets of the first files to go come back once
the path is edited to the new place.

## Decisions

Each was put as a question during the planning session; the answer is the one chosen. D2 and D3 are as a first review
of this plan against the code amended them, and D3, D4 and D7 as a second one did.

| # | Question | Decision |
|---|---|---|
| D1 | While a removed External asset can still come back, where is it? | **Hidden, kept whole.** Gone from the grid, albums, Locations, people and counts at once, as today. Its album and Location memberships, Faces, Edit, metadata values and Preview are kept out of sight. If its file comes back it returns with all of them; at the end of the window it is purged. |
| D2 | How long can it come back? | **30 days by default and at least**, a Setting beside the removal limit. "Purge now" (D7) is the one way to purge sooner. |
| D3 | How is a file that comes back recognized? | **By content, or by the same picture under the same file name**, anywhere in the same External folder: the checksum the asset was made from, or the asset's file name and the same picture by the test a rewritten file already gets (`AssetService.hasPictureOf`: the same media type and dimensions; for a still image the same perceptual hash, for a Video or an animated image the same length and the very Preview the asset has). So a file whose tags a program rewrote while it was away comes back too, though a Video's Faces are then detected anew, as in any refresh of one. One that was both renamed and retagged is a new asset. |
| D4 | What does the history cover? | **The External folders**: each one's removals with every file and why, Removal holds with their reasons, an Admin's decisions, path edits and their proof, pauses and resumes, deletion and restore, returns, and what was purged now or at the end of the window. A deletion lists no files of its own: while its window runs, its entry shows the files that the deleted External folder remembers. Kept as long as a Setting says, never shorter than the recovery window. |
| D5 | An Admin deletes a whole External folder. | **Undo within the window.** The folder and its assets are hidden at once, as now, and kept whole for the window. **Restore** in the history brings the folder back as it was, albums and Faces included, and the next scan catches up with the disk. After the window it is purged. |
| D6 | Where does an Admin read the history? | **Both:** each External folder's dialog shows its own, and a **History** control beside "Add External folder" lists every External folder's, deleted ones included, newest first. |
| D7 | What may an Admin do with a recoverable asset? | **Purge now**: purge it at once, confirmed and recorded. Nothing else (see **Not in this plan**). |

## Settled from the code

Not asked, because the code or an earlier answer decides them. Each can be overturned before the work starts. The second
review's answers to the questions it found are among them.

- **Names.** The span is the **Recovery window**, and an External asset in it is a **Recoverable asset** (glossary;
  `asset.is_recoverable`, "can come back until 14 January"). Its file **comes back** (`ExternalReturns`, beside
  `ExternalMoves`, `ExternalRemovals` and `ExternalRefreshes`). **Purge now** ends the window early (`purgeNow`),
  **Restore** undoes a deletion, and the log is the **External folder history**. In the history and the words an
  External folder is "deleted" and an asset "removed". The Settings are "External folder recovery window (days)"
  (`external_folder.recovery_days`, 30 to 365, 30 by default) and "External folder history (days)"
  (`external_folder.history_days`, 90, 0 keeps it forever, never less than the window).
  - Not "waits": `Losses.Decision.Wait` and the Hold table's "That one waits" are of a file that is not removed yet.
    Not "parked" (`ExternalFileState.Parked`) or "kept" (`KeptFile`, `Losses.whyKept`).
  - Not "Forget now": to forget is to drop a file from the memory (`ExternalFileDao.forget`), and the Trash already
    calls this act Purge. Not "audit log" for the history: that is `audit_event`, the accounts' log.
- **Every removal goes through the window**: what a scan removes unasked, what an Admin removes on a Removal hold, and
  the deletion of the External folder. The removal limit and the hold's rules are unchanged: the window comes after
  the decision that a file is gone, not in its place. What the scans of the last day removed still counts towards the
  limit (`external_removal`), and a return takes nothing off it.
- **The state is the one of an asset marked for purging, with a flag that it is recoverable.** A recoverable asset has
  `is_recycled` and `is_purged` set, as a removed one has today, `recycled_at` as the time of its removal, and the new
  flag. So the queries that leave out what is marked for purging leave it out as they are, among them the Trash's, the
  stats' reconcile at the start and the choice of a Person's cover; with the new flag alone each would have to learn of
  it. The `CHECK` on `asset` that keeps an External asset out of the Trash stays as it is. Content is unique only among
  assets out of the Trash (`asset_01`), so a recoverable asset frees its content as a recycled one does. **A
  recoverable asset is never shown in the Trash**, nor restored, purged or emptied from it.
- **Where its file was is kept with it**: a row for each recoverable asset with its External folder and the relative
  path, size and volume its file had, written and deleted with the flag (a test holds the two to each other). Its
  index by External folder is how a scan and the daily job find recoverable assets. The `external_file` row of a file
  that is gone still goes at a scan's removal: every reader of the memory takes a row with an asset for an original. A
  deletion keeps its rows (below).
- **The window is counted from the removal by the Setting as it is now.** Raising or lowering the Setting applies to
  every recoverable asset, never below 30 days; the Settings page says so.
- **The window does not end while the file may be there unseen.** An asset is purged at the end of its window only once
  a scan has walked the directory after that end (`external_folder.last_scan_at`), and the External folder is not
  paused, Unavailable, on a Removal hold or on an unproven path.
  - A directory with no entry at all is Unavailable while any asset of it is recoverable, as it is today while one is
    an original (`ExternalFileDao.hasOriginals`): that is what a mount point looks like while its volume is away.
    Otherwise an External folder whose assets are all recoverable would take the empty mount point for the directory,
    and its window would end with the drive still away.
  - Nor does it end while the volume that had the file is not mounted where it was, or has none of the files it had (as
    `Losses` tells for the files it remembers), while a directory that may have it cannot be looked into
    (`ClosedDirectory.mayHave`), or while a file found there within the last day is still unread, as that may be it.
  - So a drive that is away for two months costs nothing, and neither does a start whose daily job comes before its
    first scan. The price: a directory emptied on purpose is Unavailable until an Admin purges its recoverable assets
    now, as it is today while assets of it are there.
  - A deleted External folder is scanned no more, so its window ends by the clock.
- **Albums and Locations are kept in a table**, as the removal leaves them, and put back on a return, as Curation's
  Undo puts back the memberships it keeps in memory (`Memberships`). One deleted meanwhile is skipped. Faces are
  recycled and restored as for any recycle (`PersonService.recycleFacesForAssets`, `restoreFacesForAssets`), so a
  Person whose only Faces are on recoverable assets has none to show meanwhile. The Edit, metadata values, Preview,
  edited images and face images stay with the row and in the store.
- **Covers move off a recoverable asset, and come back with it.** A cover left on one would show a hidden asset's face
  on the People tab and in Change's list.
  - The covers on its Faces move off as the purge's first stage moves them (`PersonService.moveCoversOff`), in a
    transaction of their own once the removal has committed: the removal writes those people's counts, and a second
    write of their rows in it would break **A transaction writes a row once**. The daily job moves off any that a crash
    left in between.
  - Each move is kept: the Person, the cover they had and the one they were given. Once a return has committed, the
    cover they had comes back where they still have the one they were given (or none) and the Face is still theirs on
    a live asset, as `setFaceAsCover` checks, in a transaction of its own. It is best effort: a crash in between leaves
    them the cover the move gave them.
  - Nothing tells a cover that a user chose from one picked for them, so every one is kept.
- **A return needs its content free.** Where another asset has taken the content meanwhile (a copy indexed by the same
  External folder, another one, or an upload), the recoverable one stays as it is until its window ends, and the
  history says which asset has the content. A return by picture asks it of both contents: the one the asset was made
  from, which it keeps until it is refreshed, and the one the file has now. An import whose insert of the content has
  not committed fails the return on `asset_01` at its commit, and the file then goes to the import.
- **A return by the same picture is a rewrite, and needs the same file name** (`NameKey`). The asset takes the file's
  content and is refreshed from it, as a rewritten file with the same picture is today: a still image keeps its Faces,
  and a Video's are detected anew, as for any rewritten Video (**A file that was rewritten**,
  `docs/external-folders.md`). The picture alone is no proof: `hasPictureOf` compares the dimensions and a 64-bit hash,
  which the frames of a burst can share, as they can the second they were taken in, so a new frame could take the
  albums and Faces of a removed one. The name is compared first, so only a file with a recoverable asset's name is
  decoded for it. Where more than one recoverable asset of the folder has that name and that picture, none returns: the
  file is a new asset, and the history names the candidates.
- **A deleted External folder keeps its memory**, as it does today until its assets are purged: its `external_file`
  rows stay, while a scan's removal forgets the rows of the files it removes. So the assets that a deletion removed are
  exactly the recoverable assets of the folder that still have a remembered file, and Restore takes back those, with
  their originals. Not by the `recycled_at` stamp: two removals may share one, and an asset restored with no
  remembered file would be a live External asset that nothing removes again.
- **A deleted External folder keeps its directory from the Watch folders' deletions for its whole window**, as it does
  today until its rows are gone, and its path stays refused to a Watch folder. "Purge now" on the deleted folder ends
  both. So one whose drive is away holds up every Watch folder deletion on the server until it is purged or its window
  ends, where today its deletion ends that within minutes. The protection stays, as it is what the Watch folders'
  checks are for, and the way out is shown instead: the Delete dialog says so, the Watch folder card names the deleted
  External folder that holds it up, and the refusal of its path to a Watch folder (`EXTERNAL_PATH_BEING_REMOVED`)
  names the date until which it can be restored and points to Purge now.
- **`finishRemovals` waits for the window.** `ExternalFolderDao.cleared()` takes a deleted External folder only once its
  window has ended or it was purged now, as well as having no asset and no open Import. Otherwise one with no asset,
  never scanned or with its drive away, would be finished as it is deleted, and never restored.
- **Restore checks the path as an edit does, but for whether it can be read, and the name as an add does.** The path is
  asked ahead (`realPaths.askAhead`) and judged under `lockPaths` and the tree's turn by `PathRules.overlap`, against
  the app's own directories, the Watch folders and the Library's live External folders, so one inside it or above it
  refuses it as well as one at it. A drive that is away refuses nothing: the next scan finds the folder Unavailable. A
  live holder of the name at the top level refuses it, a Triaged folder too, in `nameTaken`'s words, and a recycled one
  moves aside. The Admin renames or removes the other one first.
- **Restore brings back what was, and no more.**
  - A Removal hold, an Admin's pause and an unproven path come back as they were. A pause for the owner, who is no
    active Admin any more, ends: the Admin who restores takes the folder over, as a resume does. A scan starts unless
    it is paused.
  - The memory is as old as the deletion, so the first walk after a Restore counts anew for every file that is gone
    (task 1). The path is not marked unproven: after weeks away some files are surely gone, so it would never prove
    itself, and the hold rules and the window already cover a directory that changed.
  - Of the folders it brings back the top one and those of the assets it restores, with every folder above them, as a
    restore from the Trash does. The others were empty already, or hold recoverable assets alone.
  - An asset whose content another has taken meanwhile stays recoverable, and its file becomes a `duplicate`, so that
    it comes back as any does once the content is free (`rereadFreed`). The answer and the history say how many, and
    which assets hold the contents. An import whose insert of such a content has not committed refuses the whole
    Restore, to be tried again, as it does a restore from the Trash (`refusingAContentImportedMeanwhile`).
- **The history is an Admin's**, since it holds paths on the server, file names and reasons. It outlives the External
  folder: each entry keeps the folder's name and path as they were. Every entry is written in the transaction of the
  change it records, so a change that rolls back records nothing.
- **The history is append-only.** Each change is an entry of its own, and no entry or file of one is written again:
  a return, a Purge now and the daily job's purges are entries of their own. What became of a file is read as it is
  shown, from its asset by ID and the entries after it. Who acted is an `AccountSnapshot`, as in `audit_event` and
  `asset.original_owner`, with no key to `account`. Not the audit log itself: `audit_event` is of accounts, has no
  Library and is never pruned.
- **The returns of a scan are one entry.** The first return of a scan opens its entry, as the first file offered opens
  the scan's Import, and each return adds its file in its own transaction. An entry stores no counts where it lists its
  files: they are counted as it is read. So 5,000 files that came back are one entry, and no entry row is written
  twice. The daily job writes one entry for each External folder it purges from, and each Admin action one.
- **Purge now is an entry of its own**, with who purged what. The entry that it purged keeps its file names until the
  history's retention ends it. An entry is pruned with its files once it is older than the Setting and none of its
  assets is recoverable any more, by one join.
- **The pause for an owner's demotion is recorded in the account write**, by one statement over the account's External
  folders in every Library, as `pauseOwnedBy` writes them. READINESS lists it among the statements that are scoped to no
  Library.
- **A large removal stays one statement for each table.** A removal may take 100,000 assets under the tree's turn,
  which every import waits for meanwhile (11 s on PostgreSQL today). The kept memberships and the places of the files are
  each one `INSERT … SELECT`, before the deletes that run already, and the files of a removal's entry go in by multi-row
  inserts. A deletion lists no files of its own (D4). An entry's files page by path, 50 at a time, with no cap, so that
  a single file's Purge now is reachable on any page.
- **No new migration**: both `all.sql` files are edited in place, as the schema rule says.

## How it works

```
file there ──two scans miss it──▶ gone ──rules of Losses──▶ removed: recoverable (hidden, kept whole)
                                                              │
               ┌──────────────────────────────────────────────┼─────────────────────────────────┐
               ▼                                              ▼                                 ▼
   its file comes back (content, or picture     an Admin purges it now              the window has ended and a scan
   and name)                                    → purged, as today                  has looked since (daily job)
   → returns with albums, Locations, Faces                                          → purged, as today
```

- **A removal** (`LibraryService.removeExternalAssets`) recycles the assets and marks them for purging, as today, and as
  recoverable, keeps where their files were and their memberships in the new tables, recycles their Faces and moves the
  Library's stats, in one transaction, and queues nothing for purging. A scan's removal then forgets their
  `external_file` rows, as today: the directory no longer has those files. Once it has committed, the covers on their
  Faces move off.
- **A return** is found as a scan reads a new file, before that is offered to the import. Where the file's content, or
  its name and picture, are those of one recoverable asset of the same External folder, the scan takes that asset back
  and imports nothing: out of the Trash state, at the file's path, with its memberships and Faces back, in one
  transaction under the tree's turn. A return by picture is then refreshed from the file. The scan's entry in the
  history records each return, and once one has committed, the covers moved off its Faces come back. It cannot wait for
  the import's completion: by then the new asset has its row, its checksum and its Faces
  (`LibraryService.persistAndIndex`, `RecognizeFacesFlow`), and `asset_01` allows one live asset for a content.
- **The end** is a daily job beside the prune of the Import history: the assets whose window has ended, and that
  nothing holds up (**Settled from the code**), are recoverable no more and go through the purge as today. So do those
  of "Purge now". Either clears the flag in a transaction and queues the assets once it has committed, and a return
  locks only assets that have the flag. So an asset either returns or is purged, never both.
- **A deleted External folder** is marked removed with the time, its folders go out of sight, and its assets are
  recoverable as above, while it keeps its memory. **Restore** undoes all of it for the assets that still have a
  remembered file, and starts a scan unless it is paused. At the end of the window, or on "Purge now", the purge and
  `finishRemovals` run as today.

## Changes

### A. Two scans with no gap between them

1. **The count of the scans starts anew after a gap.** `gone_at` is stamped once, so a file that one scan missed before a
   stop, a pause or an outage is removed by the first scan after it. The first walk after a start, a resume, a return
   from Unavailable or a Restore (task 15) counts anew for every file that is gone (`ExternalFileDao.maybeSeen`, in
   `ExternalMemory.written`), so two walks with no gap between them have to miss it. Red first in
   `ExternalFolderRemovalTests`, on both engines. It needs nothing of the rest, so it comes first.

### B. The recoverable state

2. **Schema**, both `all.sql`:
   - the flag on `asset` that it is recoverable, and a `CHECK` that lets only an External asset that is marked for
     purging be recoverable;
   - the table of where the files of recoverable assets were (the asset, its External folder, the relative path, size
     and volume), with its index by External folder, its deletes cascading from the asset;
   - the table of kept album and Location memberships, its deletes cascading from the asset, the album and the
     Location;
   - the table of the covers moved off (the Person, the cover they had, the one they were given), its deletes
     cascading from the Person and from either Face.

   `RowColumnTests` and `RepositoryIsolationTests` take them.
3. **The Setting** `external_folder.recovery_days` (30 to 365, 30 by default), a Live Setting beside the removal limit, on
   the Settings page with words saying that it applies to every recoverable asset.
4. **`removeExternalAssets` keeps** in place of purging:
   - recycled with its time, marked for purging and recoverable (`AssetDao.setRemoved` writes them at once);
   - where its file was, one `INSERT … SELECT` from the files' memory before the caller's `after` forgets it;
   - memberships into their table, also one `INSERT … SELECT`;
   - Faces recycled and stats moved, nothing queued.

   Once it has committed, the covers move off its Faces (`moveCoversOff`), each move kept. The removal by a scan and
   an Admin's "Remove N assets" both go through it.
5. **No read shows a recoverable asset.** Those that leave out what is marked for purging do already. What is left is
   the reads that do not ask:
   - reads by ID first (`getById`): Asset detail and the preview and download routes;
   - the Delete dialog's counts (`ExternalFolderService.workOf`, which reads every asset of the folder);
   - `AssetDao.getWork`, which has to read a recoverable asset's albums and Locations from the kept table for Purge
     now's confirmation.

   One test lists every read that could show one, and fails on a new one that does: the Trash's results, counts,
   Select all, purge, restore and emptying; those by ID; the map; folder, album, Location and Person counts; Curation
   and Sequences; covers. The rule goes into `docs/library-operations.md` (**Do**).
6. **The purge takes no recoverable asset.**
   - `AssetDao.getPurgePending`, which each start queues, and `lockPurged` leave them out.
   - The queue's first stage (`DeletePersonFilesFlow`) drops one before any cover moves or file goes: the files go
     before the row, so a refusal by the last stage would come after the Preview, the edited images and the face
     images were gone.
   - `LibraryService.deletePurgedAsset`, which ignores the answer of `lockPurged` today, deletes only a row that it has
     locked so.
7. **Nothing writes a recoverable asset** but its return, its purge, Purge now and an account write, which moves an
   account's assets to another owner and rewrites their importer records whatever their state (`AssetDao.reassignOwner`,
   `rewriteImporterRecords`). A restore from the Trash, a Move, a Batch op, a recycle, a rename and an Edit leave it out
   or refuse it, and a test of each says which.

### C. Coming back

8. **Finding it.** Once a scan has read a new file (`ExternalScan.take`), and before it offers that to the import, it
   looks for a recoverable asset of the same External folder with the file's checksum, then for one with its name and
   its picture (`hasPictureOf`). What is recoverable is read once for a scan, by the index of task 2 and only the
   columns that it needs, and not at all for an External folder that has none.
9. **The return** (`ExternalReturns`), in one transaction under the tree's turn and in the **Lock order**.
   - It asks what a completion asks (`requireAsRead` before it, `requireOpenFor` in it).
   - The asset comes out of the Trash state, into the folder that mirrors the file's directory under its name
     (`ensurePath`, as `placeExternalAssets` does), its row written once.
   - Its memberships are put back from the table (skipping an album or a Location deleted meanwhile), its Faces restored
     and the stats moved back, and its place in the table of where its file was goes.
   - The file becomes its original: `indexed` after a return by content. After one by picture it is `changed`, with the
     content it has and as the same picture, so the scans hand the asset to the refresh queue as they do for any
     rewritten file (`Losses.toRefresh`): a still image keeps its Faces, and a Video's are detected anew.
   - No Import file is written, as for a file that was moved. The file goes into the scan's entry of the history.

   Once it has committed, the covers that were moved off its Faces come back (**Settled from the code**).
10. **When it does not return**: the content taken by another asset, more than one recoverable asset with the name and
    the picture, the file in another External folder, an import of the content whose insert has not committed (which
    fails the return on `asset_01` at its commit). The file is offered to the import as today; the history says why the
    recoverable asset did not take it.
11. **Locks.** A PostgreSQL test for each new pair:
    - a return against an account write on its owner, against Purge now of the same asset, against the daily job,
      against a deletion of its album, and against an import of the same content whose insert has not committed;
    - Restore against the daily job, against Purge now, and against an add of an External folder at its path.

    Each transaction writes a row once (**Lock order**).

### D. The end of the window, and Purge now

12. **The daily job**, with the prune of the Import history and the sweep of spent folders, and once at startup.
    - The recoverable assets whose window has ended, and that nothing holds up (**Settled from the code**), are
      recoverable no more and are queued for the purge once that has committed.
    - `ExternalFileDao.hasOriginals`, which tells an emptied directory from an empty one, counts recoverable assets too.
    - A deleted External folder whose window has ended is finished (`finishRemovals`).
    - It moves the covers off any recoverable asset that a crash left a cover on.
    - The history has one entry for each External folder it purged from.
13. **Purge now** (`ExternalFolderService.purgeNow`): an Admin purges at once what one entry of the history keeps
    recoverable, one file's asset of it, or a deleted External folder. It is refused once those came back or were
    purged, and answers what it purged. It asks nothing of the window or of the directory, and clears the flag and
    queues as task 12 does. Confirmed in the dialog with what goes with the assets (`includes/asset_work`), and recorded
    as an entry of its own.

### E. Deleting an External folder, and Restore

14. **`remove(id)` keeps.** In one transaction:
    - the External folder is marked removed with the time;
    - its folders go out of sight and out of the Trash's lists;
    - its assets are recoverable (task 4), their places read from its memory, which stays: the deletion forgets no
      file.

    Its name is free at once, as today, and so is its path for another External folder of the Library. Watch folders
    stay kept from its directory. `ExternalFolderDao.cleared()` takes it only once its window has ended or it was
    purged now.
15. **`restore(id)`**: an Admin, within the window.
    - It is refused where the path or the name is held meanwhile, or the window has passed, by the checks of **Settled
      from the code**.
    - It clears the removal and brings back the assets that still have a remembered file, with their memberships, Faces
      and covers, and their folders. It makes the Admin the owner where needed, and starts a scan unless the folder is
      paused.
    - Assets that a scan removed before the deletion stay recoverable, and so does one whose content another has taken,
      its file a `duplicate`.

    Refusals, the restored state, a content taken and a paused folder are tested on both engines.
16. **The Watch folders**: `everywhere()` and the path rules keep a deleted External folder through its window (they do
    until its rows are gone today). Test that one deleted and purged now no longer holds up a Watch folder's
    deletions, and that while its directory cannot be listed it holds them up as an External folder does.

### F. The history

17. **Schema**, both `all.sql`.
    - One table of entries: the Library, the External folder's ID with its name and path as they were, the time, the
      kind, who as an `AccountSnapshot` (none for a scan), the reason as a code with its parameters, and counts only
      where it lists no files (a deletion).
    - One table of its files: path, asset ID, why.
    - Neither has a key to `external_folder`, `asset` or `account`, so both outlive them; both go with the Library.
    - No row of either is updated.
18. **The writers**, each in the transaction it records:
    - a removal by a scan (each file, and why it was taken for gone);
    - an Admin's "Remove N assets" (what was removed, and what was kept with `Losses.whyKept`);
    - a Removal hold begun, with its reasons (`HoldReason`), and ended (by itself or by a decision); changes accepted;
    - a path edited, and proven;
    - paused and resumed, by whom or by the owner's demotion (in the account write, **Settled from the code**);
    - unavailable and available again, once each way;
    - deleted, restored, purged now;
    - the returns of a scan, one entry opened by the first;
    - the daily job's purges.
19. **The Setting** `external_folder.history_days` (90; 0 keeps it forever) and its daily prune beside the Import
    history's. A cross rule (`Settings.CrossRule`) refuses a history shorter than the recovery window, 0 aside, and
    reports it on the recovery window's field where that one is raised past it. An entry with assets that are still
    recoverable is never pruned.
20. **Reads**: `history(externalFolderId)` and `history()` for the Library, newest first, 20 a page as the Import history
    (`Const.ImportHistory`). `entryFiles(entryId)` pages by path, 50 a page, with no cap, and with what became of each
    file, read from its asset and the entries after it. A deletion's entry reads the deleted External folder's memory
    while its window runs. A read costs what it shows (a test of the plans, as `ImportServiceTests` has).

### G. The page

21. **The External folder dialog** gains its history: the newest entries, "Show more", each with when, what, who (or
    "a scan"), the counts and the reason in words; an entry opens to its files with what became of each and why.
    Recoverable assets say until when they can come back, with "Purge now". One whose window has ended and that is still
    recoverable says what for: the drive, a resume, a decision on the hold or the new path, or the next scan.
22. **"History"** beside "Add External folder", for an Admin: every External folder's entries, deleted ones included,
    in a dialog of its own. A deleted External folder within its window offers **Restore** and **Purge now**, each
    confirmed, with its refusals at the button.
23. **Words.** New and changed texts go in `MESSAGES.md`.
    - The Delete dialog: the assets leave the Library now and are purged after the window unless the folder is
      restored, and while its drive is away it holds up the Watch folders' deletions.
    - The Remove and the hold dialogs: removed assets can come back until a date. "If its file comes back later, it is
      a new asset" goes.
    - The External folder dialog's line for gone files follows.
    - The Watch folder card names a deleted External folder that holds up its deletions.
    - `EXTERNAL_PATH_BEING_REMOVED` names the date until which the External folder can be restored, and points to Purge
      now.
24. **Routes** under `/htmx/external-folders/r/:repoId`, every one `@requireAdmin`, with rows in `RouteTableTests` and
    tests as a User with every Permission and as a Guest. The routes of a deleted External folder answer it within its
    window, and 404 after.
25. **Style guide**: an entry of each kind, the file list, a recoverable asset's line, and the two confirmations.
26. **Browser checks**, both themes, keyboard alone: a file deleted and put back after the removal (by content, and
    with its tags rewritten), a deleted External folder restored, Purge now, a refusal of Restore, a long history.

### H. Guides and readiness

27. `CONTEXT.md`:
    - new entries: **Recovery window**; **Recoverable asset** (Avoid: Waiting, Parked, Kept, Soft-deleted, Pending
      purge); **External folder history** (Avoid: Audit log, Activity log);
    - amended: **External asset** (it can come back within the window), **External folder** (the Undo of a deletion),
      **Unavailable** (an emptied directory while assets of it are recoverable).
28. The guides, as the docs are laid out since they were reorganized:
    - A topic doc of its own, `docs/external-recovery.md`, with a row in the root `AGENTS.md`: recoverable assets,
      returns, the end of the window, Purge now, Restore and the history. `docs/external-folders.md` is at 31 KB of its
      40 KB, and points there. Its **Do** (a removal no longer loses what the Library holds of an asset) and
      **Removing an External folder** (the deletion keeps its memory through the window) change.
    - `docs/library-operations.md`: **The purge queue** (the first stage drops a recoverable asset; an External asset
      is queued at the end of its window), and the read rule of task 5 in **Do**.
    - `docs/watch-folders.md`: **Beside an External folder**, where an Admin who does not want to wait now purges the
      deleted External folder now too.
    - `docs/concurrency.md`: **What each writer takes** gains the return, the end of the window, Purge now, Restore and
      the moves of covers off and back.
    - `docs/faces.md`: **Covers and people with no Face**, and **The count of a Person** for a removal and a return.
    - `docs/runtime.md`: **Settings** (the two, and their cross rule) and **Startup** (the end of the window at the
      start).
    - `docs/database.md`: **Schema guards** (the `CHECK`, and the flag held to its row).
    - `docs/ui/explorer.md` (**External folders in the explorer**: the history in the dialog), `docs/ui/dialogs.md`
      (the confirmations), `docs/ui/pages.md` (**Settings screen**, and **Watch folders on the page** for the card).
    - `docs/test-coverage.md`, `docs/testing-cookbook.md`.
29. `docs/READINESS.md`:
    - Close the item on files gone for longer than two scans, but for a file that was both renamed and retagged
      meanwhile and one that went to another External folder.
    - Of a directory moved to another disk slowly, the first files to go come back once the path is edited to it.
    - Say what the window costs: on disk (Previews, edited images and face images of recoverable assets); in
      protection (a deleted External folder holds up Watch folder deletions while its drive is away); and in status (an
      emptied directory is Unavailable until its recoverable assets are purged now).
    - Note that the history keeps file names until it is pruned, also of purged assets.
    - Add the history's statement for a demotion's pause to the statements scoped to no Library.
30. `README-DOCKER.md`, `README-NATIVE.md` and `docs/guide.draft.md`: what deleting an External folder does now, how
    to restore one, and the two Settings.

## Verification

- **Hidden whole.** A recoverable asset is in no search, album, Location, Person, count, map, Trash list or Curation,
  and Asset detail by its ID answers 404 (task 5), on both engines. None of its Faces is a Person's cover meanwhile.
  Its albums, Locations, Faces with their people, Edit, metadata values and Preview are exactly as before after it
  returns, and so is a cover that nobody changed meanwhile.
- **No gap.** A file that one scan missed before a stop, a pause, an outage or a deletion and Restore is not removed by
  the first scan after it, and is by the next that misses it 90 seconds later (task 1).
- **Returns.**
  - By content at the same path and at another; by picture after a program rewrote its tags; a video by content, and
    by the same picture with its Faces detected anew.
  - None where two recoverable assets share the name and the picture, where another asset took either content, or
    where an import of the content had not committed.
  - Another frame of a burst, with the hash of a recoverable asset and another name, takes nothing and is a new asset.
  - The returns of a scan are one entry of the history.
- **The end.**
  - The daily job and a startup purge what has ended, and nothing while: the External folder is paused, Unavailable,
    on a Removal hold or on an unproven path; no scan has walked the directory since the end; a new file there is
    unread; the volume that had the file is away; a directory that may hold it cannot be read; or every asset of the
    folder is recoverable and the directory has no entry. A test of each, and of a start with the drive away.
  - Lowering the Setting shortens the window, and a value below 30 is refused, as is a history shorter than the window.
  - Purge now of an entry, of a file, of a deleted folder, each before the window ends.
  - A start queues no recoverable asset for the purge. One handed to the purge queue keeps its row, Preview, edited
    images and face images.
- **Delete and Restore.**
  - Restore brings back exactly the assets with a remembered file, and a scan after it catches up with files changed
    meanwhile.
  - One whose content was taken stays recoverable, and comes back once the content is free.
  - A folder paused by an Admin comes back paused and is not scanned; one paused for its owner is taken over.
  - Restore is refused where another External folder holds the path, inside or above it too, where the name is held,
    or where the window passed. A drive that is away refuses nothing.
  - A deleted folder with no asset can be restored until its window ends.
- **History.** An entry for each kind, in the transaction of its change (none after a rollback); no row of the history
  written twice; the prune and its floor, and no prune while an asset of an entry is recoverable; reads by the page,
  with an entry of 100,000 files read to its last page.
- **Scale.** The removal of 100,000 assets is measured on both engines and recorded beside today's 11 s in the comment of
  `removeExternalAssets`. Its statements do not grow with the assets, as `LibraryServiceRestoreTests` holds a restore's
  to (`ExternalFolderScaleTests`).
- **Watch folders.** A deleted External folder holds up Watch folder deletions while its directory cannot be listed, and
  no more once it is purged now.
- **Crashes.** A kill between a removal and a return, during a return, between a removal and the move of its covers,
  and during the daily job leaves nothing half-done: a second JVM runs the start's tasks on the same data and checks
  every asset, as the final review of the External folders did.
- **Never written.** The directory comparison of `ExternalFolderDeletionTests` extended through a deletion, a Restore
  and a return.
- **Random scans** of moves, deletions, rewrites and returns over thousands of seeds, as the External folders work was
  fuzzed: no asset lost or misplaced, and each return lands on the right asset.
- **By hand.** A folder of photos moved out of the directory for a few days and back, its tags edited meanwhile.

## Not in this plan

- Bringing a recoverable asset back without its file, and seeing its Preview from the history (the other answers to
  D7).
- A return from another External folder, an upload or a Watch folder (the other answer to D3).
- A return of a file that was both renamed and retagged. A follow-up could match by the perceptual hash and the capture
  time to the sub-second, which `CaptureDateResolver` keeps so that burst frames stay in order, where a camera writes
  sub-seconds.
- A history of every destructive action: purges, recycles, a Watch folder's deletions of source files, deletions of
  folders, albums and accounts (the other answer to D4).
- The Faces that a refresh replaces, where a file is rewritten with another picture. A follow-up of its own: keep them for
  the window, and put them back once the file has its former content again.
- Writing returns in groups, as moves are written (`ExternalMoves`), if 5,000 returns, each under the tree's turn, prove
  slow.
- Calling the removal of an External folder a deletion in the code too (`remove`, `is_removed`, `finishRemovals`), as
  the words do.
- A recovery window for the Trash, which never empties by itself.
- Notifying an Admin outside the app when assets are removed or held.
