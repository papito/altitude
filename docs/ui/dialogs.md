# Dialogs, menus, forms and the snackbar

How a dialog opens, submits and closes, and the controls around it. The dialogs of Batch ops are in
[batch-ops.md](batch-ops.md), the events and the htmx rules in [wiring.md](wiring.md). `js/` paths are under
`altitude/static/`, templates under `altitude/views/`.

## Do

- **Open, close and focus a dialog through `js/common/modal.js` alone**, the one owner of the dialog hosts. A request
  opens a host by targeting its content element, and `closeModal()` or `$store.modal.close()` closes it. Never toggle a
  host, set the `modal` store or move the focus into one yourself.
- **Never focus an action that deletes or removes.** A confirmation names no field to focus, so the focus rests on the
  dialog itself (**Where the focus opens**).
- **Check `isModalOpenActive(openId)` before asynchronous work touches a dialog**, and run what follows its close in
  `onModalClosed(openId, callback)`. A slow answer otherwise lands in the dialog that came after.
- **Give a dialog whose success removes its opener a `data-app-dialog-return-focus`** that outlives the change, or the
  focus is lost to the body. After a delete that is the parent folder's ⋯, or the list's Add button.
- **Keep the IDs of triggers and menu panels the same across rebuilds.** Focus returns by ID, and an open popover dialog
  is anchored by it.
- **Declare `hx-sync="drop"` on an operation that must not be sent twice**, and `hx-disable="findAll button"` on its
  form. htmx otherwise queues a press made meanwhile and sends it once the first is refused.
- **Pass `isStale` with the request of a dialog on something the page can change under it** (**A dialog that goes
  stale**).
- **Ask `isStrayPress` (`js/common/stray-press.js`) before a control outside a `modal` fragment destroys something.** A
  dialog opens where its control was, so its Delete can lie under the second click of a double click. Inside a `modal`
  fragment it is asked for you.
- **Put a new overlay that Escape closes into the chain of `js/global.js`**, at its place in the stack. One press closes
  one thing. A component that closes something of its own inside a dialog or a panel handles the key itself, with
  `preventDefault` and `stopPropagation`, or the press also closes what holds it.
- **Never style a menu panel through what holds it.** A descendant rule with an ID outranks
  `.context-menu:popover-open`, so its `display` leaves a closed panel on the screen. Go from child to child, as
  `includes/batch_ops.css` does.
- **Report an outcome with the functions of `js/common/snackbar.js`**, in raw text: no markup, no escaping.
- **Word a confirmation as a question**, what follows from it in the future tense, and give its action a label with no
  count. Change [user-facing-messages.md](user-facing-messages.md) with the words of any dialog or message.

## Adding a dialog

1. **Pick the host.** The popover host for one field, or a small confirmation, tied to the control that asks. The
   general modal for what needs room (a map, a tree, several fields) or confirms something over a whole set.
2. **Write the template**, `htmx/<name>_dialog.scala.html`, whose one root carries `data-app-fragment="modal"`,
   `data-app-modal-title` (in sentence case) and what it needs of the next table. It does not say its host: the
   request's target does. The root is the `<form>` where there are fields. It holds a `.dialog-body`, then the band,
   written by `includes/dialog_actions` and never by hand (**The dialog base**).
3. **Add `x-data` to the root if anything in it uses Alpine**, as the band's Cancel does: the popover host is in no
   component. Where a component of its own is registered is in **Template Layout** (`docs/ui/wiring.md`).
4. **Open it** from a control, in one of the ways below.
5. **Submit** with `hx-target="this"`, `hx-swap="none"` and `hx-json-enc`. With more than one text field and no submit
   button, Return does nothing.
6. **Show a refusal.** The route runs its write in `BaseController.submitting`, which re-renders the same form in place
   with the submitted values and field errors (**Refusals and their statuses**, `docs/requests-and-access.md`).
   - A refused field has the class `error` and its reason in a `div.error` under it. A refusal said in a notice has
     `data-app-refusal`. The script finds the reasons by these two once the dialog is closed, for the snackbar.
   - With several fields, the autofocus selector of that answer names the first refused one.
   - A confirmation with no field says it at the end of its body, and its main action takes the focus and names it by
     `aria-describedby`, as Restore's does.
7. **Announce the success.** An empty 200 closes the dialog and dispatches the event the root declares. A new event
   joins `Const.events`, and its listener in `js/listeners/` updates the page and shows any message. What only the
   server knows goes through `BaseController.dialogSuccessResponse`.

| On the root | Says |
|---|---|
| `data-app-dialog-autofocus-selector` | The control focused first; without it, the dialog |
| `data-app-dialog-select-on-focus="true"` | Its text is selected too, as in Rename |
| `data-app-dialog-return-focus` | The control focused on close; without it, the opener |
| `data-app-success-event`, `data-app-success-detail` and its `-target-attr-*` | What a success announces (**Event Flow**, `docs/ui/wiring.md`) |
| `data-app-failure-event` | The event a refused submit (400 or above) dispatches in place of the snackbar, with `failure` and `close` |
| `data-app-closed-message` | For a success that redirects: what the snackbar says, with an action that goes there, where the dialog was closed meanwhile. The page then stays, as the user may have started something else on it |
| `data-app-dialog-kind` | Wiring beyond the form: a branch of `js/fragments/modal.js` |
| `data-app-dialog-search-again="true"` | It found nothing to act on, so its close runs the search on show again (**Batch op confirmation**, `docs/ui/batch-ops.md`) |

Use the opener that matches where the control is built.

- **Script-built control.** Use an action of `buildContextMenuCtrl` or a button from `buildModalTriggerCtrl`
  (`js/common/context-menu-markup.js`), then call `htmx.process` on its container. The builders set the anchor.
- **Twirl control.** Set `hx-get`, an explicit `hx-swap="innerHTML"` and the host's `hx-target`. For
  `#popoverContent`, give the trigger an ID, `style="anchor-name: --<id>"` and `data-app-dialog-anchor="<id>"`.
- **Direct script call.** Use `htmx.ajax` with the host as the target (**HTMX 4 conventions**, `docs/ui/wiring.md`).
- **Local template.** Use `data-app-open-dialog="#id"` for a `<template>` in the page that holds the modal fragment, as
  Empty Trash does. It works on the main page and the style guide alone. Supply the anchor attributes of a Twirl control
  to open it as a popover.

A dialog opened from the general modal replaces the opener's dialog, so name a return focus that will survive. The server
can return the earlier dialog with fresh data, as it does after actions in
[External folder history](explorer.md#external-folders-in-the-explorer).

## Modals

| Host (`ModalHost`) | Content element | Closed by |
|---|---|---|
| `popover` | `#popoverContent` | An outside click, Tab out of it, Escape, the × |
| `general` | `#modalContent` | Escape, the × |
| `assetDetail` | `#imageDetailModalContent` | The backdrop, Escape, the × (**Detail navigation**, `docs/ui/detail.md`) |
| `curation` | `#curationModalContent` | Escape, its own controls (**Curation modal**, `docs/ui/curation.md`) |

One host is active at a time: an open replaces the active dialog, whatever its host. Between two hosts nothing is active
for one Alpine tick, so ask `isModalActiveOrOpening()` or `isModalOpenActive(openId)`, never the store's `activeHost`.

**Where the focus opens.** On the control the fragment's autofocus selector names, else on the dialog's box: the popover
host, or the general modal's `data-app-dialog-box`. No control holds it, so the key that opened the dialog cannot press
one. Asset detail and Curation place their own.

**Where the focus returns.** To the fragment's return-focus selector, else to the opener, or to what was rebuilt under
its ID. For a menu action the opener is its ⋯ trigger, and for a dialog that replaced a popover dialog, that one's
opener.

**The popover dialog** is a native `<dialog popover="auto">` with no scrim and no focus trap, so the page stays live
under it. The browser owns its visibility: read `:popover-open`, and never bind `x-show` to it.

### The dialog base

Every `modal` fragment has one look, in the MODAL section of `core.css`, whose rules name the two hosts' IDs, never
`.modal-box`, which Asset detail and Curation share. A dialog's own CSS has what is its alone, the text of its body and
the rows inside it.

- **Never space body and band by a margin**, or by a padding of one side: the body's padding alone keeps the room under
  the title and over the band the same. A dialog with no button has a `.dialog-body` and no band.
- **The main action** is the last button of the band, solid, and the one that confirms. Its class, `.primary`, `.warning`
  or `.error`, colors the dialog.
- **Cancel** is written only beside a main action, and CSS hides it in the popover dialog. A dialog that confirms nothing
  passes its buttons alone, as `others`.
- **Only the row that closes the dialog is its band**: the `.actions` that is a child of the root. A row inside a section
  stays inline in the body, as a Removal hold's does.
- A dialog that needs more room sets `--modal-content-width` on `#modalContent:has(#<its id>)` in its own CSS.

### A dialog that goes stale

The options of `htmx.ajax` take `isStale`, which answers whether what the dialog was asked for has changed since. It is
asked as the answer lands: a stale one opens nothing and calls `onStale`, and any other calls `onOpen` as the dialog
opens. It is then asked for as long as the dialog is open, and a stale dialog closes with a warning. This second check
is an Alpine effect: `isStale` must read every store it decides by on every call, or a change of the one it skipped goes
unseen (`openWhileOnShow`, `js/assets/batch-op.js`). An `onFailure` option takes a refused open's failure in place of
the snackbar.

### What a dialog submits

`js/fragments/dialog-operations.js` runs every operation of a `modal` fragment. An author has to allow for:

- The success event is dispatched also where the dialog has closed or been replaced by then, so its listener never
  counts on the dialog.
- `BaseController.dialogOutcomeResponse` is for an operation that was done and left something to read, such as a removal
  that kept some files. The event is dispatched, and the answer takes the form's place in the open dialog. With the
  dialog closed by then only the event is left, so its detail has to say the main thing.
- Any other refusal, or a request that never completed, is reported, and the dialog stays open to be sent again.

## Explorer action dialogs

The server's rules are **An add in Triage or in Browse**, **Adoption** and **Who lists them** (`docs/organizing.md`). The
page's half:

- Send `context.viewVals()` from every control whose dialog can add a folder, a Location or a Category, the
  **Move to folder dialog** of picked assets too.
- Send `context.triagedVals()` from every control whose dialog lists folders, Locations or Categories. "Show triaged
  items" flips after a control is built, so pass them as `liveVals`, a function that is read as the request is made, and
  never in `vals`.
- A form over a whole search has neither field: the search it carries says both.
- The listener of an add's event says an adoption in the snackbar (`adoptedNames` for folders, `adopted` and `name` for a
  Location or Category), and of a Location that it kept its own pin and Category.
- The look of Add folder's compact fields is its own. Copy it to no other dialog.

## New library dialog

`htmx/new_library_dialog` answers an `HX-Redirect` in place of a success event (**Libraries**,
`docs/requests-and-access.md`). Where the server has an Object store, it asks for the Storage by the field that Setup has
too (`includes/storage_field`). Preselect nothing there, as the choice is for good. A create on an Object store waits for
the check of it, up to half a minute, and the dialog can be closed meanwhile (`data-app-closed-message`).

## Inline dialogs

An inline dialog lives in a menu's panel and submits nothing: each control applies at once. View settings is the only one
(`data-app-fragment="inline-dialog"`, `js/fragments/inline-dialog.js`). Its control is built once, into
`#viewSettingsActions`, which is `hx-preserve`, so that the open panel survives the search that "Show triaged items" runs
(**Nav refresh**, `docs/ui/pages.md`).

## Context menus

A menu is a trigger with `popovertarget` and a `popover="auto"` panel (`.context-menu`), run by the `contextMenu`
component (`js/alpine/components/context-menu.js`). The browser owns its visibility and keeps one open at a time.
Opening one sends no request.

A menu is placed by script (`js/common/anchored-panel.js`) and never follows its trigger: it closes as focus leaves it
and on a scroll or resize. Whatever hides a trigger first closes its menu with `closeOpenContextMenu({ within })`, as a
collapsing folder does. A panel that has to follow its trigger uses CSS anchor positioning.

The markup is built twice, by `js/common/context-menu-markup.js` in the browser and by `includes/menu_ctrl` on the
server. Change both together.

- **Built in the browser** (`buildContextMenuCtrl`), a panel holds action buttons alone, never a form or a dialog host.
  An action requests its dialog, or has a `run`, which must close the menu itself.
- Disable an action that can do nothing now (`isDisabled`, asked each time the menu opens), and do not leave it out, so
  that it keeps its place. One that the account may not use is left out (**Controls follow Permissions**,
  `docs/ui/pages.md`).
- A folder's Search here follows no Permission, since anyone who sees the Library can search. It opens the advanced
  search panel with the folder chosen, and searches nothing by itself.
- A draggable row leaves its menu out of the drag (`ignoreFrom` in `js/dragdrop/folders.js`).
- **Rendered by the server**, an action that dispatches an event in place of a request calls `handleActionClick($event)`
  first. That closes the menu and puts the focus on the trigger, where a dialog the event asks for then returns it.
- A trigger in words takes no `label`, which would be read in place of them, ends with a `.menu-caret`, and repeats words
  that a narrow pane hides in its `title`.

### Choice menus

A choice menu picks one of several values. The server renders a `data-choice-menu="<name>"` host, and
`buildChoiceMenuCtrl`, whose comment has the variants, turns it into the control on every hydrated root.

- End the host's ID in `Host`. The trigger's and the panel's come from it: `sortMenuHost` gives `sortMenuBtn` and
  `sortMenu`.
- An option is a search trigger, a link, or a button that a script takes. The server marks the one in effect
  `aria-checked="true"`. After an `hr` come actions, each with its own `hx-get` into `#popoverContent`.
- The results come back with a new control, so a pick that searches never updates the trigger, and a failed search
  leaves the old choice on it. A pick that a script applies has to check the option and renew the trigger itself, as
  `js/common/dock.js` does.
- Give a `.glyph` `width` and `height` attributes: an SVG that no style reaches is drawn 300 by 150.

## Forms

The FORMS section of `core.css` gives every text-like field one style, but on the setup screen
(`htmx/setup_form.css`) and in the nav. It has no specificity (`:where()`), so a page's own rule wins.

- **A field in error** has the class `error`, and its reason is a `div.error` under it, inside the form. An error with a
  way out puts an `.action-button.small` after the message, as Rename person's merge offer does. Write a reason that
  carries an instant through `includes/error_words`, which shows it as a day in the viewer's zone.
- A one-field dialog whose title names the field shows no label and gives the field an `aria-label`.
- **On or off** is a `.switch`: a `button[role="switch"]` before its `<label for>`, whose click flips it with no script,
  with `aria-checked` bound by Alpine. In a form that is submitted, a hidden input carries its value. The Change
  combobox's "This face only" differs, since the focus must stay in its input (**Detail panel**, `docs/ui/detail.md`).
- A field inside a box with an icon or chips draws the edge and ring on the box (**Keyboard focus**,
  `docs/ui/themes.md`).

## Snackbar

The comment of `js/common/snackbar.js` has the order of the messages, their timers and how a repeat is counted.

- `showSuccessSnackBar` is for a completed action, `showInfoSnackBar` for one that has only begun or is still to come,
  `showWarningSnackBar` for one that applied in part or ran into a conflict, and `showErrorSnackBar` for a failure, which
  stays until dismissed.
- Any but an information may carry one action, `{ label, run }`, with `isUndo` for an Undo, which the Undo shortcut
  presses. The page may have changed by the press, so `run` looks up its elements again.
- A server's message about work still to come, such as Scan now's, has `pending` in its success detail and shows as
  information.
- The box is in the top layer. What enters that layer after it covers it, and `raiseSnackbar()` puts it on top again, as
  on entering fullscreen.
- On the main page a message covers the Background tasks' line (**On the page**, `docs/progress.md`).
- A click on a message is an outside click to the popover dialog, so it closes one that is open.
- Screen readers hear messages through hidden live regions (`data-app-snackbar-announcer`), never through the box.
  `x-trap.inert` hides all that is outside the active modal host, so a new trapped host needs a pair of its own, a
  `role="status"` and a `role="alert"` side by side, and a place in `trappedHosts` (`js/common/modal.js`).
  `announcePolitely` is for what is heard without a snackbar.
