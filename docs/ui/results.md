# Search results: the grid, its title and the map

What a search puts in `#content`: the results title, the toolbar, Triage's row, the grid with its cells and group
headers, and the map with its crowded-pin panel. Read it before changing any of them, or any code that adds, removes or
rewrites a cell.

Paths such as `js/map/map-view.js` and `css/includes/search_results.css` are under `altitude/static/`, templates such as
`includes/search_results` and `htmx/result_cell` under `altitude/views/`. The search is in [search.md](../search.md),
its parameters in [search-panel.md](search-panel.md), the server's side of Triage and of the map in
[organizing.md](../organizing.md), and the stores, the Selection and the events in [wiring.md](wiring.md).

## Do

- **Take an asset's cells off the grid with `removeAssetsFromGrid(assetIds)` (`js/search-results/cell-removal.js`),
  never with `remove()`.** It lowers the group headers' counts while the cell is still there to find them from, hands on
  the next page's cursor, takes the asset out of the Selection and the total, and searches again once nothing is left.
  Code that has to remove a cell for another reason does it inside `keepingCursor`
  (`js/search-results/infinite-scroll.js`), or the grid loads no further page, and calls the Selection store's
  `noteGridChange()` after.
- **Reach an asset's cells through `js/search-results/cells.js`, and change every one.** Under a Location grouping an
  asset has a cell per Location, so a lookup by element ID finds one of them or none.
- **Change the height of loaded cells only inside `keepingGridViewport`** (`js/search-results/page-window.js`).
  `#assets` has `overflow-anchor: none`, so the browser keeps nothing on screen in place.
- **Say which assets a change touched.** What changes an asset's Locations, or a triaged asset's folder, people or Date
  Taken, passes its `assetIds` to `afterChange` (`js/assets/after-change.js`), which reads their rows again
  (**TODO row**, **Location row**).
- **Render every scope's title through `includes/results_title`**, and have a new scope join its four places at once
  (**Results title**).
- **Give the crowded-pin panel's fragment no `hx-preserve` host.** htmx finds the page's element by its ID and moves it
  into whichever fragment holds a host of that ID, and in the panel it is out of sight (**Crowded-pin panel**).
- **Leave an image that does not load to `js/common/failed-images.js`**, with no `error` handler that hides or replaces
  it (**Files that cannot be reached**).
- **Measure whatever sticks above the grid** in `js/search-results/sticky-offsets.js` (**What sticks above the grid**).
- **Change both halves of what the client repeats of the server's** (**Written on both sides**). No test compares them.
- **Write a name into a cell as text** (`textContent`), since a folder's or a Location's name can hold markup.
- **Keep `row-refresh.js` and `metadata-fields.js` free of the DOM.** `scripts/test-js/triage-todos.test.mjs` runs them
  under Node with no page to stand in.

## The results fragment

The main results fragment replaces `#content` and owns a new `#assets` on each search. Bind grid
behaviors through `js/fragments/search-results.js` and release state tied to the old element on replacement.
The visible search comes from the fragment's `data-results-*` attributes.
[The search on show](search-panel.md#the-search-on-show) covers the difference between visible and pending parameters.

A continuation inserts cells and headers into the current grid without replacing the results fragment.
Listen on `#assets` for `htmx:after:settle` and use `detail.newContent` for the inserted nodes.

### Written on both sides

| What | Server | Client |
|---|---|---|
| A group's count in words | `Util.humanReadableItemCount` | `itemCountText`, `js/search-results/date-groups.js` |
| The separator of a path | `NamedPath.SEPARATOR` | `Const.pathSeparator` |
| The most assets one request for TODO or Location rows names | `Const.Search.MAX_ROW_ASSETS` | `Const.search.maxRowAssets` |
| The text and the parts of a folder path row | `includes/folder_path_row` | `writeRow`, `js/search-results/folder-paths.js` |
| When an External asset's eyes are slashed | `UnreadableOriginals` | `writeEyes`, `js/search-results/folder-paths.js` |

The size of a map cell is another (**Map**, `docs/organizing.md`), and the search's own are in **Copies of server
rules** (`docs/ui/search-panel.md`).

## Infinite scroll + lazy load

Three modules under `js/search-results/` share this, and their head comments hold the mechanics: `infinite-scroll.js`,
`page-window.js` and `lazy-images.js`. The hydrator binds them in that order, so a page's repeated cells are gone before
the window counts and folds.

- **One element carries the cursor** of the next page (`data-app-search-after`): the last cell by position, or the
  header of the last group once its loaded cells have all left while it has more beyond them. `loadNextPage(cellEl)`
  finds it from the last cell, and shares a request in flight, so the scroll and Asset detail's walk never ask for a
  page twice.
- A page that fails is not asked for again, as its element gave up the cursor when it asked. No visible control is
  behind the request, so the snackbar's report is all the user gets.
- A continuation sends the layout and the grouping its own fragment was rendered with (`renderedGridParamsOf`), never
  the store's: the crowded-pin panel's grid is a plain one while the store says map.
- An appended page shows no asset twice: a cell the grid already holds is dropped as it lands, and no count changes,
  since the total and the headers hold the server's numbers of matches. A page reloaded into a spacer may overlap the
  one below.
- The grid's children are cells, group headers and page spacers, and a spacer can stand between two loaded pages. It has
  no `.cell` class, `data-asset-id`, `img` or `.metadata`, so a search by those passes over it. A walk over siblings
  meets it, and reloads it where it needs what it stands for (**Detail navigation**, `docs/ui/detail.md`).
- A thumbnail that lazy loading released keeps its rendered size as an inline `width` and `height`, also once it is
  back, because box selection hit-tests it. Code that sizes such an image sets both and puts both back, as the asset
  drag does.

## Files that cannot be reached

While the Library is Unreachable (**Object stores**, `docs/runtime.md`), one notice says so and each image that does not
load is a grey tile. Both go again without a reload.

- **The notice** (`includes/files_unreachable`) stands between the nav and `main`, outside `#content`, which each search
  replaces. The page is rendered with it, hidden unless the Library is Unreachable, and `js/listeners/library-files.js`
  shows and hides it by the progress feed. A Library on This server has none, and a Guest, who has no feed, sees a
  change at the next load.
- **The reason is an Admin's alone**, and the feed does not carry it. An Admin's notice reads it from a route with an
  Admin's gate as it shows, then every 30 seconds while it shows, as the checks run after the first minute of an outage,
  since an outage that began as one that may pass can turn into one that somebody has to put right. The notice is a live
  region that tells only what is new in it (`aria-atomic="false"`), and the reason is morphed in, so a screen reader
  does not hear one again that has not changed. Where another server uses the files, the reason has the button that
  opens the dialog to take them over (`htmx/take_over_files_dialog`), on the Import page too. Its success opens the
  Library anew.
- **The grey tile** is for each image of `/content/` on every page: grid, People, map, Curation, Asset detail, the
  search panel. One listener marks an image that failed (`data-app-image-failed`), and one rule in `core.css` draws the
  tile. It has the size of the image: that of its own rule, else `--preview-box` or `--face-box`, so a container of Face
  crops that sizes none sets `--face-box`. The `<img>` keeps its `src` and `alt`, so its name, clicks, drags and
  selection are as ever.
- A tile does not ask why the image failed, so one whose file is missing is grey as well. A page can also meet an outage
  before it is told of it, or, as a Guest's, without being told.
- **A Preview that is still to be made after a Server restore** (`Asset.needsPreview`), the edited one of an edited
  asset included, has an hourglass on its tile in the grid, in place of the play badge. CSS shows it only on a tile, as
  the Preview may have been made since the search. It takes no pointer, so clicks and drags reach the image. Once made,
  the Preview shows at the next load: only a Library on This server has such assets, and there no failed image is
  requested again.
- **Once the files can be reached, the failed images on the page are requested again**, each once and six at a time
  (`allowReloads`), and Asset detail shows its asset again if the server answered 503 for its media. "Not checked" is no
  outage: it shows no notice, and the images that failed meanwhile are requested as the Library becomes Reachable.
- **An image that fails while the Library is Reachable is requested once more**, 5 seconds later, as the Object store
  may have had too many requests. One that fails again stays grey until an outage has come and gone.
- **A new connection of the feed is no reason to request anything**, as each return to the tab makes one. But an image
  that failed while the feed was cut or the tab hidden may have met an outage that the page was not told of, so the
  first message that says "reachable" has it requested. On This server none of this runs.

## Results title

The glossary's Results title is one block for every scope: `includes/results_title` around
`includes/results_title_inner`, which gives each its kind's icon, the way back and a subtitle or a filtered search's
chips. The store's rules keep the scopes exclusive, but for what the advanced search panel combines, which is a filtered
search (**Search parameters**, `docs/ui/search-panel.md`).

A new scope joins, in one change:

1. the title's branches in `includes/search_results`;
2. `scopeIcon` there, which the empty state shows too;
3. `isNarrowed` in `SearchResultsController`, by which Triage's row and the empty state go;
4. the places of the `searchParams` store (`PLACES`, `CLEARS`).

**The way back** is the × (`.clear-scope`), a search trigger with an empty `personId`. A place set to nothing clears
every other place, the panel's filters, the map area and the Search text, and keeps the view, the sort, the grouping and
the layout. It names no folder, since in the Trash a trigger with a `folderId`, even an empty one, does nothing.

**A Person's title** is rendered by `htmx/person`. `#person` is the block itself, the drop zone of a merge
(`js/dragdrop/people.js`) and the target of Hide, Show and Discard, whose routes answer `htmx/person_inner`. Which of
those buttons shows follows the Person's number of Faces, so what changes a Person's name or Faces from elsewhere calls
`reloadPersonTitle` (`js/search-results/person-title.js`). It does nothing unless the title is that Person's. For a holder
of Edit metadata the name is a button that opens Rename person, the People tab's popover dialog, anchored to it. For a
holder of Organize the cover is a button that opens Change cover image, and Discard asks first, in a popover dialog that
the title holds as a `<template>` (`htmx/discard_person_dialog`). Under the name, a `.status-chip` says to every account
that the Person is hidden or discarded, before the buttons. The title paints a gradient of its own over the pane's
background.

**A Person's merge suggestions** (**Merge suggestions**, `docs/faces.md`) are a panel between the title and the toolbar,
for a holder of Organize, in the grid of Browse and Triage. It is not sticky.

- Its host in `includes/search_results` is empty until the component (`js/alpine/components/merge-suggestions.js`) has
  read `htmx/merge_suggestions`, so the photos never wait for it. The host's ID carries the Person's, and `hx-preserve`
  keeps it, with the suggestion shown, through a change of sort or grouping.
- The partial holds every suggestion, and the component shows one. Each answer, Undo or change of a Person, their cover
  included, reads the partial again.
- In a scrolled pane the panel changes its height through `keepingGridViewport`, so the photos on screen stay in place.
- After "Not the same person" the focus goes to the same button of the next suggestion, or with none left to the results
  pane. An Undo pressed once another page is shown forgets the answer and changes nothing there.

**A folder's title** is its path, each folder above a search trigger. The root folder has none, as it is the whole
Library. In an External folder the icon has that one's eye (`includes/scope_icon`), as have the folder's chip and the
empty state's icon, and all three follow each folder tree the page reads (`writeScopeEyes`).

### A filtered search's chips

A filtered search (`SearchResultsController.isFiltered`) is titled "Search results" over a chip per filter
(`includes/search_filter_chips`), in the order of the panel's fields, then Edit, which opens the panel on the search.

- **The chips are the state.** Each carries its parameters as `data-app-filter-<param>`, and a × searches by what the
  other chips name (`js/search-results/filtered-title.js`), not by the store. So a second × before the first search
  answers removes both. A filter with no chip goes with the first × (**A new parameter on the client**,
  `docs/ui/search-panel.md`).
- An ID that names nothing in the Library matches nothing, has no chip, and goes the same way.
- One scope left alone is that scope's search, with its title. A description left alone is still a filtered search.
- A Person's chip shows the name and the cover that the search found, and there is no `#person` to read again. A rename
  therefore runs the search again (`searchAgainForPersonChip`), after a Face correction once Asset detail closes
  (**Detail panel**, `docs/ui/detail.md`).

### What sticks above the grid

The title, the toolbar (`#searchControl`) and Triage's row (`#triageRow`) stick one under the other, and the group
headers under them all. None has a fixed height, as paths, buttons and text wrap and the row's content loads after it.
So `sticky-offsets.js` measures them and writes the offsets on the fragment:

| Property | It is | Whose `top` |
|---|---|---|
| `--results-title-height` | the title's height, 0 without one | the toolbar |
| `--results-toolbar-bottom` | the title and the toolbar | Triage's row |
| `--results-sticky-height` | all that sticks | the group headers |

Something new in that stack is observed there and added to the offsets of what comes under it. It paints the pane's
background (`--view-tint` over `--theme-neutral-2`) and spaces itself with padding: the grid shows through a margin. A
fractional height counts rounded down, or the grid shows in a gap above the headers.

### The toolbar

The total and Select all are at its left edge and the view controls (the layout toggle, View, Group, Sort) at its right,
with Empty Trash after them in the Trash. On the center of the room between stand the actions: in Triage its own two, the
sort button and Curate all, then the Batch ops.

- An empty grid has no toolbar, in any view: the server leaves `#searchControl` out (`hasToolbar`,
  `includes/search_results`). An empty map keeps it, as its layout toggle leads back to the grid. A control needed
  over an empty grid goes in the empty state too, as the map area's chip does.
- **Select all** stands for the whole search the total counts, on the map too, and never for the area of an open
  crowded-pin panel. Over a description there is none.
- Select all hides in its place (`.invisible`), never by `x-show`. The actions after it would jump, and so would the Batch
  ops' copy in the footer, which is anchored to them.
- Curate all opens Curation on the whole queue, so narrowed results (**Triage's row**) have none.

**In a narrow pane words give way to icons**, in steps: the view controls', the Batch ops', then those of the total and the
Triage actions. `js/search-results/toolbar-steps.js` has the widths, and the observer of `sticky-offsets.js` lists the
steps in force on the body (`data-toolbar-shrunk`). They go by the pane's width, which the explorer's divider and Dock side
change with the window's unchanged, and are on the body for the Batch ops' copy in the footer, which shrinks with its twin.

- A new button has an icon, its words in a `.label` and in its `title`, and a `.short` with `aria-hidden` for what
  must still show, such as a count. The hidden words still name it, so it needs no `aria-label`.
- A control added or widened means measuring the widths again.

### Triage's row

`#triageRow` follows the toolbar in Triage alone, outside `#searchControl`.

| Results | The row |
|---|---|
| The whole of Triage, empty or not | The Triage summary |
| Narrowed (`isNarrowed`: anything the title names, or a map area) | The Triage-only notice |
| Narrowed and empty, on the grid | No row: the empty state takes its place |

The summary counts all of Triage, so it may not stand over results that are not all of it. A sort, a grouping and the map
layout narrow nothing. The map keeps its row even when it plots
nothing, as an empty map is the answer. The notice's link is the store's `allResultsQueryString()`, so it carries every
filter of the search.

**The sort button** (`#sortOutOfTriage`, "Move … out of Triage"), in the toolbar, is worded and hidden by the `sortOutOfTriage`
component. It sorts picked assets on the click, with no confirmation; the message then has an Undo button. With none
picked, so after Select all too, it offers everything the results hold but the Exclusions, and asks for the **Sort
dialog** (`docs/ui/batch-ops.md`).

Its press changes what the next press would do: once the picked assets are sorted, the same button offers the whole
results. A control like that needs the guards this one has, each for a press the others let through:

- The later clicks of a double click are dropped (`event.detail > 1`).
- The repeats of a held key are cancelled on `keydown` (`dropRepeat`, `js/common/held-key.js`), since a key's click does
  not say that it is one.
- The listener ignores every press until the first request has settled, failed or not (`sortingPicked`,
  `js/listeners/triage.js`).

### Results that find nothing

Empty results on the grid show the empty state (`#emptyResults`, the glossary's Empty state) in `#assets`, but for the
whole of Triage, whose summary says it. `removeAssetsFromGrid` searches again when the last match leaves, so the server
renders this state after a sort or a recycle too. No script builds it.

- Over a map area it holds the chip that clears it (`#bboxScope`), as there is no toolbar to.
- Its link, if any, is offered where `foundWithTriaged` says that the same search with the triaged assets shown finds
  some: in Triage in a new tab, in Browse in place (**Triage summary and empty Triage results**, `docs/organizing.md`).
- It is searched again by itself once there is something to find, such as the first photos of a new External folder
  (`searchOnceFilled`, `js/search-results/empty-results.js`). Each folder tree the page reads tells, so nothing is asked
  for it, and only for the whole Library or one folder in Browse, which is all the tree counts. Results that hold
  anything are never searched again unasked: a search takes the place, the Selection and the scroll of whoever looks at
  them.

## Triage summary

`#triageSummary` hosts the Triage summary (`htmx/triage_summary`; its counts: **Triage summary and empty Triage
results**, `docs/organizing.md`). The host is `hx-preserve`, so it loads once, and a sort, a grouping or another layout
asks for nothing. Narrowed results render no host (**Triage's row**), which drops it, and the next search of the whole
of Triage loads it anew.

- It is reloaded with the TODO rows, since whatever changes a count can change a row: by `afterChange` after a change to
  assets or a deleted Location, and by the listener of `peopleChanged` (`js/listeners/triage.js`) after a change of a
  Person or a Face correction.
- It is no live region: the snackbar has said the change already, and each reload would read out every sentence again.

## TODO row

In Triage a cell's metadata opens with the asset's TODO row (`includes/todo_row`), a badge per Triage to-do. An asset
with none has no row, and Browse and the Trash render none. The server renders the rows with each page and answers them
anew on demand from the same partial (**TODO rows**, `docs/organizing.md`), so no script builds one.

The rows read again follow from what a change tells `afterChange` (`js/assets/after-change.js`): those of the assets it
names, every loaded cell's where it names none, and none where the search runs again or album memberships alone changed
(`only: ALBUMS`). An empty list reads none, so a change that does not know its assets leaves `assetIds` out. A change
asks only after its write has answered, so that the read sees it.

- The rows are read with the host of the summary or without it, so also in a Triage subset. A to-do fixed there leaves
  the cell in the grid without its badge, since the results are not searched again.
- While the "Triage To-dos" switch is off nothing is read. Turning it on reads every loaded cell's rows.

A new to-do (**Triage summary and empty Triage results**, `docs/organizing.md`) also needs a color and two lightness
steps for its badge in `css/includes/search_results.css`, whose comment says how the steps are measured. Measure them
again when a to-do's color, `--theme-secondary`, `--theme-neutral-2` or Triage's stripes change, or the names can fall
under AA's contrast.

## Metadata field visibility

The fields shown are the reactive set `gridMetadataFields`. One effect per grid mirrors it as `show-<field>` classes on
`#assets` (`js/search-results/metadata-visibility.js`), and the stylesheet does the rest. So there is no work per cell,
and nothing to apply to a page that lands. Change the set with `window.ctx.addGridMetadataField(name)` and
`removeGridMetadataField(name)`, which also keep it in `localStorage`.

A new field is:

1. a `div` in the `.metadata` of `htmx/result_cell`, its class the field's name;
2. a switch of that name in `htmx/view_settings_dialog`;
3. its class in both lists of rules in `css/includes/search_results.css`: the one that opens every cell's strip, and the
   one that shows the row.

A field that some assets have nothing to show for opens only the strips that hold its row, by a rule of its own
(`:has(…)`), as the TODO row's, the folder path's and the Location row's do. In the shared list it would leave empty
strips.

Fields start off, but for the TODO row's, which is on until turned off. It is kept as an opt-out under a key of its own
(`Const.localStore.hideTriageTodos`, `js/search-results/metadata-fields.js`), so a list saved before the field existed
does not hide it.

## Folder path row

Each cell has the path of its asset's folder (`includes/folder_path_row`), in every view. In the Trash it is the folder
that a restore puts the asset back in. The server renders it with the page (**Folder paths**, `docs/search.md`), whether
or not the field is shown. An asset in no folder or at the top level has the row too, empty and `hidden`, so a script
only fills a row and never builds one.

After that the rows follow the folder tree with no request of their own. `js/common/folder-tree.js` hands every tree it
reads, unless a later read has overtaken it, to `showFolderPaths` (`js/search-results/folder-paths.js`), whichever
explorer tab is on show. So whatever changes a path must lead to a read of the tree:

- A rename or a move of a folder reloads the tree anyway.
- A move of assets writes the destination on their cells first (`setFolderOf`) and refreshes the counts after. The tree
  read for the counts then finds each cell's path by its `data-folder-id`.
- A folder that the tree leaves out, such as a deleted one or a Triaged one that Browse hides, leaves its cells as they
  are.

Some cells stay behind until the next tree read or search, which is accepted: a folder renamed in another tab or by
another account, results rendered before a rename that land after the tree read following it, and an asset moved
elsewhere, or by an op on a whole search that ends over other results, whose cell keeps its old `data-folder-id`.

## Location row

Each cell has its asset's Locations (`includes/location_row`), in every view: their names in **Path order**
(`docs/organizing.md`) on one line, cut with an ellipsis, and in the title each with its Category. The server renders
the row with the page (`SearchResultsController.locationsOf`), whether or not the field is shown. An asset in no
Location has the row too, empty and `hidden`, so a script only replaces a row and never builds one.

After the account's own changes the rows are read again (`js/search-results/location-rows.js`) from a route that
answers the same partial:

- `afterChange` reads those of the assets that an add to or a removal from a Location names (`only: LOCATIONS`), and
  every loaded cell's after a change that names no asset (**TODO row**). A change that names its assets and changes no
  Location, such as a move, reads none.
- A Location's rename, move or delete, or a Category's rename or delete, reads every loaded cell's.
- Turning the "Location" switch on reads every loaded cell's, as nothing is read while it is off.

Only a member reads them, as the route refuses a Guest, who changes no Location. A change made in another tab or by
another account shows at the next search, which is accepted.

## The badge of an External asset

The thumbnail of an External asset has an eye (`includes/external_badge`), slashed while the original cannot be read.
Its path row has the External folder's icon, slashed for the directory alone.

- One class, `unavailable`, slashes either, and what a screen reader hears of it (`.away`) follows the class. A script
  toggles that and nothing else.
- A paused External folder slashes nothing, even where its directory is away: nobody looks at it.
- The server says both with each page. After that `writeEyes` follows the folder tree, which has the status of each
  External folder and knows nothing of single files. A cell whose own file was gone says so (`data-is-original-gone`),
  and its badge stays slashed until the next search.
- A cell of an External asset has `data-is-external`, by which scripts tell one (`isExternalAsset`, `cells.js`). An
  asset with no cell in the grid cannot be told.

## The badge of a Stack

The cell of a Stack's primary has a badge with the number of its assets (`includes/stack_badge`), to the right of the
eye where it has both. The thumbnail has the number as `data-stack-size`, which the Selection reads.

- The sizes of a page come from one read (`SearchResultsController.stackSizesOf`). An asset that is shown although a
  Stack hides it elsewhere has no badge: it stands for nobody else.
- The badge is always rendered, `hidden` with no Stack. A script only fills it, by `setStackSize`
  (`js/search-results/stack-badges.js`).
- Which assets have a cell is the search's (**Stacks in the results**, `docs/search.md`). So after a Stack the cells of
  the assets it hides leave, and after an Unstack the search runs again.

## Group headers

A grouped grid opens each day, Location or Sequence with a `.result-group` header (`htmx/results_grid_grouped`). A group
owns no element: its cells are the header's following siblings up to the next header, so that a page can continue a
group with no header of its own. Walk siblings to find a cell's header or a header's cells, and expect them pages apart.

- `.count` is the number of the group's matches on every page, loaded or not, and `data-count` holds it.
  `js/search-results/date-groups.js` is the one place that changes a header. It takes one off before a cell leaves, and
  removes the header at zero. A header with no loaded cell and a count above zero stays, for the pages to come.
- The total counts assets and the headers count cells. Under a Location grouping an asset that leaves lowers the header
  of each of its cells, and the total once.
- A Sequence can have two headers in the grid (**Group by Sequence**, `docs/search.md`), so what changes a Sequence's
  header changes every one.
- A header has no `data-asset-id`, `img` or `.metadata`, which keeps it out of selection, drags, lazy loading and the
  metadata fields.

The weaker matches of a Describe search open under a header of their own (`includes/weaker_matches_header`; **Weaker
matches** and **Sorted or grouped**, `docs/search.md`). It is a `.result-group` too, marked `weaker-matches`, so it
sticks and the page window keeps it. It has no checkbox and counts every cell after it. On a grouped grid the weaker
groups follow under headers of their own, so a cell there leaves two counts, and a day can have a header above the line
and one below.

The checkbox (`js/alpine/components/date-group-selectable.js`) selects the group's loaded cells and asks for no page.
After Select all the cells not loaded count as selected too.

- It repaints with no listener, off the Selection and the `gridVersion` that `noteGridChange()` bumps.
- Never cancel a checkbox's click to set its state yourself. The browser restores a cancelled checkbox after Alpine's
  effects have run, so a `@click.prevent` box shows the state before the click. Act on `change`, then paint.

## Box selection

Dragging a rectangle over the grid selects the thumbnails it touches (`js/search-results/box-selection.js`). The
vendored Viselect owns the gesture and knows nothing of the Selection. Nothing changes until the release, which goes
through the `selectedAssets` store alone (`commitBox`). The keys held as the button goes down say what it does: replace,
add, or after Select all exclude (the module's comment).

- With Shift held a drag is always a box, also from a thumbnail, so anything in the grid that can be dragged declines a
  drag with Shift, as `js/dragdrop/assets.js` does.
- The excluding box only marks, where a click with the same keys toggles, so boxes may overlap.
- The controller works around how Viselect 3.9.0 recomputes and scrolls. Read its comments before upgrading the library.

## Map view

`layout=map` renders `htmx/map_view` in place of `#assets`. A search with a description has no map. `js/map/map-view.js`
hydrates `#map`.

- The browser never receives a result set, which can be millions of assets. Each settled move asks for the aggregates of
  its viewport at its zoom (**Map**, `docs/organizing.md`). It asks for the search the map plots (`shownQueryString`),
  not the store's, which can hold a newer search that the server refuses a map, such as one with a description.
- One map exists at a time. The results hydrator disposes of it for every fragment of the page's own pane, map or not.
  What awaits the map libraries checks afterwards that its element is still on the page.
- A crowded pin that no zoom can split opens the panel for the union of its cells' extents. A cell's assets can lie
  anywhere in it, so the client works the extent out by the server's cell size.
- `js/map/map-state.js` remembers the center and the zoom per scope, for a re-render, a trip to the grid or a reload. A
  scope is what `SCOPE_PARAMS` names. A new filter that makes another search joins that list, or the map opens where the
  search before was looked at. The triage filter is left out, so its switch keeps the view.

## Crowded-pin panel

`openMapPanel({ bbox })` runs a plain grid search into `#mapPanelContent` using a transient layout
override. The map underneath keeps its layout and plots the whole search. The panel's cursor requests
must use its rendered grid layout. [Infinite scroll + lazy load](#infinite-scroll--lazy-load) covers
the cursor contract.

- The results hydrator resets the Selection and updates the panel count, leaving the map, main total and
  viewed scope in place. The grid in the panel supports Selection and stepping in Asset detail. Box
  selection belongs to the main results pane.
- Scope DOM lookups to the fragment, since the panel renders hidden copies of the title and toolbar.
  Keep preserved hosts out of the panel. The Triage summary already follows this rule.
  `#viewSettingsActions` is still rendered here, so htmx can move the main toolbar's View control into
  the hidden panel toolbar.
- The main toolbar acts on picked panel assets. With nothing picked, the Triage sort applies to the
  whole visible search, since `shownParams()` omits the panel's `bbox`.
- The server replies with a URL for the grid layout. Pass the panel as the request source so
  `js/listeners/map.js` restores `layout=map` in the URL. This lets a reload reopen the same panel.
  Closing runs a search that clears `bbox`.
