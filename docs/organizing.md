# Organizing: names, albums, Triaged folders, Locations, the map and Custom fields

The server side of how a Library is organized. Its terms are in [CONTEXT.md](../CONTEXT.md). The browser's halves are in
[ui/explorer.md](ui/explorer.md) and [ui/results.md](ui/results.md). Sorting, folder deletes and operations on a whole
search are in [library-operations.md](library-operations.md), folders that an import makes in [import.md](import.md),
and People in [faces.md](faces.md).

## Do

- **Let no Triaged folder or Triaged Location hold anything sorted or of Browse.** A new write of an asset's folder or
  triage flag, of a Location membership, of a folder's parent or of a Location's Category takes the holder into Browse
  in the same transaction, with `enterBrowse`, wherever it could break this (**Entering Browse**). No sweep repairs it:
  while "Show triaged items" is off, Browse's explorer would leave the folder out with the sorted assets in it.
- **Set the triaged flag only in an insert and in `returnToTriage`**, which is only for the Undo of the change that took
  the row into Browse (**Back to Triage**, `docs/library-operations.md`).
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
- **Make every value of a Custom field with `FieldValue.read`**, a Preset's and an asset's own alike. To tell whether two
  values are the same, compare their `key`, never their text. A text value has no key, as an asset has only one in a
  field.
- **Change the values that assets have through `CustomFieldValueService`.** It stamps the Date Updated of the assets
  that changed, writes their Search documents and keeps **The Fields tab's counts** right. No trigger does any of these.
- **Start a change that writes all the values in a field, or all those of a Preset, with
  `CustomFieldService.lockedWithAssets`**, which locks the assets before the field. Also write those assets' Search
  documents if they held the values before the change or hold them after it (`CustomField.isInSearchDocuments`), and drop
  the field's bitmaps (**The Fields tab's counts**).
- **Have an asset name its Preset, and never copy the Preset's value to it.** A Preset can then get another value
  without a write to any asset.
- **Ask for the Permission in every route that changes a Custom field, a Preset or a value.** The services check only
  one case themselves (**Who may change them**).

## Names

**A new named thing** needs:

1. The name from `Validators.validName`, under a limit in `Api.Constraints`, on every add and every rename.
2. A `name_key TEXT NOT NULL` (`COLLATE "C"` on PostgreSQL) under a unique index, written by the insert and by every
   rename. It is `TEXT` because a fold can lengthen a name: "ß" becomes "ss".
3. No read before the write to see whether the name is taken: the index refuses it, and `BaseService.add` and
   `updateById` answer that as a `DuplicateException`. Read the holder only to say more of it or to adopt it, as folders
   and Locations do.
4. A `name_sort` column if SQL orders or pages its list (**Natural order**).

A change to `NameKey.of` goes into its mirror `static/js/common/name-key.js` too.

**Name length.** A request validator and the browser's `maxlength` count the name as typed, and `validName` counts it as
stored and bounds its key's bytes too. So a name can pass both and still be refused: a form shows the service's
`ValidationException` at the name field as well. A Library's name has a rule of its own (**Libraries**,
`docs/requests-and-access.md`).

**Natural order.** One order for every list of names that a person sees, on both engines and in memory (`SortKey`).

- A new `*_sort` column is `BYTEA` on PostgreSQL and `BLOB` on SQLite. Its DAO declares it in `BaseDao.sortKeyColumns`,
  and then a generic write of the name writes the key too. The insert and any hand-written update of the name bind it
  themselves. The `name_key` is always the caller's to write.
- Never index a `*_sort` column, make it unique or look a row up by it. A long path's key can pass PostgreSQL's limit
  for an index row, and a stale key must do no more than misplace a row.
- Another ICU version, or a change to `SortKey`, makes the stored keys stale until a Migration writes every `*_sort`
  column again. Nothing does that at a start.

## Albums

Albums and Locations hold assets in the same way (`MembershipService`, `MembershipDao`):

- A membership only points at an asset. No write of an album, a Location or a membership writes an asset.
- An add leaves out an asset that is recycled, unknown, another Library's or a member already, and a removal one that is
  no member. So report the number that the server answers, never how many were picked.
- A recycle takes its assets out of every album and Location until they leave the Trash (**What an operation leaves**,
  `docs/library-operations.md`).
- `numOfAssets` is counted by `getAll` alone. Any other read answers 0, not the number.

## Triage summary and empty Triage results

**A new Triage to-do** is a case of `TriageSubset` in its place in the order, and with it:

- its filter in `subsetFilter`, its glyph in `glyph` and its sentence in `htmx/triage_summary`. The compiler refuses the
  first two when they lack the case, but only warns of the template, which then fails as it is rendered
- its API value in `Const.search.subsets` (`static/js/constants.js`)
- the columns of `asset` its filter reads, in the index `asset_triage_date_taken` on both engines. The summary counts
  all of Triage from that index alone, which a `SkipCi` plan test in `SearchServiceTests` checks
- its badge's color (**TODO row**, `docs/ui/results.md`) and its name in the glossary.

**Empty results.** Where the grid of narrowed Triage results is empty, or that of Browse while it hides the triaged
assets, `SearchResultsController.foundWithTriaged` asks whether the same search in Browse with them shown finds any.
What the page offers then is in **Results that find nothing** (`docs/ui/results.md`).

**TODO rows.** `TriageService.triageTodos` is the one source of the badges, for a page of the grid and for the cells that
a change touched.

- A new fragment with cells of Triage hands each its `todos`. The parameter defaults to none, so a forgotten one shows
  no row and no error.
- The route's answer has an entry for each asset and not for each cell, since a grid grouped by Location holds an asset
  in several. The client takes it apart and never swaps it in.

**Sorting a whole search.** `TriageController.sort` follows **An operation on a whole search**
(`docs/library-operations.md`). It refuses a search that does not name Triage as its view, so that a request that lost
its search does not sort all of Triage. It takes picked assets from the **Sort dialog** (`docs/ui/batch-ops.md`) alone:
the asset API sorts those that need no dialog.

## Triaged folders and Locations

A Location's rules here hold for a Category too, which can be triaged as well.

**The invariant.** A Triaged folder holds no sorted asset and no folder of Browse, in it or below it. A Triaged Location
holds no sorted asset, and a triaged Category no Location of Browse. So every row below a triaged one is triaged. The
lists and the counts rely on it: each judges a row by its own flag alone.

**An add in Triage or in Browse.** The adds of `FolderService` and `LocationService` take `fromTriage`, false by default.
Whatever else makes a folder makes one of Browse: an import sorted on arrival, an External folder, a new Library.

- The view of the page decides, never "Show triaged items". A new dialog that adds a folder, a Location or a Category is
  asked for with the page's view and carries it back in `includes/view_field`. Over a whole search the search's own view
  decides (`SearchQuery.isTriageView`).
- Read the view with `BaseController.openedInTriage`. Only Triage's name counts as Triage, so that a missing or mistyped
  view marks nothing as triaged.

**Adoption.** Browse may not list a Triaged folder, so refusing its name there would give a reason the user cannot see.
An add in Browse under the name of a live Triaged folder beside it, or of a Triaged Location of the same kind, therefore
adds nothing: that row enters Browse and is the answer (`service.Added`). It stays as it is stored, with its own
spelling, and a Location with its own pin and Category, whatever the add asked for.

Any other live holder of the name refuses it with a `DuplicateException`, which says when the holder is triaged or an
External folder, as the list on show may not have it. A rename and a move of a folder adopt nothing.

**A recycled folder of the name** is restored rather than refused, and one of an External folder moves aside for a new
folder, so a deleted folder never keeps its name from a live one. An add in Triage leaves its flag as it was, even where
it is a folder of Browse: its recycled assets may be sorted ones. It is not reported as adopted, as only the Trash
listed it.

**Several folders at once.** `FolderService.addAll` adds all of them or none, and the dialog shows every refusal at its
own field.

- A new rule on where a folder may be added goes in `FolderService.parentOfAdd`, and one on the names that are free
  there in `decided`. The Add folder dialog, the new folder of a move and the check of a form that is refused already
  (`requireAddable`) then all follow it. Both only read, since `requireAddable` waits for no writer.
- An import's `ensurePath` and an External folder's `addExternal` go through neither. A rule that must hold for them too
  is added there.

**The success detail.** An adoption is a success, and the client tells the user what happened
(**Explorer action dialogs**, `docs/ui/dialogs.md`). The add of a Location or a Category answers `adopted`, `name` as
stored, and a Location its own `categoryId`. An add of folders answers `adoptedNames`, as a move to a new folder does in
its `newFolder` (**A new folder**, `docs/library-operations.md`).

**Who lists them.** A Triaged folder or Triaged Location is listed or offered only where triaged assets are in scope: in
Triage, and in Browse while "Show triaged items" is on.

- The lists go by the parameter `triaged`: `true` lists them, and anything else does not. A route that takes it asks
  `refusedView` first, as a Guest sees nothing triaged, unless it asks for Organize, which a Guest never holds.
- A dialog that offers folders, Categories or Locations asks `BaseController.offersTriaged`, and carries the answer back
  in `includes/triaged_field`, so that a refused submit offers the same again. Over a whole search, the search says it
  (`WholeSearch.reachesTriaged`), and a target already chosen is offered whatever its flag: without it the select would
  show another, and add to that.
- A destination for an import or a Watch folder never offers a Triaged folder (`SearchService.destinationOptions`).
- A folder is counted as the same parameter says, so a count is what a click on the folder finds in Browse. It takes in
  the folders below it, listed or not. A Location's count is of every member, triaged or not, whatever the parameter.
- What a write or another service works from leaves no triaged row out, and neither does a read of a known ID, such as a
  results title or a filter chip.

### Entering Browse

`FolderService.enterBrowse` clears the flag of the folders and of every folder above them, and
`LocationService.enterBrowse` of the Locations and their Categories.

| What enters Browse | When |
|---|---|
| A folder or a Location that is given assets, by an Undo too | One of the assets is sorted. One in the Trash that could come back to it counts |
| A folder or a Category that is given a folder or a Location, by an Undo too | What it is given is of Browse |
| The folders of the assets that a sort takes, and the Locations that hold them | Always |
| The folder that `ensurePath` answers, for an import sorted on arrival or an External asset | Always, whatever the asset is |
| In an add in Browse: the parent or the Category, a folder it restores, a row it adopts | Always |

Bringing an asset or a folder back from the Trash to where it was needs no call: whatever gave a sorted asset in the
Trash its folder or Location took that into Browse, and `returnToTriage` leaves in Browse what such an asset can come
back to.

- Call `LocationService.enterBrowse` after your own write, and never go by a flag that you read before it: an Undo may
  have set it since. A folder's flag stays as you read it for as long as you hold the tree's turn.
- Hold the tree's turn for folders, and the assets' rows before you read whether they are sorted or which Locations hold
  them. `location` rows come last, the Locations before the Categories (**Lock order**, `docs/concurrency.md`).

### Triage turned off

Where a Library has Triage off (**Features**, `docs/runtime.md`), nothing in it is triaged. So no other code asks for the
switch before it reads a triage flag.

- `TriageService.endTriage` sorts all of Triage as the switch is saved, those in no folder into the root folder, and
  takes every Triaged folder and Location into Browse. The assets in the Trash stay there, but leave Triage and their
  Sequences too, or a restore would bring them back into a Triage that is not there.
- **Call `TriageService.endTriageIfOffAfterCommit` from anything new that writes a triage flag.** A transaction that read
  the switch as on can commit after the sort of all of Triage, so it has to look again.

## Locations

A row of `location` is a Location or a Category. Memberships are as in **Albums**.

- **Path order** is the order of the Locations tab, of the dialogs' lists, of an asset's Locations and of results
  grouped by Location: the top level in natural order, and each Category directly followed by its own Locations. Order by
  the Category's sort key or else the row's own, then the Category itself before its Locations, then the row's. By name
  alone "Alba" would come before its Category "Italy".
- `category_id` has no cascade on purpose, so a Category's delete that forgets to move its Locations to the top level
  first fails.

## Map

The browser sends a viewport and a zoom and gets counts: the search's Plotted points by cell, and the Locations pinned
in the viewport that hold a match. All of it reads the relation the grid reads (`matching`), so every filter holds on
the map too.

- **What is plotted where is written twice**: `SearchQueries.plottedPoints` draws by it, and `bboxFilter` narrows a
  search to a Map area by it. Change both, or a Crowded pin opens on other assets than it counted.
- **So is the size of a cell**: `SearchService.cellDegrees`, and `cellDegreesAt` in `static/js/map/map-view.js`.
- **`viewport` and `bbox` are two things.** `viewport` clips what is drawn and is no filter: a Location in it counts
  every matching member, one with a position elsewhere included. `bbox` is the Map area of a Crowded pin's panel, which
  the map's routes ignore, so that the map behind the panel keeps showing the whole search.

**Place names.** Only `GeocoderService` talks to the geocoder, never the browser. Every query goes to a third party, so
`map.geocoder.enabled` is off by default. Log a failure by the geocoder's host alone: a provider's URL may hold its key.

## Custom fields

`CustomFieldService` changes the fields and their Presets, and `CustomFieldValueService` reads and changes the values
that assets have. The fields' own page is **Custom fields page** (`docs/ui/pages.md`). Values are changed in Asset detail
(**The Fields section**, `docs/ui/detail.md`), by the Edit fields dialog (**A change of fields**,
`docs/library-operations.md`), and by a drop in the explorer's Fields tab, which never makes a Preset.

- A field's type never changes. `CustomFieldType` and `FieldColor` say what a field can be, and the `CHECK`s of
  `custom_field` repeat it. Change both together, on both engines.
- An asset with no value in a field has no row for it. So in a boolean field, no value is not the same as false.

### Who may change them

| Change | Permission | Who checks it |
|---|---|---|
| A field or its Presets | Manage metadata | The route |
| The values of assets | Edit metadata | The route |
| A value that becomes a Preset as it is given to assets | Manage metadata as well | `CustomFieldValueService.add` and `change` |

- A value that is not among the field's Presets is refused, even to an Admin, unless the caller passes `addsPresets`,
  or names it among the `newPresets` of a `FieldChange`. Do so only when the user asked for a new Preset. Otherwise a typo
  would become one.
- `getValues` and `getFieldsOf` also answer for assets in Triage and in the Trash, so a route that a Guest can call has to
  refuse those assets itself (`visibleOnly`).

### Which assets a change of values reaches

- `add`, `remove`, `clear`, `change` and `changeMatching` reach the live assets and those that their Stacks hide, and
  leave one in the Trash as it is.
- `addToOne`, `removeFromOne` and `clearOne`, for Asset detail, reach the one asset, even where it is a Stack's primary,
  and are refused for one in the Trash.

**The Fields tab's counts** are made from bitmaps in memory of which assets have each value (`FieldValueIndex`). They
are not dropped automatically: a new method that writes values, in either service, ends in
`CustomFieldValueService.recorded` or calls `FieldValueIndex.invalidateAfterCommit` in its transaction. Otherwise the
counts stay wrong until the field's next recorded change or a restart. A move, a recycle or a purge drops nothing, as
each count asks SQL what matches (**Counts of Field values**, `docs/search.md`).

### What a change to a field does to its values

| Change | The values that assets have |
|---|---|
| A Preset is deleted | It goes from every asset. A field that uses Presets and has none left takes no value until it gets a Preset or Presets are turned off |
| Presets are turned on | Each becomes a Preset. Different spellings of one value become one Preset, spelled as most assets have it |
| Presets are turned off | Each asset keeps its values as its own, and all the field's Presets are deleted |
| The field goes from several values to one | They stay as they are: the change is refused while any asset has several |

No change of a field or its Presets changes an asset's Date Updated.

**What is lost for good.** Only `change` and `changeMatching` have an Undo (**The Undo of a change of values**,
`docs/library-operations.md`). Nothing brings back:

- a deleted field or Preset, and the values that went with it, those of assets in the Trash included
- the Presets that no asset has, and the order of them all, once Presets are turned off
- the less common spellings of a value, once Presets are turned on.

So a delete of a field takes the number of assets that the user was shown (`countAssets`), and is refused with the new one
if that is no longer right (`FieldAssetsChangedException`). No such number tells of the order of the Presets, and turning
Presets on takes none, so the dialog has to say what else will be lost.

### The save of a whole form

`CustomFieldService.saveForm` makes all that a field's dialog changes in one transaction, or nothing. It is the one way to
change a field, but for a Preset that is added with a value.

- **It is refused over a change since the form was opened.** Add anything more that the form shows of a field to
  `stateOf`, or a stale form overwrites another account's change of it. Leave the number of assets out of it: assets get
  values all the time.
- **It asks before it loses anything for good.** A Preset that is deleted while assets have it, and the unused Presets as
  Presets are turned off, must come confirmed with their numbers. Otherwise the save is refused with the current numbers
  (`FieldLossException`).
- **A refusal names its part**: a `ValidationException` by `Api.Field.CustomField`, with a Preset by its place in the form
  (`presetAt`). A taken name is a `DuplicateException`.
- **What the form does not list stays**, after the other Presets: the form may only have counted the values in use, and
  assets can have got more since it was opened.

The locks are in **What each writer takes** (`docs/concurrency.md`), and how a search finds values and Presets is in
**Text search** (`docs/search.md`).
