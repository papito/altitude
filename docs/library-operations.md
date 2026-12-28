# Library operations: stats, the Trash and whole searches

What every operation on assets must keep to: moves, recycles, restores, sorts and purges, the same over a whole search as
a Batch op, their Undo, the Library stats, and how deleted folders go for good.

| Where | What |
|---|---|
| `LibraryService`, `TriageService` (the sort), `PurgeService`, `ExternalAssetService` | The operations |
| `LiveAssets` | The steps they share as assets leave the live ones or come back; its comment lists them in order |
| `LibrarySearchService` | A search, its counts, and an operation on all that it matches |
| `BatchOp`, `BatchOpForm`, `BatchController`, `ExportController` | The Batch ops, the reader of their forms, their routes |
| `UndoService`, `LibraryChange` | The Undo |

What the page does is in `docs/ui/batch-ops.md`.

## Do

Which assets an operation may reach:

- **Never read a broken request as one for more assets.** A search that lost its view, a filter or an Exclusion matches
  more, so one with no view or with a malformed part is refused (**A whole search's parameters**, `docs/search.md`).
- **Ask `BatchOpForm.namesPickedAssets` before you read anything else** in a route that takes picked assets or a search
  (**Picked assets or a whole search**).
- **Hold a purge of a search to the assets its dialog counted**, and give that bound no default. Nothing brings a purged
  asset back (**A purge is held to its count**).
- **Run an operation on a whole search through `LibrarySearchService.onMatching` alone**, in a twin named `…Matching`
  over the operation on IDs. Never resolve a search to IDs in a route, and never write the operation a second time: the
  twin keeps every rule the operation has for assets given by ID. An export alone goes around it (**An export only
  reads**).
- **Exclude Recoverable assets from Library operations.** Treat their IDs as unknown. A statement that writes
  without reading its target first must exclude them itself. See [Who reads and writes
  one](external-recovery.md#who-reads-and-writes-one).
- **Have the dialog refuse what its submit would**, by the same reader and in the same words, before it counts anything.
- **Give every route of an operation its Permission gate**, but an export's, which needs none. The services check none,
  but for `AssetRules`, which judges each asset of a recycle, a restore and a move out of the Trash (**Rules past the
  decorators**, `docs/requests-and-access.md`).

How an operation writes:

- **Lock the assets first, then count and write exactly the rows the lock returned** (`AssetDao.getAssetsTo…`,
  `lockCompleted`). The IDs of a request or a search only say where to look: another Library's asset, one still
  importing, one marked for purging and one that a second request has just taken are not among the rows.
- **Write the stats through `StatsService.transition` alone**, in the operation's own transaction, from those rows.
- **Write sets, never asset by asset.** A search can match a whole Library, and as long as the statements run the
  transaction holds the tree's turn and, on SQLite, the one write connection.
- **Ask `StackRule` before you write an asset's folder, its Triage state or whether it is live**, and set what it says
  of the assets that leave their Stack in that same write (**Stacks**).
- **Take an asset out of the live ones only through `LiveAssets.leave`**, on the rows the operation locked.
- **Bring an asset back among the live ones only through `LiveAssets.rejoin`**, on rows locked under the tree's turn: a
  duplicate of a live asset stays as it is and is named in the answer.
- **Hand assets to the purge queue only after the transaction that marked them has committed**, the outermost one
  (`afterCommit`, as `purgeMarked` does): the last step deletes only a row that it finds marked, and on PostgreSQL a
  marking not yet committed is not found. Over a whole search that is with the answer of `onMatching`, never in the
  operation handed to it.
- **Never delete a folder for good at a user's request**, and have `FolderDao.getSpent` ask about a new table that
  refers to a folder (**Spent folders**).

## Library stats and purging

Six counters per Library, in `stats`, hold the number and the bytes of the assets that are sorted, in Triage and in the
Trash. An asset counts from the completion of its import until it is marked for purging, in one bucket: the Trash if it
is recycled, else Triage if it is triaged, else sorted.

- The buckets are spelled twice, in `StatsService.dimensionsOf` and in `StatDao.reconcile`, which repairs the stats at
  startup. Change both, and `StatDao.breakdown` where it changes which assets count. A repair, logged at WARN, means that
  some operation did not count what it did.
- The bytes are those of the originals, an External asset's included, which the store does not hold. Previews, Camera
  pictures and edited images count nowhere. So the stats do not say how much of the disk the app fills.
- A change below zero, or of a counter with no row, is a `ConstraintException` that fails the whole operation. A new
  counter needs its row in `RepositoryService.addRepository`.
- `StatsService.getBreakdown` reads every asset at each call, so a page asks for it apart from its own render.

**What an operation leaves.** An ID that an operation cannot take is left out, not refused, but for a restore, a new
Stack and a change of values in a Custom field, which answer an ID of no asset of the Library with a 404. Name in the
answer what the user has to hear of: the External assets that a move or a recycle leaves (**What a user does with its
assets**, `docs/external-folders.md`), and the duplicates that a restore or a move does. What each operation does to a
Sequence is in **Assignment** (`docs/sequences.md`).

A recycle takes the assets out of their albums and Locations and their covers off their Faces, but keeps both aside
(`recoverable_membership`; `recoverable_cover`, **Covers and people with no Face**, `docs/faces.md`). Every way out of the
Trash puts back the memberships in albums and Locations still there, and the covers where nobody changed them. A
duplicate held back in the Trash keeps both until it leaves.

**Sorting out of Triage.** The sort alone takes an asset out of Triage, and only the sort's Undo puts it back: one that is
moved to a folder stays triaged, and so does one recycled from Triage, in the Trash and once it is out. A sorted asset
carries no Sequence and is always in a folder, the root folder if it was in none.

**The purge queue.** An asset marked for purging (`is_purged`) is **purge-pending**: in no library operation, no stat
and no results, and not found by its ID, while its row, files and Faces are still there, possibly for days. So a new read
of the Trash leaves it out by that flag, and a route that serves what is stored of an asset without reading the asset asks
`AssetService.requireNotMarkedForPurging`.

- Keep the order of the queue (`PurgePipelineService`): the covers move off the asset's Faces, the files of the Faces go,
  then those of the asset, and the row last. Were the row to go first, the key would empty the cover, nothing would pick
  another, and nothing would tell which files are left.
- An asset stops at the first step that fails and stays purge-pending. The daily job and each start queue it again
  (`requeuePurgePending`), so every step must change nothing the second time.
- A discarded import whose files could not all be deleted, or with a failed upload that may still arrive, is
  purge-pending too, with its import unfinished.
- All Libraries share the queue and take turns by the whole purge, so a large one holds up the next.
- A Recoverable asset is marked for purging as well, but is not purged while it is one (**The end of the window**,
  `docs/external-recovery.md`).

**The hold.** During a backup `PurgePipelineService.holding` keeps the queue from taking anything new. So for every
asset that a database snapshot taken within the hold shows as complete and not purge-pending, the original, the images
and those of its Faces are there until the hold ends. This rests on these rules:

- `enqueue` is the one way into the queue, and is called only once the marking has committed.
- The purge queue alone deletes the original of an asset whose import has completed.
- What else deletes a file of such an asset does so once the change has committed, and through
  `PurgePipelineService.onceReleased`, as `PersonService.purgeLostFaceFiles` does for the image of a Face that is gone.
- A version of an asset's images that is replaced during a hold is left for the asset's purge, never deleted when the
  hold ends (`AssetService.deleteImages`). A file of an External folder that is put back as it was makes its former
  Preview current again, and a delete that waited would then take it.

A Library on an Object store is not held up, as no Backup has its files. What waits is in memory: after a stop during the
hold the next start queues the assets, but the images of Faces that waited stay in the store with no row to them.

## Stacks

A Stack has no table: it is a primary and the live assets whose `stack_primary_id` names it. So there is none of one
asset, and nothing to clean up. `StackService` makes and changes them.

**What must hold.** A live asset that names a primary is in the folder and the Triage state of that primary, which is
live and names none itself. Browse, Triage and a folder leave such an asset out without looking for its primary
(**Stacks in the results**, `docs/search.md`), so one that breaks this is lost from sight. No constraint says it.
`StackRule` decides, every writer asks it, and a suite that extends `Stacks` checks it after each test.

| What happens | The Stack |
|---|---|
| An operation on live assets names the primary | It takes every asset of the Stack: the locking reads (`getAssetsToMove`, `getAssetsToRecycle`, `getAssetsToSort`, `getAssetsToShift`) and `withStacks` add those it hides |
| It names a hidden asset, which a search can show by itself | That asset alone. A move elsewhere or a sort takes it out of the Stack |
| A primary goes without the others: Curation's recycles, the files of an External folder | The next asset in the Stack's order is the primary (`StackRule.settle`) |
| A recycle, a Recoverable asset | The asset keeps the primary it names. The Trash folds nothing, so a restore and a purge take the assets named alone |
| A way back, the Undo of a move or of a sort | The asset is hidden again if its primary is live beside it, or comes back beside it in the same call (`StackRule.returning`), and is on its own otherwise. An Undo takes the primary that the asset had before the change, and leaves behind what else the asset hides by then (`AssetService.putBack`) |
| A purge | Marking an asset takes it out of its Stack. Its delete takes the pointer off the assets that still name it |

- **With a Feature off** (**Features**, `docs/runtime.md`) this still holds. With Folders off an asset still has a folder,
  so assets of different folders are refused, in words that ask for no move.
- Never choose a primary by Image quality, whose scores do not compare (**Do**, `docs/sequences.md`). A Stack's order is
  `StackRule.order`, which `AssetDao.getStack` spells again in SQL.

**Who waits for whom.** A recycle of assets given by ID takes no turn of the tree. So while it waits for a primary's row,
another asset can be stacked under that primary, which its lock then does not find. `AssetService.withAllHidden` looks
again once it holds the rows, and takes all locks anew where one was missed. Whoever hides an asset under a primary locks
the primary's row first, a restore too (`lockWithPrimaries`), so nothing is missed after that.

## An operation on a whole search

After Select all outside a Describe search a Batch op names a search and its Exclusions, not assets.
`LibrarySearchService.onMatching` takes the tree's turn, resolves the search, reads the ID of every match and hands the
IDs to the operation, all in one transaction that rolls back whole.

- **It takes the assets that match as it runs**, past the page and the cap of the total, and one imported since the dialog
  counted too. So the number a dialog states is a promise for a purge alone.
- **The matches are the results, and the operation adds what they hide**, as it does for picked assets. The dialog's
  count has both (`LibrarySearchService.countFor`), a removal's only those that are in its album or Location. An
  excluded primary keeps the assets it hides out as well.
- **The Exclusions are part of the query** (`SearchQuery.exceptIds`). `WholeSearch.query` puts them in, and both the
  dialog's count and the operation use that query. Never take them off a count or a set of IDs afterwards.
- **A Describe search is refused**: its ranking ends where a threshold and a limit say. A count knows nothing of a
  description, so a route that counts calls `WholeSearch.refuseDescription` first. The page asks for the IDs of the
  matches as the user selects them (`LibrarySearchService.describedMatches`), and the op is then one on picked assets.
- **The services do not check the view**, but for the sort. A move of a search of the Trash would go through and restore
  the assets. `BatchOp.actsIn` says which views an op acts in, and the reader of the form refuses any other.
- **An operation that takes live and recycled assets alike is held to the state its search is of**, as `moveMatching`
  hands on `SearchQuery.isRecycled`. A recycle by ID takes no turn, so one under way can leave its assets among the
  matches, and the move would bring them back out of the Trash.
- A caller with a transaction of its own calls `onMatching` before it locks a row (**Lock order**,
  `docs/concurrency.md`).

### From the dialog to the operation

`BatchController.confirmDialog` answers the dialog, whose hidden fields carry the filters as they were sent, the
Exclusions, the target and a purge's bound. The submit resolves the search again.

- A submit answers numbers (`batchOpResponse`), never lists of IDs: its success detail is a response header, which cannot
  hold thousands.
- The target of a move or an add is `targetId`, since `folderId`, `albumId` and `locationId` are filters of the search.
  With none in the dialog's request it is still to be picked there; an empty one is refused. A removal's target is the
  one album or Location its search is narrowed to, and a search of none or of several is a 400. A removal of picked
  assets from a Location names it as `targetId`.
- The dialog and the submit both read the target, scoped, even if the search matches nothing: unknown or another
  Library's it is a 404, and a folder in the Trash or of an External folder, or a Category in a Location's place, is a
  409. The submit of an add shows these as errors of its form.

**A new Batch op** takes:

1. A case in `BatchOp`: its API value, which `Const.batchOps` in `static/js/constants.js` repeats; its submit route; and
   in `anyOf` the Permissions its route for picked assets takes.
2. Its views in `BatchOp.actsIn`, and a place in `leavesExternal` if it leaves External assets where they are.
3. A twin over `onMatching`, and a submit that takes picked assets too (**Picked assets or a whole search**) and reads a
   search with `BatchOpForm.wholeSearch(form, op)`.
4. Its words in `htmx/batch_confirm_dialog`, or a dialog of its own, and then no place in `BatchOp.Confirmed`.

An op that writes nothing has no Permission and no twin. Each of its routes that is no GET says so in `RouteTableTests`
(`.onlyReading`).

### An export only reads

`ExportService` reads what an export holds, `contents` for picked assets and `contentsMatching` for a search, in one
read-only transaction that takes no turn. No transaction is open while a file is rendered or sent.

- **The dialog, the check before the download and the download each read the contents anew**, from the same `scope`. So
  an archive holds what matches as the download starts, not what the dialog counted.
- **What cannot be exported ends nothing.** The dialog counts the originals that the last scan could not read. The
  download tries every one, and an archive's `NOT EXPORTED.txt` names those left out, cut short or exported without
  their Edit (`ExportStreaming`).
- **An outage of the Library's Object store ends an export.** While the Library is Unreachable the dialog, the check and
  each download are a 503. An archive under way is cut off and its connection closed, because a finished one would list
  every remaining file as lost (**Object stores**, `docs/runtime.md`).
- **A folder's Export is a search** of that folder and every one below it, in the page's view. `fromFolder` changes only
  the archive's name and what the dialog opens on.
- How an edited photo is rendered is **An export's render** (`docs/image-edits.md`), and what becomes of an External
  asset is **The original of an asset** (`docs/external-folders.md`).

### A purge is held to its count

An asset that lands in the Trash while the dialog is open has to stay there. So the dialog hands on a digest of the IDs
counted and the time of the latest recycle, read from one snapshot (`PurgeBound`), and `purgeMatching` holds the rows it
locked to both: an asset recycled later is left in the Trash, and where the rest are not the very assets counted the purge
is refused whole.

Keep both. On the time alone, the purge would take an asset that was in the Trash all along and has come to match, as
its folder is moved or its Person merged; one whose recycle committed after the count with an earlier stamp; and one
that the Undo of a move put back with the stamp it had. Emptying the whole Trash has no bound, and neither has a purge
of picked assets, which are named.

### Picked assets or a whole search

The field `assetIds` decides by being there, whatever it holds: an empty or malformed list is refused as a list, never read
as a search. Beside it any field of a search is a 400, but for `BatchOpForm.fieldsBesidePickedAssets`.

- **A form of picked assets always sends `assetIds`, even empty.** A move's has a `view` as well, so without the field
  it would be a move of that whole view.
- **The dialog and the submit of every op take picked assets too, except a removal from an album.** The page removes
  picked assets from an album through the album API, and no matches are ever listed in an album, since a description
  cannot be combined with one.
- A dialog that states the number of picked assets counts them by the same rules as a search
  (`LibrarySearchService.countPicked`). Otherwise the number would depend on how they were selected.
- **A form of picked assets that states a number has `isCounted`.** Without it a refused submit is answered with the
  form that states none.
- **The dialog of a purge or a restore** counts the picked assets that are in the Trash now
  (`AssetService.getIdsInTrash`) and hands on these IDs alone: one that was left out can be back in the Trash by the
  submit, and would be purged beyond the number confirmed. The asset API's purge and restore ask nothing and are for API
  clients. Never call them from the page.

**A move's own dialog.** A move whose folder is not named yet is confirmed where the folder is chosen,
`htmx/move_to_folder_dialog`. Its submit, `BatchController.move`, holds picked assets to those out of the Trash, so one
recycled since it was picked stays there. A drop of picked assets on a folder has no dialog, unless they are listed
matches (**Selection**, `docs/ui/wiring.md`): it is the asset API's move, which takes them out of the Trash too. The
success detail names a folder made for the move as `newFolder`, with its `adoptedNames` (**The success detail**,
`docs/organizing.md`).

**A new folder.** A move's form that has the field `name`, whatever it holds, asks for a new folder, and its `targetId`
is then the folder to make it in. An empty name is refused as a name, never read as a move into the parent.

- The folder is added as Add folder adds one (**Triaged folders and Locations**, `docs/organizing.md`), in the
  transaction of the move: both or neither. It is added even where nothing is left to move, but not for External assets
  alone.
- A refused name or parent answers the form again, with a new count if it stated one. Any other refusal is plain text.
- `FolderForm` is the one place of the rules for a folder's name in a form, and a new form reads the name through it.

**The adds.** Add to album and Add to location have one submit each for both forms, on the album's and the Location's
own routes (`TargetForms`). An error of a field answers the form again, with a new count if it stated one, so that
it states what the next submit adds. A malformed search, or one with no `targetId` at all, is a plain-text 400: an empty
`targetId` asks Add to album for a new album, and a missing one must never be read so.

**A change of fields.** The dialog (`htmx/edit_fields_dialog`) says what the assets have now in each field, from a tally in
SQL (`CustomFieldValueService.tally`), as the values of a whole search would take too much memory. A `fieldId` in the
request shows that field alone, with its `value` filled in if there is one.

- The form sends its rows as one JSON text, `changes`, which `FieldChangeForm` reads. What was typed is apart from what was
  picked, as it alone may become a Preset.
- It is applied whole or not at all. A value that a field refuses answers the form again, with the reason at its row.

## Undo

An operation answers its change, a case of `LibraryChange`. Once it has committed, its route has `UndoService.remember`
keep the change and adds the ID of the Undo to its answer (`BaseController.withUndo`). `UndoController` checks the
Permissions and the Feature of the change, as the operation's route does, before it calls `undo`. `UndoService.takeBack`
leads to the way back of each change, whose comment says what counts as still as the change left it. Curation has an Undo of
its own (**The Undo of an outcome**, `docs/sequences.md`).

- **The changes are in memory alone, on purpose**: a table would get a row for every asset of a large move, useless
  seconds later. `Const.Undo` limits them, and a restart forgets them.
- **An Undo that fails can be tried again** under the same ID, so it must have changed nothing. Only a 410 tells the page
  that the server no longer has it.
- **Only what is still as the change left it goes back**, by the rows as the Undo has locked them. The rest stays and is
  counted as `left`, for whatever reason: changed again, purged, a duplicate of a live asset, or its folder gone for good.
  So changes can be undone in any order, and an asset that is gone is never a 404.
- **Anything put back counts as undone** (`isUndone`), also where it is no asset, such as the folder that a move added.
  `back` and `left` count assets alone. The page's words follow from the three (`js/assets/undo.js`), so another kind of
  change needs none of its own.
- **An Undo is an operation too.** It keeps to every rule of this guide, with `AssetRules`, `LiveAssets` and `StackRule`.
- **A refusal always has the same words**, whether the Undo is used, pushed out, expired, unknown, or of another account or
  Library. It takes nothing from the account that has the Undo.
- **The Undo of a move gives an asset that goes back to the Trash the stamp it had there**, never a new one. By that stamp
  the Undo of its recycle still finds it, and a purge confirmed meanwhile is refused.
- **An album or a Location that was deleted since comes back with the ID it had**, so that the Undos of several changes to
  it all find the same one (`MembershipService.broughtBack`).

**The Undo of a change of values** keeps to the rules that the field has by now
(`CustomFieldValueService.undoChange`): an asset does not get its former values back in a field that is gone, that now takes
one value where the asset had several, or that has lost a Preset that the asset had. A Preset that the change added stays.
With former texts of over `Const.Undo.MAX_FORMER_CHARACTERS` in all, a change has no Undo.

**Back to Triage.** A sort, a move of assets or of a folder, and an add to a Location can take Triaged folders and Triaged
Locations into Browse (**Entering Browse**, `docs/organizing.md`). The change records which ones it took there, as
`enterBrowse` answers them, and its Undo makes those alone triaged again (`returnToTriage` of `FolderService` and
`LocationService`). One that was in Browse before the change stays there, even if it is empty by now, and so does one that
something else keeps there: `setTriaged` of the two DAOs says what does.

- What is in the Trash keeps it there too, and for a Location a Recoverable asset, as either can come back to it. An asset
  marked for purging does not.
- Call `returnToTriage` under the tree's turn (**Why the turns and the accounts come first**, `docs/concurrency.md`), and
  as the last step of the Undo: until then, what the change put into a folder or a Location would keep it in Browse.
- The assets go back in any case, as a folder or a Location of Browse can hold triaged assets. With Triage off, no folder or
  Location is made triaged, and the Undo of a sort is refused.

**An operation that gets an Undo** takes:

1. A case of `LibraryChange`, which holds the IDs of its assets with what the Undo needs of each, and none of their rows, as
   a change can be of every asset of a Library. Its Permissions and its Feature are those of the operation's `BatchOp`,
   where it is one. `isNothing` says when there is no Undo.
2. The change in the operation's answer, gathered in the operation's own transaction from the rows that it locked. It
   includes what the operation took into Browse (**Back to Triage**).
3. The way back, beside the operation in its service, as one transaction, called by `UndoService.takeBack`. It answers the
   assets that are back and whether anything else was undone.
4. `withUndo` in each of its routes, around the JSON it answers or the success detail. On the page, the message of the
   operation then gets the action that `undoAction` makes from that `undo` (`js/assets/undo.js`).
5. A row in **What each writer takes** (`docs/concurrency.md`), and one in the table of operations of `UndoServiceTests`,
   with what may become of an asset since.

## Spent folders

A folder's delete, and the Undo of a change that added the folder, only mark it recycled, so that restoring one of its
assets, or the Undo of the delete, brings it back. A spent folder (the code's word: no page shows one) is a recycled folder
that nothing needs any more (`FolderDao.getSpent`). `FolderService.deleteSpent` deletes them for good, at startup and once
a day.

- Keep it a sweep, not the last step of a purge. Each purged asset would need a second transaction, under the tree's
  turn, and a folder that was empty when it was deleted, or that a Watch folder let go of later, would still be missed.
- A closed Import does not hold its folder: it keeps the folder's path instead (**Import history and the status feed**,
  `docs/import.md`). An Import in progress does hold it: with no destination its remaining files would go to Triage
  instead of failing.
