# Select all: Batch ops on everything the results hold

## Goals

As stated at the start of the work:

- Right now a user can perform batch operations on selected assets, but they also need to perform them on all assets
  in the result set as the batch.

Added during the session:

- A user can Shift+Ctrl+click to mark an exclusion instead. It shows a yellow minus badge in place of the check.

In the glossary's terms, settled during the session: a **Batch op** acts on the **Selection**; **Select all** makes the
Selection everything the results hold, shown in the grid or not; an **Exclusion** takes one asset out of it without
ending it.

## Decisions

Each was put as a question during the planning session; the answer is the one chosen.

| # | Question | Decision |
|---|---|---|
| D1 | How does a user say "everything"? | An explicit Select all puts the Selection into an all state. A batch stays "the Selection"; nothing acts on everything unless the user asked for everything. |
| D2 | An asset is unpicked in the all state | A plain click on a check ends the all state: the Selection becomes the cells the grid holds, without that one and without the Exclusions. (Decided first with no exclusions at all, then revised with D13.) |
| D3 | Which Batch ops take the all state? | Every one but Curate Selected, which is hidden there: Move, Recycle, Add to album, Remove from album, Add to location, Remove from location, the drops, and in the Trash Purge and Restore. Sort already does. |
| D4 | Which whole-results ops are confirmed? | Every one, always, by a dialog that states the exact count, with initial focus off the action. Picked assets still act on the click. A drop opens its dialog after the drop. Add to album and Add to location state the count in their own dialog. |
| D5 | A Describe search's results | No Select all there, and the server refuses a whole-results op that carries a description: a likeness ranking is acted on as picked assets alone, the rule Sort already follows. |
| D6 | Assets the account may not act on | The whole op is refused and nothing is written, as for picked assets (`AssetRules`); the server's words are shown and the dialog stays open. |
| D7 | How large may an op be? | No cap, one transaction, all or nothing, as Sort and a folder's delete are. |
| D8 | The control | A "Select all" button beside the Total, and Ctrl/Cmd+A. In the all state the Batch ops bar reads "All 1,234 selected". |
| D9 | Terms | **Selection**, **Select all**, **Exclusion** and **Batch op**, in `CONTEXT.md`. "Result set" and "Batch" as a noun for the assets are avoided. |
| D10 | How does a whole-results op reach the server? | Sort's shape, generalized: one confirmation dialog for every op, one htmx submit route per op under its own Permission, one service helper that resolves the search inside the op's transaction and hands the IDs to the existing ID-based method. The ID-based routes and client flows are untouched. |
| D11 | Triage's "Move … out of Triage" with no Selection | Unchanged: it still offers everything, confirmed. In the all state it reads and acts the same. |
| D12 | Purge of picked assets | Confirmed by the same dialog, as a separate last group: it is the one op with no way back, and an open item of `docs/READINESS.md`. |
| D13 | Taking one asset out without ending the all state | An Exclusion: Shift+Ctrl+click on the cell, which then shows a yellow minus where the check was. The same click, or a plain click on the minus, puts it back and stays in the all state. Every whole-results op leaves the Exclusions as they are. |
| D14 | How far the gesture reaches | Clicks only, in the all state alone. Outside it there is nothing to exclude from, so the click stays today's Shift+click, which toggles the pick. No box excludes. |

## Assumptions to confirm at review

These follow from the decisions or from Sort's precedent but were not asked. Each is cheap to change before
implementation starts.

- "Everything" is resolved on the server as the op runs, from the search's filters, never from a snapshot of IDs. The
  dialog's number is the count as it renders and the answer's is the real one, so the two differ when assets arrive or
  leave in between.
- On a Mac the gesture is Shift+Cmd+click: Ctrl+click is macOS' secondary click, for which Chrome and Safari fire
  `contextmenu` and no `click`. Either modifier is taken on every platform, the Ctrl/Cmd rule `global.js` already has.
- The minus badge is the check's disc in `--warning-color`, the theme's amber and its nearest token to yellow, with a
  minus drawn as the check is. An excluded cell carries no other selected paint.
- With Exclusions the bar reads "All 1,234 but 3 selected" and Sort's button "Move all 120 but 3 out of Triage". A
  capped total reads "All 10000+ selected". The dialog always states the exact count.
- While there are Exclusions the Select all button shows again, and it or Ctrl/Cmd+A clears them. A Shift+drag box
  over excluded cells puts them back, since it adds to the Selection.
- Exclusions end with the all state: they become cells that are not picked. An Exclusion that no longer matches the
  search changes nothing.
- Select all always enters the all state, even when every match is already in the grid, so its ops are always confirmed.
- A drag of one thumbnail that is not excluded acts on everything in the all state, behind the confirmation: the
  existing rule that a drop of a selected asset is the Selection's. A drag of an excluded one moves that asset alone.
- In map layout Select all is offered and means the whole search the Total counts, not the crowded-pin panel's map
  area, as Sort's button does today.
- After a whole-results op the same search runs again, which clears the Selection. The adds change no cell, so they
  only clear the Selection.
- Ctrl/Cmd+A acts only where the button is offered, outside text fields and with no dialog, panel or menu open.
  Anywhere else the key is the browser's.
- The button is rendered for an account that holds at least one Batch op in the view. A Guest never sees it.
- Every whole-results op takes the tree's turn before it resolves its search, as Sort does. The cheaper alternative is
  to take it only for the ops that already do (move, restore, sort).
- The dialog route is a POST that only reads, as the TODO rows' route is: the Exclusions cannot ride a URL. It is gated
  for members and refuses, in code, an op whose Permission the account lacks. A route's gate cannot depend on a
  parameter, so the route table says why.
- A group header's checkbox reads checked in the all state and indeterminate once one of its cells is excluded.
  Unchecking it ends the all state, leaving the cells the grid holds but that group's.
- `DELETE /api/asset/r/:repoId/purge` stays for API clients once the page no longer calls it (D12).
- The dialogs' wording:

  | Op | Sentence | Action |
  |---|---|---|
  | Move | "1,234 assets move to folder "Summer"." From the Trash it adds: "They leave the Trash. One whose content was imported again stays." | Move all 1,234 (success) |
  | Recycle | "1,234 assets go to the Trash. They leave their albums and Locations, and a restore does not put them back there." | Recycle all 1,234 (warning) |
  | Remove from album | "1,234 assets leave album "Portfolio". The assets themselves stay." | Remove all 1,234 (warning) |
  | Remove from location | "1,234 assets leave Location "Lisbon". The assets themselves stay." | Remove all 1,234 (warning) |
  | Restore | "1,234 assets leave the Trash. One whose content was imported again stays." | Restore all 1,234 (success) |
  | Purge | "1,234 assets are deleted permanently. Nothing brings them back." | Delete all 1,234 permanently (error) |
  | Add to album, Add to location | Their own dialogs gain: "All 1,234 assets of these results are added." | Add (as today) |

  With Exclusions the number is the exact count without them, and the sentence gains: "The 3 you excluded stay as they
  are."

## Adjustments approved before implementation

The assumptions above were accepted as written, with these changes to the plan:

- **An op's target is sent as `targetId`.** The search's filters already use `folderId`, `albumId` and `locationId`, so a
  whole-results op that names its target by one of those would send two values under one name (all of album X added to
  album Y). The forms of picked assets keep their names.
- **Sort's button asks the shared dialog route as soon as its own is removed** (changes 6 and 7), and change 15 only adds
  the all state to it.
- **Change 12 is made after changes 13 to 15**, so no commit offers Select all while the ops would send an empty list of
  IDs.
- **Ctrl/Cmd+A does nothing once everything is selected.** The button is hidden then, and the browser would otherwise take
  the key and highlight the page's text.

## Decided after the implementation

Asked for once the work above was built and tried; where they differ from it, these are what the code does.

- **A box excludes too (D14, and the first line of Out of scope).** In the all state a drag with Shift and Ctrl, or Shift
  and Cmd on a Mac, makes an Exclusion of every asset the box touches. It only ever marks, so overlapping boxes do not
  undo each other; a box with Shift alone puts them back, as it did. With picked assets it adds, as a box with Shift
  alone does.
- **A purge over a whole search takes the assets its dialog counted, or none.** One recycled after the dialog counted
  stays in the Trash. Where the rest are not the very assets counted, the purge is refused and deletes nothing. Every
  other op still takes what its search matches as it runs (the first assumption above).

## What the code says today

- The Selection is a set of IDs in the `selectedAssets` store. It holds only cells that were in the grid when they were
  picked, never reaches unloaded pages, and every new search resets it. There is no Select all.
- A click on a cell's check, or a Shift+click on its image, toggles its asset, whatever else is held. A thumbnail drag
  never starts while Shift is held. The check is drawn only on a selected cell.
- The Batch ops bar (`includes/batch_ops`) shows only while the Selection is not empty. Every op sends `assetIds`.
- Sort is the one op that takes a whole search: `TriageController` serves a dialog that counts and a submit that sends
  the search's filters back, and `LibraryService.sortMatching` reads `SearchService.matchingIds` under the tree's turn
  in the transaction that sorts. An ID set binds as one value on both engines, so a large set needs no chunking.
- Picked assets act on the click with no confirmation, Purge included. Add to album and Add to location open a dialog
  to pick the target. A drop on a folder, album or Location row acts at once.
- Recycling and restoring are judged per asset (`AssetRules.requireRecycle`): a triaged asset takes a Curate
  Permission, Curate own only the account's own, a sorted one Recycle. One refused asset fails the whole operation.
- htmx requests have no timeout (`defaultTimeout: 0`); the axios client gives up at 60 s. A dialog's submit therefore
  waits for the server however long the write takes. A form route's body is limited to 64 KB; a JSON body behind a
  login is not.
- Cells that enter the grid are not painted from the store. The grid keeps a window of about 600 cells, so a picked
  cell on a page folded away and reloaded comes back unpainted while its ID is still counted as selected. The same
  window bounds "the cells the grid holds" (D2).

## Changes

The groups are ordered so that each can be reviewed and merged on its own. A and B are the server, C and D the page,
E closes the READINESS item and F is language and guides. C does not depend on A or B.

### A. Whole-results ops in the services

1. **One helper resolves a search inside the op's transaction.** `LibraryService` gains a helper that opens the
   transaction, takes the tree's turn, resolves the search's scope, reads `SearchService.matchingIds` and hands the IDs
   to the operation given. It refuses a description, with one message worded for any op in place of `SORT_DESCRIBED`.
   `sortMatching` becomes its first caller and keeps its refusal of a view that is not Triage's.
   *Why:* D10 and D5. The set must be the one the search matches as the op runs, and Sort already has the code that
   guarantees it; extracting it is the project's rule for logic that appears more than once.

2. **A search can leave given assets out.** `SearchQuery` gains `exceptIds`, empty by default, which
   `SearchQueries.matching` renders as one more predicate, the set bound as one value. Only a whole-results path sets
   it; no paged search carries it.
   *Why:* D13. Every predicate of a search is built once, in `matching`, so the count a dialog states and the IDs an op
   reads leave the same assets out and cannot disagree.

3. **Each op gains a whole-results twin, one line over the helper and its ID-based method.**
   `LibraryService.moveMatching`, `recycleMatching`, `restoreMatching` and `purgeMatching`; `AlbumService.addMatching`,
   `addMatchingToNewAlbum` and `removeMatching`; `LocationService.addMatching` and `removeMatching`. Each answers the
   counts its dialog reports: how many it took and, for a move or a restore, how many stayed in the Trash as duplicates.
   `moveAssetsToFolder` answers the assets it moved for that. `purgeMatching` queues after its commit, as a purge of
   picked assets does. `AssetRules` is not touched.
   *Why:* D3, D6 and D7. The ID-based method stays the one implementation of each op, as `sortInTurn` is for Sort, so
   whole results inherit every rule a Selection has: the locks, the per-asset Permissions, duplicates left in the Trash.

4. **One reader of a whole search's parameters.** `TriageController.searchParams` and `searchOf` move into
   `SearchRequestParser`: the one list of a whole search's filters, each under its `Api.Field.Search` name. It gains
   `triaged`, which narrows Browse and the Trash and is ignored in Triage, and the Exclusions, read as a batch dialog's
   `assetIds` are (`Api.Field`, so the route table's probes see them). The caller says whether the view is forced
   (Sort's) or read from the request.
   *Why:* D10 and D13. What a dialog reads, what it writes back as hidden fields and what a submit reads must stay one
   list for every op, as they are for Sort.

### B. Routes and the confirmation dialog

5. **`BatchOp`, the whole-results ops as an enum.** Each case carries its API value, the Permissions that allow it and
   the route its dialog submits to: Move, Recycle, Restore, Purge, Remove from album, Remove from location, Add to
   album, Add to location and Sort.
   *Why:* D10. The dialog route, the templates and the client must agree on the ops; one enum is the list, as
   `TriageSubset` is for the to-dos.

6. **`htmx/batch_confirm_dialog` replaces `htmx/sort_triage_dialog`.** One `modal` fragment words every op in one
   match on `BatchOp` (the wording above), states the exact count, carries the search's filters and the Exclusions as
   hidden fields and posts them as JSON to the op's submit route. It keeps what the Sort dialog has: no autofocus
   selector, so focus is never on the action; `hx-sync="drop"`; no action when the count is zero. It declares one
   success event for every op, whose detail names the op. The stylesheet is renamed with it.
   *Why:* D4. Sort's dialog is already this dialog for one op.

7. **`BatchController` serves the dialog and the submits.**
   - `POST /htmx/batch/r/:repoId/dialogs/confirm`, a JSON body: the op by name, the search's parameters, the
     Exclusions and the op's target. A member's route that refuses an op without its Permission (403), a description
     (409) and a search that names no single album or Location for the two removes (400); a target is read scoped, so
     another Library's is a 404. It counts with `LibraryService.count`, exactly and without the Exclusions. For the two
     adds it renders their own dialog (change 8). A count past the read time limit is a 503.
   - `POST /htmx/batch/r/:repoId/move`, `recycle`, `restore`, `purge`, `remove-from-album` and `remove-from-location`,
     each under `@requirePermission` with what its ID-based route takes, answering through `dialogSuccessResponse`.
   - `GET /htmx/triage/r/:repoId/dialogs/sort` is removed; Sort's button asks the shared route. Sort's submit stays and
     reads the Exclusions too.

   Each route gets its row and probes in `RouteTableTests`.
   *Why:* D10: one gate per submit route, so the decorators and the route table hold as they are. D6: a refusal is the
   server's plain-text 403, which the dialog operation lifecycle already shows while the dialog stays open. D13: a
   dialog can state an exact count only if it is given the Exclusions, which a URL cannot hold.

8. **Add to album and Add to location take a search in place of `assetIds`.** Given a search, their templates render
   the count sentence, the filters and the Exclusions as hidden fields, and the target chosen when one is named. Their
   submits read the filters when present and `assetIds` otherwise; a body with both or neither is a validation error.
   Their own dialog routes, which picked assets use, are not touched.
   *Why:* D4 and D10. Both ops already confirm through a dialog that names the target, so the whole-results form needs
   no second dialog, and a drop reuses it with the row chosen.

### C. The Selection's all state

9. **The `selectedAssets` store holds the all state and its Exclusions.** `selectAll()` enters the all state and
   clears the Exclusions; `isAll` says so. In it `contains` is true for every asset not excluded, and a new label
   getter words the count ("All 1,234 selected", "All 1,234 but 3 selected", "12 selected"). `toggle` and `deselect`
   of an asset that is not excluded end the all state, leaving the cells the grid holds without that one and without
   the Exclusions; of an excluded one, they put it back. `toggleExclusion` marks or clears one, and outside the all
   state is `toggle`. `select` puts an excluded asset back and changes nothing else; `reset` ends it all. `toArray`
   stays the picked IDs alone, so every sender of IDs asks `isAll` first. The group checkbox reads the all state
   through the store.
   *Why:* D1, D2 and D13. The store is the one place a Selection changes, so box selection, the group checkboxes and
   drags follow without rules of their own.

10. **Cells entering the grid are painted from the store.** The handler that records a page's arrival paints each
    arriving cell as the store holds it, selected or excluded, appended or reloaded.
    *Why:* the all state needs every arriving cell painted, and the same lines close today's gap, where a picked cell on
    a reloaded page looks unselected while it is still counted.

11. **The gesture and the minus.** The grid's click listener (`bindAssetSelection`) takes a Shift+click with Ctrl or
    Cmd held, anywhere on a cell's thumbnail, as `toggleExclusion`, ahead of the Shift+click it would otherwise be.
    The store paints an excluded cell with a class of its own, and `includes/search_results.css` draws the minus under
    it where it draws the check under `selected`.
    *Why:* D13 and D14. One listener already decides what a click on a cell means.

12. **The button, the count and the key.** `includes/search_results` renders "Select all" beside the Total for an
    account that holds a Batch op in the view, never over a description; it is hidden while the total is zero and in
    the all state with no Exclusion. `includes/batch_ops` shows the store's label and hides Curate Selected in the all
    state. `global.js` binds Ctrl/Cmd+A to the same act. The style guide gains the button, the all state's bar and an
    excluded cell.
    *Why:* D8, D3 and D5, and the style guide records every convention it shows.

### D. Whole-results ops on the page

13. **In the all state a Batch op asks for its dialog.** One small module requests the dialog into the general modal
    with the op, its target, the search params store's counted parameters and the store's Exclusions. The batch
    listeners (`listeners/assets.js`, `albums.js`, `locations.js`) call it in the all state where they call an ID-based
    action otherwise, so a button, a drop of the Move handle and a drop of one thumbnail all arrive there. Add to album
    and Add to location, by button or by drop, go the same way.
    *Why:* D4. The listeners are already the one place a Batch op starts, whatever started it.

14. **One listener ends every whole-results op.** On the dialog's success event it reports the server's numbers in the
    op's words, runs the same search again and reloads every count, reading no TODO row. `triageSorted` and its handler
    fold into it.
    *Why:* this is what a whole Sort does today, and after any whole-results op the grid no longer says what the search
    matches.

15. **Sort's button in the all state.** The `sortOutOfTriage` component counts picked assets alone, so in the all state
    it offers everything, naming the Exclusions ("Move all 120 but 3 out of Triage"), and `listeners/triage.js` asks
    for the dialog as with no Selection, sending the Exclusions.
    *Why:* D11 and D13.

### E. Purge of picked assets is confirmed

16. **The Trash's Purge always asks.** With picked assets the button requests the same dialog with its `assetIds` in
    place of a search: the count is their number, the dialog carries them as its hidden field, and the purge submit
    takes them in place of the filters. On success the picked cells leave the grid in place, as they do today. The
    page's `purgeAssets` flow goes, and the open item of `docs/READINESS.md` is ticked.
    *Why:* D12.

### F. Language and guides

17. **Glossary.** `CONTEXT.md` already holds Selection, Select all, Exclusion and Batch op. Sort's entry is brought
    into line: its button reads "Move 12 selected out of Triage" for picked assets, and names the Exclusions in the
    all state.
    *Why:* "while there is a selection" no longer tells the two forms apart.

18. **Guides, in the change that makes each true.** `altitude/AGENTS.md`: Search results and date grouping (who reads
    `matchingIds`, the new predicate), Triage summary and empty Triage results (Sorting a whole search), Library stats
    and purging, Permissions on routes, Lock order, Route Layout. `altitude/views/AGENTS.md`: Alpine.js Stores,
    Selection, Event Flow, Modals, Sort dialog, Results title, Batch ops, Group headers, Box selection, Infinite
    scroll, Controls follow Permissions, Nav refresh, Style guide, Key Files, and `global.js`' own header for the key.
    `docs/test-coverage.md`: the new service tests. `docs/READINESS.md`: the purge item.
    *Why:* the project rule that a change updates the guide that owns it. Listed so no guide is missed, not as separate
    work.

## Tests

Server changes are test-first, on both engines, each test opening with its Scaladoc sections.

- `SearchServiceTests` and `SearchSqlTests`: a search with `exceptIds` counts and reads the same assets; an ID that
  matches nothing changes neither.
- `LibraryServiceTests`, `LibraryServiceRecycleTests` and `LibraryServiceRestoreTests`: each op over a whole search,
  narrowed by a folder, a Person and Search text, in the view it belongs to; an Exclusion is left as it was; an asset
  that arrives between the count and the op is taken too; a description is refused; duplicates stay in the Trash and
  are counted.
- `AssetPermissionTests`: one asset the account may not recycle or restore refuses the whole op and writes nothing.
- `AlbumServiceTests` and `LocationServiceTests`: an add skips members and takes a Triaged Location into Browse as an
  ID-based add does; a remove takes the search's matches alone.
- `RepositoryIsolationTests`: another Library's assets are never touched, and its IDs as Exclusions name nothing.
- A lock-order test for each path the tree's turn is new to: recycle, and the album and Location memberships.
- `BatchControllerTests`: per op, the dialog's count with and without Exclusions, its wording and hidden fields; the
  op refused without its Permission; a description; a foreign target; each submit's success detail.
  `TriageControllerTests` loses the Sort dialog's cases to it. `AlbumActionControllerTests` and
  `LocationActionControllerTests`: the add by search. `SearchResultsControllerTests`: the button by Permission and
  view, absent over a description.
- `RouteTableTests`: the new routes and their probes.
- Under Node, a new `scripts/test-js/` suite for the store: entering and leaving the all state, marking and clearing
  an Exclusion, what a plain click does to a check and to a minus, the label, `contains`.
- Browser check, by hand: arriving cells painted, the gesture on a Mac and elsewhere, the minus in both themes, the
  bar's count, each dialog from a button and from a drop, the group checkboxes, Ctrl/Cmd+A, the map layout.

## Out of scope

- A box that excludes, and any way to exclude without a keyboard.
- Excluding an asset the grid has not loaded.
- Curate Selected from the all state.
- Whole-results ops over a Describe search.
- A cap, a time limit, or a background job with progress for very large ops.
- A way for a Curate own holder to act on "all of mine" in a shared Triage (there is no owner filter).
- A confirmation for any other op on picked assets.
- The Trash's "Purge recycle bin", which empties the whole Trash whatever narrows the results.
- A group checkbox that reaches unloaded pages, and Escape as Deselect all.
- An Undo of any Batch op.
