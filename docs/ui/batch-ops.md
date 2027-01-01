# Batch ops: the Selection's operations and their dialogs

`js/` paths are under `altitude/static/`, templates under `altitude/views/`. The server's half is **An operation on a
whole search** (`docs/library-operations.md`).

## Do

- **Start an op on the Selection with `startBatchOp`** (`js/assets/batch-op.js`), from a button, a menu item or a drop
  alike. In the all state and for listed matches (**Selection**, `docs/ui/wiring.md`) it asks for the op's dialog. A drop
  passes its asset as `droppedId`, and one that is not in the Selection goes alone. Only Curate selected, Stack, Unstack
  and a sort with nothing selected go around it.
- **Ask for a dialog on the Selection through `batch-op.js` alone**, never with a plain `htmx.ajax` or `hx-get`, so that
  none confirms an op on other assets than the page shows as selected (**What keeps a dialog true to the page**).
- **Never act on everything the results hold, or on listed matches, without a dialog that says how many assets the op
  takes and names its target.** A purge, a restore, a date shift, a set date, a change of fields and an Export ask on
  picked assets too.
- **Let no stray key press confirm.** A dialog that only confirms names no autofocus selector. In the Move to folder
  dialog, Enter in a text field does nothing, Enter on a folder that is not the choice only chooses it, and a held key
  does neither. In the Edit fields dialog, Enter in a text field does not submit, and a value that a drop filled in
  leaves the focus on the dialog itself.
- **Give the form of a dialog that confirms an op `hx-sync="drop"` and `hx-disable="findAll button"`** (**Do**,
  `docs/ui/dialogs.md`). It disables Cancel on purpose: an op has no time limit and cannot be stopped. The × and Escape
  still close the dialog, and the op goes on.
- **Where a dialog's action is disabled by its state, set that again in a microtask after `htmx:finally:request`**: htmx
  enables every button as a submit ends.
- **Build a request over the results from `searchParams.shownParams()`** (**Do**, `docs/ui/search-panel.md`), and take
  the album or Location of a removal from `shownAlbumId()` or `shownLocationId()`, for picked assets as well.
- **Send picked assets without the search.** What a form may hold beside `assetIds`, and what names its target: **Picked
  assets or a whole search** and **From the dialog to the operation** (`docs/library-operations.md`).
- **Never write over a hidden field that the server filled.** `dialogSubject` fills only an empty `assetIds`. For a purge
  or a restore the server writes the IDs still in the Trash: the Selection in their place would take assets beyond the
  number confirmed.
- **After an op, go by what its success detail says it was of** (`assetIds`, `search`, or both for listed matches), never
  by what is selected or on show by then.
- **Take cells off the grid only where that detail has no `search`.** With one, run the search again for assets that left
  the results: the grid holds only some of what the op took.
- **Put no named field in `#batchOpRequests`** (the main page's footer, the source of every confirmation's request): htmx
  would send it.
- **End every ID inside `includes/batch_ops` in its `copy` parameter**: the page holds the bar twice.

## Batch ops

The bar (`includes/batch_ops`) shows while anything is selected, each button by its Permission and the view (**Controls
follow Permissions**, `docs/ui/pages.md`).

| Op | Picked assets | After Select all |
|---|---|---|
| Move by a drop on a folder, Move to Trash (button or drop), the two removals | Runs at once | **Batch op confirmation** |
| Purge, Restore (in the Trash) | **Batch op confirmation** | **Batch op confirmation** |
| Add to album, Set location, by a drop | Runs at once | The add's dialog, target chosen |
| Add to album, Set location, by the Actions menu | The add's dialog | The same dialog over the search |
| Move, by the Actions menu | **Move to folder dialog** | The same dialog over the search |
| Edit fields, Set date taken, Shift date taken, Export | The op's dialog | The same dialog over the search |
| Drop of a Custom field's value, either way round (**Fields tab**, `docs/ui/explorer.md`) | Runs at once | **Edit fields dialog**, field and value filled in |
| Drop on a field whose values are typed | **Edit fields dialog** with that field alone | The same dialog over the search |
| Sort (Triage's button, not in the bar) | Runs at once | **Batch op confirmation**, also with nothing selected |
| Curate selected (Triage's button or Browse's Actions menu, two or more) | Opens Curation (**Curation modal**, `docs/ui/curation.md`) | Not offered |
| Stack (two or more) | Runs at once | Disabled |
| Unstack (a Stack picked) | Runs at once | Not offered |

- **Listed matches follow the After Select all column**, though their requests send IDs. Only Curate selected treats them
  as picked assets.
- **Move and Move to Trash leave External assets.** Where the page can tell that the Selection holds no others,
  `startBatchOp` says so and asks for nothing (for listed matches it cannot tell). Elsewhere the dialog or the answer says
  how many stay.
- **An op on a Stack's cell takes the whole Stack.** The page sends the primary's ID alone, and the server adds the rest
  (**Stacks**, `docs/library-operations.md`). The bar and the dialogs say how many more there are.
- **Stack** makes a picked Stack's primary the primary, else the asset picked first, so send the IDs in the order picked.
  Afterwards nothing stays picked, not even the primary: the next Stack would take it in.
- "Move to album" is the menu item's name alone. It adds, so its dialog and messages say "add".

**The page's side of a new Batch op** (the server's: **A new Batch op**, `docs/library-operations.md`):

1. In `batch-op.js`, put it in `LEAVES_EXTERNAL` if it leaves External assets, and in `BESIDE_PICKED` what its dialog
   needs beside the IDs of listed matches. `make check` compares `Const.batchOps` with `BatchOp`, but not these two.
2. Give it a message in `batchOpReports` (`js/assets/asset-actions.js`), the same for picked assets and a whole search,
   with the Undo action it is passed.
3. `followUp` (`js/listeners/assets.js`) takes it that the assets of every op but a change of fields left the results.
   Give an op whose assets stay its own branch.
4. Add its button under its Permission. For an op of the Trash, also **Controls follow Permissions**
   (`docs/ui/pages.md`).

## Batch op confirmation

`htmx/batch_confirm_dialog` confirms every op but those confirmed where their target, amount or format is chosen: the
adds, a move with no folder yet, a date shift, a set date, a change of fields and an Export.

- `BatchController.confirmDialog` answers all of these dialogs over a search or listed matches, but an Export's. Over
  picked assets it answers the confirmation and the dialogs of a date shift, a set date and a change of fields. The Move
  to folder and add dialogs of picked assets have their own routes (`requestPickedAssetsDialog`). An Export's dialog has
  its own route, which a Guest may ask too.
- `postForBatchOpDialog` (`js/assets/batch-op-dialog.js`) sends the request for a dialog of `confirmDialog` or of an
  Export. Its source is the footer, because a button can leave with its results and a drop has none.

### What keeps a dialog true to the page

`openWhileOnShow` snapshots the results on show, the Selection's form (all, none, picked, listed) and its IDs or
Exclusions.

- A dialog is stale once any of these changes or a search is out. A results fragment that lands changes the results, even
  for the same search. Another page of the grid does not.
- An answer that comes too late opens nothing. The dialog is asked for again with the latest IDs or Exclusions where the
  search and the Selection's form are unchanged, and is dropped otherwise.
- An open dialog that goes stale closes with a warning. A submit already sent runs to completion.

### What the dialog says and sends

- The number is exact, without the Exclusions and the External assets that stay. Only the confirmation of a move or a
  recycle also says how many of those two it skips (`BatchOp.ignored`).
- The root folder is "the root folder" to the user: show the name it is stored under nowhere.
- A dialog of an op over a search or listed matches writes its question and hidden fields by `includes/batch_assets`. An
  Export's carries one `scope` instead.

**With nothing to take**, a dialog is one sentence, with no field or action. Declare `data-app-dialog-search-again` on
it, so that its close searches again: the results on show are out of date, and every further op would find nothing too.

- Leave it off where the results hold what was found: External assets alone, assets with no known time alone for a date
  shift, and for an Export unreadable assets or a folder.
- `js/fragments/modal.js` itself skips that search where the Exclusions are all the results hold (the server does not
  know the total on show), or other results have landed or are on their way.

### What the success detail carries

- `dialogSubject` (`js/fragments/dialog-subject.js`) puts what the op is of into the detail of every op's dialog but an
  Export's: the picked `assetIds`, the `search`, or both for listed matches.
- The server's answer is merged over it: numbers, never asset IDs, and `undo` where the op has one and changed anything.
- The event of Add to album carries `albumId`, `name`, `added` and `created`, that of Set location `locationId`, `name`,
  `categoryId`, `set`, `replaced`, `created` and `adopted` (**Adoption**, `docs/organizing.md`).
- The `assetIds` of a purge or a restore are the whole Selection, with those that had left the Trash, so that the page
  unpicks these too.

## Edit fields dialog

`htmx/edit_fields_dialog`, `js/fragments/edit-fields.js`. The server's half is **A change of fields**
(`docs/library-operations.md`). Load the values of a keyword field without Presets only once Add is chosen: finding them
reads every asset.

## Move to folder dialog

`htmx/move_to_folder_dialog`, `js/fragments/move-to-folder.js`.

- The radios of the tree, the Recent destinations and the new folder's row are one group, each submitting a folder's ID.
  Resolve the choice by that ID in the dialog's own tree, never in the explorer's, which is not rendered under another
  explorer tab.
- Give nothing in the dialog an explorer ID (`folder-<id>`): `Folder.find` would take it for the explorer's row.
- The tree can have thousands of rows, so a typed letter or a Tab must not cost work for each. The focus plugin is
  patched for this (`js/lib/README.md`).
- Give the new folder's input its `name` only while its row is the choice: the field asks for a new folder, so beside
  another choice it would make one there (**A new folder**, `docs/library-operations.md`).

## Sort dialog

Triage's sort button (**Triage's row**, `docs/ui/results.md`; `js/listeners/triage.js`) asks for a sort's confirmation
after Select all, for listed matches and with nothing selected. With nothing selected it calls `requestBatchOpDialog`, not
`startBatchOp`: a sort alone then takes everything the results hold. The server's rules are **Sorting a whole search**
(`docs/organizing.md`).

## Date shift dialog

`htmx/shift_date_dialog` opens on the Selection's earliest Date Taken with a known time, to the minute, and shifts
every asset whose time is known by the change made to it. Submit both `shiftFrom` (as opened) and `shiftTo`, so that the
shift applied is the one shown, even if the earliest date has changed since.

## Set date dialog

`htmx/set_date_dialog` opens blank and gives every asset the same date, with a blank time for an unknown one. The server
reads a half-typed value as blank, since that is all the browser submits. So leave the form's own validation on: it alone
refuses one.

## Export dialog

`htmx/export_dialog`, `js/fragments/export.js`. The server's half is **An export only reads**
(`docs/library-operations.md`).

- A folder's ⋯ menu opens it with `fromFolder` and not through `openWhileOnShow` (`js/common/folder-tree.js`): it does not
  depend on the results, so it stays open as they change.
- Download posts a check first, as the page cannot read why a download is refused. An archive's form is then posted into a
  hidden frame, so that a late refusal does not replace the page. Send no header that forbids the app to frame itself:
  Safari would stop the download.
- Separate files are requested one by one, by URLs that the dialog lists, as after Select all the page knows no IDs. Only
  the dialog enforces `Const.Export.MAX_SEPARATE_FILES`.
- Nothing follows an Export: no success event or message, and the Selection stays.

## What follows

`js/listeners/assets.js` follows up every op that a dialog confirmed, but the adds: `batchOpDone`, and
`assetsMovedToFolder` of the Move to folder dialog.

- Follow up a new way to move through `assetsMoved` or `followUp`: they keep the folder as a Recent destination, once the
  move is done and where it took any asset.
- The Move to folder dialog answers only the number of External assets that it left of picked ones. Tell which they are
  by their cells (`isExternalAsset`, `js/search-results/cells.js`). One with no cell is unpicked with the others.
- A date shift or a set date of picked assets counts all of them as `stayed`: an asset with a new date may belong
  elsewhere in the results, or not in them. A change of fields passes `only: FIELDS`, so no search runs.
- For a folder that the move made, the dialog's `folderPath` ends at its parent. Append the new ID before anything reads
  the path, and dispatch `folderAdded` last, after `afterChange`: the reload of the tree then replaces the move's count
  read.
