# Search parameters and the advanced search panel

How the page asks for results: the store that holds the search, the function that sends it, the controls that start one,
the nav's quick search field, and the panel that combines filters. Read it before adding or changing a search parameter,
a control that searches, or a field of the panel. What the server does with a search is in [search.md](../search.md) and
what the results show in [results.md](results.md). Scripts (`js/…`) and stylesheets (`css/…`) are under
`altitude/static/`, templates (`htmx/…`, `includes/…`) under `altitude/views/`.

## Do

- **Send every search of the results through `runSearch`** (`js/search-results/search.js`), with only the parameter you
  know: the `searchParams` store supplies the rest. Never build a URL for `/htmx/search/r/:repoId`. Any other URL that
  carries the search (the map's cells, a navigation to Browse, a link to a new tab) takes the store's `toQueryString`.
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
- **Say Search text**, in code, comments, guides and the server's messages. Keywords is the label of its field in the
  panel and of its chip's remove control, and nothing else. The parameter is `q`.

## Search parameters

`js/stores/search-params.js` holds every parameter (`DEFAULTS`, in the order they are sent) and every rule for combining
them; its comments are the detailed spec. A parameter at its default is left out of the request, so the default is
written on the server alone. Only `view` is always sent.

| What changed | Call | The other parameters |
|---|---|---|
| The one thing a control knows | `runSearch({ params })` | Cleared as `CLEARS` says |
| All of the panel's filters, or a chip taken away | `searchByFilters(filters)` (`js/search-results/search-panel.js`) | A filter left out is none; the album, the Triage subset and the map area go |
| A Person was merged, or a Person, Location or folder is gone | `replaceId(param, fromId, toId)`, then `runSearch()` | Kept, but for the map area |
| Everything the results hold | `searchAgain()` | Those of the search on show |

**Places and `CLEARS`.** A folder, a person, an album, a Location and a Triage subset are places: choosing one clears
the other four, the Search text, the filters that only the panel sets and the map area. A view clears all of those and
the triage filter. Search text is a place too, the whole of the view it is typed in. A place set to nothing still clears
the others, so a control with one empty value, such as the Results title's ×, leads back to the whole view. The sort,
the grouping, the layout and the page size survive them all.

**Refused combinations.** The store settles what the server would refuse, as it is seeded and after every change
(`withoutRefusedCombinations`, `normalize`), so no control checks for it. It does not check the spelling of a sort, a
layout, a grouping or a map area: an unknown one in a hand-edited URL is a 400. The toolbar is rendered from the search
the server ran (`includes/search_results`), so it offers Relevance, Similarity and the Map only where the server takes
them. A control added there reads the fragment's values, never the store's.

**A grouping's option** names both `groupBy` and `groupDirection`. One with a fixed order (Location, Sequence) gives an
empty direction: the one left by the last grouping would be sent along, and the server refuses it.

**A description and the layout.** The server refuses the map beside a description, so the request goes without the
layout, which the store keeps for the search after it. The store's `layout` may therefore say map over a grid. Ask
`showsMap()` instead, and read the fragment's `data-results-layout` for how the results on show were rendered.

### The search on show

A search updates the pending parameters before it sends the request. A pending, failed or dropped
request can leave those parameters ahead of the visible results. Use `shownParams()` for operations on
what the total counts.

- The main results hydrator records the query in `data-results-request` together with the total.
  Continuations, reloaded grid pages and crowded-pin results leave that pair alone.
- Refresh the visible results with `searchAgain()`, so that a newer failed search does not take their
  place. It is used after an operation on the whole visible search, once the grid's last cell has left,
  and after Curation closes. On the map the visible query omits `bbox`, which belongs to the crowded-pin
  panel.
- Asynchronous work that depends on the visible search captures `shownParams()` at the start.
  Use `shows(search)` and `isSearchOut()` to check whether the result can still be applied.

### The triage filter

`triaged` says whether Browse shows the triaged assets beside the sorted ones. The store drops it from any other view.
In a Library with Triage off nobody has the filter, as a Guest has none. The server leaves triaged assets out where a
request says nothing, while the "Show triaged items" switch is on until it is turned off. So a member's store always
holds `true` or `false` in Browse, and every request and the URL say which.

| The filter comes from | It lasts |
|---|---|
| The user's choice, passed to `merge`: the switch, or the empty state's "Show triaged items" | In `localStorage`, for every tab that follows the browser, as this tab does from then on |
| The URL of the tab's first page | In `sessionStorage`, as this tab's own, through every place, view and reload |
| The URL of a later page, or the panel's **Search in** pick | For its search alone |

A search is over, for the last row, once a change looks somewhere else (a name in `CLEARS`) or a chip's × takes the last
filter. The remembered choice then comes back: the tab's own, else the browser's.

A link that opens Browse with triaged items shown, such as Triage's "Show all results (in new tab)", names
`triaged=true` and has `target="_blank"`, which implies `noopener`. A tab opened with an opener would start with a copy
of this tab's `sessionStorage`, and so with its choice.

### The URL and what is remembered

The browser's URL is read once, as the page loads (`seedFromLocation`). From then on the store is the truth, and the URL
that the server sends back (`HX-Replace-Url`) is a bookmark of it: never read the search from it. While Asset detail is
open it waits for the closing (**Detail navigation**, `docs/ui/detail.md`). Only the layout and the triage filter are
also remembered in the browser, and the URL goes before both.

### Search triggers

```html
<button data-app-search="click" data-app-search-group-by="dateTaken" data-app-search-group-direction="desc">
<button data-app-search="click" data-app-search-bbox="">          <!-- an empty value clears the parameter -->
```

`js/search-results/search-triggers.js` alone decides what a trigger does in the view it is in (`routeOf`), so markup
carries no rule of its own:

- **Trash** has no explorer: a trigger with a folder does nothing.
- **Triage** does nothing for the root folder, since every triaged asset is under it. Any other place searches, and one
  with no triaged asset shows the empty state (**Results title**, `docs/ui/results.md`).
- Everything else searches.

A direct call of `runSearch` is not routed: its caller decides, as the `personMerged` listener does by searching only
where the search names one of the two people (**Event Flow**, `docs/ui/wiring.md`).

### The quick search field

`#searchForm` is in the nav of every page, and `js/search-results/search-input.js` binds it on the main page alone. On
the Import, Users and settings pages the form's own GET opens Browse, so it must keep working with no script. The field
holds no state of its own. Its text is a place, so a search from it drops the panel's filters, a description included.

### A new parameter on the client

The server comes first (**A new search parameter**, `docs/search.md`). Then, in `js/stores/search-params.js`:

1. Add it to `DEFAULTS` at its place in the order, `null` for "no opinion", and to the table that checks its value:
   `NUMBER_RANGES`, `ALLOWED_VALUES`, `TEXT_LENGTHS`, `DATE_PARAMS` or `ID_LISTS`.
2. Decide what clears it. A place joins `PLACES` and gets a row in `CLEARS`. A filter that the panel alone sets joins
   `PANEL_FILTERS`. `showsWholeFolder` misses one that narrows and is in neither, and takes its empty results for a
   folder that has filled since.
3. Where the server refuses it beside another parameter, settle the pair in `withoutRefusedCombinations`.
4. A filter of the panel joins `hasPanelFilter` and `countSearchFilters`. It gets its field in `htmx/search_panel` and
   its chip in `includes/search_filter_chips`, with the parameter as `data-app-filter-<param>`: the × of any chip
   searches by what the other chips name, so a filter with no chip is lost at the first ×.
5. A filter that changes what the map plots joins `SCOPE_PARAMS` (`js/map/map-state.js`), or the map opens where the
   last search left it.
6. Cover it in `scripts/test-js/search-params.test.mjs`: seeding, a reload, what clears it and what it clears.

## Advanced search panel

The one control that combines filters: a form that stays in its popover until Search or a dismissal. Its host is
`#searchPanel` in `includes/nav`, which a nav reload keeps (**Nav refresh**, `docs/ui/pages.md`).
`js/search-results/search-panel.js` drives the host, and `js/alpine/components/search-panel.js` is the form.

- **Nothing is kept between openings.** Each one reads the form from the server with the filters in force, and closing
  drops it with whatever was changed and not searched.
- **The pages with the nav alone have no `searchParams` store**, and the panel opens there too, so code in
  `search-panel.js` allows for its absence. A search goes by URL where the page is not laid out for its view.
- **A script opens it with `openSearchPanel(filters)`**, which lays `filters` over the ones in force, as a folder's
  Search here does (**Context menus**, `docs/ui/dialogs.md`).

**Search in** adds no parameter: a pick is the search's `view` and `triaged`, in two hidden inputs that only a member's
form has. Library means the sorted assets here (`triaged=false`), not the glossary's whole Library. The pick is no
filter: the filter button does not count it, Clear leaves it, and it is not remembered. The options of the Folder,
People and Locations fields follow it, but one already chosen keeps its chip under every pick.

**Describe** is a textarea, in which Enter searches and Shift+Enter breaks the line. A new or changed description takes
the Similarity sort, whatever sort was in force. A sort picked after it stays.

### A field of the panel

What a component inside the form must do, as `filterCombobox` and `dateRange` do:

- Put its icon, chips and input in a `.box`, which wears the field style in the input's place and draws the focus edge
  and ring around them all.
- Hold its value in a named hidden input, and fire a bubbling `change` there each time a script writes it. The filter
  button counts the form by those events.
- Empty itself on `search-panel-clear`, which Clear dispatches on every `[x-data]` root in the form. A plain input is
  emptied by the form's `clear()` instead.
- Open its listbox or calendar as a manual popover inside the field, placed by CSS anchor positioning. In `body` it would
  be drawn beneath the panel, which is in the top layer, and a click on it would close the panel.
- Consume Escape while something of its own is open or loading, or `js/global.js` closes the panel with it. Write the
  open state as the popover is shown and hidden: its `toggle` event comes later, maybe after a second Escape.
- Drop its timers, requests and library instances in `destroy()`, since the form leaves the page with each closing.

### The filter combobox

`filterCombobox` (markup `includes/filter_combobox`) is the panel's Folder, People and Locations fields, and the
destination folder of the Import page's uploads and of the Watch folder form. It follows the ARIA combobox pattern
([headless-combobox.md](../reference/alpine-components/headless-combobox.md)), with focus in the input throughout. A
Face correction has a component of its own, `faceCombobox`.

- The server matches, orders and renders the options. The component takes out the chosen ones and marks what matched, and
  never filters on its own.
- The chips are the state: the hidden input's value is their IDs. A host reads a choice from its `change`.
- A Custom field in Asset detail is a host of another kind (**The Fields section**, `docs/ui/detail.md`). Its root is a form
  with `data-submits-picks`: a pick goes into the input and submits the form, and the server renders the chips. With
  `data-takes-text` Enter submits any other text as well, so no option is active until an arrow moves to one, and a pointer
  activates none.
- A new host wears the class `.search-panel`, by which the field's rules are scoped.
- A field whose options depend on the form names the inputs sent with them in `data-options-params`. A destination folder
  names none and asks with `picksDestination=true` (**Advanced search options**, `docs/search.md`).

### The date range field

`dateRange` is Flatpickr in range mode, loaded by the first field that needs it. Flatpickr's stylesheet is imported into
a cascade layer (`layeredStylesheet`, `js/common/vendor-loader.js`), so every rule of the app's bundle outranks it
whatever the selectors and the load order. Load the stylesheet of any library that the app restyles this way.

The field is `includes/date_range_field`, also the History dialog's Dates. Its range is in its two hidden inputs, whose
first has a `change` at each pick, the first day of a range included. What acts on a range once it is picked listens
for `date-range-set` instead, which bubbles from the field as the calendar closes on a range other than the one last
settled, or as the field is cleared: the History dialog reads its entries anew on it ([The External folder history](explorer.md#the-external-folder-history)). A `date-range-put` puts a range in it as settled already, with neither event, as the History
dialog puts its Dates back after a read of them failed. What is its own, the calendar's theme and anchor above all, is
scoped by `.date-range` in `css/includes/date_range_field.css`, and so looks alike in either host; its box is drawn by
the panel's rules, whose selectors name the History dialog's too.

## Advanced search panel fragments

The templates' comments say what each holds. Scripts rely on this of them:

- An option (`htmx/search_options_*`) is a bare `li[role="option"]` with `data-option-id`, `data-option-label` and the
  shown name in `[data-option-name]`. It has no element ID: the combobox gives it one, since two on a page can offer the
  same folder.
- A chip is always `includes/search_chip`, the panel's and the one in a filtered search's title alike. Its styles are
  the CHIPS section of `core.css`, which the other chips of the app share. Its parts are found by `data-option-name` and
  `data-chip-remove`.
- The server names the chips. An ID that names nothing in the Library gets no chip and no place in its input, so the
  next search goes without it.

## Copies of server rules

Nothing compares these pairs. Where they differ, a search is a 400, a filter is dropped without a word, the wrong letters
of an option are marked, or the field and the chip name one range differently.

| Client | Server |
|---|---|
| `Const.search.maxRpp`, `.maxIds`, `.maxDescriptionLength` (`js/constants.js`) | `Const.Search.MAX_RPP`, `SearchRequestParser.MAX_IDS`, `Const.Search.MAX_DESCRIPTION_LENGTH` |
| `Const.views`, `Const.search.subsets`, `.peopleMatch`, `.sortRelevance`, `.sortSimilarity` | `Const.Search.View`, `TriageSubset`, `PeopleMatch`, `Const.Search.SORT_RELEVANCE`, `SORT_SIMILARITY` |
| `withoutRefusedCombinations`, `combinesFilters` (`js/stores/search-params.js`) | `SearchRequestParser.parse` |
| `WORD`, `HUMP`, `fold` (`js/alpine/components/filter-combobox.js`) | `SearchWords` |
| `rangeLabel` (`js/alpine/components/date-range.js`) | `DateRange.label` |
