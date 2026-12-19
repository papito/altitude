# External folders

## Goals

As stated at the start of the work (the concept was then called a "Live folder"; the planning session renamed it):

- Add a concept of Live folders. A live folder is a READ-ONLY folder which is not managed by Altitude.
- These appear in the same folder list, together with managed folders (duplicates between the two are not allowed).
- The icon is the folder as today, with an eye over it, blue tinted.
- Right now the New Folder button lets the user add a new folder. Alongside there will be a new button, New Live
  Folder, which creates a Live folder.
- The system indexes folder assets in place, without modifying them. Artifacts like faces are still managed as part of
  the file state.
- Folders are periodically or real-time scanned.
- There needs to be some UX around live folders that temporarily go away.
- Deleting a Live folder gives a warning but does not touch original data (but does touch anything managed by
  Altitude).

In the glossary's terms, settled during the session and already in `CONTEXT.md`: the concept is an **External
folder**, a top-level folder of the Library that shows a directory on the server as it is; an **External asset** is an
asset whose original is a file of that directory, where it stays; an External folder is **Unavailable** while its
directory cannot be read; and it is on a **Removal hold** when a scan finds more files gone than it may remove
unasked. **Import**, **Storage**, **Data directory**, **Move** and **Batch op** were amended to match. The glossary
runs ahead of the code until this plan is done.

## Decisions

Each was put as a question during the planning session; the answer is the one chosen.

| # | Question | Decision |
|---|---|---|
| D1 | "Live" already means "applies without a restart" (Live setting) and, in code and guides, "not in the Trash". What is the concept called? | **External folder**, in the UI, the glossary and the code alike. |
| D2 | What does an External folder show of its directory? | The whole subtree, mirrored as read-only folders named as on disk. A subdirectory appears once it holds an indexed asset, itself or below; an empty one, or one of unsupported files alone, never does. |
| D3 | A file's content is already in the Library, in a managed folder or at another path of an External folder. | One asset per content, as today (`asset_01`). The copy is not indexed and is counted as already in the Library; first indexed wins. An upload of content an External folder shows is refused the same way. When the holder is recycled or its file disappears, the next scan indexes the copy. |
| D4 | What may a user do to an External asset? | What the Library itself holds: albums, Locations, people and face corrections, metadata values, the Edit. Refused: a Move in or out, a Recycle, a rename, and any change to the mirrored folders. An asset leaves only when its file leaves the directory or the External folder is deleted. |
| D5 | A file is rewritten in place: same path, other bytes. | The same asset: it keeps its ID, albums, Locations, metadata values and Edit, and what is derived from the file is derived again. Its Faces are detected again only when the picture changed (other dimensions or perceptual hash); a metadata-only rewrite keeps every Face and correction. A file moved or renamed inside the directory is the same asset at a new place. |
| D6 | The directory goes away for a while. | Everything stays, marked. The folder's row is marked Unavailable; its assets stay in every search, count and Person with their Previews; Asset detail shows the Preview and says the original is unavailable; nothing is removed however long it lasts. A directory found empty where it had files counts as Unavailable, and files under a subdirectory that cannot be listed are left as they are. |
| D7 | One file disappears while the directory is fine. | Its asset is removed at once, with everything attached, by the scan that finds it gone. |
| D8 | Should a scan that finds a large share of files gone remove them unasked? | No: a brake. A scan that would remove more than half of the External folder's assets, or at least X of them (X a Setting), removes none. The folder is on a Removal hold until an Admin removes them or the files are back. |
| D9 | Who manages an External folder? | An Admin, for all of it: add, edit, scan, pause, resume, end a Removal hold, delete. The Admin who adds it owns the assets it indexes, under the Watch folder's owner rules. Everyone who sees the Library sees the folder and its assets. |
| D10 | How are changes on disk noticed? | A periodic scan, a scan at startup and "Scan now", plus file events through `io.methvin:directory-watcher`, which start a scan early. The periodic scan stays the source of truth. |
| D11 | Where does an External folder sit, and how is its own row named? | At the top level only, never moved. Its name is its own: the dialog proposes the directory's name and an Admin may change it. |
| D12 | How is indexing recorded, and do new assets pass through Triage? | A scan that finds new files is an Import, listed in the Import history with each file's outcome. Its assets are sorted on arrival and never enter Triage or a Sequence. Rewrites, moves and removals are not Import files. |
| D13 | The eye is the Watch folder's glyph already. Which icon marks an External folder? | An eye badge over the row's folder glyph, in `--info-color`; a slashed eye when the original cannot be read. Watch folders change to binoculars. |
| D14 | May one directory back External folders in two Libraries? | Yes. Overlap is refused with the app's own directories, with any Watch folder of any Library, and with another External folder of the same Library. |
| D15 | A Selection mixes managed and External assets, and the user chooses Move or Recycle. | The op takes the managed assets and leaves the External ones, and says how many, in the Exclusions' wording. |
| D16 | Where is an External folder managed? | In the explorer: an "Add External folder" button beside "Add folder", the row's menu, and a dialog of its own. The Import page only lists its scans. |
| D17 | Does the grid tell External assets apart? | Yes: an eye badge on every External asset's cell, slashed while its original cannot be read. |
| D18 | What are the states called? | Available ("Scanning now" during a scan), Paused, Unavailable, and On hold, the glossary's **Removal hold**. The Setting is "External folder removal limit (files)". |
| D19 | An Admin edits the path of a relocated directory. | The same tree at a new place: the index is kept, files are matched by their path below the directory with size and modified time, and the rest by content. A wrong path leads to a Removal hold, never to a removal. |
| D20 | "Folder Path" in View settings shows each asset's folder path under its thumbnail, led by a folder icon (planned in `folder-improvements.md`). What leads the path of an External folder? | The External folder's icon, as on its row in the explorer (D13): the folder with the eye badge over it, slashed while the folder is Unavailable. |

## Settled from the code

Not asked, because the code or an earlier answer decides them. Each can be overturned before the work starts.

- **The button reads "Add External folder".** The explorer's button is "Add folder" and the Import page's "Add Watch
  folder"; none reads "New".
- **Deleting an External folder is a purge at once, with no Trash**, and its folder rows are deleted for real once its
  assets are gone. A recycled row would be brought back, still External, by the next "Add folder" of its name
  (`FolderService.addOrAdopt` restores a recycled folder of the name).
- **A removal is a purge, not a recycle** (D4, D7): rows, Faces, memberships, the Edit, the Preview and the face images
  go through the purge queue, and an unnamed Person left with no Face goes with them, as today.
- **Removal comes at the end of a scan, after every new file has been read.** A renamed directory is thousands of paths
  gone and thousands new; only their checksums tell a move from a deletion.
- **Moves are recognized within one External folder.** A file moved from one External folder's directory to another's
  is a removal there and a new asset here.
- **A file event is only a hint.** It starts the same whole-folder scan early and carries no data the scan trusts, so
  there is one set of rules.
- **Nothing reads a server path from a request but an Admin's form.** A file's path comes from the scan's own walk and
  is resolved under the directory's real path, below no symbolic link, as a Watch folder's delete checks its source.
- **The walk follows no symbolic link and skips ignored names and empty files**, as a Watch folder's does.
- **Two directories whose names share a Name key are one folder** ("Italy" and "italy"), and a name's control
  characters are replaced, as an Import that keeps its folder structure already does (`LibraryService.sortInto`).
- **An External asset counts in the stats as a sorted asset, its bytes included.** The byte counters are shown nowhere;
  `docs/READINESS.md` notes them as the base of a quota, which will have to tell the two kinds apart.
- **The state reaches every viewer, its reason and the path only an Admin.** The tree's JSON is read by Guests.
- **Triage's explorer lists External folders as Browse's does.** They hold no triaged asset, so a click shows the Empty
  state; they take no drop there either.
- **`AssetService.rename` has no route today.** It still refuses an External asset, so a later route cannot break the
  mirror.
- **A Watch folder never deletes a source file whose content only an External asset holds.** The Library references
  that content and does not keep it.
- **The new confirmations are worded as `MESSAGES.md` settles the others**, which is the worksheet in progress for
  them.

## How it works

**Tables.** `external_folder` holds the configuration: its top folder, its path, whether it is paused, its owner, the
reason it is unavailable and its last scan. `external_file` is its memory of every file of the directory: the path
below the directory, size, modified time, checksum once read, a state, and the asset it is the original of. `folder`
and `asset` each gain `external_folder_id`: on the top row and every mirrored folder, and on every External asset.
`import` gains `external_folder_id` and a third source.

| File state | Meaning |
|---|---|
| `seen` | Found, not read yet |
| `indexed` | An asset's original |
| `changed` | An asset's original whose size or modified time differ: to be read again |
| `duplicate` | Its content is another asset's: already in the Library |
| `final` | Unsupported or undecodable, until the file changes |
| `retry`, `parked` | Failed, with attempts left or none |
| `gone` | An asset's original that a scan no longer finds, kept under a Removal hold |

**A scan** of one External folder, one at a time per folder, on the import dispatcher as its owner:

1. It is refused while the folder is removed or paused. An owner who is no active Admin pauses it.
2. The path rules run again. A failure makes the folder Unavailable and ends the scan with nothing touched.
3. The walk. A directory with no entry at all, where files are indexed, makes the folder Unavailable. A subdirectory
   that cannot be listed is reported, and the files remembered under it are left as they are.
4. What was found is remembered in one transaction: a new path is `seen`; an `indexed` file of another size or
   modified time is `changed`; a path no longer found is a candidate for removal if `indexed`, and forgotten otherwise.
5. Each due file is read where it is: its checksum, type and size. A checksum that a candidate for removal has is a
   move. A `changed` file is refreshed. Any other is offered to the import pipeline, in an Import the first such file
   opens, whose destination is the top folder and which keeps the directory structure.
6. Once every due file has been read, the candidates left are removed, or the folder goes on a Removal hold.
7. A `duplicate` whose content no asset out of the Trash holds any more is `seen` again.

**The pipeline** takes an External file as it takes a staged one, with two differences: nothing is copied into
staging, and the file-store stage leaves the file where it is. The completion places the asset under the top folder
through `FolderService.ensurePath`, which makes the mirrored folders, and links the file to its asset in the same
transaction.

**A refresh** (D5) sends a rewritten file through the pipeline's reading stages again, for the asset it already is,
and then decides: Faces are replaced only when the dimensions or the perceptual hash changed, and always for a Video.
The asset's row, its Search document, its Preview, the stats' bytes and the file's memory change together; an Edit
stays and its edited images are rendered again.

**A removal** recycles and marks its assets for purging in one transaction, with no Permission asked, since no account
acts. A **Removal hold** begins when the candidates number more than half of the folder's indexed files or at least the
limit; while any file is `gone`, later scans remove nothing and add what they find gone to the hold. A `gone` file
found again, at its path or by its content, is `indexed` again, and the hold ends when none is left.

**Serving.** Every reader of an original asks one resolver, which answers the store's file for an asset the Library
keeps and the directory's file for an External asset. An original that cannot be read is the not-found the readers
already handle.

## Changes

Groups are merged in this order. Each updates the guide that owns its area in the same change, as `altitude/AGENTS.md`
requires. Until group G nothing but a test can add an External folder, so no half of the feature shows.

### A. The Watch folder's glyph

1. **Watch folders take binoculars.** `fa-eye` becomes `fa-binoculars` on the Import page's cards
   (`htmx/watch_folders.scala.html`, both uses) and for a Watch folder scan in the Import history
   (`htmx/import_history.scala.html`); the style guide's icon list follows by itself. *Why:* D13 gives the eye to
   External folders, whose scans will sit in that same history list.

### B. Directory rules and scan rounds, shared

No behavior changes in this group: `WatchFolderServiceTests` stays as it is and green.

2. **The path rules leave `WatchFolderService`.** `parsed`, the checks of `pathProblem` that are about any directory
   (exists, is a directory, can be listed, overlaps no own directory, overlaps none of a given list by real path) and
   `OwnDirectories` move to a shared home, their messages worded for any server path. The writable rule and the choice
   of the overlap list stay the Watch folder's. *Why:* an External folder needs the same rules, and the guide forbids a
   second copy.
3. **The walk leaves `WatchFolderService`.** `walk`, `Walked`, `onePerPath`, `relPathOf`, `isUnchanged` and
   `warnOfFileNameEncoding` move beside the path rules. *Why:* the same.
4. **The scan rounds become a helper.** `start`, the self-scheduling `tick`, `stop` and the one-scan-per-ID guard take
   the interval's reader and the scan as parameters. *Why:* the two features scan on intervals of their own.
5. **The owner rules become a helper.** Pausing for an owner who is no active Admin, `pauseOwnedBy`, `passOn` and the
   handover on resume are written once, over a DAO each feature supplies. *Why:* D9 reuses them unchanged.

### C. The External folder and its folders

6. **Schema.** `external_folder` in both `all.sql` files with its row class, and `folder.external_folder_id`.
   The path is unique within a Library, and an index leads the owner's account. *Why:* the configuration needs a home
   of its own, since a Watch folder's path is unique on the whole server and D14 allows one directory in two Libraries.
7. **`ExternalFolderService`** (`Altitude.service.externalFolder`) with `add`, `update`, `pause`, `resume` and the
   reads. `add` is one transaction: the paths' turn, shared with Watch folders (`WatchFolderDao.lockPaths`); the path
   rules, with every Watch folder and this Library's External folders as the overlap list; the tree's turn; and a new
   top-level folder under the name, flagged External and in Browse. A live holder of the name is a duplicate and is
   never adopted, and a recycled one moves aside instead of being restored. *Why:* D9, D11, D14.
8. **The Watch folder's overlap list gains the External folders of every Library.** *Why:* D14 refuses the overlap
   both ways; a Watch folder may delete what it imports.
9. **A folder of an External folder refuses every folder write.** `FolderService.requireManaged`, beside the check for
   a folder in the Trash, guards the parent of an add, a rename, both ends of a folder move, a folder delete, the
   destination of an asset move and of its new-folder twins, and the destination of an upload and of a Watch folder.
   The refusal is the 409 the client shows as a warning. *Why:* D4, D11.
10. **`FolderService.ensurePath` says which External folder its path is in**, none by default. It refuses to enter or
    reuse a folder of the other kind and flags the folders it adds. *Why:* a folder is found by name alone today, so
    an upload that keeps its folder structure would sort files into an External folder of the same name.
11. **Lists of destinations leave External folders out.** The Move to folder dialog's tree, in both its forms, and the
    folder options the Import page and the Watch folder form ask for, which already say that they pick a destination. The
    search panel's Folder filter still offers them. *Why:* D4; the two pickers share one route with that filter.
12. **The tree's JSON carries the External folder.** Every row of one names it; its top row adds the state, and
    neither the path nor a reason. *Why:* D6, D13; Guests read the tree.
13. **The account hooks.** A demotion and a deactivation pause the account's External folders, and a deletion passes
    them to the deleting Admin, beside the Watch folder calls in `UserService`. The guide's list of statements that
    reach a Library's table without its Library grows by these. *Why:* D9.

### D. Indexing in place

14. **Schema.** `external_file`; `asset.external_folder_id`; `import.external_folder_id` with its index, and
    `external_folder` among the values of `import.source`; the seed of the Setting
    `external_folder.scan_interval` (minutes, 2 to 360, 10 by default, Live). *Why:* the memory, the mark the asset
    rules and the grid read, and D12.
15. **One resolver for an original's file.** The content route, the Edit renderer, auto-straighten, the upright size
    and the Watch folder's stored-file check ask it instead of `FileStoreService.assetFile`. For an External asset it
    answers the directory's file, resolved under the directory's real path as a regular file below no symbolic link,
    or not found. *Why:* today an original's place is computed from its ID alone.
16. **The pipeline takes a file where it is.** `ImportOrigin` names the External file; the asset is described from the
    file in place, with the External folder's owner; the file-store stage skips it; and a drop carries no staged file
    to discard. *Why:* "indexes folder assets in place".
17. **`FileSystemStoreService.addAsset` moves only a file of staging.** *Why:* it trusts its given path today, and it
    is the one call that could move a user's file into the store.
18. **The completion links the file.** For an External origin `LibraryService.completeImport` places the asset under
    the top folder (task 10) and writes the file's row as `indexed` with its asset and checksum, in its one
    transaction. *Why:* an External asset with no path could never be shown or removed.
19. **The scan.** `ExternalFolderService.scan`, as **A scan** above, without moves, refreshes and removals yet: a
    `changed` or missing file is left for group E. Its rounds start after the Watch folders' at startup and stop first
    at cleanup; `scanNow` starts one. *Why:* D10, D12.
20. **The pipeline's end tells the memory.** After an Import file settles, the External folder writes what became of
    its file, as the Watch folder does: `duplicate` with the checksum, `final`, one more attempt, or `parked`. A
    `duplicate` is looked at again by each scan. *Why:* D3.
21. **A Watch folder spares a source whose content only an External asset holds.** The file is `final`, never
    `handled`, so it is never deleted. *Why:* deletion on "the Library has it" would leave the content in nobody's
    keeping.
22. **The Import history names the source.** An External folder's scan is an Import with its name, its owner and a
    glyph of its own. *Why:* D12.

### E. Keeping in step with the disk

23. **Unavailable.** A failed path rule, a directory with no entry where files are indexed, or a walk that met an own
    directory stores the reason and touches nothing else; the next scan that walks the directory clears it. Files
    under an unlistable subdirectory are never candidates for removal. *Why:* D6, and an unmounted volume that leaves
    its mount point behind empty.
24. **Moves.** A new file whose checksum a candidate for removal has takes that file's row and asset: the folder
    through `ensurePath`, the file name, and the Search document follow; nothing is derived again. *Why:* D5.
25. **Removal.** `LibraryService.removeExternalAssets` recycles and marks for purging in one transaction and queues
    the purge after the commit; the scan calls it once every due file has been read. A mirrored folder left with no
    asset and no folder is deleted by a later round. *Why:* D7.
26. **The Removal hold.** The Setting `external_folder.removal_limit` (files, 50 by default, Live) with its seed; the
    rule of **A removal** above; `ExternalFolderService.removeGone`, which removes the assets of the `gone` files for
    an Admin. *Why:* D8, D18.
27. **Refresh.** A queue of its own over the pipeline's reading stages, with two stages of its own: one that keeps or
    replaces the Faces, one that completes the refresh. New bytes that are another asset's content make the asset a
    copy, which is removed. *Why:* D5.
28. **Content that can change under one ID.** An External asset's original is answered with a validator from its
    checksum and revalidated; its unedited Preview's URL carries a key from its checksum, which the route declares and
    ignores. *Why:* both are cached as immutable for a year today, on the ground that an original never changes.
29. **A path edit keeps the memory.** `update` clears the reason and leaves every file's row; the next scan matches by
    path, size and modified time, then by content. *Why:* D19; a Watch folder forgets its memory on a path change, at
    no cost to it.
30. **Deleting an External folder.** `ExternalFolderService.remove`: in one transaction the folder is flagged removed,
    its folder rows are recycled with their names moved aside, and its assets are removed as in task 25. A finisher,
    run by the rounds and at startup, deletes the folder rows and the configuration once no asset is left. *Why:* the
    goal's last point, and the purge deletes rows after the commit.

### F. What an External asset refuses

31. **A Move and a Recycle leave External assets out.** The locking selects behind `getAssetsToMove` and
    `getAssetsToRecycle` skip them, and the results (`MoveResult`, `RecycleResult`, `BatchCounts`) say how many were
    left. The count of a Batch op's confirmation is of the assets it will take. *Why:* D4, D15.
32. **`AssetService.rename` refuses an External asset.** *Why:* its name is the file's.
33. **Tests of what cannot happen.** An External asset is never triaged, never in a Sequence, and never in the Trash
    but marked for purging. *Why:* Curation, the sort and the Trash's ops rely on it without a guard of their own.

### G. The explorer, the dialogs and the grid

34. **Routes.** `ExternalFolderController` under `/htmx/external-folders/r/:repoId`, every route for an Admin: the
    dialogs, add, update, scan, pause, resume, retry failed, remove gone, delete. Declared in `Urls`, with their rows
    in `RouteTableTests`. *Why:* D9, D16.
35. **The explorer.** "Add External folder" beside "Add folder", for an Admin. A row of an External folder carries the
    eye badge over its glyph in `--info-color`, with hidden text for a screen reader, and is neither dragged nor a
    drop target. Its menu holds "Search here" and, on the top row for an Admin, "Scan now", "External folder…" and
    "Delete…"; "Add folder" and "Rename" are not offered. *Why:* D13, D16; today every row but the root is dragged and
    dropped on.
36. **The form.** A modal with Name and Path on the server, for add and for edit, saying that the files are never
    changed and whose account will own the assets. A refused field is answered in the form. *Why:* D11, D16, D19.
37. **The "External folder…" dialog.** Path, state and reason, last scan, the counts of files indexed, already in the
    Library, unsupported, failed and gone, the directories that could not be read, and the actions. On a Removal hold
    it lists the first files gone and offers "Remove N assets", which never has the initial focus. *Why:* D16, D18.
38. **The Delete dialog.** It says how many assets leave the Library, with what is attached to them, and that the
    files in the directory are not touched. *Why:* the goal's last point.
39. **The grid's badge and its folder path.** A results cell of an External asset carries the eye, slashed where its
    folder is Unavailable or its file is `gone`; a page of results reads which of its assets those are in one read.
    *Why:* D17.
    - Its Folder Path row leads with the External folder's icon, one look shared with the explorer's row (task 35), and
      a screen reader hears "External folder:" in place of "Folder:". Every folder of the mirrored tree has it, not the
      top one alone. *Why:* D20.
    - The page's read of the paths says which are in an External folder and whether that folder is Unavailable. A loaded
      cell takes its path from the tree's JSON after a change, and so its icon too, from what task 12 adds.
    - The badge stays with the field on: it is on the thumbnail, the field is off by default, and only the badge tells
      that a single file is `gone`.
40. **Asset detail of an unavailable original.** The Preview on the stage with a notice, no video playback, and the
    Edit panel refused with that reason, as it is for a missing original today. *Why:* D6.
41. **The Batch ops' words.** The confirmation and the snackbar of a Move and a Recycle add the number left in External
    folders, as they add the Exclusions'; a Selection of External assets alone has nothing to move or recycle.
    *Why:* D15.
42. **The style guide.** Specimens of an External row in each state, the cell's badge, the Folder Path row with its
    icon in each state, and the three dialogs. *Why:* the frontend guide requires a specimen with each new primitive.

### H. File events

43. **The dependency.** `io.methvin:directory-watcher` 0.19.1 in `build.mill`. It brings JNA, which its macOS watcher
    alone uses; the platform jars and the image are checked to start with it. *Why:* D10; the JDK's own watch service
    still polls on macOS and is not recursive on Linux.
44. **The watchers.** One per External folder that is available and not paused, started off the caller's thread,
    since registering walks the tree, and with the library's content hashing switched off, since by default it hashes
    files to tell events apart. Any event, an overflow included, starts a scan after a short quiet period. A watcher
    that cannot register, as when the kernel's watch limit is reached, is logged and noted in the folder's dialog, and
    the periodic scan goes on. Watchers follow pause, resume, a path edit, Unavailable and removal, and close first at
    cleanup. *Why:* D10.

### I. Operations and readiness

45. **`docs/READINESS.md`.** The item on server paths a request names now covers two, both an Admin's; "originals are
    never touched" extends to an External folder's directory, with the tests that prove it; the item on missing
    integrity checks records what a scan now finds; the quota note says the byte counters hold both kinds. *Why:* the
    guide requires it of a change that opens or closes an item.
46. **The setup guides.** `README-DOCKER.md` and `README-NATIVE.md`: mounting a directory for an External folder,
    read-only by choice, outside the Data directory; the kernel's watch limit; that a backup of the Data directory
    does not hold these originals. `docs/guide.draft.md` gains the feature. *Why:* a container sees no host directory
    that is not mounted.

## Verification

- **Never written.** One integration test takes a directory through its whole life (index, rewrite, move, removal,
  Removal hold, path edit, deletion of the External folder) and compares every file's name, size, modified time and
  bytes with a copy taken before. A second runs the same on a directory without write permission, where the file
  system has them.
- **Both engines.** The service suites run on SQLite and PostgreSQL; `RowColumnTests` holds the two schemas to each
  other, and `RepositoryIsolationTests` and `RouteTableTests` take the new tables and routes.
- **Lock order.** A two-thread PostgreSQL test for each new pair: a scan's removal against a recycle of the same
  Person's other assets, a completion against a deletion of its External folder, and an add against an overlapping
  Watch folder add.
- **By hand.** A volume unmounted and mounted again, with and without its mount point left behind; a directory on a
  network share; the image with the directory mounted read-only; a rename of a large directory on disk.

## Not in this plan

- Recycle as "hide this file", and Move as "copy into the Library" (the other answers to D4).
- A grace period before a removal (the other answer to D7).
- An External folder below a managed folder (the other answer to D11).
- Moves recognized between two External folders.
- A directory on an Object store, following symbolic links, and sidecar files.
- A Setting that switches file events off.
