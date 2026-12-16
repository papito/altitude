# The dialog base: the dialogs its browser pass could not reach

## Goals

The verification of `plans/done/dialog-base.md` checked every kind of dialog in the browser, but the dev Library had no
data to open eleven of them. Check those eleven on a Library that has it, once, as a verification:

- Remove Watch folder, Delete account (popover confirmations)
- Purge now, Restore External folder, Remove gone files, Accept changed files (`.external-folder`, general modal)
- Purge recycle bin (opened from a `<template>` with no request)
- Merge people (opened in place of Rename person)
- Choose cover face (no band)
- Move location (popover, a select)
- Add category (one-field popover)

## What to look at

For each, as **The dialog base** and **Where the focus opens** (`docs/ui/dialogs.md`) say:

- **The band**: the root's last child, its buttons evenly spread, the main action on the right, solid where it is
  `.warning` or `.error`; Cancel left of it in the general modal, hidden in a popover; no band where the dialog confirms
  nothing.
- **The color**: the dotted line under the title and the band's tint follow the main action (Remove gone files is
  `.error` where it removes assets and `.warning` where it only forgets files; Accept changed files is `.warning`).
- **The focus**, opened by the pointer and by the keyboard: on the dialog box with no ring, unless the dialog names a
  field; the first Tab on the first control; the ×'s ring even when Tab reaches it; Escape (and a popover's Tab out)
  closes it; the focus goes back to the opener or to the dialog's return-focus control.
- **A refusal**: Restore External folder refused (another holds its path or name) says why at the end of its body, right
  over its band, and its Restore keeps the focus. Purge now refused says it in the notice of the history it comes back
  to.
- Both themes for at least one popover and one general confirmation.

## The data it needs

Seed what each needs on a Library of its own, in an isolated server (the memory notes of this repository say how to run
one beside the dev server): a Watch folder; a second account; an External folder deleted within its Recovery window, and
one on a Removal hold with gone and changed files; assets in the Trash; two People to merge, one with several Faces; a
Location and a Category.

## What to deliver

A table of the eleven dialogs against the checks above, with screenshots in the scratchpad. A defect it finds is fixed in
its own change; nothing of the seeding is committed.

## Out of scope

The dialogs the first pass checked, and Asset detail, Curation and the Edit panel's warning, which keep their own look.
