# The Move to menu and the Move to folder dialog

## Goals

As stated at the start of the work:

- Right now selecting assets makes the Batch op buttons visible. A few changes.
- Curate Selected is visible in Triage only.
- Clicking Move shows a tooltip ("Drag to folder, location, or album"), and the button is draggable. The tooltip and
  the drag are removed. The Move button becomes the trigger of a menu, "Move to…".
- The menu's options are Folder, Location and Album. Location and Album behave as they do today. Folder is new.
- A move to a folder becomes a dialog with the whole folder tree painted, collapsed but expandable, in which the user
  chooses the one folder to move to.

Added during the session:

- No radio button shows. The move is not instant (the user presses Move in the dialog), so a click on a folder's name
  highlights it.
- The dialog also names a new folder, created with the move; filters the tree by typed text; and lists the Recent
  destinations.
- A playground follows this plan, to settle the look and feel of the dialog and its tree
  (`plans/todo/move-to-menu-playground.html`).

In the glossary's terms, settled during the session and already in `CONTEXT.md`: a **Move** puts an asset in a folder
and nothing else is one; the **Move to menu** is the Batch ops' menu of the places the Selection can go, whose Location
and Album start an Add to location and an Add to album; a **Recent destination** is a folder assets were last moved
into from this browser. **Batch op** now lists Curate Selected with Triage's ops, and **Curation** and **Curation set**
say the button and its picked assets are Triage's. The glossary runs ahead of the code until this plan is done.

## Decisions

Each was put as a question during the planning session; the answer is the one chosen.

| # | Question | Decision |
|---|---|---|
| D1 | What is the menu, and what becomes of Add to album and Add to location? | One trigger, "Move to…", holding Folder, Location and Album, in that order. The two Add buttons go. The menu's name is the menu's alone: the Location and Album dialogs keep their titles ("Add to location", "Add to album") and their snackbars keep saying "added to". |
| D2 | Does the drag of thumbnails stay? | Yes. Only the Move button stops being a handle. A thumbnail still drags, alone or carrying the Selection, onto a folder, an album, a Location or the Trash, after Select all through the confirmation. |
| D3 | After Select all, what confirms a move from the menu? | The folder dialog itself, as the adds' dialogs do: it states the count above the tree and its button reads "Move all 1234". A drop on a folder keeps the shared confirmation, which names the folder dropped on. |
| D4 | How is a folder chosen? | A click on its name highlights it; nothing shows a radio button. Move is pressed to move. |
| D5 | How does the tree open? | Top-level folders only, every branch closed, each time, whatever the results show or the explorer has open. |
| D6 | What else does the dialog hold? | A new folder, a filter box above the tree, and the Recent destinations. |
| D7 | When does a new folder come to exist? | With the move, as "New album…" does: one transaction creates it and moves the assets, Cancel creates nothing, and a refused name shows its error in the dialog with nothing moved. One new folder per move. |
| D8 | What does typed filter text show, and how does it match? | The tree stays a tree, narrowed on the client: the folders whose own name contains the text under the Name key, with the folders above them, opened, the matched part marked. No request and no cap. Clearing the box returns the tree to top-level only. |
| D9 | Which moves make a Recent destination? | Any move into a folder from this browser: one from the dialog, a folder created with one, and a thumbnail or the Selection dropped on a folder. Remembered per browser and per Library; the server stores nothing. |
| D10 | What does a click on a Recent destination do? | It highlights that entry, in the same one-of-many choice as the tree's folders. The tree does not move. |
| D11 | Is Curate Selected's change a rule or a place? | A place. The button renders in the Triage view alone, also when Browse shows triaged items and every picked asset is triaged. The server adds no rule: its checks per asset already cover a request made by hand. |
| D12 | What becomes of the click tooltip? | Removed whole. The Move button's hint was its only use in the app. |
| D13 | Is the root folder a destination? | Yes: the first row, always open, labelled "/" as in the explorer. The dialog's sentence and the snackbar call it "the root folder". |

## Settled from the code

Not asked, because the code answers them.

- **The tree is rendered by the server**, in the dialog's fragment, from `FolderService.getTree`, and not by the
  explorer's renderer. Every dialog is an htmx fragment holding a form; the explorer's builder and its `Folder` model
  find rows by ID (`#folder-<id>`), and a dialog may not repeat an ID of the page.
- **The highlight is the checked state of a native radio** that is visually hidden, the name being its label. The form
  then submits one folder, the arrow keys step between the names on show, and a screen reader hears a one-of-many
  choice, with no script.
- **One submit for both forms of the Selection**: the route `BatchOp.Move` already names. The adds work the same way,
  and a new folder's error has to come back into the dialog, which the JSON route a drop uses cannot do.
- **The folder is `targetId` in both forms.** `folderId` is a filter of the search, which is why a target is never
  named after one.
- **Triaged folders are listed where the explorer lists them**: in Triage, and in Browse while triaged items are
  shown. Over a search, where the search reaches a triaged asset (`WholeSearch.reachesTriaged`), the rule Add to
  location's dialog follows.
- **A new folder goes through `FolderService.addOrAdopt`**, so it is a Triaged folder when made in Triage, and in
  Browse a name a Triaged folder beside it holds takes that folder into Browse and moves the assets there.
- **The menu needs Organize**, which all three of its items take, as Move and the two Add buttons do today.
- **The success detail rides a header**, which cannot hold thousands of IDs. The picked assets are the page's own
  (`dialogSubject`), and the server answers numbers and the folder.

## Assumptions to confirm at review

These follow from the decisions or from a precedent but were not asked. Each is cheap to change before implementation
starts.

- **The dialog states the chosen folder in words**, by its path, above its buttons ("Choose a folder" until one is
  chosen). After Select all the dialog is the confirmation, and a highlight can be scrolled out of sight in a long
  tree, closed into a branch, or hidden by the filter: without the words "Move all 1234" would confirm a number and
  no place. This is the one addition nobody asked for.
- Move is disabled until a folder is chosen, or while a new folder has no name.
- Enter in the filter box or in the new folder's name never presses Move. After Select all it would press the
  confirmation.
- The highlighted folder is never filtered out of sight: it counts as a match. Closing a branch over it leaves it
  chosen.
- While the tree is filtered, a matching branch still opens to show all its subfolders.
- A click on a branch's icon opens one level or closes the branch. There is no double-click that opens every level,
  and no double-click on a name that moves at once.
- The trigger keeps the truck icon and gains a caret, as a Choice menu's trigger has. The items are text alone, as a
  ⋯ menu's actions are.
- Both copies of the bar hold the menu. The footer's opens upwards, which the menus' placement already does.
- The dialog shows no asset counts, unless the playground says otherwise.
- The app styles every label inside the general modal as a field's small caps label, so the labels of the tree's
  names and of the Recent destinations reset that. The playground found it.
- The look is the playground's to settle: the prompt it writes names every value by its token, and says where a
  choice made there changes one of these assumptions.
- A move of picked assets from the dialog is held to the assets out of the Trash, so one recycled since it was picked
  stays there. The dialog is never offered in the Trash; a drop keeps moving assets out of it.
- A new folder is created even where the whole search matches nothing by the time the move runs, as a new album is.
- Five Recent destinations at most, most recent first. One the tree does not list (deleted, recycled, or a Triaged
  folder where those are not listed) is not shown and not forgotten. The root can be one. The filter leaves the list
  as it is. Only a move that moved something is recorded.
- Escape closes the dialog, as everywhere; the filter box clears by its own control.
- The dialog closes when the Selection or the results change under it, as every dialog on the Selection does
  (`openWhileOnShow`).

## Changes

Six groups, each reviewable and mergeable on its own, in this order. The numbers run through all of them. Every group
updates the guides and the style guide's specimens in the same change; `CONTEXT.md` is done.

### Group 1: Curate Selected in Triage alone

1. **Render the button for the Triage view only** (`includes/batch_ops`): a Curate Permission and
   `view == Const.Search.View.TRIAGE`. The "outside Triage for Recycle too" half of the condition goes, with the
   sentence of the template's comment that explains it. *Why:* D11. Nothing else decides where the button shows, and
   `RequestContext.selectsAllIn` never counted it.
2. **Tests.** `PermissionControllerTests`: a holder of Curate own and Recycle is no longer offered it in Browse; a
   holder of a Curate Permission still is in Triage. `CurationActionControllerTests` and `StyleGuideControllerTests`
   where they read the button off a page of Browse. No server test changes: the routes are as they were.
3. **Docs.** `views/AGENTS.md` (**Batch ops**, **Controls follow Permissions**), `docs/test-coverage.md` (the line
   that says where it is offered), `docs/curation-batch-detection.md` (its table of ways into Curation) and
   `docs/guide.draft.md` ("pick two or more in the grid" becomes Triage's grid).

### Group 2: The Move to menu and the Move to folder dialog

The bar's change and the dialog its Folder opens land together: the menu cannot ship without Folder, and the dialog
has no other way in.

4. **The dialog's template** (`htmx/move_to_folder_dialog`, with `static/css/htmx/move_to_folder_dialog.css` in
   `app.css`). A `modal` fragment for the general modal, titled `Const.UI.MOVE_ASSETS_DIALOG_TITLE`, of two forms as
   the adds' dialogs are: of picked assets, with the hidden `assetIds` the page fills; or over a whole search, with
   the count's sentence and the search's hidden fields (`includes/batch_assets`), "There is nothing to move." and no
   action over none. It holds the tree (the root "/" first and open, each branch closed, each folder a hidden radio
   named `targetId` under its name, a Triaged folder marked as the explorer marks it), the chosen folder in words,
   Cancel and Move ("Move" for picked assets, "Move all 1234" over a search). No ID repeats one of the explorer's.
   *Why:* D3, D4, D5, D13.
5. **The dialog's routes.** For picked assets, `GET /htmx/folder/r/:repoId/dialogs/move-to-folder`
   (`FolderActionController`, Organize), which takes `triaged` as Add to location's dialog does. Over a search,
   `BatchController.confirmDialog`: a move that names no `targetId` is answered with this dialog over the counted
   search, and one that names it keeps the shared confirmation, as a drop needs. *Why:* the adds' two ways in, which
   the page's `startBatchOp` already takes.
6. **The submit takes picked assets too** (`BatchController.move`): it asks `BatchOpForm.namesPickedAssets` first, and
   `targetId` and `triaged` join the fields allowed beside picked assets for a move. Picked assets go to
   `LibraryService.moveAssetsToFolder`, held to those out of the Trash; a search goes to `moveMatching` as today. The
   answer names the folder (none for the root) and the number moved. `BatchOp`'s comment says what a move is
   confirmed by. *Why:* one submit for one dialog.
7. **The dialog's script** (`js/fragments/move-to-folder.js`, wired by `data-app-dialog-kind` in
   `fragments/modal.js`): opens and closes a branch, enables Move once a folder is chosen, writes the chosen folder's
   path into the dialog's words, and writes the success detail: what the dialog is of (`dialogSubject`) and whether
   the chosen folder is inside the folder the results show, read off the dialog's own tree. *Why:* the explorer's tree
   answers that for a drop, and it is not rendered under another explorer tab.
8. **What follows a move, in one place** (`js/assets/asset-actions.js`): the steps after `moveAssets`' request (the
   message, the cells that leave a folder's results, the unpicking, the counts) become a function that a drop and the
   dialog's success event both call, the dialog passing the folder's name and whether the cells leave. Over a search
   it is `wholeResultsTaken`, as for every op. *Why:* the same outcome from both ways in, and no second copy.
9. **The events** (`js/constants.js`, `js/listeners/assets.js`): a request event the menu's Folder dispatches, which
   starts the op through `startBatchOp` (picked assets ask for the dialog by `requestPickedAssetsDialog`, everything
   by `requestBatchOpDialog` with no target), and the dialog's success event.
10. **The menu in the bar** (`includes/batch_ops`, `static/css/includes/batch_ops.css`): Move becomes a
    server-rendered menu (`includes/menu_ctrl`) under "Move to…", whose Folder, Location and Album dispatch the new
    request and the two the Add buttons dispatched, and the two Add buttons go. A pick closes the menu.
    - `menu_ctrl` takes what a trigger with a visible label needs: its class, and no `aria-label` or `title` over the
      text.
    - The include renders twice, so it is told which copy it is and the menu's IDs differ (`index`,
      `includes/search_results`).
    - The bar's rules for `.actions` and `i` become child selectors. The menu's panel holds an `.actions` of its own,
      and no rule of a container may reach into a panel (**Context menus**).

    *Why:* D1.
11. **Tests.**
    - Server: `BatchControllerTests` (a move's dialog with and without a target, over a search and over nothing; the
      submit of picked assets, of one recycled since, of a folder in the Trash, without Organize), `BatchOpFormTests`
      (the fields beside picked assets), `RouteTableTests` (the new route), a unit test of the template beside
      `BatchConfirmDialogTests`, `SearchResultsControllerTests` (its rule reads the bar's ops off the events alone,
      with no `batch-mover`) and `PermissionControllerTests` (the menu in place of the handle and the Add buttons).
    - Node: `batch-op.test.mjs` and `batch-op-dialog.test.mjs` for the new way in and its staleness.
12. **Docs.** `views/AGENTS.md`: **Batch ops**, **Batch op confirmation** (a third dialog that picks its target),
    **Context menus** (a server-rendered menu with a labelled trigger), **Controls follow Permissions**, the JS
    directory map, and a new section for the dialog. `altitude/AGENTS.md` (**An operation on a whole search**: the
    move's own dialog, and picked assets at its submit). The style guide: the bar's specimen with the trigger, and a
    specimen of the dialog's tree. `docs/guide.draft.md` (the paragraph on the bar's buttons and the Location step
    that names Add to location) and `docs/test-coverage.md`.

### Group 3: Remove the Move handle's drag and the tooltip

Deletions alone, once Group 2 has left both without a user.

13. **The handle's drag.** Delete `js/dragdrop/batch-ops.js` and its binding in `js/dragdrop/index.js`;
    `isBatchMoverElement` and the branch of each drop zone that asks it (`folders.js`, `albums.js`, `locations.js`,
    and `#trash` in `assets.js`), with `.batch-ops .drag-drop` in each `accept`; and the bar's rules that served the
    handle (`.batch-ops .drag-drop`, the buttons' `touch-action`). The comments that name "a drop of the Move
    handle" (`batch-op.js`, the listeners) say what is left. `setFixedPositionWhileDragging`, the Selection's
    `setDragging` and `suppressClickAfterRelease` stay: thumbnails, folders and people use them. *Why:* D2, and no
    dead code is left behind.
14. **The tooltip.** Delete `js/common/tooltip.js`, the `$tooltip` magic's registration (`js/stores/html-common.js`),
    the `#tooltip` host (`includes/html_common`), its rules in `core.css`, the guide's **Tooltip** section, the
    style guide's specimen and the sentence that introduces it, and the note on Altitude's own tooltip in
    `docs/reference/alpine-components/README.md`. `announcePolitely` stays, with a comment that no longer names a
    tooltip: Select all uses it. *Why:* D12.
15. **Tests and docs.** `StyleGuideControllerTests` where it reads the specimen or `batch-mover`; `views/AGENTS.md`
    (**Batch ops**, the drag-and-drop walk-through, **Controls follow Permissions**' drag entry, the style guide's
    note that Move has no `batch-mover` class).

### Group 4: A new folder, created with the move

16. **The service** (`LibraryService`, test first): `moveAssetsToNewFolder` creates or adopts the folder
    (`FolderService.addOrAdopt`) and moves the assets into it in one transaction, and `moveMatchingToNewFolder` is its
    twin over a search (`onMatching`). Integration tests: the folder and the move, or neither; a name taken, with
    nothing moved; a Triaged folder made in Triage; a Triaged folder of the name adopted in Browse; a parent in the
    Trash; a whole search. *Why:* D7, and `AlbumService.addAssetsToNewAlbum` is the shape.
17. **The submit** (`BatchController.move`): with a folder name (`Api.Field.Folder.NAME`, scrubbed and bounded as Add
    folder's is), `targetId` is the folder it is created in. A refused name or parent answers the dialog again with
    the error at the field and nothing moved. The form of picked assets carries the view (`includes/view_field`), so
    `view` joins the fields allowed beside picked assets; a search says its own. The answer says the folder was
    created or adopted, with its ID.
18. **The dialog** (template and script): a New folder control puts a pending row with a name field under the chosen
    folder, or under the root with none chosen, opening the branch. The pending row is one more choice of the tree's
    group, chosen as it appears: choosing another folder leaves it in place, not chosen, and then no folder is
    created; typing in its name chooses it again; taking it away gives the choice back to its parent. A dialog
    answered again opens the branches above what it holds chosen.
19. **What follows.** The page announces the folder as an add in the explorer does (`Const.events.folderAdded`, which
    reloads the tree, opens the parent and says when a Triaged folder was adopted), then goes on as after any move.
20. **Tests and docs.** `BatchControllerTests` for the submit's new cases; `views/AGENTS.md` (the dialog's section),
    `altitude/AGENTS.md` (the service's twin), the style guide's specimen with a pending row, `docs/test-coverage.md`.

### Group 5: The filter box

21. **Which folders a text shows, as a function** (`js/common/folder-filter.js`, tested under Node in
    `scripts/test-js/`): from the tree's folders and the typed text, the matches (the text within the folder's own
    name, both under `partialMatchKey`) and what is shown (the matches, the folders above them, the chosen one). It
    reads no DOM. *Why:* D8, and the rule is testable apart from the dialog.
22. **The box** (template and script): a search field above the tree with no name, so it is not submitted, focused as
    the dialog opens. The script hides what the function leaves out, opens the folders above a match, marks the
    matched part of each name, says "No folders match" and tells a screen reader how many do. Cleared, the tree is
    top-level only again.
23. **Docs and the specimen.** `views/AGENTS.md` (the dialog's section), the style guide's specimen with a filtered
    tree.

### Group 6: Recent destinations

24. **The list** (`js/assets/recent-destinations.js`, tested under Node on a stand-in for the storage): under one
    `Const.localStore` key, per Library, the IDs of the folders last moved into, most recent first, none twice, five
    at most. Storage that is missing or refused reads as none.
25. **Recording.** After a move that moved something: a drop of picked assets (`moveAssets`), a move the shared
    confirmation ran (`batchOpDone` of a move, whose detail gains the folder's ID), and the dialog's success event,
    with a created folder's ID from the server's answer. *Why:* D9.
26. **In the dialog.** The script lists above the filter box the Recent destinations the tree holds, each by its path
    as the tree has it, as radios of the tree's own group, and nothing where there are none. *Why:* D10, and the
    names are then always the folders' current ones.
27. **Docs and the specimen.** `views/AGENTS.md` (the dialog's section, the stored keys), the style guide's specimen
    with the list.

## Out of scope

- Any change to the Add to album and Add to location dialogs, or to the drag of thumbnails.
- A server rule that Curation takes triaged assets alone.
- Moving one asset from Asset detail.
- Recent destinations kept on the server, per account.
- The ARIA tree pattern's keys (Left and Right to close and open a branch).
