# Recycled assets keep their albums and Locations

## Goal

From the Trello card "Recycled asset should keep Album/Location relation"
(https://trello.com/c/nRzRPqZ9/1046-recycled-asset-should-keep-album-location-relation):

> Right now assets do not retain their album or location when restored from Trash. They should be preserving this
> information. Plan and execute.

So: an asset that leaves the Trash, by any way, comes back in the albums and the Locations it was in, those still there.
While it is in the Trash, albums, Locations and the map show it nowhere, as today.

## Root cause

Every recycle ends in `LibraryService.leaveEverything`, which deletes the asset's rows of `album_asset` and
`location_asset`. It keeps them nowhere but in its answer (`RecycleResult.memberships`), which only Curation seals into
its Undo, and a recycle of a whole search does not even read them. So a restore and a move out of the Trash have nothing
to put back. The removal of External assets already solves the same problem for Recoverable assets: it copies the rows
into `recoverable_membership` first (`AssetDao.keepMemberships`), and a return or an External folder's Restore puts back
those still there (`AssetDao.returnMemberships`). `docs/READINESS.md` (Data safety) already names that as the fix.

## Decisions

Each is argued in the **Grilling session** below.

- Every recycle keeps the memberships aside in `recoverable_membership`, as the removal of External assets does, and
  every write that takes an asset out of the Trash puts them back: Restore, a move out of the Trash, and Curation's Undo
  through the restore it runs. No read of albums, Locations, search or the map changes.
- The table keeps its name; only its comments widen. No schema change, so no database has to be recreated.
- Curation's Undo stops carrying its own copy of the memberships; the restore inside it puts them back.
- A deleted album or Location is passed over; a renamed or emptied one gets the asset back. A duplicate held back in the
  Trash keeps its memberships until it leaves; a purge's delete takes them with the row.
- Recycle, restore and move now share-lock the albums and Locations of their assets after the people, as the External
  removal and return do.
- Assets already in the Trash lost their memberships before this change; nothing recorded them, so they come back in
  none, as today.
- Curation's footer note "…the Trash takes it out, and only Undo puts it back" becomes false. Recommended: drop the false
  clause. This is the user's call (question **U1**); only task 12 depends on it.

## Changes

### A. Every way out of the Trash puts the memberships back

1. **Red.** In `LibraryServiceRestoreTests`, add tests T1 and T2 (**Tests**). Run them focused on SQLite: they fail, as
   no restore puts anything back.
2. **Keep on every recycle.** `LibraryService.leaveEverything` keeps the memberships aside
   (`app.DAO.asset.keepMemberships`) before it takes the assets out of every album and Location, with the DEBUG line that
   `removeExternalAssets` logs now. `removeExternalAssets` stops keeping them itself (its callback answers
   `Memberships()` until task 7), or the second insert would break `recoverable_membership_02`.
3. **Put back on every way out.** A private `rejoinEverything(assetIds)` beside `leaveEverything`: the Faces back in their
   people's counts (`person.restoreFacesForAssets`, as now), then `app.DAO.asset.returnMemberships`, with a DEBUG line of
   how many came back. `restoreRecycledAssets` calls it for the assets it restored, and `moveAssetsToFolder` for those it
   took out of the Trash, each in place of its `restoreFacesForAssets` call. T1 and T2 pass. The External return and
   Restore keep their own order (Faces, covers, memberships) and are not changed.
4. **Retire the tests that pin the old rule**, whose still-true parts T1 covers: `AlbumServiceTests` "Recycling an asset
   removes it from every album and restoring does not add it back", its twin in `LocationServiceTests`, and
   `LibraryServiceRecycleTests` "A recycle of a whole search takes its assets out of their albums and Locations without
   reading what they leave".
5. **Comments that state the old rule**, in the same change: the Scaladoc of `recycleAssets`, `leaveEverything`,
   `restoreRecycledAssets`, `moveAssetsToFolder` and `recycleMatching` in `LibraryService`; `AssetDao.keepMemberships`
   and `returnMemberships` (of any asset leaving for the Trash or coming back, not of Recoverable assets alone);
   `RecoverableMembershipRow`; and the comment above `recoverable_membership` in both `all.sql` files (a comment only).
6. Run `make test-unit` and `make test-sqlite`; fix any other test that asserted that a restore leaves memberships
   behind, by its assertion's intent.

### B. Curation's Undo relies on the restore

Behavior does not change; the Curation suites stay green throughout.

7. **Remove the copy only Curation used.** `Memberships`, `RecycleResult.memberships`, `Restoration.memberships`; the
   `membershipsOf` parameter of `recycle`, `recycleLocked` and `leaveEverything` and the reads in `recycleAssets`;
   `MembershipService.restoreMemberships`; its two calls and `restored` in `CurationService.reopen`; and the `albums`
   and `locations` fields of `UndoSigner` (`seal` writes them no more; `open` reads only its own fields, so an Undo
   sealed before still opens). `recycleMatching` becomes `onMatching(...)(recycle).counts`, and `removeExternalAssets`
   calls `leaveEverything(removedIds)`. `MembershipService.getMemberships` stays: the sort uses it.
8. **Tests.** Drop the `Memberships()` argument where tests build a `Restoration` (`CurationServiceTests`,
   `CurationControllerTests`, `AssetPermissionTests`) and the two `memberships` assertions of `ExternalAssetWritesTests`
   "A recycle takes the Library's own assets, leaves the External ones as they are and names them". `CurationServiceTests`
   "A reopen puts the recycled frames back in the albums and Locations they left, a Curation recycling's as well" stays
   as it is: it guards that an Undo still puts them back.
9. **Comments.** The Scaladoc of `CurationService.recycle` and `reopen`, `UndoSigner`, `Restoration`, `RecycleResult` and
   `MembershipService`. Run the Curation suites and `make test-controllers`.

### C. Lock-order tests

Run under the PostgreSQL test lock. Each test is modeled on `ExternalFolderRemovalTests` "A removal waits for the delete
of an album or a Location of its assets, and then keeps the memberships left".

10. **T4** in `LibraryServiceRecycleTests` (**Tests**). Prove it: take the share lock out of `keepMemberships`
    (`shareLockGroups`), run `make test-focused-psql`, see it fail on the key of the kept row, and put the lock back.
11. **T3** in `LibraryServiceRestoreTests`. Prove it the same way with the share lock of `returnMemberships`.

### D. Curation's footer note (pending the user's answer to U1)

12. **Recommended:** `recycledInAlbumOrLocationNote` in `static/js/alpine/components/curation.js` drops the false
    clause and reads "1 frame to trash is in an album or Location" and "{n} frames to trash are in an album or
    Location". `CurationFrame`'s Scaladoc ("matters because recycling would take the frame out of them") and the
    sentence of `docs/ui/curation.md` that says Undo alone restores the memberships say what the note is now. If the user
    chooses to remove the note instead: the note's markup in `htmx/curation_set`, its two getters and the frame's flag in
    `curation.js`, `Const` `inAlbumOrLocation` in `constants.js`, the template's `data-in-album-or-location`,
    `CurationFrame.inAlbumOrLocation` and its read in `CurationService.assess`, `getAssetsInAnyAlbum` and
    `getAssetsInAnyLocation` (services, DAO traits and `jdbc`), the argument in `CurationRuleTests`, the
    `CurationServiceTests` test that reads the flag, and the sentence of `docs/ui/curation.md`.

### E. Guides

13. `docs/library-operations.md`: rewrite the paragraph "A recycle takes the assets out of their albums and Locations…"
    to say they are kept aside and every way out of the Trash puts them back in those still there; a duplicate held back
    keeps them; a purge's delete takes them. Extend the **Do** bullet "Take an asset out of the Trash only by way of
    `leavingTheTrash`" with: and give it back its memberships (`rejoinEverything`), as a row left kept would refuse the
    asset's next recycle (`recoverable_membership_02`).
14. `docs/organizing.md`, **Albums**: the bullet on recycle and restore says the same, naming `keepMemberships` and
    `returnMemberships` in place of `MembershipService.restoreMemberships`.
15. `docs/sequences.md`, **Outcomes**: the last bullet says a reopen restores, so its frames go back in their albums and
    Locations as any restore's do.
16. `docs/concurrency.md`, **What each writer takes**: Recycle ("a recycle then people, share of their albums and
    Locations, memberships"); Move, restore ("…, people, share of the albums and Locations of those out of the Trash,
    memberships"); Curation reopen ("…, then as a restore", without the trailing "memberships").
17. `docs/external-recovery.md`, **What a Recoverable asset is**: the `recoverable_membership` row says the table holds
    the Trash's too (`docs/library-operations.md`).
18. `docs/READINESS.md`, Data safety: a ✅ line for memberships kept through the Trash, and the open item keeps
    retention and auto-purge alone, its severity as it is. Security: the forged Undo restores frames "with their albums
    and Locations, and Sequences" rather than "frames, Sequences and album memberships".
19. `CONTEXT.md`: no change (**Proposed glossary updates**).

### F. Checks

20. `make lint`, `make compile`, then `make test` under the PostgreSQL test lock.
21. **Browser check** in the worktree's app (port 26463): import the sample images; put two assets in an album and a
    Location. Recycle one from the grid: the album's and the Location's counts drop by one. Restore it from the Trash:
    the counts come back and both list it. Recycle the other, then move it out of the Trash into a folder (a drop on the
    folder, or the asset API's move where the Trash offers no drop): it is back in both. Where the sample images make a Curation set with a frame in the album, read the footer note (task 12).
    Screenshots in the scratchpad. Stop the server and the Mill daemon after.

## Tests

New (all integration, both engines unless said):

- **T1**, `LibraryServiceRestoreTests`: "Every way out of the Trash puts an asset back in the albums and Locations it was
  in, those still there"
  - Setup: for each way in and out, an asset in a folder of its own, in two albums and two Locations, and a keeper in the
    same albums and Locations that stays live. The ways, in then out: recycle by ID, then Restore by ID; recycle of a
    whole search, then Restore of a whole search of the Trash; folder delete, then a move out of the Trash by ID; recycle
    by ID, then a move of a whole search of the Trash. The searches are narrowed to the asset's folder (or each way gets a
    Library of its own), so the keeper is not taken. While the asset is in the Trash, one album is renamed, and the other album and one Location are deleted.
  - Assertions: in the Trash, every album and Location lists and counts the keeper alone. Out of it, the asset is in the
    renamed album and the Location left, each counting both assets.
  - Edge cases: a second recycle and restore of the same asset ends the same way (nothing kept is left behind to refuse
    it); the deleted album and Location stay deleted.
- **T2**, `LibraryServiceRestoreTests`: "A duplicate left in the Trash by a restore keeps its albums and Locations until
  it leaves"
  - Setup: an asset in an album and a Location, recycled; a live copy of its content added; a restore; then the copy
    recycled, and the asset restored again.
  - Assertions: the first restore leaves it in the Trash as a duplicate, and the album and Location hold nothing; the
    second brings it back into both.
- **T3**, `LibraryServiceRestoreTests`, PostgreSQL: "A restore waits for the delete of an album or a Location of its
  asset, and then puts it back in those left"
  - Setup: for an album, then for a Location: an asset in two albums and two Locations, recycled; one of them deleted
    while the asset is restored (`contend`).
  - Assertions: the restore goes through, and the asset is in the albums and Locations left.
- **T4**, `LibraryServiceRecycleTests`, PostgreSQL: "A recycle waits for the delete of an album or a Location of its
  asset, and then keeps the memberships left"
  - Setup: as T3, with the delete contending with the recycle; then the asset restored.
  - Assertions: the recycle goes through, and the restore puts the asset back in the albums and Locations left.

Kept as guards, unchanged: the Curation reopen test of task 8; `CurationControllerTests` "Recycle answers the frames it
recycled and an Undo that puts them back in their albums"; `LibraryServiceRestoreTests` "A restore runs as many
statements for many assets as for few, and brings each of their folders back once" (the added statements are a fixed
number); the External folder suites, whose `keepMemberships` and `returnMemberships` do not change.

Removed: the three tests of task 4.

## Assumptions

- A move out of the Trash is a restore, as the code calls it, so it puts the memberships back too.
- A restore puts back what the recycle took without asking for Organize, as a recycle takes them out without it and
  Curation's Undo and an External return put them back without it.
- An album or a Location deleted while the asset is in the Trash is not made again. One deleted and added again under the
  same name is a new one, and the asset does not go into it.
- An album emptied meanwhile still exists, so the asset goes back into it.
- A Curation Undo sealed before the upgrade and used after it (it lasts a day) brings its frames back in no album or
  Location: they were recycled before anything was kept.
- A recycle of a whole Library now also writes the kept rows. The External removal measured that cost at about half of
  15 s for 100,000 assets each in an album and a Location on PostgreSQL. Accepted; a measurement is proposed below.
- The parallel card "Recycle original image before saving edits" puts a Kept original in the Trash with no albums or
  Location of its own. It has no kept rows, so a restore puts it in none, which agrees with that plan.

## Proposed glossary updates

None. The change adds no term: it changes what Restore does, and `CONTEXT.md` defines neither Restore nor the Trash.
**Recoverable asset** stays true as written.

## Proposed follow-ups (`plans/todo/`, not run here)

- Measure a recycle and a restore of a whole search of 100,000 assets, each in an album and a Location, on both engines,
  as `ExternalFolderScaleTests` does for a removal, and note the time in `docs/READINESS.md` if it holds the tree's turn
  for long.

## Grilling session

1. **What counts as "restored from Trash"?**
   - Answer: every write that takes an asset out of the Trash: Restore (picked, a whole search, the asset API), a move
     out of the Trash (a drop on a folder, the asset API, a move of a whole search of the Trash), and Curation's Undo.
   - Why: the four writes that clear `is_recycled` are `setRecycled`, `moveTo`, `setReturned` and `setRestored`. The
     last two, of Recoverable assets, already put memberships back. The first two are reached only through
     `restoreRecycledAssets` and `moveAssetsToFolder`, and Curation's Undo calls the first. Covering those two covers
     every way out, and the code already treats a move out of the Trash as a restore (same Permission, same duplicates).
   - Other options: Restore alone, leaving a move out of the Trash as today (two answers for one act).

2. **Which ways into the Trash keep them?**
   - Answer: all: a recycle by ID (grid, asset API, Curation's resolve and recycle), a recycle of a whole search, and a
     folder delete.
   - Why: all of them end in `recycleLocked` and `leaveEverything`, so one change there covers them, and any new way in
     will too.
   - Other options: only those with an Undo or a restore in sight. No reason to treat them apart.

3. **Where are the memberships kept while the asset is in the Trash?**
   - Answer: aside, in `recoverable_membership`, copied by `keepMemberships` before the live rows are deleted, and put
     back by `returnMemberships`.
   - Why: both statements exist, run on both engines, are one statement for each table however many assets, share-lock
     the albums and Locations in the order, and are tested at scale by the External folder suites. Every read of
     albums, Locations, search, Search text and the map stays as it is, since a recycled asset is still a member of
     nothing. `docs/READINESS.md` proposes exactly this.
   - Other options: (b) leave the rows in `album_asset` and `location_asset` and leave recycled assets out of every
     read: album and Location counts, lists, search filters, Search text, the map's points and pins, the advanced
     search's options, an add's "member already" check, the sort's entry into Browse. Many reads to change, every future
     one to remember it, and it contradicts "a membership only points at an asset" (`docs/organizing.md`). (c) A JSON
     list on the asset's row: no keys, so a deleted album would linger, and nothing cascades. (d) A new table of the same
     shape: a schema change for a copy of one that exists.

4. **Rename `recoverable_membership`, now that it holds the Trash's memberships too?**
   - Answer: no; widen its comments and the guides.
   - Why: until migrations exist, a rename is a schema change that every existing database (the dev server's, any
     install) has to be recreated for, losing its data (`docs/READINESS.md`, "No real schema migrations"). A database
     not recreated would fail at the first recycle. The name can still change with the next schema change, at no extra
     cost.
   - Other options: rename to `recycled_membership` (true of both uses, as a Recoverable asset is recycled too), with
     its row class and `FieldConst` object, and recreate every database.

5. **An album or a Location deleted, renamed or emptied while the asset is in the Trash?**
   - Answer: deleted: passed over, its kept rows gone with it by cascade. Renamed or emptied: the asset goes back in. A
     Category deleted: its Locations move to the top level, and the asset goes back in them.
   - Why: rows are kept by ID with keys that cascade, as for Recoverable assets and as Curation's Undo already behaves
     ("those still there"). An emptied album still exists, and nothing tells an emptying from a removal of others.
   - Other options: make a deleted album again under its old name (it was deleted on purpose); leave an emptied album
     alone (no way to know why it was emptied).

6. **An asset held back on restore as a duplicate?**
   - Answer: it stays in the Trash with its memberships kept, and gets them back when it leaves later.
   - Why: only the assets that `leavingTheTrash` lets leave are rejoined. The kept rows stay with the asset.
   - Other options: drop its memberships then (loses them for no reason).

7. **Purge and Empty Trash?**
   - Answer: nothing to add. The asset's row delete (`deletePurgedAsset`) cascades to its kept rows, through the index
     `recoverable_membership_01`, as for a Recoverable asset. A purge-pending asset keeps them until then, and nothing
     reads them.
   - Why: the keys cascade on both engines (`RepositoryIsolationTests` holds them), and the External purge already goes
     this way.
   - Other options: delete them when marking for purging (one more statement, for nothing).

8. **What do albums, Locations and the map show while the asset is in the Trash?**
   - Answer: what they show today: the asset is in no membership table, so counts, lists, search filters, Search text,
     the map's points and its Location pins leave it out. Albums have no cover, and nothing orders an album or a
     Location by when an asset was added, so a membership that comes back changes no order.
   - Why: option 3 keeps every read as it is.
   - Other options: none needed.

9. **Curation's Undo: keep its sealed copy of the memberships?**
   - Answer: no. The restore it runs puts them back; remove `Memberships`, the fields of `RecycleResult` and
     `Restoration`, the Undo's `albums` and `locations`, and `MembershipService.restoreMemberships`.
   - Why: one way back for every exit. Both would put back the same rows, those still there, so the sealed copy only
     duplicates work and code, and makes each Undo larger. An Undo sealed before still opens, as `UndoSigner.open` reads
     only its own fields.
   - Other options: keep both (redundant); read the old fields for a day after the upgrade (code for a one-day window of
     a pre-release app).

10. **Locks and lock order?**
    - Answer: a recycle takes, after the people, a share lock on the albums and then the Locations of its assets, in ID
      order, then the kept rows, then the memberships it deletes. A restore and a move take the same after the people, of
      the assets out of the Trash, then the memberships they write. These are the locks of the External removal and
      return.
    - Why: without the share lock, an album or a Location deleted at the same time would fail the write at its key. A
      delete or a rename (whose `name_key` has a unique index, so it locks `FOR UPDATE`) holds only its own row and
      waits for nothing the recycle or restore holds; an entry into Browse and a move into a Category lock the row in a
      mode a share lock lets through; an add or a removal share-locks the assets first. So the one may wait for the
      other, never both. One PostgreSQL test for each new pair (T3, T4), proven by taking the lock out.
    - Other options: retry on a key failure (the guides forbid retries in place of an order).

11. **Both database engines?**
    - Answer: nothing engine-specific: both statements are shared `jdbc` ones that already run on both. Every new test
      but the two lock tests runs on both.
    - Why: `shareLockGroups` does nothing on SQLite, whose one write connection already holds off a delete.
    - Other options: none.

12. **Big sets?**
    - Answer: fine as is. Keeping and putting back are one statement for each table however many assets, and a restore's
      statement count stays flat. A recycle of a whole Library pays the kept rows' writes; a measurement is proposed.
    - Why: **Write sets, never asset by asset** (`docs/library-operations.md`).
    - Other options: none.

13. **Existing data?**
    - Answer: no schema change, so no database needs recreating. Assets already in the Trash lost their memberships when
      they were recycled, and nothing recorded them (the audit log records accounts alone; the Search document holds no
      album), so they come back in none, as today. Recoverable assets keep working as they do.
    - Why: there is no source to rebuild them from.
    - Other options: none possible.

14. **External folders and the Recovery window: is `recoverable_membership` already the answer?**
    - Answer: yes, and it can serve both uses at once. A Library's own asset is never a Recoverable asset, and an
      External asset is never in the Trash, so no asset has kept rows of both kinds. `getWork`, which counts kept rows,
      is asked only of an External folder's assets, and `unheld` checks `recoverable_asset` alone.
    - Why: read in `LibraryService`, `AssetDao` and the External folder suites.
    - Other options: none.

15. **Must a returned membership take a Location into Browse?**
    - Answer: no. A recycled asset's triage flag does not change in the Trash, a Location of Browse never becomes triaged
      again, and a Triaged Location may hold triaged assets. So the invariant holds, as `docs/organizing.md` already says
      of a restore and of Curation's Undo.
    - Other options: call `LocationService.enterBrowse` anyway (a lock and a write for nothing).

16. **Permissions?**
    - Answer: none beyond what a restore asks (`AssetRules.requireRecycle`).
    - Why: it puts back what the recycle took, which asked for no Organize either, as Curation's Undo does today.
    - Other options: ask Organize to put memberships back (a restore by an account without it would then lose them).

17. **What does the user see?**
    - Answer: a restored asset is back in its albums and Locations, and their counts come back, as the page refreshes
      the counts after every asset mutation already (`refreshCounts`). No dialog or snackbar speaks of memberships, so no
      words change, but for Curation's footer note (U1).
    - Why: read in `docs/ui/explorer.md`, `docs/ui/user-facing-messages.md` and `listeners/assets.js`.
    - Other options: show in the Trash's Detail panel where an asset will go back (a feature of its own).

18. **U1, the user's: Curation's footer note "…the Trash takes it out, and only Undo puts it back"?**
    - Recommended answer: drop the false clause: "{n} frames to trash are in an album or Location".
    - Why: the clause becomes false. The rest still tells the user that frames they put in an album are among those to
      trash, which may change their Picks. It is the smallest change to what the user designed.
    - Other options: remove the note with all that feeds it (task 12 lists it), since a recycle no longer loses
      anything; or reword it whole, for example "…: the Trash takes it out until it is restored".

19. **Logging?**
    - Answer: DEBUG lines for how many memberships a recycle kept and a restore or move put back, as the External paths
      log them; no INFO, as a recycle and a restore log at DEBUG today.
    - Other options: INFO (noisy for a routine act).

20. **Which tests?**
    - Answer: T1 to T4. T1 is table-driven over the ways in and out, so one test covers every exit but the Undo, which
      its own test guards. Three old tests that assert the old rule go.
    - Why: **Testing rules**: one happy path and the failure modes (a deleted album, a duplicate held back, a delete at
      the same time), at the service's public methods, at most four new tests in a file.
    - Other options: one test per way in and out (duplicates); a test of the cascade on purge (the schema's behavior,
      already held by `RepositoryIsolationTests` and the External purge tests).
