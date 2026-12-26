# Batch ops: the Selection's operations and their dialogs

How an operation on the Selection starts, which dialog confirms it or asks for its target, what keeps that dialog true
to the page, and what follows once it is done. Read it before changing a Batch op, a dialog opened on the Selection, or
what happens after either. JS and CSS paths are under `altitude/static/`, templates under `altitude/views/`.

The server's half (the routes, the counts, what a submit may hold) is **An operation on a whole search**
(`docs/library-operations.md`). What every dialog shares is **Modals** (`docs/ui/dialogs.md`), the two forms of the
Selection are **Selection** (`docs/ui/wiring.md`), and the wording is in [user-facing-messages.md](user-facing-messages.md).

## Do

- **Ask for a dialog on the Selection through `js/assets/batch-op.js` alone**, never with a plain `htmx.ajax` or an
  `hx-get`. Its requests go through `openWhileOnShow`, so that no dialog confirms an op on other assets than the page
  shows as selected (**What keeps a dialog true to the page**).
- **Start an op on the Selection with `startBatchOp`**, from a button, a menu item or a drop alike. After Select all
  there are no IDs to send (`toArray()` is empty), and it asks for the op's dialog instead. A drop passes its asset as
  `droppedId`, and one that is not in the Selection goes alone. Only the sort and Curate Selected decide for themselves.
- **Never act on everything the results hold without a dialog that says how many assets the op takes and names its
  target.** A purge, a restore, a date shift, a change of fields and an Export ask on picked assets too.
- **Let no press but one on the action confirm.** A dialog that only confirms names no autofocus selector, so it opens
  with the focus on the dialog itself (**Where the focus opens**, `docs/ui/dialogs.md`). In the Move to folder dialog
  Enter in a text field does nothing, Enter on a folder that is not the choice only chooses it, and a held key does
  neither. A press that was not made for the dialog, such as the second click of a double click, is dropped for every
  dialog (**Modals**, `docs/ui/dialogs.md`).
- **Declare `hx-sync="drop"` and `hx-disable="findAll button"` on the form** of a dialog that confirms an op. htmx would
  otherwise queue a second submit, and run the op again after a refusal. Cancel is disabled too: an op has no time limit
  and cannot be stopped, and a Cancel that only closed the dialog would look like a way to. The × and Escape still close
  it, and the op goes on.
- **Build a request over the results from `searchParams.shownParams()`**, and take the album or the Location of a
  removal from `shownAlbumId()` or `shownLocationId()`, for picked assets as well. The rest of the store may describe a
  later search, in flight or failed, and the Exclusions would go with a search they were not made over
  (**Search parameters**, `docs/ui/search-panel.md`).
- **Send picked assets by their IDs with nothing of the search**, not even the view, but for the fields the server lists
  in `BatchOpForm.fieldsBesidePickedAssets`. It refuses the two together.
- **Never write over a value the server put in a dialog's hidden field.** `dialogSubject` fills an empty `assetIds`
  alone. The dialog of a purge holds the IDs still in the Trash: with the Selection in their place it could purge an
  asset that its number left out.
- **After an op, go by what its success detail says it was of** (`assetIds` or `search`), never by what is selected or
  on show by then. The answer can come after the dialog was closed, other results landed and something else was
  selected.
- **Take cells off the grid only for assets given by ID.** After an op on a whole search run the search again: the grid
  holds only some of what the op took.
- **Name a target `targetId` in a request or a form that carries a search.** `folderId`, `albumId` and `locationId` are
  filters of the search.
- **Put no named field in the main page's footer** (`#batchOpRequests`), the source of every confirmation's request:
  htmx would send the field along. `IndexControllerTests` fails on one.
- **End every ID inside `includes/batch_ops` in its `copy` parameter.** The page holds the bar twice, in the toolbar and
  in the footer, and `IndexControllerTests` fails on an ID that is there twice.
- **Keep `js/common/folder-filter.js` and `js/assets/recent-destinations.js` free of DOM access**: `make test-js` runs
  them under Node.

## Batch ops

The bar (`includes/batch_ops`) shows while anything is selected, each button by the Permission its op needs in the
page's view (**Controls follow Permissions**, `docs/ui/pages.md`). The footer's copy starts at the left edge of
the toolbar's, unless it has to move right of the Background tasks' line (**On the page**, `docs/progress.md`) or of the
room always kept for a message (**Snackbar**, `docs/ui/dialogs.md`), or left to stay inside the window. A window under
40rem keeps no such room, and a message covers the Batch ops. What a press or a drop leads to depends on the Selection's
form:

| Op | Picked assets | After Select all |
|---|---|---|
| Move, by a drop on a folder | Runs at once | **Batch op confirmation**, which names the folder |
| Move, by the Move to menu's Folder | **Move to folder dialog** | The same dialog over the search, which is then the confirmation too |
| Add to album, Add to location, by a drop | Runs at once | The add's dialog, with the target chosen (**The add dialogs**) |
| The same, by the Move to menu | The add's dialog | The add's dialog |
| Move to Trash (the Trash button, a drop on the Trash), the two removals | Runs at once | **Batch op confirmation** |
| Purge, Restore, in the Trash | **Batch op confirmation** | **Batch op confirmation** |
| Shift Created Date, by the Tools menu | **Date shift dialog** | The same dialog over the search |
| Edit fields, by the Tools menu, in a Library with Custom fields | **Edit fields dialog** | The same dialog over the search |
| A value of a Custom field, by a drop either way round (**Fields tab**, `docs/ui/explorer.md`) | Runs at once | The Edit fields dialog, with the field and the value filled in |
| A drop on a field whose values are typed | The Edit fields dialog with that field alone | The same dialog over the search |
| Export, by the Tools menu | **Export dialog** | The same dialog over the search |
| Sort (Triage's own button, not in the bar) | Runs at once | **Batch op confirmation**, with nothing selected too (**Sort dialog**) |
| Curate Selected, in Triage, for two assets or more | Opens Curation (**Curation modal**, `docs/ui/curation.md`) | Not offered: Curation takes IDs |
| Stack, by the Tools menu, for two assets or more | Runs at once. The asset picked first is the primary, unless a Stack's primary is among them | Not offered: a Stack is of named assets |
| Unstack, by the Tools menu, with a Stack picked | Runs at once | Not offered |

- A move and a recycle leave External assets. Where the page can tell that the Selection holds no others, `startBatchOp`
  says so and asks for nothing. Anywhere else the dialog says how many stay, or the answer does.
- **An op on a Stack's cell takes every asset of the Stack**, and the server adds them (**Stacks**,
  `docs/library-operations.md`): the page sends the primary's ID alone. The bar says how many more they are
  (`hiddenCount` of the Selection), a dialog says how many of its number are hidden (`includes/batch_assets`), and each
  message has the server's number.
- After a Stack nothing it took is picked, the primary neither: a Stack made next would take it in.
- "Move to" is the menu's name alone. Its Location and Album items move nothing, so their dialogs and messages say
  "add".
- No move is offered in the Trash, where a restore is the way out. The server refuses an op in a view that does not
  offer it (`BatchOp.actsIn`). That Curate Selected is Triage's alone is the button's place and no rule of the server,
  which checks each asset (`AssetRules`).

**The page's side of a new Batch op**, beside the server's steps (**A new Batch op**, `docs/library-operations.md`):

1. Its API value in `Const.batchOps` (`js/constants.js`), and its place in `LEAVES_EXTERNAL` of `batch-op.js` if it
   leaves External assets. No test compares either with `BatchOp`.
2. Its message in `batchOpReports` (`js/assets/asset-actions.js`), in the same words for picked assets and for a whole
   search. `scripts/test-js/batch-op-dialog.test.mjs` fails on an op it does not know. An Export has none, as it changes
   nothing.
3. A button under its Permission. For an op of the Trash, that Permission goes in `RequestContext.selectsAllIn` too: an
   account that holds no other op there would get no Select all.

## Batch op confirmation

`htmx/batch_confirm_dialog` (`#batchConfirm`) confirms every op except the adds, a move whose folder is still to be
chosen, a date shift, a change of fields and an Export. Each of those is confirmed by the dialog where its target, amount or format is
chosen. `POST /htmx/batch/r/:repoId/dialogs/confirm` answers whichever of the six dialogs confirms the op it is asked
for. An Export's dialog comes from `POST /htmx/export/r/:repoId/dialog`, which a Guest may ask too. `batch-op-dialog.js`
sends either request from the footer, since a button can leave with its results and a drop has none. The footer declares
`hx-sync="replace"`, so of two requests the last one's dialog opens, where htmx would queue the second and open it over
the first.

Its frame, its band of Cancel and the action, and the action's color are the base of every dialog (**The dialog base**,
`docs/ui/dialogs.md`). Its own look is what it says of the assets, a larger sentence with the numbers and names set off
(`css/htmx/batch_confirm_dialog.css`), which the Move to folder dialog shares.

### What keeps a dialog true to the page

`openWhileOnShow` snapshots the visible results, the Selection mode and the picked IDs or Exclusions.
A new fragment invalidates the snapshot even if it renders the same search.

- **Before opening.** Reject a stale response or one that arrives while a main-pane search is pending.
  If the same search and Selection mode still apply when the pane is settled, ask again using the latest
  IDs or Exclusions. Drop the opening after a change of search or a cleared Selection.
- **While open.** Close a dialog with a warning if its snapshot changes. Prevent a closing dialog from
  starting a submit. A submit already sent runs to completion.
- **On continuation.** Keep the dialog open when another grid page arrives. Loading cells does not
  change the Selection.

### What the dialog says and sends

- The number is exact, and without the Exclusions and the External assets that stay. A move and a recycle count those
  beside it as what they ignore (`BatchOp.ignored`); no other op names its Exclusions. The action names the op alone,
  with no number.
- An op with a target is never rendered without its name. That of the root folder is "the root folder": no page shows
  the name it is stored under.
- A new op is a case of the template's one match on `BatchOp`, with its title, its words, its action and the action's
  color.
- The question and the hidden fields are written by `includes/batch_assets`, in every dialog of an op over a search.
- The fields of a search are its filters as the request spelled them, the Exclusions (`exceptIds`) and a move's
  `targetId`. A purge has two more, `confirmedDigest` and `recycledUpTo`, which hold it to the assets its dialog
  counted. The page hands them back unread.
- On picked assets, so for a purge or a restore, the one field is `assetIds`: those still in the Trash, which the number
  counts.
- A refused submit is the snackbar's, once. The dialog stays open to be submitted again, and the Selection as it was.

**With nothing to take** a dialog is one sentence, with no field and no action. It declares
`data-app-dialog-search-again`, and its close runs the search of the results on show again: they still hold what the op
was asked for, so every further op would find nothing too. No search runs in three cases:

- The Exclusions are all the results hold. The page decides this, since the server does not know the total on show.
- The op found External assets and nothing else. The results hold them still, so the server does not declare the
  attribute.
- Other results have landed meanwhile, or are on their way.

### What the success detail carries

The page learns what an op did from the detail of the success event: what the dialog declares, with the server's answer
merged over it. In all six dialogs `dialogSubject` (`js/fragments/dialog-subject.js`) declares what the op was of, the
picked `assetIds` or the `search`.

| Event | The dialog declares besides | The server adds |
|---|---|---|
| `batchOpDone` | `op`; `name`, but of the root folder; for a move `targetId`; for a date shift `shift`, its amount in words; for a change of fields `fieldNames`, those that it changes | `taken`, `duplicates`, `external`; for a move `name`; for a move, a recycle, a sort, a date shift, a change of fields and a removal that changed anything `undo`, the ID of the Undo |
| `assetsMovedToFolder` | `folderPath`, the IDs from the root folder down to the one chosen | As for a move above, and `newFolder` for one the move made |
| `assetsAddedToAlbum` | `albumId`, `name` | Both again, of a new album too, with `added`, `created` and `undo` as above |
| `assetsAddedToLocation` | `locationId`, `name` | `added`, and `undo` as above |

The server answers numbers, never the IDs of assets: the answer is a header, which cannot hold thousands. The `assetIds`
of a purge or a restore are the Selection as the dialog opened, with those that had left the Trash, so the page unpicks
these too.

## Edit fields dialog

`htmx/edit_fields_dialog` (`#editFields`, `js/fragments/edit-fields.js`) has a row for each Custom field: what the assets
have now, an action, and the value. What the server reads for it is **A change of fields**
(`docs/library-operations.md`).

- **A row changes nothing until it is filled in.** The script writes the rows that change something into the one named
  field of the form, `changes`, and enables the action once there is one.
- **What is typed goes apart from what is picked** (`typed`, `values`): a holder of Manage metadata makes a Preset by
  typing it, and a picked value that is no Preset any longer is refused.
- **Enter in a text field does not submit.** In a field of several values without Presets it finishes a value,
  and another can be typed.
- A row lists up to `Const.Search.MAX_FILTER_OPTIONS` values. Where there may be more, its text field also searches them
  (`Urls.CustomField.options`), and is there for that alone where nothing may be typed.
- The assets stay in the results, so no search runs after it (`afterChange` with `only: FIELDS`).
- Where a drop has filled in the value, the focus starts on the dialog itself, so that a stray key press cannot apply it.
- **The values of a keyword field without Presets are loaded once Add is chosen.** Finding them reads those of every
  asset, so the dialog does not wait for them.

## Move to folder dialog

`htmx/move_to_folder_dialog` (`#moveToFolder`, `js/fragments/move-to-folder.js`) is where a move's folder is chosen. Its
two forms submit to one route and name the folder `targetId`:

| | Picked assets | Over a search |
|---|---|---|
| Asked for with | `requestPickedAssetsDialog`, with the page's `viewVals()` and `triagedVals()` | `requestBatchOpDialog` with no `targetId` |
| Carries | `assetIds`, the `view`, and `triaged` where Triaged folders are listed | The search, which says the last two by itself |
| Says of the assets | Nothing | What the confirmation says, and every rule of that holds |

The tree comes with the dialog (`FolderService.getDestinationTree`): without the External folders, which take nothing,
and with the Triaged folders where the explorer lists them. The server knows nothing of the Recent destinations, so the
script lists those that the tree has above the filter box, in a form answered again too.

- **One choice, two lists.** A name of the tree, a Recent destination and the new folder's row are radios of one group,
  each submitting a folder's ID. Whatever follows from the choice goes by that ID in the dialog's own tree (`pathOf`),
  so the chip and the name of a folder act alike. The explorer's tree will not do: it is not rendered while another
  explorer tab is open.
- **The Destination** states the choice in words, because the highlight can be scrolled out of sight or closed into a
  branch: the action would then confirm a number and no place.
- **The action is disabled** with no choice, or for a new folder without a name. htmx enables every button as a submit
  ends, so a dialog whose action follows its state sets it again, in a microtask after `htmx:finally:request`.
- **No ID in the dialog may be one of the explorer's** (`#folder-<id>`), which finds its rows by them: a folder can have
  a row in both.
- **The tree has a row for every folder**, thousands in a large Library, so a letter typed or a Tab must not cost work
  for each. The names are folded once, a marked name is changed in place, and the focus plugin is patched for so many
  radios (`js/lib/README.md`).

**The keys between the choices.** To the browser the chips and the names are one group of radios: Tab stops at the
chosen one alone, so it can pass a whole list by, and the arrow keys choose what they reach. So the script leads to a
choice from where Tab always stops, the filter box and the branches' buttons, by ↓ and ↑, which move the focus and
choose nothing. Space or Enter then chooses. The browser's own Enter would press the action for the folder chosen
before, which after Select all confirms the move, so only the choice already made leaves Enter to it.

**The filter box.** `createFolderFilter` (`js/common/folder-filter.js`) says which folders a text shows, and
`js/fragments/folders-on-show.js` draws the tree by it; their comments are the specification. A change there keeps on
show what the move acts on, the folder chosen in the tree and the one a new folder goes in, lets no row leave from under
the pointer as a folder is chosen, and lets no branch open onto nothing.

### New folder row

The move makes the new folder in its own transaction, so closing the dialog makes none and a refusal moves nothing
(**A new folder**, `docs/library-operations.md`). Its row (`js/fragments/new-folder-row.js`) is one more choice of the
tree, whose radio submits the parent's ID.

The field `name` is what asks for a new folder, whatever it holds. So the script gives the input that name only while
its row is the choice: sent beside another folder it would make one there.

## The add dialogs

Add to album (`htmx/add_to_album_dialog`) and Add to location (`htmx/add_to_location_dialog`) have a form for picked
assets and, with the `over` parameter, one for a whole search, which is the add's confirmation. What is particular to
each is in **Albums tab** and **Locations tab** (`docs/ui/explorer.md`), and the server's half is under **The adds**
(`docs/library-operations.md`). They differ from the other dialogs of an op:

- The focus opens on the select, or on the new album's name where there is no album, never on the action.
- The select is named `albumId` or `locationId` for picked assets and `targetId` over a search, so a script finds it by
  its tag.
- A field error answers the form again over the same search, with the number counted anew.
- `hx-sync="drop"` and `hx-disable` are on the form over a search alone.
- What an add leaves of the Selection is `afterChange`'s (`js/assets/after-change.js`). One of picked assets unpicks
  those. One over a search ends the all state it was made in, and leaves what was selected since, on other results or
  by hand.

## Sort dialog

Triage's button (**Results title**, `docs/ui/results.md`) sorts picked assets at once, and with none picked asks for the
**Batch op confirmation** of a sort (`js/listeners/triage.js`). It does not go through `startBatchOp`, because a sort
alone takes everything the results hold with nothing selected too.

- Asked for with nothing selected, the dialog is held to that: it does not open, or closes, once an asset is picked or
  everything is selected.
- Its number is without the Exclusions, which the button names: "Move all 120 but 3" opens a dialog of 117.
- What follows is every confirmed op's. The server's rules are **Sorting a whole search** (`docs/organizing.md`).

## Date shift dialog

`htmx/shift_date_dialog` opens on the earliest Date Taken of the Selection, to the minute, for picked assets and over a
search alike. The amount the user changes it by is the shift applied to every asset. `js/fragments/shift-date.js` shows
that amount, and enables OK once it is not zero.

- **The submit sends both dates**, the one the dialog opened on (`shiftFrom`) and the one it was left at (`shiftTo`),
  and the server moves every asset by the difference. So the shift applied is the one shown, even if the earliest date
  has changed since.
- Assets with no date are left as they are, and the dialog says how many. With no dated asset the dialog has no field.
  Closing it runs the search again only if no asset was found at all.
- What the server does with a shifted date is `LibraryService.shiftDates`.

## Export dialog

`htmx/export_dialog` (`#exportAssets`, `js/fragments/export.js`) is where the layout and the format are chosen, for the
Selection or for a folder. What an Export takes is **An export only reads** (`docs/library-operations.md`).

- **A folder's ⋯ menu opens the same dialog** (`js/common/folder-tree.js`), by the same `postForBatchOpDialog`. It sends
  the folder, the page's view and triage filter, and `fromFolder`. It does not go through `openWhileOnShow`: a folder's
  Export does not depend on the results, so the dialog stays open when they change.
- **Download submits the form to a check first**, `POST /htmx/export/r/:repoId/check`, since the page cannot read why a
  download is refused. The check refuses what the download would, in the snackbar, with the dialog still open. The
  download starts once it passes, unless the dialog was closed meanwhile.
- **An archive's form is then posted into a hidden frame**, so that a late refusal does not replace the page. So the app
  must be allowed to frame itself: a header that forbids it stops the download in Safari.
- **Separate files are requested one after another**, each by its own URL. The dialog lists the URLs
  (`data-app-export-files`), since after Select all the page knows no IDs. Only the dialog holds them to
  `Const.Export.MAX_SEPARATE_FILES`.
- **Nothing follows an Export.** It declares no success event and says no message, and the Selection stays as it was.
- With nothing to export, the close runs the search again only for a Selection whose assets are all gone. Assets that
  cannot be read are still in the results, and a folder's Export was not made over them.

## What follows

One listener of `js/listeners/assets.js` ends every op the shared dialog confirmed and a date shift, and another a move
by its own dialog. Both report the server's numbers, which can differ from the one stated, in the words of the same
action on picked assets. None taken, or any left behind, is a warning.

Both then pass `afterChange` (`js/assets/after-change.js`) the op's subject from the detail, the `assetIds` or the
`search`, marked as `left`, and the number that a restore left in the Trash as `stayed`. After a date shift of picked
assets that number is all of them, since a shifted asset may now be elsewhere in the results, or not in them. A move of
picked assets goes through `assetsMoved`, as it does after a drop, and that function says whether they left. The
module's head comment has what follows each: the cells, the Selection, the search and the counts.

- **The External assets a move by the dialog left are told by their cells** (`isExternalAsset`), since its answer has
  only their number. A drop's answer names them (**Nav refresh**, `docs/ui/pages.md`).
- **Every move is followed up by `assetsMoved` or the listener's `followUp`**, a new way to move too. They keep the
  folder as a Recent destination, once the move is done and where it took any asset.
- **A folder the move made** has no ID before the answer, so `folderPath` ends at its parent. The listener puts the ID
  at its end before anything reads it. It announces the folder by `folderAdded`, as the explorer's Add folder does, and
  last: the count refresh of the move stands down for that reload of the tree, which is then rendered once.
- **The message has an Undo button** wherever the answer has `undo`, even on a warning. An Undo (`js/assets/undo.js`) says
  how many assets came back or were left, and calls `afterChange` with `came`, as its answer names no asset. The view stays
  the same, even in a folder that the Undo removed. An album that it deleted is no longer there to search, so the page
  searches on without it (`js/search-results/not-found.js`). The server's half is **Undo** (`docs/library-operations.md`).
