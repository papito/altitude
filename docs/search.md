# Search: scopes, statements and pages

How a search goes from a request's parameters to SQL on two engines and back a page at a time: what it matches, its
sorts, groupings and cursor, the Search text, the Describe search, and the options of the Advanced search. Read it
before you change anything in `dao/sql/search/`, a `SearchDao`, `SearchService`, `SearchQuery`, `SearchCursor`,
`SearchRequestParser`, or a route that takes a search's parameters.

The words used here (Search text, Search source, Description, Weaker match, Filtered search, Exclusion, Sequence) are in
[CONTEXT.md](../CONTEXT.md). The browser's side is in `docs/ui/search-panel.md` and `docs/ui/results.md`. The map, the
Triage summary and the TODO rows read the same searches and are in `docs/organizing.md`.

## Do

- **Build every statement over a search from `SearchQueries.matching`, through `SearchQueries.statement`.** Then no
  count, map point or operation on a whole search can disagree with the grid, the CTEs that `matching` names are there,
  and a cursor's values are checked before they are bound.
- **Take a view's flags from `SearchQuery.repositoryView`, `TRIAGE_VIEW` and `viewOf`**, which the panel's options and
  the folder counts share with the search. A flag written anywhere else makes a count disagree with what a click finds.
- **Write a filter as a semi-join on `asset.id`**, never as a join, which would list and count an asset twice.
- **Add a field to `SearchQuery.ALIKE_FOR_A_STACK` only if it finds all of a Stack's assets or none.** For any other,
  the search would lose an asset that a Stack hides (**Stacks in the results**).
- **Take a new parameter through every place that has to know it** (**A new search parameter**). Two fail in silence
  when missed: the Results title's lists and the browser's store.
- **Give a page one total order, the same in its slice, its cursor comparison and its last `ORDER BY`**: the group, the
  sort, then the asset's ID, with NULLs in one place. Where two of them differ, a page repeats or skips rows. Continue a
  page by its cursor alone, never by a page number or an `OFFSET`.
- **Spell a capture day with `SearchDialect.day` or `BaseDao.dayOf`, and write no `NULLS FIRST` or `NULLS LAST` where an
  index can give the order.** Any other spelling loses the index, and the search reads the whole Library.
- **Read the plan of a changed statement on both engines over a seeded Library** (`SearchPlans.atScale`, a test trait).
  Over a test's few rows every index costs the same, so a plan there proves nothing.
- **Write the Search document in the transaction that changes what it holds**, with `SearchService.indexAsset`, or
  `indexAssets` for several assets. A document changes with the file name and with the asset's own values, so also when a
  Custom field is deleted or its Presets are turned on or off. Both methods take IDs and read what is stored, so call them
  after the change is written.
- **Never copy a Preset, or the name of a Person, a Location, a Category, a folder or an album, into a Search document.**
  These are read as the search runs, so a rename, a merge or a move shows in the next search with nothing to reindex.
- **Split text into words with `SearchWords` alone**: the documents, the names and the typed text have to agree on what
  a word is.
- **Resolve a search again for every page, and fingerprint what was asked**, not what it resolved to: the folder as
  given, the text as typed, a date range as its days.
- **Read what a page's cells need in one statement a page**, after its rows, and in none where no asset of the page
  needs it, as `folderPathsOf`, `locationsOf`, `unreadableOf` and `todosOf` in `SearchResultsController` do.
- **Embed a description before the transaction, and rank inside `TransactionManager.withVectorSearch`** (**A vector
  search of a limit**, `docs/database.md`). A pass of the text tower holds no connection.
- **Never log a description but in `SearchService.logDescribed`**, which escapes it.

## Search results and date grouping

`LibrarySearchService.search` and `searchGrouped` resolve the search (`SearchService.withResolvedScope`) and read the
page in one snapshot. The root folder is no folder filter, since a triaged asset may be in no folder; any other folder
is itself and every folder below it. A query whose Search text was not resolved is refused, not searched by its
documents alone.

Choose a count by what it is for. `LibrarySearchService.count` is exact, for a number an operation is confirmed with,
and counts the assets that Stacks hide too. `cappedCount` stops one past `SearchQuery.totalCap`, for a number that is
only shown. `SearchService.matchingIds` reads the ID of every result, however many, for an operation on a whole search.
None of them knows of a description, which is not part of the query.

### Stacks in the results

A search finds a Stack as its primary alone. `SearchQueries.matching` leaves the hidden assets out, so every page,
total, group count, map point and folder count has the same rule:

| Search | Leaves out | Costs |
|---|---|---|
| A view, or a folder of it | An asset that names a primary | A test on the index that the search reads anyway |
| With any other filter (`SearchQuery.canSplitStacks`) | An asset whose primary the search finds too | The primary, by its key, for each hidden match |
| The Trash | Nothing: a purge must not take an asset that nobody saw | |

- An asset that a search finds without its primary, such as the one frame with a Person's Face, stands for itself. No
  search may lose it.
- The first form rests on **Stacks** (`docs/library-operations.md`): a hidden asset is always in the folder and the
  Triage state of its primary. That is also why the count of a folder is the sum of the counts below it.
- The primary is looked for without the Exclusions, the map area, the Triage subset and the description
  (`SearchQuery.ofPrimaries` says why). So a pin does not count a hidden asset whose primary has no position, a to-do of
  a hidden asset is not counted, and a description ranks the primary for its Stack. A grid grouped by Location does not
  list a hidden asset at a Location that its primary is not at. A search of that Location shows it.
- **An operation takes the hidden assets with their primary**, so its number is `LibrarySearchService.countTaken`: the
  matches, and those they hide (`SearchQueries.countHidden`). Read these from the assets that name a primary. Looking a
  hidden asset up for each match took 1.4 s instead of 45 ms in a Library of 500,000.
- PostgreSQL plans the test of the primary as an anti-join (`SearchDialect.standsForItself`), by the primary's key for a
  page and by a hash where it counts every match. Written with an `OR` it ran the whole search a second time for each page.
- A count that is about what assets hold, and not about results, sets `showsHidden`, as a Person's number of Faces does.

### Pages and totals

A page picks narrow rows (ID, day, sort value) after its cursor's anchor, one more than it shows, and joins only those
it shows to `asset`, so it reads in full no row of the pages before it. Only a first page counts its matches, up to
`Const.Search.TOTAL_CAP`; one past it means more.

**Results are live.** A cursor holds values, not a row, so deleting its anchor or adding an asset before it neither
skips nor repeats. An asset whose place moves while the results are paged, such as one changed under the Date Updated
sort, can come again. The grid drops a cell that it already holds, since the server keeps no record of what it was shown
(**Infinite scroll + lazy load**, `docs/ui/results.md`).

**NULLs in a page.** A range never reaches NULL. Of the sorts only the capture time can be NULL in a match, so where the
engine puts NULL last, the undated rows come from a second slice. Its guard is in its `LIMIT`: with a guard in `WHERE`,
SQLite would scan the undated rows anyway. A cursor comparison asks `SearchDialect.nullsFirst` where the engine puts
them. Over a computed value or a materialized relation, which no index orders, an explicit `NULLS LAST` costs nothing.
In a slice that joins a `UNION ALL`, cast a NULL, which PostgreSQL would take as text.

**Which sorts an index gives.** Only the two dates. Neither engine reads the capture-day index in order for the time
alone, so a flat page by capture time orders by the day first, and its cursor carries the day. The file name, the last
update, the size and the dimensions have no index on purpose, as it would cost every write: a page sorts its matches and
keeps its slice.

**Date ranges** include both ends, and either may be open. Date Taken is by the camera's wall-clock day, and an asset
with no capture time is in no range. Date Imported is by the server's days, and compares `created_at` bare with the
instants where they begin: a day expression there would lose `asset_search_created`.

### The cursor

`SearchCursor` is an opaque token with a position and the fingerprint of its search. It gives neither access nor SQL:
every request applies its filters and its gates again.

- A cursor of another search is a 400. The fingerprint covers every field of `SearchQuery` but those that
  `SearchQuery.BESIDE` names, such as the page size, the Exclusions and the tuning limits. A new field is in it unless
  it joins that list.
- The fingerprint does not guard the values, since a token can be edited by hand. `statement` refuses a sort value of
  another kind than the sort's, and a group key is read through `cursorKey` as its column's type. A new part of the
  position needs such a check, or an edited token fails its statement: a 500 where a 400 is due.
- Raise `SearchCursor.VERSION` when the token holds something else than before, so that an old one is refused and not
  misread.
- A page's cursor is on its last cell by position, since under a Location grouping the page's last asset can have an
  earlier cell too. A continuation is a 204 when the rows past its cursor are gone.

### Grouping

Three statements share one shell, and each reads the page, the count of each group on it and a first page's total at
once, however many groups the page has. The sort applies within a group, and a group's count is of all its matches, on
this page or not.

On SQLite a sort term that an index could order draws the planner away from the day index, and every match is then
sorted. `SearchDialect.secondarySort` puts a unary `+` on it, so write the order within a group through
`orderWithinGroup`.

**Group by Location** lists an asset under each Location it is in, so the groups' counts can add up to more than the
total. The groups are in the sidebar's **Path order** (`docs/organizing.md`), which is fixed, and the matches in no
Location come last.

**Group by Sequence** orders the Sequences by their first capture, oldest first, with the matches in no Sequence last.
That capture is over every frame that carries the Sequence, in the Trash or not and whatever the search matches of it.
So a recycle, a restore or a narrower search never moves a group between pages, and a header can show the time of a
frame that is not in the results.

It still moves when the frames that carry the Sequence change, as with a sort out of Triage, an Undo or a purge.
So a cursor tells its own Sequence by the ID before the first capture, and repeats none of its frames. Another group
that moved past the cursor comes again, under a second header.

Only a frame in Triage carries a Sequence. In another view `groupBy=sequence` is no grouping rather than a 400, since
the client keeps its grouping across views: the results name the grouping used, and the URL the one asked for.

## Text search

Text with no usable term is no text everywhere: no filter, no Relevance, and no refusal in the Trash. A term is looked
for in seven Search sources (`SearchSource`). Six are names, a Preset's value among them, resolved to IDs in memory as the
search runs (`SearchService.resolveText`). The seventh is the asset's Search document, which is stored and which the
engine matches.

- **A name and a document match by one rule, spelled three times**: `SearchTerm.isIn` for a name, and `textMatch` in
  each `SearchDialect` for a document. Change them together.
- **A source of a Feature that is off is not read** (`SearchSource.feature`), so no name of a folder, an album, a Location or
  a Person gives away what the page hides.
- **A source is true or false for an asset, never NULL.** The text negates its sources, and a negated NULL would drop
  the asset from an exclusion. `inFolders` guards the folder, which a triaged asset may not have.
- **Keyword, text and URL values are searched, and no others** (`CustomFieldType.isSearched`): a Preset as a name, a value
  of the asset's own in its Search document. A URL is searched without its scheme, or "https" would find every asset that
  has one. A typed term loses the scheme that it starts with too, so that a pasted address finds its value. Both go
  through `SearchWords.withoutScheme`.
- **A Search document holds the file name, then the asset's own values, with a separator between them**
  (`TEXT_SEPARATOR`). The engines index it as a word that no Search text can contain, so a phrase never runs from one text
  into the next.
- **Words and documents have a maximum length.** `SearchWords` cuts every word to 500 characters, so a longer one is found
  by its start. A document ends at 250,000 characters: the part of a value past that is saved but not found. PostgreSQL
  gives all words after the 16,383rd of a document the same position, so it can miss a phrase there that SQLite finds.

**Two ways to match.** In the snapshot of the page, a probe (`SearchDao.probeText`) first reads the hits of each group
that excludes nothing, up to `Const.Search.TEXT_PROBE_LIMIT`:

| Path | When | How the text is matched |
|---|---|---|
| Selective | At least one group has no more hits than the limit | The assets that are hits of every such group are the candidates, read by primary key. The other groups, the exclusions and the Relevance are an `EXISTS` each, by an index that leads with the asset |
| Broad | No such group, or exclusions alone | Each source of each term is a `MATERIALIZED` CTE, built once however often the statement tests it |

With no candidate the search answers with nothing and reads no asset: a read in `jdbc.SearchDao` asks `matchesNothing`
first. A new source needs an index in each direction, one that leads with its ID and carries the asset, and one that
leads with the asset and carries its ID. Otherwise one of the two paths scans. A lone excluded term is an anti-join,
which each engine plans well in one spelling only (`SearchDialect.excludes`).

**Relevance** adds up, for each group, the best source any of its alternatives matched in; an exclusion scores nothing.
Equal scores are in order of the newest capture time, then the ID. It is a scored sort (`SearchSort.isScored`): a
statement computes the score once, into `scored`, and its slice, cursor and order read it there.

## Describe search

A description ranks the still images that the search's other filters match by how much they look like it. The filters
decide which assets are ranked, never where they stand. A Video, an animated image and an image without a Scene
embedding are never in it.

- **The description is beside the query, not in it** (`SearchRequestParser.Scope.description`). A route that counts or
  acts on everything a search matches refuses a description first, or it takes every asset the filters match.
- `search.describe.min_probability` (read as the least cosine) and `search.describe.max_results` end the results,
  whatever the filters. `Const.Search.TOTAL_CAP` bounds the second, so a Describe search's total is always exact.
- `sort=similarity` is the default with a description, also beside Search text. Ungrouped, it is the ranking's own order
  and the query names no sort.
- The ranked rows are `matching` itself, ordered and limited by the vector search. Never rank first and join the filters
  after: the limit would then cut assets that the filters had yet to drop.
- Every page ranks again. The order is the exact cosine distance, then the ID, on both engines and in both of the shapes
  below.

**PostgreSQL** chooses between two shapes for each page (`postgres.SearchDao.rankingFor`), by a count of the matches
that have an embedding. An unfiltered description is counted too: the index holds every Library's embeddings, and a
search of a small Library beside a large one would walk all of it.

| Shape | When | What breaks it |
|---|---|---|
| Exact (`rankedExactly`) | At most `Const.Search.DESCRIBE_EXACT_LIMIT` matches | Ordering by the `halfvec` cast that `asset_describe` is built on, which lets the planner take that index. Dropping `OFFSET 0`, which computes each distance twice |
| Index (`rankedByIndex`) | More | Ordering by anything but that cast, which scans the matches. Filters outside the inner select, which then drop rows after the limit. The cutoff inside it, which sends a description with nothing near enough through the whole index |

The limit is an estimate (its comment has the figures), and the index is approximate, so it can miss a row. A cursor
continues from one shape in the other, when the count crosses the limit between two pages.

**SQLite** has no vector index: `vector_full_scan` reads every Library's embeddings, whatever the filters, and the
matches join it by `rowid`. The scan has to run once, as the outer side of the join, which `MATERIALIZED` sees to: as
the inner side, it would read every embedding again for each match.
What a description costs on each engine, measured once, is at `SearchQueries.described`.

### Weaker matches

The match threshold ends a Describe search far down a ranking whose tail looks little like the description, so the
results say where that tail begins. A result is a Weaker match when its cosine is under
`search.describe.weaker_match_ratio` of the best match's. It is a fraction because each description has a scale of its
own. Short descriptions tend to score lower throughout the ranking.
See [A description's weaker matches](curation-batch-detection.md#a-descriptions-weaker-matches) for the calibration.

- The line is read off the whole ranking, so it is the same on every page. One page names it, the one whose first row
  under the line follows a row above it. If the best match changes between two pages, the header can come twice or not
  at all.
- A row is compared with the line twice, in SQL (`SearchQueries.IS_WEAKER`) and in Scala
  (`jdbc.SearchDao.weakerMatches`). Keep the two in step, or the count and the header disagree.

### Sorted or grouped

Under another sort, or grouped, a Describe search is read in two parts (`DescribedPart`): the matches above the line,
then the weaker ones, each sorted and grouped as asked. The second comes under the Weaker matches' header, so a day with
matches on both sides of the line is two groups.

- For a part, the description is one more filter of `matching` (`SearchQuery.described`, set by `SearchService` alone),
  so every statement works among a part unchanged. Its ranking is of the same filters without it (`undescribed`).
- A cursor continues one part, which its fingerprint names. A page that ends the first part goes on with the second from
  its start. A page that is full by then still asks for one weaker row, and its cursor stays the first part's last row.

## Search requests

`SearchRequestParser.searchParameters` is the one list of a search's parameters: each under the name a request spells
it with, and the field of `Params` it sets. `paramsNamedBy` reads a request's named values through it, and `parse` turns
the `Params` into a `Scope`: the request as spelled, the `SearchQuery` of its filters, and the description beside it.
The results, the map's cells and bounds, an operation on a whole search and the panel's form are all parsed this way,
and the comment of `parse` says what it refuses. A GET route takes its whole query string (`cask.QueryParams`) and reads
its search with `BaseController.searchNamedIn`, which also refuses a Guest a view it does not see. A JSON form is read
by `BatchOpForm.wholeSearch`. What the parser does not show:

- **An unknown view** is read as Browse by the results, and refused for an operation on a whole search.
- **An unknown parameter** is a 400 from the results. The map and the panel ignore it, because the page sends them its
  whole search, the grid's sort and paging included.
- **What only the Advanced search combines** (a date range, several people or Locations, or two of the Search text, a
  folder, a person and a Location) is refused beside an album or a subset. The browser's store drops those two by the
  same rule (`combinesFilters` in `static/js/stores/search-params.js`), so change both.
- **`layout=map`** ignores the grouping, the paging and `bbox`, which is for the grid of a crowded pin alone (**Map**,
  `docs/organizing.md`).

**IDs that name nothing.** A Filtered search (`SearchResultsController.isFiltered`) is titled by a chip for each filter
(**Results title**, `docs/ui/results.md`), read on a first page alone. An ID in it that names nothing in the Library
matches nothing and has no chip. In any other search an unknown one is a 404. Of a folder, an album or a Location the 404
also names the parameter (`Api.Field.NOT_FOUND_HEADER`), so that the page searches on without it, since each can be deleted
while a page lists it or shows what it holds.

### A new search parameter

1. `Api.Field.Search`, then `SearchRequestParser`: a field of `Params` with the name the request spells, its line in
   `searchParameters`, and its rule in `parse`, which builds the query. Clear it in `descriptionOf` if a description
   takes it, or it is refused beside one.
2. `SearchQuery`: the field, and its line in `toString` unless it must stay out of the logs.
3. `SearchQueries.matching`, and an index for it (**Search indexes**).
4. `isFiltered`, `filtersOf` and `isNarrowed` in `SearchResultsController`, if the Results title names it.
5. The browser's store (**Search parameters**, `docs/ui/search-panel.md`).

### A new sort field

1. `Const.Search.SORT_FIELDS`, and an option in the Sort menu of `includes/search_results`.
2. A rule in `SearchDialect.readsAs` for the kind of its values. Without one its first cursor fails (`SearchSqlTests`).
3. Its column: a field of `AssetRow`, or, for one no read of an asset should carry, a branch of
   `SearchQueries.sortColumn`, as `filename_sort` and `updated_at` have.
4. A value on every match. A flat page reads one slice under a bound that no NULL passes, so the rows without a value
   would be lost: only the capture time has the second slice.
5. If its value is large, the cursor carries something short to compute it from, as the file name sort's carries the
   name (`SearchService.cursorAt`, `SearchQueries.cursorSortValue`).
6. If it is computed, `SearchSort.isScored` and `SearchQueries.scoredCte`.

`SearchCursorTests` walks every field of `SORT_FIELDS` in both directions, flat and grouped.

### A new grouping

1. `GroupBy`, `SearchGroupKey` (what its cursor remembers, and `continues`), a statement in `SearchQueries`, its branch
   in `jdbc.SearchDao.searchGrouped`, and its refusals in `SearchResultsController.parseGrouping`.
2. A group order that ends in the group's ID, and that neither the filters nor a recycle moves. The matches in no group
   come last, in a slice of their own.
3. The header in `htmx/results_grid_grouped`, and an option in the Group menu. Where an asset can be in two groups, a
   cell ID that names the group, as `asset-<id>-in-<locationId>` does.

### A whole search's parameters

`BatchOpForm.wholeSearch` is the one reader of a request of a Batch op on everything a search matches, for its dialog
and its submit (**An operation on a whole search**, `docs/library-operations.md`). It reads the request through the
parser's list of parameters (`paramsNamedBy`), and the dialog writes back what was given as hidden fields
(`Params.asSpelled`). A field that narrows nothing (the sort, the grouping, the layout, paging) is ignored, so a client
sends its search as it is.

It is stricter than the results, because a search read without its view, a filter or an Exclusion is a search of more
assets. So it refuses a missing or unknown view, a view the op does not act in, a `personId` or `locationId` that names
no ID, and picked assets beside the search. An empty body thus never sorts the whole of Triage, and a purge of one asset
is never read as a purge of the Trash.

The Exclusions enter a query in `WholeSearch.query` alone, as an excluded asset stays in the grid. A route that states a
count calls `refuseDescription` first, which `counted` does not.

### Folder paths

Each cell has the path of its asset's folder, a deleted one's too, for the Trash. The controller reads a page's paths
with `FolderService.getPaths`, in every view and whether or not the browser shows the field, which the server does not
know. Never use `getAll` there: it reads every folder of the Library for each page scrolled to. How the page keeps a
path current is **Folder path row** (`docs/ui/results.md`).

## Advanced search options

`SearchPanelController` serves the options of the folder, People and Locations fields, and the form filled in from a
search. A Guest has the panel too, so each options route asks `refusedView`, and the form reads its search as the
results do (`searchNamedIn`). The panel itself is **Advanced search panel** (`docs/ui/search-panel.md`).

- **A folder, a Person or a Location is an option where a search of it finds something** in the `view` and `triaged` of
  the panel's pick. None of the three runs `matching`, so keep them in step with it:
  - A folder or a Location is asked by an `EXISTS` that stops at its first asset (`jdbc.SearchDao.holding`), which
    repeats the conditions that `matching` starts with. So an option costs the same however large the Library is, where
    a count would read the Library for each letter typed.
  - A Person's number comes from the stored `num_of_faces` and the triaged assets (`PersonService.getListedSearchable`),
    over the four flags of `SearchQueries.searchablePeople`, spelled again. `SearchServiceTests` holds the two to one
    answer.
- **Only the names that may be offered are asked**, as many at a time as are offered (`SearchService.offered`), and the
  limit is on what is left.
- **A field that picks a destination says so** with `picksDestination=true`, since an empty folder is as good a
  destination. A missing `view` cannot mean it: a Guest's panel sends none.
- An option matches the typed text by its own name alone, so text that names a Category offers none of its Locations.
- The form names its chips by ID (`SearchService.filterNames`), never from the options. A person already chosen can be
  hidden or unnamed, as the People tab can scope a search to one. An ID that names nothing has no chip and is no 404, so
  the panel shows what is left of a bookmarked search.

## Search indexes

The indexes a search reads are in both `all.sql`, each with a comment that names its reads. Read them before you add a
filter or a sort, and change both files together.

- **The two search indexes answer a page and its count without the table.** Each carries the ID, the triage flag, the
  Stack's primary and the other index's date, so that a page sorted by one date within a range of the other tests the
  range on the index. `asset_search_date_taken` carries the folder as well. A filter on any other column reads the table
  for every match it tests: carry the column too, or give the filter an index of its own.
- **The triage indexes are partial** (`WHERE is_triaged`), so that Triage costs what triage holds. SQLite uses one only
  where the flag is bound as a number, as a typed query and `nativeBool` do (**DAO / Service Layer**,
  `docs/database.md`).
- **A test in a select list is correlated with the asset.** No planner turns an `IN` there into a join: for the Unknown
  people to-do it would read every Library's Faces (`unknownPeopleFilter`).
- **The row a search reads stays narrow.** PostgreSQL moves the metadata JSON out of line (`toast_tuple_target`), and
  SQLite's large columns are declared last, the most read first. A new one joins them there.

## Capture times and positions

- **`original_created_at` is the camera's wall clock, with no zone.** Parse, bind and read it as a `LocalDateTime`,
  never through an instant, or its day depends on the server's zone. It is NULL where no capture time was found: never
  fall back on the import time.
- **`CaptureDateResolver` and `GeoLocationResolver` read only what is stored** (the extracted metadata, the file name),
  so that a later backfill needs no file. They run as a file is read: at import, and when a rewritten External file is
  refreshed (**A file that was rewritten**, `docs/external-folders.md`). Nothing edits a time or a position.
- **The order of the resolver's sources is by meaning, not by time**, and its comments say why each stands where it
  does. A source with no time of day must never pass for the camera's clock: it reads as midnight, and a day's frames
  could become one Sequence (`SequenceRule.CameraClockSources`).
