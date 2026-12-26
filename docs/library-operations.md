# Library operations: stats, the Trash and whole searches

The Library stats and the operations that change them: what moving, recycling, restoring, sorting and purging assets
must keep to, how any of them runs on everything a search matches, as a Batch op after Select all does, how a change is
undone, and how deleted folders go for good. Read it before you change or add an operation on assets, a stat, a step of
the purge, an Undo, or a dialog or route of a Batch op.

The operations are in [LibraryService.scala](../altitude/src/altitude/core/service/LibraryService.scala), but for the
sort ([TriageService.scala](../altitude/src/altitude/core/service/TriageService.scala)), the purge
([PurgeService.scala](../altitude/src/altitude/core/service/PurgeService.scala)) and those on External assets
([ExternalAssetService.scala](../altitude/src/altitude/core/service/ExternalAssetService.scala)). The steps they share
as assets leave the live ones or come back are in
[LiveAssets.scala](../altitude/src/altitude/core/service/LiveAssets.scala). A search, its counts and an operation on all
that it matches are in [LibrarySearchService.scala](../altitude/src/altitude/core/service/LibrarySearchService.scala).
The routes of the Batch ops are in
[BatchController.scala](../altitude/src/altitude/core/routes/web/partial/BatchController.scala), but for the export's
([ExportController.scala](../altitude/src/altitude/core/routes/web/ExportController.scala)), and the reader of their
forms is [BatchOpForm.scala](../altitude/src/altitude/core/routes/BatchOpForm.scala). What the page does is in
`docs/ui/batch-ops.md`.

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
  transaction holds the tree's turn and, on SQLite, the one write connection. `LibraryServiceRestoreTests` fails once a
  restore's statements grow with its assets, and `LiveAssetsTests` once those that a way out or back runs in its
  transaction do, where a file brings back one asset a call.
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
  refers to a folder (**Spent folders**). `FolderServiceTests` fails on a reference it does not know.

## Library stats and purging

Six counters per Library, in `stats`, hold the number and the bytes of the assets that are sorted, in Triage and in the
Trash. An asset counts from the completion of its import until it is marked for purging, in one bucket: the Trash if it
is recycled, else Triage if it is triaged, else sorted. An asset recycled from Triage keeps its triaged flag, so it
counts in the Trash, and in Triage again once it is out.

- The buckets are spelled twice, in `StatsService.dimensionsOf` and in `StatDao.reconcile`, which repairs the stats at
  startup. Change both, and `StatDao.breakdown` where it changes which assets count. A repair is logged at WARN, and
  means that some operation did not count what it did.
- The bytes are those of the originals, an External asset's included, which the store does not hold. Previews and edited
  images count nowhere. So the stats do not say how much of the disk the app fills.
- A change below zero, or of a counter with no row, is a `ConstraintException` that fails the whole operation. A new
  counter needs its row in `RepositoryService.addRepository`.
- What the counters do not tell apart (media type, year taken, External assets) is counted from the assets at each call
  (`StatsService.getBreakdown`), over sorted assets and Triage. It reads every one, so a page asks for it apart from its
  own render.

**What an operation leaves.** An ID that an operation cannot take is left out, not refused, but for a restore and a change of
values in a Custom field, which answer an ID of no asset of the Library with a 404. What the user has to hear of is named
in the answer: the External assets that a move or a recycle leaves (**What a user does with its assets**,
`docs/external-folders.md`), and the duplicates that a restore or a move does. What each operation does to a Sequence is in
**Assignment** (`docs/sequences.md`).

A recycle takes the assets out of their albums and Locations but keeps the memberships aside (`recoverable_membership`),
and once it has committed moves the covers off their Faces, each move kept (`recoverable_cover`, **Covers and people with
no Face**, `docs/faces.md`). Every way out of the Trash puts the memberships back in those still there, and the covers
where nobody changed them: a restore, a move out of the Trash, and the Undo of a recycle, Curation's too (**Undo**). A
duplicate held back in the Trash keeps both until it leaves. A purge's delete of the asset takes them, as an album's or
a Location's delete takes its own.

**Sorting out of Triage.** The sort alone takes an asset out of Triage: one that is moved to a folder stays triaged.
Only the sort's Undo puts it back (**The Undo of a sort**). A sorted asset carries no Sequence and is always in a folder,
the root folder if it was in none. An asset recycled from Triage stays triaged in the Trash, and is sorted only once it
is out. The folders and Locations that then hold a sorted asset enter Browse with it (**Entering Browse**,
`docs/organizing.md`).

**The purge queue.** An asset marked for purging (`is_purged`) is **purge-pending**: in no library operation, no stat
and no results, and not found by its ID, while its row, files and Faces are still there. That can take days (below), so
a new read of the Trash leaves it out by that flag, and a route that serves what is stored of an asset without reading
the asset asks `AssetService.requireNotMarkedForPurging`. The queue (`PurgePipelineService`) then goes in this order:

1. The covers move off the asset's Faces, those that a failure left there after its recycle. Were the row to go first,
   the key would empty the cover, and nothing would pick another.
2. The files of the Faces go, then those of the asset, its edited images too.
3. The row goes, with the Faces, the Edit and the unnamed people left with no Face.

An asset stops at the first step that fails and stays purge-pending, with its row and its Faces' rows: nothing else
tells which files are left. The others go on. A discarded import is purge-pending too, with its import unfinished, where
its files could not all be deleted or an upload of one failed, which may still arrive. The daily job and each start
queue again what is purge-pending and not in the queue, with whatever a stop cut off (`requeuePurgePending`), and the
steps already done change nothing the second time. Those of a Library whose Object store cannot be reached are queued as
soon as it can (**Object stores**, `docs/runtime.md`), but for one that is just leaving the queue as that happens, which
waits for the daily job. Files that cannot be deleted are one line at WARN for each asset and each try, and any other
failure is an ERROR.

**The hold.** `PurgePipelineService.holding` runs a piece of work while the queue takes nothing new. An asset purged
meanwhile is purge-pending at once, and its files and row stay until the work ends, when it is queued. The files of a
Face that a correction, a merge or a refresh deletes meanwhile wait too. So the original and the images of every asset
that a database snapshot taken within the hold shows as complete and not purge-pending, and those of its Faces, are
there until then. This rests on three rules:

- `enqueue` is the one way into the queue, and is called only once the marking has committed.
- The purge queue alone deletes the original of an asset whose import has completed.
- What else deletes a file of such an asset does so once the change has committed, and through
  `PurgePipelineService.onceReleased`, as `PersonService.purgeLostFaceFiles` does for the image of a Face that is gone.

A version of an asset's images that is replaced during a hold is not deleted at all, but left for the asset's purge
(`AssetService.deleteImages`). A file of an External folder that is put back as it was makes its former Preview current
again, and a delete that waited would then take it.

A Library on an Object store is not held up, as no Backup has its files.

What waits is kept in memory, an asset by its ID alone. The end of the hold reads those assets again, a chunk at a time
as the queue takes them, and passes over one whose row is gone. If a read fails, the rest wait for the daily job or the
next start. After a stop during the hold, the next start queues the assets, but the images of Faces that waited stay in
the store with no row to them.

All Libraries share the queue and take turns by the whole purge, so a large one holds up the next
([READINESS.md](READINESS.md)). A Library's assets in it show as one Background task, which counts those that have left
the queue, purged or not (**A purge**, `docs/progress.md`).

An External asset is never found in the Trash: its removal recycles it and marks it for purging in one statement, as
the schema refuses one that is in the Trash unmarked, and it is a Recoverable asset from then on. It is not purged
while it is one: `requeuePurgePending` leaves it out, the first step drops it before any cover moves or file goes, and
the last locks no row of one (`lockPurged`). The end of its Recovery window, or Purge now, clears the flag and queues it
once that has committed, and the queue then purges it as any asset (**The end of the window**,
`docs/external-recovery.md`).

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

**With a Feature off** (**Features**, `docs/runtime.md`) this still holds. Triage turned off sorts every Stack whole, with
what it has in the Trash. With Folders off an asset still has a folder, so assets of different folders are refused, in
words that ask for no move.

A Stack's order is the primary, then by Date Taken with undated assets last, then by ID. Never choose a primary by Image
quality, whose scores do not compare (**Do**, `docs/sequences.md`).

**Who waits for whom.** `StackService`, Curation, a move, a sort, a restore and the writers of External folders take the
tree's turn. A recycle of assets given by ID takes none. So while it waits for a primary's row, another asset can be
stacked under that primary, which its lock then does not find. `AssetService.withAllHidden` looks again once it holds
the rows, and takes all locks anew where one was missed. Whoever hides an asset under a primary locks the primary's row
first, a restore too (`lockWithPrimaries`), so nothing is missed after that.

## An operation on a whole search

After Select all a Batch op names a search and its Exclusions, not assets. `LibrarySearchService.onMatching` takes the
tree's turn, resolves the search, reads the ID of every match and hands the IDs to the operation, all in one transaction
that rolls back whole. What follows from it:

- **It takes the assets that match as it runs**, in a page of the results or not and past the cap of their total. One
  imported since the dialog counted is taken too, so the number a dialog states is a promise for a purge alone.
- **The matches are the results, and the operation adds what they hide**, as it does for picked assets. The dialog's
  count has both (`LibrarySearchService.countTaken`), a removal's only those that are in its album or Location. An
  excluded primary keeps the assets it hides out as well.
- **The Exclusions are part of the query** (`SearchQuery.exceptIds`). `WholeSearch.query` puts them in, and both the
  dialog's count and the operation use that query. Never take them off a count or a set of IDs afterwards.
- **A Describe search is refused**: its ranking ends where a threshold and a limit say, so only assets picked among its
  results are acted on. A count knows nothing of a description, so a route that counts calls
  `WholeSearch.refuseDescription` first.
- **The services do not check the view**, but for the sort. A move of a search of the Trash would go through and restore
  the assets. `BatchOp.actsIn` says which views an op acts in, and the reader of the form refuses any other, in the
  dialog and in the submit.
- **An operation that takes live and recycled assets alike is held to the state its search is of**, as `moveMatching`
  hands on `SearchQuery.isRecycled`. A recycle by ID takes no turn, so one under way can leave its assets among the
  matches, and the move would bring them back out of the Trash.
- A caller with a transaction of its own calls `onMatching` before it locks a row (**Lock order**,
  `docs/concurrency.md`).

### From the dialog to the operation

| Step | What it carries | What it rests on |
|---|---|---|
| The page asks for the dialog (`BatchController.confirmDialog`) | The op, the search's parameters, the Exclusions (`exceptIds`), and the `targetId` of a move or an add that was dropped on a row | `BatchOpForm.wholeSearch`, which reads the submit too |
| The dialog | How many assets the op would take now. As hidden fields, the filters as they were sent, the Exclusions, the target and a purge's bound | `count`; for a move and a recycle `countManaged`, with the External assets apart; for a purge `countPurge` |
| The submit | Those fields | The op's twin, which resolves the search again |
| The answer | `taken`, `duplicates` and `external` (`Api.Field.Batch`), for every op but the adds and the export; for a move, a recycle, a sort, a date shift, a change of fields, an add and a removal that changed anything, `undo` (**Undo**) | What was done, which can differ from the dialog's number |

- A submit answers numbers, never lists of IDs: its success detail is a response header, which cannot hold thousands.
- The target of a move or an add is `targetId`, since `folderId`, `albumId` and `locationId` are filters of the search.
  With none in the dialog's request it is still to be picked there; an empty one is refused. A removal's target is the
  one album or Location its search is narrowed to, and a search of none or of several is a 400.
- The dialog and the submit both read the target, scoped, even if the search matches nothing: unknown or another
  Library's it is a 404, and a folder in the Trash or of an External folder, or a Category in a Location's place, is a
  409. The submit of an add shows these as errors of its form.

**A new Batch op** takes:

1. A case in `BatchOp`: its API value, which `Const.batchOps` in `static/js/constants.js` repeats; its submit route; and
   in `anyOf` the Permissions its route for picked assets takes, which `RouteTableTests` compares with the gate of the
   submit.
2. Its views in `BatchOp.actsIn`, and a place in `leavesExternal` if it leaves External assets where they are.
3. A twin over `onMatching`, and a submit that reads its form with `BatchOpForm.wholeSearch(form, op)`.
4. Its words in `htmx/batch_confirm_dialog`. `BatchOp.Confirmed`, the type of the ops that dialog takes, leaves out the
   two adds, the date shift, the change of fields and the export, which have dialogs of their own.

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
  every remaining file as lost. One original that the Object store fails to send while the Library stays Reachable is
  listed like any other that cannot be read (**Object stores**, `docs/runtime.md`).
- **A folder's Export is a search** of that folder and every one below it, in the page's view. `fromFolder` changes only
  the archive's name and what the dialog opens on.
- How an edited photo is rendered is **An export's render** (`docs/image-edits.md`), and what becomes of an External
  asset is **The original of an asset** (`docs/external-folders.md`).

### A purge is held to its count

An asset that lands in the Trash while the dialog is open has to stay there. So the dialog hands on what `countPurge`
read from one snapshot (`PurgeBound`): a digest of the IDs counted, and when the latest recycle in the Trash had run.
`purgeMatching` holds the rows it locked to both:

- An asset recycled later than that time is left in the Trash, and stops nothing.
- Where the rest are not the very assets counted, the purge is refused whole (`PURGE_CHANGED`), and the search has to be
  run and confirmed again.

The time alone would not do: an asset that was in the Trash all along can come to match, as its folder is moved or its
Person merged, a recycle can commit after the count with an earlier stamp, and the Undo of a move puts an asset back
with the stamp it had. Emptying the whole Trash has no bound, and neither has a purge of picked assets, which are named.

### Picked assets or a whole search

The submits of a move, a purge, a restore, a date shift, a change of fields, an export and the two adds take either, and
so does the dialog of a purge, a restore, a date shift, a change of fields and an export. The field `assetIds` decides by being there, whatever it
holds: an empty or malformed list is refused as a list, never read as a search. Beside it any field of a search is a
400, but for those the op's form of picked assets has for a reason of its own (`fieldsBesidePickedAssets`).

- **A form of picked assets always sends `assetIds`, even empty.** A move's has a `view` as well, so without the field
  it would be a move of that whole view.
- **The page confirms a purge and a restore of picked assets too.** Their dialog counts those in the Trash now
  (`AssetService.getIdsInTrash`) and hands on these IDs alone: one that was left out can be back in the Trash by the
  submit, and would be purged beyond the number confirmed. The asset API's purge and restore ask nothing and are for API
  clients. Never call them from the page.

**A move's own dialog.** A move whose folder is not named yet is confirmed where the folder is chosen,
`htmx/move_to_folder_dialog`, over a search as for picked assets. Which Triaged folders it lists is **Who lists them**
(`docs/organizing.md`). Its submit, `BatchController.move`, holds picked assets to those out of the Trash, where the
dialog is not offered, so one recycled since it was picked stays there. A drop of picked assets on a folder has no
dialog: it is the asset API's move, which takes them out of the Trash too.

**A new folder.** A move's form that has the field `name`, whatever it holds, asks for a new folder, and its `targetId`
is then the folder to make it in. An empty name is refused as a name, never read as a move into the parent.

- The folder is added as Add folder adds one (**Triaged folders and Locations**, `docs/organizing.md`), in the
  transaction of the move: both or neither. It is added even where nothing is left to move, but not for External assets
  alone.
- A refused name or parent answers the form again, over a search with a new count. Any other refusal is plain text.
- `FolderForm` is the one place of the rules for a folder's name in a form, and a new form reads the name through it.
- The success detail names the folder as `newFolder`, with its `adoptedNames` (**The success detail**,
  `docs/organizing.md`).

**The adds.** Add to album and Add to location have one submit each for both forms, on the album's and the Location's
own routes (`WholeSearchAdds`). An error of a field answers the form again, with a new count, so that it states what the
next submit adds. A malformed search, or one with no `targetId` at all, is a plain-text 400: an empty `targetId` asks
Add to album for a new album, and a missing one must never be read so.

**A change of fields.** The dialog (`htmx/edit_fields_dialog`) says what the assets have now in each field, from a tally in
SQL (`CustomFieldValueService.tally`): loading the values of a whole search would take too much memory. With a `fieldId` in
the request it shows that field alone, and with a `value` that one is filled in.

- The form sends its rows as one JSON text, `changes`, which `FieldChangeForm` reads. What was typed is apart from what was
  picked, as it alone may become a Preset.
- It is applied whole or not at all, in one transaction. A value that a field refuses answers the form again, with the
  reason at the row of each refused one.

## Undo

[UndoService.scala](../altitude/src/altitude/core/service/UndoService.scala) takes back a change that an account has just
made to a Library. Curation has an Undo of its own, sealed by `UndoSigner` and good for a day, even after a restart
(**The Undo of an outcome**, `docs/sequences.md`). An Undo goes through these steps:

1. The operation answers the change, a case of `LibraryChange`: what it did, as its Undo needs it. A move and a recycle have
   more to answer, so theirs is the `change` of the result.
2. Once the operation has committed, its route has `UndoService.remember` keep the change, and adds the ID that this gives
   to its answer, as `undo` (`BaseController.withUndo`). A change of nothing has none.
3. The request for the Undo names that ID. Its route (`UndoController`) reads the change (`changeOf`) and checks the
   Permissions and the Feature that it names, as the operation's route does. Only then does it call `undo`, which answers
   the kind of change, whether anything was undone, and how many assets are `back` and `left`. That uses the ID up, even if
   there was nothing left to undo.

What holds for all of them:

- **The changes are in memory alone**, the last three of an account in a Library, for an hour (`Const.Undo`). A schedule
  drops an expired one within a minute, as nothing limits how many assets it holds. Altitude is one process, and a table
  would get a row for every asset of a large move, useless seconds later. A restart forgets them.
- **An Undo that fails can be tried again**, as it changed nothing. It is kept under the same ID, as old as it was, so newer
  changes can push it out. The page offers it on the message of the failure, also if the connection was lost, unless the
  answer is a 410: the server no longer has it.
- **Only what is still as the change left it goes back**, by the rows as the Undo has locked them. The rest stays and is
  counted as `left`, for whatever reason: changed again, purged, a duplicate of a live asset, or its folder gone for good.
  So changes can be undone in any order, and an asset that is gone is never a 404.
- **Anything put back counts as undone** (`isUndone`), also where it is no asset, such as the folder that a move added.
  `back` and `left` count assets alone. The page's words follow from the three (`js/assets/undo.js`), so another kind of
  change needs none of its own.
- **An Undo is an operation too.** It keeps to every rule of this guide, with `AssetRules`, `LiveAssets` and `StackRule`.
- **A refusal always has the same words**, whether the Undo is used, pushed out, expired, unknown, or of another account or
  Library. It takes nothing from the account that has the Undo.

| Change | Is still as it was left | Goes back by |
|---|---|---|
| `Recycle` | An asset in the Trash with the stamp of that recycle. A later recycle gave it another | `LibraryService.undoRecycle`, a restore of these assets. A reopen in Curation runs it too |
| `Move` | An asset live in the destination. One that was there before the move is not part of the change | `LibraryService.undoMove`, to the folder it was in, to none, or to the Trash |
| `Sort` | An asset live, sorted and in the folder where the sort left it, the root folder for one that was in none | `TriageService.undoSort`, to Triage, in the folder it was in or in none |
| `ShiftDate` | An asset live, marked as shifted, and with the date that the shift gave it. So of two shifts, the newer has to be undone first. An asset with no date is not part of the change | `LibraryService.undoShift`, to its former date and the source of that date |
| `AddToAlbum`, `AddToLocation` | An asset live in the album or the Location. One that was in it before the add is not part of the change | `undoAdd` of `AlbumService` and `LocationService`, which takes it out |
| `RemoveFromAlbum`, `RemoveFromLocation` | An asset live and not in the album or the Location. One added again since stays in it | `MembershipService.undoRemoval`, which adds it back |
| `DeleteAlbum`, `DeleteLocation` | An asset that is live, in the Trash or a Recoverable asset, whatever it was at the delete | `MembershipService.undoDelete`, which brings the album or the Location back with it |
| `DeleteCategory` | A Location at the top level. The change has no assets | `LocationService.undoCategoryDelete`, which brings the Category back with it |
| `EditFields` | An asset that is live and has in the field what the change left there, field by field | `CustomFieldValueService.undoChange`, which gives it the values that it had there |
| `MoveFolder` | A folder that is live and under the parent that the move gave it, renamed or not. The change has no assets | `FolderService.undoMove`, which puts it back under its former parent |
| `DeleteFolder` | A folder in the Trash, and an asset as for `Recycle`. A folder that was in the Trash before the delete is not part of the change | `LibraryService.undoFolderDelete`, which brings back the folders, then the assets as `undoRecycle` does |

**The Undo of a move** has rules of its own:

- An asset goes back to the Trash with the stamp it had there, not a new one. By that stamp the Undo of its recycle still
  finds it, and a purge confirmed meanwhile is refused (**A purge is held to its count**). Its folder stays in the Trash.
- A folder that was deleted since comes back for a live asset, as in a restore. Where the sweep has deleted it for good,
  the asset is left. So is one that was in no folder and has been sorted since.
- The folder that the move added, or brought back from the Trash, goes to the Trash if it is as the move left it and
  nothing uses it (`FolderService.undoAdd`). A move that only added its folder has an Undo for that.

**The Undo of a sort** also puts back what the sort took from the asset or from what holds it:

- Its Sequence, but only where it would not be alone in it (`SequenceService.stampsOf`), the rule of a reopen in Curation.
- The triaged flag of the folders and the Locations that the sort took into Browse, where it can (**Back to Triage**).

With Triage off, the Undo of a sort is refused, by its route and again once it has the tree's turn. If the switch is
turned off after that, what it put into Triage is sorted once it commits (`TriageService.endTriageIfOffAfterCommit`).

**The Undo of a change of values** keeps to the rules that the field has by now:

- An asset keeps its values in a field that is gone, that takes one value where the asset had several, or that uses Presets
  and has lost one that the asset had. A Preset that got another value goes back with that.
- An asset is `back` only if it has the former values in every field that the change gave it others in. If some were put
  back, the change still counts as undone.
- A Preset that the change added stays.
- The former values are in memory. A change is not undoable where the former texts are longer than
  `Const.Undo.MAX_FORMER_CHARACTERS` in all, as each can be a long note (`ValuesChanged.undoable`).

**The Undo of a folder's move** brings a former parent back from the Trash, with the folders above it. Where a live folder
there already has its current name, the folder that goes back is numbered, as in a restore. It stays where it is if the
former parent has been deleted for good, or is now below it.

**The Undo of a folder's delete** brings back the folders below it too, the empty ones among them, which no restore of an
asset would. A folder above them that is in the Trash by now comes back as well.

- A folder that is live again stays as it is, under the name and the parent that it has. One that the sweep has deleted for
  good is left out (**Spent folders**).
- A folder has no stamp, unlike an asset. So one that was restored and deleted again since comes back too, without the assets
  of the later delete.

**The Undo of an add or a removal**, of an album or a Location:

- One deleted since the removal comes back (`MembershipService.broughtBack`), but only if an asset goes back into it. It is
  as the removal found it: a Location has its pin, and its Category if that is still there. It has only the assets of this
  removal, not those that it held when it was deleted.
- It comes back with its creation date and its ID, so that the Undos of several changes to it all find the same one. Where
  its name has been taken, it is "Best (2)", numbered as a folder is (`NumberedNames`).
- The album that an add made is deleted if it still has the name that the add gave it and holds no asset. An asset that
  would come back to it from the Trash counts as held.

**The Undo of a delete**, of an album, a Location or a Category:

- It comes back as in the Undo of a removal: with its ID and its creation date, numbered where its name is taken, and a
  Location at the top level where its Category is gone. Unlike there, it comes back even if no asset does.
- An asset that is in the Trash by now, or a Recoverable asset, has its membership kept aside, as in a recycle, and joins
  the album or the Location when it comes back itself. It counts as `back` already.
- Where the Undo of another change has brought it back already, it only gets the assets that it lacks.
- Of a Category's Locations, one that was deleted or moved into another Category since stays as it is.
- It comes back triaged if it was, but never against **The invariant** (`docs/organizing.md`): a Location enters Browse
  for a sorted asset, in the Trash too, and a Category for a Location of Browse. With Triage off by then, neither is
  triaged.

**Back to Triage.** A sort, a move of assets or of a folder, and an add to a Location can take Triaged folders and Triaged
Locations into Browse (**Entering Browse**, `docs/organizing.md`). The change records which ones it took there, as
`enterBrowse` answers them, and its Undo makes those triaged again (`returnToTriage` of `FolderService` and
`LocationService`). One that was already in Browse before the change stays there, even if it is empty by the time of the
Undo. So does one that something else keeps there:

- A sorted asset in it. One in the Trash counts, and for a Location a Recoverable asset too, as either can come back to it.
  An asset marked for purging does not.
- For a folder, a folder of Browse below it, even one in the Trash; for a Category, a Location of Browse in it. So a folder
  or a Location that stays in Browse keeps what is above it in Browse too.
- A Watch folder or an Import in progress that sorts into it.

The assets go back in any case, as a folder or a Location of Browse can hold triaged assets. With Triage off, no folder or
Location is made triaged. An Undo calls `returnToTriage` under the tree's turn (**Why the turns and the accounts come
first**, `docs/concurrency.md`), and as its last step: until then, what the change put into a folder or a Location would
keep it in Browse.

**An operation that gets an Undo** takes:

1. A case of `LibraryChange`, which holds the IDs of its assets with what the Undo needs of each, and none of their rows, as
   a change can be of every asset of a Library. Its Permissions and its Feature are those of the operation's `BatchOp`,
   where it is one. `isNothing` says when there is no Undo.
2. The change in the operation's answer, gathered in the operation's own transaction from the rows that it locked. It
   includes what the operation took into Browse (**Back to Triage**).
3. The way back, beside the operation in its service, as one transaction: an Undo that fails is offered again, so it must
   leave nothing half done. `UndoService.undo` calls it, and it answers the assets that are back and whether anything else
   was undone.
4. `withUndo` in each of its routes, around the JSON it answers or the success detail. On the page, the message of the
   operation then gets the action that `undoAction` makes from that `undo` (`js/assets/undo.js`).
5. A row in the table above, one in **What each writer takes** (`docs/concurrency.md`), and one in the table of operations
   of `UndoServiceTests`, with what may become of an asset since.

## Spent folders

A folder's delete, and the Undo of a change that added the folder, only mark it recycled, so that restoring one of its
assets, or the Undo of the delete, brings it back. A spent folder (the code's word: no page shows one) is a recycled folder
that nothing needs any more: no asset is in it, a purge-pending one included, no Watch folder, Import in progress or
External folder refers to it, and every folder below it is spent too. `FolderService.deleteSpent` deletes them for good, at
startup and once a day.

- Keep it a sweep, not the last step of a purge. Each purged asset would need a second transaction, under the tree's
  turn, and a folder that was empty when it was deleted, or that a Watch folder let go of later, would still be missed.
- A closed Import does not hold its folder: it keeps the folder's path instead (**Import history and the status feed**,
  `docs/import.md`). An Import in progress does hold it, since with no destination its remaining files would go to
  Triage, where now they fail.
- The sweep also takes a folder that mirrors a directory of an External folder, once it is recycled as empty and stays
  so. The folders of a removed External folder go with it instead (`FolderService.deleteExternal`).
