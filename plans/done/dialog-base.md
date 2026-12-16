# One base for every dialog

## Goals

As stated at the start of the work:

- The base dialog is always colored by its action: every dialog follows the base the Batch op confirmation has
  ("Move / Recycle / Restore / Purge / Remove from album", `htmx/batch_confirm_dialog`).
- The confirmation button always stays on the right; Cancel and the other buttons are to its left.
- The buttons take up the width of the bottom of the dialog, as they do now in the Batch op confirmation, evenly spaced.
- The close control (×) no longer takes the focus as a dialog opens, and its focus ring, where Tab puts it there, sits evenly
  around it.

## Words

"Op" is the glossary's for a Batch op alone. A dialog's confirming button is its **main action**, and the row its buttons
stand on at the bottom is its **band**, as `docs/ui/dialogs.md` already calls it. Both are words of the UI, so they go in
`docs/ui/dialogs.md` and not in `CONTEXT.md`.

## Decisions

Each was put as a question during the planning session; the answer is the one chosen.

| # | Question | Decision |
|---|---|---|
| D1 | Which dialogs take the base? | Every `modal` fragment, in the general modal and in the popover dialog. The popover keeps its anchor and stays without a backdrop. Asset detail, Curation, the Edit panel's "Changes not saved", the advanced search panel and View settings are left out. |
| D2 | Where does a dialog's color come from? | The last button of its band, the main action: `.primary` the accent, `.warning` and `.error` their colors, in CSS alone. A dialog whose last button has no color, or with no band, takes the accent. |
| D3 | The one-field popover forms (Add album, Add category, Rename folder, album, Location and person, Add folder) | They get a band with their main action alone, full width: Add, Rename. Return still submits. |
| D4 | What decides whether a dialog has Cancel? | Its host: a popover never has one (the ×, Escape and a click outside close it); the general modal has one, left of the main action. |
| D5 | How far the Batch op confirmation's frame spreads | Every general modal takes all of it: the frosted surface, the 28rem width, `--space-8` padding, the 2.75rem toolbar, the large title, the darker backdrop. A dialog that needs more room keeps its wider `--modal-content-width`. The popover takes the large title, the colored line under it and the band, and keeps its `--popover-form-width` and `--space-6` padding. |
| D6 | Rows of actions that confirm nothing | Only the row that closes the dialog, the root's last child, is its band: Account info's [Change password…][Log out] and the External folder dialog's [Scan now]…[Edit…], plain buttons spread evenly, the frame in the accent. Rows inside a section, as the Removal hold's and the External folder history's, stay inline in the body. |
| D7 | The External folder dialog's row, which comes before its history | It moves to the end, under the history, and is the band. |
| D8 | Labels that hold the whole message ('Delete "Trips" and move assets into Recycle Bin') | The sentence moves into the body and names the target, which the title does not; the button is the verb alone: Delete, Move, Add, Rename. |
| D9 | How "no Cancel in a popover" is kept | A shared `includes/dialog_actions` renders every band: Cancel first, the other buttons, the main action last. The popover host hides Cancel in CSS. No template says its host. |
| D10 | General dialogs that confirm nothing (External folder dialog, External folder history, Choose cover face) | Cancel is rendered only beside a main action. The External folder dialog's band is its plain buttons; the history and Choose cover face have no band. |
| D11 | Tests | No new tests: a browser pass covers the look. The one existing test that the change of D12 contradicts is updated. |
| D12 | Where the focus goes as a dialog that names no field opens | The dialog itself, in place of the ×: the popover host, and the general modal's box, which is inside its focus trap. The first Tab reaches its first control. An action that deletes or removes is still never focused. Asset detail and Curation keep their own (D1). |
| D13 | Does the dialog's box show the ring when it holds the focus after a keyboard open? | No: the two hosts draw no ring on themselves. The box is no control, and a screen reader announces its title. **Keyboard focus** (`docs/ui/themes.md`) lists them beside the three kinds of field. |
| D14 | The ×'s ring, lopsided by its padding on the right alone (wide in the Batch op confirmation, `--modal-content-padding`) | The × is padded evenly on every side, so its ring sits evenly around the glyph, and the toolbar's own padding keeps it in line with the text. It is one control, so this holds for every `.close-modal`, Asset detail's included. |

## Assumptions to confirm at review

- **The body's text stays each dialog's own.** The base is the frame, the title, the colored line, the band and its buttons.
  The Batch op confirmation's medium-size sentences and semibold numbers stay its own, as a form's labels and help do.
- **The main action is solid in every color**, as the Batch op confirmation has it: a `.warning` or `.error` main action is
  filled with its color, with the label in `--theme-on-accent`, where elsewhere such a button is a tint.
- **A band that does not fit on one line wraps** as the Batch op confirmation's does: the buttons keep their labels on one
  line, and the main action goes under the rest.
- **The base is scoped by the two hosts' IDs** (`#modalContainer`, `#popoverDialog`), never by `.modal-box`, which Asset
  detail and Curation share.
- **The Edit panel's "Changes not saved"** stays as it is (D1); its [Keep editing][Discard][Save] already has the main
  action on the right.
- **Escape and the popover's Tab out still work with the focus on the box**: Escape is handled on the document, and the
  focus on the popover host already counts as inside it, as a click on its title puts it there.

## Tasks

### The base

1. **`includes/dialog_actions`**: the band. It takes the main action, if any, and the other buttons, and renders
   `.actions` with Cancel first (`class="action-button cancel"`, closing through `$store.modal.close()`) when there is a
   main action, then the other buttons, then the main action. Each template's band is written once here, so its order
   and its Cancel cannot differ between dialogs (D4, D9, D10).
2. **The base in `core.css`'s MODAL section**, for both hosts: `--action-color` set from the band's last button (D2); the
   dotted line under the title in it; the band edge to edge, tinted with it, its buttons `flex: 1 1 0` on one line each;
   the main action solid; the host padded by nothing and the `.dialog-body` by `--modal-content-padding`; Cancel hidden
   in `#popoverContent`. For `#modalContainer` alone, the Batch op confirmation's frame (D5). The rule that spaces a
   button that is a popover form's own child goes, as no form keeps one.
3. **`htmx/batch_confirm_dialog.css` and `htmx/move_to_folder_dialog.css`** keep only what is theirs (the sentence's
   size, the tree, the height bound): their frame, band and color rules are now the base.
4. **The per-dialog rules of `.actions`** leave `account_info_dialog.css`, `external_folder_form.css`,
   `delete_external_folder_dialog.css`, `own_password_dialog.css`, `new_library_dialog.css`, `watch_folder_form.css` and
   `pages/users.css`. `external_folder_dialog.css` keeps the rule of the rows inside a section (D6).

### The dialogs

Every dialog's root becomes a `.dialog-body`, then the band of task 1 where it has one.

5. **The Batch op confirmation and the Move to folder dialog** write their band through the include, with no change to
   what they show.
6. **The one-field popover forms**: Add album, Add category, Rename folder, Rename album, Rename location and Rename
   person get a band of their main action (D3). Add folder's is "Add folder", which turns to "Add folders" as "Add
   multiple" brings the other fields, in place of the button that came with them.
7. **The explorer's deletes**: Delete folder, Delete album and Delete location say in the body what goes and what becomes
   of the assets, naming the target, and the band holds Delete in `.error` (D8). Delete folder's Watch folder notice
   stays in the body.
8. **The dialogs of a select**: Move location's band is Move; Add to album's and Add to location's are [Cancel][Add].
9. **The confirmations**: Remove Watch folder, Delete account and Delete External folder (popovers, so no Cancel shows),
   Purge now, Restore External folder, Remove gone files, Accept changed files and Purge recycle bin take the include.
   Restore's refusal moves into the body, over the band, and its Restore keeps the `aria-describedby` that names it. Purge
   recycle bin's sentence becomes a body paragraph.
10. **The forms**: New library, Set password and Change password (popovers); the Watch folder form, the External folder
    form and the account form (general).
11. **The dialogs that confirm nothing or confirm otherwise**: Account info's band is [Change password…][Log out];
    the External folder dialog's row moves under its history and is its band (D7); Merge people's band is
    [Cancel][Merge]; Add location's is [Cancel][Add]; the External folder history and Choose cover face have a
    `.dialog-body` and no band (D10).

### Initial focus

12. **`js/common/modal.js`**: with no `focusSelector`, the general and popover hosts put the focus on the dialog itself,
    the popover host and the general modal's `.modal-box`, which takes `tabindex="-1"` in `includes/html_common`
    (D12). The asset detail host keeps its ×. The comments that say the focus rests on the close control change with it:
    `modal.js` and the templates whose own comment says so (the Batch op confirmation, Delete account, Remove Watch
    folder, Delete External folder, the External folder dialog, Remove gone files, the External folder history, Purge
    now, Restore External folder).
13. **`core.css`**: the two hosts draw no ring when they hold the focus themselves (D13), as a rule beside the
    `:focus-visible` one that says why.
14. **`scripts/test-js/modal-focus.test.mjs`**: its dialog opens with the focus on the box, no longer on the ×; what it
    proves of where the focus returns is unchanged.
15. **The × in `core.css`** (D14): `.close-modal` takes even padding, and the general modal's `.modal-toolbar` and the
    popover's `.popover-toolbar` pad their end so the × keeps its place in line with the text; the base of task 2 sets
    that end padding from `--modal-content-padding` in place of the Batch op confirmation's `padding-right` on the ×.

### Style guide and guides

16. **The style guide's Dialogs & Modals specimens** follow the base: the general modal's confirmation ends in
    [Cancel][Restore], and the popover's Rename folder in a band of Rename.
17. **`docs/ui/dialogs.md`**: "Adding a dialog" writes the band through the include; the general modal's rules of style
    become the base of both hosts, with the main action, the band and the Cancel rule (D2, D4, D6, D10); the sentence
    that only the Batch op confirmation and the Move to folder dialog restyle the host goes; "Never focus an action that
    deletes or removes" says the focus rests on the dialog, and the table of `data-app-dialog-autofocus-selector` says
    "without it, the dialog" (D12). `docs/ui/batch-ops.md` says the confirmation's look is the base, keeps what is its
    own, and where the focus rests. **Keyboard focus** (`docs/ui/themes.md`) names the dialog hosts (D13).

### Verification

18. **A browser pass** over a dialog of each kind in both themes, in both hosts: a one-field popover, an explorer delete, a
    popover confirmation, a general confirmation of each color, a form, a select dialog, Account info, the External folder
    dialog, the history, Move to folder, and a band that wraps. Each opened by the pointer and by the keyboard: the focus
    on the box with no ring, the first Tab on the first control, the ring even around the × when Tab reaches it, also in Asset detail, Escape and a popover's Tab out closing it, and the focus
    back on the opener. Run `make test-js`. The existing `BatchConfirmDialogTests` and
    `MoveToFolderDialogTests` read the band's markup, so they run focused, and stay green.

## Tests

None new (D11). The browser pass of task 18 covers the look and the focus, the two existing template suites cover the Batch
op confirmation's and the Move to folder dialog's band, and `modal-focus.test.mjs` is updated by task 14.
