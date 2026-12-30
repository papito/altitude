# Search

Only what the code does not show: rules that fail in silence, copies to keep in step, and choices that look like bugs.

## Do

- **Check the plan of a changed statement on both engines**, over a library's worth of rows. No test checks which index
  a statement reads.
- **Call `SearchService.indexAssets` in the transaction that changes a file name or an asset's own field values**, after
  the change. Never put the name of a Person, Location, folder or album, or a Preset, in the Search document: a rename
  does not reindex.
- **Run no statement on picked Field values before `SearchService.withResolvedScope`.** The SQL does not check that a
  Preset or a Yes or No pick fits its field, so it can find assets it should not.
- **Fingerprint a search as asked, before it is resolved**, and resolve it again for every page.
- **Embed a description before the transaction**, or the text tower holds a connection.

## Keep in step

| Change | With |
|---|---|
| `SearchTerm.isIn` | `textMatch` in both dialects |
| `SearchQueries.assetsWith` | `AssetMask.withPicks` |
| Stack folding in `SearchQueries.matching` | `SearchQueries.mask` and `AssetMask` |
| `SearchQueries.IS_WEAKER` | `jdbc.SearchDao.weakerMatches` |
| The conditions `SearchQueries.unfolded` starts with | `jdbc.SearchDao.holding` |
| `SearchQueries.searchablePeople` | `PersonService.getListedSearchable` |

## Results

- **Stacks in the results.** A search must never lose an asset that a Stack hides. Add a field to
  `SearchQuery.ALIKE_FOR_A_STACK` only if it finds all of a Stack's assets or none. `bbox` and `subset` are exceptions
  on purpose: by them a Stack is judged by its primary. The Trash hides nothing, as a purge must not take an asset that
  nobody saw.
- **Counts of Field values.** Never filter results by the bitmaps (`FieldValueIndex`): they can be stale, which may cost
  a wrong number but never wrong assets. A value can come without a number, which does not mean 0.
- **Folder paths.** Every cell gets its path, shown or not, as the server does not know which fields the page shows. A
  deleted folder has one too, for the Trash.
- **Group by Sequence** orders Sequences by first capture over every frame, matched or not, in the Trash or not, so that
  a recycle or a narrower search moves no group between pages. A sort out of Triage, an Undo or a purge still can, and a
  group then comes twice. A new grouping needs an order as stable, ending in the group's ID.
- An asset whose sort value changes between pages can come again. The grid drops it.
- A cursor can be edited by hand, and its fingerprint does not cover its values. Check the kind of each new part, or an
  edited one is a 500, not a 400. Raise `SearchCursor.VERSION` when the token's content changes.
- A new sort field needs a value on every match: a flat page drops NULLs after its first slice. Only the capture time
  has a second slice for them.

## Text and Describe search

- A new `SearchSource` needs two indexes, one led by its ID and one by the asset, each carrying the other. Without both,
  one of the two ways of matching scans.
- PostgreSQL gives all words after a document's 16,383rd one position, so it can miss a phrase there that SQLite finds.
- **The description is not in the `SearchQuery`** (`SearchRequestParser.Scope.description`). Whatever acts on the query
  alone takes every asset the filters match: refuse a description first.
- PostgreSQL can rank one page exactly and the next through its approximate index, so both must order by the exact
  distance, then the ID.
- **Weaker matches.** The line depends on the best match. If that changes between pages, the header can come twice or
  not at all.

## A new search parameter

The compiler reports none of these when missed:

1. In `SearchRequestParser`, name the `Params` field as the request spells it. Add it to `searchParameters` and `parse`,
   to `featuresOf` if a Feature owns it, and to `descriptionOf` if a description may stand beside it.
2. Add it to `SearchQuery.toString`, unless it must stay out of the logs. A field that is no part of what was asked joins
   `SearchQuery.BESIDE`.
3. Filter in `SearchQueries.unfolded` alone, which the results and the Field value counts share.
4. A list of IDs joins the empty-list refusal in `BatchOpForm.wholeSearch`, or an empty one widens a Batch op.
5. In `SearchResultsController`, it must make `isNarrowed` true, or Triage shows the summary of all of Triage over
   filtered results. One that the Results title names goes in `isFiltered` and `filtersOf`.
6. The browser's store (**A new parameter on the client**, `docs/ui/search-panel.md`).

The results refuse an unknown parameter. The map and the panel must ignore it, as the page sends them its whole search,
sort and paging included.

### A whole search's parameters

**Never read a broken request as one for more assets.** A search read without its view, a filter or an Exclusion matches
more: an empty body would sort the whole of Triage. Never turn a refusal of `BatchOpForm.wholeSearch` into a default.

## Advanced search options

Folders and Locations offered as a destination need `picksDestination=true`, as an empty one is a good destination. A
missing `view` cannot mean it: a Guest's panel sends none.

## Indexes

- Give a new filter's column a place in the `asset_search_*` and `asset_triage_*` indexes, or an index of its own. They
  let a page and its count skip the table.
- File name, last update, size and dimensions have no index on purpose: it would cost every write.

## Capture times

`original_created_at` is the camera's wall clock, with no zone. Never pass it through an instant, or its day depends on
the server's zone. NULL means that no capture time was found: never fall back on the import time.
