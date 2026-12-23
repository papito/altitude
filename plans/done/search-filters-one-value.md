# Share search parameter parsing and derive cursor fingerprints from SearchQuery

## Goals

- The results grid, map, Advanced search panel, and whole-search Batch ops read the same parameter definitions and
  apply their own validation rules.
- Use the case class's `copy` method to preserve other fields when resolving a search. Reject cursors when a field
  included in the fingerprint changes.
- **A new search parameter** (`docs/search.md`) loses its steps that fail in silence: `copyWith`, the fingerprint, the
  four routes' copies, the bookmarkable URL and the whole search's own list.
- What a search matches does not change. Two requests that were passed over in silence are refused instead (D10, D11).

## In plain words

Search requests accept about 15 parameters, including text, folders, People, and dates. Today about a dozen places
list them by hand. If a route misses one, it can return more assets than the user intended. A subsequent Move to
Trash on the whole search can then affect more assets than expected.

This plan writes the list once, and every page that searches reads from it.

| If a new parameter is left out of... | Today | After this plan |
|---|---|---|
| the step that copies a search | The parameter is quietly dropped | The case class copies every field |
| the cursor fingerprint for later results pages | The page may continue another search | New query fields contribute unless explicitly excluded |
| the map | The map shows more than the grid | Cannot be left out |
| a Batch op on a whole search | The op takes more photos than the results show | Cannot be left out |

A new setting then takes five steps, down from eight. Two can still be missed silently: the Results title and the
browser's own list.

## Where this comes from

`docs/search.md` says of a new parameter that most of its eight steps "fail in silence when missed: the search is wider
than what was asked, or a cursor continues another search". Wider is worst for Purge and Move to Trash on a whole
search. Verified in the code:

- A parameter is written by hand in `Params`, `Scope`, `Scope.query`, `parse` and `descriptionOf`
  (`SearchRequestParser`); in the constructor, `copyWith` and `toString` of `SearchQuery`; in
  `SearchCursor.scopeFingerprint`; as an argument and a line of `Params(...)` in `htmxSearchResults`, `cells`, `bounds`
  and `panel`; in `browserViewUrl`; and in `BatchOpForm.wholeSearchFilters`.
- `wholeSearchFilters` is already the table this plan wants (15 lines, name to setter), but only JSON forms read it.
- `foundWithTriaged` parses the request a second time to change its view, and throws if that parse refuses.

Corrections to the review's evidence:

- Only the grid declares every parameter. `cells` and `bounds` declare 13 (no `bbox`, no `describe`), `panel` 12 (no
  `albumId`, `subset`, `bbox`).
- The map deliberately ignores `bbox`, as documented in `MapController`. `MapControllerTests` expects a 200 for a
  malformed value. The map also currently ignores `describe` silently.
- No test proves that the grid refuses an unknown parameter. Cask does it, untested.
- `RouteTableTests` follows members by name, so `SearchRequestParser.parse` is reached from every route that names any
  `parse` (`DateRange.parse` in `ExternalFolderController`, `EditRecipe.parse`). Nothing `parse` reaches may name an
  ID's `Api.Field`. Members of a class nested in an object (`Scope.query`, `WholeSearch.query`) are not followed.
- `SearchQuery` passes `metadataFilters` to `Query`, then overrides the inherited `params` with its own value.
- The warning about the map is in two places: step 6 of **A new search parameter** and the **Do** of
  `docs/organizing.md`.
- By my count 10, not 11, of the last 400 commits touched five or more of nine search files (the parser, the query,
  the cursor, the three controllers, `BatchOpForm` and the browser's two lists).

## Decisions

| # | Question | Decision |
|---|---|---|
| D1 | Where does the seam go? | At a request's named values: `valueOf: String => Option[String]`. Two adapters cross it: a query string's first value and a JSON form's text. |
| D2 | Do the GET routes keep named cask arguments for the parameters? | No. They take `cask.QueryParams`. Each keeps named arguments for what is its own (paging, sort, layout, grouping, viewport, zoom). |
| D3 | What does `RouteTableTests` see? | The table spells out `Api.Field.Search.*`, so the test finds the four IDs by name. It sends named ID fields as query parameters when probing a route that accepts `cask.QueryParams`. |
| D4 | Unknown parameters on the grid | The route refuses them itself, with a 400, since cask no longer does. A new test holds it. |
| D5 | Case class, or a value of filters inside `SearchQuery`? | A case class with today's flat parameters. See **Rejected** and the open question. |
| D6 | How is the fingerprint derived? | Over every field of the query but a named list, `SearchQuery.BESIDE`. A new field is in it unless it joins the list. |
| D7 | Open cursors | After deployment of group A or a later fingerprint change, a cursor from the previous fingerprint scheme returns 400 on continuation. The token format and `SearchCursor.VERSION` stay the same. |
| D8 | Does the Guest refusal move into the reader? | Into `BaseController.searchNamedIn`, the one function the four GET routes call. Not into the parser, which stays pure. |
| D9 | Why keep `Params` and `Scope`? | `Params` preserves the request values for URLs and form fields. `Scope` holds the parsed `SearchQuery` and associated request data. |
| D10 | The map and `describe`, `bbox` | A description is refused with the 400 the grid gives the map layout. `bbox` is dropped before the parse, as today. |
| D11 | The panel's parameters | It reads the whole table. An `albumId`, `subset` or `bbox` in a hand-made request is parsed, and refused where the results refuse it. |
| D12 | `browserViewUrl` | Written from `Params.asSpelled`. `layout` now follows the parameters; nothing else moves. |
| D13 | Parameters compatible with Describe search | Keep `descriptionOf`'s list of compatible parameters. Reject requests that combine a description with a parameter outside that list. |
| D14 | `SearchQuery.toString` | Stays hand-written. A derived one would log a new field by default, and a description must never be logged. |
| D15 | Glossary | No new term. "Search filter" stays the Advanced search's; the table holds "search parameters", the guides' word. |
| D16 | The browser's lists | Out of scope (see **Out of scope**). |

## The deepened module

`SearchRequestParser` is the module. Its interface today is `parse(Params)`: a caller fills 16 fields by name, asks
`refusedView` first, reads 12 fields off `Scope` and hands four more to `Scope.query`. Five callers do this, each with
its own list. After this plan a caller hands over the request's named values and gets the search or the refusal.

```scala
object SearchRequestParser:
  case class Params(view, folderId, personId, albumId, locationId, peopleMatch, takenFrom, takenTo,
                    importedFrom, importedTo, subset, bbox, triaged, q, describe):
    def asSpelled: Seq[(String, String)]   // what was given, for a URL and a dialog's hidden fields
  case class Scope(request: Params, query: SearchQuery, description: Option[String],
                   personIds: List[String], locationIds: List[String])
  val parameterNames: Seq[String]
  def paramsNamedBy(valueOf: String => Option[String]): Either[String, Params]
  def parse(request: Params, layout: Option[String] = None): Either[String, Scope]

// BaseController: the adapter of a GET's query string
def searchNamedIn(query: cask.QueryParams, layout: Option[String] = None, json: Boolean = false,
                  adjust: Params => Params = identity): Either[Response[String], Scope]

case class SearchQuery(/* today's 23 parameters, unchanged */):
  def asked: Seq[(String, Any)]            // every field but SearchQuery.BESIDE, under its name
```

- **Behind the seam**: the table `searchParameters` (one line a parameter: its name and the field it sets), how
  `triaged` is read, every refusal, query construction, and which parameters are compatible with Describe search.
  `searchNamedIn` adds the Guest's 403 and turns a refusal into a 400, as text or JSON.
- **With callers**: paging, sort, grouping, layout, the map's viewport, the Results title, the Exclusions
  (`WholeSearch`) and the stricter rules of a whole search. `adjust` is for the two callers that change the request
  before it is parsed: the map drops `bbox`, the panel reads the Trash as Browse.
- **Depth**: one call replaces about 25 lines in each GET route. **Locality**: a parameter is one field, one table line
  and its rule in `parse`. **The interface is the test surface**: tests hand `paramsNamedBy` a `Map`'s `get`.

## Changes

A needs nothing. B needs A (`scope.query.copy`). C needs B.

### A. The query copies itself, and the fingerprint is taken over what was asked (S)

1. **`util/SearchQuery.scala`: `class SearchQuery` becomes a `case class`**, with the same parameters in the same order,
   and `extends Query(params)`. Delete `copyWith`. `add`, `add_metadata_filter`, `withFolderIds`, `withExceptIds`,
   `withResolvedText`, `withTextProbeLimit`, `withoutTotal`, `describedBy`, `undescribed` and `paged` call `copy`.
   `toString` stays as written (D14). No caller changes: `new SearchQuery(...)` still compiles. A refactoring:
   `SearchQueryModelTests`, `SearchSqlTests`, `SearchServiceTests`, `SearchCursorTests` and `DescribeSearchTests` stay
   green.
2. **Test first, in `SearchQueryModelTests`.** "Changing a query field changes the cursor fingerprint unless the field
   is explicitly excluded". The test enumerates the fields, which task 1 makes possible. For each field, it compares a
   default query with one that changes only that field. The samples are keyed by field name and must be exactly
   `productElementNames`, so a new field fails the test until its author says which side it is on. The fingerprint
   differs for every field but `rpp`, `cursor`, `exceptIds`, `resolvedText`, `described`, `totalCap`, `countsTotal`,
   `textProbeLimit` and `describeExactLimit`, which leave it as it is. Edge case: the same days as a Date Taken range
   and as a Date Imported range are two searches. See it fail once: take the `subset` line out of the hand-written
   list, then put it back.
3. **Derive the fingerprint.** `SearchQuery.asked` answers the fields but `SearchQuery.BESIDE` (the nine names above),
   each under its name. `SearchCursor.scopeFingerprint` hashes the engine, the Library and each pair of `asked`.
   `canonical` also takes `None` as empty, a `Some` as its value, a `Map` as its sorted pairs and any other collection
   as its sorted values, so the order of IDs is still no part of a search. `describeFingerprint` is unchanged. The
   comment on `BESIDE` says why each is out; the constructor's comments that say "not in the fingerprint" go.
4. **Replace tests in `SearchQueryModelTests`.** Delete "Search queries match all selected People by default and copies
   preserve people matching and date ranges", "Search copies preserve the number of assets a Describe search ranks
   exactly" and "A cursor fingerprint distinguishes people matching modes and both date ranges" (task 2 covers it).
   "Search copies keep their Exclusions and the query's log text includes only the count" keeps only its log text half.
5. **Guide.** `docs/search.md`: **The cursor**'s first bullet says the fingerprint is every field but `BESIDE`. In **A
   new search parameter**, step 2 loses `copyWith` and its warning, and step 3 goes.

Run `make test-unit`, `make test-sqlite` and `make test-psql` (the cursor suites run on both engines).

### B. One table reads a search's parameters, and the scope carries its query (M)

6. **Test first, in `SearchRequestParserTests`: "Every search parameter is read under its name in a request".** For each
   of `parameterNames`, a request gives only that parameter, as the text `true`, which each accepts.
   `paramsNamedBy` returns `Params`. Its `asSpelled` returns the default view followed by the supplied pair. When the
   pair sets the view, return that view alone. The names are the fields of `Params`, in order. A field missing from the
   table or set by the wrong key fails the test. The suite's helper `parse(view, params*)` reads through `paramsNamedBy` and loses its own
   name-to-`Params` copy.
7. **`SearchRequestParser`.**
   - `Params` loses `layout` and takes the order shown above, which is the URL's order today. `asSpelled` zips the
     field names with the values given.
   - `searchParameters` is `BatchOpForm.wholeSearchFilters` moved here, its comment with it. `parameterNames` are its
     names. `paramsNamedBy` folds it over `Params()`. Reject non-boolean `triaged` values by name with the existing
     `BatchOpForm.triagedOf` message.
   - `parse` takes the layout beside the request and hands it to `descriptionOf`, which still clears what a
     description takes by `copy` (D13) and must still name no `Api.Field` of an ID.
   - `Scope` becomes the five fields shown above. Its `query(...)` method and ten of its fields go: `parse` builds the
     `SearchQuery` once.
8. **`BatchOpForm`.** Delete `wholeSearchFilters` and `triagedOf`. `wholeSearch` reads with
   `paramsNamedBy(name => textOf(form, name))`, still skipping `triaged` in Triage. `WholeSearch` is
   `(exceptIds, scope)`: `filters` becomes `scope.request.asSpelled`, and `query` and `reachesTriaged` read
   `scope.query`. `namesPickedAssets` uses `parameterNames`.
9. **Callers follow the scope's shape.** `SearchResultsController` reads `scope.query.*`, pages with
   `scope.query.copy(rpp, searchSort, grouping, cursor)`, plots `scope.query.copy(bbox = None)` in the map layout, and
   hands its `layout` to `parse`. `foundWithTriaged` copies the parsed query with the Triage-inclusive view using
   `scope.query.copy(params = SearchQuery.repositoryView(withTriaged = true))`. This removes the second parse and its
   `IllegalStateException`. `MapController`, `SearchPanelController`, `BatchController.albumOf`, `AssetQueryTests`
   and `PersonServiceTests` read `scope.query`. The four GET routes still build `Params(...)` by name in this group.
   Green throughout: `SearchResultsControllerTests`, `MapControllerTests`, `SearchPanelControllerTests`,
   `BatchControllerTests`, `TriageControllerTests` and `RouteTableTests`.
10. **Replace tests.** `BatchOpFormTests`: delete "A Batch op form reads every search parameter except the layout"
    (task 6 replaces it); the fixed-order test expects the new order; it and `BatchControllerTests` take the names from
    `parameterNames`.
11. **Guides.** `docs/search.md`: **Search requests** opens with the table and `paramsNamedBy`; step 1 of **A new
    search parameter** is the field, its table line and its rule in `parse`; step 7 and the sentence on
    `foundWithTriaged` go; **A whole search's parameters** names the parser's table and `asSpelled`. `docs/database.md`:
    the example of spelled-out names becomes `SearchRequestParser.searchParameters`.

Run `make test-unit`, `make test-controllers` and `make test-sqlite`.

### C. The four GET routes accept cask.QueryParams (M)

12. **Tests first.**
    - `MapControllerTests`, new test "Map endpoints reject Describe search with JSON 400". Verify a JSON 400 from both
      `cells` and `bounds` with `describe`. Both return 200 today.
    - `MapControllerTests`, "Map input errors are JSON 400s and a disabled geocoder is a JSON 404": add `triaged=maybe`
      on both routes, a JSON 400 with an `error`. Red today: cask's 400 is not the route's JSON.
    - `SearchResultsControllerTests`, new test "Results reject unknown parameters on first and subsequent pages".
      It passes today through cask. Verify that it fails after task 15 changes the signature and passes after adding the check.
13. **`RouteTableTests`.** `Endpoint` gains `takesQuery`: an argument whose reader sets cask's `unknownQueryParams`. In
    "The table covers every route and probes every named ID parameter and field", a named ID field of such a route may
    be sent in a probe's query; any other route still needs it in a body. Green before the routes change: the rule only
    adds a place where a field may be sent. The panel's row also probes `albumId`, a 200 like its other three. The
    Scaladoc of the test and of `namedIdFields` say so.
14. **`BaseController.searchNamedIn`.** `paramsNamedBy` over the query's first values, then `adjust`, then
    `refusedView(view, triaged, json)`, then `parse`. A refusal of the parser is `textError` or `jsonError`, a 400. The
    order of today is kept: the Guest's 403 comes before the parser's 400.
15. **The routes.**
    - `htmxSearchResults` keeps `repoId`, `rpp`, `sort`, `layout`, `isContinuousScroll`, `groupBy`, `groupDirection`
      and `after`, and takes `params: cask.QueryParams`. A name of the query that is neither one of those (`repoId`
      is the path's) nor in `parameterNames` is a plain-text 400, logged at WARN by name through `Util.printable`,
      never by value, as cask's refusal was. Then `searchNamedIn(params, Some(layout))`. `browserViewUrl` takes the
      scope and writes `asSpelled` (no default view, the description stripped as today), then the layout, the sort and
      the grouping.
    - `cells` keeps `viewport` and `zoom`; `bounds` keeps nothing but `repoId`. Both read through one private function,
      whose name nothing else under `routes/` has (`geocode` already names `search`):
      `searchNamedIn(params, Some(Const.Search.Layout.MAP), json = true, _.copy(bbox = None))` (D10).
    - `panel` reads with `searchNamedIn(params, adjust = request => request.copy(view = viewOf(request.view)))`.
      `scopeOf`, for the three options routes, stays as it is.
    - Pass each new refusal's words through `fix-english`. Green throughout: `PermissionControllerTests` ("Routes that
      take a view deny Guests access to Triage and Trash"), `SearchPanelControllerTests`, `MapControllerTests` (a
      malformed `bbox` is still ignored).
16. **Guides.** `docs/search.md`: **Search requests** says a GET route reads its search with `searchNamedIn`; step 5 of
    **A new search parameter** keeps only the Results title's lists and step 6 goes; the **Do** bullet names what still
    fails in silence (the Results title's lists, the browser's store); **Advanced search options** says the options
    routes ask `refusedView` and the form reads as the results do. `docs/organizing.md` **Do**: "Give a new search
    parameter to the map and to Triage's row" keeps Triage's row alone. `docs/requests-and-access.md`: the Guest bullet
    of **Do** names `searchNamedIn`, and **What `RouteTableTests` asks of a new route** gains the rule of task 13.
    `MapController`'s class comment says a description is refused. The checklist then has five steps: the field, its
    table line and its rule in `parse`; the field of `SearchQuery`; `matching` and its index; the Results title's
    lists; the browser's store.

Run `make test-controllers` and `make test-unit`. Then `make lint` and `make test`.

## Tests

| Suite | What becomes of it |
|---|---|
| `SearchQueryModelTests` | New: task 2. Deleted: three tests, and half of a fourth (task 4). The language now keeps a copy's fields, and task 2 covers every field of the fingerprint. The Describe fingerprint test stays. |
| `SearchRequestParserTests` | New: task 6. Its helper reads through `paramsNamedBy`; every other test stays and now crosses the seam the routes cross. |
| `BatchOpFormTests`, `BatchControllerTests` | One test deleted (task 10): the table is proved at the parser. The fixed-order test expects the new order. Both take the names from `parameterNames`. |
| `MapControllerTests` | Add "Map endpoints reject Describe search with JSON 400" and a case for a malformed `triaged`. Keep the case for an ignored `bbox`. |
| `SearchResultsControllerTests` | Add "Results reject unknown parameters on first and subsequent pages". Keep the other tests. |
| `RouteTableTests` | One rule and the panel's row (task 13). |
| `SearchCursorTests`, `DescribeSearchTests`, `SearchPanelControllerTests`, `PermissionControllerTests` | Unchanged and relied on. |

No test of `copy`: it would test the language. No test asserts a refusal's exact words.

## Risks

- **Names under `routes/`.** A member named like a common method would give unrelated routes the table's four IDs, and
  their rows would fail. `paramsNamedBy`, `parameterNames`, `searchParameters`, `searchNamedIn` and `asSpelled` name
  nothing else today. `parse` stays clear of the table.
- **Cursors across a deploy** are refused once (D7). The refusal is the safe side, and there are no users.
- **The grid's own seven names** must match its signature. One missing is a 400 in the first test that sends it.
- **Stricter answers**: the map with a description, the panel with a refused album or subset, a malformed `triaged`
  (ours now, not cask's). The browser sends none of these.
- **Order**: a Batch op dialog's hidden fields and `layout` in the URL change place. Nothing reads either by position.
- **`asSpelled` relies on a field of `Params` having the request's name.** Task 6 holds the two together.
- **Structural equality** of `SearchQuery` is new. Nothing compares queries by reference.
- **Work in parallel.** The plan for a refused dialog form's answer also edits `BaseController`; task 14 adds one
  member there. The review's candidate for the results' scope, not planned yet, will rewrite the functions that task 9
  re-points. Any order works.

## Rejected

- **A value of what was asked inside `SearchQuery`** (the review's direction). Its exclusions from the fingerprint would
  be structural, with no list of names. But 212 constructions in 26 test files and 4 in the code change shape, every
  reader becomes `query.asked.x`, and the sort and grouping are asked too, so the fingerprint still has two sources.
  The flat case class gives the same guarantees, and a forgotten name in `BESIDE` errs towards refusing a cursor.
- **A registry of parameter objects**, each with its name, parse, fingerprint and SQL. The refusals are between
  parameters, the SQL is 1,600 lines of statements that share one `matching`, and typed access to a field is lost.
- **A cask `ParamReader[Params]`**, so a route declares `search: Params`. The read hides behind an implicit that
  `RouteTableTests` cannot see in the source, and a failed read is answered in cask's words.
- **Named arguments kept, with tests over cask's `argSignatures`.** A missing argument is caught, a missing line of
  `Params(...)` is not, and all four copies stay.
- **The table read off `Params`' field names by reflection.** No `Api.Field` is named, so the route table goes blind.
- **"A description takes it" as a flag in the table.** `parse` would reach the table and its IDs (see the corrections).
- **The Guest refusal inside the parser.** It reads `RequestContext` and builds a `Response`; the parser's tests need
  neither.
- **Completeness tests alone as a first group.** The fields of a plain class cannot be walked, and the map's test is red
  until the routes change. Each test leads its own group instead.

## Out of scope

- `isFiltered`, `filtersOf` and `isNarrowed` in `SearchResultsController`: the review's candidate 7 (the results' scope
  as a closed type). Task 9 only re-points their reads.
- The browser's lists: `DEFAULTS`, `PLACES`, `PANEL_FILTERS`, `FILTERS` and `CLEARS` in `js/stores/search-params.js`,
  and `SCOPE_PARAMS` in `js/map/map-state.js`.
- The description inside the query, so that a count refuses it itself. It changes every `...Matching` method of
  `LibraryService` and their tests. A plan of its own.
- The folder as given kept beside its resolved folders, so the fingerprint could be taken at any time. Today its
  three callers take it before the search is resolved. A plan of its own, if wanted.
- `SearchQueries.matching`, the indexes, and the five other callers of `refusedView`.

## Open questions for Andrei

1. **A flat case class, or a value of what was asked inside `SearchQuery`?** Flat: same guarantees, about 40 lines
   deleted, no test rewritten; the exclusions are nine names held by a test. Nested: the exclusions are structural and
   the concept has a type, at the cost of 216 constructions rewritten and every read re-pointed.
   Recommended: flat. The plan is written for it.

## Grilling session

1. **What is the one value?** Two exist and stay: the request as spelled (`Params`) and the query. `Scope` stops being a
   third copy and holds the query. Other options: one value for all three (the raw text is still needed for the URL,
   the hidden fields and the panel's field), or a new filters type (question 9). Chosen because it deletes the most
   and adds no type.
2. **Where does the seam go, given cask's named arguments?** At the named values, behind `cask.QueryParams`. Other
   options: just after the route signatures (the four copies stay), or a cask reader type (hidden from the route table).
   Chosen because only it removes the by-name copies, and a JSON form is a second adapter of the same seam.
3. **What does `RouteTableTests` see then?** No ID arguments, and four named ID fields through the table. It learns
   to probe routes that accept `cask.QueryParams` with IDs in the query string. Another option is to derive the IDs
   from `Params` in the test, with a special case per route kind. The chosen test uses one rule and fails if route
   detection breaks.
4. **Who refuses unknown parameters?** The grid, itself. The map and the panel keep taking them, as the browser sends
   its whole search. Other option: the reader refuses for all (the map would refuse `sort`).
5. **Does the Guest refusal move into the reader?** Into `searchNamedIn`. Other options: the parser (impure), or each
   route (it can be forgotten). The 403 still comes before the 400.
6. **`Params` and `Scope`: one type?** Two. A route needs the text as spelled and the typed query. The duplication was
   between `Scope` and `SearchQuery`, and that goes.
7. **Does `layout` stay in `Params`?** No. It narrows nothing; the grid and the map hand it to `parse`. `Params` is then
   exactly the table, and `asSpelled` needs no exception.
8. **Does the table say what a description takes?** No (D13). Other option: a flag per line, which `parse` would have
   to read, pulling the IDs into every route that names a `parse`.
9. **Case class or a filters value?** Case class. Other option: a value of what was asked inside the query. Chosen
   because copies and the fingerprint get the same guarantees with no constructor rewritten (**Rejected**).
10. **How do the deliberate exclusions stay out of the fingerprint?** By name, in `BESIDE` and again in task 2's
    test. Other options: structure (question 9) or an annotation (heavier than nine names). A wrong name fails task 2.
11. **Does a changing fingerprint matter for open cursors?** No (D7). Today's hand-written list changes it the same way
    whenever a line is added.
12. **Should what was asked survive resolution?** Not here. `withFolderIds` still overwrites the folder, and the
    fingerprint is still taken first. See **Out of scope**.
13. **Is `toString` derived too?** No (D14). A field missing from a log line harms nothing; one logged by default
    could be a description.
14. **The map: `describe` and `bbox`?** Refuse the first by parsing as the map layout; drop the second before the
    parse. Other options: honor a description (a feature), or parse `bbox` (breaks a tested behavior for nothing).
15. **The panel: the whole table or its own fields?** The whole table (D11). Its own fields would be one more list.
16. **Does the URL come from the table?** Yes, for free (D12). The Results title's lists do not (candidate 7).
17. **How does `foundWithTriaged` include Triage?** It copies the parsed query with the Triage-inclusive view.
18. **Does the description go into the query?** Not here. It would let a count refuse a description itself, but it
    reaches every operation on a whole search (**Out of scope**).
19. **The browser's lists?** Named, not touched (D16). They hold rules of the page (what clears what), not only names.
20. **A glossary term?** None (D15). The module keeps its name, and `Scope` is the code's word already.
21. **Can tests come first, alone?** No (**Rejected**). Each group starts with its own.
22. **In what order?** A, B, C. Each is merged alone and leaves every suite green. A first, as B copies the query.
