# The explorer

The panel beside the results that lists folders, albums, Locations and people: how its lists load and stay current, what
marks a row, the Location pin editor, and how the panel docks. Read it before changing any of them. Paths such as
`js/common/folder-tree.js` are under `altitude/static/`, and templates such as `htmx/people` under `altitude/views/`.
What the server stores and decides is in [organizing.md](../organizing.md),
[external-folders.md](../external-folders.md) and [faces.md](../faces.md), and the rows' menus and dialogs are in
[dialogs.md](dialogs.md).

## Do

- **Send `context.triagedVals()` with every request for a list of folders, Locations or people**, a reload and a count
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
  while the fetch that its operation caused is out.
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

Three tabs are shells whose rows the page builds from one JSON list that holds every row, so opening a branch or a menu
sends no request. The People tab's lists are the server's markup.

| | Folders | Albums | Locations | People |
|---|---|---|---|---|
| Built by | `js/common/folder-tree.js` | `js/common/album-list.js` | `js/common/location-list.js` | `htmx/people_list`, loaded by `peopleTab` |
| Triaged rows | Where triaged assets are in scope | There are none | As the folders | Everyone in Triage, else whoever has something to find |
| A row counts | Its assets and those below it, triaged ones only where they are in scope | All its members | All its members | What opening the Person finds (**People**, `docs/faces.md`) |

Triaged assets are in scope in Triage, and in Browse with "Show triaged items" on.

A list is read in two ways. A **reload** builds the rows again, after an operation on the rows themselves. A **count
refresh** follows every asset mutation (`refreshCounts`, **Nav refresh** in `docs/ui/pages.md`) and patches the numbers
in place, so expansion, focus and an open menu stay. An answer that a later read has overtaken is dropped.

- `reloadFolderTree` and `refreshFolderCounts` settle, once superseded, with the read that took their place, so whoever
  awaits one can act on a row of the latest tree. `reloadAlbumList` and `reloadLocationList` do not: a superseded one
  ends while the older rows can still be on show.
- A count refresh builds the folder tree or the Location list again where the answer differs in more than `numOfAssets`
  (`shapeOf`, `js/common/asset-count.js`), as when a sort takes a Triaged folder into Browse. So no mutation reloads
  them for that. A new field of either JSON joins the comparison: one that changes as often as a count has to be left
  out of it and patched, or every refresh builds the rows again.
- A new cell of a row joins `grid-template-columns` of its `.controls` (`css/htmx/folders.css`, `albums.css`,
  `locations.css`), which name the cells in order. Hidden text is out of the flow and needs no column.
- The folder tree and the Location list follow "Show triaged items" through `context.onTriagedValsChange`, and only the
  one on show fetches. The answer also changes when a search brings a triage filter of its own, and when a later search
  drops that one (**Search parameters**, `docs/ui/search-panel.md`).

What a delete leaves of the search differs by kind. A folder's leaves the results on show, without the highlight. An
album's, where the search is of it, starts over from the whole Library. A Location's takes its ID out of the search and
runs it again with the other filters (`replaceId`).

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
  one comes back closed.
- What hides rows first closes an open menu among them, and moves focus from them to the control that hid them, as
  `Folder.collapse()` and a Category's collapse do.

The viewed scope has nothing to do with expansion (**Markers on a row**).

## Folder asset counts

A folder's number is what a click on it finds in Browse with "Show triaged items" where it is: its own assets and those
of every folder below it, none from the Trash (`FolderService.getTree`). It is on the row's node too
(`data-num-of-assets`), so nothing parses the text.

- A folder is **empty** (`Folder.isEmpty()`) when the tree as last read counted nothing in it or below. It can still
  hold assets, in the Trash or triaged ones that were not asked for. So a menu disables by it (**Controls follow
  Permissions**, `docs/ui/pages.md`), and the server decides for itself.
- Every tree read also feeds the results: the cells' paths and eyes (**Folder path row**, `docs/ui/results.md`) and the
  search again of results that found nothing (**Results title**, `docs/ui/results.md`). So the folders' count refresh is
  sent whichever tab is on show, unlike the albums' and the Locations'.
- The page refreshes counts after its own changes alone, so assets that a Watch folder, another tab or another account
  brings leave them behind until the next refresh. One case is repaired at once, or Search here would stay disabled over
  the assets on screen: results that find something in a folder counted empty ask for the counts (`recountIfEmpty`).

## External folders in the explorer

An External folder is a row at the top level with its directory's folders below it, which the app never changes
(**External folders**, `docs/external-folders.md`). So its rows are neither dragged nor dropped on, and their menus have
Search here alone, but for an Admin's actions on the top folder.

**The tree follows the scans.** The server tells a page nothing of them: the status feed is the Import page's, and tells
of Imports. So while a tree lists an External folder, the page reads it again by itself
(`js/common/external-follower.js`): often while one scans and for a while after an action, which has to outlast the
scans that follow one (`EXPECTED_FOR_MS`, `ExternalFolderService.LookAgain`), and once a minute otherwise. Such a read
is a count refresh with `isUnasked`. What that takes, for any read that nobody asked for:

- It is put off while a read is out that somebody's doing asked for: what follows an action goes by the tree that is
  read after it, so that read is not to be overtaken.
- It is not sent for a hidden page, which catches up once it is shown.
- It builds no rows under an open menu or a drag, and keeps the explorer's scroll where it builds them.
- It fails in silence and is tried again later. Once the session has ended it stops, and does not lead to the login
  (`isUnasked` in the axios config, **Requests and a refused session** in `docs/ui/wiring.md`): the page keeps its
  Selection, its scroll and what was typed until somebody does something.

Once the folders tab has been on show the reads go on under another tab, for the cells' paths and eyes. The results do
not follow them: new assets come with the next search, and only results with nothing in them are searched again.

**What follows an action** is one event, `EXTERNAL_FOLDERS_CHANGED_EVENT` (`js/listeners/external-folders.js`). A new
action announces it with `message`, with `assetsLeft` where assets left the Library, with `assetsCame` where a Restore
brought assets back, and with `kept` where the message is a warning. The listener reads the tree at once, and where
assets left or came back it runs the search again. New results clear the Selection, so where assets only came back and
some are selected, the results stay as they are and the counts alone are read. A folder that went too is first taken out
of the search, which would fail with it.

An Admin decides by the dialogs what leaves the Library for good, so they say only what is known:

- Where the code cannot tell why a scan asks (`HoldReason.Unknown`), the dialog gives no reason. Of files that are gone
  off a hold it says only that the next scans decide, and for how long an asset they remove can come back: some may be
  no asset's, and many at once go on hold.
- A confirmation that removes assets says until when they can come back, if anything can bring them back. Delete
  External folder also says what people made of them, or that there is nothing of the kind (`includes/asset_work`). One
  that keeps the assets says what of that stays and what is lost. The words are in `docs/ui/dialog-text.md` too, and change there
  with them.
- A number with what it counts is `Util.counted` ("1 asset", "1,234 assets"), here as in the routes' messages.

**The External folder history** (`htmx/external_history`, the `externalHistory` component) is an Admin's, read in one
dialog, the History dialog (`htmx/external_history_dialog`). An External folder opens it: History in its ⋯ menu, after
"External folder…", in the general modal, and History in the band of its dialog, in that dialog's place. Either opens it
on that External folder's side, of every kind on any day. The root folder's ⋯ menu opens it too, by an Admin's
"External folder history" after "Add folder", in the general modal, with no External folder of its own: on the whole
Library's, so that a deleted External folder is reached where the Library has no other. The item is there whether or
not the Library has any history, which the tree does not know. Its × and Escape, and each confirmation's Cancel, give
the focus back to the ⋯ trigger of the folder that opened it (`#folderMenuCtrl-<folderId>`, `HistoryState.menuFolderId`),
which outlives what they do: the place in a long history is not kept. What the server keeps and decides is in
[external-recovery.md](../external-recovery.md).

- **Its filters stand at the top, and the entries scroll under them**, as the Move to folder dialog's tree does. It
  confirms nothing, so it has no band. The toggle has "All", the whole Library's history, deleted External folders
  included, and "*name* only", the External folder's by its ID, its entries from before a rename or a path edit
  included; "All" alone names each entry's External folder as it was then, by a color of its ID's that every page and
  dialog gives it, and says whether it is deleted now. Opened from the root folder, it has no
  toggle and keeps "All" (`HistoryState.folder` is none). **Changes** has a chip for each group of kinds, rendered from
  `ExternalHistoryGroup`, so the client holds no copy of the kinds; all are on at first, and the last one on is
  disabled, as a read names one kind or more. **Dates** is the date range field (**The date range field**,
  `docs/ui/search-panel.md`), empty for any day. The top's named fields and the kinds of the chips that are on are the
  parameters of a read, those of `HistoryState.params`.
- **Each filter applies on change**, with nothing to press: a side of the toggle as it is pressed, a chip as it turns,
  the Dates on `date-range-set`. The first page, read by what the top holds, takes the list's place, which closes an
  open entry and takes away what the dialog opened with; the entries scroll to their top, and how many are shown is said
  politely, never how many match. A read still out is aborted for the newest. A failed one is reported as any failed
  request is (`reportFailure`), one that got no answer too, and leaves the list as it was, with the top put back as the
  list has it (`data-app-history-state`): the toggle's side, the chips, and the Dates, put in their field as settled
  already, so that they ask for no read (`date-range-put`).
- **Its reads go by axios**, never htmx: an htmx request from inside a dialog is a dialog operation, whose success
  closes the dialog. "Show more" of entries (the next page, from the cursor that its URL carries, under the list's
  filter), the files of an entry as it opens, and their later pages are added to what is shown, so an entry that is
  open stays open.
- **A confirmation opens in the place of the dialog** (Purge now, `htmx/purge_now_dialog`; Restore,
  `htmx/restore_external_folder_dialog`), with what the dialog shows (`HistoryState`: the External folder that opened it,
  if any, and the filter that the shown list was read by), which the list carries (`data-app-history-state`) and the
  confirmation's form has as fields. Its answer is the History dialog under that filter, read anew from the newest entry
  through the one acted on, which is open and focused, and "Show more" goes on after it. The entry that the action
  wrote is not shown where the filter leaves its kind out, and an entry pruned meanwhile brings back the first page. A
  refused Purge now comes back so too, its reason said in that entry (`#externalHistoryRefused`), which the focused
  control names by `aria-describedby`: at the top of a long history it would be out of sight. So does a Restore or a
  Purge now of an External folder purged meanwhile from another History dialog, whose row is gone, as nothing of it is
  left to confirm again; its confirmation asked for then is a 409 for the snackbar. A History dialog that such an
  External folder opened comes back, and reads, as the root folder's: the whole Library's, with no toggle, its focus
  going back to the root folder's ⋯ trigger, as the folder's own went with it.
- **Restore and Purge now of a deleted External folder** are offered on the entry of its deletion, wherever it is shown,
  while its Recovery window runs. That is in "All": a deleted External folder has no ⋯ menu to open History on its side.
  A Restore's answer says what came back, and which assets stay Recoverable assets with the asset that holds each
  content; its event has `assetsCame`.
- An entry says who acted (an Admin, a scan or the daily purge) and why, each reason in words
  (`includes/external_history_reason`); a code that it does not know is shown as stored.

## Albums tab

Albums only point at assets (**Albums**, `docs/organizing.md`), so a drop on one adds memberships, the grid stays as it
is and the counts are patched.

An add by a drop and one by the Add to album dialog are reported by one function (`reportAddedToAlbum`). The dialog
serves picked assets and a whole search alike (**Batch op confirmation**, `docs/ui/batch-ops.md`), so its event,
`assetsAddedToAlbum`, says what was added by `assetIds` or by `search` (`dialogSubject`), never both. It names the
album, whose row may not be on show.

## Locations tab

The Locations tab works as the **Albums tab** does, with one level of nesting and the triaged rows of the folder tree
(**Locations**, `docs/organizing.md`).

A Category holds no assets, so it has no count, takes no drop, searches nothing and is never green.

The Add to location dialog announces `assetsAddedToLocation` with the same detail as the album's. After picked assets
only their cells' TODO rows are read again, and after a whole search, which names none, those of every loaded cell
(**TODO row**, `docs/ui/results.md`).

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
  hand on `pane` for that, also where a refusal or the merge dialog takes the form's place.
- A component listens for the app's events on `document.body`, where they are dispatched, from `init()` to `destroy()`:
  a listener on its own root never hears them. It looks its elements up from `this.$root`, since in a `@click` handler
  `$el` is the button.
- A list scrolls inside its pane only while each box from `#explorerViews` down to `.list` has a definite height and a
  minimum reset to 0 (`css/pages/index.css`, `css/htmx/people.css`). Break one, and the tab scrolls as a whole or
  Split.js cannot size the panes.

## Explorer dock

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
