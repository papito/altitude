# Search: scopes, statements and pages

## Do

- **Build every statement over a search from `SearchQueries.matching`, through `SearchQueries.statement`**, so it agrees
  with the grid, has the CTEs that `matching` names and checks a cursor's values before binding them.
- **Take a view's flags from `SearchQuery`** (`repositoryView`, `TRIAGE_VIEW`, `TRASH_VIEW`, `viewOf`), or a count
  disagrees with what a click finds.
- **Write a filter as a semi-join on `asset.id`**, never a join, which lists and counts an asset twice.
- **Add a field to `SearchQuery.ALIKE_FOR_A_STACK` only if it finds all of a Stack's assets or none**, or the search
  loses an asset that a Stack hides (**Stacks in the results**).
- **Take a new parameter through every step of A new search parameter.** Missed steps can fail in silence.
- **Give a page one total order** (group, sort, asset ID, with NULLs in one place), the same in its slice, its cursor
  comparison and its last `ORDER BY`, or pages repeat or skip rows. Continue a page by its cursor alone, never by a page
  number or an `OFFSET`.
- **Keep the spelling an index is built on**, or the search reads the whole Library: a capture day through
  `SearchDialect.day` or `BaseDao.dayOf`, an import time compared bare, and no `NULLS FIRST` or `NULLS LAST` where an
  index can give the order.
- **Check the plan of a changed statement on both engines** with `SearchPlans` in `atScale` (**The database**,
  `docs/testing-patterns.md`).
- **Write the Search document in the transaction that changes what it holds** (the file name, the asset's own field
  values), after the change, with `SearchService.indexAsset` or `indexAssets`. Never copy into it a Preset, or the name
  of a Person, Location, Category, folder or album: these are read as the search runs, so a rename or move needs no
  reindexing.
- **Split text into words with `SearchWords` alone**: documents, names and typed text.
- **Fingerprint what was asked, not what it resolved to, and resolve again for every page.**
- **Run no statement on picked Field values before `SearchService.withResolvedScope`.** The SQL checks neither that a
  Preset is of its field nor that a Yes or No pick's field is boolean, so it can find assets it should not.
- **Read what a page's cells need after its rows, in one statement a page for each thing**, and none where no asset of
  the page needs it (`SearchResultsController.cellReadsOf`).
- **Embed a description before the transaction** (the text tower would hold a connection), and rank inside
  `TransactionManager.withVectorSearch` (**A vector search of a limit**, `docs/database.md`).
- **Log a description only in `SearchService.logDescribed`**, which escapes it.

## Results and pages

- A number that is only shown comes from `LibrarySearchService.cappedCount`. `count` is exact and adds the assets that
  Stacks hide. A Batch op's dialog states `countFor` (**An operation on a whole search**, `docs/library-operations.md`).
- A count of what assets hold, not of results, sets `showsHidden`, as a Person's number of Faces does.

### Stacks in the results

A search finds a Stack as its primary alone: `SearchQueries.matching` leaves the hidden assets out.

| Search | Leaves out |
|---|---|
| A view, or a folder of it | Every asset that names a primary, without looking for it, as it shares the primary's folder and Triage state (**Stacks**, `docs/library-operations.md`) |
| With a filter that can part a Stack (`SearchQuery.canSplitStacks`) | An asset whose primary the search finds too. Found without it, as the one frame with a Person's Face is, it stands for itself: no search may lose it |
| The Trash | Nothing: a purge must not take an asset that nobody saw |

`bbox` and `subset` are in `ALIKE_FOR_A_STACK` too, so by them alone a Stack is judged by its primary.

### Counts of Field values

A value's number in the explorer's Fields tab is what the search on show would find with it as the only pick in its
field (`CustomFieldValueService.countByValue`). Every count asks SQL what matches without the picks
(`SearchQueries.mask`), and bitmaps in memory apply the picks (**The Fields tab's counts**, `docs/organizing.md`).

- **Never filter results by the bitmaps (`FieldValueIndex`)**: a stale one may show a wrong number, never wrong assets.
- Change `SearchQueries.assetsWith` together with `AssetMask.withPicks`, and Stack folding in `matching` together with
  `mask` and `AssetMask`.
- Only a few requests count at once (`countTurns`), or they would hold every read connection. Values come without
  numbers, which is not 0, under a description and where a request gets no turn or times out.

### The cursor

An asset whose sort value changes, as under Date Updated, can come again. The grid drops it.

- A token can be edited by hand, and the fingerprint does not guard its values. Check each new part's kind, as
  `requireCursorFits` and `cursorKey` do, or an edited token is a 500 where a 400 is due.
- A new field of `SearchQuery` is in the fingerprint unless it joins `SearchQuery.BESIDE`.
- Raise `SearchCursor.VERSION` when the token holds something else than before.
- Put a page's cursor on its last cell by position: under a Location grouping its last asset can have an earlier cell.

### Grouping

Write the order within a group through `orderWithinGroup`, or SQLite can leave the day index.

**Group by Sequence** orders Sequences by first capture over every frame of each, in the Trash or not, matched or not,
so a recycle, restore or narrower search moves no group between pages. A sort out of Triage, an Undo or a purge can: the
cursor knows its own Sequence by ID and repeats none of its frames, but another group that moved past it comes again.

### Folder paths

Every cell gets its folder path, a deleted folder's too (for the Trash), whether or not the field is shown, which the
server does not know. Read a page's with `FolderService.getPaths`, never `getAll`, which reads every folder.

## Text search

A term is looked for in the Search sources (`SearchSource`). Names (a Preset's value among them) are resolved to IDs in
memory as the search runs (`SearchService.resolveText`). The engine matches the stored Search document.

- **A name and a document match by one rule, spelled three times**: `SearchTerm.isIn`, and `textMatch` in each
  `SearchDialect`. Change them together.
- Give a source that a Feature owns its `SearchSource.feature`, or its names give away what the page hides.
- A source is true or false for an asset, never NULL: a negated NULL drops the asset from an exclusion (`inFolders`).
- A new source needs two indexes, one led by its ID that carries the asset and one led by the asset that carries its ID,
  or one of the two ways of matching scans.
- A new read of a search in `jdbc.SearchDao` asks `matchesNothing` first, or a text with no candidate reads the Library.
- PostgreSQL gives all words after a document's 16,383rd one position, so it can miss a phrase there that SQLite finds.

## Describe search

- **The description is beside the query, not in it** (`SearchRequestParser.Scope.description`). Whatever counts or acts
  on the query alone takes every asset the filters match, so refuse a description first, or leave the counts out.
- **Rank `matching` itself.** A limit applied before the filters would cut assets they had yet to drop.
- Every page ranks again. PostgreSQL ranks exactly or through its approximate index (`postgres.SearchDao.rankingFor`),
  and a cursor may cross between them, so both order by the exact cosine distance, then the ID.

### Weaker matches

The line is `search.describe.weaker_match_ratio` of the best match's cosine
([calibration](curation-batch-detection.md#a-descriptions-weaker-matches)), read off the whole ranking. SQL
(`SearchQueries.IS_WEAKER`) and Scala (`jdbc.SearchDao.weakerMatches`) both compare with it: keep them in step, or the
count and the header disagree. If the best match changes between pages, the header can come twice or not at all.

### Sorted or grouped

Under a sort or a grouping, the matches above the line and the weaker ones are two parts (`DescribedPart`), each sorted
and grouped by itself. A part is one more filter of `matching` (`SearchQuery.described`, set by `SearchService` alone).
A cursor continues one part, which its fingerprint names.

## Search requests

Read a search only through `SearchRequestParser` (`searchParameters`, `parse`): a GET route with
`BaseController.searchNamedIn` over its `cask.QueryParams`, which also refuses a Guest's view and a Feature that is off,
and a JSON form with `BatchOpForm.wholeSearch`.

- An unknown parameter is a 400 from the results. The map and the panel ignore it, as the page sends them its whole
  search, sort and paging included.
- An unknown ID matches nothing in a Filtered search (`SearchResultsController.isFiltered`) and is a 404 elsewhere. For
  a folder, album or Location the 404 names the parameter (`Api.Field.NOT_FOUND_HEADER`), so the page searches without
  it.

### A new search parameter

1. `Api.Field.Search`. In `SearchRequestParser`: a `Params` field named as the request spells it, its line in
   `searchParameters`, its rule in `parse`, and `featuresOf` if a Feature owns it. It is refused beside a description
   unless `descriptionOf` clears it.
2. `SearchQuery`: the field, and in `toString` unless it must stay out of the logs.
3. Its filter in `SearchQueries.unfolded` only, which results and Field value counts both read, and an index for it
   (**Search indexes**).
4. A list of IDs joins the empty-list refusal in `BatchOpForm.wholeSearch`, or an empty one widens a Batch op.
5. In `SearchResultsController`, a filter makes `isNarrowed` true, or Triage shows the summary of all of Triage over
   filtered results. One that the Results title names goes in `isFiltered` and `filtersOf`, which narrow too.
6. The browser's store (**A new parameter on the client**, `docs/ui/search-panel.md`).

### A new sort field

1. `Const.Search.SORT_FIELDS`, and an option in the Sort menu of `includes/search_results`.
2. The kind of its values in `SearchDialect.readsAs`, or its first cursor fails.
3. A field of `AssetRow`, or, if no read of an asset should carry it, a branch of `SearchQueries.sortColumn`.
4. A value on every match: a flat page reads one slice under a bound that no NULL passes. Only the capture time has a
   second slice.
5. For a large value, the cursor carries something short to compute it from, as the file name sort's carries the name
   (`SearchService.cursorAt`, `SearchQueries.cursorSortValue`).
6. For a computed value, `SearchSort.isScored` and `SearchQueries.scoredCte`.

### A new grouping

1. `GroupBy`, `SearchGroupKey` (what its cursor remembers, and `continues`), a statement in `SearchQueries`, its branch
   in `jdbc.SearchDao.searchGrouped`, and its refusals in `SearchResultsController.parseGrouping`.
2. A group order that ends in the group's ID, and that neither the filters nor a recycle moves. The matches in no group
   come last, in a slice of their own.
3. The header in `htmx/results_grid_grouped` and an option in the Group menu. Where an asset can be in two groups, the
   cell ID names the group (`asset-<id>-in-<locationId>`).

### A whole search's parameters

`BatchOpForm.wholeSearch` alone reads a Batch op on everything a search matches, for its dialog and its submit
(**An operation on a whole search**, `docs/library-operations.md`).

**Never read a broken request as one for more assets.** A search read without its view, a filter or an Exclusion matches
more: an empty body would sort the whole of Triage. Never turn one of its refusals into a default. Only what narrows
nothing (sort, grouping, layout, paging) is ignored.

## Advanced search options

`SearchPanelController` serves the folder, People and Locations options and the filled-in form (**Advanced search
panel**, `docs/ui/search-panel.md`). A Guest has the panel too, so each options route asks `refusedView`.

- **Offer an option only where a search of it finds something** in the `view` and `triaged` of the panel's pick. No
  option runs `matching`, so keep these in step with it by hand: `jdbc.SearchDao.holding` (folders, Locations) repeats
  the conditions it starts with, and `PersonService.getListedSearchable` the flags of `SearchQueries.searchablePeople`.
- **Ask `holding` only about names that may be offered**, as many at a time as are offered (`SearchService.offered`).
  Testing every name would read the Library for each letter typed.
- A field that picks a destination sends `picksDestination=true`, as an empty folder is a good destination. A missing
  `view` cannot mean it: a Guest's panel sends none.
- Name the form's chips by ID (`SearchService.filterNames`), never from the options: a chosen Person can be hidden or
  unnamed.

## Search indexes

- The `asset_search_*` indexes, and the `asset_triage_*` ones by date, let a page and its count skip the table. Give a
  new filter's column a place in them, or an index of its own, or it reads the table for every match.
- File name, last update, size and dimensions have no index on purpose, as it would cost every write.
- **Correlate a test in a select list with the asset**, as `unknownPeopleFilter` does. No planner turns an `IN` there
  into a join, so it would read every Library's Faces.

## Capture times and positions

`original_created_at` is the camera's wall clock, with no zone. Parse, bind and read it as a `LocalDateTime`, never
through an instant, or its day depends on the server's zone. It is NULL where no capture time was found: never fall back
on the import time. How a file's dates and places are read: **Dates and places**, `docs/import.md`.
