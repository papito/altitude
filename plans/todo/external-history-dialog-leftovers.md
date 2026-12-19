# The External folder history dialog: what its run left open

## Goals

The run of `plans/done/external-history-dialog.md` ended with every task done, and left these, each a small change of
its own or a check:

- **"External folder history" in the root folder's ⋯ menu**, an Admin's, so the history is reached where the Library has
  no live External folder: a deleted one is then restored or purged now from there, not from the History of another that
  the Admin has to add first. It opens the History dialog in "All", with no External folder of its own, so with no
  toggle, and gives the focus back to the root folder's ⋯ trigger.
  - The dialog's state names the External folder that opened it (`HistoryFolder` in `HistoryState`), and every route of
    the history parses it (`historyStateOf`): it becomes optional, "All" alone where there is none.
    `showHistoryDialog`'s `externalFolderId` becomes optional too, and its row of `RouteTableTests` probes both.
  - `_folderActions` in `js/common/folder-tree.js` gives the root folder the item for an Admin, beside "Add folder",
    which needs Organize. Whether it shows while the Library has no External folder history at all is to decide: an
    empty dialog says "No entries match".
  - The gap that the plan accepted closes. The delete dialog of the Library's last External folder says where its
    History is now instead (its "which you can add at any path" was not right either: a path that is, holds or is inside
    the deleted External folder's is refused while it can be restored), or says nothing more. `docs/external-recovery.md`
    (**A Restore**), **The External folder history** in `docs/ui/explorer.md`, `docs/guide.draft.md`, the
    **Delete External folder** section of `docs/ui/user-facing-messages.md`, and the glossary's **External folder history**
    (`CONTEXT.md`), which says it is opened from an External folder, follow.
  - Tests: the History dialog opened from the root lists every External folder's entries with no toggle, a test of
    `ExternalFolderControllerTests`; the root's ⋯ lists the item for an Admin and not for anyone else, in
    `scripts/test-js/folder-menu.test.mjs`; the last-folder case of `ExternalFolderDialogTests` changes with the dialog.
- A read of the History dialog that fails as its filters change is said to the console alone: the list stays as it was
  while the controls show the new filter. Tell it as other failed reads are told (`reportFailure`), and put the controls
  back as the list has them, or say why not.
- Purge now of a deleted External folder that was purged meanwhile, from a second History dialog, answers a bare 404,
  which the snackbar shows as "HTTP 404", leaves the confirmation open and drops the focus to the page. Answer as a
  refused Purge now does: the History dialog back, read through the entry, with why.
- The success snackbar covers the History dialog's lower left corner in a wide window, "Show more" among what it hides.
- The History dialog's list keeps a least height with `calc-size()`, which only Chromium has: in another browser a low
  window may leave it no room. Check Firefox and Safari, and keep it or fall back to a plain `minmax(0, 1fr)`.
- The keyboard stop given to the list (`data-app-history-scroller`, `tabindex="0"`) was added after the browser pass: check
  that Tab reaches it, that PageDown and End scroll it, that its ring is drawn inside it, and that a screen reader names
  it "Entries".
- In "All", a short path sits beside its External folder's name while a long one wraps under it: one look for both.
- Outside the plan: `altitude/static/js/search-results/search-triggers.js` fails `npm run lint` on prettier's wrapping.

## What to look at

`altitude/static/js/common/folder-tree.js` (`_buildMenuCtrl`, `_folderActions`), `HistoryState`, `HistoryFolder`,
`historyStateOf` and `showHistoryDialog` in `ExternalFolderController`, `altitude/views/htmx/external_history_dialog.scala.html`
and `includes/external_history_state.scala.html`,
`altitude/views/htmx/delete_external_folder_dialog.scala.html`, `altitude/static/js/alpine/components/external-history.js`
(`applyFilters`, `reportReadFailure`), `ExternalFolderController.htmxPurgeNow` and its refusals,
`altitude/static/css/htmx/external_history.css`, the snackbar's placement (`docs/ui/dialogs.md`), and **The External
folder history** in `docs/ui/explorer.md`.

## What to deliver

Each item fixed in its own change with its words in `docs/ui/user-facing-messages.md` where it has any, or a line saying why it stays; the
browser checks run on an isolated server beside the dev server (the memory notes of this repository say how), in both
themes, with screenshots in the scratchpad.

## Out of scope

The filters, the paging and the read through an entry, which the plan's tests and its browser pass cover.
