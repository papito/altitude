# The explorer

The panel beside the results that lists folders, albums, Locations, people and Custom fields. Paths such as
`js/common/folder-tree.js` are under `altitude/static/`, and templates such as `htmx/people` under `altitude/views/`.
What the server stores and decides is in [organizing.md](../organizing.md),
[external-folders.md](../external-folders.md) and [faces.md](../faces.md), and the rows' menus and dialogs are in
[dialogs.md](dialogs.md).

## Do

- **Send `context.triagedVals()` with every request for a list of folders, Locations or people**, a reload and a count
  refresh alike. Never send the store's `triaged`: it is `null` for a Guest and outside Browse, and `triaged=null`
  is a 400. A refresh that asks otherwise than the reload did writes counts of another scope into the rows.
- **Take the viewed row from the results on show, never from the search parameters.** A superseded or failed search
  would move the highlight (**Markers on a row**).
- **Keep the text of a row's name element the name alone.** Dialogs and snackbars read it. A marker is an attribute that
  the stylesheet turns into generated text, or an element beside the name.
- **Say in words what a marker shows.** The row ends with `.visually-hidden` text, and generated text has an empty
  alternative (`" (triage)" / ""`), or it would be heard twice.
- **Give each control of a row an ID that survives a rebuild and that nothing else on the page has.** Focus is put back
  by ID, and a dialog is anchored to its trigger and returns focus to it by ID. A second list of the same folders or
  people has IDs of its own, as the Move to folder dialog and the rename pencils of the two People panes do.
- **Read expansion and focus just before the rows are replaced, not before the fetch.** A dialog returns focus to a row
  while the fetch that its operation caused is out. Go through `keepFocusWithin`, with the hosts of the add controls
  where an empty list has its own in another place.
- **After building rows, call `htmx.process` and `bindSearchTriggers` on their container.** Nothing else binds their
  triggers, as the rows come after the tab was hydrated.
- **Change a branch's expansion through `Folder` alone** (`js/models/folder.js`), and handle a `null` from
  `Folder.find`: a rebuild can remove the node in the middle of an interaction.
- **Let a read that nobody asked for disturb nobody** (**External folders in the explorer**).
- **Put nothing into `#explorerHeader` that cannot wrap**, unless it has to be in full view: the header's min-content is
  the least width of the explorer.
- **Keep `js/common/external-follower.js` free of the DOM**, but for whether the page is hidden: it is tested under
  Node. `folder-tree.js`, `external-row.js` and `Folder` are tested there too, over the elements of
  `scripts/test-js/stand-ins.mjs`, which has to gain any other DOM method they come to use.

## How the lists load

Four tabs are shells whose rows the page builds from one JSON list that holds every row (`folder-tree.js`,
`album-list.js`, `location-list.js` and `field-list.js` in `js/common/`), so opening a branch or a menu sends no request.
The People tab's lists are the server's markup (`htmx/people_list`).

What a row counts differs:

- A folder: its assets and those below it, triaged ones only where they are in scope: in Triage, and in Browse with "Show
  triaged items" on.
- An album or a Location: all its members.
- A Person: what opening the Person finds (**People**, `docs/faces.md`).
- A value of a field: what the search on show would find with it (**Counts of Field values**, `docs/search.md`).

A **reload** builds the rows again, after an operation on the rows themselves. A **count refresh** follows every asset
mutation (`afterChange`, **Nav refresh** in `docs/ui/pages.md`) and patches the numbers in place, so expansion, focus and
an open menu stay. An answer that a later read has overtaken is dropped.

- `reloadFolderTree` and `refreshFolderCounts` settle, once superseded, with the read that took their place, so whoever
  awaits one can act on a row of the latest tree. `reloadAlbumList` and `reloadLocationList` do not: a superseded one
  ends while the older rows can still be on show.
- A count refresh builds the rows again where the answer differs in more than `numOfAssets` (`shapeOf`,
  `js/common/asset-count.js`), so no mutation of assets reloads a list for a row that it changed. A new field of a list's
  JSON joins the comparison: one that changes as often as a count has to be left out of it and patched, or every refresh
  builds the rows again.
- A new cell of a row joins `grid-template-columns` of its `.controls` (`css/htmx/folders.css`, `albums.css`,
  `locations.css`), which name the cells in order. Hidden text is out of the flow and needs no column.

What a delete leaves of the search differs by kind. Deleting a folder leaves the results on show, without the highlight.
Deleting the album that is searched starts over from the whole Library. Deleting a Location takes its ID out of the search
and runs it again with the other filters (`replaceId`). The Undo of any of these brings the row back, and leaves the search as
the delete left it.

## Folder tree expansion and viewed scope

A **branch** is a folder other than the root that has child folders, and only branches have expansion. It has nothing to
do with the viewed scope.

- **The reset invariant**: a closed branch has no open one below it, so opened again it shows one level. A rebuild opens
  a branch again only under an open parent: a folder moved under a closed one is closed there.
- **A rebuild remembers what was open and cannot be now** (`_heldExpandedIds`): a folder that is a leaf by now, gone, or
  under a closed one, and a Category likewise. It is open again once it can be, as when an Undo brings it back. A branch
  that the user closed, or has seen closed, stays closed.
- What hides rows first closes an open menu among them, and moves focus from them to the control that hid them, as
  `Folder.collapse()` and a Category's collapse do.

### Markers on a row

Several can stand on one row. The stylesheets say which color wins.

| Marker | Set by | Shown as |
|---|---|---|
| Viewed | `syncViewedScope` (`js/fragments/search-results.js`), as results land | A green icon: of a folder and of all below it, since its results cover them; of an album or a Location its own alone |
| Triaged | `markTriagedRow` (`js/common/triaged-row.js`) | Triage's accent on the row's own icon, and in Browse " (triage)" after the name |
| External | `markExternalRow` (`js/common/external-row.js`) | The eye, slashed while the directory is unavailable, and after the top folder's name what the External folder is doing |

The viewed scope is what the server resolved, which the results fragment carries (`data-results-folder-id`, `-album-id`,
`-location-id`). Triage and the Trash have none, the root folder is never marked, and a search of several folders or
Locations marks none. Each rebuild applies the latest scope again, so a row that was left out has its highlight again
once listed.

## Folder asset counts

A folder's count is on its row's node (`data-num-of-assets`), the root folder's too, whose row shows no number. Read it
there and never parse the text.

- A folder is **empty** (`Folder.isEmpty()`) when the tree as last read counted nothing in it or below. It can still
  hold assets, in the Trash or triaged ones that were not asked for. So a menu disables by it (**Controls follow
  Permissions**, `docs/ui/pages.md`), and the server decides for itself.
- Every tree read also feeds the results: the cells' paths and eyes (**Folder path row**, `docs/ui/results.md`) and the
  search again of results that found nothing (**Results that find nothing**, `docs/ui/results.md`). So the folders' count
  refresh is sent whichever tab is on show, unlike the other lists'.
- The page refreshes counts after its own changes alone, so assets that a Watch folder, another tab or another account
  brings leave them behind until the next refresh. One case is repaired at once, or Search here and Export would stay
  disabled over the assets on screen: results that find something in a folder counted empty ask for the counts
  (`recountIfEmpty`).

## External folders in the explorer

The app never changes the directory of an External folder, so its rows are neither dragged nor dropped on, and their
menus have Search here and Export alone, but for an Admin's actions on the top folder.

**The tree follows the scans.** The Import status feed does not report External folder scans. Once the folder tree has
loaded, `external-follower.js` polls it, on the other explorer tabs too, so that the grid's paths and availability badges
stay current. Keep `EXPECTED_FOR_MS` long enough to cover the follow-up scans that `ExternalFolderService.LookAgain`
schedules. New assets appear on the next search. Only empty results may be searched again after a tree read.

Keep the polling subordinate to interactive work:

- Pass `isUnasked`. Defer the read behind an interactive tree request and while the page is hidden, and defer rebuilding
  rows while a menu is open or a drag is on. Keep the explorer's scroll through a rebuild.
- Retry ordinary failures silently, and stop on a 401, so that a background read leaves the user on the page
  ([Requests and a refused session](wiring.md#requests-and-a-refused-session)).

**What follows an action** is one event, `EXTERNAL_FOLDERS_CHANGED_EVENT` (`js/listeners/external-folders.js`). A new
action announces it with `message`, with `assetsLeft` where assets left the Library, with `assetsCame` where a Restore
brought assets back, with `kept` where the message is a warning, and with `pending` where it shows as information. The
listener first takes a folder that is gone out of the search, which would fail with it.

An Admin decides by the dialogs what leaves the Library for good, so they say only what is known:

- Where the code cannot tell why a scan asks (`HoldReason.Unknown`), the dialog gives no reason. Of files that are gone
  off a hold it says only that the next scans decide, and for how long an asset they remove can come back: some may be
  no asset's, and many at once go on hold.
- A confirmation that removes assets says until when they can come back, if anything can bring them back. One that
  keeps the assets says what people made of them that stays and what is lost.

### The External folder history

Only an Admin can open the History dialog: from an External folder's menu or dialog, scoped to its ID, which takes in
the entries before a rename or path edit; or from the root folder's menu, over the whole Library, even with no External
folder left. Return focus to the opener's menu trigger, which survives the replacement of the dialog, or to the root
menu's where a deleted folder was purged while the dialog was open. See [External recovery](../external-recovery.md).

- **Restore failed filter changes from the displayed list.** On failure, put the controls back from the visible
  `data-app-history-state`, the Dates with `date-range-put`, which starts no other read. Keep the last selected Changes
  chip disabled: a read needs at least one kind.
- **Use the HTTP client (`js/http/client.js`) for reads inside a dialog.** An htmx success inside it is treated as a
  submission and closes it. Abort an overtaken filter read. A filter change replaces the list, resets its scroll and
  announces how many entries are shown. Pagination and file expansion append, so that open entries stay open.
- **Carry the displayed filter into confirmations.** Restore and Purge now replace History and send back its
  `HistoryState`. The response returns History from the latest entry through the affected one, under the same filter, or
  its first page if the entry has been pruned. Focus the affected entry, and tie an inline refusal to it with
  `aria-describedby`, so that it can be heard and found in a long list.
- **Recover a deleted folder from its deletion entry**, while its Recovery window runs. If another session already purged
  the folder, return to History, because there is no action left to confirm.

## Albums tab

An add by a drop and one by the Add to album dialog are followed up by one function, `assetsAddedToAlbum`
(`js/assets/asset-actions.js`): the message, the Selection and the counts. The dialog serves picked assets and a whole
search alike (**Batch op confirmation**, `docs/ui/batch-ops.md`), so its event of the same name says what was added, as
every op's event does (**What the success detail carries**, `docs/ui/batch-ops.md`). It names the album, whose row may not be
on show.

## Locations tab

The Locations tab works as the **Albums tab** does, with one level of nesting and the triaged rows of the folder tree.
A Category holds no assets, so it has no count, takes no drop, searches nothing and is never green.

The Add to location dialog announces `assetsAddedToLocation` with the same detail as the album's. After picked assets
only their cells' TODO and Location rows are read again, and after a whole search or listed matches those of every
loaded cell (**TODO row**, **Location row**, `docs/ui/results.md`).

## Fields tab

In the Fields tab every account can search by values, and holders of Edit metadata can also give them to assets. Holders
see every Custom field, and other accounts only the fields that have values to search by. A page has the tab if it would
list anything as the page loads, but never in the Trash. So decide by the Permission, not by the tab, what can be dragged.

- **A click on a value adds it to the search on show or takes it out** (`toggleFieldValue`,
  `js/stores/search-params.js`). So a value is a toggle and not a search trigger, and the results on show decide whether
  it is pressed. An added value replaces the others picked in its field: only a link picks several values of one
  field.
- **The counts can take seconds in a large Library, or not come** (**Counts of Field values**, `docs/search.md`), and
  the rows work without them. Only a 0 dims a value and stops its click, never a missing number, and a dimmed value still
  takes a drop. Send one request at a time, since the server finishes a count even if the page no longer waits for it.
- **The counts follow what the search on show matches.** They are read as results land and after `afterChange`. Anything
  else that can change the matches, such as a new name under a text search, needs a row in `js/listeners/fields.js`.
- **What takes a drop** is a value's row, or the row of a field whose values are typed, for which the Edit fields dialog
  opens. A field that uses Presets and has none takes nothing.
- **A drop either way round is one event**, `fieldValueDropped`: assets on a value, or a value on an asset, which goes to
  the whole Selection if the asset is in it. So both have the same message, Undo and count refresh
  (`giveFieldValue`, `js/assets/asset-actions.js`).
- This browser remembers the fields that the user closed, by Library (`Const.localStore.closedFields`). One that a drag
  opened is closed again the next time.

## Drags in the explorer

A drag is bound only where the account may do what its drop does (`js/dragdrop/index.js`).

- **A thumbnail held over a tab or a closed field opens it** (`js/dragdrop/hold-over.js`), for the tabs that take a drop
  from this account. A drag of a folder or a Person opens no tab, as it would lose the row that it started from.
- `interact.js` announces the drag only to the rows there at its start, so the script marks the new ones itself
  (`drop-active`). That mark keeps the background reads of the tree from replacing them.
- What leaves the explorer in a drag needs a `z-index` over the results (`.lifted`, `css/htmx/custom_fields_tab.css`).

## Location pin editor

A Location's pin is placed on a map and never typed (`js/fragments/location-editor.js`). The form's hidden `latitude`
and `longitude` are all that the server sees, and a refused form comes back with them, so the editor opens on the
submitted pin. A map in a dialog, this one or another, needs:

- `tabindex="-1"` on its container, or Alpine's focus trap fights Leaflet's own keyboard handling.
- A new measurement (`invalidateSize`) once the dialog is displayed. Leaflet measures the container as the map is
  created, while the modal host is still hidden, and gets zero.
- A check that its fragment is still in the page once Leaflet has loaded: a refusal or a close can have removed it.
- The previous map removed first, as a refused form brings a new editor.

## People tab

The browser owns the tab's state (`js/alpine/components/people-tab.js`), and the server only renders a pane's list for
the People buckets it asks for.

- A Person can be in both panes. So a cell has no ID and is found by `data-person-id`, and a change that patches cells
  patches every one. A change that can move a Person between buckets announces `peopleChanged` instead, and the panes
  load again (**Event Flow**, `docs/ui/wiring.md`).
- The rename pencil's ID carries the pane. The list's request, the dialog and its form hand on `pane` for that, also
  where a refusal or the merge dialog takes the form's place. The same dialog opened from a Person's results title has no
  pane, and the focus returns to its opener.
- A component listens for the app's events on `document.body`, where they are dispatched, from `init()` to `destroy()`:
  a listener on its own root never hears them. It looks its elements up from `this.$root`, since in a `@click` handler
  `$el` is the button.
- A list scrolls inside its pane only while each box from `#explorerViews` down to `.list` has a definite height and a
  minimum reset to 0 (`css/pages/index.css`, `css/htmx/people.css`). Break one, and the tab scrolls as a whole or
  Split.js cannot size the panes.

## Explorer dock

**A view with no tab has no explorer.** Each tab but Fields is of a Feature (**Features**, `docs/runtime.md`), and Triage
has no Albums tab. Where none is left, `index.scala.html` renders neither the explorer nor its divider. So a script of
the main page must do without `#explorer` and everything in it.

The **Dock side** (the glossary's) and the explorer's share of the axis are `data-dock-side` and `--explorer-share` on
`<html>`, which `js/common/explorer-dock.js` owns. Its mechanics are `createDock` (`js/common/dock.js`), whose header
documents every option and which also makes the Detail panel's dock and the Edit panel's (**The dock**,
`docs/ui/detail.md`).

- `js/explorer-dock-boot.js` writes the remembered side and share before the first paint. A blocking script cannot
  import, so it repeats the sides and the default shares: change both.
- Across the width the explorer is never narrower than its header in full. That holds because the panel below the header
  has `contain: inline-size`, so no folder name or grid of people widens it.
- A side change, by a pick or by a rotation, is `Const.events.dockSideChanged` on the body, for what lays itself out by
  the side, as Split view does. A resize by the divider is no event: whatever depends on the explorer's size observes it
  with a `ResizeObserver`, as the context menus do to close.

## The explorer in Triage

In Triage the explorer still manages what it lists, while a search finds triaged assets alone. The lists are built as in
Browse, and differ in this:

- The root folder searches nothing, as every triaged asset is there (`routeOf`, `js/search-results/search-triggers.js`).
- Only the Fields tab shows counts. `css/pages/index.css` hides the cells, and the code that patches them
  runs all the same, since the menus go by the number.
- What is added is a Triaged folder, Location or Category, also the folder that a move makes. The page sends its view
  with these dialogs in every view (`context.viewVals()`), and the server decides (**Explorer action dialogs**,
  `docs/ui/dialogs.md`).
- The Triaged folders and Locations are always listed, and the People tab lists everyone, whatever "Show triaged items"
  says: `context.triagedVals()` answers `triaged=true`.
