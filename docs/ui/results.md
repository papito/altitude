# Search results: the grid, its title and the map

What a search puts in `#content`. Paths such as `js/map/map-view.js` and `css/includes/search_results.css` are under
`altitude/static/`, templates such as `includes/search_results` and `htmx/result_cell` under `altitude/views/`.

## Do

- **Take an asset's cells off the grid with `removeAssetsFromGrid(assetIds)` (`js/search-results/cell-removal.js`),
  never with `remove()`.** It also keeps the group headers' counts, the next page's cursor, the Selection and the total.
  Code that has to remove a cell for another reason does it inside `keepingCursor`
  (`js/search-results/infinite-scroll.js`), or the grid loads no further page, and calls the Selection store's
  `noteGridChange()` after.
- **Reach an asset's cells through `js/search-results/cells.js`, and change every one.** Under a Location grouping an
  asset has a cell per Location, so a lookup by element ID finds one of them or none.
- **Change the height of loaded cells only inside `keepingGridViewport`** (`js/search-results/page-window.js`).
  `#assets` has `overflow-anchor: none`, so the browser keeps nothing on screen in place.
- **Say which assets a change touched** by the `assetIds` of `afterChange` (`js/assets/after-change.js`), which reads
  their rows again. Where they are not known leave `assetIds` out, and every loaded cell's rows are read: an empty list
  reads none.
- **Have the server render a cell's folder path row, Location row and Stack badge even where they are empty**, as
  `hidden`. Scripts only fill or replace them.
- **Have a new scope join its four places at once** (**Results title**).
- **Give the crowded-pin panel's fragment no `hx-preserve` host.** htmx finds the page's element by its ID and moves it
  into whichever fragment holds a host of that ID, and in the panel it is out of sight (**Crowded-pin panel**).
- **Leave an image that does not load to `js/common/failed-images.js`**, with no `error` handler that hides or replaces
  it (**Files that cannot be reached**).
- **Measure whatever sticks above the grid** in `js/search-results/sticky-offsets.js` (**What sticks above the grid**).
- **Change both halves of what the client repeats of the server's** (**Written on both sides**).
- **Write a name into a cell as text** (`textContent`), since a folder's or a Location's name can hold markup.

## The results fragment

Each search replaces the fragment, and `#assets` with it. Bind grid behaviors through `js/fragments/search-results.js`
and release state tied to the old element on replacement. Read what is on show from the fragment's `data-results-*`
attributes ([The search on show](search-panel.md#the-search-on-show)).

A continuation inserts cells and headers into the grid and replaces no fragment. Listen on `#assets` for
`htmx:after:settle`, and take the inserted nodes from `detail.newContent`.

### Written on both sides

Nothing compares these:

| What | Server | Client |
|---|---|---|
| A group's count in words | `Util.humanReadableItemCount` | `itemCountText`, `js/search-results/date-groups.js` |
| The text and the parts of a folder path row | `includes/folder_path_row` | `writeRow`, `js/search-results/folder-paths.js` |
| When an External asset's eyes are slashed | `UnreadableOriginals` | `writeEyes`, `js/search-results/folder-paths.js` |
| The size of a map cell | `SearchService.cellDegrees` | `cellDegreesAt`, `js/map/map-view.js` |

The search's own are in **Copies of server rules** (`docs/ui/search-panel.md`).

## Infinite scroll + lazy load

The mechanics are in the comments of `infinite-scroll.js`, `page-window.js` and `lazy-images.js` (`js/search-results/`).

- A request for a page takes the layout and the grouping from `renderedGridParamsOf`, never from the store: the
  crowded-pin panel's grid is a plain one while the store says map.
- An appended page shows no asset twice. A cell that the grid already holds is dropped as it lands, and no count
  changes, since the total and the headers hold the server's numbers of matches.
- The grid's children are cells, group headers and page spacers, and a spacer can stand between two loaded pages. A
  search by `.cell`, `data-asset-id`, `img` or `.metadata` passes over it. A walk over siblings meets it, and reloads it
  where the walk needs the cells it stands for (**Detail navigation**, `docs/ui/detail.md`).
- A thumbnail that lazy loading released keeps its rendered size as an inline `width` and `height`, also once it is
  back, because box selection hit-tests it. Code that sizes such an image sets both and puts both back.

## Files that cannot be reached

While the Library is Unreachable (**Object stores**, `docs/runtime.md`) a notice says so (`includes/files_unreachable`,
`js/listeners/library-files.js`), and each image of `/content/` that does not load, on any page, is a grey tile. Both go
without a reload.

- **The reason is an Admin's alone**, so the progress feed does not carry it. An Admin's notice reads it from a route
  with an Admin's gate.
- The notice stands outside `#content`, which each search replaces. A Guest has no feed, and sees a change at the next
  load.
- **Set `--face-box` on a container of Face crops whose images no rule sizes**, or their grey tiles have no size.
- The failed `<img>` keeps its `src` and `alt`, so its name, clicks, drags and selection still work. The tile does not
  say why the image failed: one whose file is missing is grey as well.
- **Do not request images again because the feed has connected**, as each return to the tab makes a connection.
  `failed-images.js` decides when they are requested, and how often.

## Results title

The glossary's Results title is one block for every scope: `includes/results_title` around
`includes/results_title_inner`. A new scope joins, in one change:

1. the title's branches in `includes/search_results`;
2. `scopeIcon` there, which the empty state shows too;
3. `isNarrowed` in `SearchResultsController`, by which Triage's row and the empty state go;
4. the places of the `searchParams` store (`PLACES`, `CLEARS`).

**The way back** is the × (`.clear-scope`), a search trigger with an empty `personId`, which clears every place. It names
no folder, since in the Trash a trigger with a `folderId`, even an empty one, does nothing.

**A Person's title** is `htmx/person`, whose routes for Hide, Show and Discard answer `htmx/person_inner`. What changes
a Person's name or Faces from elsewhere calls `reloadPersonTitle` (`js/search-results/person-title.js`), since the
buttons follow the number of Faces.

**A Person's merge suggestions** (**Merge suggestions**, `docs/faces.md`) are a panel between the title and the toolbar
(`js/alpine/components/merge-suggestions.js`). Its host's ID carries the Person's, and `hx-preserve` keeps it through a
change of sort or grouping.

**A folder's title** has its External folder's eye, as have the folder's chip and the empty state's icon. All three
follow each read of the folder tree (`writeScopeEyes`).

### A filtered search's chips

A filtered search (`SearchResultsController.isFiltered`) is titled "Search results" over a chip per filter
(`includes/search_filter_chips`). The chips are the state: a × searches by what the other chips name
(`js/search-results/filtered-title.js`), not by the store (**A new parameter on the client**, `docs/ui/search-panel.md`).

A Person's chip has no `#person` to read again, so a rename runs the search again (`searchAgainForPersonChip`), after a
Face correction once Asset detail closes (**The grid after a correction**, `docs/ui/detail.md`).

### What sticks above the grid

The title, the toolbar (`#searchControl`) and Triage's row (`#triageRow`) stick one under the other, and the group
headers under them all. None has a fixed height, so `sticky-offsets.js` measures them and writes the offsets on the
fragment.

Something new in that stack is observed there and added to the offsets of what comes under it. It paints the pane's
background (`--view-tint` over `--theme-neutral-2`) and spaces itself with padding: the grid shows through a margin. A
fractional height counts rounded down, or the grid shows in a gap above the headers.

### The toolbar

- An empty grid has no toolbar, in any view (`hasToolbar`, `includes/search_results`). An empty map keeps it, as its
  layout toggle leads back to the grid. A control needed over an empty grid goes in the empty state too, as the map
  area's chip does.
- **Select all** (`docs/ui/wiring.md`) stands for the whole search the total counts, on the map too, and never for the
  area of an open crowded-pin panel. In a Describe search Select strong takes its place.
- **A Select button that is hidden keeps its room.** Visible comes and goes with what is on screen, so if the toolbar
  wrapped differently without it, the button could flicker without end.
- The Select buttons have words alone. Any other new button has an icon, its words in a `.label` and in its `title`, and
  a `.short` with `aria-hidden` for what must still show in a narrow pane, such as a count. The hidden words still name
  it, so it needs no `aria-label`.
- A control added or widened means measuring the widths of `js/search-results/toolbar-steps.js` again. The steps go by
  the pane's width, not the window's, and are on the body for the Batch ops' copy in the footer.

### Triage's row

`#triageRow` follows the toolbar in Triage alone, outside `#searchControl`.

| Results | The row |
|---|---|
| The whole of Triage, empty or not | The Triage summary, which counts all of Triage and so may stand over nothing less |
| Narrowed (`isNarrowed`: anything the title names, or a map area) | The Triage-only notice |
| Narrowed and empty, on the grid | No row: the empty state takes its place |

A sort, a grouping and the map layout narrow nothing.

**The sort button** (`#sortOutOfTriage`) sorts picked assets on the click, with no confirmation, unless they are listed
matches (**Selection**, `docs/ui/wiring.md`). For those it asks for the **Sort dialog** (`docs/ui/batch-ops.md`). With
none picked, so in the all state too, it asks for that dialog over everything the results hold but the Exclusions. Its
press thus changes what the next press would do. A control like that needs three guards, each for a press the others let
through:

- Drop the later clicks of a double click (`event.detail > 1`).
- Cancel the repeats of a held key on `keydown` (`dropRepeat`, `js/common/held-key.js`), since a key's click does not
  say that it is one.
- Ignore every press until the first request has settled, failed or not (`sortingPicked`, `js/listeners/triage.js`).

### Results that find nothing

Empty results on the grid show the empty state (`#emptyResults`) in `#assets`, but for the whole of Triage, whose
summary says it. The server alone renders it: `removeAssetsFromGrid` searches again when the last match leaves.

- Its link, if any, is offered where `foundWithTriaged` says that the same search with the triaged assets shown finds
  some: in Triage in a new tab, in Browse in place (**Triage summary and empty Triage results**, `docs/organizing.md`).
- It is searched again by itself once a read of the folder tree counts assets there
  (`js/search-results/empty-results.js`). Never search again unasked over results that hold anything: a search takes the
  place, the Selection and the scroll of whoever looks at them.

## Triage summary

`#triageSummary` hosts the Triage summary (`htmx/triage_summary`; its counts: **Triage summary and empty Triage
results**, `docs/organizing.md`). The host is `hx-preserve`, so it loads once, until narrowed results drop it.

- It is reloaded with the TODO rows, since whatever changes a count can change a row: by `afterChange`, and by the
  listener of `peopleChanged` (`js/listeners/triage.js`).
- It is no live region: the snackbar has said the change already, and each reload would read out every sentence again.

## TODO row

In Triage a cell's metadata opens with the asset's TODO row (`includes/todo_row`), a badge per Triage to-do. An asset
with none has no row at all. The server answers the rows anew from the same partial (**TODO rows**,
`docs/organizing.md`), so no script builds one.

- A to-do fixed in its own Triage subset leaves the cell in the grid without its badge: the results are not searched
  again.
- A new to-do (**Triage summary and empty Triage results**, `docs/organizing.md`) also needs a color and two lightness
  steps for its badge in `css/includes/search_results.css`, whose comment says how they are measured. Measure them again
  when a to-do's color, `--theme-secondary`, `--theme-neutral-2` or Triage's stripes change, or the names can fall under
  AA's contrast.

## Metadata field visibility

The fields shown are classes on `#assets` (`js/search-results/metadata-visibility.js`), so a page that lands needs no
work. Change them with `window.ctx.addGridMetadataField(name)` and `removeGridMetadataField(name)`. A new field is:

1. a `div` in the `.metadata` of `htmx/result_cell`, its class the field's name;
2. a switch of that name in `htmx/view_settings_dialog`;
3. its class in both lists of rules in `css/includes/search_results.css`: the one that opens every cell's strip, and the
   one that shows the row. A field that some assets have nothing to show for stays out of the first list and gets a
   `:has(…)` rule of its own there, as the Location row has, or it leaves empty strips.

## Folder path row

Each cell has the path of its asset's folder (`includes/folder_path_row`), in every view. In the Trash it is the folder
that a restore puts the asset back in. The server renders it whether or not the field is shown (**Folder paths**,
`docs/search.md`).

After that the rows follow the folder tree with no request of their own: `js/common/folder-tree.js` hands every tree it
reads to `showFolderPaths` (`js/search-results/folder-paths.js`). So **whatever changes a path must lead to a read of the
tree**, and a move of assets writes the destination on their cells first (`setFolderOf`).

A cell can stay behind until the next tree read or search, which is accepted: after a change in another tab or by
another account, and after an op on a whole search that ends over other results.

## Location row

Each cell has its asset's Locations (`includes/location_row`), in every view, in **Path order** (`docs/organizing.md`).
The rows are read again only after the account's own changes (`js/search-results/location-rows.js`):

- After an add to or a removal from a Location, `afterChange` needs `only: LOCATIONS`. Any other change that names its
  assets reads no Location row.
- A change of a Location's or a Category's name or place calls `reloadLocationRows()`, which reads every loaded cell's.

A change made in another tab or by another account shows at the next search, which is accepted.

## The badge of an External asset

The thumbnail of an External asset has an eye (`includes/external_badge`), slashed while the original cannot be read.
Its path row has the External folder's icon, slashed for the directory alone.

- One class, `unavailable`, slashes either and says it to a screen reader. A script toggles that and nothing else.
- A paused External folder slashes nothing, even where its directory is away: nobody looks at it.
- The folder tree knows nothing of single files. A cell whose own file was gone says so (`data-is-original-gone`), and
  its badge stays slashed until the next search.
- Tell an External asset by `isExternalAsset` (`cells.js`). One with no cell in the grid cannot be told.

## The badge of a Stack

The cell of a Stack's primary has the number of its assets (`includes/stack_badge`), which `setStackSize`
(`js/search-results/stack-badges.js`) changes. The Selection reads it from the thumbnail's `data-stack-size`.

- An asset that is shown although a Stack hides it elsewhere has no badge: it stands for nobody else.
- After a Stack the cells of the assets it hides leave, and after an Unstack the search runs again (**Stacks in the
  results**, `docs/search.md`).

## Group headers

A grouped grid opens each day, Location or Sequence with a `.result-group` header (`htmx/results_grid_grouped`). A group
owns no element: its cells are the header's following siblings up to the next header, so that a page can continue a
group with no header of its own. Walk siblings to find a cell's header or a header's cells, and expect them pages apart.

- `.count` is the number of the group's matches on every page, loaded or not. `js/search-results/date-groups.js` is the
  one place that changes a header. One with no loaded cell and a count above zero stays, for the pages to come.
- The total counts assets and the headers count cells. Under a Location grouping an asset that leaves lowers the header
  of each of its cells, and the total once.
- A Sequence can have two headers in the grid (**Group by Sequence**, `docs/search.md`), so what changes a Sequence's
  header changes every one.
- Give a header no `data-asset-id`, `img` or `.metadata`, which keeps it out of selection, drags, lazy loading and the
  metadata fields.
- The weaker matches of a Describe search open under a `.result-group.weaker-matches`, which has no checkbox and counts
  every cell after it (**Weaker matches**, **Sorted or grouped**, `docs/search.md`). On a grouped grid a cell there
  leaves two counts, and a day can have a header above the line and one below.
- Never cancel a checkbox's click to set its state yourself. The browser restores a cancelled checkbox after Alpine's
  effects have run, so a `@click.prevent` box shows the state before the click. Act on `change`, then paint.

## Box selection

`js/search-results/box-selection.js` commits a box to the Selection only on release. The vendored Viselect owns the
gesture and knows nothing of the Selection.

- With Shift held a drag is always a box, also from a thumbnail, so anything in the grid that can be dragged declines a
  drag with Shift, as `js/dragdrop/assets.js` does.
- The controller works around how Viselect 3.9.0 recomputes and scrolls. Read its comments before upgrading the library.

## Map view

`layout=map` renders `htmx/map_view` in place of `#assets`, and `js/map/map-view.js` hydrates `#map`. Each settled move
asks for the aggregates of its viewport at its zoom (**Map**, `docs/organizing.md`).

One map exists at a time. The results hydrator disposes of it for every fragment of the page's own pane, map or not, and
what awaits the map libraries checks afterwards that its element is still on the page.

## Crowded-pin panel

`openMapPanel({ bbox })` (`js/map/map-panel.js`) runs a plain grid search into `#mapPanelContent`, over a map that keeps
its layout and plots the whole search.

- The panel's results reset the Selection and set the panel's count. They leave the map, the main total and the viewed
  scope in place, and have no box selection.
- Scope DOM lookups to the fragment, since the panel renders hidden copies of the title and the toolbar.
- `#viewSettingsActions` is still a preserved host there, so htmx can move the main toolbar's View control into the
  hidden toolbar.
- The main toolbar acts on picked panel assets. With nothing picked, the Triage sort takes the whole visible search,
  since `shownParams()` omits the panel's `bbox`.
- Pass the panel as the request's `source`, or the URL says grid and a reload does not reopen the panel
  (`js/listeners/map.js`).
