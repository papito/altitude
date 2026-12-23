# Centralize how results update after asset changes

## Goals

- One module decides which cells the grid removes, how the Selection changes, whether to rerun the search that
  produced the displayed results, which TODO and Location rows to reload, and which counts to refresh.
- Callers identify the affected assets or search when known and describe what changed. They can report that assets
  left the displayed results or that only album or Location memberships changed. `afterChange` chooses the updates.
- Differences between today's hand-written follow-ups go away where no guide records them. Those a user can see are
  fixed behind a test that fails first, where a JS test can reach them.
- The protocol that `docs/ui/batch-ops.md` (**What follows**), `docs/ui/pages.md` (**Nav refresh**) and
  `docs/ui/results.md` (**TODO row**) teach becomes code under a table test, and the three sections shrink.

## In plain words

After an asset is moved, recycled, or added to an album or Location, the page may need to update the grid, clear the
Selection, rerun the displayed search, or refresh counts. Today handlers implement these updates separately. Deleting
a folder leaves its Location counts stale, and some handlers rerun the wrong search.

With `afterChange`, the caller describes what changed and the module decides how to update the page.

```text
What changed?
 ├─ these photos
 │    ├─ they left the displayed results ─▶ they are unpicked, and their cells leave the grid
 │    └─ they stayed ───────────────────▶ they are unpicked
 ├─ an operation removed all matches from its search results
 │    ├─ those results are still displayed ─▶ clear the Selection and rerun the search
 │    └─ different results are displayed ───▶ preserve a newer Selection if no search is pending
 │                                            otherwise clear the Selection and rerun the displayed search
 └─ the change does not identify the affected assets
      ├─ they may have left ─────▶ the Selection goes, and the search runs again
      └─ nothing more is known ──▶ keep the grid and refresh the rows for all loaded cells
```

The counts are then refreshed: all of them, or the album counts alone after an add to an album.

## Where this comes from

An architecture review named this a deepening candidate. JS paths are under `altitude/static/js/`. Checked in the code:

- `refreshCounts({ assetIds })` (`assets/asset-actions.js`) has 9 call sites in 4 files. `assetIds` means a list, an
  empty list, "every loaded cell" when left out, or `NONE`. `frontend-app.js` holds five reloads that only delegate,
  and a single change schedules three Triage summary reloads. A microtask coalesces them into one request.
- "Search again, then count with `NONE`" is written in `listeners/assets.js` (`showWhatIsLeft`), twice in
  `listeners/curation.js` and in `listeners/external-folders.js`, and no two are alike. "Keep what is selected and
  only count" is written twice, as two rules: what was selected since the op began, and anything selected where
  External assets only came back.
- No test asserts the whole list of counts: two suites stub `refreshCounts`, and the others check
  four of its seven reloads. So nothing noticed that the list written by hand for Empty Trash lacks two.
- `LibraryService.deleteFolderById` recycles the folder's assets (`recycleAssets`, `leaveEverything`): they leave
  every album, every Location and their people's counts. The page reloads the nav and the tree alone.
- `searchAgain()` (`search-results/search.js`) reruns the search that produced the displayed results unless another
  search request is in flight. Four handlers call `runSearch()` to refresh the displayed results, which can retry
  a newer search that already failed.

### What follows today

| What happened (where) | Selection | Search | Rows read again | Counts | The difference |
|---|---|---|---|---|---|
| Picked assets left: recycle, sort, purge, restore (`assetsLeftView`) | Unpicked | If the grid empties, `runSearch` | Theirs | All | `runSearch`: accidental, a bug |
| Picked assets moved (`assetsMoved`) | Unpicked | The same | Theirs, TODO and Location | All | Location rows though no Location changed: accidental, logged |
| Album add or removal, picked | Unpicked | None | None | Albums | Deliberate (**Nav refresh**) |
| Location add or removal, picked | Unpicked | None | Theirs | Locations, Triage summary | Deliberate |
| An add by its dialog (`listeners/albums.js`, `locations.js`) | `unselectAdded` | None | Theirs, or all | As the two above | The follow-up written a second time: accidental |
| Op on a whole search (`wholeResultsTaken`) | Goes, or stays if selected since on other results | `searchAgain` | None, or all | All, for an album or Location removal too | The over-reload: accidental, not visible |
| Restore skipped some assets as duplicates (`pickedTakenInPart`) | Unpick affected assets, then apply the rule above | `searchAgain` | None, or all | All | Deliberate |
| Empty Trash (`trashPurged`) | Goes | None: the answer replaces the results | Every loaded Location row | Four by hand, without People and Sequences to curate | Accidental; its comment says "no exceptions" |
| Folder delete (`folderDeleted`) | Stays | None (deliberate, `docs/ui/explorer.md`) | Every TODO row | Nav and Triage summary | Accidental, a bug, logged for Locations |
| External folder change | Goes, or stays where assets only came back | `searchAgain`; `runSearch` once a gone folder left the search | None, or all | All | Deliberate; its own copy of the keep rule |
| Curation write saved (`curationChanged`) | Untouched | None | All | All | Deliberate (**TODO row**) |
| Curation's late write (`curationWriteSettled`) | Not reset | `runSearch` | None | All | No reset, `runSearch`: accidental |
| Curation closed, outcome unknown | Reset | `runSearch` | None | All | `runSearch`: accidental |
| Curation closed and the grid could not determine which cells to remove | Reset | `runSearch` | None | None, done already | `runSearch`: accidental |
| Location delete | Stays | `replaceId`, `runSearch` if named | All | Triage summary | Deliberate |

## Decisions

| # | Question | Decision |
|---|---|---|
| D1 | Name and home | `js/assets/after-change.js`, `createAfterChange`, beside `asset-actions.js` and `batch-op.js`: "the after-change module" |
| D2 | Replace `refreshCounts` or sit above it | Replace. `refreshCounts`, `assetsLeftView`, `showWhatIsLeft`, `wholeResultsTaken` and `pickedTakenInPart` go; `unpickTaken` and `unselectAdded` become private to the module |
| D3 | Interface | `afterChange(change)`, and `afterResultsReplaced()` for a caller whose own answer or search replaces the results |
| D4 | What describes a change? | Callers identify the affected assets or search with `assetIds` or `search` when known, and describe what changed with `left`, `stayed`, `came`, and `only`. `afterChange` chooses what to refresh. |
| D5 | Which rows does the module reload? | Reload rows for the named assets, for every loaded cell, or for none, based on the change. Remove `NONE` from `row-refresh.js`. |
| D6 | How does the module recognize a pending search and a newer Selection? | `search-results/search.js` tracks pending requests with `isSearchOut` and `searchAgain`. The module uses the Selection and the affected assets or search because operations have no recorded start time. |
| D7 | What does `left` mean if the affected assets are unknown? | Clear the Selection and rerun the displayed search. Preserve the Selection when possible only for `came`, `stayed`, or a change targeting a different search. |
| D8 | Reloads injected or imported | Injected as nine named reloads, built in `frontend-app.js`, whose five reload methods go; the grid's removal too. `search.js` is imported |
| D9 | The triple Triage reload | Goes: one ask per change. `peopleChanged` of a change to assets carries `countsOnly`, and the microtask join goes |
| D10 | Location rows | Read after a Location change, and after a change that names no asset. A move reads none |
| D11 | `removeAssetsFromGrid` | A plain export of a new `search-results/cell-removal.js`, the grid's own |
| D12 | The `runSearch` bug | The rule holds at all four sites: `searchAgain()` |
| D13 | Folder delete, Empty Trash | A folder delete reloads every count and every loaded cell's rows, and its results stay on show, as `docs/ui/explorer.md` records. Empty Trash is `afterResultsReplaced()` |
| D14 | Curation | Its three events stay. The close that only repairs the grid calls `searchAgain` or the removal itself |
| D15 | The adds | `assetsAddedToAlbum` and `assetsAddedToLocation`, each for the drop, the picks and the dialog |
| D16 | A whole search's album or Location removal reloads every count | Left as it is: nothing shows, and the fix needs a table of ops in a listener |
| D17 | The two smaller findings | `replaceId` then `runSearch` (a) is out. A drop on a selected asset (b) is in, as group E |
| D18 | Order | A, B, C, then D. E at any time |

## The deepened module

```js
// js/assets/after-change.js
export const ALBUMS = "albums"
export const LOCATIONS = "locations"

export function createAfterChange({ removeFromGrid, reloads }) {
    /** Updates the page after a successful asset write. Returns the search it ran, or null. */
    function afterChange({ assetIds, search, left = false, stayed = 0, came = false, only } = {}) {}

    /** Clears the Selection and reloads all counts after the caller replaces the results. */
    function afterResultsReplaced() {}

    return { afterChange, afterResultsReplaced }
}
```

**The interface.** A caller states facts and nothing else:

| Fact | Say it when | Where the caller has it |
|---|---|---|
| `assetIds` | The change identifies the affected assets. Omit IDs the response explicitly identifies as skipped. | Its request or the dialog's detail |
| `search` | It took every match of a search | The dialog's detail (`dialogSubject`) |
| Neither | The change does not identify the affected assets or search. | A folder delete, Curation, or an External folder |
| `left` | Assets left or may have left the displayed results. | A recycle always sets it. A move checks the displayed folder. |
| `stayed` | Set the count of skipped assets when the response does not identify them individually. | A restore's `duplicates` |
| `came` | Assets returned and the affected assets are unidentified. Apply the `left` rule first if both are set. | `assetsCame` |
| `only` | `ALBUMS` or `LOCATIONS`: memberships alone changed | The action |

**Behind the seam.** This table moves into the module's head comment, its one home:

| The change says | Selection | Grid | Rows read again |
|---|---|---|---|
| `assetIds` | Those are unpicked; after Select all nothing changes | Stays | Theirs |
| `assetIds`, `left` | The same | Their cells leave | Theirs, so none: no cell is left |
| `assetIds`, `left`, `stayed` | Those are unpicked | Preserve the Selection when possible | |
| `search` | The all state made over it ends | Stays | Every loaded cell's |
| `search`, `left`, same search displayed | Clears immediately | Rerun the displayed search | None |
| `search`, `left`, different search displayed | | Preserve the Selection when possible | |
| Nothing | Stays | Stays | Every loaded cell's |
| `left` | Clears immediately | Rerun the displayed search | None |
| `came` | | Preserve the Selection when possible | |

- **Preserve the Selection when possible.** Preserve the Selection and grid when something is selected and no search
  is pending. Reload TODO and Location rows for every loaded cell. Otherwise clear the Selection before rerunning the
  displayed search, so another Batch op cannot use stale results.
- **Counts.** Request each count once: nav, folder tree, albums, Locations, Triage summary, Sequences to curate, and
  People tab. `ALBUMS` reloads album counts only. `LOCATIONS` reloads Location counts, the Triage summary, and TODO and
  Location rows.
- **Location rows** are otherwise read only where every loaded cell's rows are: a change that names its assets and is
  no Location change leaves their Locations as they were.

**Dependencies.** The Selection and the search parameters are the page's own stores. `search.js` is imported: it reads
one class off the results pane and calls htmx, which two stand-ins cover. The nine reloads and the grid's removal touch
the DOM and the server, so inject the page's adapters from `frontend-app.js`. Tests use a double that records reload calls.

**What stays with callers**: the request and its message, the Recent destination, `setFolderOf` before the follow-up,
a move's `left` (`moveLeavesView`), the External assets told by their cells, a list's reload after the follow-up
(`folderAdded` last), Curation's Selection reset and its way back to Asset detail, and the folder that a gone External
folder takes out of the search.

## Changes

A, B and C each merge alone, in any order. D comes after them and rewrites the lines they touch. E stands alone.

### A. Refresh the displayed search (S)

1. **Test first**, in `scripts/test-js/batch-op-dialog.test.mjs`. Display one result from a folder and put a later search
   in the store with `searchParams().merge`. When `removeAssetsFromGrid` removes the last asset, verify that the page
   reruns the displayed search and restores it in the store. Today it sends the later search.
2. **`assets/asset-actions.js`**, `removeAssetsFromGrid`: `runSearch()` becomes `searchAgain()`.
3. **`listeners/curation.js`**: the three `runSearch()` become `searchAgain()`. `resumeAssetDetail` awaits its promise.

For the browser check, block another folder's search request in DevTools, open that folder, then unblock the request.
Recycle every asset in the displayed results and verify that the page shows the empty state for that search. In
Triage on the map, open Curation from Triage's row, recycle a frame, close Curation, and verify that the map refreshes.

Guides: `docs/ui/search-panel.md` **The search on show**, the `searchAgain()` bullet: the rule covers every
refresh of the displayed results, including after the grid empties and after Curation closes.

### B. A folder delete and Empty Trash refresh every count (S, a user sees it)

4. **Tests first**, in `batch-op-dialog.test.mjs`: `folderDeleted` asks for the count refresh, and so does
   `trashPurged`. Both fail today, on `reloadNav`.
5. **`listeners/folders.js`**, `folderDeleted`: `app.reloadNav()` becomes `app.assetActions.refreshCounts()`, before
   the tree's reload. Skip the separate tree count request because the list reload includes it.
6. **`listeners/assets.js`**, `trashPurged`: the four reloads become `app.assetActions.refreshCounts()`.

A user sees: after a folder delete the album and Location counts, the cells' Location rows, the People tab and
Triage's count of Sequences to curate are current at once. After Empty Trash nothing more is likely to show.

Browser check: with the Locations tab open and the Location field shown, delete a folder whose assets are in a
Location: the Location's count drops and those cells' Location rows empty. Then the same on the Albums and People tabs.

Guides: `docs/ui/pages.md` **Nav refresh**: a folder delete refreshes every count. Delete "Location counts and rows go
stale after a folder delete" from `triage/bugs.md`.

### C. One function per add (S)

7. **`assets/asset-actions.js`**: `assetsAddedToAlbum(detail)` and `assetsAddedToLocation(detail)`, as `assetsMoved`
   is for a move: the message, `unselectAdded`, the counts. `addAssetsToAlbum` and `addAssetsToLocation` end in them.
   The factory answers them in place of `reportAddedToAlbum` and `reportAddedToLocation`; `unselectAdded` is no longer
   exported.
8. **`listeners/albums.js`, `listeners/locations.js`**: the listeners of `assetsAddedToAlbum` and
   `assetsAddedToLocation` call the corresponding function with the event's detail. If the operation created an album
   (`created`), the album listener reloads the list after the follow-up. Skip its separate count request in that case.
9. **Tests**: `batch-op.test.mjs`, "An add with no additions…", calls `assetsAddedToAlbum`. The two "An add via …"
   tests of `batch-op-dialog.test.mjs` stay as they are and stay green.

Browser check: add two picked assets to an album and to a Location, by a drop and by the Move to menu: the same
message and counts either way. Add to a new album by the dialog: its row appears once.

Guides: `docs/ui/explorer.md` **Albums tab**: the add is followed up, not only reported, by one function.
`docs/ui/wiring.md` **From a gesture to the grid**, step 3, names the adds beside the move.

### D. The after-change module (L)

10. **New `search-results/cell-removal.js`**: `removeAssetsFromGrid` moves there as it is, with its comment.
    `listeners/curation.js` and `search-results/detail-panel.js` import it, and `createDetailPanel` loses its
    `assetActions` parameter, which it took for this alone.
11. **New `assets/after-change.js`**, as **The deepened module** has it. `unpickTaken` and the all-state rule of
    `unselectAdded` move in, with their comments. The comments of `showWhatIsLeft`, `wholeResultsTaken` and
    `pickedTakenInPart` become the head comment's table and rules. The header says that the tests run it under Node.
12. **New `scripts/test-js/after-change.test.mjs`**, and `notingReloads(done)` in `stand-ins.mjs` (**Tests**).
13. **`common/navigation.js`**: `reloadNav(repoId)`, the nav's request from `FrontendApp.reloadNav`, without the
    Triage reload. **`frontend-app.js`** builds the module from `removeAssetsFromGrid` and the nine reloads (`nav`,
    `folders`, `albums`, `locations`, `triage`, `sequences`, `people`, `todoRows`, `locationRows`), exposes
    `afterChange` and `afterResultsReplaced` on the app, and builds `createAssetActions({ context, afterChange })`.
    `reloadNav`, `reloadFolderCounts`, `reloadAlbumCounts`, `reloadLocationCounts` and `reloadTriage` go.
14. **`assets/asset-actions.js`**: `refreshCounts` and `assetsLeftView` go. Each action ends in one call:

    | Action | Tells `afterChange` |
    |---|---|
    | `recycleAssets` | `{ assetIds: withoutLeft(…), left: true }` |
    | `sortAssets` | `{ assetIds, left: true }` |
    | `assetsMoved` | `{ assetIds, left: moveLeavesView(folderPath) }`, after `setFolderOf` |
    | `removeAssetsFromAlbum`, `removeAssetsFromLocation` | `{ assetIds, left: true, only }` |
    | `assetsAddedToAlbum`, `assetsAddedToLocation` | `{ assetIds, search, only }` |

15. **`listeners/assets.js`**: `batchOpDone` and the whole-search branch of `assetsMovedToFolder` report, then call one
    local `followUp(detail)`: it records the Recent destination of a move over a search and calls
    `app.afterChange({ assetIds, search, left: true, stayed: duplicates })`. `wholeResultsTaken`, `pickedTakenInPart`
    and `showWhatIsLeft` go. `trashPurged` calls `app.afterResultsReplaced()`.
16. **`listeners/curation.js`**: `curationChanged` calls `app.afterChange()`, and `curationWriteSettled`
    `app.afterChange({ left: true })`. The close with `searchesAgain` keeps its reset and takes its `searching` from
    `app.afterChange({ left: true })`. When the grid cannot determine which cells to remove on close, call `searchAgain()`.
17. **`listeners/external-folders.js`**. If the deleted External folder is part of the current search, remove it from
    the search parameters and run the updated search with `runSearch()` before calling `app.afterResultsReplaced()`.
    Otherwise, when assets left or returned, call `app.afterChange({ left: assetsLeft, came: assetsCame })`. Remove the
    listener's Selection preservation rule, reset, and use of `NONE`.
18. **`listeners/folders.js`**: `folderDeleted` calls `app.afterChange()`. **`listeners/locations.js`**:
    `locationDeleted` calls `app.afterChange({ only: LOCATIONS })` in place of its two reloads, before the list's.
19. **`peopleChanged`**: the `people` reload announces it with `{ countsOnly: true }`. With that key,
    `listeners/triage.js` does nothing, as the module has asked Triage; without, it calls `reloadTriageSummary()`
    and `reloadTriageTodos()`. `alpine/components/merge-suggestions.js` tests `countsOnly` in place of the `assetIds`
    key, and the event's comment in `constants.js` says it. `reloadTriageSummary` loses its microtask join.
20. **`search-results/row-refresh.js`**: `NONE` goes, with its mentions in `todo-rows.js` and in the three listeners.
21. **The suites** follow (**Tests**).

Nothing changes for a user but this: a move reads no Location row; Curation's late write clears the Selection at once,
not as its results land; Empty Trash reads no row of the cells it replaces.

Browser checks:
- In Browse, drag two selected assets to a different folder. Verify that their cells disappear and all counts refresh.
- Triage: move two picked assets by the dialog. The cells stay, "No folder" leaves their TODO rows, and the Network
  tab shows one request for the Triage summary and none for Location rows.
- Select all, Recycle, confirm: the Selection goes at once, then the results and the counts are new. Again, but close
  the dialog, open another folder and pick an asset before the answer: the pick and the grid stay.
- Trash: restore two picked assets, one a duplicate: a warning, and the search runs again.
- Curation: recycle a frame and close: its cell leaves, and the counts are current.
- An External folder: Restore from its history with one asset picked: the pick stays. Delete the External folder on
  show: the search runs without it.
- Delete a Location, then a folder: the rows, the Triage summary and the counts follow.

Guides (each fact keeps one home):
- `docs/ui/batch-ops.md` **What follows**: its table and first two bullets go. The section says that both listeners
  report, then hand `afterChange` what the detail says the op was of; it keeps the External cells, the Recent
  destination and `folderAdded` last. **The add dialogs**: the `unselectAdded` bullet names `afterChange`.
- `docs/ui/pages.md` **Nav refresh**: `reloadNav`'s home, without the Triage call. **The counts** becomes what a
  caller says (`only`) and which list reloads come after. The **Do** bullet and **After an action on assets** name
  `afterChange` in place of `refreshCounts` and `assetsLeftView`.
- `docs/ui/results.md`: three sentences replace **TODO row**'s table: the rows read follow from what the change
  names, an empty list reads none, and a change asks once its write has answered. Four bullets are updated to match:
  the **Do** bullets on the removal's home and on saying which assets, **Triage summary**'s on who reloads it, and
  **Location row**'s first.
- `docs/ui/wiring.md`: the **Do** bullets on `unpickTaken` and `removeAssetsFromGrid`, the `peopleChanged` row of
  **Shared events**, and step 3 of **From a gesture to the grid**. `docs/ui/explorer.md` **How the lists load** and
  `scripts/test-js/README.md` (a row for `notingReloads`) name the new function.
- Delete "Reload the Location rows only after actions that change Locations" from `triage/improvement.md`.

### E. A drop starts its op through `startBatchOp` (S)

22. **`assets/batch-op.js`**: `startBatchOp({ op, targetId, onPicked, droppedId })`. Where a drop's asset is not in the
    Selection, `onPicked([droppedId])` runs and nothing else.
23. **`listeners/assets.js`** (`assetMoved`, `assetTrashed`), **`listeners/albums.js`**, **`listeners/locations.js`**:
    each drop is one `startBatchOp` call. `assetTrashed` no longer dispatches `batchAssetsRecycled`.

JS tests: none new. `batch-op.test.mjs` and `batch-op-dialog.test.mjs` send every drop already, and stay green.

Browser check: drop a picked thumbnail on a folder, an album, a Location and the Trash: the Selection goes. Drop one
that is not picked: it goes alone. After Select all, a drop opens its confirmation; a drop of an Exclusion does not.

Guides: `docs/ui/batch-ops.md` **Do** and step 2 of **From a gesture to the grid** (`docs/ui/wiring.md`): a drop
passes its asset as `droppedId`.

## Tests

**New: `after-change.test.mjs`**. Each test row supplies the displayed results, latest requested search, pending status,
Selection, and asset change. Assert the resulting Selection, search, grid updates, row reloads, and count requests.
Use the page's real stores and `search.js`.

- Every row of **Behind the seam**, with nothing selected, with picks made since, and after Select all.
- "Preserve the Selection when possible" with and without a Selection, including when a search is pending.
- After a newer search fails, verify that the module reruns the displayed search and restores it in the store.
- `only`: `ALBUMS` asks one count and no row; `LOCATIONS` its two counts and both kinds of row.
- Wherever all counts reload they are the same seven, and the Triage summary is asked once.
- Location rows: none for named assets, every loaded cell's for a change that names none.
- `afterResultsReplaced`: the Selection goes, the seven counts reload, with no row and no search.
- `afterChange` answers the search it ran, and null where it ran none.

**Existing test updates**

- `batch-op-dialog.test.mjs`: the app is built on the module with `notingReloads`. The `counts` stubs and the
  `refreshCounts` override go, and the assertions on callback names (`refreshCounts`, `reloadNav`,
  `reloadLocationCounts`, the adds' counts) become assertions on the rows read. Move duplicate dialog coverage to
  the table, including "After an operation, the displayed search runs again…", both "A late operation response…",
  "A late move response…" and "A late restore…". Keep one dialog test that verifies a late response still reaches
  the module after the dialog closes.
- `external-folders.test.mjs`: the same app. Its assertions on what `refreshCounts` was passed become the rows read.
- `selection.test.mjs`, `folder-paths.test.mjs`, `batch-op.test.mjs`: `createAssetActions({ context, afterChange })`,
  the first two on the module with the real removal. The tail of "Move reports the server's count…" that counts four
  reload callbacks goes.
- `triage-todos.test.mjs`: the two tests of `NONE` go; the empty list keeps its own.

**Stay**: the tests of groups A and B, whose assertions follow in D, and every test of what an action leaves of the
Selection and the grid. No test asserts a message's words beyond what the suites assert today.

## Risks

- **The descriptor grows.** A new input should describe a change that the current interface cannot express. Add a
  test case showing the required behavior.
- **Order.** `setFolderOf` comes before the follow-up, a list's reload after it, `folderAdded` last. The module keeps
  the Selection before the search. The rest is the callers', as today.
- **One more read of a list** where a reload follows the count refresh: a folder delete and a Location delete read
  their list twice and render it once, as a move that makes a folder does today.
- **`countsOnly`.** A listener of `peopleChanged` that misses the key reads the merge suggestions again after every
  change to assets. There are three listeners, all in task 19.
- **Two suites load `todo-rows.js`** through the Triage listeners. A missing stand-in shows as a failed import.
- **Read, not run.** Nothing here was built or tried in a browser. The `runSearch` bug is read off the code, and task 1
  is its first proof; if that test passes before the fix, group A stops there.
- **Other plans.** The four written beside this one (`search-filters-one-value`, `assets-leave-and-rejoin`,
  `import-drop-causes`, `dialog-form-refusals`) change the server and no file named here. This plan relies on two
  things they keep: the details `taken`, `duplicates` and `external`, and a refused form that announces no success.
  The Background tasks in the footer have been built since. They brought a store and a listener of their own, and the
  sections they changed in `docs/ui/wiring.md`, `docs/ui/batch-ops.md` and `docs/ui/results.md` are not the ones this
  plan changes.

## Rejected

The kept design puts the seam at what a caller knows, the change. Its depth: one function and six facts for fifteen
call sites. Its locality: the keep-or-search rule, the list of counts and the rule of the rows, each written once.

- **Keyed by Batch op** (`afterOp(op, subject)`, with a table of which ops leave and which counts move). Deeper for
  the nine ops, but seven callers are no op (a folder delete, a Location delete, an External folder, Curation's three
  events, Empty Trash), so a second interface would stand beside it. A move's `left` depends on the folder on show,
  not on the op.
- **The caller chooses the effects** (`followUp({ cells, unpick, search, rows, counts })`). One order, no depth: every
  caller still decides, and the rule has no one place. It is today's protocol under one name.
- **The module listens to every success event.** The seam would be the events, but a drop and a pick announce none,
  and the order with a listener's own work (the message, `folderAdded` last) would hang on which listener runs first.
- **A function per outcome** (`assetsLeft`, `assetsChanged`, `searchTaken`, …): nine names for six facts, and each
  dialog listener would branch on `assetIds` or `search`, which its detail already carries.
- **A pure `decide(change, page)` beside a runner.** An inner seam that only tests would cross: the noting reloads
  give the same table through the real interface.
- **`left` alone puts the user's Selection first.** A caller that forgot to reset would keep picks of assets that are
  gone. The safe default searches (D7).
- **`searchReplacing(param, fromId, toId)`, finding a.** Two lines at four of six sites. It is about how a search
  changes, and its sites belong with what follows a change to a Person.
- **Curation follows up once, at its close.** Fewer reads, but it rewrites the lifecycle `docs/ui/curation.md` records.

## Out of scope

- The other searches that mean "again" and call `runSearch()`: `searchAgainForPersonChip`, `personMerged` and the
  Detail panel's close. They belong with finding a, in a plan for what follows a change to a Person.
- Curation's writes, which read every loaded cell's rows under the modal after each save.
- What a folder delete leaves of the results (the first open question), and Empty Trash's answer, a message.
- Any change on the server, to a template or to `CONTEXT.md`: the module is no domain term.
- What follows the end of a Background task. The page now learns from the progress feed that an Import or a refresh
  has ended (**On the page**, `docs/progress.md`), but its results and counts stay as they were.
  `afterChange({ came: true })` would suit a later caller: assets came, and none is named. That needs a decision
  first: today the page asks the server for nothing when a message of that feed arrives (**Do**, same guide). Logged
  in `triage/improvement.md`, "Results and counts stay as they were when a Background task ends".

## Open questions for Andrei

1. **After a folder delete, do the results on show stay?** Today they do, with the cells of the recycled assets, and
   `docs/ui/explorer.md` records it. After group B those cells can show emptied Location rows. Options: (a) keep; (b)
   search again, as after an External folder's assets left (`afterChange({ left: true })` in task 18; the Selection
   goes); (c) search again unless something is selected. Recommended: (a) here, as the recorded choice; (b) is the
   tidier screen if you want it.
2. **The five late-answer tests of `batch-op-dialog.test.mjs`**: replace them by the table and keep one, or keep all
   as a second proof through the dialog. Recommended: replace.

## Grilling session

1. **What is the module told?** Facts of the change (D4). Others: effects to run; the Batch op; an event. Every caller
   holds the facts already, and the dialogs' details carry `assetIds` or `search` as they are.
2. **One function or several?** One, with six optional facts, and a second for replaced results. Others: a function
   per outcome or per subject. The dialogs pass their detail on with no branch.
3. **Does `stayed` earn a fact?** Yes. Other: the listener unpicks and says `left`. Then `unpickTaken` stays public
   and a listener still assembles a follow-up; `stayed` is the answer's `duplicates`, passed on.
4. **Does `came` earn one?** Yes. Other: a `keepsSelection` flag. `came` is the event's own `assetsCame`, and it
   states the change, not the effect.
5. **What does `left` alone do?** It always searches (D7). Other: the user's Selection first, which fails unsafely.
6. **Who lets the Selection go after an op on a whole search?** The module, by `shows(search)`. Other: the caller. It
   is the rule that was written three ways.
7. **How is "the results are replaced already" said?** `afterResultsReplaced()`. Others: `NONE` kept; a `replaced`
   flag; an empty list of IDs. A function with no options cannot be combined wrongly.
8. **Does the module search for a gone External folder too?** No, the listener runs that one search, as
   `searchAgain` would put the folder back. Others: a `without` fact; a store that never returns to a gone ID. Only
   one caller needs it.
9. **Where does the module live?** `assets/`. Others: `search-results/`, `listeners/`. It follows actions on assets
   and they call it; the grid's own part moves to `search-results/` (D11).
10. **Are the reloads injected?** Yes, nine by name. Others: imported; one coarse `counts(only)`. The list of what
    "every count" means is what broke for Empty Trash, so it sits in the tested module, not in an adapter.
11. **Is the search injected?** No. Other: a port. With the real `searchAgain` the table proves the rule of the search
    on show end to end, for two stand-ins.
12. **Where are the nine reloads built?** In `frontend-app.js`. Other: a new `assets/reloads.js`. Saying which
    function serves which reload is composition; only the nav's request was logic, and it moves out.
13. **Does the Triage join stay?** No. Other: keep it. Its comment gives the triple ask as its reason, and htmx queues
    a second request of the same host anyway.
14. **How do the People tab and Triage hear of a change to assets?** `peopleChanged` with `countsOnly`. Others: the
    `assetIds` key as today; a new event. The key now says what its listeners test for.
15. **Are Location rows read after a move?** No (D10). Other: as today. No Location changed, and the logged
    improvement asks for it.
16. **Does the `runSearch` rule hold for an emptied grid?** Yes. Other: no, the grid is not a whole search. The Empty
    state must be of the results the user was looking at, and a failed search asked for again can show other results.
17. **And for Curation's three?** Yes. Other: no, nothing searches under its modal. But a search can fail before
    Curation opens, and Asset detail comes back through a cell of the results it left.
18. **Does Curation's late write put the user's Selection first?** No. Other: yes, as a late op does. Its grid may
    hold frames the write recycled, so it stays a search, and the Selection now goes at once.
19. **Does a folder delete search again?** No (D13). Other: yes. It is the first open question.
20. **Does a whole search's album removal reload albums alone?** Left as it is (D16). Other: a table of ops in the
    listener, for nothing a user sees.
21. **Findings a and b?** b in, a out (D17). `docs/ui/batch-ops.md` already asks for b, in listeners this plan edits;
    a is of other files and another concern.
22. **What becomes of each suite's hand-built actions?** `createAssetActions({ context, afterChange })` on the module
    with noting reloads. Other: a stub in `afterChange`'s place everywhere. The suites keep proving the Selection and
    the grid through the real module.
23. **Does the folder-delete fix wait for the module?** No, group B ships it on `refreshCounts`. Other: only in D. The
    bug is logged, the fix is two lines, and D then only renames the call.
