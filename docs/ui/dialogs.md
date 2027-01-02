# Dialogs, menus, forms and the snackbar

Batch op dialogs are in [batch-ops.md](batch-ops.md). `js/` paths are under `altitude/static/`, templates under
`altitude/views/`.

## Do

- **Open, close and focus a dialog through `js/common/modal.js` alone.** A request opens a host by targeting its content
  element (**Modals**), and `closeModal()` or `$store.modal.close()` closes it. Never toggle a host, set the `modal` store
  or place the opening focus yourself.
- **Never focus an action that deletes or removes.** A confirmation names no autofocus selector, so the focus rests on
  the dialog itself (**Where the focus opens**).
- **Check `isModalOpenActive(openId)` before asynchronous work touches a dialog**, and run what follows its close in
  `onModalClosed(openId, callback)`. A slow answer otherwise lands in the next dialog.
- **Set `data-app-dialog-return-focus` to something that survives** where the opener will not, or the focus is lost to the
  body: a success can remove the opener (after a delete, name the parent folder's ⋯ or the list's Add button).
- **Keep the IDs of triggers and menu panels the same across rebuilds.** Focus returns by ID, and an open popover dialog
  is anchored by it.
- **Give a submit that must not be sent twice `hx-sync="drop"`**, and its form `hx-disable="findAll button"`. htmx
  otherwise queues a second press and sends it once the first is refused.
- **Pass `isStale` to `htmx.ajax` for a dialog on something the page can change under it.** A stale answer opens nothing
  and calls `onStale`; one that opens calls `onOpen`. While the dialog is open, an Alpine watch keeps calling `isStale`,
  and closes a stale dialog with a warning. So `isStale` must read every store it decides by on every call, or a change of
  a skipped one goes unseen (`openWhileOnShow`, `js/assets/batch-op.js`).
- **Ask `isStrayPress` (`js/common/stray-press.js`) before a control outside a `modal` fragment destroys something.** A
  dialog opens where its control was, so its Delete can lie under the second click of a double click. Inside a `modal`
  fragment it is asked for you.
- **Add a new overlay that Escape closes to the chain in `js/global.js`**, at its place in the stack: one press closes one
  thing. A component that closes something of its own inside a dialog or a panel handles the key itself, with
  `preventDefault` and `stopPropagation`.
- **Never style a menu panel through what holds it.** A descendant rule with an ID outranks
  `.context-menu:popover-open`, so its `display` leaves a closed panel on the screen. Go from child to child, as
  `includes/batch_ops.css` does.
- **Report an outcome with `js/common/snackbar.js`**, in raw text: no markup, no escaping.
- **Word a confirmation as a question**, what follows from it in the future tense, and give its action a label with no
  count. Change [user-facing-messages.md](user-facing-messages.md) with the words of any dialog or message.

## Adding a dialog

1. **Pick the host.** The popover for one field or a small confirmation, tied to the control that asks. The general modal
   for what needs room (a map, a tree, several fields) or confirms something over a whole set.
2. **Write `htmx/<name>_dialog.scala.html`.** One root (the `<form>` where there are fields) with
   `data-app-fragment="modal"` and `data-app-modal-title` (in sentence case). The request's target picks the host, not the
   template. Inside are a `.dialog-body`, then the band from `includes/dialog_actions`, never written by hand (**The
   dialog base**).
3. **Add `x-data` to the root if anything in it uses Alpine**, as the band's Cancel does: the popover host is in no
   component. For a component of your own, see **Template Layout** (`docs/ui/wiring.md`).
4. **Open it** (below).
5. **Submit** with `hx-target="this"`, `hx-swap="none"` and `hx-json-enc`. `js/fragments/dialog-operations.js` runs it.
6. **Show a refusal.** The route runs its write in `BaseController.submitting`, which re-renders the form in place
   (**Refusals and their statuses**, `docs/requests-and-access.md`).
   - A refused field has the class `error` and its reason in a `div.error` under it. A refusal said in a notice has
     `data-app-refusal`. If the dialog was closed meanwhile, the script finds the snackbar's words by these two.
   - With several fields, that answer's autofocus selector names the first refused one.
   - A confirmation with no field says the reason at the end of its body. Its main action takes the focus and names the
     reason by `aria-describedby`, as Restore's does.
7. **Announce the success.** An empty 200 closes the dialog and dispatches the root's `data-app-success-event` (**Do**,
   `docs/ui/wiring.md`).
   - The event fires even if the dialog has closed or been replaced, so its listener never counts on the dialog.
   - What only the server knows goes in `BaseController.dialogSuccessResponse`.
   - An operation that was done but leaves something to read, such as a removal that kept some files, answers
     `dialogOutcomeResponse`: the event fires and the answer replaces the form. A closed dialog shows none of it, so the
     event's detail has to say the main thing.
   - A submit that redirects declares `data-app-closed-message`: if the dialog is closed before the answer, the page stays
     and the snackbar says it, with Open.

The other `data-app-*` attributes of the root are read by `js/fragments/modal.js` and
`js/fragments/dialog-operations.js`.

Open it according to where the control is built:

- **In a script:** a `buildContextMenuCtrl` action or a `buildModalTriggerCtrl` button
  (`js/common/context-menu-markup.js`), then `htmx.process` on its container. The builders set the anchor.
- **In Twirl:** `hx-get`, `hx-swap="innerHTML"` and the host's `hx-target`. For `#popoverContent`, also give the trigger
  an ID, `style="anchor-name: --<id>"` and `data-app-dialog-anchor="<id>"`.
- **By a script call:** `htmx.ajax` with the host as the target (**HTMX 4 conventions**, `docs/ui/wiring.md`). Its
  `onFailure` option takes a refused open's failure in place of the snackbar.
- **From a `<template>` in the page:** `data-app-open-dialog="#id"`, as Empty Trash does (the main page and the style
  guide only). Add the anchor attributes of a Twirl control to open it as a popover.

## Modals

| Host (`ModalHost`) | Content element | Closed by |
|---|---|---|
| `popover` | `#popoverContent` | An outside click, Tab out of it, Escape, the × |
| `general` | `#modalContent` | Escape, the × |
| `assetDetail` | `#imageDetailModalContent` | The backdrop, Escape, the × (**Detail navigation**, `docs/ui/detail.md`) |
| `curation` | `#curationModalContent` | Escape, its own controls (**Curation modal**, `docs/ui/curation.md`) |

- **One host is active at a time:** an open replaces the active dialog, whatever its host. Between two hosts nothing is
  active for one Alpine tick, so ask `isModalActiveOrOpening()` or `isModalOpenActive(openId)`, not the store's
  `activeHost`.
- **Where the focus opens.** On the control that the root's `data-app-dialog-autofocus-selector` names, else on the
  dialog's box (the popover host, or the general modal's `data-app-dialog-box`), so that the key that opened the dialog
  cannot press anything. Asset detail and Curation place their own.
- **Where the focus returns.** To the return-focus selector, else to the opener or what was rebuilt under its ID. A menu
  action's opener is its ⋯ trigger. A dialog opened from inside another returns to that one's opener.
- **The popover dialog** is a native `<dialog popover="auto">` with no scrim and no focus trap, so the page stays live
  under it. The browser owns its visibility: read `:popover-open`, and never bind `x-show` to it.

### The dialog base

The MODAL section of `core.css` gives every `modal` fragment one look. Its rules name the two hosts' IDs and
`.choice-dialog`, the native dialogs inside Asset detail (**The warning**, `docs/ui/detail.md`), never `.modal-box`,
which Asset detail and Curation share.

- **Never space body and band by a margin or a padding of one side:** the body's padding alone keeps the room under the
  title and over the band equal. A dialog with no button has a `.dialog-body` and no band.
- **The main action** is the band's last button, solid. Its class, `.primary`, `.warning` or `.error`, colors the dialog.
- **A band of long choices may be a column**, with the main action first and Cancel last. Write the buttons in the order
  they show: an order reversed by CSS alone would send Tab from the bottom up.
- **Cancel** appears only beside a main action, and CSS hides it in the popover. A dialog that confirms nothing passes
  its buttons as `others`.
- **The band is the `.actions` that is a child of the root.** A row inside a section stays inline in the body.
- For more room, set `--modal-content-width` on `#modalContent:has(#<dialog id>)`.

## Explorer action dialogs

The server's rules are **An add in Triage or in Browse**, **Adoption** and **Who lists them** (`docs/organizing.md`). The
page's half:

- Send `context.viewVals()` from every control whose dialog can add a folder, a Location or a Category, the Move to folder
  and Set location dialogs of picked assets too.
- Send `context.triagedVals()` from every control whose dialog lists them. "Show triaged items" flips after a control is
  built, so pass it as `liveVals: () => context.triagedVals()`, never in `vals`.
- The listener of an add's event says an adoption in the snackbar, and of a Location that it kept its own pin and
  Category.
- The look of Add folder's compact fields is its own. Copy it to no other dialog.

## One-off dialogs

- **New library:** preselect no Storage (`includes/storage_field`), as the choice is for good.
- **View settings** is the only inline dialog (`js/fragments/inline-dialog.js`): it lives in a menu's panel and submits
  nothing. `#viewSettingsActions` is `hx-preserve`, so that the open panel survives the search that "Show triaged items"
  runs.

## Context menus

- A menu is placed by script and never follows its trigger: it closes as focus leaves it and on a scroll or resize. The
  exception is a choice menu that stays open (**Choice menus**). Whatever hides a trigger first calls
  `closeOpenContextMenu({ within })`. A panel that has to follow its trigger uses CSS anchor positioning.
- The markup is built twice, by `js/common/context-menu-markup.js` and by `includes/menu_ctrl`. Change both.
- A panel built by `buildContextMenuCtrl` holds action buttons alone, never a form or a dialog host. An action requests
  its dialog, or has a `run`, which must close the menu itself.
- Disable an action that can do nothing now (`isDisabled`), so that it keeps its place. Leave out one that the account may
  not use (**Controls follow Permissions**, `docs/ui/pages.md`).
- A server-rendered action that dispatches an event in place of a request calls `handleActionClick($event)` first. That
  closes the menu and focuses the trigger, where a dialog that the event asks for then returns the focus.
- A trigger in words takes no `label`, which would be read in place of them, ends with a `.menu-caret`, and repeats in
  `title` the words that a narrow pane hides.
- A draggable row leaves its menu out of the drag (`ignoreFrom` in `js/dragdrop/folders.js`).

### Choice menus

A choice menu picks one of several values. The server renders a `data-choice-menu="<name>"` host, and
`buildChoiceMenuCtrl` turns it into the control on hydration. Other `data-choice-menu-*` attributes pick its variant.

- End the host's ID in `Host`: `sortMenuHost` gives `sortMenuBtn` and `sortMenu`.
- An option is a search trigger, a link, or a button that a script takes. The server marks the one in effect
  `aria-checked="true"`. After an `hr` come actions, each with its own `hx-get` into `#popoverContent`.
- A pick that searches never updates the trigger: the results bring a new control, and a failed search keeps the old
  choice. A pick that a script applies has to check the option and renew the trigger itself, as `js/common/dock.js` does.
- A pick closes the menu, unless the host has `data-choice-menu-stay-open`. That menu also stays open on a scroll or a
  resize of the explorer, and follows its trigger until it leaves the window.
- Give a `.glyph` `width` and `height` attributes: an SVG that no style reaches is drawn 300 by 150.

## Forms

The FORMS section of `core.css` styles every text-like field, except on Setup and in the nav. It has no specificity
(`:where()`), so a page's own rule wins.

- **A field in error** is marked as in **Adding a dialog**. A way out goes after the message as an `.action-button.small`.
  A reason that carries an instant goes through `includes/error_words`, which shows it as a day in the viewer's zone.
- A one-field dialog whose title names the field shows no label and gives the field an `aria-label`.
- On or off is a `.switch`: a `button[role="switch"]` before its `<label for>`.

## Snackbar

- `showSuccessSnackBar` is for a completed action, `showInfoSnackBar` for one that has only begun or is still to come,
  `showWarningSnackBar` for one that applied in part or ran into a conflict, and `showErrorSnackBar` for a failure, which
  stays until dismissed.
- Any but an information may carry one action, `{ label, run }`, with `isUndo` for an Undo, which the Undo shortcut
  presses. The page may have changed by then, so `run` looks up its elements again.
- The box is in the top layer. What enters that layer later covers it, and `raiseSnackbar()` puts it on top again, as on
  entering fullscreen.
- On the main page a message covers the Background tasks' line (**On the page**, `docs/progress.md`).
- A click on a message is an outside click to the popover dialog, so it closes one that is open.
- Screen readers hear messages through hidden live regions (`data-app-snackbar-announcer`), never through the box.
  `announcePolitely` is for what is heard without a snackbar. `x-trap.inert` hides all that is outside the active modal
  host, so a new trapped host needs its own `role="status"` and `role="alert"` pair, and a place in `trappedHosts`
  (`js/common/modal.js`).
