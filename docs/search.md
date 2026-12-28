# Search: scopes, statements and pages

From a request's parameters to SQL on two engines and back, a page at a time. The browser's side is in
[search-panel.md](ui/search-panel.md) and [results.md](ui/results.md). The map, the Triage summary and the TODO rows
read the same searches and are in [organizing.md](organizing.md).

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
- **Keep the spelling that an index is built on**, or the search reads the whole Library: a capture day through
  `SearchDialect.day` or `BaseDao.dayOf`, an import time compared bare, and no `NULLS FIRST` or `NULLS LAST` where an
  index can give the order.
- **Read the plan of a changed statement on both engines over a seeded Library** (`SearchPlans.atScale`, a test trait).
  Over a test's few rows every index costs the same, so a plan there proves nothing.
- **Write the Search document in the transaction that changes what it holds**, with `SearchService.indexAsset` or
  `indexAssets`, after the change is written, as both read what is stored. It holds the file name and the asset's own
  values, so it also changes when a Custom field is deleted or its Presets are turned on or off.
- **Never copy a Preset, or the name of a Person, a Location, a Category, a folder or an album, into a Search document.**
  These are read as the search runs, so a rename, a merge or a move needs no reindexing.
- **Split text into words with `SearchWords` alone**: the documents, the names and the typed text have to agree on what
  a word is.
- **Resolve a search again for every page, and fingerprint what was asked**, not what it resolved to: the folder as
  given, the text as typed, a date range as its days, a picked value even if it is gone.
- **Run no statement on picked Field values that `SearchService.withResolvedScope` has not resolved.** The SQL tests
  neither that a Preset is of the field it is picked in, nor that a field picked with Yes or No is a boolean one, so an
  unresolved pick can find assets it should not.
- **Read what a page's cells need in one statement a page**, after its rows, and in none where no asset of the page
  needs it (`SearchResultsController.cellReadsOf`).
- **Embed a description before the transaction, and rank inside `TransactionManager.withVectorSearch`** (**A vector
  search of a limit**, `docs/database.md`), so that a pass of the text tower holds no connection.
- **Never log a description but in `SearchService.logDescribed`**, which escapes it.

## Search results and date grouping

Choose a count by what it is for:

- `LibrarySearchService.count` is exact and counts the assets that Stacks hide too: the number an operation is confirmed
  with.
- `cappedCount` stops one past `SearchQuery.totalCap`: a number that is only shown.
- Neither knows of a description, which is not part of the query.

### Stacks in the results

A search finds a Stack as its primary alone, and `SearchQueries.matching` leaves the hidden assets out:

| Search | Leaves out |
|---|---|
| A view, or a folder of it | Every asset that names a primary, without looking for it. This rests on **Stacks** (`docs/library-operations.md`): a hidden asset is in the folder and the Triage state of its primary |
| With a filter that can part a Stack (`SearchQuery.canSplitStacks`) | An asset whose primary the search finds too. One found without its primary, such as the one frame with a Person's Face, stands for itself: no search may lose it |
| The Trash | Nothing: a purge must not take an asset that nobody saw |

- **An operation takes the hidden assets with their primary**, so its number is `LibrarySearchService.countTaken`: the
  matches, and those they hide.
- A count that is about what assets hold, and not about results, sets `showsHidden`, as a Person's number of Faces does.

### Counts of Field values

The number beside a value in the explorer's Fields tab is what the search on show would find with that value as the only
pick in its field (`CustomFieldValueService.countByValue`). What keeps it right after a change of values is in
**The Fields tab's counts** (`docs/organizing.md`).

- **Never filter results by the bitmaps in memory (`FieldValueIndex`).** One that is out of date may show a wrong number,
  but never wrong assets.
- **A count applies the picks itself**, so change `SearchQueries.assetsWith` and `AssetMask.withPicks` together. SQL reads
  the matches of the search without its picks once (`SearchQueries.mask`), and the bitmaps then narrow them for each field.
- **A count has its own rule for what Stacks hide**, so change it together with `matching`. `mask` reads `unfolded`, with
  the primary of each hidden asset, and `AssetMask` leaves out a hidden asset if the search finds its primary and that has
  the value too. A primary is found if it is a match itself, but beside a filter that `SearchQuery.ofPrimaries` drops it
  need not be one: there SQL decides (`primariesAreMatches`).
- **Yes and No are values of a boolean field alone**, for the filter and for the bitmaps. A keyword typed as "true" has the
  same `value_key`.
- Load the bitmaps before the transaction that reads the matches. A transaction that is already open may not see the
  latest change of values, and the bitmaps it loads would be kept.
- Only a few requests count at once (`countTurns`), or they would hold every read connection. The values come without
  numbers, which is not the same as 0, for a description, and where a request gets no turn or runs out of time.

### Pages and totals

**Results are live.** A cursor holds values, not a row, so deleting its anchor or adding an asset before it neither skips
nor repeats. An asset whose place moves meanwhile, as under the Date Updated sort, can come again. The grid drops a cell
that it already holds, since the server keeps no record of what it was shown (**Infinite scroll + lazy load**,
`docs/ui/results.md`).

**Sorts without an index.** The file name, the last update, the size and the dimensions have none on purpose, as it would
cost every write: a page sorts its matches and keeps its slice.

### The cursor

`SearchCursor` is an opaque token with a position and the fingerprint of its search. It gives no access: every request
applies its filters and its gates again.

- A new field of `SearchQuery` is in the fingerprint unless it joins `SearchQuery.BESIDE`.
- The fingerprint does not guard the values, since a token can be edited by hand. A new part of the position needs a
  check of its kind, as `requireCursorFits` and `cursorKey` make, or an edited token is a 500 where a 400 is due.
- Raise `SearchCursor.VERSION` when the token holds something else than before, or an old one is misread.
- A page's cursor is on its last cell by position: under a Location grouping its last asset can have an earlier cell too.

### Grouping

Write the order within a group through `orderWithinGroup`. On SQLite a sort term that an index could order draws the
planner away from the day index, and every match is then sorted.

**Group by Location** lists an asset under each Location it is in, in the sidebar's **Path order**
(`docs/organizing.md`), and the matches in no Location last.

**Group by Sequence** orders the Sequences by their first capture, over every frame that carries the Sequence, in the
Trash or not and whatever the search matches of it. So a recycle, a restore or a narrower search never moves a group
between pages, and a header can show the time of a frame that is not in the results. A sort out of Triage, an Undo or a
purge still moves one. So a cursor recognizes its own Sequence by the ID, ahead of the first capture, and repeats none
of its frames. Another group that moved past the cursor comes again, under a second header.

## Text search

A term is looked for in the Search sources (`SearchSource`). The names, a Preset's value among them, are resolved to IDs
in memory as the search runs (`SearchService.resolveText`). The Search document is stored, and the engine matches it.

- **A name and a document match by one rule, spelled three times**: `SearchTerm.isIn` for a name, and `textMatch` in
  each `SearchDialect` for a document. Change them together.
- **A source of a Feature that is off is not read** (`SearchSource.feature`), so no name of a folder, an album, a
  Location or a Person gives away what the page hides.
- **A source is true or false for an asset, never NULL.** The text negates its sources, and a negated NULL would drop
  the asset from an exclusion, as `inFolders` prevents for one in no folder.
- **Only the values of a type with `CustomFieldType.isSearched` are searched**: a Preset as a name, a value of the
  asset's own in its Search document.
- PostgreSQL gives all words after the 16,383rd of a document the same position, so it can miss a phrase there that
  SQLite finds.
- **A new source needs an index in each direction**, one that leads with its ID and carries the asset, and one that
  leads with the asset and carries its ID. The text is matched in one of two ways, and without both indexes one of them
  scans. If a group has few hits (`SearchDao.probeText`), they are the candidates, and the other sources are probed by
  asset. If none has, each source is read whole into a `MATERIALIZED` CTE.
- A new read in `jdbc.SearchDao` asks `matchesNothing` first, or a text with no candidate reads the Library.

## Describe search

A description ranks the still images that the search's other filters match by how much they look like it.

- **The description is beside the query, not in it** (`SearchRequestParser.Scope.description`). A route that counts or
  acts on everything a search matches refuses a description first, or leaves the counts out. Otherwise it takes every
  asset the filters match. To act on the strong matches of a description, act on the IDs that
  `LibrarySearchService.strongMatches` lists.
- **Rank `matching` itself.** Ranked first and filtered after, the limit would cut assets that the filters had yet to
  drop.
- Every page ranks again, by the exact cosine distance, then the ID, on both engines. PostgreSQL ranks few matches one by
  one and more through its approximate index (`postgres.SearchDao.rankingFor`), and a cursor continues from one in the
  other when the count crosses the limit between two pages.
- Small rewrites of these statements lose the plan. Read the comments of `rankedExactly` and `rankedByIndex`
  (`PostgresSearchDialect`) and of `SqliteSearchDialect.ranked` first. SQLite has no vector index and reads every
  Library's embeddings, whatever the filters.

### Weaker matches

A result is a Weaker match when its cosine is under `search.describe.weaker_match_ratio` of the best match's
([calibration](curation-batch-detection.md#a-descriptions-weaker-matches)). The line is read off the whole ranking, so it
is the same on every page, and the one page that crosses it names it. If the best match changes between two pages, the
header can come twice or not at all.

A row is compared with the line in SQL (`SearchQueries.IS_WEAKER`) and in Scala (`jdbc.SearchDao.weakerMatches`). Keep the
two in step, or the count and the header disagree.

### Sorted or grouped

Under another sort, or grouped, a Describe search is read in two parts (`DescribedPart`): the matches above the line,
then the weaker ones under their header, each sorted and grouped as asked. So a day with matches on both sides of the
line is two groups. For a part, or for the whole ranking where none is named, the description is one more filter of
`matching` (`SearchQuery.described`, set by `SearchService` alone), so every statement works on it unchanged. A cursor
continues one part, which its fingerprint names.

## Search requests

`SearchRequestParser.searchParameters` is the one list of a search's parameters, and every reader of a search goes
through it and `parse`. A GET route takes its whole query string (`cask.QueryParams`) and reads its search with
`BaseController.searchNamedIn`, which also refuses a Guest a view it does not see. A JSON form is read by
`BatchOpForm.wholeSearch`.

- **An unknown parameter** is a 400 from the results. The map and the panel ignore it, because the page sends them its
  whole search, the grid's sort and paging included.
- **An ID that names nothing in the Library** matches nothing in a Filtered search (`SearchResultsController.isFiltered`)
  and has no chip. In any other search it is a 404. Of a folder, an album or a Location the 404 also names the parameter
  (`Api.Field.NOT_FOUND_HEADER`), so that the page searches on without it.

### A new search parameter

1. `Api.Field.Search`, then `SearchRequestParser`: a field of `Params` with the name the request spells, its line in
   `searchParameters`, and its rule in `parse`. Clear it in `descriptionOf` if a description takes it, or it is refused
   beside one.
2. `SearchQuery`: the field, and its line in `toString` unless it must stay out of the logs.
3. Its filter in `SearchQueries.unfolded` and nowhere else, since the results and the counts of Field values both read
   that, and an index for it (**Search indexes**).
4. `isFiltered`, `filtersOf` and `isNarrowed` in `SearchResultsController`, if the Results title names it.
5. The browser's store (**A new parameter on the client**, `docs/ui/search-panel.md`).

### A new sort field

1. `Const.Search.SORT_FIELDS`, and an option in the Sort menu of `includes/search_results`.
2. A rule in `SearchDialect.readsAs` for the kind of its values. Without one its first cursor fails.
3. Its column: a field of `AssetRow`, or, for one no read of an asset should carry, a branch of
   `SearchQueries.sortColumn`, as `filename_sort` and `updated_at` have.
4. A value on every match. A flat page reads one slice under a bound that no NULL passes, so the rows without a value
   would be lost: only the capture time has the second slice.
5. If its value is large, the cursor carries something short to compute it from, as the file name sort's carries the
   name (`SearchService.cursorAt`, `SearchQueries.cursorSortValue`).
6. If it is computed, `SearchSort.isScored` and `SearchQueries.scoredCte`. That CTE also holds the matches of a flat page or
   a day grouping where the engine would read them again for the totals (`SearchDialect.readsMatchesOnce`).

### A new grouping

1. `GroupBy`, `SearchGroupKey` (what its cursor remembers, and `continues`), a statement in `SearchQueries`, its branch
   in `jdbc.SearchDao.searchGrouped`, and its refusals in `SearchResultsController.parseGrouping`.
2. A group order that ends in the group's ID, and that neither the filters nor a recycle moves. The matches in no group
   come last, in a slice of their own.
3. The header in `htmx/results_grid_grouped`, and an option in the Group menu. Where an asset can be in two groups, a
   cell ID that names the group, as `asset-<id>-in-<locationId>` does.

### A whole search's parameters

`BatchOpForm.wholeSearch` is the one reader of a request of a Batch op on everything a search matches, for its dialog
and its submit (**An operation on a whole search**, `docs/library-operations.md`).

- **It is stricter than the results**, because a search read without its view, a filter or an Exclusion is a search of
  more assets: an empty body would sort the whole of Triage. Its comment lists what it refuses. Never relax one of these
  to a default. Only what narrows nothing (the sort, the grouping, the layout, paging) is ignored.
- **The Exclusions enter a query in `WholeSearch.query` alone**, as an excluded asset stays in the grid.
- **A route that states a count calls `refuseDescription` first**, which `counted` does not.

### Folder paths

Each cell has the path of its asset's folder, a deleted one's too, for the Trash. The controller reads a page's paths
with `FolderService.getPaths`, whether or not the browser shows the field, which the server does not know. Never use
`getAll` there: it reads every folder of the Library for each page scrolled to.

## Advanced search options

`SearchPanelController` serves the options of the folder, People and Locations fields, and the form filled in from a
search (**Advanced search panel**, `docs/ui/search-panel.md`). A Guest has the panel too, so each options route asks
`refusedView`.

- **A folder, a Person or a Location is an option where a search of it finds something** in the `view` and `triaged` of
  the panel's pick. No option runs `matching`, so keep these in step with it by hand:
  - `jdbc.SearchDao.holding` repeats the conditions that `matching` starts with, for a folder or a Location.
  - `PersonService.getListedSearchable` spells the four flags of `SearchQueries.searchablePeople` again.
- **Ask `holding` only about the names that may be offered**, as many at a time as are offered (`SearchService.offered`).
  A count, or a test of every name, would read the Library for each letter typed.
- **A field that picks a destination says so** with `picksDestination=true`, since an empty folder is as good a
  destination. A missing `view` cannot mean it: a Guest's panel sends none.
- **The form names its chips by ID** (`SearchService.filterNames`), never from the options: a person already chosen can
  be hidden or unnamed.

## Search indexes

The comments of the indexes in both `all.sql` name the reads they serve. Read them before you add a filter or a sort.

- **The two search indexes answer a page and its count without the table.** A filter on a column they do not carry reads
  the table for every match it tests: carry the column too, or give the filter an index of its own.
- **Correlate a test in a select list with the asset.** No planner turns an `IN` there into a join: for the Unknown
  people to-do it would read every Library's Faces (`unknownPeopleFilter`).

## Capture times and positions

- **`original_created_at` is the camera's wall clock, with no zone.** Parse, bind and read it as a `LocalDateTime`,
  never through an instant, or its day depends on the server's zone. It is NULL where no capture time was found: never
  fall back on the import time.
- **`CaptureDateResolver` and `GeoLocationResolver` read only what is stored** (the extracted metadata, the file name),
  so that a later backfill needs no file. They run as a file is read: at import, and when a rewritten External file is
  refreshed (**A file that was rewritten**, `docs/external-folders.md`). After that only a Date shift changes a time, and
  nothing edits a position.
