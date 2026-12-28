# Search parameters and the advanced search panel

`js/…` is under `altitude/static/`, `htmx/…` and `includes/…` under `altitude/views/`.

## Do

- **Send every search of the results through `runSearch`** (`js/search-results/search.js`) with only what you know: the
  `searchParams` store supplies the rest (**Search parameters**). Never build a URL for `/htmx/search/r/:repoId`. Any
  other URL that carries the search takes the store's `toQueryString`, or `shownQueryString` where it asks about the
  results on show (the map's cells).
- **Never read the search from the page's URL.** The store reads it once, at load. After that the URL is only a bookmark.
- **Act on what is on show by `shownParams()`**, not the store's parameters, which may hold a later search. This covers
  whatever acts on all that the results' total counts (**The search on show**).
- **Make a control that searches a trigger** (`data-app-search`), not a click handler. Call `bindSearchTriggers` on rows
  that a script builds after their fragment was hydrated (**Search triggers**).
- **Keep what one request alone needs in `transient`**, such as a cursor. Whatever is in `params` stays in the store.
- **Ask for triaged assets for a member alone**, through `context.seesTriaged()` or `context.triagedVals()`. A Guest's
  `triaged=true` is a 403.
- **Pass `triaged` in `params` only for the user's own choice**: the browser remembers it (**The triage filter**).
- **Give each filter of the panel one field under its parameter's name**, holding the value a search takes. The form's
  entries are the search, and of two fields with one name only the last counts, so a list is comma-separated. A component
  also follows **A field of the panel**.
- **Change a server rule and the client's copy of it together** (**Copies of server rules**).
- **Report a server-side change by an event and let a script search.** A redirect to a search URL would drop what the
  store holds.
- **Keep `#searchForm` working with no script.** It is in the nav of every page, but searches by script on the main page
  alone. Elsewhere its own GET opens Browse, so the field's `name` is the parameter of its mode (**The quick search's
  mode**).

## Search parameters

`js/stores/search-params.js` holds every parameter (`DEFAULTS`) and the rules for combining them.

| What changed | Call | The other parameters |
|---|---|---|
| The one thing a control knows | `runSearch({ params })` | Cleared as `CLEARS` says |
| All of the panel's filters, or a chip taken away | `searchByFilters(filters)` (`js/search-results/search-panel.js`) | A filter left out is cleared, as are the album and the Triage subset, which only a chip names. So is the map area |
| A searched ID is gone, or a Person was merged | `replaceId(param, fromId, toId)`, then `runSearch()` | Kept, but for the map area. `runSearch({ params })` would clear them |
| Nothing: the results need a refresh | `searchAgain()` | Those of the search on show, so that a newer failed search does not take its place |

- **Setting a place, even to empty, clears the other places.** One empty value, as the Results title's × sends, thus
  leads back to the whole view.
- **Put no check for a refused combination in a control.** `withoutRefusedCombinations` settles it, at seeding and after
  every change.
- **A control in the results toolbar reads the fragment's values, never the store's**: `includes/search_results` renders
  it from the search the server ran.
- **A grouping's option names both `groupBy` and `groupDirection`.** For a fixed order (Location, Sequence) the direction
  is empty, or the last grouping's stays and the server refuses it.
- **Ask `showsMap()`, not `layout`**: the store keeps `map` beside a description, which is shown on the grid. How the
  results on show were rendered is the fragment's `data-results-layout`.

### The search on show

The store changes before the request goes out, so a pending, failed or dropped request leaves it ahead of the results.
Asynchronous work that depends on the visible search captures `shownParams()` at the start, and checks with
`shows(search)` and `isSearchOut()` that its result still applies.

### The triage filter

`triaged` is whether Browse shows triaged assets too. Only a member in Browse has it, with Triage on. The server leaves
them out unless asked, but the switch starts on, so every such request states it.

- **The user's choice** (a `merge` that changes `triaged`) goes to `localStorage`, and the tab follows the browser from
  then on.
- **The URL of the tab's first page**, if it names `triaged`, sets the tab's own choice (`sessionStorage`) for every
  place, view and reload.
- **A later page's URL, or the panel's Search in pick,** lasts for its search alone. A change of a name in `CLEARS`, or
  removing the last chip, brings back the tab's choice, else the browser's.

A link that opens Browse in a new tab with `triaged=true` must have no opener (`target="_blank"` implies `noopener`). A
tab with an opener copies this one's `sessionStorage`, and so keeps its choice.

### The quick search's mode

`js/search-results/search-mode.js` says which mode of the nav's menu a search is: Keyword, Describe, or All options, a
search that the field alone cannot hold.

- **The search in force decides the mode, not the last pick**, which counts only while no words are searched, as in a
  folder. Keep no other flag for it.
- A pick of another mode searches at once by the words in the field, through `leaveSelection`. On a page without results
  it only switches: a search there would leave the page, and end an upload.
- All options opens the advanced search panel. The menu's button names that mode, with the count of the form's filters,
  while the panel is open.

### Search triggers

`data-app-search="click"` names the event, and each `data-app-search-<param>` a parameter, in kebab case
(`data-app-search-group-by`). An empty value clears it.

`routeOf` (`js/search-results/search-triggers.js`) alone decides whether a trigger searches in the view it is in: put no
such rule in markup. A direct `runSearch` is not routed.

### A new parameter on the client

Do the server first (**A new search parameter**, `docs/search.md`). Then, in `js/stores/search-params.js`:

1. Add it to `DEFAULTS` (`null` is "no opinion") and to the check of its value: `NUMBER_RANGES`, `ALLOWED_VALUES`,
   `TEXT_LENGTHS`, `DATE_PARAMS` or `ID_LISTS`. One that a Feature owns joins `FEATURE_PARAMS`.
2. A place joins `PLACES` and gets a row in `CLEARS`. A filter that every new place clears joins `PANEL_FILTERS`.
   `showsWholeFolder` misses one that narrows and is in neither, and takes its empty results for a folder that has filled
   since.
3. Where the server refuses it beside another parameter, settle the pair in `withoutRefusedCombinations`.
4. A filter of the panel must be in `PANEL_FILTERS` or `FILTERS`, or the panel's value is ignored. It joins
   `countSearchFilters`, and `hasPanelFilter` unless the server takes it beside an album or a Triage subset, as it does
   `fieldValues` alone. Give it a field in `htmx/search_panel` and a chip in `includes/search_filter_chips` with
   `data-app-filter-<param>`: a chip's × searches by what the other chips name, so a filter with no chip is lost at the
   first ×.
5. A filter that changes what the map plots joins `SCOPE_PARAMS` (`js/map/map-state.js`), or the map opens where the
   last search left it.
6. Test seeding, a reload and clearing both ways in `scripts/test-js/search-params.test.mjs`.

## Advanced search panel

`js/search-results/search-panel.js` drives the host (`#searchPanel`, `includes/nav`).
`js/alpine/components/search-panel.js` is the form, read from the server at each opening: nothing is kept in between.

- **The pages with the nav alone have the panel but no `searchParams` store**, so `search-panel.js` must allow for its
  absence. A search goes by URL where the page is not laid out for its view.
- **A script opens it with `openSearchPanel(filters)`**, which lays `filters` over those in force. `view` and `triaged`
  always follow the page.
- **Search in is no filter.** It sets `view` and `triaged`, in hidden inputs that exist only where the account sees
  triaged assets. The mode menu's button does not count it and Clear leaves it. Its "Library" means `triaged=false`, not the
  whole Library.
- **Render every chip with `includes/search_chip`.**

### A field of the panel

A component in the form, as `filterCombobox` and `dateRange`:

- Puts its icon, chips and input in a `.box`, which wears the field style and draws the focus ring around them all.
- Holds its value in a named hidden input, and fires a bubbling `change` there each time a script writes it: the mode
  menu's button counts by that.
- Empties itself on `search-panel-clear`, which Clear dispatches on every `[x-data]` root. The form's `clear()` empties
  by name whatever is no component.
- Opens its listbox or calendar as a manual popover inside the field, placed by CSS anchor positioning. In `body` it
  would be drawn beneath the panel, which is in the top layer, and a click on it would close the panel.
- Consumes Escape while something of its own is open or loading, or `js/global.js` closes the panel. Set the open state
  as you show and hide the popover: its `toggle` event comes later, maybe after a second Escape.
- Drops its timers, requests and library instances in `destroy()`: each closing removes the form.

`dateRange`, which is also the History dialog's Dates, fires `change` at each pick, the first day of a range included.
Act on a finished range by `date-range-set`.

### The filter combobox

`filterCombobox` (`includes/filter_combobox`) also picks the destination folder of uploads and of a Watch folder.

- **The server matches, orders and renders the options.** Never filter in the client.
- An option (`htmx/search_options_*`) has no element ID: the combobox gives it one, since two on a page can offer the
  same folder.
- The chips are the state, and the hidden input holds their IDs. A host reads a choice from its `change`.
- A new host wears the class `.search-panel`, which scopes the field's rules.
- `data-options-params` names the form inputs sent with the options request. A destination folder names none and asks
  with `picksDestination=true` (**Advanced search options**, `docs/search.md`).
- A Custom field in Asset detail (**The Fields section**, `docs/ui/detail.md`) is a form with `data-submits-picks`: a
  pick submits it, and the server renders the chips. With `data-takes-text` Enter submits any other text too, so no
  option may become active but by an arrow.

## Copies of server rules

Nothing compares these:

| Client | Server |
|---|---|
| `withoutRefusedCombinations`, `combinesFilters` (`js/stores/search-params.js`) | `SearchRequestParser.parse` |
| `FEATURE_PARAMS` (the same file) | `SearchRequestParser.featuresOf` |
| `WORD`, `HUMP`, `fold` (`js/alpine/components/filter-combobox.js`) | `SearchWords` |
| `rangeLabel` (`js/alpine/components/date-range.js`) | `DateRange.label` |
