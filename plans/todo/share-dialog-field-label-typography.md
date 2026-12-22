# Share the dialog field-label typography between labels and legends

## Goal

A dialog's field label and a fieldset's legend look the same: small caps, extra-small, semibold, wide tracking, the text
color at 60%. `core.css` gives it to `label` in `#popoverContent`, `#modalContent` and `#loginForm`, and four stylesheets
copy it for their `legend`: `htmx/external_history.css`, `htmx/watch_folder_form.css`, `pages/users.css` and
`htmx/merge_people_modal.css` (the Merge people modal's "Keep the name"). The Merge people modal's radio labels then
undo the label rule property by property. Found by the review of the merge-people-keep-name branch.

## Tasks

1. Give the typography one home in `core.css` that both a dialog's `label` and a fieldset's `legend` use (a shared
   selector or class), keeping `display` and the bottom margin where each dialog sets them today.
2. Drop the four copies, and keep only what each legend does differently (its margin, its padding inside a bordered
   fieldset).
3. Let a label that wraps a choice (a radio or a checkbox with its text) opt out of the field-label look without
   resetting six properties, and use it in the Merge people modal.
4. Check each of the four dialogs in the browser, in both themes, before and after; update the style guide's specimen if
   it shows a fieldset.
