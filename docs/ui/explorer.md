# The explorer

The panel beside the results that lists folders, albums, Locations, people and Custom fields: how its lists load and stay current, what
marks a row, the Location pin editor, and how the panel docks. Read it before changing any of them. Paths such as
`js/common/folder-tree.js` are under `altitude/static/`, and templates such as `htmx/people` under `altitude/views/`.
What the server stores and decides is in [organizing.md](../organizing.md),
[external-folders.md](../external-folders.md) and [faces.md](../faces.md), and the rows' menus and dialogs are in
[dialogs.md](dialogs.md).

## Do

- **Send `context.triagedVals()` with every request for a list of folders, Locations, people or fields**, a reload and a count
  refresh alike. Never send the store's `triaged`: it is `null` for a Guest and outside Browse, and `triaged=null` is a
  400. A refresh that asks otherwise than the reload did writes counts of another scope into the rows.
- **Take the viewed row from the results on show, never from the search parameters.** A superseded or failed search
  would move the highlight (**Markers on a row**).
- **Keep the text of a row's name element the name alone.** Dialogs and snackbars read it. A marker is an attribute that
  the stylesheet turns into generated text, or an element beside the name.
- **Say in words what a marker shows.** A color or a glyph tells a screen reader nothing, so the row ends with
  `.visually-hidden` text, and generated text has an empty alternative (`" (triage)" / ""`), or it would be heard twice.
- **Give each control of a row an ID that survives a rebuild and that nothing else on the page has.** Focus is put back
  by ID, and a dialog is anchored to its trigger and returns focus to it by ID. A second list of the same folders or
  people has IDs of its own, as the Move to folder dialog and the rename pencils of the two People panes do.
- **Read expansion and focus just before the rows are replaced, not before the fetch.** A dialog returns focus to a row
  while the fetch that its operation caused is out. An empty album or Location list has its add control in another
  place: a focus in the list or on an add control goes to the one on show where its own is gone (`keepFocusWithin`).
- **After building rows, call `htmx.process` and `bindSearchTriggers` on their container, and never `Alpine.initTree`.**
  The rows come after the tab was hydrated, so nothing else binds their triggers. Alpine's mutation observer has them
  already, and a second init duplicates every listener.
- **Change a branch's expansion through `Folder` alone** (`js/models/folder.js`), and handle a `null` from
  `Folder.find`: a rebuild can remove the node in the middle of an interaction.
- **Let a read that nobody asked for disturb nobody** (**External folders in the explorer**).
- **Put nothing into `#explorerHeader` that cannot wrap**, unless it has to be in full view: the header's min-content is
  the least width of the explorer.
- **Keep `js/common/external-follower.js` free of the DOM**, but for whether the page is hidden: it is tested under
  Node. `folder-tree.js`, `external-row.js` and `Folder` are tested there too (`folder-menu.test.mjs`), over the
  elements of `scripts/test-js/stand-ins.mjs`, which has to gain any other DOM method they come to use.

## How the lists load

Four tabs are shells whose rows the page builds from one JSON list that holds every row, so opening a branch or a menu
sends no request. The People tab's lists are the server's markup.

| | Folders | Albums | Locations | Fields | People |
|---|---|---|---|---|---|
| Built by | `js/common/folder-tree.js` | `js/common/album-list.js` | `js/common/location-list.js` | `js/common/field-list.js` | `htmx/people_list`, loaded by `peopleTab` |
| Triaged rows | Where triaged assets are in scope | There are none | As the folders | There are none | Everyone in Triage, else whoever has something to find |
| A row counts | Its assets and those below it, triaged ones only where they are in scope | All its members | All its members | The assets with the value, triaged ones only where they are in scope | What opening the Person finds (**People**, `docs/faces.md`) |

Triaged assets are in scope in Triage, and in Browse with "Show triaged items" on.

A list is read in two ways. A **reload** builds the rows again, after an operation on the rows themselves. A **count
refresh** follows every asset mutation (`afterChange`, **Nav refresh** in `docs/ui/pages.md`) and patches the numbers
in place, so expansion, focus and an open menu stay. An answer that a later read has overtaken is dropped.

- `reloadFolderTree` and `refreshFolderCounts` settle, once superseded, with the read that took their place, so whoever
  awaits one can act on a row of the latest tree. `reloadAlbumList` and `reloadLocationList` do not: a superseded one
  ends while the older rows can still be on show.
- A count refresh builds the rows again where the answer differs in more than `numOfAssets` (`shapeOf`,
  `js/common/asset-count.js`), as when a sort takes a Triaged folder into Browse, or an Undo brings a deleted folder
  back. So no mutation of assets reloads a list for that. A new field of a list's JSON joins the comparison: one that
  changes as often as a count has to be left out of it and patched, or every refresh builds the rows again.
- A new cell of a row joins `grid-template-columns` of its `.controls` (`css/htmx/folders.css`, `albums.css`,
  `locations.css`), which name the cells in order. Hidden text is out of the flow and needs no column.
- The folder tree, the Location list and the Fields tab follow "Show triaged items" through `context.onTriagedValsChange`, and only the
  one on show fetches. The answer also changes when a search brings a triage filter of its own, and when a later search
  drops that one (**Search parameters**, `docs/ui/search-panel.md`).

What a delete leaves of the search differs by kind. A folder's leaves the results on show, without the highlight. An
album's, where the search is of it, starts over from the whole Library. A Location's takes its ID out of the search and
runs it again with the other filters (`replaceId`). The Undo of any of these brings the row back, and leaves the search as
the delete left it.

### Markers on a row

Several can stand on one row. The stylesheets say which color wins.

| Marker | Set by | Where | Shown as |
|---|---|---|---|
| Viewed | `syncViewedScope` (`js/fragments/search-results.js`), as results land | `data-viewed-scope` on the row's node | A green icon: of a folder and of all below it, since its results cover them; of an album or a Location its own alone |
| Triaged | `markTriagedRow` (`js/common/triaged-row.js`) | `data-is-triaged` on the node | Triage's accent on the row's own icon, and in Browse " (triage)" after the name |
| External | `markExternalRow` (`js/common/external-row.js`) | `.external-icon` on the glyph, `data-external-state` on the top folder's name | The eye, slashed while the directory is unavailable, and after the name what the External folder is doing |

The viewed scope is what the server resolved, which the results fragment carries (`data-results-folder-id`, `-album-id`,
`-location-id`). Triage and the Trash have none, the root folder is never marked, and a search of several folders or
Locations marks none. Each rebuild applies the latest scope again. So a row that the list leaves out, deleted or a
Triaged one with the switch off, loses its highlight and has it again once listed, while its results stay.

## Folder tree expansion and viewed scope

A **branch** is a folder other than the root that has child folders. Only branches have expansion (`data-expanded`): the
root is always open, and a leaf has nothing to open even when it holds assets. A page load starts with all closed.

- **The reset invariant**: a closed branch has no open one below it, so opened again it shows one level. `collapse()`
  closes every descendant, and a rebuild opens a branch again only under an open parent: a folder moved under a closed
  one is closed there.
- **A rebuild remembers what was open and cannot be now** (`_heldExpandedIds`): a folder that is a leaf by now, gone, or
  under a closed one, and a Category likewise. It is open again once it can be, as when an Undo brings it back. A branch
  that the user closed, or has seen closed, stays closed.
- What hides rows first closes an open menu among them, and moves focus from them to the control that hid them, as
  `Folder.collapse()` and a Category's collapse do.

The viewed scope has nothing to do with expansion (**Markers on a row**).

## Folder asset counts

A folder's number is what a click on it finds in Browse with "Show triaged items" where it is: its own assets and those
of every folder below it, none from the Trash (`FolderService.getTree`). It is on the row's node too
(`data-num-of-assets`), so nothing parses the text. The root folder's node has it as well, though its row shows
no number.

- A folder is **empty** (`Folder.isEmpty()`) when the tree as last read counted nothing in it or below. It can still
  hold assets, in the Trash or triaged ones that were not asked for. So a menu disables by it (**Controls follow
  Permissions**, `docs/ui/pages.md`), and the server decides for itself.
- Every tree read also feeds the results: the cells' paths and eyes (**Folder path row**, `docs/ui/results.md`) and the
  search again of results that found nothing (**Results title**, `docs/ui/results.md`). So the folders' count refresh is
  sent whichever tab is on show, unlike the albums' and the Locations'.
- The page refreshes counts after its own changes alone, so assets that a Watch folder, another tab or another account
  brings leave them behind until the next refresh. One case is repaired at once, or Search here and Export would stay
  disabled over the assets on screen: results that find something in a folder counted empty ask for the counts
  (`recountIfEmpty`).

## External folders in the explorer

An External folder is a row at the top level with its directory's folders below it, which the app never changes
(**External folders**, `docs/external-folders.md`). So its rows are neither dragged nor dropped on, and their menus have
Search here and Export alone, but for an Admin's actions on the top folder.

**The tree follows the scans.** The Import status feed does not report External folder scans. Once the
folder tree has loaded, `external-follower.js` polls for scan status even on other explorer tabs, so
grid paths and availability badges can update. Keep `EXPECTED_FOR_MS` long enough to cover the follow-up scans
scheduled by `ExternalFolderService.LookAgain`. New assets appear on the next search. Only empty results
may trigger an automatic search after a tree read.

Keep polling subordinate to interactive work. Use `isUnasked`, defer the read behind an interactive tree
request or while the page is hidden, and defer rebuilding rows while a menu or drag is active. Preserve the
explorer's scroll when rebuilding. Retry ordinary failures silently and stop on 401 so a background read
leaves the user on the page. [Requests and a refused session](wiring.md#requests-and-a-refused-session).

**What follows an action** is one event, `EXTERNAL_FOLDERS_CHANGED_EVENT` (`js/listeners/external-folders.js`). A new
action announces it with `message`, with `assetsLeft` where assets left the Library, with `assetsCame` where a Restore
brought assets back, with `kept` where the message is a warning, and with `pending` where it shows as information. The
listener reads the tree at once, and where assets left or came back it runs the search again. New results clear the
Selection, so where assets only came back and some are selected, the results stay as they are and the counts alone are
read. A folder that went too is first taken out of the search, which would fail with it.

An Admin decides by the dialogs what leaves the Library for good, so they say only what is known:

- Where the code cannot tell why a scan asks (`HoldReason.Unknown`), the dialog gives no reason. Of files that are gone
  off a hold it says only that the next scans decide, and for how long an asset they remove can come back: some may be
  no asset's, and many at once go on hold.
- A confirmation that removes assets says until when they can come back, if anything can bring them back. One that
  keeps the assets says what people made of them that stays and what is lost. The words are in
  `docs/ui/user-facing-messages.md` too, and change there with them.
- A number with what it counts is `Util.counted` ("1 asset", "1,234 assets"), here as in the routes' messages.

### The External folder history

Only an Admin can open the History dialog. The folder's menu and dialog open History scoped to that
External folder's ID, including entries before a rename or path edit. The root folder's **External folder
history** opens the whole Library even when there are no External folders left. Return focus to the opener's
menu trigger, which survives replacement of the dialog. Fall back to the root menu when a deleted folder
was purged while the dialog was open. [External recovery](../external-recovery.md).

- **Restore failed filter changes from the displayed list.** Keep the scope, Changes chips and Dates above the scrolling entries. Render the
  chips from `ExternalHistoryGroup` and disable the last selected chip because a read needs at least one
  kind. The date range applies on `date-range-set`. On failure, restore the controls from the visible
  `data-app-history-state` with `date-range-put` for Dates, which restores without starting another read.
- **Use the HTTP client (`js/http/client.js`) for reads inside a dialog.** An htmx success inside the dialog is treated as a submission.
  Abort an overtaken filter read. A successful filter change replaces the list, resets its scroll and
  announces how many entries are shown. Pagination and file expansion append content so open entries stay open.
- **Carry the displayed filter into confirmations.** Restore and Purge now replace History and send back its
  `HistoryState`. The response returns History from the latest entry through the affected entry, subject to
  the same filter. Return to the first page if the entry has been pruned. Focus the affected entry and
  associate an inline refusal with `aria-describedby` so it can be heard and found in a long list.
- **Recover a deleted folder from its deletion entry.** The actions are offered while its Recovery window
  runs. If another session already purged the folder, return to History because there is no action left to
  confirm. Use `assetsCame` on Restore to tell the page that assets have returned.

## Albums tab

Albums only point at assets (**Albums**, `docs/organizing.md`), so a drop on one adds memberships, the grid stays as it
is and the counts are patched.

An add by a drop and one by the Add to album dialog are followed up by one function, `assetsAddedToAlbum`
(`js/assets/asset-actions.js`): the message, the Selection and the counts. The dialog serves picked assets and a whole
search alike (**Batch op confirmation**, `docs/ui/batch-ops.md`), so its event of the same name says what was added by
`assetIds` or by `search` (`dialogSubject`), never both. It names the album, whose row may not be on show.

## Locations tab

The Locations tab works as the **Albums tab** does, with one level of nesting and the triaged rows of the folder tree
(**Locations**, `docs/organizing.md`).

A Category holds no assets, so it has no count, takes no drop, searches nothing and is never green.

The Add to location dialog announces `assetsAddedToLocation` with the same detail as the album's. After picked assets
only their cells' TODO and Location rows are read again, and after a whole search, which names none, those of every
loaded cell (**TODO row**, **Location row**, `docs/ui/results.md`).

## Fields tab

The Fields tab only gives values, so it is there for holders of Edit metadata, and not in the Trash. A page has it if the
Library has a Custom field as the page loads (`index.scala.html`).

- **What takes a drop** is a value's row, or the row of a field whose values are typed, for which the Edit fields dialog
  opens. A field that uses Presets and has none takes nothing.
- **A drop either way round is one event**, `fieldValueDropped`: assets on a value, or a value on an asset, which goes to
  the whole Selection if the asset is in it. So both have the same message, Undo and count refresh
  (`giveFieldValue`, `js/assets/asset-actions.js`).
- Fields are open at first, and this browser remembers the closed ones by Library (`Const.localStore.closedFields`). A
  field that a drag opened is closed again the next time.
- A click on a value does nothing.
- A save in Asset detail refreshes the counts too (**The Fields section**, `docs/ui/detail.md`).

## Drags in the explorer

A drag is bound only where the account may do what its drop does (`js/dragdrop/index.js`).

- **A thumbnail held over a tab or a closed field opens it** (`js/dragdrop/hold-over.js`), for the tabs that take a drop
  from this account: Folders, Albums, Locations and Fields. A drag of a folder or a Person opens no tab, as it would lose
  the row that it started from.
- `interact.js` looks the dropzones up on every move, so rows that come during a drag take the drop. But it
  announces the drag only to the rows there at its start, so the script marks the new ones itself (`drop-active`). That
  mark keeps the background reads of the tree from replacing them.
- A thumbnail's drag scrolls the explorer near its upper and lower edges.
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
the People buckets it asks for. The **Main pane**, **Split view** and the **Duplicate pane** are the glossary's.

- A Person can be in both panes. So a cell has no ID and is found by `data-person-id`, and a change that patches cells
  patches every one. A change that can move a Person between buckets announces `peopleChanged` instead, and the panes
  load again (**Event Flow**, `docs/ui/wiring.md`).
- The rename pencil is an anchor and so needs an ID, which carries the pane. The list's request, the dialog and its form
  hand on `pane` for that, also where a refusal or the merge dialog takes the form's place. The same dialog opened from
  a Person's results title has no pane, and the focus returns to its opener.
- A component listens for the app's events on `document.body`, where they are dispatched, from `init()` to `destroy()`:
  a listener on its own root never hears them. It looks its elements up from `this.$root`, since in a `@click` handler
  `$el` is the button.
- A list scrolls inside its pane only while each box from `#explorerViews` down to `.list` has a definite height and a
  minimum reset to 0 (`css/pages/index.css`, `css/htmx/people.css`). Break one, and the tab scrolls as a whole or
  Split.js cannot size the panes.

## Explorer dock

**A view with no tab has no explorer.** Each tab but Fields is of a Feature (**Features**, `docs/runtime.md`), and Triage
has no Albums tab. Where none is left, `index.scala.html` renders neither the explorer nor its divider, and the results fill
the page as in the Trash. So a script of the main page must do without `#explorer` and everything in it.

The main page is a grid of the explorer, the divider and the results, shaped by the **Dock side** (the glossary's):
`data-dock-side` on `<html>`, with the explorer's share of the axis as `--explorer-share`. `js/common/explorer-dock.js`
owns both. Its mechanics are `createDock` (`js/common/dock.js`), whose header documents every option and which also
makes the Detail panel's dock and the Edit panel's (**Detail panel**, **Edit panel**, `docs/ui/detail.md`).

- `js/explorer-dock-boot.js` writes the remembered side and share before the first paint, so the explorer never moves
  under the user. A blocking script cannot import, so it repeats the sides and the default shares: change both.
- Across the width the explorer is never narrower than its header in full. That holds because the panel below the header
  has `contain: inline-size`, so no folder name or grid of people widens it. The other minimums are tokens registered
  with `@property`, which the script reads in px.
- A side change, by a pick or by a rotation, is `Const.events.dockSideChanged` on the body, for what lays itself out by
  the side, as Split view does. A resize by the divider is no event: whatever depends on the explorer's size observes it
  with a `ResizeObserver`, as the context menus do to close.

## The explorer in Triage

In Triage the explorer still manages what it lists, while a search finds triaged assets alone (the glossary's
**Triage**). The lists are built as in Browse, and differ in this:

- There is no Albums tab: the server leaves it out.
- A folder, a Person or a Location searches Triage scoped to it, and one with no triaged asset shows the empty state.
  The root folder does nothing, as every triaged asset is there (`routeOf`, `js/search-results/search-triggers.js`).
  Menus, add buttons, rename pencils and drags act as in Browse.
- No count is shown. `css/pages/index.css` hides the cells, and the code that patches them runs all the same, since the
  menus go by the number.
- What is added is a Triaged folder, Location or Category, also the folder that a move makes. The page sends its view
  with these dialogs in every view (`context.viewVals()`), and the server decides (**Explorer action dialogs**,
  `docs/ui/dialogs.md`).
- The Triaged folders and Locations are always listed, and the People tab lists everyone, whatever "Show triaged items"
  says: `context.triagedVals()` answers `triaged=true`.

The Triage summary is not the explorer's: it is under the results toolbar (**Triage summary**, `docs/ui/results.md`).
