# Batch ops: the Selection's operations and their dialogs

How an operation on the Selection starts, which dialog confirms it or asks for its target, what keeps that dialog true
to the page, and what follows once it is done. `js/` paths are under `altitude/static/`, templates under
`altitude/views/`. The server's half (the routes, the counts, what a submit may hold) is **An operation on a whole
search** (`docs/library-operations.md`), and what every dialog shares is in [dialogs.md](dialogs.md).

## Do

- **Ask for a dialog on the Selection through `js/assets/batch-op.js` alone**, never with a plain `htmx.ajax` or an
  `hx-get`. Its requests go through `openWhileOnShow`, so that no dialog confirms an op on other assets than the page
  shows as selected (**What keeps a dialog true to the page**).
- **Start an op on the Selection with `startBatchOp`**, from a button, a menu item or a drop alike. In the all state and
  for listed matches (**Selection**, `docs/ui/wiring.md`) it asks for the op's dialog. A drop passes its asset as
  `droppedId`, and one that is not in the Selection goes alone. Only Curate Selected, Stack, Unstack and a sort with
  nothing selected go around it.
- **Never act on everything the results hold, or on listed matches, without a dialog that says how many assets the op
  takes and names its target.** A purge, a restore, a date shift, a change of fields and an Export ask on picked assets
  too.
- **Let no press but one on the action confirm.** A dialog that only confirms names no autofocus selector (**Where the
  focus opens**, `docs/ui/dialogs.md`). In the Move to folder dialog Enter in a text field does nothing, Enter on a
  folder that is not the choice only chooses it, and a held key does neither.
- **Declare `hx-sync="drop"` and `hx-disable="findAll button"` on the form** of a dialog that confirms an op, or htmx
  queues a second submit and runs the op again after a refusal. Cancel is disabled too: an op has no time limit and
  cannot be stopped, and a Cancel that only closed the dialog would look like a way to stop it. The × and Escape still
  close it, and the op goes on.
- **Build a request over the results from `searchParams.shownParams()`**, and take the album or the Location of a
  removal from `shownAlbumId()` or `shownLocationId()`, for picked assets as well. The rest of the store may describe a
  later search, and the Exclusions would go with a search they were not made over.
- **Send picked assets without the search**, and with its view for a move alone. Name the target `targetId` in every
  dialog's form (**Picked assets or a whole search** and **From the dialog to the operation**,
  `docs/library-operations.md`).
- **Never write over a value the server put in a dialog's hidden field**, and hand those of a purge back unread.
  `dialogSubject` fills an empty `assetIds` alone: with the Selection in place of the IDs that the server wrote, a purge
  could take an asset that its number left out.
- **After an op, go by what its success detail says it was of** (`assetIds`, `search`, or both for listed matches),
  never by what is selected or on show by then. The answer can come after the dialog was closed, other results landed
  and something else was selected.
- **Take cells off the grid only where that detail has no `search`.** After an op on a whole search or listed matches
  run the search again: the grid holds only some of what the op took.
- **Put no named field in the main page's footer** (`#batchOpRequests`), the source of every confirmation's request:
  htmx would send the field along.
- **End every ID inside `includes/batch_ops` in its `copy` parameter.** The page holds the bar twice, in the toolbar and
  in the footer.

## Batch ops

The bar (`includes/batch_ops`) shows while anything is selected, each button by the Permission its op needs in the
page's view (**Controls follow Permissions**, `docs/ui/pages.md`). What a press or a drop leads to depends on the
Selection's form:

| Op | Picked assets | After Select all |
|---|---|---|
| Move, by a drop on a folder | Runs at once | **Batch op confirmation**, which names the folder |
| Move, by the Actions menu | **Move to folder dialog** | The same dialog over the search, which is then the confirmation too |
| Add to album, Add to location, by a drop | Runs at once | The add's dialog, with the target chosen (**The add dialogs**) |
| The same, by the Actions menu | The add's dialog | The add's dialog |
| Move to Trash, by its button or a drop, and the two removals | Runs at once | **Batch op confirmation** |
| Purge, Restore, in the Trash | **Batch op confirmation** | **Batch op confirmation** |
| Edit fields, by the Actions menu; Shift created date, Export, by the Tools menu | The op's dialog | The same dialog over the search |
| A value of a Custom field, by a drop either way round (**Fields tab**, `docs/ui/explorer.md`) | Runs at once | The **Edit fields dialog**, with the field and the value filled in |
| A drop on a field whose values are typed | The Edit fields dialog with that field alone | The same dialog over the search |
| Sort (Triage's own button, not in the bar) | Runs at once | **Batch op confirmation**, with nothing selected too (**Sort dialog**) |
| Curate Selected, in Triage, for two assets or more | Opens Curation (**Curation modal**, `docs/ui/curation.md`) | Not offered: it takes IDs |
| Stack, for two assets or more, and Unstack, with a Stack picked | Runs at once. The asset picked first is the primary, unless a Stack's primary is among them | Not offered: they take IDs |

- **Listed matches follow the column After Select all**, though their requests send IDs. Curate Selected alone takes
  them as it takes other picked assets.
- A move and a recycle leave External assets. Where the page can tell that the Selection holds no others, `startBatchOp`
  says so and asks for nothing. For listed matches it cannot tell. Anywhere else the dialog says how many stay, or the
  answer does.
- **An op on a Stack's cell takes every asset of the Stack**, and the server adds them (**Stacks**,
  `docs/library-operations.md`): the page sends the primary's ID alone, and the bar and the dialogs say how many more
  they are.
- After a Stack nothing it took stays picked, not even the primary: the next one would take it in.
- "Move to album" and "Move to location" are the menu items' names alone. They move nothing, so their dialogs and
  messages say "add".
- No move is offered in the Trash, where a restore is the way out.

**The page's side of a new Batch op**, beside the server's steps (**A new Batch op**, `docs/library-operations.md`):

1. Its API value in `Const.batchOps` (`js/constants.js`), its place in `LEAVES_EXTERNAL` of `batch-op.js` if it leaves
   External assets, and in `BESIDE_PICKED` there what its dialog needs beside the IDs of listed matches. `make check`
   compares the values with `BatchOp`, but not those places.
2. Its message in `batchOpReports` (`js/assets/asset-actions.js`), in the same words for picked assets and for a whole
   search.
3. A button under its Permission. For an op of the Trash, that Permission goes in `RequestContext.selectsAllIn` too: an
   account that holds no other op there would get no Select all.

## Batch op confirmation

`htmx/batch_confirm_dialog` confirms every op but those that are confirmed by the dialog where their target, amount or
format is chosen: the adds, a move whose folder is still to be chosen, a date shift, a change of fields and an Export.
One route, `BatchController.confirmDialog`, answers whichever of these dialogs an op takes, but for an Export's, which
has a route of its own that a Guest may ask too. The page sends either request from the footer
(`js/assets/batch-op-dialog.js`), since a button can leave with its results and a drop has none.

### What keeps a dialog true to the page

`openWhileOnShow` snapshots the results on show, the Selection's form and the picked IDs or Exclusions. A results
fragment that lands invalidates the snapshot even if it renders the same search. Another page of the grid does not.
Listed matches are a form of their own, so the dialog of picked assets, which states no number, never opens on them.

- **Before opening**, an answer that comes too late opens nothing. The dialog is asked for again with the latest IDs or
  Exclusions where the same search and the same form of the Selection still apply, and is dropped otherwise.
- **As it is asked for, and again as it opens**, a dialog drops a list of matches that is still on its way (**Select
  all**, `docs/ui/wiring.md`), which would otherwise replace the Selection that the dialog acts on.
- **While open**, a dialog whose snapshot changes closes with a warning. A submit already sent runs to completion.

### What the dialog says and sends

- The number is exact, and without the Exclusions and the External assets that stay. A move and a recycle count those
  beside it as what they ignore (`BatchOp.ignored`); no other op names its Exclusions.
- The root folder is "the root folder" to the user: show the name it is stored under nowhere.
- Every dialog of an op over a search or listed matches writes its question and hidden fields by
  `includes/batch_assets`. An Export's carries one `scope` in their place.
- A refused submit is reported once. The dialog stays open to be submitted again, and the Selection as it was.

**With nothing to take** a dialog is one sentence, with no field and no action. It declares
`data-app-dialog-search-again`, and its close runs the search of the results on show again: they still hold what the op
was asked for, so every further op would find nothing too. No search runs where:

- The Exclusions are all the results hold. The page decides this, since the server does not know the total on show.
- The results hold still what was found: External assets alone, undated assets alone for a date shift, or for an Export
  assets that cannot be read. The server then leaves the attribute out, as it does for the Export of a folder.
- Other results have landed meanwhile, or are on their way.

### What the success detail carries

`dialogSubject` (`js/fragments/dialog-subject.js`) declares what the op was of, the picked `assetIds`, the `search`, or
both for listed matches, in the dialog of every op but an Export. The comments of `Const.events` list the rest of what
`batchOpDone` and `assetsMovedToFolder` carry. The adds' events carry `albumId` or `locationId`, `name` and `added`, and
for an album `created`.

- The server's answer is merged over what the dialog declares. It has numbers, never the IDs of assets, and `undo`, the
  ID of the Undo, for an op that has one and changed anything.
- The `assetIds` of a purge or a restore are the Selection as the dialog opened, with those that had left the Trash, so
  that the page unpicks these too.

## Edit fields dialog

`htmx/edit_fields_dialog` (`js/fragments/edit-fields.js`) has a row for each Custom field. What the server reads for it
is **A change of fields** (`docs/library-operations.md`).

- **What is typed goes apart from what is picked** (`typed`, `values`): a holder of Manage metadata makes a Preset by
  typing it, and a picked value that is no Preset any longer is refused.
- **Enter in a text field does not submit.** In a field of several values without Presets it finishes a value.
- Where a drop has filled in the value, the focus starts on the dialog itself, so that a stray key press cannot apply it.
- **The values of a keyword field without Presets are loaded once Add is chosen.** Finding them reads those of every
  asset, so the dialog does not wait for them.

## Move to folder dialog

`htmx/move_to_folder_dialog` (`js/fragments/move-to-folder.js`) is where a move's folder is chosen, in a form for picked
assets and one that states a number, for a search or listed matches. The comments of the two, of
`js/fragments/folders-on-show.js` and of `js/common/folder-filter.js` specify its keys, its filter box and what stays on
show. Read them before you simplify any of it.

- **One choice, two lists.** A name of the tree, a Recent destination and the new folder's row are radios of one group,
  each submitting a folder's ID. Whatever follows from the choice goes by that ID in the dialog's own tree, never in the
  explorer's, which is not rendered while another explorer tab is open.
- **htmx enables every button as a submit ends**, so a dialog whose action follows its state sets it again, in a
  microtask after `htmx:finally:request`.
- **No ID in the dialog may be one of the explorer's** (`#folder-<id>`), which finds its rows by them.
- **The tree has a row for every folder**, thousands in a large Library, so a letter typed or a Tab must not cost work
  for each. The focus plugin is patched for so many radios (`js/lib/README.md`).
- **Give the input of the new folder's row its `name` only while the row is the choice.** The field is what asks for a new
  folder (**A new folder**, `docs/library-operations.md`), so sent beside another folder it would make one there.

## The add dialogs

Add to album (`htmx/add_to_album_dialog`) and Add to location (`htmx/add_to_location_dialog`) have a form for picked
assets and, with the `over` parameter, one for a whole search or listed matches, which is the add's confirmation. An add
over a search ends the all state it was made in, and leaves what was selected since. The server's half is **The adds**
(`docs/library-operations.md`).

## Sort dialog

The **Batch op confirmation** of a sort, asked for by Triage's sort button (**Triage's row**, `docs/ui/results.md`;
`js/listeners/triage.js`). With nothing selected it does not go through `startBatchOp`, because a sort alone then takes
everything the results hold. The dialog is held to that: it closes once an asset is picked or everything is selected.
The server's rules are **Sorting a whole search** (`docs/organizing.md`).

## Date shift dialog

`htmx/shift_date_dialog` opens on the earliest Date Taken of the Selection, to the minute, and the amount the user
changes it by is the shift applied to every asset. **The submit sends both dates**, the one the dialog opened on
(`shiftFrom`) and the one it was left at (`shiftTo`), so the shift applied is the one shown, even if the earliest date has
changed since. Assets with no date are left as they are.

## Export dialog

`htmx/export_dialog` (`js/fragments/export.js`) is where the layout and the format are chosen, for the Selection or for a
folder. What an Export takes is **An export only reads** (`docs/library-operations.md`).

- **A folder's ⋯ menu opens the same dialog** (`js/common/folder-tree.js`), with `fromFolder` and not through
  `openWhileOnShow`: a folder's Export does not depend on the results, so the dialog stays open when they change.
- **Download submits the form to a check first**, since the page cannot read why a download is refused.
- **An archive's form is then posted into a hidden frame**, so that a late refusal does not replace the page. So the app
  must be allowed to frame itself: a header that forbids it stops the download in Safari.
- **Separate files are requested one after another**, each by its own URL, which the dialog lists, since after Select all
  the page knows no IDs. Only the dialog holds them to `Const.Export.MAX_SEPARATE_FILES`.
- **Nothing follows an Export**: no success event, no message, and the Selection stays as it was.

## What follows

`js/listeners/assets.js` ends every op that a dialog confirmed but the adds: one listener for `batchOpDone`, which the
shared dialog, the date shift and the change of fields announce, and one for a move by its own dialog. They report the
server's numbers, which can differ from the one stated, in the words of the same action on picked assets, then pass
`afterChange` (`js/assets/after-change.js`) the op's subject, by which it updates the cells, the Selection, the search
and the counts. Listed matches are followed up as a whole search is, but unpicked by their IDs.

- After a date shift of other picked assets all of them count as `stayed`, since a shifted asset may now be elsewhere in
  the results, or not in them. After a change of fields the assets stay in the results, so no search runs
  (`only: FIELDS`).
- **The External assets that a move of other picked assets by the dialog left are told by their cells**
  (`isExternalAsset`, `js/search-results/cells.js`), since the answer has only their number.
- **Follow up every new way to move by `assetsMoved` or the listener's `followUp`.** They keep the folder as a Recent
  destination, once the move is done and where it took any asset.
- **A folder the move made** has no ID before the answer, so the `folderPath` that the dialog declares ends at its
  parent. The listener puts the ID at its end before anything reads it. It announces the folder by `folderAdded` last:
  the count refresh of the move stands down for that reload of the tree, which is then rendered once.
- **The message has an Undo button** wherever the answer has `undo`, even on a warning. The Undo (`js/assets/undo.js`)
  calls `afterChange` with `came`, as its answer names no asset, and the view stays the same, even in a folder that the
  Undo removed. Where it deleted the album on show, the search goes on without it (`js/search-results/not-found.js`).
  The server's half is **Undo** (`docs/library-operations.md`).
