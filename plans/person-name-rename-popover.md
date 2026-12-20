# Edit a person's name through a popover

## Goal

From the Trello card "Edit person name via popover" (https://trello.com/c/gFttfx60/995-edit-person-name-via-popover):

> Right now a person's name is clickable in person view, letting the user rename the person inline. The X next to the
> editable name is confusing, because the X can also mean (remove the person filter and show wider results). Model after
> Rename Folder popover and do the same for person name. Plan and execute

So: a click on the person's name in their Results title opens the Rename person popover dialog, anchored to the name, as
Rename opens for a folder. The inline editor goes, so the title's × is only ever the way back to all results.

## What is there today

- `htmx/view_person_name` renders the name, for a holder of Edit metadata, as a `<span>` whose click swaps in
  `htmx/edit_person_name`, an inline form in the title, right before the title's × (`.clear-scope`, "Back to all
  results"). Escape restores the name through a route of its own. The span is not focusable, so the keyboard cannot reach
  it.
- The People tab's pencil already opens `htmx/rename_person_dialog` in the popover host (`#popoverContent`), anchored to
  the pencil. It shares the rename (`renamePerson`) with the inline editor, and offers the merge into the holder of a taken
  name (`includes/person_name_taken`).
- The dialog takes `pane` (Main or Duplicate), which names the pencil focus returns to, is sent back by the form, and goes
  on to the Merge people modal. A missing `pane` means Main.
- The Escape broadcast (`Const.events.escapeKeyPressed`) exists only for the inline editor to cancel.

## Decisions

Each is argued in the **Grilling session** below.

- The person's name in the Results title becomes one button, the name and its pencil, that opens the existing Rename
  person popover dialog anchored to it. Nothing new is built for the dialog.
- The dialog's `pane` becomes optional. The title asks with none: the dialog then names no return control and its form
  sends no pane, so focus returns to the opener, the title's button, which keeps its ID when the title reloads. The People
  tab keeps sending its pane.
- The inline editor goes entirely: its template, its two routes and the name view route, `view_person_name`, its fragment
  hydrator, its listener, its CSS, and the Escape broadcast that served only it.
- The merge behavior and the Merge people modal do not change.

## Tasks

### Group A: the title opens the rename dialog

1. **Tests first (red).** In `PeopleActionControllerTests`: the rename dialog asked with no pane names no return control
   and its form sends no pane; a taken name sent with no pane offers the merge with no pane; the person's title holds a
   control that asks for Bob's rename dialog in the popover host, with no pane. In `PermissionControllerTests`, the
   person page's marker becomes that control's dialog URL, and the rename to a taken name goes through the dialog's route.
   Why: these pin the new behavior at the routes that the browser calls.
2. **Optional `pane` on the rename dialog.** `showRenamePersonDialog` takes `pane: Option[String]` (a value that is no
   pane is still a 400), the refusal reads it back as an `Option`, and `rename_person_dialog` writes the return-focus
   attribute and the hidden pane field only for a pane. Why: the title's opener is the right place for focus to return,
   and `modal.js` already returns to the opener when no selector is given (**Where the focus returns**).
3. **The title's name is the dialog's trigger.** `person_inner` renders, for a holder of Edit metadata, a
   `<button id="personName">` with the name and the pencil, wired as a Twirl popover opener (`hx-get` of
   `Urls.Person.renameDialog`, `#popoverContent`, `anchor-name`, `data-app-dialog-anchor`), labelled "Rename {name}";
   for anyone else, the plain `<span id="personName">`. Delete `htmx/view_person_name`, which only the editor's swaps
   needed as a template of its own. Why: one element keeps the title's truncation rule, the anchor and the focus target
   under one stable ID.
4. **Remove the inline editor's server side.** Delete `htmx/edit_person_name`, the routes `showEditPersonName`,
   `editPersonName` and `viewPersonName`, `Urls.Person.name` and `Urls.Person.editName`. `RenameOutcome.Saved` carries no
   Person, since only the editor rendered it, which drops a read after each save. Why: no dead routes.
5. **Tests that went with the editor.** Remove the editor's tests whose dialog twins already prove the same rename
   (reserved name, taken name, hidden holder, change of case, merged-away and bad match, unknown and foreign Person). Move
   the editor's one unique edge case, a body carrying another Person's ID renames the Person of the path, into "Saving a
   new name in the rename dialog". Remove the editor's routes from the 404 sweep and from `RouteTableTests`. Fix the
   scaladocs that name the editor.

### Group B: the client

6. **Retire the editor's JS.** Delete `fragments/person-name-editor.js` and its registration; in `listeners/people.js`
   remove the editor's response listener, `handlePeopleEscapeKeyPressed` and the `titleShowsName` flag, so a rename always
   reloads a title showing the Person. Remove the Escape broadcast: `Const.events.escapeKeyPressed`, its dispatch in
   `global.js`, its listener in `listeners/search.js` and `handleEscapeKeyPressed` in `frontend-app.js`. Why: dead once
   the editor is gone. In `common/modal.js`, `openerOf` also takes an open requested while the focus is in the popover
   dialog as replacing it, so focus goes back to the popover's opener. Why: found in the browser, the merge offer opens
   the Merge people modal by `htmx.ajax`, which is issued from its target, so with no pane a cancelled merge lost the
   focus instead of returning to the title's name.
7. **Style the title's button.** In `css/htmx/person.css`, replace the editor's rules with a reset of the button to the
   title's text (no border, no background, the title's font and color) and keep the pencil's show-on-hover-or-focus.
   Why: the title must look as it does today.
8. **Preferences' Esc row** drops "With nothing open, cancels a person's rename". Why: no longer true.

### Group C: docs

9. Update in the same change: `docs/ui/results.md` (**A Person's title**: the name opens Rename person),
   `docs/ui/explorer.md` (**People tab**: the title asks with no pane), `docs/ui/wiring.md` (drop the editor's
   parse-the-answer bullet), `docs/ui/dialogs.md` (**Forms**: the merge offer is Rename person's; **What Escape closes**:
   no broadcast), `docs/ui/user-facing-messages.md` (**Rename person** opens from the title too), and the header of
   `global.js`.

## Tests

Controller suite (`make test-controllers`), no more than the existing tests changed:

- "The rename dialog renders for a Person with the current name": with no pane, no `data-app-dialog-return-focus` and no
  pane field (replaces "no `pane` means the Main pane").
- "A name another Person holds offers the merge in the rename dialog…": a form with no pane offers the merge with no pane.
- "Saving a new name in the rename dialog returns an empty success": edge case, a body carrying another Person's ID still
  renames the Person of the path.
- "A person's results title is served on its own…": the title holds the control that asks for the rename dialog of that
  Person in the popover host, with no pane; a bad match's title shows the name as plain text, since its dialog is a 404.
- `scripts/test-js/modal-focus.test.mjs`: a dialog a script opens over a popover dialog with the focus in it gives the
  focus back to the popover's opener.
- `PermissionControllerTests` "Each page offers…": the person page's marker is the rename dialog's trigger; the rename to
  a taken name goes through the dialog's route.

`make test-js` after the JS change. The rest is verified in the browser: both themes, the keyboard (Tab to the name,
Enter opens the popover, Escape closes it and focus returns to the name, a save keeps focus on the name), a refused name
and the merge offer, the People tab's pencil unchanged, and the × still clearing the person scope.

## Glossary

No change: Results title, Person and the dialog's name are already the glossary's or the UI's words.

## Grilling session

1. **What opens the dialog: the name, a pencil beside it, or a ⋯ menu in the title?** Chosen: the name and its pencil
   as one button. It keeps today's click target (the card says the name is clickable, and complains only of the inline
   field beside the ×), and adds keyboard reach the span lacks. A pencil alone would hide the action behind a hover-only
   icon; a ⋯ menu, the folder's way, adds a menu of one item to a title that shows Hide, Show and Discard as links.
2. **A new dialog, or the People tab's Rename person?** Chosen: reuse it. It is already a popover dialog of one field,
   modelled on Rename folder, with the same validation and the merge offer. A second one would duplicate it.
3. **How does focus return to the title, given `pane`?** Chosen: make `pane` optional; with none, the dialog names no
   return control and `modal.js` returns focus to the opener, found again by its ID after the title reloads (htmx also
   keeps focus on an element of the same ID across the swap). Other options: a `title` value among the panes, which would
   also be accepted by the pane lists and the Merge people modal, and names no pane; or reusing `main`, which would send
   focus to the People tab's pencil when that list shows the Person.
4. **Keep the inline editor anywhere?** Chosen: no; it was the title's alone. Its routes, template, hydrator, listener,
   CSS and the Escape broadcast go, since nothing else uses them.
5. **Does the title's × change?** Chosen: no. With no field beside it, it reads as the way back, as on every other scope.
6. **What does the merge offer do from the title?** Chosen: the same as from the People tab, with no pane: the Merge
   people modal replaces the popover and, on Cancel, returns focus to the popover's opener, the title's name. Merge
   behavior is untouched (another card changes it).
7. **Who sees the button?** Chosen: holders of Edit metadata, as today; others see the plain name (**Controls follow
   Permissions**).
