# Sort out of Triage, and triaged folders and Locations

## Goals

As stated at the start of the work:

- A user can create folders and Locations in Triage and in Browse. Folders, Locations and People that do not yet exist
  in Browse but were created in Triage stay in Triage until at least one related asset is moved out of Triage.
- Moving an asset into a folder no longer takes it out of Triage (commit `b37852b2`). Add an explicit button that
  moves assets out of Triage: either the entire current result set or the current selection.
- The user may be viewing the whole of Triage or a subset of it (a search, a Person, a Location and so on). With no
  selection the button acts on the entire result set and shows its count; with a selection it acts on the selection
  and shows its count.
- The button's parent is `#triageRow`. It is a success button.

## Decisions

Each was put as a question during the planning session; the answer is the one chosen.

| # | Question | Decision |
|---|---|---|
| D1 | Where does an asset in no folder land when it leaves Triage? | The root folder, as an import sorted to the top level does. Every sorted asset keeps a folder. |
| D2 | How is a folder or Location known to be Triage's alone? | A stored one-way flag, set when it is created in Triage, cleared for good the first time it holds a sorted asset. |
| D3 | Does Browse list them while "Show triaged items" is on? | Yes: they follow the switch, as the People tab already does. Off, Browse hides them. |
| D4 | People | No flag and no change: a Person with no sorted asset is already left off Browse while the switch is off. |
| D5 | Adding, in Browse, a name a hidden one holds | The hidden folder or Location is adopted: it enters Browse and the add succeeds. A Location keeps its own pin and Category. A rename into a taken name is still refused, with a message that names Triage. |
| D6 | What brings one into Browse? | Any first sorted asset, by any path, and with it every folder above and a Location's Category. Nothing in Browse ever sits under something hidden. |
| D7 | What does "entire result set" move? | Everything the search matches at that moment, on the server, loaded in the grid or not and past the toolbar's cap. A confirmation dialog shows the exact count first. |
| D8 | Where is the selection's button? | In `#triageRow`, which becomes sticky under the toolbar. |
| D9 | Undo, and confirming a selection | Sorting is one-way. A selection moves on the click, unconfirmed. Only the whole result set is confirmed. |
| D10 | Permission | Organize, for any account's triaged assets. |
| D11 | Frames still in a Sequence | They move like any asset, and nothing mentions Sequences. |
| D12 | Labels | "Move all 120 out of Triage" and "Move 12 selected out of Triage" ("Move all 10000+ out of Triage" past the cap). |
| D13 | A Describe search's results | The button shows only while there is a selection; a likeness ranking is never moved as a whole. |
| D14 | Pickers and option lists outside the explorer | One rule everywhere: a triaged folder or Location is offered where triaged assets are in scope and nowhere else. The Import page and Watch folders do not offer them. |
| D15 | The term | "Triaged folder" and "Triaged Location", parallel to "triaged asset". The act is "Sort". All three are in `CONTEXT.md`. |
| D16 | A marker | A triaged folder's or Location's icon takes Triage's accent color wherever the row is listed. |

## Assumptions to confirm at review

These follow from the decisions but were not asked. Each is cheap to change before implementation starts.

- "Created in Triage" means created from the Triage view. A folder or Location added in Browse is never triaged, even
  while "Show triaged items" is on. Added in Browse under a triaged parent or into a triaged Category, it brings that
  parent chain or Category into Browse (D6).
- The viewed scope's green wins over the triaged marker's accent on a row that is both.
- After a whole result set is moved, the same search runs again in Triage. Narrowed results then show the Triage empty
  state with its "Show all results (in new tab)" link, which now finds the moved assets in Browse.
- The button is not rendered at all when the results hold nothing, and not in Browse: a triaged asset selected in
  Browse has no way out of Triage from there. Asset detail gets no button either.
- A triaged folder or Location that is never used stays triaged indefinitely. Nothing cleans it up.
- A Browse URL that names a triaged folder or Location while the switch is off still renders its results title over
  no results. Nothing is refused.

## What the code says today

- `LibraryService.sortAssetsIntoFolder` clears the triage flag and the Sequence and requires a destination folder. No
  route calls it; seven integration suites use it to set up sorted assets.
- A triaged asset may be in no folder. A sorted asset is always in one.
- The folder tree (`GET /api/folder/r/:repoId/tree`) and the Location list (`GET /api/location/r/:repoId/list`) take no
  view and are the same in Browse and Triage. The People list takes `triaged`, sent only when the view is Triage or
  the switch is on.
- A folder's count is of sorted assets only. A Location's count is of all its members.
- `#triageRow` is rendered in Triage alone: the Triage summary and Curate All for the whole of Triage, the Triage-only
  notice for narrowed results, and no row for the Triage empty state. It is outside `#searchControl` and scrolls away.
- Folder delete and Purge resolve their whole set on the server in one transaction, and an ID set binds as one value
  on both engines, so a large set needs no chunking.

## Changes

The groups are ordered so that each can be reviewed and merged on its own. Groups A and B deliver the button; C to E
deliver triaged folders and Locations and do not depend on B.

### A. Sorting on the server

1. **`LibraryService.sortAssets(assetIds)` replaces `sortAssetsIntoFolder`.** One transaction: the tree's turn, the
   rows locked in ID order among the live triaged assets alone, then `is_triaged` false, `sequence_id` NULL, and
   `folder_id` the root folder's where it is NULL; the stats move from triage to sorted through
   `StatsService.transition`. It answers the number sorted. An ID that is recycled, already sorted or unknown is
   skipped, not refused. `placeInFolder` loses its `sort` parameter, since a move never sorts.
   *Why:* sorting no longer has a destination (D1), and the old method is dead outside tests. The suites that used it
   to build sorted assets move the asset into its folder and then sort it.

2. **`LibraryService.sortMatching(query)` sorts a whole search.** In the same transaction it reads the IDs the query
   matches (a new `SearchDao.matchingIds`, the `matching` relation with no cap) and hands them to the code of change 1,
   so both paths share one implementation. It refuses a query that is not the Triage view's, and one with a
   description.
   *Why:* D7 and D13. Reading the IDs inside the transaction that locks them means the set is the one that exists when
   the user confirms, and the result reports the real number.

3. **Routes, Organize on each.**
   - `PUT /api/asset/r/:repoId/sort`, a JSON body of `assetIds`, beside the move route in `AssetController`.
   - `GET /htmx/triage/r/:repoId/dialogs/sort` with the search's parameters: the confirmation dialog, holding
     `LibraryService.count` of the same query and the parameters as hidden fields.
   - `POST /htmx/triage/r/:repoId/sort`: the dialog's submit. It answers through `dialogSuccessResponse` with the
     number sorted in the success detail.

   Both Triage routes parse through `SearchRequestParser` with the view forced to Triage, so they cannot name another
   view. Each route gets its row in `RouteTableTests`.
   *Why:* D7, D9, D10. A selection is IDs, as every batch op's is; the whole set is a search, which only the server
   can resolve.

### B. The button

4. **`#triageRow` sticks under the toolbar.** It takes `position: sticky` at the title's and toolbar's combined
   height, paints the pane's background as they do, and uses padding where it now has a side margin so the grid never
   shows through. `sticky-offsets.js` observes the row as well and writes two values: the row's `top` (title plus
   toolbar) and the group headers' `top` (title, toolbar and row). The map layout and the crowded-pin panel are
   unchanged.
   *Why:* D8. Group headers stick under everything above them, so the row's height must be part of their offset.

5. **The button, and the selection's path.** `includes/search_results` renders `#sortOutOfTriage` last in the row, a
   small success action button, for a holder of Organize, in both the whole-of-Triage row and the narrowed one. Its
   label reads the `selectedAssets` and `resultsTotal` stores (D12). It is hidden with no selection when the total is
   zero or the results have a description (D13). A click dispatches a new `Const.events` event that
   `js/listeners/triage.js` handles. With a selection, a new `sortAssets` in `js/assets/asset-actions.js` calls the
   sort route, takes the cells off the grid, lowers the total, clears the selection, reports
   "Moved 12 assets out of Triage" and refreshes the counts, as `recycleAssets` does.
   *Why:* the original goal, D9 and D12. Reusing the recycle flow's grid and count handling keeps one way of removing
   cells.

6. **The whole set's path.** With no selection the listener requests the confirmation dialog into the general modal
   with the search params store's parameters. The dialog (`htmx/sort_triage_dialog`) is a `modal` fragment that says
   how many assets leave Triage and that nothing puts them back; its action is the success button, and initial focus
   is not on it. Its success event runs the same search again, reloads the nav, and reports the server's number.
   *Why:* D7 and D9. The dialog operation lifecycle already gives one submission, one success event and the snackbar
   for failures.

### C. Triaged folders and Locations on the server

7. **The flag.** `folder.is_triaged` and `location.is_triaged`, `BOOLEAN NOT NULL DEFAULT FALSE`, in both `all.sql`
   files as original column definitions; the row classes and the `Folder` and `Location` models gain `isTriaged`. No
   migration and no version bump: the database is recreated (`make db`).
   *Why:* D2. A one-way latch cannot be derived from the assets, since an empty folder made in Browse and an empty one
   made in Triage look the same.

8. **Created in Triage, and adoption.** `FolderService.add`, `LocationService.addLocation` and `addCategory` take
   whether the request came from Triage and set the flag from it. The add dialogs are requested with the current view
   and carry it as a hidden field, which the add routes read through `Api.Field`. In Browse, a name held by a live
   triaged folder among the same siblings, or by a triaged Location or Category of the same kind, adopts it (change 9)
   in place of the duplicate refusal, and the success detail says so, so the snackbar can say a Location kept its pin.
   A recycled folder restored by name is treated the same way. A rename refused because a triaged one holds the name
   says so.
   *Why:* D2 and D5. Without adoption a hidden row would refuse a name for a reason the user cannot see.

9. **Entering Browse: one function per service.** `FolderService.enterBrowse(folderIds)` clears the flag on the
   folders and on every folder above them; `LocationService.enterBrowse(locationIds)` on the Locations and their
   Categories. Both write only rows still flagged. They are called wherever a triaged one would otherwise come to hold
   something sorted:
   - sorting (changes 1 and 2): the folders and Locations of the assets sorted;
   - `moveAssetsToFolder`, when an asset it moves is sorted: the destination;
   - an import sorted on arrival (`completeImport`): the folder it lands in;
   - `LocationService.addAssets`, when an asset it adds is sorted: the Location;
   - `FolderService.move`, when the folder moved is not triaged: the destination;
   - `LocationService.moveToCategory`, when the Location is not triaged: the Category;
   - an add in Browse under a triaged parent or into a triaged Category, and adoption (change 8).

   *Why:* D6. One invariant, that a triaged folder or Location holds no sorted asset and nothing of Browse's, kept in
   one place per service. Everything else relies on it: counts, search by name and the lists need no rule of their
   own.

10. **Lists follow the switch.** `FolderService.getTree` and `LocationService.getAll` take whether triaged ones are
    listed; the tree and list routes take `triaged` and refuse a Guest's `triaged=true` as the People list does. Both
    JSON shapes gain `isTriaged`. The same parameter reaches every other list of folders or Locations:
    - the advanced search panel's Folder and Locations options, from the panel's `view` and `triaged`, as its People
      options already are;
    - the Add to location and Move location dialogs, from the view they are opened in;
    - the Import page's and the Watch folder form's destination folders, which pass nothing and so list none (D14).

    The map's Location pins are checked against the same rule: if a Location with no matching asset is pinned today,
    it follows the request's view too.
    *Why:* D3 and D14. One parameter with the meaning it already has on the People list, so no list invents its own
    rule.

### D. Triaged folders and Locations in the explorer

11. **The explorer sends the switch.** `folder-tree.js` and `location-list.js` add `triaged=true` to their fetches
    when the view is Triage or the switch is on, with the People tab's rule for never forwarding a null. Both lists
    reload when the switch flips. After a sort the tree and the Location list reload in full, since a flag may have
    cleared.
    *Why:* D3. The People tab is the pattern, including its reload on the switch.

12. **The marker.** The renderers set a `Const.attributes` attribute on a triaged row from `isTriaged`, and one rule
    each in `htmx/folders.css` and the Locations' stylesheet colors that row's icon with `--theme-accent`. The viewed
    scope's rule wins. The style guide gains a specimen of a triaged row and of `#triageRow` with the button.
    *Why:* D16, and the style guide records every convention it shows.

### E. Language and guides

13. **Glossary.** `CONTEXT.md` already holds Sort, Triaged folder and Triaged Location. The entries they touch are
    brought into line: Triage (the button, and that its explorer lists triaged folders and Locations), Browse (the
    switch lists triaged folders and Locations too), Organize (sorting is back among what it permits), Triage summary
    and Triage-only notice (the row they share with the button).
    *Why:* the glossary is the project's source for names, and three of its entries still describe sorting as
    something no control does.

14. **Guides, in the change that makes each true.** `altitude/AGENTS.md`: the Sequence membership table's sort row,
    the Triage summary section, Permissions on routes, the folder and Location sections, the schema's new columns.
    `altitude/views/AGENTS.md`: Triage summary, Results title (the row), The explorer in Triage, Folder tree,
    Locations, Controls follow Permissions, Style guide. `docs/curation-batch-detection.md`: the sort row of its
    membership table. `docs/test-coverage.md`: the new service tests.
    *Why:* the project rule that a change updates the guide that owns it in the same change. Listed here so no guide
    is missed, not as a separate piece of work.

## Tests

Server changes are test-first, on both engines, each test opening with its Scaladoc sections.

- `LibraryServiceTests`: a selection sorted (flag, Sequence, stats); a folderless asset lands in the root folder; a
  recycled, sorted or foreign ID is skipped; a whole search sorted, narrowed by a folder, a Person, a Location, Search
  text and a Triage subset; a description refused; an asset imported between the count and the sort is sorted too.
- `FolderServiceTests` and the Location service's suite: the flag set in Triage and not in Browse; adoption; each
  caller of `enterBrowse`, with the ancestors and the Category; the tree and the list with and without triaged ones.
- `TriageControllerTests`: the button rendered for Organize alone, in the whole-of-Triage row and the narrowed one,
  and absent with the Triage empty state; the dialog's count; the submit's success detail. The button's visibility by
  selection, total and description is the browser's and is checked by hand.
- `RouteTableTests`: the three new routes. `RepositoryIsolationTests`: another Library's assets are never sorted and
  its folders never enter Browse.
- Browser check, by hand: the sticky row under a wrapping toolbar and a results title, group headers under it, the
  label switching with the selection, the marker in both views, the lists following the switch.

## Out of scope

- A way back into Triage, and an Undo of a sort.
- Sorting from Browse or from Asset detail.
- A marker or a flag for People.
- Cleaning up triaged folders and Locations that were never used.
