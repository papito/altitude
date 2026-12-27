# Search by Field values, with live counts

## In plain words

Photos can carry labels, such as **Colour: Red** or **Country: France**. Today you can stick labels on, but you cannot click one to find the photos that have it. This plan makes the labels clickable and puts a number beside each: "click me and you will find this many".

Each click narrows what you are looking at:

```
Trips (900)  →  click Red  →  120 photos  →  click France  →  35 photos
```

| You pick | You get |
|---|---|
| Red and Blue | Photos that are Red **or** Blue |
| Red and France | Photos that are Red **and** from France |
| Another folder | Everything in that folder, with the picks cleared |

**Where the numbers come from.** Counting labels on a million photos takes the database many seconds. So the server keeps a checklist in memory for each label, with one tick box per photo, and two helpers work together:

```
 your search ──► database: "these photos match" ──► the photos you see
                              │
                              ▼
                 checklists: "of those, 35 are ticked France" ──► the numbers
```

The database alone picks the photos, so a wrong checklist could show a wrong number but never a wrong photo. When someone changes the labels of a field, its checklists are thrown away and made again the next time they are needed.

## Goals

- Search a Library by the values of its Custom fields from the explorer's Fields tab. Today the tab only gives values, by drag and drop.
- Show a live count beside each value: how many assets it would find within the search on show.
- Support only values from a fixed list: the Presets of a field that uses them, and the Yes and No of a boolean field. Values that people type freely are not searchable this way.
- Stay fast in a Library of 1 million assets with about 20 fields of 3–15 values, on SQLite and PostgreSQL, with no separate search service.

Source: `~/Downloads/faceted-search-report.md`. This plan keeps its in-memory bitmaps for the counts, and does not use them to find the matching assets.

## Decisions

### What a search finds

1. Several values in one field mean any of them. Different fields must all hold.
2. A click on a value narrows the results on show, and a click on a picked value removes it. A sort, a grouping or a layout keeps the picks.
3. A new folder, album, Person, Location, Triage subset, view or quick search clears the picks, as it clears the other panel filters.
4. Picks combine with an album or a Triage subset. The server still refuses every other filter it refuses today beside an album or a Triage subset.
5. Picks also combine with the map area and with a Description. The Trash has no Fields tab, and a Trash search with picks is a 400.
6. A search takes at most 50 values.

### What the counts mean

7. **The count of a value is the number of results of the search on show with that value as the only pick in its field.** The other fields' picks stay in force. So with Red picked, Blue still shows what it would find by itself.
8. A Describe search shows no counts. Its values can still be clicked.
9. A value that would find nothing is dimmed, keeps its place, and cannot be clicked. It still takes drops. A picked value can always be clicked, so that it can be removed.

### Who sees what

10. Everyone who can open the Library gets the tab. Without Edit metadata, it lists only the fields that can be searched, and nothing can be dragged or dropped.
11. A Guest's counts cover Browse without its triaged assets.

### Where picks appear

12. Any pick makes a Filtered search, so each pick is a chip (`Colour: Red`). An album or a Triage subset beside picks is a chip too.
13. The Advanced search panel shows a Fields row only when there are picks. Its chips can be removed, and values are added only in the explorer. The filter button counts one filter for each field with picks.

### How the counts are made

14. The server keeps, in memory and per Library, one bitmap for each searchable value: which assets have it. Nothing is stored on disk, so there is no schema change.
15. SQL decides which assets match, on each request, through `SearchQueries`. The grid, the map and the Batch ops never read a bitmap.
16. A field is loaded when its counts are first asked for, and dropped as a whole after a change of its values commits.

## How it works

**The parameter.** `fieldValues` is a comma-separated list of `<fieldId>:<valueId>`. A value's ID is its Preset's ID, or `true` or `false` in a boolean field, as `/api/custom-field/r/:repoId/list` already names them.

**The counts.** For a search on show:

1. Take the search without its `fieldValues`, resolve it once (`withResolvedScope`), and add back the picks of all fields but one for each mask. One mask serves every field with no pick, and each field with picks needs one of its own.
2. Each mask is read from the filters of `SearchQueries.unfolded`. A row is an asset's ID and, for an asset that a Stack hides, the ID of its primary if `findsPrimaryOf` finds that primary.
3. The count of a value is the number of assets in the mask that have it, less the hidden ones whose found primary has it too. Without this step a count would differ from the results of a click (**Stacks in the results**, `docs/search.md`).

**The bitmaps.** Each Library has a list that numbers its assets. It only grows, so a number never changes its meaning. An asset with no number has no searchable value and is skipped when a mask is built. A purged asset keeps its number until a restart, and no mask includes it.

**Staying correct.** Each field has a version that `afterCommit` raises. A load notes the version before its transaction begins and keeps the bitmaps only if the version is still the same. Imports, moves, sorting, recycling and purges need no invalidation, as SQL makes each mask.

## Tasks

Groups 1 and 2 can each be merged alone, and nothing changes on screen until group 3. Write the listed tests first in groups 1 and 2.

### Group 1: The server searches by Field values

1. **Add the `fieldValues` parameter** to `Api.Field.Search` and `SearchRequestParser`, as a map of field ID to value IDs. Refuse malformed pairs, more than 50 values, and the Trash. *One parser serves the results, the map, the panel and whole-search operations.*
2. **Relax the album and Triage subset rule** in `SearchRequestParser.parse` for `fieldValues` alone. *Clicking a value in an album must narrow it.*
3. **Add `fieldValues` to `SearchQuery`** and its `toString`. Leave it out of `ALIKE_FOR_A_STACK`. *A Stack's assets can have different values, so the filter can part a Stack.*
4. **Filter in `SearchQueries.unfolded`** with one semi-join on `custom_field_value` per field: by `preset_id`, or by `field_id` and `value_key` for a boolean. *The indexes `custom_field_value_03` and `_02` serve these, so no index is added.*
5. **Name the picks in the Results title.** Extend `SearchFilters`, `filterNames`, `isFiltered`, `filtersOf` and `isNarrowed`, and add chips for values, the album and the Triage subset to `includes/search_filter_chips`. A value that no longer exists matches nothing and has no chip. *Removing a chip searches by the chips that are left, so a filter without a chip would be lost.*

### Group 2: The counts

6. **Add the bitmap index** as a service of its own, built in `Altitude.scala`: the numbered assets, the bitmaps of each field, the versions, and the load of a field. Give `CustomFieldValueDao` a read of the pairs of value and asset in a field. *It holds everything that can go stale in one place.*
7. **Invalidate a field after a commit** in `CustomFieldValueService.recorded`, and in `CustomFieldService.saveForm` and `delete`. *All changes of values go through these.*
8. **Read the masks** with a statement in `SearchQueries` built on `unfolded`, and a method of `SearchDao`. *Counts then follow every existing filter with no second definition of a match.*
9. **Measure at 1 million assets on both engines, on the JVM**, with 19 fields of 15 values: the first load, a reload of one field, counts with 0, 1 and 3 fields picked, and the memory used. Aim for under 1 second for counts once loaded. **Stop and report before group 3 if it takes longer.** *The figures so far are from SQLite and Python on simplified tables, and nothing has been measured on PostgreSQL.*
10. **Make the list route answer for a search.** `/api/custom-field/r/:repoId/list` reads its search with `searchNamedIn`, needs no Permission, and leaves the counts out for a Describe search. Without Edit metadata it lists only searchable fields. Replace `countShown` with the new counts and delete it. *The tab keeps one request for its rows and its counts.*

### Group 3: The explorer, the panel and the store

11. **Add `fieldValues` to `js/stores/search-params.js`** as a filter that new places clear, with a function that adds or removes one value. Match the server's rules: albums and Triage subsets are kept beside picks, and the Trash is not. Count one filter per field, and add the parameter to `SCOPE_PARAMS` of the map. *The store drops what it does not know.*
12. **Keep the album and the Triage subset when a chip is removed** and picks remain. `searchByFilters` clears both today. *Removing `Colour: Red` in an album must not leave the album.*
13. **Make values clickable** in `js/common/field-list.js`: a button with `aria-pressed` for each searchable value, dimmed and disabled at 0 unless it is picked. A drag must not count as a click. Take the picked state from the results on show. *The same rows serve searching and dragging.*
14. **Read the counts again when results land**, for the search on show, and drop an answer that comes after a newer search. Show the counts of this tab in Triage, where the explorer hides counts today. *This is what makes the counts live.*
15. **Show the tab to everyone** in `index.scala.html` when there is something to list for the account, and open its route to them. Dragging still needs Edit metadata. *Finding photos matters most to people who only look.*
16. **Add the Fields row to `htmx/search_panel`**, with removable chips and a hidden input, only when there are picks. *The form is the whole search, so it would otherwise drop them.*
17. **Check in the browser**: clicks and drags on one row, the keyboard, a Guest, Triage, an album, a Describe search, the map, and a reload.

### Group 4: The guides

18. **Update the guides**: `docs/search.md` (the filter, the counts and their invalidation), `docs/organizing.md` (**The Fields tab's counts**), `docs/ui/explorer.md` (**Fields tab**) and `docs/ui/search-panel.md`. *A new way of writing values that skips the invalidation would leave counts wrong until a restart, and only a guide can warn of it.* `CONTEXT.md` is already updated.

## Tests

| Suite | Test |
|---|---|
| New suite for the counts, both engines | Every count equals the results of the search with that value as its field's only pick. Cases: no pick, two in one field, two fields, a folder, an album, a boolean field |
| | The same holds where a Stack hides assets with other values than its primary |
| | Counts are right after a value is given, removed or undone, a Preset is deleted, Presets are turned off, and a field is deleted |
| | A load is discarded if the field changes while it runs |
| | Recycling, sorting and purging change the counts with no change of values |
| `SearchServiceTests` | Any value within a field matches, and all fields must match |
| | The filter uses an index in a large Library (`SearchPlans.atScale`) |
| `SearchRequestParserTests` | Picks are read. Malformed ones, too many, and picks in the Trash are refused |
| | An album or a Triage subset is accepted with picks, and still refused with the other filters |
| `SearchResultsControllerTests` | The title has a chip for the album and for each value |
| `CustomFieldControllerTests` | The list has the counts of the search it is asked for, and none for a Describe search |
| | Without Edit metadata only searchable fields are listed, and a Guest cannot count triaged assets |
| `BatchControllerTests` | An operation on a whole search takes only the assets that match the picks |
| `search-params.test.mjs` | Picks survive a reload, narrow a folder or an album, and are cleared by a new place |
| | A filter added in the panel keeps the picks |

`RouteTableTests` changes with the Permissions of the two routes in tasks 10 and 15.

## Left out

- Choosing values in the Advanced search panel.
- Counts in a Describe search.
- Searching for assets with no value in a field.
- Removing a photo from the grid when a drop makes it stop matching. It goes with the next search, and the counts change at once.
