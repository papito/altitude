# Dialogs, menus, forms and the snackbar

How a dialog opens, submits and closes, and the controls around it: the ⋯ and choice menus, form fields, and the
messages that say what came of an action. Read it before adding or changing any of them. The dialogs of Batch ops are in
[batch-ops.md](batch-ops.md), the events and the htmx rules in [wiring.md](wiring.md). Paths such as
`js/common/modal.js` are under `altitude/static/`, and templates under `altitude/views/`.

## Do

- **Open, close and focus a dialog through `js/common/modal.js` alone**, the one owner of the dialog hosts. A request
  opens a host by targeting its content element, and `closeModal()` or `$store.modal.close()` closes it. Never toggle a
  host, set the `modal` store or move the focus into one yourself.
- **Never focus an action that deletes or removes.** A confirmation names no field to focus, so the focus rests on the
  dialog itself (**Where the focus opens**).
- **Check `isModalOpenActive(openId)` before asynchronous work touches a dialog**, and run what follows its close in
  `onModalClosed(openId, callback)`. A slow answer otherwise lands in the dialog that came after.
- **Give a dialog whose success removes its opener a `data-app-dialog-return-focus`** that outlives the change, or the
  focus is lost to the body.
- **Keep the IDs of triggers and menu panels the same across rebuilds.** Focus returns by ID, and an open popover dialog
  is anchored by it.
- **Declare `hx-sync="drop"` on an operation that must not be sent twice**, and `hx-disable="findAll button"` on its
  form. htmx otherwise queues a press made meanwhile and sends it once the first is refused.
- **Pass `isStale` with the request of a dialog on something the page can change under it**, as every dialog on the
  Selection does (**A dialog that goes stale**).
- **Ask `isStrayPress` before a control outside a `modal` fragment destroys something.** Inside one it is asked for you
  (**Presses not made for the dialog**).
- **Put a new overlay that Escape closes into the chain of `js/global.js`**, at its place in the stack
  (**What Escape closes**).
- **Never style a menu panel through what holds it.** A descendant rule with an ID outranks
  `.context-menu:popover-open`, so its `display` leaves a closed panel on the screen. Go from child to child, as
  `includes/batch_ops.css` does.
- **Report an outcome with the functions of `js/common/snackbar.js`**, in raw text: no markup, no escaping. Its words go
  in [user-facing-messages.md](user-facing-messages.md).
- Never use `hx-confirm`. A confirmation is a dialog.
- **Word a confirmation as a question**, what follows from it in the future tense, and give its action a label with no
  count. A change to a dialog's words changes [user-facing-messages.md](user-facing-messages.md) with them.

## Adding a dialog

1. **Pick the host.** The popover host for one field, or a small confirmation, tied to the control that asks. The
   general modal for what needs room (a map, a tree, several fields) or confirms something over a whole set.
2. **Write the template**, `htmx/<name>_dialog.scala.html`, whose one root carries `data-app-fragment="modal"`,
   `data-app-modal-title` and what it needs of the next table. The title is shown as written, in sentence case, so a
   name in it keeps its own letters ("Restore Old drive"). The template does not say its host: the request's target
   does. The root is the `<form>` where there are fields. It holds a `.dialog-body`, then the band, written by
   `includes/dialog_actions` and never by hand (**The dialog base**).
3. **Add `x-data` to the root if anything in it uses Alpine**, as the band's Cancel does: the popover host is in no
   component. A component of its own joins `js/alpine/components/index.js`. For the Import, Users, Custom fields and
   settings pages it is registered in the page's script, before `startNavPage()`.
4. **Open it** from a control, in one of the ways below.
5. **Submit** with `hx-target="this"`, `hx-swap="none"` and `hx-json-enc`. Return submits a form through its submit
   button, the main action; with more than one text field and no such button it does nothing.
6. **Show a refusal.** The route runs its write in `BaseController.submitting`, which re-renders the same form in place
   with the submitted values and field errors (**Refusals and their statuses**, `docs/requests-and-access.md`). A
   refused field has the class `error` and its reason in a `div.error` under it. Keep that class: with the dialog closed by then, the script
   reads the reasons out of those elements for the snackbar. With several fields, the autofocus selector of that answer
   names the first refused one, as Add folder's and the Watch folder form's do. A confirmation with no field says it at
   the end of its body, right over its band, and its main action takes the focus and names it by `aria-describedby`, as
   Restore's does. A refusal said in a notice, as of Purge now, has `data-app-refusal` on it, by which the script finds
   it too.
7. **Announce the success.** An empty 200 closes the dialog and dispatches the event the root declares. A new event
   joins `Const.events`, and the template names its string. Its listener in `js/listeners/` updates the page and shows
   any message. What only the server knows goes through `BaseController.dialogSuccessResponse`, merged over the declared
   detail.
8. **Update the existing specimen when a shared primitive's markup changes** (**Style guide**, `docs/ui/themes.md`).

| On the root | Says |
|---|---|
| `data-app-dialog-autofocus-selector` | The control focused first; without it, the dialog |
| `data-app-dialog-select-on-focus="true"` | Its text is selected too, as in Rename |
| `data-app-dialog-return-focus` | The control focused on close; without it, the opener |
| `data-app-success-event`, `data-app-success-detail` and its `-target-attr-*` | What a success announces (**Event Flow**, `docs/ui/wiring.md`) |
| `data-app-failure-event` | The event a refused submit (400 or above) dispatches in place of the snackbar. A submit with no answer still goes to the snackbar (**What a dialog submits**) |
| `data-app-closed-message` | For a success that redirects: what the snackbar says, with an "Open" that goes there, where the dialog was closed meanwhile. The page then stays, as the user may have started something else on it |
| `data-app-dialog-kind` | Wiring beyond the form: a branch of `js/fragments/modal.js` |
| `data-app-dialog-search-again="true"` | It found nothing to act on, so its close runs the search on show again (**Batch op confirmation**, `docs/ui/batch-ops.md`) |

Use the opener that matches where the control is built.

- **Script-built control.** Use an action of `buildContextMenuCtrl` or a button from `buildModalTriggerCtrl`, then
  call `htmx.process` on its container. The builders set the anchor.
- **Twirl control.** Set `hx-get`, an explicit `hx-swap="innerHTML"` and the host's `hx-target`. For
  `#popoverContent`, give the trigger an ID, `style="anchor-name: --<id>"` and `data-app-dialog-anchor="<id>"`.
- **Direct script call.** Use `htmx.ajax` with the host as the target. For POST or PUT, name a
  [source](wiring.md#htmx-4-conventions).
- **Local template.** Use `data-app-open-dialog="#id"` for a page-owned `<template>` containing the modal
  fragment, as in Empty Trash. This opener needs the full app wiring used by the main page and the style guide. Supply the same anchor attributes
  as a Twirl control to open it as a popover.

A dialog opened from the general modal replaces the opener's dialog. Set an explicit return-focus selector
for a control that will survive. The server can return the earlier dialog with fresh data, as it does after
actions in [External folder history](explorer.md#external-folders-in-the-explorer).

## Modals

| Host (`ModalHost`) | Content element | Closed by |
|---|---|---|
| `popover` | `#popoverContent` | An outside click, Tab out of it, Escape, the × |
| `general` | `#modalContent` | Escape, the × |
| `assetDetail` | `#imageDetailModalContent` | The backdrop, Escape, the × (**Detail navigation**, `docs/ui/detail.md`) |
| `curation` | `#curationModalContent` | Escape, its own controls (**Curation modal**, `docs/ui/curation.md`) |

One host is active at a time: an open replaces the active dialog, whatever its host, and closes an open menu first.
Between two hosts nothing is active for one Alpine tick, so ask `isModalActiveOrOpening()` or
`isModalOpenActive(openId)`, never the store's `activeHost`.

**A dialog opens at its top.** The hosts and their content elements outlive their dialogs, so `modal.js` scrolls both
to the top as a new one opens: else a long one would open where the one before was left, its beginning out of sight.
A form that comes back refused keeps its place.

**Where the focus opens.** On the control the fragment's autofocus selector names, else on the dialog's box: the
popover host, or the general modal's `data-app-dialog-box`, which is inside its focus trap. No control holds it, so the
key that opened the dialog cannot press one, a screen reader announces the title, and the first Tab reaches the first
control. The box draws no ring (**Keyboard focus**, `docs/ui/themes.md`). Asset detail and Curation place their own.

**Where the focus returns.** To the fragment's return-focus selector, else to the control that was focused when the open
was requested. Where the open takes that control away, what it stands for gets the focus: a menu action's ⋯ trigger, or
what a replaced popover dialog would have returned to. A control that was rebuilt meanwhile is found again by its ID.
It returns with no ring where a pointer opened the dialog, also after keys pressed in it (**Keyboard focus**,
`docs/ui/themes.md`).

**The popover dialog** is a native `<dialog popover="auto">` with no scrim and no focus trap, so the page stays live
under it. The browser owns its visibility: read `:popover-open`, and never bind `x-show` to it. CSS places it by the
trigger's anchor name, so a rebuilt trigger of the same ID anchors it again with no script.

### The dialog base

Every `modal` fragment in the general modal and the popover dialog has one look, in the MODAL section of `core.css`. Its
rules name the two hosts' IDs, never `.modal-box`, which Asset detail and Curation share: they, the Edit panel's
"Unsaved changes", the advanced search panel and View settings keep their own. A dialog's own CSS has what is its
alone, the text of its body and the rows inside it.

- **The root** holds a `.dialog-body`, then the dialog's **band**, the row of its buttons at the bottom, which
  `includes/dialog_actions` writes. The last of them is the **main action**, the one that confirms. Never space body
  and band by a margin, or by a padding of one side: the body's padding alone keeps the room under the title and over
  the band the same. A dialog with no button has a `.dialog-body` and no band.
- **The color** is the main action's: `.primary` the accent, `.warning` and `.error` their colors, set in CSS alone. It
  draws the dotted line under the title and tints the band. A dialog with no band, or whose main action has no color,
  takes the accent.
- **The band** runs from edge to edge, its buttons in even shares, each label on one line. Where they do not fit side by
  side, the main action goes under the rest. The main action is on the right and solid, a `.warning` or `.error` one
  too, where elsewhere such a button is a tint.
- **Cancel** comes first, the other buttons after it, and only beside a main action. The popover dialog hides it, as
  its ×, Escape and an outside click close it, so no template says its host. A dialog that confirms nothing passes its
  buttons alone, a band of plain buttons in the accent, as Account info and the External folder dialog do.
- **Only the row that closes the dialog is its band**: the `.actions` that is the root's last child. A row inside a
  section stays inline in the body, as a Removal hold's does.
- **The general modal** has the frame of the **Batch op confirmation** (`docs/ui/batch-ops.md`): 28rem of content
  padded by `--space-8`, a 2.75rem title bar, a floating surface, a darker page under it. A dialog that needs more
  room sets `--modal-content-width` on `#modalContent:has(#<its id>)` in its own CSS. The popover dialog stays compact,
  its body `--popover-form-width` wide and padded by `--space-6`. Both have the large title.

### A dialog that goes stale

The options of `htmx.ajax` take `isStale`, which answers whether what the dialog was asked for has changed since. It is
asked as the answer lands, which then opens nothing and calls `onStale`, and for as long as the dialog is open, which
then closes with a warning. The second is an Alpine effect: `isStale` must read every store it decides by on every call,
or a change of the one it skipped goes unseen (`openWhileOnShow`, `js/assets/batch-op.js`). An `onFailure` option takes
a refused open's failure in place of the snackbar.

### What Escape closes

One press closes one thing, the topmost, in the order that the header of `js/global.js` has.

A component that closes something of its own inside a dialog or panel handles the key itself, with `preventDefault` and
`stopPropagation`, as `js/alpine/components/filter-combobox.js` and `date-range.js` do. Otherwise the press also closes
what holds it.

### What a dialog submits

`js/fragments/dialog-operations.js` runs every operation of a `modal` fragment, and its comments have the steps. What an
author has to allow for:

- The success event is dispatched also where the dialog has closed or been replaced by then, so its listener never
  counts on the dialog.
- `BaseController.dialogOutcomeResponse` is for an operation that was done and left something to read, such as a removal
  that kept some files. The event is dispatched, and the answer takes the form's place in the open dialog. With the
  dialog closed by then only the event is left, so its detail has to say the main thing.
- Any other refusal, or a request that never completed, goes to the snackbar. The dialog stays open and can be sent
  again. Where the fragment declares `data-app-failure-event`, a refusal (400 or above) goes to that event instead,
  whose listener reports it: its detail has the `failure` and a `close` that closes the dialog only if it is still the
  active one. A request that never completed still goes to the snackbar.
- The dialog modules run under Node in `make test-js`, so what they import may touch, as it loads, only the browser
  globals of `scripts/test-js/stand-ins.mjs`.

### Presses not made for the dialog

A dialog opens where the control was that asked for it, so its Delete can lie under the second click of the double click
that opened it. `isStrayPress` (`js/common/stray-press.js`) tells a later click of a double click, and any press in the
first half second that the dialog is on show, but for Return in a field. The repeats of a held Enter are dropped too
(`js/common/held-key.js`). Both hold for every `modal` fragment, so a new dialog that deletes something needs nothing
for them. The Edit panel's warning is no fragment, and asks `isStrayPress` for its Discard.

A field that records a press, as Change shortcut's does (`js/alpine/components/shortcut-editor.js`), takes every key
but Esc and Tab, with `preventDefault` and `stopPropagation`, so the page's own shortcuts never see the press. Return
there saves, while Save is enabled, and Backspace clears the press: neither can be recorded.

## Explorer action dialogs

The folder, album, Location and category dialogs are popover dialogs of one field at most. Only Add folder can have
more, and Add location is a general modal, with room for its map.

| Dialog | Focused first | Focus returns to |
|---|---|---|
| Add | The name field | Its opener |
| Rename | The name field, its text selected | The row's ⋯ |
| Move | The category select | The row's ⋯ |
| Delete | The dialog | What outlives the row: the parent folder's ⋯, or the list's Add button |

- **The view goes with an add.** The controls of the Add folder, Add location and Add category dialogs send
  `context.viewVals()`, and the form carries the view back in a hidden field (`includes/view_field`), which the route
  hands to the template of a refused form too. Triage's view alone makes what is added triaged
  (**Triaged folders and Locations**, `docs/organizing.md`). The **Move to folder dialog** of picked assets does the
  same, since it can make a folder.
- **Triaged rows are offered where triaged assets are in scope.** A dialog that lists Categories, Locations or folders
  gets `context.triagedVals()` with its request, and its form carries them back (`includes/triaged_field`). "Show
  triaged items" flips after a control is built, so pass them as `liveVals`, a function that is read as the request is
  made, and never in `vals`. The explorer's own lists send the same, so both offer the same rows.
- A form over a whole search has neither field: the search it carries says both.
- **An add can adopt.** In Browse, an add under the name of a Triaged folder, or of a Triaged Location of the same kind,
  adds nothing and takes that row into Browse. It is a success, and its detail says so on every add: `adoptedNames` for
  folders, `adopted` and `name` for a Location or Category. The listener of the event says it in the snackbar, and of a
  Location that it kept its own pin and Category, whatever the form asked for.

**Add folder** (`htmx/add_folder_dialog`, `js/alpine/components/add-folder-dialog.js`) adds up to five folders to one
parent, all or none (**Several folders at once**, `docs/organizing.md`). It opens with one field and the link "Add
multiple", which gives way for good to the other fields, as its title and its main action turn from "Add folder" to
"Add folders". Its compact fields, and a refused field with no fill, are its own look, which no other dialog copies.

## New library dialog

`htmx/new_library_dialog` is the Library menu's "New library…", for an Admin or an account with the Create Libraries
flag. Its name field sets no `minlength` or `maxlength`: the name rule counts with the spaces collapsed, which the
browser cannot, so every error is the server's. A created Library answers an `HX-Redirect` in place of a success event
(**Libraries**, `docs/requests-and-access.md`).

The dialog asks for the Library's Features too (`includes/feature_fields`). They open as the Defaults have them. An account
that is no Admin cannot change them later.

Where the server has an Object store, the dialog also asks for the Storage, by the field that Setup has too
(`includes/storage_field`). Nothing is chosen for the user, as the choice is for good. A create on an Object store waits
for the check of it (**Libraries**, `docs/requests-and-access.md`): about a second, or half a minute where nothing
answers. The dialog can be closed meanwhile (`data-app-closed-message`).

## Inline dialogs

An inline dialog lives in a menu's panel and submits nothing: each control applies at once, and no operation lifecycle
runs. View settings is the only one (`data-app-fragment="inline-dialog"`, `js/fragments/inline-dialog.js`). The advanced
search panel is no fragment kind (**Advanced search panel**, `docs/ui/search-panel.md`).

`buildDialogTriggerCtrl` builds its control once, into `#viewSettingsActions`, which is `hx-preserve`: flipping "Show
triaged items" runs a search, and the open panel moves into the new results. How a move keeps a popover open is under
**Nav refresh** (`docs/ui/pages.md`). An empty grid has no toolbar, so the control and its open panel go, and the next
toolbar gets a new one.

## Context menus

A menu is a trigger with `popovertarget` and a `popover="auto"` panel (`.context-menu`), run by the `contextMenu`
component (`js/alpine/components/context-menu.js`). The browser owns its visibility and keeps one open at a time.
Opening one sends no request.

Unlike the popover dialog, a menu is placed by script (`placeAnchoredPanel`) and never follows its trigger: it closes as
focus leaves it and on a scroll or resize. So whatever hides a trigger first closes its menu with
`closeOpenContextMenu({ within })`, as a collapsing folder or category does.

**Built in the browser** by `buildContextMenuCtrl`: the ⋯ of folders, albums and Locations.

- A panel holds action buttons alone, never a form or a dialog host.
- An action requests its dialog into the popover host, or the general modal with `host: ModalHost.general`. One with
  `run` runs a script, which must close the menu itself.
- An action that can do nothing now is disabled, not left out, so it keeps its place. `isDisabled` is a function asked
  each time the menu opens, so what changes its answer needs to know nothing of menus.
- A folder's Search here is a `run`: it opens the advanced search panel with the folder chosen, and searches nothing
  until its Search is pressed. It follows no Permission, since anyone who sees the Library can search.
- A draggable row leaves its menu out of the drag (`ignoreFrom` in `js/dragdrop/folders.js`).

**Rendered by the server** with `includes/menu_ctrl`, the same markup: the menus of account and Watch folder cards, and
the Batch ops' Move to and Tools menus.

- A trigger in words takes no `label`, which would be read in place of them, and ends with a `.menu-caret`. One whose words a
  narrow pane hides repeats them in its `title`.
- An action that dispatches an event in place of a request calls `handleActionClick($event)` first. That closes the menu
  and puts the focus on the trigger, where a dialog the event asks for then returns it.

### Choice menus

A choice menu picks one of several values. The server renders a `data-choice-menu="<name>"` host, and
`buildChoiceMenuCtrl`, whose comment has the variants, turns it into the control on every hydrated root.

- The host's ID ends in `Host`. The trigger's and the panel's come from it: `sortMenuHost` gives `sortMenuBtn` and
  `sortMenu`.
- An option is a search trigger, a link, or a button that a script takes. The server marks the one in effect
  `aria-checked="true"`.
- After an `hr` come actions, each with its own `hx-get` into `#popoverContent`. The build anchors their dialogs to the
  trigger.
- The results come back with a new control, so a pick that searches never updates the trigger, and a failed search
  leaves the old choice on it. A pick that a script applies has to check the option and renew the trigger itself, as
  `js/common/dock.js` does for the two Dock side menus.
- A compact one shows the option's `.glyph` alone. Give the glyph `width` and `height` attributes: an SVG that no style
  reaches is drawn 300 by 150.
- A nav-entry one is a whole entry of the nav, as Settings is: its icon, the menu's name as the entry's `.label`, which
  a narrow window hides, the choice only where one is checked, and the caret. If an option has a mark
  (`data-app-attention`), as Backup can, the entry shows it too.

## Forms

The FORMS section of `core.css` gives every text-like field one style on every page but the setup screen, whose look is
`htmx/setup_form.css`'s alone, and the nav. It has no specificity (`:where()`), so a page's own rule wins.

- **A field in error** has the class `error`, and its reason is a `div.error` under it, inside the form. An error with a
  way out puts an `.action-button.small` after the message, as Rename person's merge offer does. A reason
  that carries an instant, as the server writes one (`Instant.toString`), shows it as a day in the viewer's zone
  through `includes/error_words`, as the Watch folder and External folder forms' refusal of a deleted External folder's path
  does.
- **Labels and legends** in either dialog host are small caps, except labels that wrap their input. A one-field dialog
  whose title names the field shows no label and gives the field an `aria-label`.
- **Widths**: a field keeps the width its page gives it, but in a popover dialog it fills the form's body, which is
  `--popover-form-width` wide.
- **On or off** is a `.switch`: a `button[role="switch"]` before its `<label for>`, whose click flips it with no script,
  with `aria-checked` bound by Alpine. In a form that is submitted, a hidden input carries its value. The Change
  combobox's "This face only" differs, since the focus must stay in its input (**Detail panel**, `docs/ui/detail.md`).
- **A select** is for a form alone. A choice outside one is a choice menu.
- A field inside a box with an icon or chips draws the edge and ring on the box (**Advanced search panel**,
  `docs/ui/search-panel.md`; **Move to folder dialog**, `docs/ui/batch-ops.md`).

## Snackbar

Messages show one at a time in the lower left corner of the footer, at its full height and at most
`--snackbar-max-width` wide. `showSuccessSnackBar` is for a completed action, `showInfoSnackBar` for one that has only
begun or is still to come, `showWarningSnackBar` for one that applied in part or ran into a conflict, and
`showErrorSnackBar` for a failure, which goes ahead of the others and stays until dismissed. The module's comment has the
order, the timers and how a repeat is counted.

- A success, a warning or an error may carry one action, `{ label, run }`, with `isUndo` for an Undo. It runs once and
  dismisses the message. A success or a warning with one stays longer than others. A message with an action is never
  counted with an equal one, so each keeps its own Undo. The page may have changed by then, so `run` looks up its elements
  again. The Undo shortcut presses only an `isUndo` action, and only on the message on show, whose button names the keys
  in its tooltip (`pressUndoOnShow`).
- **A server's message about work still to come**, such as Scan now's, has `pending` in its success detail and shows as
  information.
- Text is cut after two lines. The More button, which reads the number of waiting messages if there are any, opens a list
  of all messages in full.
- The box is in the top layer, above the modal hosts, on every page with `html_common`, whatever its footer holds. What
  enters that layer after the box covers it, and `raiseSnackbar()` puts it on top again, as on entering fullscreen.
- On the main page a message covers the Background tasks' line (**On the page**, `docs/progress.md`), and the Batch ops keep
  clear of its room (**Batch ops**, `docs/ui/batch-ops.md`).
- Dismissing the last message returns the focus to where it was before the box took it.
- A click on a message is an outside click to the popover dialog, so it closes one that is open.
- Screen readers hear messages through hidden live regions (`data-app-snackbar-announcer`), never through the box.
  `x-trap.inert` hides all that is outside the active modal host, so each trapped host holds a pair of its own, a
  `role="status"` and a `role="alert"` side by side. A new trapped host needs its pair, and a place in `trappedHosts`
  (`modal.js`).
- `announcePolitely` is for what is heard without a snackbar, such as what Select all selected.
