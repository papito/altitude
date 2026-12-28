# Search parameters and the advanced search panel

How the page asks for results: the store that holds the search, the function that sends it, the controls that start one,
and the panel that combines filters. The server's side is in [search.md](../search.md), what the results show in
[results.md](results.md). Scripts (`js/…`) are under `altitude/static/`, templates (`htmx/…`, `includes/…`) under
`altitude/views/`.

## Do

- **Send every search of the results through `runSearch`** (`js/search-results/search.js`), with only the parameter you
  know: the `searchParams` store supplies the rest. Never build a URL for `/htmx/search/r/:repoId`. Any other URL that
  carries the search takes the store's `toQueryString` (a navigation to Browse, a link to a new tab), or where it asks
  about the results on show, as the map's cells do, its `shownQueryString`.
- **Never read the search from the page's URL.** The store reads it once, as the page loads. From then on the URL is a
  bookmark of the store.
- **Act on what is on show by `shownParams()`**, never by the rest of the store, which may hold a later search. This is
  for whatever acts on everything the results' total counts (**The search on show**).
- **Make a control that searches a trigger** (`data-app-search`), not a click handler, and call `bindSearchTriggers` on
  rows that a script builds after their fragment was hydrated (**Search triggers**).
- **Take a searched ID that is gone out with `replaceId`.** `runSearch({ params })` would clear every other filter.
- **Keep what one request alone needs in `transient`**, such as a cursor. Whatever is in `params` stays in the store.
- **Ask for triaged assets for a member alone**, through `context.seesTriaged()` or `context.triagedVals()`. A Guest's
  request with `triaged=true` is a 403.
- **Pass `triaged` in `params` only for the user's own choice**, since the browser then remembers it
  (**The triage filter**).
- **Give each filter of the panel one field under its parameter's name**, holding the value that a search takes. The
  form's entries are the search, and of two fields with one name only the last counts, so a list is one value separated
  by commas. A field that is a component also follows **A field of the panel**.
- **Change a server rule and the client's copy of it together** (**Copies of server rules**).
- **Report a server-side change by an event and let a script search.** A route that redirected to a search URL would
  drop what the store holds.
- **Keep `js/stores/search-params.js` free of the DOM and of Alpine.** The tests under `scripts/test-js/` load it in Node
  with stand-ins for the two storages alone.

## Search parameters

`js/stores/search-params.js` holds every parameter (`DEFAULTS`) and every rule for combining them.

| What changed | Call | The other parameters |
|---|---|---|
| The one thing a control knows | `runSearch({ params })` | Cleared as `CLEARS` says |
| All of the panel's filters, or a chip taken away | `searchByFilters(filters)` (`js/search-results/search-panel.js`) | A filter left out is cleared, and so are the album and the Triage subset, which only a chip names. The map area is always cleared |
| A Person was merged, or a Person, Location or folder is gone | `replaceId(param, fromId, toId)`, then `runSearch()` | Kept, but for the map area |
| Everything the results hold | `searchAgain()` | Those of the search on show |

- **A place clears the other places** (`PLACES`, `CLEARS`), and so does a place set to nothing. A control with one empty
  value, such as the Results title's ×, thus leads back to the whole view.
- **No control checks for a combination the server refuses**: the store settles it, as it is seeded and after every
  change (`withoutRefusedCombinations`).
- **A control in the results toolbar reads the fragment's values, never the store's.** `includes/search_results` renders
  it from the search the server ran.
- **A grouping's option names both `groupBy` and `groupDirection`.** One with a fixed order (Location, Sequence) gives an
  empty direction, or the one left by the last grouping goes along and the server refuses it.
- **Ask `showsMap()`, not `layout`.** The store keeps `map` beside a description, which is shown on the grid. How the
  results on show were rendered is the fragment's `data-results-layout`.

### The search on show

The store changes before the request goes out, so a pending, failed or dropped request leaves its parameters ahead of the
visible results. The main results hydrator records the query they answer (`data-results-request`) together with the
total. Continuations, reloaded grid pages and crowded-pin results leave that pair alone.

- Refresh the visible results with `searchAgain()`, so that a newer failed search does not take their place.
- Asynchronous work that depends on the visible search captures `shownParams()` at the start, and uses `shows(search)`
  and `isSearchOut()` to check whether its result can still be applied.

### The triage filter

`triaged` says whether Browse shows the triaged assets beside the sorted ones. No other view has it, nor a Guest, nor a
Library with Triage off. The server leaves triaged assets out where a request says nothing, but the "Show triaged items"
switch starts on. So a member's store always holds `true` or `false` in Browse, and every request says which.

| The filter comes from | It lasts |
|---|---|
| The user's choice, passed to `merge`: the switch, or the empty state's "Show triaged items" | In `localStorage`, for every tab that follows the browser, as this tab does from then on |
| The URL of the tab's first page | In `sessionStorage`, as this tab's own, through every place, view and reload |
| The URL of a later page, or the panel's **Search in** pick | For its search alone: until a change looks somewhere else (a name in `CLEARS`) or a chip's × takes the last filter. The tab's own choice then comes back, else the browser's |

A link that opens Browse in a new tab with `triaged=true` must have no opener (`target="_blank"` implies `noopener`). A
tab with an opener starts with a copy of this tab's `sessionStorage`, and so with its choice.

### Search triggers

```html
<button data-app-search="click" data-app-search-group-by="dateTaken" data-app-search-group-direction="desc">
<button data-app-search="click" data-app-search-bbox="">          <!-- an empty value clears the parameter -->
```

`routeOf` (`js/search-results/search-triggers.js`) alone decides whether a trigger searches in the view it is in, so
markup carries no rule of its own. A direct call of `runSearch` is not routed: its caller decides.

### The quick search field

`#searchForm` is in the nav of every page, and `js/search-results/search-input.js` binds it on the main page alone. On
the other pages the form's own GET opens Browse, so it must keep working with no script.

### A new parameter on the client

The server comes first (**A new search parameter**, `docs/search.md`). Then, in `js/stores/search-params.js`:

1. Add it to `DEFAULTS` at its place in the order, `null` for "no opinion", and to the table that checks its value:
   `NUMBER_RANGES`, `ALLOWED_VALUES`, `TEXT_LENGTHS`, `DATE_PARAMS` or `ID_LISTS`.
2. Decide what clears it. A place joins `PLACES` and gets a row in `CLEARS`. A filter that every new place clears joins
   `PANEL_FILTERS`. `showsWholeFolder` misses one that narrows and is in neither, and takes its empty results for a
   folder that has filled since.
3. Where the server refuses it beside another parameter, settle the pair in `withoutRefusedCombinations`.
4. A filter of the panel joins `countSearchFilters`, and `hasPanelFilter` too unless the server takes it beside an album
   or a Triage subset, as it does `fieldValues` alone. The filter gets its field in `htmx/search_panel` and its
   chip in `includes/search_filter_chips`, with the parameter as `data-app-filter-<param>`: the × of any chip searches by
   what the other chips name, so a filter with no chip is lost at the first ×.
5. A filter that changes what the map plots joins `SCOPE_PARAMS` (`js/map/map-state.js`), or the map opens where the
   last search left it.
6. Cover it in `scripts/test-js/search-params.test.mjs`: seeding, a reload, what clears it and what it clears.

## Advanced search panel

A form that stays in its popover until Search or a dismissal. `js/search-results/search-panel.js` drives the host
(`#searchPanel` in `includes/nav`, which a nav reload keeps), and `js/alpine/components/search-panel.js` is the form.

- **Nothing is kept between openings.** Each one reads the form from the server with the filters in force.
- **The pages with the nav alone have no `searchParams` store**, and the panel opens there too, so code in
  `search-panel.js` allows for its absence. A search goes by URL where the page is not laid out for its view.
- **A script opens it with `openSearchPanel(filters)`**, which lays `filters` over the ones in force.
- **Search in** is no filter: a pick is the search's `view` and `triaged`, in two hidden inputs that only a member's form
  has. The filter button does not count it, Clear leaves it, and it is not remembered. Library means the sorted assets
  here (`triaged=false`), not the glossary's whole Library. The options of the Folder, People and Locations fields follow
  the pick, but one already chosen keeps its chip.
- **A new or changed description takes the Similarity sort**, whatever sort was in force.
- **A chip is always `includes/search_chip`**, the panel's and the one in a filtered search's title alike.

### A field of the panel

What a component inside the form must do, as `filterCombobox` and `dateRange` do:

- Put its icon, chips and input in a `.box`, which wears the field style in the input's place and draws the focus edge
  and ring around them all.
- Hold its value in a named hidden input, and fire a bubbling `change` there each time a script writes it. The filter
  button counts the form by those events.
- Empty itself on `search-panel-clear`, which Clear dispatches on every `[x-data]` root in the form. The form's
  `clear()` empties a plain input and removes the Fields row, which is no component.
- Open its listbox or calendar as a manual popover inside the field, placed by CSS anchor positioning. In `body` it would
  be drawn beneath the panel, which is in the top layer, and a click on it would close the panel.
- Consume Escape while something of its own is open or loading, or `js/global.js` closes the panel with it. Write the
  open state as the popover is shown and hidden: its `toggle` event comes later, maybe after a second Escape.
- Drop its timers, requests and library instances in `destroy()`, since the form leaves the page with each closing.

### The filter combobox

`filterCombobox` (markup `includes/filter_combobox`) is the panel's Folder, People and Locations fields, and the
destination folder of the Import page's uploads and of the Watch folder form. Focus stays in its input throughout. A Face
correction has a component of its own, `faceCombobox`.

- The server matches, orders and renders the options. The component takes out the chosen ones and marks what matched, and
  never filters on its own.
- An option (`htmx/search_options_*`) has no element ID: the combobox gives it one, since two on a page can offer the same
  folder.
- The chips are the state: the hidden input's value is their IDs. A host reads a choice from its `change`.
- A Custom field in Asset detail is a host of another kind (**The Fields section**, `docs/ui/detail.md`): its root is a
  form with `data-submits-picks`, where a pick submits the form and the server renders the chips. With `data-takes-text`
  Enter submits any other text too, so no option may become active but by an arrow.
- A new host wears the class `.search-panel`, by which the field's rules are scoped.
- A field whose options depend on the form names the inputs sent with them in `data-options-params`. A destination folder
  names none and asks with `picksDestination=true` (**Advanced search options**, `docs/search.md`).

### The date range field

`dateRange` (markup `includes/date_range_field`) is Flatpickr in range mode, and also the History dialog's Dates. A
`change` comes at each pick, the first day of a range included. What acts on a range once it is picked listens for
`date-range-set` instead.

Load the stylesheet of any library that the app restyles through `layeredStylesheet` (`js/common/vendor-loader.js`), so
that every rule of the app's bundle outranks it.

## Copies of server rules

`make check` compares the values of `Const`, and nothing compares these. Where a pair differs, a search is a 400, a filter
is dropped without a word, the wrong letters of an option are marked, or the field and the chip name one range
differently.

| Client | Server |
|---|---|
| `withoutRefusedCombinations`, `combinesFilters` (`js/stores/search-params.js`) | `SearchRequestParser.parse` |
| `WORD`, `HUMP`, `fold` (`js/alpine/components/filter-combobox.js`) | `SearchWords` |
| `rangeLabel` (`js/alpine/components/date-range.js`) | `DateRange.label` |
