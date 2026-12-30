# The explorer

`js/` and `css/` paths are under `altitude/static/`, templates under `altitude/views/`. Server rules:
[organizing.md](../organizing.md), [external-folders.md](../external-folders.md), [faces.md](../faces.md). Row menus and
dialogs: [dialogs.md](dialogs.md).

## Do

- **Send `context.triagedVals()` with every request for the explorer's folders, Locations or people**, reloads and count
  refreshes alike. Never send the store's `triaged`: it is `null` for a Guest and outside Browse, and `triaged=null` is
  a 400.
- **Take the viewed row from the results on show, never from the search parameters**, or a superseded or failed search
  moves the highlight.
- **Keep a row's name element to the name alone**, as dialogs and snackbars read it. A marker is an attribute that CSS
  turns into generated text, or an element beside the name.
- **Say in words what a marker shows.** The row ends with `.visually-hidden` text, and generated text has an empty
  alternative (`" (triage)" / ""`), so that it is not heard twice.
- **Give each control of a row an ID that survives a rebuild and is unique on the page**: focus returns by ID, and
  dialogs anchor by it. A second list of the same folders or people needs IDs of its own.
- **Read expansion and focus just before you replace the rows, not before the fetch**: a dialog returns focus to a row
  while the fetch of its operation is out. Use `keepFocusWithin`, and pass it the hosts of the add controls where an
  empty list has its own elsewhere.
- **After building rows, call `htmx.process` and `bindSearchTriggers` on their container.** Nothing else binds them.
- **Change a branch's expansion through `Folder` alone** (`js/models/folder.js`), and handle a `null` from
  `Folder.find`: a rebuild can remove the node mid-interaction.
- **When you hide rows, close an open menu among them and move focus to the control that hid them**, as
  `Folder.collapse()` does.
- **Let a background read of the tree disturb nobody** (**External folders in the explorer**).
- **Keep the explorer's header narrow.** Its min-content is the least width of a side-docked explorer, so put into
  `#explorerHeader` only what wraps or must stay in full view. Keep `contain: inline-size` on `#explorerPanelContent`.
- **Keep `external-follower.js` free of the DOM but for `document.hidden`**: it is tested under Node.

## How the lists load

The page builds the Folders, Albums, Locations and Fields rows itself, from one JSON list that holds every row
(`js/common/{folder-tree,album-list,location-list,field-list}.js`). The People lists are server markup
(`htmx/people_list`).

- A **reload** rebuilds the rows, after an operation on the rows themselves. A **count refresh** follows every asset
  mutation (`afterChange`, **Nav refresh** in `docs/ui/pages.md`) and patches the numbers in place, so expansion, focus
  and an open menu stay. Drop an answer that a later read has overtaken.
- `reloadFolderTree` and `refreshFolderCounts`, once superseded, settle with the read that took their place, so a caller
  can act on a row of the latest tree. `reloadAlbumList` and `reloadLocationList` do not: the older rows can still be on
  show when they end.
- A count refresh rebuilds the rows if the answer differs in more than `numOfAssets` (`shapeOf`,
  `js/common/asset-count.js`), so an asset mutation never needs a reload. Leave a new JSON field that changes as often
  as a count out of that comparison and patch it, or every refresh rebuilds.
- A new cell of a row needs a column in `grid-template-columns` of its `.controls`
  (`css/htmx/{folders,albums,locations}.css`). Hidden text needs none.
- Deleting a folder leaves the results on show, without the highlight. Deleting the searched album starts over from the
  whole Library. Deleting a searched Location takes its ID out and searches again (`replaceId`). An Undo brings back the
  row, not the search.

## Folder tree expansion and viewed scope

Only a **branch** (a folder with child folders, not the root) expands. Expansion is unrelated to the viewed scope.

- **The reset invariant**: a closed branch has no open one below it, so it reopens to one level. A rebuild opens a
  branch only under an open parent.
- **A rebuild remembers what was open but cannot be now** (`_heldExpandedIds`; Categories likewise): a folder that is a
  leaf, gone or under a closed one. It reopens once it can, as after an Undo. A branch that the user closed, or has seen
  closed, stays closed.

### Markers on a row

- Set by `syncViewedScope` (`js/fragments/search-results.js`, as results land), `markTriagedRow` and `markExternalRow`
  (`js/common/triaged-row.js`, `external-row.js`).
- The viewed highlight of a folder covers all below it, as its results do. That of an album or a Location covers its own
  row. Nothing is highlighted in Triage, in the Trash, for the root folder or for a search of several folders or
  Locations. Each rebuild applies the highlight again.

## Folder asset counts

- A folder's count is on its row's node (`data-num-of-assets`), the root's too, though its row shows no number. Never
  parse the text.
- `Folder.isEmpty()` means the tree as last read counted nothing in or below it. The folder can still hold Trashed or
  unlisted triaged assets, so menus may disable by it (**Controls follow Permissions**, `docs/ui/pages.md`), but the
  server decides for itself.
- Every tree read also feeds the results (**Folder path row** and **Results that find nothing**, `docs/ui/results.md`).
  So the folders' count refresh runs whichever tab is open. The other lists refresh only while theirs is.
- Changes by a Watch folder, another tab or another account leave counts stale (External folder polling aside).
  `recountIfEmpty` repairs the case that would keep Search here and Export disabled: results found in a folder counted
  empty.

## External folders in the explorer

The app never changes the directory of an External folder. So its rows are neither dragged nor dropped on, and their
menus have only Search here and Export, plus an Admin's actions on the top folder.

- **The tree follows the scans.** The Import status feed does not report External folder scans, so once the folder tree
  has loaded, `external-follower.js` polls it, whichever tab is open. Keep `EXPECTED_FOR_MS` long enough for the
  follow-up scans of `ExternalFolderService.LookAgain`.
- **Polling yields to the user.** Pass `isUnasked` (**Requests and a refused session**, `docs/ui/wiring.md`). Wait while
  an interactive tree read is out or the page is hidden. Do not rebuild rows while a menu is open or a drag is on, and
  keep the explorer's scroll through a rebuild. Retry failures silently, and stop on a 401.
- **What follows an action** is one event, `EXTERNAL_FOLDERS_CHANGED_EVENT` (`js/listeners/external-folders.js`). Its
  detail has `message`, and may have `assetsLeft` (assets left the Library), `assetsCame` (a Restore brought some back),
  `kept` (show as a warning) or `pending` (show as information).
- **Dialogs that remove or replace External assets claim only what is known**, as an Admin decides by them what leaves
  the Library for good. `HoldReason.Unknown` gets no reason. Off a hold, the count of gone files promises no outcome, as
  the next scans decide. A removal says until when the assets can come back, if anything can bring them back. A
  confirmation that keeps assets says what of the users' work on them stays and what is lost.

### The External folder history

Admin only. It opens from an External folder's menu or dialog, scoped to its ID (so with the entries from before a
rename or path edit), or from the root folder's menu for the whole Library, even with no External folder left. An entry
on a History page opens it too, at that entry and for the whole Library (**History pages**, [pages.md](pages.md)). Server
rules: [External recovery](../external-recovery.md).

- Read inside the dialog with `readPartial` (**Requests and a refused session**, `docs/ui/wiring.md`), and abort an
  overtaken filter read. A filter change replaces the list, resets its scroll and announces how many entries show.
  Paging and file expansion append, so open entries stay open.
- A new filter control must also be put back from `data-app-history-state` when a read fails (`putBack`,
  `js/alpine/components/external-history.js`).
- **Carry the shown filter into confirmations.** Restore and Purge now send back its `HistoryState`, and the answer is
  the History down to the affected entry (the first page if it was pruned). Focus that entry, and tie an inline refusal
  to it with `aria-describedby`.

## Albums and Locations tabs

The Locations tab works like the Albums tab, plus one level of Categories and the folder tree's Triaged rows. A Category
holds no assets: it has no count, takes no drop, searches nothing and is never green. Adds by drop or dialog follow up
as **Event Flow** (`docs/ui/wiring.md`) says. After a set, the assets leave results of other Locations, and results
grouped by Location are searched again (`assetsSetToLocation`).

## Fields tab

The tab also shows to accounts without Edit metadata, which can only search by values. So decide by the Permission, not
by the tab, what can be dragged.

- **A value is a toggle, not a search trigger** (`toggleFieldValue`, `js/stores/search-params.js`). The results on show
  decide whether it is pressed. Adding a value replaces the others picked in its field: only a link picks several.
- **Counts can take seconds or not come** (**Counts of Field values**, `docs/search.md`), and rows must work without
  them. Only a 0, never a missing number, dims an unpicked value and stops its click. A dimmed value still takes a drop.
  Send one count request at a time: the server finishes a count even if nobody waits for it.
- **Counts follow what the search on show matches.** They are read as results land and after `afterChange`. Anything
  else that can change the matches, such as a rename under a text search, needs a row in `js/listeners/fields.js`.
- **Drop targets** are a value's row, and the row of a field whose values are typed (it opens the Edit fields dialog). A
  field that uses Presets and has none takes nothing.
- **A drop either way round is one event**, `fieldValueDropped`: assets on a value, or a value on an asset, which goes
  to the whole Selection if the asset is in it.

## Drags in the explorer

- Bind a drag only where the account may do what its drop does (`js/dragdrop/index.js`).
- Only a thumbnail held over a tab or a closed field opens it (`js/dragdrop/hold-over.js`). A folder or Person drag
  opens no tab, or it would lose the row it started from.
- `interact.js` activates only the dropzones present when a drag starts, so the script marks new rows itself
  (`drop-active`). That mark also keeps background tree reads from replacing them.
- What is dragged out of the explorer needs a `z-index` over the results (`.lifted`, `css/htmx/custom_fields_tab.css`).

## Location pin editor

Add location and Set location share it (`includes/location_fields`). A pin is placed on the map, never typed
(`js/fragments/location-editor.js`). The server sees only the form's hidden `latitude` and `longitude`, and a refused form
returns them. A map in any dialog needs:

- `tabindex="-1"` on its container, or Alpine's focus trap fights Leaflet's keyboard handling.
- A start only once its fields show. Leaflet measures zero while they are hidden, and a dialog where they stay hidden
  must load neither Leaflet nor map tiles.
- `invalidateSize` whenever its container changes size: the fields can be hidden as the window resizes.
- A check, once Leaflet has loaded, that its fragment is still in the page: a refusal or a close can remove it.
- The previous map removed first, as a refused form brings a new editor.

## People tab

The browser owns the tab's state (`js/alpine/components/people-tab.js`). The server only renders each pane's list.

- **A Person can be in both panes**, so a cell has no ID: find cells by `data-person-id` and patch every one. A change
  that can move a Person between buckets announces `peopleChanged` instead (**Event Flow**, `docs/ui/wiring.md`).
- **The rename pencil's ID carries the pane.** The list request, the dialog and its form pass `pane` on, also where a
  refusal or the merge dialog takes the form's place. The same dialog opened from a Person's results title has no pane.
- **A component listens for app events on `document.body`**, from `init()` to `destroy()`: a listener on its own root
  never hears them. Look elements up from `this.$root`, since in a `@click` handler `$el` is the button.
- **A pane's list scrolls only while every box from `#explorerViews` down to `.list` has a definite height and a minimum
  of 0** (`css/pages/index.css`, `css/htmx/people.css`). Otherwise the whole tab scrolls, or Split.js cannot size the
  panes.

## Explorer dock

- **A view with no tab has no explorer or divider**, so main-page scripts must work without `#explorer`. Each tab but
  Fields belongs to a Feature (**Features**, `docs/runtime.md`), and Triage has no Albums tab.
- `js/common/explorer-dock.js` owns the Dock side (`data-dock-side`) and the explorer's share (`--explorer-share`), both
  on `<html>`. The mechanics are `createDock` (`js/common/dock.js`), which the Detail and Edit panels use too (**The
  dock**, `docs/ui/detail.md`).
- `js/explorer-dock-boot.js` applies the remembered side and share before the first paint and cannot import: keep its
  sides, default shares and storage key in step with `explorer-dock.js`.
- A side change (a pick or a rotation) dispatches `Const.events.dockSideChanged` on the body. A divider resize
  dispatches nothing: watch the explorer with a `ResizeObserver`, as the context menus do.

## The explorer in Triage

It still manages what it lists, but a search finds only triaged assets. It differs from Browse in this:

- The root folder searches nothing, as that would only find all of Triage (`routeOf`,
  `js/search-results/search-triggers.js`).
- Only the Fields tab shows counts. `css/pages/index.css` hides the others, but keep patching them: the menus go by the
  number.
- What is added is triaged (**An add in Triage or in Browse**, `docs/organizing.md`; **Explorer action dialogs**,
  `docs/ui/dialogs.md`).
- Triaged folders and Locations are always listed, and the People tab lists everyone: `context.triagedVals()` answers
  `triaged=true` whatever "Show triaged items" says.
