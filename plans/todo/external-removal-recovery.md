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
and then come back, as where a program moves them out of the directory to work on them, lose their assets.

## Decisions

Each was put as a question during the planning session; the answer is the one chosen. D2 and D3 are as a later review of
this plan against the code amended them.

| # | Question | Decision |
|---|---|---|
| D1 | While a removed External asset waits for its file to come back, where is it? | **Hidden, kept whole.** Gone from the grid, albums, Locations, people and counts at once, as today. Its album and Location memberships, Faces, Edit, metadata values and Preview are kept out of sight. If its file comes back it returns with all of them; at the end of the window it is purged. |
| D2 | How long does it wait? | **30 days by default and at least**, a Setting beside the removal limit. "Forget now" (D7) is the one way to purge sooner. |
| D3 | How is a file that comes back recognized? | **By content, or by the same picture under the same file name**, anywhere in the same External folder: the checksum the asset was made from, or the asset's file name and the same picture by the test a rewritten file already gets (`AssetService.hasPictureOf`: same media type and dimensions, and for a still image the same perceptual hash). So a file whose tags a program rewrote while it was away comes back too. One that was both renamed and retagged is a new asset. |
| D4 | What does the history cover? | **The External folders**: each one's removals with every file and why, Removal holds with their reasons, an Admin's decisions, path edits and their proof, pauses and resumes, deletion and restore, returns, and what was forgotten or purged at the end of the window. Kept as long as a Setting says, never shorter than the recovery window. |
| D5 | An Admin deletes a whole External folder. | **Undo within the window.** The folder and its assets are hidden at once, as now, and kept whole for the window. **Restore** in the history brings the folder back as it was, albums and Faces included, and the next scan catches up with the disk. After the window it is purged. |
| D6 | Where does an Admin read the history? | **Both:** each External folder's dialog shows its own, and a **History** control beside "Add External folder" lists every External folder's, deleted ones included, newest first. |
| D7 | What may an Admin do with a removed asset that waits? | **Forget now**: purge it at once, confirmed and recorded. Nothing else (see **Not in this plan**). |

## Settled from the code

Not asked, because the code or an earlier answer decides them. Each can be overturned before the work starts.

- **Names.** The span is the **Recovery window** (glossary), and an External asset in it **waits for its file**. The
  Settings are "External folder recovery window (days)" (`external_folder.recovery_days`, 30 to 365, 30 by default) and
  "External folder history (days)" (`external_folder.history_days`, 90, 0 keeps it forever, never less than the window).
  Alternatives for the state: "kept", "parked", "removed for now".
- **Every removal goes through the window**: what a scan removes unasked, what an Admin removes on a Removal hold, and
  the deletion of the External folder. The removal limit and the hold's rules are unchanged: the window comes after
  the decision that a file is gone, not in its place. What the scans of the last day removed still counts towards the
  limit (`external_removal`), and a return takes nothing off it.
- **The state is the one of an asset marked for purging, with a flag that it waits.** An External asset that waits has
  `is_recycled` and `is_purged` set, as a removed one has today, `recycled_at` as the time of its removal, and the new
  flag. So the queries that leave out what is marked for purging leave it out as they are, among them the Trash's, the
  stats' reconcile at the start and the choice of a Person's cover; with the new flag alone each would have to learn of
  it. The `CHECK` on `asset` that keeps an External asset out of the Trash stays as it is. Content is unique only among
  assets out of the Trash (`asset_01`), so a waiting asset frees its content as a recycled one does. **A waiting asset
  is never shown in the Trash**, nor restored, purged or emptied from it.
- **The window is counted from the removal by the Setting as it is now.** Raising or lowering the Setting applies to
  every asset that waits, never below 30 days; the Settings page says so.
- **The window does not end while the directory cannot be seen.** An asset is purged at the end of its window only if a
  scan has walked the directory after that end (`external_folder.last_scan_at`), and the External folder is not paused,
  Unavailable, on a Removal hold or on an unproven path. A file found there within the last day that is still unread
  holds it up too, as it may be the asset's. So a drive that is away for two months costs nothing, and neither does a
  start whose daily job comes before its first scan. A deleted External folder is scanned no more, so its window ends by
  the clock.
- **Albums and Locations are kept in a table**, as the removal leaves them, and put back on a return, as Curation's
  Undo puts back the memberships it keeps in memory (`Memberships`). One deleted meanwhile is skipped. Faces are
  recycled and restored as for any recycle (`PersonService.recycleFacesForAssets`, `restoreFacesForAssets`), so a
  Person whose only Faces wait has none to show meanwhile. The Edit, metadata values, Preview, edited images and face
  images stay with the row and in the store.
- **A return needs its content free.** Where another asset has taken the content meanwhile (a copy indexed by the same
  External folder, another one, or an upload), the waiting one stays where it is until its window ends, and the
  history says which asset has the content. A return by picture asks it of both contents: the one the asset was made
  from, which it keeps until it is refreshed, and the one the file has now.
- **A return by the same picture is a rewrite, and needs the same file name** (`NameKey`). The asset takes the file's
  content and is refreshed from it, keeping its Faces, as a rewritten file with the same picture is today. The picture
  alone is no proof: `hasPictureOf` compares the dimensions and a 64-bit hash, which the frames of a burst can share, as
  they can the second they were taken in, so a new frame could take the albums and Faces of a removed one. The name is
  compared first, so only a file with a waiting asset's name is decoded for it. Where more than one waiting asset of the
  folder has that name and that picture, none returns: the file is a new asset, and the history names the candidates.
- **A deleted External folder keeps its directory from the Watch folders' deletions for its whole window**, as it does
  today until its rows are gone, and its path stays refused to a Watch folder. "Forget now" on the deleted folder ends
  both. So a deleted External folder whose drive is away holds up Watch folder deletions until it is forgotten or its
  window ends; its entry in the history says so.
- **Restore is refused** where the folder's name is taken at the top level, or its path by another External folder of
  the Library, meanwhile. The refusal names which; the Admin renames or removes the other one first. The Admin who
  restores becomes the owner where the owner is no active Admin any more, as for a resume.
- **The history is an Admin's**, since it holds paths on the server, file names and reasons. It outlives the External
  folder: each entry keeps the folder's name and path as they were. Every entry is written in the transaction of the
  change it records, so a change that rolls back records nothing.
- **"Forget now" keeps the entry**, marked forgotten and by whom, with its file names until the history's retention
  ends it. An entry with assets that still wait is never pruned.
- **No new migration**: both `all.sql` files are edited in place, as the schema rule says.

## How it works

```
file there ──two scans miss it──▶ gone ──rules of Losses──▶ removed, waits for its file (hidden, kept whole)
                                                              │
               ┌──────────────────────────────────────────────┼─────────────────────────────────┐
               ▼                                              ▼                                 ▼
   its file is back (content, or picture        an Admin forgets it now             the window has ended and a scan
   and name)                                    → purged, as today                  has looked since (daily job)
   → returns with albums, Locations, Faces                                          → purged, as today
```

- **A removal** (`LibraryService.removeExternalAssets`) recycles the assets and marks them for purging, as today, and as
  waiting, keeps their memberships in the new table, recycles their Faces and moves the Library's stats, in one
  transaction, and queues nothing for purging. Their `external_file` rows go, as today: the directory no longer has those
  files.
- **A return** is found as a scan reads a new file, before that is offered to the import. Where the file's content, or
  its name and picture, are those of one waiting asset of the same External folder, the scan takes that asset back and
  imports nothing: out of the Trash state, at the file's path, with its memberships and Faces back, in one transaction
  under the tree's turn. A return by picture is then refreshed from the file. The history records each return. It cannot
  wait for the import's completion: by then the new asset has its row, its checksum and its Faces
  (`LibraryService.persistAndIndex`, `RecognizeFacesFlow`), and `asset_01` allows one live asset for a content.
- **The end** is a daily job beside the prune of the Import history: the assets whose window has ended, and whose
  directory a scan has looked into since (**Settled from the code**), wait no more and go through the purge as today. So
  do those of "Forget now". Either clears the flag in a transaction and queues the assets once it has committed, and a
  return locks only assets that have the flag. So an asset either returns or is purged, never both.
- **A deleted External folder** is marked removed with the time, its folders go out of sight, and its assets wait as
  above. **Restore** undoes all of it for the assets that the deletion removed (those carrying its `recycled_at`
  stamp, as a Curation Undo restores only the frames that carry its own) and starts a scan. At the end of the window,
  or on "Forget now", the purge and `finishRemovals` run as today.

## Changes

### A. Two scans with no gap between them

1. **The count of the scans starts anew after a gap.** `gone_at` is stamped once, so a file that one scan missed before a
   stop, a pause or an outage is removed by the first scan after it. The first walk after a start, a resume or a return
   from Unavailable counts anew for every file that is gone (`ExternalFileDao.maybeSeen`, in `ExternalMemory.written`),
   so two walks with no gap between them have to miss it. Red first in `ExternalFolderRemovalTests`, on both engines. It
   needs nothing of the rest, so it comes first.

### B. The waiting state

2. **Schema**, both `all.sql`: the flag on `asset` that it waits; a `CHECK` that lets only an External asset wait that is
   marked for purging; an index of the waiting assets by External folder; the table of kept album and Location
   memberships, with its deletes cascading from the asset, the album and the Location. `RowColumnTests` and
   `RepositoryIsolationTests` take them.
3. **The Setting** `external_folder.recovery_days` (30 to 365, 30 by default), a Live Setting beside the removal limit, on
   the Settings page with words saying that it applies to every asset that waits.
4. **`removeExternalAssets` keeps** in place of purging: recycled with its time, marked for purging and waiting
   (`AssetDao.setRemoved` writes the three at once), memberships into the table, Faces recycled, stats moved, nothing
   queued. The removal by a scan and an Admin's "Remove N assets" both go through it.
5. **No read shows a waiting asset.** Those that leave out what is marked for purging do already. What is left is the
   reads that do not ask, reads by ID first (`getById`): Asset detail and the preview and download routes. One test lists
   every read that could show one, and fails on a new one that does: the Trash's results, counts, Select all, purge,
   restore and emptying; those by ID; the map; folder, album, Location and Person counts; Curation and Sequences. The
   rule goes into `altitude/AGENTS.md`.
6. **The purge takes no asset that waits.** `AssetDao.getPurgePending`, which each start queues, and `lockPurged` leave
   them out, and `LibraryService.deletePurgedAsset`, which ignores the answer of `lockPurged` today, deletes only a row
   that it has locked so.
7. **Nothing writes a waiting asset** but its return, its purge and Forget now: a restore from the Trash, a Move, a
   Batch op, a recycle, a rename and an Edit leave it out or refuse it, and a test of each says which.

### C. Coming back

8. **Finding it.** Once a scan has read a new file (`ExternalScan.take`), and before it offers that to the import, it
   looks for a waiting asset of the same External folder with the file's checksum, then for one with its name and its
   picture (`hasPictureOf`). What waits is read once for a scan, by the index of task 2, and not at all for an External
   folder that has none.
9. **The return**, in one transaction under the tree's turn and in the **Lock order**. It asks what a completion asks
   (`requireAsRead` before it, `requireOpenFor` in it). The asset comes out of the Trash state, into the folder that
   mirrors the file's directory under its name (`ensurePath`, as `placeExternalAssets` does), its memberships put back
   from the table (skipping an album or a Location deleted meanwhile), its Faces restored and the stats moved back. The
   file becomes its original: `indexed` after a return by content. After one by picture it is `changed`, with the content
   it has and as the same picture, so the scans hand the asset to the refresh queue as they do for any rewritten file
   (`Losses.toRefresh`), Faces kept. No Import file is written, as for a file that was moved.
10. **When it does not return**: the content taken by another asset, more than one waiting asset with the name and the
    picture, the file in another External folder. The file is offered to the import as today; the history says why the
    waiting asset did not take it.
11. **Locks.** A PostgreSQL test for each new pair: a return against an account write on its owner, against Forget
    now of the same asset, against the daily job, against a deletion of its album. Each transaction writes a row once
    (**Lock order**).

### D. The end of the window, and Forget now

12. **The daily job**, with the prune of the Import history and the sweep of spent folders, and once at startup: the
    waiting assets whose window has ended, and whose directory a scan has looked into since (**Settled from the code**),
    wait no more and are queued for the purge once that has committed. A deleted External folder whose window has ended
    is finished (`finishRemovals`). The history records how many.
13. **Forget now** (`ExternalFolderService.forget`): an Admin purges at once what one entry of the history keeps
    waiting, one file's asset of it, or a deleted External folder. It is refused once those are back or purged, and
    answers what it purged. It asks nothing of the window or of the directory, and clears the flag and queues as task 12
    does. Confirmed in the dialog with what goes with the assets (`includes/asset_work`).

### E. Deleting an External folder, and Restore

14. **`remove(id)` keeps**: the External folder is marked removed with the time, its folders go out of sight and out of
    the Trash's lists, and its assets wait (task 4), all in one transaction. Its name is free at once, as today, and
    so is its path for another External folder of the Library. Watch folders stay kept from its directory.
15. **`restore(id)`**: an Admin, within the window; refused where the name or the path was taken meanwhile, or the
    window has passed. It clears the removal, brings back the folders and the assets that the deletion removed, with
    their memberships and Faces, makes the Admin the owner where needed, and starts a scan. Assets that a scan removed
    before the deletion stay waiting. Refusals and the restored state are tested on both engines.
16. **The Watch folders**: `everywhere()` and the path rules keep a deleted External folder through its window (they do
    until its rows are gone today). Test that one deleted and forgotten no longer holds up a Watch folder's deletions.

### F. The history

17. **Schema**, both `all.sql`: one table of entries (the Library, the External folder's ID with its name and path as
    they were, the time, the kind, the Admin or none for a scan, counts, the reason as a code with its parameters,
    whether it was forgotten and by whom) and one of its files (path, asset ID, what became of it, why). Neither has a
    key to `external_folder` or to `asset`, so both outlive them; both go with the Library.
18. **The writers**, each in the transaction it records: a removal by a scan (each file, and why it was taken for
    gone); an Admin's "Remove N assets" (what was removed, and what was kept with `Losses.whyKept`); a Removal hold
    begun, with its reasons (`HoldReason`), and ended (by itself or by a decision); changes accepted; a path edited
    and proven; paused and resumed, by whom or by the owner's demotion; unavailable and available again, once each
    way; deleted, restored, forgotten; each return; the daily job's purges.
19. **The Setting** `external_folder.history_days` (90; 0 keeps it forever; refused below the recovery window), and its
    daily prune beside the Import history's. An entry whose assets still wait is never pruned.
20. **Reads**: `history(externalFolderId)` and `history()` for the Library, newest first, paged and clamped as the
    Import history is (`Const.ImportHistory`), and `entryFiles(entryId)` paged. A read costs what it shows (a test of
    the plans, as `ImportServiceTests` has).

### G. The page

21. **The External folder dialog** gains its history: the newest entries, "Show more", each with when, what, who (or
    "a scan"), the counts and the reason in words; an entry opens to its files with what became of each and why. Assets
    that wait say until when they can come back, with "Forget now". One whose window has ended and that waits on says
    what for: the drive, a resume, a decision on the hold or the new path, or the next scan.
22. **"History"** beside "Add External folder", for an Admin: every External folder's entries, deleted ones included,
    in a dialog of its own. A deleted External folder within its window offers **Restore** and **Forget now**, each
    confirmed, with its refusals at the button.
23. **Words.** The Delete dialog says that the assets leave the Library now and are purged after the window unless the
    folder is restored; the Remove and the hold dialogs say that removed assets wait for their files until a date; the
    External folder dialog's line for gone files follows. New and changed texts in `MESSAGES.md`.
24. **Routes** under `/htmx/external-folders/r/:repoId`, every one `@requireAdmin`, with rows in `RouteTableTests` and
    tests as a User with every Permission and as a Guest. The routes of a deleted External folder answer it within its
    window, and 404 after.
25. **Style guide**: an entry of each kind, the file list, a waiting asset's line, and the two confirmations.
26. **Browser checks**, both themes, keyboard alone: a file deleted and put back after the removal (by content, and
    with its tags rewritten), a deleted External folder restored, Forget now, a refusal of Restore, a long history.

### H. Guides and readiness

27. `CONTEXT.md`: **Recovery window**, and **External asset** and **External folder** amended for the waiting state and
    the Undo of a deletion.
28. `altitude/AGENTS.md` (**External folders**: removal, return, end, history; the read rule of task 5),
    `altitude/views/AGENTS.md`, `docs/test-coverage.md`, `docs/testing-cookbook.md`.
29. `docs/READINESS.md`: close the item on files gone for longer than two scans, but for a file that was both renamed
    and retagged meanwhile and one that went to another External folder; say what the window costs on disk (Previews,
    edited images and face images of waiting assets) and in protection (a deleted External folder holds up Watch
    folder deletions while its drive is away); note that the history keeps file names until it is pruned, also of
    forgotten assets.
30. `README-DOCKER.md`, `README-NATIVE.md` and `docs/guide.draft.md`: what deleting an External folder does now, how
    to restore one, and the two Settings.

## Verification

- **Hidden whole.** A waiting asset is in no search, album, Location, Person, count, map, Trash list or Curation,
  and Asset detail by its ID answers 404 (task 5), on both engines. Its albums, Locations, Faces with their people,
  Edit, metadata values and Preview are exactly as before after it returns.
- **No gap.** A file that one scan missed before a stop, a pause or an outage is not removed by the first scan after it,
  and is by the next that misses it 90 seconds later (task 1).
- **Returns.** By content at the same path and at another; by picture after a program rewrote its tags; none where two
  waiting assets share the name and the picture, or another asset took either content; a video by content and by the same
  picture. Another frame of a burst, with the hash of a waiting asset and another name, takes nothing and is a new asset.
- **The end.** The daily job and a startup purge what has ended, and nothing while the External folder is paused,
  Unavailable, on a Removal hold or on an unproven path, while no scan has walked the directory since the end, or while a
  new file there is unread: a test of each, and of a start with the drive away. Lowering the Setting shortens the window,
  and a value below 30 is refused. Forget now of an entry, of a file, of a deleted folder, each before the window ends. A
  start queues no asset that waits for the purge.
- **Delete and Restore.** Restore brings back exactly what the deletion removed; refused when the name or path was
  taken, or the window passed; a scan after it catches up with files changed meanwhile.
- **History.** An entry for each kind, in the transaction of its change (none after a rollback); the prune and its
  floor; reads by the page.
- **Crashes.** A kill between a removal and a return, during a return, and during the daily job leaves nothing
  half-done: a second JVM runs the start's tasks on the same data and checks every asset, as the final review of the
  External folders did.
- **Never written.** The directory comparison of `ExternalFolderDeletionTests` extended through a deletion, a Restore
  and a return.
- **Random scans** of moves, deletions, rewrites and returns over thousands of seeds, as the External folders work was
  fuzzed: no asset lost or misplaced, and each return lands on the right asset.
- **By hand.** A folder of photos moved out of the directory for a few days and back, its tags edited meanwhile.

## Not in this plan

- Bringing a waiting asset back without its file, and seeing its Preview from the history (the other answers to D7).
- A return from another External folder, an upload or a Watch folder (the other answer to D3).
- A history of every destructive action: purges, recycles, a Watch folder's deletions of source files, deletions of
  folders, albums and accounts (the other answer to D4).
- The Faces that a refresh replaces, where a file is rewritten with another picture. A follow-up of its own: keep them for
  the window, and put them back once the file has its former content again.
- A recovery window for the Trash, which never empties by itself.
- Notifying an Admin outside the app when assets are removed or held.
