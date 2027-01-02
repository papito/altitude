# Search results: the grid, its title and the map

What a search puts in `#content`. `js/…` and `css/…` paths are under `altitude/static/`, `includes/…` and `htmx/…` under
`altitude/views/`.

## Do

- **Take an asset's cells off the grid with `removeAssetsFromGrid(assetIds)`** (`js/search-results/cell-removal.js`),
  never `remove()`: it also keeps the header counts, the next page's cursor, the Selection and the total. To remove a
  cell for another reason, do it inside `keepingCursor` (`js/search-results/infinite-scroll.js`), or no further page
  loads, then call the Selection store's `noteGridChange()`.
- **Reach an asset's cells through `js/search-results/cells.js`, and change every one.** An asset that
  changed its group between two pages has a cell in each, and a lookup by element ID finds only one.
- **Change the height of loaded cells only inside `keepingGridViewport`** (`js/search-results/page-window.js`), since
  `#assets` has `overflow-anchor: none`.
- **Name the touched assets in `afterChange({ assetIds })`** (`js/assets/after-change.js`), which reads their cells'
  rows again. Where they are not known, leave `assetIds` out and every loaded cell is read. `[]` reads none.
- **Render a cell's folder path row, Location row and Stack badge on the server even when empty**, as `hidden`. Scripts
  only fill or replace them.
- **Write a name into a cell as `textContent`**: a folder's or a Location's name can hold markup.
- **Add a new scope to all its places at once** (**Results title**).
- **Give the crowded-pin panel's fragment no `hx-preserve` host.** htmx moves the page's element with that ID into it,
  out of sight.
- **Leave an image that does not load to `js/common/failed-images.js`**, with no `error` handler that hides or replaces
  it: its `src` and `alt` keep its name, clicks, drags and selection working.
- **Measure anything new that sticks above the grid** in `js/search-results/sticky-offsets.js`, and add it to the
  offsets of what lies under it (title, `#searchControl`, `#triageRow`, then group headers). Give it the pane's
  background (`--view-tint` over `--theme-neutral-2`) and space it with padding, as the grid shows through a margin.
  Round a fractional height down.
- **Change both halves of what the client repeats of the server's** (**Written on both sides**).

## The results fragment

- Each search replaces the fragment and `#assets`. Bind grid behaviors in `js/fragments/search-results.js`, and release
  what was tied to the old element. Read what is on show from the fragment's `data-results-*` attributes ([The search on
  show](search-panel.md#the-search-on-show)).
- A continuation only inserts cells and headers into the grid. Listen on `#assets` for `htmx:after:settle` and take the
  new nodes from `event.detail.newContent`.

### Written on both sides

Nothing compares these:

| What | Server | Client |
|---|---|---|
| A group's count in words | `Util.humanReadableItemCount` | `itemCountText`, `js/search-results/date-groups.js` |
| A folder path row's text and parts | `includes/folder_path_row` | `writeRow`, `js/search-results/folder-paths.js` |
| When an External asset's eyes are slashed | `UnreadableOriginals` | `writeEyes`, `js/search-results/folder-paths.js` |

The others are the map's cell size (**Map**, `docs/organizing.md`) and the search's own (**Copies of server rules**,
`docs/ui/search-panel.md`).

## Infinite scroll + lazy load

- A request for a page takes the layout and grouping from `renderedGridParamsOf`, never from the store: the crowded-pin
  panel's grid is a plain one while the store says map.
- A cell that the grid already holds is dropped as a page lands. Change no count for it: the total and the headers hold
  the server's numbers of matches.
- The grid's children are cells, group headers and page spacers, which can stand between loaded pages. A query for
  `.cell`, `data-asset-id`, `img` or `.metadata` passes over a spacer. A walk over siblings meets it: where the walk
  needs its cells, call `reloadSpacer`, as `js/search-results/detail-navigator.js` does.
- A thumbnail that lazy loading released keeps its size as an inline `width` and `height`, also once it is back, as box
  selection hit-tests it. Code that sizes such an image sets both and puts both back.

## Files that cannot be reached

While the Library is Unreachable (**Object stores**, `docs/runtime.md`), a notice says so (`includes/files_unreachable`,
`js/listeners/library-files.js`), and each `/content/` image that fails, on any page, is a grey tile. Both clear without
a reload.

- **The reason is for an Admin alone**: keep it out of the progress feed. An Admin's notice reads it from a route with
  an Admin's gate.
- **Set `--face-box` on a container of Face crops whose images no rule sizes**, or their grey tiles have no size.
- **Do not request images again because the feed connected**, since each return to the tab connects. `failed-images.js`
  decides when, and how often.

## Results title

One block for every scope, `.results-title` in `includes/search_results`, around `includes/results_title`. A new scope
joins, in one change:

1. the title's branches in `includes/search_results`;
2. `scopeIcon` there, without which the results have no title, and which the empty state shows too;
3. `isNarrowed` in `SearchResultsController`, by which Triage's row, Browse's notice of duplicates and the empty state
   go, and the `scopes` of `isFiltered` if it can stand beside another scope;
4. the store's `PLACES` and `CLEARS` (**A new parameter on the client**, `docs/ui/search-panel.md`).

- The way back, the × (`.clear-scope`), is a search trigger with an empty `personId`, which clears every place. Give it
  no `folderId`: in the Trash a trigger with one, even empty, does nothing.
- A route that answers `htmx/person` swaps into `#personTitle`, never into `#person` around it, which also holds the
  Triage-only notice.
- Code elsewhere that changes a Person's name or Faces calls `reloadPersonTitle`, as the title's buttons follow the
  number of Faces. A rename also calls `searchAgainForPersonChip`, as a filtered search's chip has no `#person` to
  reload (after a Face correction: **The grid after a correction**, `docs/ui/detail.md`).

## The toolbar

- An empty grid has no toolbar (`hasToolbar`). An empty map keeps it, for its layout toggle. A control needed over an
  empty grid goes in the empty state too, as the map area's chip does.
- Select all covers the whole search that the total counts, on the map too, and never just the area of an open
  crowded-pin panel (**Select all**, `docs/ui/wiring.md`).
- **A Select button that is hidden keeps its room.** Visible comes and goes with what is on screen, so a toolbar that
  rewrapped without it could flicker without end.
- Select buttons have words alone. Any other new button has an icon, its words in `.label` and `title`, and an
  `aria-hidden` `.short` for what must show in a narrow pane, such as a count. The hidden words still name it, so add no
  `aria-label`.
- After you add or widen a control, or change a font size, measure the widths in `js/search-results/toolbar-steps.js`
  again. They go by the pane's width, and are set on the body for the footer's copy of the Batch ops.

## Triage's row

The Triage summary counts all of Triage, so `#triageRow` shows it only over the whole of Triage, empty or not. Narrowed
results (`isNarrowed`, which no sort, grouping or layout sets) show the Triage-only notice instead, in their title. Those
narrowed by a map area alone have no title, so the row holds it. An empty grid shows neither.

`#sortOutOfTriage` sorts picked assets at the press (what asks first: **Sort dialog**, `docs/ui/batch-ops.md`). That
empties the Selection, so a second press would mean everything. A control like that needs three guards:

- drop the later clicks of a double click (`event.detail > 1`);
- cancel the repeats of a held key on `keydown` (`dropRepeat`, `js/common/held-key.js`), as a key's click does not say
  that it is a repeat;
- ignore every press until the first request settles, failed or not (`sortingPicked`, `js/listeners/triage.js`).

## Results that find nothing

- The empty state (`#emptyResults`, in `#assets`) shows on an empty grid, but not for the whole of Triage, whose summary
  says it. Only the server renders it: `removeAssetsFromGrid` searches again when the last match leaves.
- Its link shows only if `foundWithTriaged` finds matches for the same search with the triaged assets shown. Triage
  opens it in a new tab, Browse in place (**Triage summary and empty Triage results**, `docs/organizing.md`).
- It searches again by itself once a read of the folder tree counts assets there (`js/search-results/empty-results.js`).
  **Never search unasked over results that hold anything**: a search loses the viewer's place, Selection and scroll.

## Triage summary

`#triageSummary` hosts `htmx/triage_summary` (**Triage summary and empty Triage results**, `docs/organizing.md`). It is
`hx-preserve`, so it loads once, until narrowed results drop it.

- Reload it wherever the TODO rows are reloaded, as `afterChange` and the `peopleChanged` listener of
  `js/listeners/triage.js` do: whatever changes a count can change a row.
- It is no live region: the snackbar has said the change, and each reload would read out every sentence again.

**The notice of duplicates over Browse** (`#duplicatesNotice`) is its own request and `hx-preserve` too. Reload both
where the number of Duplicate sets can change: `afterChange`, a new `duplicate_check` in the progress feed
(`docs/progress.md`) and a reopened feed do. Unlike `#triageRow` it scrolls away with the grid, so `bindPageWindow`
keeps the grid in place as it comes or goes.

## TODO row

In Triage a cell's metadata opens with its TODO row (`includes/todo_row`), a badge per Triage to-do. With none there is
no row element. Only the server builds one (**TODO rows**, `docs/organizing.md`).

- A to-do fixed inside its own Triage subset leaves the cell there without the badge, with no new search.
- A new to-do (**Triage summary and empty Triage results**, `docs/organizing.md`) also needs `--todo-color` and two
  lightness steps for its badge in `css/includes/search_results.css`, whose comment says how to measure them, and when
  to measure again.

## Metadata field visibility

The fields shown are classes on `#assets` (`js/search-results/metadata-visibility.js`), so a page that lands needs no
work. Change them with `context.addGridMetadataField` and `removeGridMetadataField` (`js/context.js`), which save them.
A new field is:

1. a `div` in the `.metadata` of `htmx/result_cell`, its class the field's name;
2. a switch of that name in `htmx/view_settings_dialog`;
3. its class in both lists of rules in `css/includes/search_results.css`: the one that opens a cell's strip and the one
   that shows the row. A field that some assets lack stays out of the first and gets a `:has(…)` rule there, as the
   Location row has, or it leaves empty strips.

## Folder path row

Every cell has its asset's folder path (`includes/folder_path_row`; **Folder paths**, `docs/search.md`).

- The rows follow the folder tree with no request of their own: `js/common/folder-tree.js` hands each tree it reads to
  `showFolderPaths`, which also repaints the External eyes of the cells, title, chip and empty state. So **whatever
  changes a path must lead to a read of the tree**, and a move writes the destination on its cells first
  (`setFolderOf`).
- Accepted: after a change in another tab or by another account, or an op on a whole search that ends over other
  results, a cell stays behind until the next tree read or search.

## Location row

Every cell has its asset's Location (`includes/location_row`). The rows are read again only after the account's own
changes. Others show at the next search, which is accepted.

- After a set of or a removal from a Location, `afterChange` needs `only: LOCATIONS`: any other change that names its
  assets reads no Location row.
- After a change of a Location's or a Category's name or place, call `reloadLocationRows()`.

## Date Taken row

Where `afterChange` runs no search after a change that can move assets, to keep the Selection, it reads every loaded cell's
Date Taken row and no date badge again (`js/search-results/date-rows.js`). The cell keeps its place and group until the next
search.

## Badges

- An External asset's thumbnail has an eye (`includes/external_badge`), slashed while the original cannot be read. The
  External folder icon of its path row is slashed for the directory alone. A script only toggles the class
  `unavailable`: CSS draws the slash and shows any screen reader text.
- A paused External folder is never slashed for its directory: nobody looks at it. A cell whose own file is gone
  (`data-is-original-gone`) stays slashed until the next search, since the folder tree knows no files.
- Change the badge of a Stack's primary (`includes/stack_badge`) with `setStackSize`, which also writes the
  `data-stack-size` that the Selection reads. An asset shown although a Stack hides it elsewhere has no badge: it stands
  for nobody else (**Stacks in the results**, `docs/search.md`).

## Group headers

A grouped grid opens each day, Location or Sequence with a `.result-group` header (`htmx/results_grid_grouped`). A group
owns no element: its cells are the header's following siblings up to the next header, possibly pages apart, so a page
can continue a group with no header.

- `.count` is the group's number of matches on every page, loaded or not. Only `js/search-results/date-groups.js`
  changes it, and a header with a count above zero stays with no cell loaded.
- The total counts assets and headers count cells: an asset with two cells that leaves lowers the header of each,
  and the total once.
- A Sequence can have two headers (**Group by Sequence**, `docs/search.md`), so change every one.
- Give a header no `data-asset-id`, `img` or `.metadata`, which keeps it out of selection, drags, lazy loading and the
  metadata fields.
- `.result-group.weaker-matches` (**Weaker matches**, `docs/search.md`) has no checkbox and counts every cell after it.
  So on a grouped grid a cell there lowers two counts, and a day can have a header on each side.
- Never cancel a checkbox's click to set its state: the browser restores it after Alpine's effects have run. Act on
  `change`, then paint.

## Box selection

- With Shift, Ctrl or Cmd a drag is always a box, also from a thumbnail, so anything draggable in the grid declines such
  a drag, as `js/dragdrop/assets.js` does.
- The Duplicates page shares `bindBoxSelection`, so check both after a change to it.
- `js/search-results/box-selection.js` works around Viselect 3.9.0. Read its comments before you upgrade the library.

## Map view

`layout=map` renders `htmx/map_view` in place of `#assets`, hydrated by `js/map/map-view.js` (server side: **Map**,
`docs/organizing.md`). Every results fragment of the page's own pane disposes of the one map, so code that awaits the
map libraries then checks that its element is still on the page.

### Crowded-pin panel

`openMapPanel({ bbox })` (`js/map/map-panel.js`) runs a plain grid search into `#mapPanelContent`, over a map that still
plots the whole search.

- Its results reset the Selection and set the panel's count. They leave the map, the main total and the viewed scope
  alone, and have no box selection.
- It renders hidden copies of the title and toolbar, so scope DOM lookups to the fragment.
- Exception to **Do**: `#viewSettingsActions` is still a preserved host there, so htmx can move the main toolbar's View
  control into the hidden toolbar.
- The main toolbar acts on picked panel assets. With none picked, the Triage sort takes the whole search, as
  `shownParams()` omits the panel's `bbox`.
- Pass the panel as the request's `source`, or the URL says grid and a reload does not reopen the panel
  (`js/listeners/map.js`).
