# Organizing: names, albums, Triaged folders, Locations, the map and Custom fields

The server side of how a Library is organized. Read it before you change how a name is stored, compared or listed, a
write of a folder, an album, a Location or an asset's place in one, what Triage counts and reports, what the map is
given, or a Custom field, its Presets or the values that assets have in it. The words used here (Triage, Browse, Triaged
folder, Triage to-do, Plotted point, Custom field, Preset) are in [CONTEXT.md](../CONTEXT.md).

The browser's halves are **Albums tab** and **Locations tab** (`docs/ui/explorer.md`), and **Triage summary**,
**TODO row** and **Map view** (`docs/ui/results.md`). Sorting, folder deletes and operations on a whole search are in
[library-operations.md](library-operations.md), folders that an import makes in [import.md](import.md), and People in
[faces.md](faces.md).

## Do

- **Let no Triaged folder or Triaged Location hold anything sorted or of Browse.** A new write of an asset's folder or
  triage flag, of a Location membership, of a folder's parent or of a Location's Category takes the holder into Browse
  in the same transaction, with `enterBrowse`, wherever it could break this (**Entering Browse**). No sweep repairs it:
  Browse's explorer would leave the folder out, with the sorted assets in it, while "Show triaged items" is off.
- **Set the triaged flag only in an insert and in `returnToTriage`.** An add made in Triage inserts a triaged row, and so
  does the Undo that brings back a Triaged Location or a triaged Category. `returnToTriage` is only for the Undo of the
  change that took the row into Browse (**Back to Triage**, `docs/library-operations.md`).
- **Read a list for a person with `FolderService.getTree`, `getDestinationTree` or `LocationService.getListed`**, and
  ask it for the triaged rows only where triaged assets are in scope (**Who lists them**). `getAll` hides nothing.
- **Fold a name with `NameKey.of` alone** to tell whether two names are one: never with `toLowerCase`, `lower()` or a
  collation. SQLite folds ASCII only, and PostgreSQL as its collation says.
- **Store the name that `Validators.validName` answers**, not the one typed, and write its `name_key` with it.
- **Order every list of names by `SortKey.of` and then by ID**, in SQL by the `*_sort` column that holds it. Never order
  by the name or its `name_key` (**Natural order**).
- **Share-lock the assets (`AssetDao.shareLockLive`) before you write album or Location memberships**, unless you hold
  their rows already. A recycle meanwhile then leaves no member in the Trash and meets no deadlock (**Lock order**,
  `docs/concurrency.md`).
- **Test a Triage to-do with `SearchQueries.subsetFilter` and nothing else**, so that a count, a badge and the results
  behind it agree.
- **Give a new search parameter to Triage's row.** `SearchResultsController` must count it among what narrows the
  results (`isFiltered`, `isNarrowed`), or Triage shows the summary of all of Triage over them. No test notices a miss.
- **Send the map aggregates, never a list of assets**: a Library can hold millions.
- **Make every value of a Custom field with `FieldValue.read`**, a Preset's and an asset's own alike: it holds the text
  to the rules of the field's type. To tell whether two values are the same, compare their `key`, never their text. A
  text value has no key, as an asset has only one in a field.
- **Change the values that assets have through `CustomFieldValueService`.** It stamps the Date Updated of the assets
  that changed and writes their Search documents. No trigger does either.
- **Start a change that writes all the values in a field, or all those of a Preset, with
  `CustomFieldService.lockedWithAssets`**, which locks the assets before the field. Also write those assets' Search
  documents if they held the values before the change or hold them after it (`CustomField.isInSearchDocuments`).
- **Have an asset name its Preset, and never copy the Preset's value to it.** A Preset can then get another value
  without a write to any asset.
- **Ask for the Permission in every route that changes a Custom field, a Preset or a value.** The services check only
  one case themselves (**Who may change them**).

## Names

A name can have two keys beside it, which do different things:

| Key | Column | Says | Index |
|---|---|---|---|
| Name key, `NameKey.of(name)` | `name_key`, text | whether two names are one name; what a lookup compares | unique |
| Sort key, `SortKey.of(name)` | `name_sort` (other `*_sort`), bytes | where the name stands in a list, and nothing else | none |

**A new named thing** needs:

1. The name from `Validators.validName`, under a limit in `Api.Constraints`, on every add and every rename.
2. A `name_key TEXT NOT NULL` (`COLLATE "C"` on PostgreSQL) under a unique index, written by the insert and by every
   rename. It is `TEXT` because a fold can lengthen a name: "ß" becomes "ss".
3. No read before the write to see whether the name is taken: the index refuses it, and `BaseService.add` and
   `updateById` answer that as a `DuplicateException`. Read the holder only to say more of it or to adopt it, as folders
   and Locations do.
4. A `name_sort` column if SQL orders or pages its list.

`static/js/common/name-key.js` mirrors the fold for the browser, so a change to `NameKey.of` goes there too. The server
decides.

**Name length.** `validName` refuses a control character, counts code points after the name is brought to NFC, and
bounds the key's bytes, so that every key fits a PostgreSQL index row. A request validator and the browser's `maxlength`
count the name as typed, so a name can pass both and still be refused: a form shows the service's `ValidationException`
at the name field too. A Library's name has a rule of its own with the same parts (**Libraries**,
`docs/requests-and-access.md`).

**Natural order.** One order for every list of names that a person sees, on both engines and in memory: "IMG_9" before
"IMG_10", "Émile" beside "emile", in any script. `SortKey` says what it is made of.

- A new `*_sort` column is `BYTEA` on PostgreSQL and `BLOB` on SQLite. Its DAO declares it in `BaseDao.sortKeyColumns`,
  and then a generic write of the name writes the key too. The insert and any hand-written update of the name bind it
  themselves. The `name_key` is always the caller's to write.
- Never index a `*_sort` column, make it unique or look a row up by it. A long path's key can pass PostgreSQL's limit
  for an index row, and a stale key must do no more than misplace a row.
- Another ICU version in `build.mill`, or a change to `SortKey`, makes the stored keys stale: lists that SQL orders then
  disagree with those ordered in memory until every `*_sort` column is written again. Nothing does that at a start.

## Albums

Albums and Locations hold assets in the same way, through `MembershipService` and `MembershipDao`, and these hold for
both:

- A membership only points at an asset. No write of an album, a Location or a membership writes an asset.
- An add leaves out an asset that is recycled, unknown, another Library's or a member already. A removal leaves out one that
  is no member. Each answers the assets that it changed, for its Undo (**Undo**, `docs/library-operations.md`), and its
  route answers how many there were. So report what the server answers, never how many were picked.
- A recycle takes its assets out of every album and Location until they leave the Trash (**What an operation leaves**,
  `docs/library-operations.md`).
- `numOfAssets` is counted by `getAll` alone. Any other read answers 0, not the number.

## Triage summary and empty Triage results

The four Triage to-dos are the cases of `TriageSubset`, whose order every list of them follows. The Triage summary's
counts (`SearchQueries.todoCounts`), the badges of the TODO rows (`todoMasks`) and the results of a Triage subset all
test an asset with the subset's one `subsetFilter`, in the scope of the Triage view.

**A new Triage to-do** is a case in its place in the order, and with it:

- its filter in `subsetFilter`, its sentence in `htmx/triage_summary` and its glyph in `glyph`. A case
  left out of one of these matches is a warning of the compiler, not an error, and fails as it is rendered or searched
- its API value in `Const.search.subsets` (`static/js/constants.js`)
- the columns of `asset` its filter reads, in the index `asset_triage_date_taken` on both engines. The summary counts
  all of Triage from that index alone, which a `SkipCi` plan test in `SearchServiceTests` checks
- its name in the glossary.

`SearchResultsController` decides what stands above Triage's results or in their place: whether they are narrowed, and
where the grid is empty, whether the same search in Browse with the triaged assets shown finds any. Empty results of
Browse ask that too while they hide the triaged assets. What each case shows is in **Results title**
(`docs/ui/results.md`).

**TODO rows.** `TriageService.triageTodos` is the one source of the badges. A page of the grid reads its assets' to-dos
in one call after its rows, in the Triage view only, and a route reads them again for the cells that a change touched.

- A new fragment with cells of Triage hands each its `todos`. The parameter defaults to none, so a forgotten one shows
  no row and no error.
- The route's answer has an entry for each asset and not for each cell, since a grid grouped by Location holds an asset
  in several. The client takes it apart and never swaps it in (**TODO row**, `docs/ui/results.md`).

**Sorting a whole search.** `TriageController.sort` is the submit of the confirmation dialog, and follows
**An operation on a whole search** (`docs/library-operations.md`). It refuses a request that does not name Triage as its
view, with a 400, so that a request that lost its search does not sort all of Triage. Picked assets are sorted by the
asset API, with no dialog.

## Triaged folders and Locations

A Triaged folder, and a Triaged Location (a Category can be one too), carries `is_triaged`. The flag is set as the row
is inserted, and entering Browse clears it. Only the Undo of the change that took the row into Browse sets it again
(**Back to Triage**, `docs/library-operations.md`).

**The invariant.** A Triaged folder holds no sorted asset and no folder of Browse, in it or below it. A Triaged Location
holds no sorted asset, and a triaged Category no Location of Browse. So nothing that is not triaged has anything triaged
above it, and every row below a triaged one is triaged. The lists and the counts rely on it: each judges a row by its
own flag alone.

**An add in Triage or in Browse.** `FolderService.addOrAdopt` and `addAll`, and `LocationService.addOrAdoptLocation` and
`addOrAdoptCategory`, take `fromTriage`, false by default. Whatever else makes a folder makes one of Browse: an import
sorted on arrival, an External folder, a new Library.

- The view of the page decides, never "Show triaged items". The explorer asks for a dialog with its view, and the form
  carries it back in a hidden field (`includes/view_field`), so a new dialog that adds a folder, a Location or a
  Category does both. Over a whole search the search's own view decides (`SearchQuery.isTriageView`).
- Only Triage's name counts as Triage (`BaseController.openedInTriage`). A missing or mistyped view is Browse's, so that
  nothing is marked as triaged by mistake.

**Adoption.** Browse may not list a Triaged folder, so refusing its name there would give a reason the user cannot see.
An add in Browse under the name of a live Triaged folder beside it, or of a Triaged Location of the same kind, therefore
adds nothing: that row enters Browse and is the answer (`service.Added`). It stays as it is stored, with its own
spelling, and a Location with its own pin and Category, whatever the add asked for.

Any other holder of the name refuses it with a `DuplicateException`: for an add in Triage, which lists them all, every
live one, and in Browse one that is not triaged or is of the other kind. A rename and a move of a folder adopt nothing.
The exception says when the holder is triaged or an External folder, as the list on show may not have it.

**A recycled folder of the name** is restored rather than refused, and one of an External folder moves aside for a new
folder, so a deleted folder never keeps its name from a live one (**Sorted on arrival**, `docs/import.md`). An add in
Triage leaves the flag as it was, even where the folder is one of Browse: its recycled assets may be sorted ones. An add
in Browse takes it into Browse. It is not said to be adopted, as it was listed nowhere but in the Trash.

**Several folders at once.** The Add folder dialog adds up to five, all of them or none (`FolderService.addAll`), and
shows every refusal at its own field.

- A new rule on where a folder may be added goes in `FolderService.parentOfAdd`, and one on the names that are free
  there in `decided`. The Add folder dialog, the new folder of a move and the check of a form that is refused already
  (`requireAddable`) then all follow it.
- Both only read, since `requireAddable` runs them in a read that waits for no writer. The adds call them under the
  tree's turn.
- An import's `ensurePath` and an External folder's `addExternal` go through neither. A rule that must hold for them too
  is added there.

**The success detail.** An adoption is a success, and the client tells the user what happened
(**Explorer action dialogs**, `docs/ui/dialogs.md`). The add of a Location or a Category answers `adopted`, `name` as
stored, and a Location its own `categoryId`. An add of folders answers `adoptedNames`, as a move to a new folder does in
its `newFolder` (**A move's own dialog**, `docs/library-operations.md`).

**Who lists them.** A Triaged folder or Triaged Location is listed or offered only where triaged assets are in scope: in
Triage, and in Browse while "Show triaged items" is on.

- The folder tree and the Location list go by one request parameter, as the People list does: `triaged=true` lists them,
  and anything else does not. The client sends it in both of those cases (`context.triagedVals()`). A route that takes
  it asks `refusedView` first, as a Guest sees nothing triaged, unless it asks for Organize, which a Guest never holds
  (**Accounts and access**, `docs/requests-and-access.md`).
- The advanced search offers the folders and Locations that hold an asset in scope, by its `view` and `triaged`
  (**Advanced search options**, `docs/search.md`).
- A dialog that offers folders, Categories or Locations asks `BaseController.offersTriaged`, and carries the answer back
  in `includes/triaged_field`, so that a refused submit offers the same again. Over a whole search, the search says it
  (`WholeSearch.reachesTriaged`), and a target already chosen is offered whatever its flag: without it the select would
  show another, and add to that.
- A destination for an import or a Watch folder never offers a Triaged folder (`SearchService.destinationOptions`).
- A folder is counted as the same parameter says: its sorted assets, or with `triaged=true` the triaged ones too. So a
  count is what a click on the folder finds in Browse. It takes in the folders below it, listed or not. A Location's is
  of every member, triaged or not, whatever the parameter.
- What a write or another service works from leaves no triaged row out: `getAll`, `getChildrenRecursive`, the paths, a
  read by ID, the name checks, and the names that a Search text resolves (`SearchDao.searchNames`), whose search has a
  triage filter of its own. A read of a known ID, such as a results title or a filter chip, hides nothing either.

### Entering Browse

`FolderService.enterBrowse` clears the flag of the folders and of every folder above them, and
`LocationService.enterBrowse` of the Locations and their Categories. Each runs in the transaction of the write that
needs it:

| The write | What enters Browse | When |
|---|---|---|
| A sort | The folders the assets were in, and the Locations that hold them | Always |
| A move of assets into a folder | That folder | One of the assets is sorted, one taken out of the Trash included |
| The Undo of a move of assets | The folders they go back to | One of the assets is sorted, one that goes back to the Trash included |
| An import sorted on arrival, an External asset put where its file is (`ensurePath`) | The folder the file is in | Always, whatever the asset is |
| Assets added to a Location, or put back into it by the Undo of a removal or of its delete | The Location | One of them is sorted, one in the Trash that would come back to it included |
| A folder moved, or moved back by the Undo | The folder it goes into | The folder is one of Browse |
| A Location moved into a Category, put back under it by the Undo of the Category's delete, or added again in it by the Undo of a removal or of the Location's delete | The Category | The Location is one of Browse |
| An add in Browse of a folder, a Location or a Category | The parent or the Category it goes into, a folder it restores, a row it adopts | Always, where its flag is set |

Triaged assets, a Triaged folder and a Triaged Location leave what they are put into as it is.

These need no call:

- What brings an asset back from the Trash to where it was: a restore and the Undo of a recycle, to its folder and
  Locations, and a move out of the Trash, to its Locations. Nothing changes a recycled asset's triage flag, folder or
  Locations in the Trash, and `returnToTriage` leaves in Browse what a sorted asset in the Trash can come back to. So if
  the asset is sorted, what it goes back to is in Browse already. The same goes for a folder that comes back, by a restore
  or the Undo of its delete, and for the folder above it.
- A recycle, a delete and a rename, which put nothing anywhere. A Category's delete moves its Locations to the top
  level.
- A new asset, which is triaged and in no folder.

Two rules for a caller:

- Call `LocationService.enterBrowse` after your own write, and never go by a flag that you read before it: an Undo may
  have set it since. A folder's flag stays as you read it for as long as you hold the tree's turn.
- Hold the tree's turn for folders, and the assets' rows before you read whether they are sorted or which Locations hold
  them. `location` rows come last, the Locations before the Categories (**Lock order**, `docs/concurrency.md`).

### Triage turned off

Where a Library has Triage off (**Features**, `docs/runtime.md`), nothing in it is triaged. So no other code asks for the
switch before it reads a triage flag.

- `TriageService.endTriage` sorts all of Triage in one transaction as the switch is saved, those in no folder into the
  root folder, and takes every Triaged folder and Location into Browse. The assets in the Trash stay there. They leave
  Triage and their Sequences too, or a restore would bring them back into a Triage that is not there.
- An import with no destination is sorted into the root folder. One that read the switch as on and commits after the sort
  looks again after its commit, and so does an add of a Triaged folder or Location, or an Undo that makes anything
  triaged (`TriageService.endTriageIfOffAfterCommit`). So one of the two always sees the other. Call it from anything new
  that writes a triage flag.
- An add from a page that is still open in Triage is taken as one in Browse (`BaseController.openedInTriage`).
- What a stopped server or a failure left is sorted by the next save of the Settings, daily and at the next start
  (`endTriageWhereOff`).

## Locations

A row of `location` is a Location (a pin, with or without a Category) or a Category (a name that Locations go under, one
level deep, with no pin and no assets). The two kinds share one pool of names. Memberships are as in **Albums**.

- **Path order** is the order of the Locations tab, of the dialogs' lists, of an asset's Locations and of results
  grouped by Location (**Search results and date grouping**, `docs/search.md`): the top level in natural order, and each
  Category directly followed by its own Locations. Order by the Category's sort key or else the row's own, then the
  Category itself before its Locations, then the row's. By name alone "Alba" would come before its Category "Italy".
- A Category's delete moves its Locations to the top level first, in the same transaction. `category_id` has no cascade
  on purpose, so a delete that forgets the move fails. The delete's Undo puts back under the Category the Locations that
  are still at the top level.

## Map

The browser sends a viewport and a zoom and gets counts: the search's Plotted points by cell, and the Locations pinned
in the viewport that hold a match. An asset with a position of its own is plotted there alone, and one without at the
pin of each Location it is in. All of it reads the relation the grid reads (`matching`), so every filter holds on the
map too.

- **The rule is written twice**: `SearchQueries.plottedPoints` draws by it, and `bboxFilter` narrows a search to a Map
  area by it. Change both, or a Crowded pin opens on other assets than it counted.
- **So is the size of a cell**: `SearchService.cellDegrees`, and `cellDegreesAt` in `static/js/map/map-view.js`, from
  which the client works out the Map area of a Crowded pin.
- **With Locations off, both leave out the pins** (`SearchQuery.plotsLocations`), so only the assets with a position of
  their own are on the map.
- **`viewport` and `bbox` are two things.** `viewport` clips what is drawn and is no filter: a Location in it counts
  every matching member, one with a position elsewhere included. `bbox` is the Map area of a Crowded pin's panel, which
  the map's routes ignore, so that the map behind the panel keeps showing the whole search.

**Place names.** The browser never talks to the geocoder. `GeocoderService` asks it, as its usage policy wants a
`User-Agent` that names the app. Every query goes to a third party, so `map.geocoder.enabled` is off by default, and a
search is refused while it is. `map.geocoder.url` can be any service that answers as Nominatim does. A search that fails,
as where the geocoder cannot be reached, answers other than 200 or answers no list of places, is logged at WARN by the
geocoder's host alone, as a provider's URL may hold its key, with the cause where there is one; the user reads only what
failed.

## Custom fields

`CustomFieldService` changes the fields and their Presets, and `CustomFieldValueService` reads and changes the values
that assets have. The fields are managed on their own page (**Custom fields page**, `docs/ui/pages.md`). Values are changed
from three places: for one asset in Asset detail (`CustomFieldActionController`, **The Fields section**,
`docs/ui/detail.md`), for many by the Edit fields dialog (**A change of fields**, `docs/library-operations.md`), and by a
drop in the explorer's Fields tab (`CustomFieldController`), which gives one value and never makes a Preset.

| Table | What a row holds |
|---|---|
| `custom_field` | A field: its name (**A new named thing**), its type, its color, whether an asset can have several values in it (`is_multiple`), and whether it takes only its Presets (`has_presets`) |
| `custom_field_preset` | A Preset: its field, its position among the field's Presets, and its value |
| `custom_field_value` | One value of one asset: the asset, the field, and either a Preset or a value of the asset's own |

- A field's type never changes. `CustomFieldType` says which options each type can have, and the `CHECK`s of
  `custom_field` hold the same rules. Change both together, on both engines, and do the same for a new type or a new
  `FieldColor`.
- An asset with no value in a field has no row for it. So in a boolean field, no value is not the same as false.

### Who may change them

| Change | Permission | Who checks it |
|---|---|---|
| A field or its Presets | Manage metadata | The route: `CustomFieldService` checks nothing |
| The values of assets | Edit metadata | The route: `CustomFieldValueService` does not check it |
| A value that becomes a Preset as it is given to assets | Manage metadata as well | `CustomFieldValueService.add` and `change` (**Rules past the decorators**, `docs/requests-and-access.md`) |

- A value that is not among the field's Presets is refused, even to an Admin, unless the caller passes `addsPresets`,
  or names it among the `newPresets` of a `FieldChange`. Do so only when the user asked for a new Preset. Otherwise a typo
  would become one.
- `getValues` and `getFieldsOf` also answer for assets in Triage and in the Trash, so a route that a Guest can call has to
  refuse those assets itself (`visibleOnly`).

### Which assets a change of values reaches

| Method of `CustomFieldValueService` | Reaches | An asset in the Trash |
|---|---|---|
| `add`, `remove`, `clear`, and `change` for several fields at once | The live assets that are given, and those that their Stacks hide | Stays as it is |
| `changeMatching`, the same over a whole search | Every asset that matches as it runs, and those that their Stacks hide | Matches no search that it is offered for |
| `addToOne`, `removeFromOne`, `clearOne`, for Asset detail | The one asset, even where it is a Stack's primary | The change is refused |

**The Fields tab's counts** (`CustomFieldValueDao.countShown`) are of the assets that a search would show, as an album's
are: an asset that a Stack hides counts only where its primary does not have the value. Assets in the Trash never count,
and triaged ones only where they are in scope.

### What a change to a field does to its values

| Change | The values that assets have |
|---|---|
| The field gets another name or color, or its Presets another order | They stay as they are |
| A Preset gets another value | Every asset that has the Preset shows the new value |
| A Preset is deleted | It goes from every asset. A field that uses Presets and has none left takes no value until it gets a Preset or Presets are turned off |
| The field is deleted | They all go, and so do its Presets |
| Presets are turned on | Each becomes a Preset. Different spellings of one value become one Preset, spelled as most assets have it |
| Presets are turned off | Each asset keeps its values as its own, and all the field's Presets are deleted |
| The field goes from several values to one | They stay as they are: the change is refused while any asset has several |

None of these changes an asset's Date Updated.

**What is lost for good.** `change` and `changeMatching` answer what an Undo needs (**The Undo of a change of values**,
`docs/library-operations.md`). No other change of a field, a Preset or a value has an Undo. Nothing brings back:

- a deleted field or Preset, and the values that went with it, those of assets in the Trash included
- the Presets that no asset has, and the order of them all, once Presets are turned off. If they are turned on again,
  only the values that assets have become Presets, in natural order
- the less common spellings of a value, once Presets are turned on.

So a delete takes the number of assets that the user was shown (`countAssets`), and turning Presets off takes the number
of Presets that no asset has (`countUnusedPresets`). If that number is no longer right, the change is refused with the new
one (`FieldAssetsChangedException`, `UnusedPresetsChangedException`), to be confirmed again. The number says nothing of
the order of the Presets, and turning Presets on takes none, so a dialog for either has to say what else will be lost.

### The save of a whole form

`CustomFieldService.saveForm` makes all that a field's dialog changes in one transaction, or nothing. It locks once, over
all the assets that the save reaches, so never put it together from the service's other changes.

- **It is refused over a change since the form was opened** (`openForEdit`, `stateOf`). Add anything more that the form
  shows of a field to `stateOf`, or a stale form overwrites another account's change of it. The number of assets is not
  in it: assets get values all the time.
- **It asks before it loses anything for good.** A Preset that is deleted while assets have it, and the unused Presets as
  Presets are turned off, must come confirmed with their numbers. Otherwise the save is refused with the current numbers
  (`FieldLossException`). A Preset that no asset has is deleted unasked.
- **A refusal names its part**: a `ValidationException` by `Api.Field.CustomField`, with a Preset by its place in the form
  (`presetAt`). A taken name is a `DuplicateException`.
- **What the form does not list stays**, after the other Presets. As Presets are turned on, those are the values that
  assets got since the form showed the ones in use (`getValuesInUse`), or all of them if it only counted them. A new row
  that equals such a value takes it over, with its place and its spelling.

The locks are in **What each writer takes** (`docs/concurrency.md`), and how a search finds values and Presets is in
**Text search** (`docs/search.md`).
