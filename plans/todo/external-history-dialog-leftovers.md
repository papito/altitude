# The External folder history dialog: what its run left open

## Goals

The run of `plans/done/external-history-dialog.md` ended with every task done, and left these, each a small change of
its own or a check:

- The delete dialog of the Library's last External folder says "which you can add at any path", but a path that is, holds
  or is inside the deleted External folder's is refused while it can be restored. Say "at another path", as
  `docs/guide.draft.md` does, and in `MESSAGES.md`'s **Delete External folder** table and `docs/external-recovery.md`
  (**A Restore**).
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

`altitude/views/htmx/delete_external_folder_dialog.scala.html`, `altitude/static/js/alpine/components/external-history.js`
(`applyFilters`, `reportReadFailure`), `ExternalFolderController.htmxPurgeNow` and its refusals,
`altitude/static/css/htmx/external_history.css`, the snackbar's placement (`docs/ui/dialogs.md`), and **The External
folder history** in `docs/ui/explorer.md`.

## What to deliver

Each item fixed in its own change with its words in `MESSAGES.md` where it has any, or a line saying why it stays; the
browser checks run on an isolated server beside the dev server (the memory notes of this repository say how), in both
themes, with screenshots in the scratchpad.

## Out of scope

The filters, the paging and the read through an entry, which the plan's tests and its browser pass cover.
