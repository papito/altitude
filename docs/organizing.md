# Organizing: names, albums, Triaged folders, Locations, the map and Custom fields

The server side. The browser's side is in [ui/explorer.md](ui/explorer.md) and [ui/results.md](ui/results.md).

## Do

- **Let no Triaged folder or Triaged Location hold anything sorted or of Browse.** A Triaged folder holds no sorted
  asset and no folder of Browse, at any depth. A Triaged Location holds no sorted asset, and a triaged Category no
  Location of Browse. Lists and counts judge each row by its own flag alone, and no sweep repairs a breach. So wherever
  a new write of an asset's folder or triage flag, of a Location membership, of a folder's parent or of a Location's
  Category could break this, it takes the holder into Browse in the same transaction, with `enterBrowse` (**Entering
  Browse**).
- **Set a folder's or a Location's triaged flag only in an insert and in `returnToTriage`**, and call that only for the
  Undo of the change that took the row into Browse (**Back to Triage**, `docs/library-operations.md`).
- **Read a list for a person with `FolderService.getTree`, `getDestinationTree` or `LocationService.getListed`**, asking
  for triaged rows only where they are in scope (**Who lists them**). `getAll` hides nothing.
- **Compare names by `NameKey.of` alone**, never `toLowerCase`, `lower()` or a collation. Store what
  `Validators.validName` answers, not what was typed, with its `name_key`.
- **Order every list of names by `SortKey.of` and then by ID**, in SQL by the `*_sort` column, never by the name or its
  `name_key` (**Natural order**).
- **Lock the assets before you write memberships**, unless you hold their rows already: `AssetDao.shareLockLive` for an
  album's, `lockInAnyState` for a Location's (**Lock order**, `docs/concurrency.md`).
- **Test a Triage to-do with `SearchQueries.subsetFilter` alone**, so that counts, badges and results agree.
- **Count a new search filter among what narrows the results** (`isFiltered`, `isNarrowed` in
  `SearchResultsController`; **A new search parameter**, `docs/search.md`), or Triage shows the summary of all of Triage
  over them.
- **Send the map aggregates, never a list of assets**: a Library can hold millions.
- **Make every value of a Custom field, a Preset's or an asset's, with `FieldValue.read`**, and compare values by their
  `key`, never their text. A text value has no key.
- **Change assets' values through `CustomFieldValueService`.** It stamps Date Updated, writes the Search documents and
  keeps **The Fields tab's counts** right. No trigger does.
- **Start a change that writes all of a field's or a Preset's values with `CustomFieldService.lockedWithAssets`**, which
  locks the assets before the field. Also reindex those assets if the values are in their Search documents before or
  after (`CustomField.isInSearchDocuments`), and drop the field's bitmaps.

## Names

**A new named thing** needs:

1. `Validators.validName` under a limit in `Api.Constraints`, on every add and rename.
2. `name_key TEXT NOT NULL` (`COLLATE "C"` on PostgreSQL) under a unique index, written by the insert and every rename.
3. No read before the write to find a taken name: the index refuses it, and `BaseService.add` and `updateById` answer
   `DuplicateException`. Read the holder only to say more of it or to adopt it.
4. A `name_sort` column if SQL orders or pages its list.

Mirror a change of `NameKey.of` in `static/js/common/name-key.js`.

**Name length.** The request validator and the browser's `maxlength` count the name as typed, but `validName` counts it
as stored and also bounds its key's bytes. A name can pass both and be refused, so a form shows the service's
`ValidationException` at the name field too.

**Natural order.**

- A new `*_sort` column is `BYTEA` on PostgreSQL and `BLOB` on SQLite. Declare it in the DAO's
  `BaseDao.sortKeyColumns`, so that a generic write of the name writes it. Bind it yourself in the insert and in
  hand-written updates. `name_key` is always the caller's to write.
- Never index a `*_sort` column, make it unique or look a row up by it: a long path's key can pass PostgreSQL's limit
  for an index row, and a stale key must do no more than misplace a row.
- A new ICU version or a change to `SortKey` leaves the stored keys stale until a Migration writes every `*_sort` column
  again.

## Albums

Albums and Locations share `MembershipService` and `MembershipDao`.

- A membership only points at an asset: never write the asset.
- Report the number the server answers, never how many were picked: an add or removal skips some and takes Stacks whole.
- A recycle sets memberships aside (**What an operation leaves**, `docs/library-operations.md`).
- `numOfAssets` is counted by `getAll` alone. Other reads answer 0.

## Triage summary and empty Triage results

**A new Triage to-do** is a case of `TriageSubset`, in its place in the order, with:

- its filter in `subsetFilter`, its glyph in `glyph` and its sentence in `htmx/triage_summary`. A missing case fails the
  compile in the first two, but the template only warns and then fails as it is rendered
- its API value in `Const.search.subsets` (`static/js/constants.js`)
- if a Feature gates it, the case's `feature` and an entry in `FEATURE_PARAMS` (`js/stores/search-params.js`)
- the `asset` columns its filter reads, in the index `asset_triage_date_taken` on both engines: the summary counts from
  that index alone (a `SkipCi` plan test in `SearchServiceTests`)
- its badge's color (**TODO row**, `docs/ui/results.md`) and its name in the glossary.

**Empty results.** `SearchResultsController.foundWithTriaged` runs where narrowed Triage results, or Browse results that
hide triaged assets, are empty.

**TODO rows.** `TriageService.triageTodos` is the one source of the badges. A new fragment with cells of Triage passes
each its `todos`: the parameter defaults to none, so a forgotten one shows no row and no error.

**Sorting a whole search** follows **An operation on a whole search** (`docs/library-operations.md`).
`TriageService.sortMatching` refuses a search whose view is not Triage, so that a request that lost its search does not
sort all of Triage. `TriageController.sort` takes picked assets from the **Sort dialog** (`docs/ui/batch-ops.md`) alone:
the asset API sorts those that need no dialog.

## Triaged folders and Locations

A Location's rules here hold for a Category too.

**An add in Triage or in Browse.** The adds of `FolderService` and `LocationService` take `fromTriage`, false by
default. Whatever else makes a folder makes one of Browse (an import sorted on arrival, an External folder, a new
Library).

- The page's view decides, never "Show triaged items". Read it with `openedInTriage` or `submittedInTriage`, so that a
  missing or mistyped view marks nothing as triaged. A new add dialog is asked for with the view and posts it back with
  `includes/view_field`. Over a whole search, `SearchQuery.isTriageView` decides.

**Adoption.** An add in Browse under the name of a live Triaged folder beside it, or of a Triaged Location of the same
kind, adds nothing: that row enters Browse and is the answer (`service.Added`), with its stored spelling, pin and
Category. Any other live holder of the name refuses it with a `DuplicateException`, which says if the holder is triaged
or an External folder. A rename or a move of a folder adopts nothing.

**A recycled folder of the name** is restored, not refused, but one of an External folder moves aside for a new folder.
An add in Triage restores it with its flag unchanged, even a folder of Browse (its recycled assets may be sorted), and
reports no adoption.

**Several folders at once.** `FolderService.addAll` adds all or none, and the dialog shows every refusal at its field.

- A new rule on where a folder may be added goes in `parentOfAdd`, and one on which names are free there in `decided`.
  The Add folder dialog, a move's new folder and `requireAddable` then follow. Both only read, as `requireAddable` waits
  for no writer.
- `ensurePath` and `addExternal` use neither. Add the rule there too if it holds for them.

**The success detail.** The add of a Location or Category answers `adopted` and `name` as stored, a Location also
`categoryId`. An add of folders answers `adoptedNames`, and so does a move's `newFolder`.

**Who lists them.** Triaged folders and Locations are listed or offered only in Triage, and in Browse while "Show
triaged items" is on.

- A list takes `triaged`: only `true` lists them. A route that takes it asks `refusedView` (**Do**,
  `docs/requests-and-access.md`), unless it asks for Organize, which a Guest never holds.
- A dialog that offers folders, Categories or Locations asks `BaseController.offersTriaged` and posts it back with
  `includes/triaged_field`. Over a whole search `WholeSearch.reachesTriaged` says it, and a Location already chosen is
  offered whatever its flag, or the select would show another and add to that.
- A destination for an import or a Watch folder never offers a Triaged folder (`SearchService.destinationOptions`).
- A folder's count follows the same parameter and takes in every folder below it. A Location's counts every member,
  whatever the parameter.
- Writes, reads for another service and reads of a known ID (a results title, a filter chip) leave no triaged row out.

### Entering Browse

`FolderService.enterBrowse` clears the flag of the folders and of all above them, `LocationService.enterBrowse` of the
Locations and their Categories.

| What enters Browse | When |
|---|---|
| A folder or a Location that is given assets, by an Undo too | One of them is sorted, one in the Trash that could come back included |
| A folder or a Category that is given a folder or a Location, by an Undo too | What it is given is of Browse |
| The folders of the assets a sort takes, and the Locations that hold them | Always |
| The folder `ensurePath` answers, for an import sorted on arrival or an External asset | Always |
| In an add in Browse: the parent or Category, a restored folder, an adopted row | Always |

- A return from the Trash to where it was needs no call: that folder or Location is still of Browse.
- Call `LocationService.enterBrowse` after your own write, and never skip it on a flag read earlier: an Undo may have
  set it since. A folder's flag stays as read while you hold the tree's turn.
- Hold the tree's turn for folders, and the assets' rows before you read whether they are sorted or which Locations hold
  them. `location` rows come last (**Lock order**, `docs/concurrency.md`).

### Triage turned off

With Triage off (**Features**, `docs/runtime.md`) nothing is triaged, so a reader of a triage flag need not check the
switch. `TriageService.endTriage` sorts all of Triage. Assets in the Trash stay there, but leave Triage and their
Sequences too.

**Call `TriageService.endTriageIfOffAfterCommit` from anything new that writes a triage flag.** A transaction that read
the switch as on can commit after the sort of all of Triage.

## Locations

A row of `location` is a Location or a Category. Memberships: **Albums**.

- **An asset is in one Location at most.** Unique indexes hold it, also for the memberships kept of assets in the Trash
  and Recoverable ones. So `LocationService.setLocation` first takes the assets out of their other Locations, and an
  Undo or a return leaves an asset that has another Location by then.
- **Path order** (the Locations tab, the dialogs' lists, results grouped by Location) is the top level in natural order,
  each Category directly followed by its Locations: the `ORDER BY` of `LocationDao.getAll`.
- `category_id` has no cascade on purpose: a Category's delete that does not first move its Locations to the top level
  fails.

## Map

- `SearchQueries.plottedPoints` draws what is plotted where, and `bboxFilter` narrows a search to a Map area by the same
  rule. Change both, or a Crowded pin opens on other assets than it counted.
- The size of a cell is written twice: `SearchService.cellDegrees`, and `cellDegreesAt` in `static/js/map/map-view.js`.
- `viewport` clips what is drawn and is no filter: a Location in it counts all its matching members, wherever they are.
  `bbox` is the Map area of a Crowded pin's panel. The map's routes ignore it, so the map keeps the whole search.

**Place names.** Only `GeocoderService` calls the geocoder, never the browser. Queries go to a third party, so
`map.geocoder.enabled` stays off by default. Log a failure by the geocoder's host alone: its URL may hold a key.

## Custom fields

`CustomFieldService` changes the fields and their Presets. `CustomFieldValueService` reads and changes assets' values.

- A field's type never changes. `CustomFieldType`, `FieldColor` and the `CHECK`s of `custom_field` say what a field can
  be: change them together, on both engines. One exception: the `CHECK` allows Presets and several values for a date
  field, and only `CustomFieldType` refuses them.
- No value means no row, so in a boolean field it is not the same as false.
- An asset's Preset value holds `preset_id` and no copy of the value. A Preset can then change with no write to any
  asset.

### Who may change them

Routes ask for Manage metadata for a field or its Presets, and Edit metadata for assets' values. The services check one
case: `CustomFieldValueService.add` and `change` also need Manage metadata for a value that becomes a Preset.

- A value that is not among a field's Presets is refused, even to an Admin, unless `addsPresets` or a `FieldChange`'s
  `newPresets` names it. Use those only when the user asked for a new Preset, or a typo becomes one.
- `getValues` and `getFieldsOf` answer for assets in Triage and the Trash too, so a route that a Guest can call refuses
  those itself (`visibleOnly`).

### Which assets a change of values reaches

- `add`, `remove`, `clear`, `change` and `changeMatching`: live assets, those their Stacks hide included, and none in
  the Trash.
- `addToOne`, `removeFromOne` and `clearOne`, for Asset detail: that one asset, even a Stack's primary. Refused for one
  in the Trash.

**The Fields tab's counts** come from bitmaps in memory (`FieldValueIndex`) that nothing drops by itself. A new method
that writes values, in either service, ends in `CustomFieldValueService.recorded` or calls
`FieldValueIndex.invalidateAfterCommit` in its transaction. A move, recycle or purge needs neither (**Counts of Field
values**, `docs/search.md`).

### What a change to a field loses

- Only `change` and `changeMatching` have an Undo.
- Nothing brings back a deleted field or Preset with its values (those of assets in the Trash too), the unused Presets
  and the order of all Presets once Presets are turned off, or the less common spellings of a value once Presets are
  turned on. So the dialog says what will be lost.
- A delete of a field passes the asset count the user was shown (`countAssets`), and is refused with the new one if it
  changed (`FieldAssetsChangedException`).
- A field with several values cannot go to one while any asset has several.
- No change of a field or its Presets changes an asset's Date Updated.

### The save of a whole form

`CustomFieldService.saveForm` saves all of a field's dialog in one transaction. It and `addPreset` are the only ways to
change a field.

- **It is refused over a change since the form was opened.** Add anything more that the form shows of a field to
  `stateOf`, or a stale form overwrites another account's change. Leave the asset count out: assets get values all the
  time.
- **It asks before it loses anything for good**: a deleted Preset that assets have, and the unused Presets as Presets
  are turned off, come confirmed with their numbers, or it is refused with the current ones (`FieldLossException`).
- **What the form does not list stays**, after the other Presets: the form may only have counted the values in use.

Its locks: **What each writer takes** (`docs/concurrency.md`).
