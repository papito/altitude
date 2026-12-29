# Organizing: names, albums, Triaged folders, Locations, the map and Custom fields

The server side. The browser's side is in [ui/explorer.md](ui/explorer.md) and [ui/results.md](ui/results.md).

## Do

- **Let no Triaged folder or Triaged Location hold anything sorted or of Browse**, at any depth. Lists and counts judge
  each row by its own flag, and nothing repairs a breach: a write that could cause one calls `enterBrowse` in the same
  transaction (**Entering Browse**).
- **Set a triaged flag only in an insert and in `returnToTriage`**, which only the Undo of the change that took the row
  into Browse may call (**Back to Triage**, `docs/library-operations.md`).
- **Compare names by `NameKey.of` alone**, and order them by `SortKey.of`, then ID (**Names**).
- **Test a Triage to-do with `SearchQueries.subsetFilter` alone**, so that counts, badges and results agree.
- **Send the map aggregates, never a list of assets**: a Library can hold millions.
- **Compare Custom field values by their `key`**, never their text. A text value has no key.
- **Change assets' values through `CustomFieldValueService` alone**: no trigger stamps Date Updated, writes the Search
  documents or drops the bitmaps.

## Names

- Store what `Validators.validName` answers, on every add and rename. It can refuse a name that passed the request
  validator and `maxlength`, so show its `ValidationException` at the name field too.
- Let the unique index on `name_key` find a taken name. Read the holder first only to say more of it or to adopt it.
- Mirror a change of `NameKey.of` in `static/js/common/name-key.js`.

**Natural order.** SQL orders names by a `*_sort` column.

- Declare a new one in `BaseDao.sortKeyColumns`, which covers generic updates alone: bind it yourself in the insert and
  in hand-written updates.
- Never index it, make it unique or look a row up by it: a long path's key can pass PostgreSQL's limit for an index row,
  and a stale key must do no more than misplace a row.
- A new ICU version or a change to `SortKey` needs a Migration that writes every `*_sort` column again.

## Triage summary and empty Triage results

A new Triage to-do is a case of `TriageSubset`. The compiler does not ask for:

- its sentence in `htmx/triage_summary`, which fails only as it is rendered
- its API value in `Const.search.subsets` (`static/js/constants.js`), and in `FEATURE_PARAMS`
  (`js/stores/search-params.js`) if a Feature gates it
- the `asset` columns its filter reads, in the index `asset_triage_date_taken` on both engines: the summary counts from
  that index alone
- its badge's color (**TODO row**, `docs/ui/results.md`).

**TODO rows.** Pass `todos` to every new fragment with cells of Triage: it defaults to none, so a forgotten one shows no
row and no error.

**Sorting a whole search.** `TriageService.sortMatching` refuses a search whose view is not Triage, or a request that
lost its search would sort all of Triage.

## Triaged folders and Locations

A Location's rules here hold for a Category too.

**An add in Triage or in Browse.** The page's view decides `fromTriage`, never "Show triaged items". A new add dialog is
asked for with the view and posts it back with `includes/view_field`. Whatever else makes a folder makes one of Browse.

**Adoption.** An add in Browse under the name of a live Triaged folder beside it, or of a Triaged Location of the same
kind, takes that row into Browse and answers it, with its stored spelling, pin and Category. A rename or a move adopts
nothing. An add in Triage that restores a recycled folder keeps its flag, even of Browse: its recycled assets may be
sorted.

**A new rule on adding folders** goes in `FolderService.parentOfAdd` (where) or `decided` (which names). Both only read,
as `requireAddable` waits for no writer. `ensurePath` and `addExternal` use neither: add the rule there too if it holds.

**The success detail.** The add of a Location or Category, and Set location, answer `adopted` and `name` as stored, a
Location also `categoryId`. An add of folders, and a move's `newFolder`, answer `adoptedNames`.

**Who lists them.** Triage does, and Browse only while "Show triaged items" is on.

- `getAll` hides nothing. For a person, read `FolderService.getTree`, `getDestinationTree` or
  `LocationService.getListed`.
- A route that takes `triaged` asks `refusedView`, unless it asks for Organize, which a Guest never holds.
- A dialog that offers them asks `offersTriaged` and posts it back with `includes/triaged_field`. It offers a Location
  already chosen whatever its flag, or the select would show another and add to that.
- A destination for an import or a Watch folder never offers a Triaged folder.
- A folder's count follows `triaged`. A Location's counts every member.

### Entering Browse

| What enters Browse, with all above it | When |
|---|---|
| A folder or a Location that is given assets, by an Undo too | One of them is sorted, one in the Trash that could come back included |
| A folder or a Category that is given a folder or a Location, by an Undo too | What it is given is of Browse |
| The folders of the assets a sort takes, and the Locations that hold them | Always |
| The folder `ensurePath` answers | Always |
| In an add in Browse: the parent or Category, a restored folder, an adopted row | Always |

- Call `LocationService.enterBrowse` after your own write, and never skip it on a flag read earlier: an Undo may have
  set it since. A folder's flag stays as read while you hold the tree's turn.
- Lock the assets before you read whether they are sorted or which Locations hold them (**Lock order**,
  `docs/concurrency.md`).

### Triage turned off

With Triage off nothing is triaged, so a reader of a triage flag need not check the switch. To keep that true, **call
`TriageService.endTriageIfOffAfterCommit` from anything new that writes a triage flag**: a transaction that read the
switch as on can commit after the sort of all of Triage.

## Locations

- An asset is in one Location at most, also among the memberships kept of assets in the Trash and Recoverable ones. An
  Undo or a return leaves an asset that has another Location by then.
- `category_id` has no cascade on purpose: a Category's delete must first move its Locations to the top level.

## Map

- Change `SearchQueries.plottedPoints` and `bboxFilter` together, or a Crowded pin opens on other assets than it
  counted.
- Change `SearchService.cellDegrees` and `cellDegreesAt` (`static/js/map/map-view.js`) together.
- `viewport` clips what is drawn and is no filter: a Location in it counts all its matching members, wherever they are.
  `bbox` is the Map area of a Crowded pin's panel, and the map's routes ignore it.

## Custom fields

- Change `CustomFieldType`, `FieldColor` and the `CHECK`s of `custom_field` together, on both engines. The `CHECK` still
  allows Presets and several values for a date field: only `CustomFieldType` refuses them.
- No value means no row, so in a boolean field it is not the same as false.
- Use `addsPresets` or `newPresets` only when the user asked for a new Preset, or a typo becomes one.
- `getValues` and `getFieldsOf` answer for assets in Triage and the Trash too, so a route that a Guest can call refuses
  those itself (`visibleOnly`).
- A dialog says what will be lost where no Undo brings it back: a deleted field or Preset with its values (those of
  assets in the Trash too), the unused Presets and the Presets' order once Presets are turned off, the less common
  spellings of a value once they are turned on.
- No change of a field or its Presets changes an asset's Date Updated.
- Add anything more that the form shows of a field to `CustomFieldService.stateOf`, or a stale form overwrites another
  account's change. Leave the asset count out: assets get values all the time.

**The Fields tab's counts** come from bitmaps in memory that nothing drops by itself. A new method that writes values
ends in `CustomFieldValueService.recorded` or calls `FieldValueIndex.invalidateAfterCommit` in its transaction. A move,
recycle or purge needs neither.
