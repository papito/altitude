# Library operations: stats, the Trash and whole searches

Moves, recycles, restores, sorts, purges and exports, of picked assets or a whole search, their Undo, the Library
history, the Library stats and spent folders. The page's side is in [ui/batch-ops.md](ui/batch-ops.md).

## Do

Which assets an operation may reach:

- **Never read a broken request as one for more assets** (**A whole search's parameters**, `docs/search.md`).
- **Ask `BatchOpForm.namesPickedAssets`** (`pickedIn`) **before you read anything else** in a route that takes picked
  assets or a search (**Picked assets or a whole search**).
- **Hold a purge of a search to the assets its dialog counted**, and give that bound no default. Nothing brings a purged
  asset back (**A purge is held to its count**).
- **Run an operation on a whole search only through `LibrarySearchService.onMatching`**, in a `…Matching` twin over the
  operation on IDs, so that it keeps all the rules of that operation. Never resolve a search to IDs in a route. An
  export, which only reads, goes around it.
- **Leave Recoverable assets out of Library operations** (**Do**, `docs/external-recovery.md`).
- **Have the dialog refuse what its submit would**, by the same reader and in the same words, before it counts anything.
- **Give every route of an operation its Permission gate**, but an export's, which needs none. What the services check
  themselves is in **Rules past the decorators** (`docs/requests-and-access.md`).

How an operation writes:

- **Lock the assets first, then count and write exactly the rows the lock returned** (`AssetDao.getAssetsTo…`,
  `lockCompleted`). The IDs of a request or a search only say where to look.
- **Write the stats through `StatsService.transition` alone**, in the operation's own transaction, from those rows.
- **Write sets, never asset by asset.** A search can match a whole Library.
- **Ask `StackRule` before you write an asset's folder, its Triage state or whether it is live**, and set what it says
  of the assets that leave their Stack in that same write (**Stacks**).
- **Take an asset out of the live ones only through `LiveAssets.leave`**, on the rows the operation locked.
- **Bring an asset back among the live ones only through `LiveAssets.rejoin`**, on rows locked under the tree's turn: a
  duplicate of a live asset stays as it is and is named in the answer.
- **Hand assets to the purge queue only in `afterCommit`** (as `purgeMarked` does): its last step deletes only a row
  that it finds marked, and on PostgreSQL a marking not yet committed is not found.
- **Never delete a folder for good at a user's request** (only the removal of an External folder deletes its own), and
  have `FolderDao.getSpent` ask about a new table that refers to a folder (**Spent folders**).

## Library stats and purging

Six counters per Library, in `stats`: the number and the bytes of the assets that are sorted, in Triage and in the Trash.
An asset counts from the completion of its import until it is marked for purging, in one bucket: the Trash if it is
recycled, else Triage if it is triaged, else sorted. Bytes are those of the originals alone, External ones too: the
files of all versions (`asset.stored_bytes`), a file that two versions share once. `size_bytes` is the size of the
latest version alone, for a page that shows the asset, a sort by size and an export.

- The buckets are spelled twice, in `StatsService.dimensionsOf` and in `StatDao.reconcile`, which repairs the stats at
  startup. Change both, and `StatDao.breakdown` where it changes which assets count. A repair, logged at WARN, means that
  some operation did not count what it did.
- A change below zero, or of a counter with no row, fails the whole operation. A new counter needs its row in
  `RepositoryService.addRepository` and, for existing Libraries, a Migration step.
- `StatsService.getBreakdown` reads every asset, so a page asks for it apart from its own render.

**What an operation leaves.** An ID that an operation cannot take is left out, not refused. But a restore, a new Stack
and a change of values in a Custom field answer an ID of no asset of the Library with a 404. Name in the answer the
External assets that a move or a recycle leaves (**What a user does with its assets**, `docs/external-folders.md`), and
the duplicates that a restore or a move leaves in the Trash. For Sequences, see **Assignment** (`docs/sequences.md`).

A recycle takes the assets out of their albums and Locations and their covers off their Faces, but keeps both aside
(`recoverable_membership`; `recoverable_cover`, **Covers and people with no Face**, `docs/faces.md`). Every way out of
the Trash puts back the memberships in albums and Locations still there, and the covers where nobody changed them. A
duplicate held back in the Trash keeps both until it leaves.

**Sorting out of Triage.** Only a sort takes an asset out of Triage (turning Triage off sorts too), and only the sort's
Undo puts it back. A triaged asset that is moved or recycled stays triaged, also once it is out of the Trash. A sorted
asset has no Sequence and is always in a folder, the root folder if it was in none.

**The purge queue.** An asset marked for purging (`is_purged`) is **purge-pending**: in no library operation, stat or
results, and not found by its ID, while its row, files and Faces may be there for days.

- A new read of the Trash leaves it out by that flag. A route that serves what is stored of an asset without reading the
  asset asks `AssetService.requireNotMarkedForPurging`.
- Keep the order of the queue (`PurgePipelineService`): the covers move off the asset's Faces, the files of the Faces
  go, then those of the asset, and the row last. Were the row to go first, the key would empty the cover, nothing would
  pick another, and nothing would tell which files are left.
- An asset that fails a step stays purge-pending, and the daily job and each start queue it again
  (`requeuePurgePending`). So every step must be safe to repeat.
- A discarded import whose files could not all be deleted, or with a failed upload that may still arrive, is
  purge-pending too, with its import unfinished.
- All Libraries share the queue and take turns by the whole purge, so a large one holds up the next.
- A Recoverable asset is marked for purging as well, but is not purged while it is one (**The end of the window**,
  `docs/external-recovery.md`).

**The hold.** During a backup `PurgePipelineService.holding` keeps the queue from taking anything new. So every asset
that a database snapshot taken within the hold shows as complete and not purge-pending keeps its original, its images
and those of its Faces until the hold ends. This rests on these rules:

- `enqueue` is the one way into the queue.
- The purge queue alone deletes the original of an asset whose import has completed, but for the file of a deleted version.
- A replaced version of an asset's images goes through `AssetService.deleteImages`, which during a hold leaves it for the
  asset's purge. Never delete it when the hold ends: a file of an External folder that is put back as it was makes its
  former Preview current again.
- Any other delete of such an asset's files comes after the commit, through `PurgePipelineService.onceReleased`, as
  `PersonService.purgeLostFaceFiles` does for the image of a Face that is gone. By then the file may be in use again, so
  `VersionService` looks at the versions anew.

A Library on an Object store is not held, as no Backup has its files. What waits is in memory: a stop during a hold
leaves the waiting Face images in the store with no row to them. Files of versions have a mark (`asset.needs_cleanup`).

## Stacks

A Stack has no table: it is a primary and the live assets whose `stack_primary_id` names it (`StackService`).

**The invariant.** A live asset that names a primary is in the folder and the Triage state of that primary, which is
live and names none itself. Browse, Triage and a folder leave such an asset out without looking for its primary
(**Stacks in the results**, `docs/search.md`), so one that breaks this is lost from sight. No constraint enforces it:
every writer asks `StackRule`, and a suite that extends `Stacks` checks it after each test.

| What happens | The Stack |
|---|---|
| An operation on live assets names the primary | It takes every asset of the Stack: the locking reads (`getAssetsToMove`, `getAssetsToRecycle`, `getAssetsToSort`, `getAssetsToShift`) and `withStacks` add those it hides. `LocationService.setLocationAlone` and `removeAssetsAlone` take the primary by itself |
| It names a hidden asset, which a search can show by itself | That asset alone. A move elsewhere or a sort takes it out of the Stack |
| A primary goes without the others: Curation's recycles, the files of an External folder | The next asset in the Stack's order is the primary (`StackRule.settle`) |
| A recycle, a Recoverable asset | The asset keeps the primary it names. The Trash folds nothing, so a restore and a purge take the assets named alone |
| A way back, the Undo of a move or of a sort | Hidden again only if its primary is live beside it or comes back beside it in the same call (`StackRule.returning`). An Undo gives back the primary the asset had before the change, without what else it hides by now (`AssetService.putBack`) |
| The Undo of a removal from a Stack | The asset goes back only if it is in no Stack and shares its place with the primary, which still is one (`StackService.undoRemoval`). A former primary takes over all that is in the Stack by now |
| A purge | Marking an asset takes it out of its Stack. Its delete takes the pointer off the assets that still name it |

- The invariant holds with a Feature off too (**Features**, `docs/runtime.md`). With Folders off, assets of different
  folders are still refused, in words that ask for no move.
- Never choose a primary by Image quality (**Do**, `docs/sequences.md`). `AssetDao.getStack` spells `StackRule.order`
  again in SQL.
- A recycle by ID takes no turn of the tree, so an asset can be stacked under a primary while the recycle waits for that
  row, and its lock misses it. `AssetService.withAllHidden` looks again and takes all locks anew. Whoever hides an asset
  under a primary locks the primary's row first, a restore too (`lockWithPrimaries`).

## An operation on a whole search

After Select all a Batch op names a search and its Exclusions, not assets. `LibrarySearchService.onMatching` takes the
tree's turn, resolves the search and hands the ID of every match to the operation, in one transaction.

- **It takes the assets that match as it runs**, past the page and the cap of the total, with any imported since the
  dialog counted. So only a purge holds to the number its dialog states.
- **The operation adds what the matches hide.** The dialog's count has those too (`LibrarySearchService.countFor`), a
  removal's only the ones in its album or Location. An excluded primary keeps the assets it hides out as well.
- **The Exclusions are part of the query** (`WholeSearch.query`). Never take them off a count or a set of IDs afterwards.
- **A Describe search is refused.** A route that counts calls `WholeSearch.refuseDescription` first. The page instead
  selects the strong matches as picked assets (`LibrarySearchService.strongMatches`).
- **The services do not check the view**, but for the sort: a move of a search of the Trash would restore the assets.
  `BatchOp.actsIn` says which views an op acts in, and `BatchOpForm.wholeSearch` refuses any other.
- **An operation that takes live and recycled assets alike is held to the state its search is of**, as `moveMatching`
  hands on `SearchQuery.isRecycled`. A recycle by ID takes no turn, so one under way can leave its assets among the
  matches, and the move would bring them back out of the Trash.
- A caller with a transaction of its own calls `onMatching` before it locks a row (**Lock order**,
  `docs/concurrency.md`).

### From the dialog to the operation

- A submit answers numbers (`batchOpResponse`), never lists of IDs: its success detail is a response header, which cannot
  hold thousands.
- The target of a move or an add is `targetId`, since `folderId`, `albumId` and `locationId` are filters of the search.
  With none in the dialog's request it is still to be picked there; an empty one is refused.
- A removal's target is the one album or Location its search is narrowed to; none or several is refused. A removal of
  picked assets from a Location names it as `targetId`.
- The dialog and the submit both read and check the target, even if the search matches nothing.

**A new Batch op** takes:

1. A case in `BatchOp`: its API value, which `Const.batchOps` in `static/js/constants.js` repeats; its submit route; and
   in `anyOf` the Permissions its route for picked assets takes.
2. Its views in `BatchOp.actsIn`, and a place in `leavesExternal` if it leaves External assets where they are.
3. A twin over `onMatching`, and a submit that takes picked assets too and reads a search with
   `BatchOpForm.wholeSearch(form, op)`.
4. Its words in `htmx/batch_confirm_dialog`, or a dialog of its own, and then no place in `BatchOp.Confirmed`.
5. The page's side, in `docs/ui/batch-ops.md`.

An op that writes nothing has no Permission and no `onMatching` twin. Each of its routes that is no GET says so in
`RouteTableTests` (`.onlyReading`).

### An export only reads

`ExportService.contents` (picked assets) and `contentsMatching` (a search) read in one read-only transaction that takes
no turn. No transaction is open while a file is rendered or sent.

- **The dialog, the check before the download and the download each read the contents anew**, from the same `scope`.
- **What cannot be exported ends nothing.** The dialog counts the originals that the last scan could not read, but the
  download tries every one. An archive's `NOT EXPORTED.txt` names those left out, cut short or exported without their
  Edit (`ExportStreaming`).
- **An outage of the Library's Object store does end it** (**Object stores**, `docs/runtime.md`): the dialog, the check
  and each download are a 503. Cut off an archive under way, never finish it: it would list every remaining file as lost.
- **A folder's Export is a search** of that folder and every one below it, in the page's view. `fromFolder` changes only
  the archive's name and the dialog's choices.
- Rendering an Edit: **An export's render** (`docs/image-edits.md`). External assets: **The original of an asset**
  (`docs/external-folders.md`).

### A purge is held to its count

An asset that lands in the Trash while the dialog is open has to stay there. So the dialog hands on a `PurgeBound`, read
from one snapshot: a digest of the IDs counted and the time of the latest recycle. `purgeMatching` leaves an asset
recycled later in the Trash, and refuses the whole purge where the rest are not the very assets counted.

Keep both. On the time alone, the purge would take an asset that was in the Trash all along and has since come to match
(its folder moved, its Person merged), one whose recycle committed after the count with an earlier stamp, and one that
the Undo of a move put back with its old stamp. Emptying the whole Trash and a purge of picked assets have no bound.

### Picked assets or a whole search

The field `assetIds` decides by being there: an empty or malformed list is refused as a list, never read as a search.
Beside it any field of a search is a 400, but for `BatchOpForm.fieldsBesidePickedAssets`.

- **A form of picked assets always sends `assetIds`, even empty.** That of a move or of Set location has a `view` as
  well, so without the field it would take that whole view.
- **The dialog and the submit of every op take picked assets too**, but for a removal from an album, which the page does
  through the album API.
- A dialog that states the number of picked assets counts them by the same rules as a search
  (`LibrarySearchService.countPicked`). Its form has `isCounted`, or a refused submit is answered with the form that
  states no number.
- **The dialog of a purge or a restore** hands on only the picked IDs that are in the Trash now
  (`AssetService.getIdsInTrash`): one left out could be back in the Trash by the submit, and be purged beyond the number
  confirmed. The asset API's purge and restore confirm nothing and are for API clients: never call them from the page.
- **The Move to folder dialog's submit** (`BatchController.move`) holds picked assets to those out of the Trash. The
  asset API's move, which a drop on a folder uses, takes them out of the Trash too.

**A new folder.** A move's form that has the field `name`, whatever it holds, asks for a new folder, and its `targetId`
is then the folder to make it in. An empty name is refused as a name, never read as a move into the parent.

- The folder is added as Add folder adds one (**Triaged folders and Locations**, `docs/organizing.md`), in the
  transaction of the move. It is added even where nothing is left to move, but not for External assets alone.
- The success detail names it `newFolder`, with its `adoptedNames` (**The success detail**, `docs/organizing.md`).
- A refused name or parent answers the form again, with a new count if it stated one.
- Read a folder's name in a form through `FolderForm`, the one place of its rules.

**The adds.** Add to album and Set location have one submit each for both forms (`TargetForms`). An error of a field
answers the form again, with a new count if it stated one. A malformed search is a plain-text 400.

- An empty `targetId` asks for a new album or Location. A missing one must never be read so: it is a plain-text 400 for a
  search, and for Set location with picked assets too.
- The form sends the fields of a new target with an existing one as well, blank or not. Check them only where `targetId`
  is empty.

**A change of fields.** `htmx/edit_fields_dialog` shows a tally made in SQL (`CustomFieldValueService.tally`): the values
of a whole search would take too much memory. A change is applied whole or not at all, and a refused value answers the
form again with the reason at its row. Only typed text (`typed`), never a picked value, may become a Preset.

## Undo

An operation answers its change, a case of `LibraryChange`. Once it has committed, its route calls
`BaseController.withUndo`, which has `UndoService` remember the change under the ID of its entry in the Library history,
so that the message and the history offer the same Undo. `UndoController` checks the change's Permissions and Feature.
A Curation outcome also has an Undo of its own (**The Undo of an outcome**, `docs/sequences.md`).

- **Changes are kept in memory alone, on purpose** (`Const.Undo`): a table would get a row for every asset of a large
  move.
- **An account's newest three changes in a Library are always kept for their hour**, or an Undo in a list would vanish
  for no reason that its reader can see. Older ones go, the oldest first, while all that is kept, of every account and
  Library, is over the limits on assets and former texts.
- **An Undo that fails can be tried again** under the same ID, so it must have changed nothing. Only a 410 tells the page
  that the server no longer has it.
- **An Undo that puts nothing back stays available** for the rest of its hour, as it works once the later changes are undone.
- **Only what is still as the change left it goes back**, by the rows as the Undo has locked them. The rest is counted as
  `left`. So changes can be undone in any order, and an asset that is gone is never a 404.
- **Anything put back counts as undone** (`isUndone`), also where it is no asset, such as the folder that a move added.
  `back` and `left` count assets alone. The page words its message from the three (`js/assets/undo.js`).
- **An Undo is an operation too.** It keeps to every rule of this guide, with `AssetRules`, `LiveAssets` and `StackRule`.
- **An Admin can undo any account's change in the Library.** The Undo takes the Permissions of whoever presses it.
  The History pages offer only what `UndoService.available` has and `UndoController.mayUndo` lets through, by the rules
  of the press.
- **A refusal always has the same words**, whether the Undo is used, pushed out, expired, unknown, of another Library or,
  for a User, of another account. It takes nothing from the account that made the change.
- **The Undo of a move gives an asset that goes back to the Trash the stamp it had there**, never a new one. By that stamp
  the Undo of its recycle still finds it, and a purge confirmed meanwhile is refused.
- **An album or a Location that was deleted since comes back with the ID it had**, so that the Undos of several changes to
  it all find the same one (`MembershipService.broughtBack`).

**The Undo of a change of values** keeps to the field's rules as they are now (`CustomFieldValueService.undoChange`). No
former values go back into a field that is gone, that now takes one value where the asset had several, or that has lost
a Preset the asset had. A Preset that the change added stays. With former texts of over
`Const.Undo.MAX_FORMER_CHARACTERS` in all, a change has no Undo.

**Back to Triage.** A sort, a move of assets or of a folder, and a set of a Location can take Triaged folders and Triaged
Locations into Browse (**Entering Browse**, `docs/organizing.md`). The change records which ones it took there, as
`enterBrowse` answers them, and its Undo makes those alone triaged again (`returnToTriage` of `FolderService` and
`LocationService`). One stays in Browse where something else keeps it there, as `setTriaged` of the two DAOs says: an
asset in the Trash that can come back to it does, for a Location a Recoverable one too, but one marked for purging does
not.

Call `returnToTriage` under the tree's turn (**Why the turns and the accounts come first**, `docs/concurrency.md`), and
as the last step of the Undo: until then, what the change put into a folder or a Location would keep it in Browse.

**An operation that gets an Undo** takes:

1. A case of `LibraryChange`, which holds the IDs of its assets with what the Undo needs of each, and none of their rows,
   as a change can be of every asset of a Library. Its Permissions and its Feature are those of the operation's
   `BatchOp`, where it is one. `isNothing` says when there is no Undo.
2. The change in the operation's answer, gathered in the operation's own transaction from the rows that it locked. It
   includes what the operation took into Browse. `LibraryHistoryService.recordingChange` writes its entry (**The Library
   history**): without one, `withUndo` throws.
3. The way back, beside the operation in its service, as one transaction, called by `UndoService.takeBack`. It answers the
   assets that are back and whether anything else was undone. `UndoService.undo` opens the transaction, to write the Undo's
   own entry in it, so a time limit or a deadlock retry of the way back has no effect: put it around that transaction, as
   for `Curate`.
4. `withUndo` in each of its routes, around the JSON it answers or the success detail. On the page, the message of the
   operation gets the action that `undoAction` makes from that `undo` (`js/assets/undo.js`).
5. A row in the table of operations of `UndoServiceTests`, with what may become of an asset since.

## The Library history

`LibraryHistoryService` writes one entry for each action by which a person changes a Library, and one for each Import. The
changes of External folders are in a history of their own (`docs/external-recovery.md`), which the pages merge in as they
read (**History pages**, `docs/ui/pages.md`).

- **Record in the service method that the request calls**, by `recording(describe)(change)`. It writes the entry in the
  transaction of the change, so that neither is there without the other. `describe` answers none where nothing changed.
  Where a pipeline completes the change, as for a version, record in the completion: the request's thread has no
  transaction of it.
- **A `recording` inside another writes nothing**: one action is one entry, however many steps it has. So the outermost
  must tell what its steps did, as a folder's delete counts the assets that it trashed.
- **Never record the server's own work.** An Import's thread carries the importer's account, so a bound account does not
  mean that a person acted: keep `recording` out of what scans, Imports and the daily job call. Of these only an Import
  has an entry, which `recordImport` writes as it closes, with the person it is given or none.
- **Put `recording` inside `withTransactionWithin` or `withTransactionRetryingDeadlocks`**, never around them: in an open
  transaction they lose the limit and the retry.
- **Take no account lock once the entry is written.** As a row of the Library it share-locks the `repository` row, which
  a rename or a delete of the Library waits for while it holds the Admins (**Lock order**, `docs/concurrency.md`).
- **Copy names into the entry, not IDs**, as it outlives what it names. Read former ones inside `change`, before the
  change, and hand them to `describe` (`recordingWith`, where the caller has no use for them).
- **Never rename a stored code** (the `dbValue` of `HistoryAction` and `HistoryProperty`): entries cannot be updated, and
  one with an unknown code cannot be read. The words are made from the codes as a page is rendered, so those can change.

**A new action** takes:

1. A case of `HistoryAction`, in one `HistoryKind`. A new `HistoryProperty` that holds a name says so (`holdsNames`), or
   the name field of the pages does not find it.
2. Its sentence in `HistoryWords`, also for an entry with no names, and in
   [user-facing-messages.md](ui/user-facing-messages.md).
3. A row in the table of actions of `LibraryHistoryTests`, and a call that changes nothing in its test of those.

## Spent folders

A folder's delete, and the Undo of a change that added the folder, only mark it recycled, so that restoring one of its
assets, or the Undo of the delete, brings it back. A spent folder (the code's word: no page shows one) is a recycled
folder that nothing needs any more (`FolderDao.getSpent`). `FolderService.deleteSpent` deletes them for good, at startup
and once a day.

- Keep it a sweep, not the last step of a purge. That would take a second transaction for each purged asset, and miss a
  folder that was empty when it was deleted, or that a Watch folder let go of later.
- A closed Import keeps the folder's path (`import.dest_path`), not the folder. An Import in progress does hold it:
  with no destination its remaining files would go to Triage instead of failing.
