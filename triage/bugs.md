# Bugs

## Faces in "Change cover image" can't be chosen by keyboard

`MINOR` · fix `LOW` · accessibility · 2026-12-21 08:39 EST

The faces in a person's "Change cover image" dialog are images with a click handler, so the keyboard can't reach or choose them.

Source: When building the person header playground

## Location counts and rows go stale after a folder delete

`MINOR` · fix `TRIVIAL` · stale UI state · 2026-12-21 09:12 EST

Deleting a folder doesn't reload the Location counts in the explorer or the Location rows in the grid: `listeners/folders.js` never calls the reload. Other actions that change Locations do.

Source: When adding Locations to View settings

## Settings page test expects wording the Setting no longer has

`MEDIUM` · fix `TRIVIAL` · tests · 2026-12-21 09:27 EST

`SettingsControllerTests` "The Search section shows the Describe match threshold as 0.00009 and saves a small probability in plain notation" expects the page to include "Lower shows more, weaker matches. Default: 0.00009". The Setting now reads "Minimum match probability for Describe results. Lower values show more photos." Drop the wording check.

Source: When running the full test suite after adding Locations to View settings

## Person header shows no drop highlight when a person is dropped on it

`MINOR` · fix `TRIVIAL` · UI feedback · 2026-12-21 09:43 EST

Dragging a person onto the person header shows no drop highlight: the header's own background overrides `.drop-target`.

Source: When building the new person header

## Merging people from the People tab loses keyboard focus

`MINOR` · fix `LOW` · accessibility · 2026-12-21 19:59 EST

After a Merge started from the People tab (for example, renaming a person to a name that is taken, then Merge), focus falls to the page body. The dialog's opener, the merged person's row, is removed, and nothing takes its place, so a keyboard user loses their position.

Source: When fixing the focus ring after dialogs

## 409 messages still show IDs

`MINOR` · fix `LOW` · error handling · 2026-12-21 21:42 EST

Some 409 messages show internal IDs to the user, such as "Cannot move a folder into itself. ID: <uuid>".

Source: When fixing what users see on errors

## A file that fails outside a pipeline stage stays pending until a restart

`MEDIUM` · fix `MEDIUM` · error handling · 2026-12-21 21:42 EST

`QueuedPipeline.resumeOnFailure` resumes the stream after a failure outside a stage's work, but the dropped element's file is neither reported nor discarded, so it stays pending until the server restarts.

Source: When fixing what is logged on errors

## Some logs write paths and file names unescaped

`MINOR` · fix `LOW` · security · 2026-12-21 21:42 EST

In the text log format, a line break in a path or file name forges a log line. The unescaped lines are the request logger's DEBUG START and END lines, `allowedOnly`'s WARN line, and stage logs outside `PipelineUtils.guarded`.

Source: When working on error messages and logs

## Show on a hidden person under 3 photos drops keyboard focus

`MINOR` · fix `LOW` · accessibility · 2026-12-21 21:42 EST

After Show on a hidden person with fewer than 3 photos, no Hide takes its place, because Hide needs a matched person. The focused button disappears and keyboard focus drops to the page body.

Source: When improving the person header

## Merge people dialog says "(1 faces)"

`MINOR` · fix `TRIVIAL` · UI text · 2026-12-22 11:44 EST

The dialog shows each person's count as "(N faces)", so one reads "(1 faces)". The number also counts photos, not faces, as the new merge suggestions panel says beside it.

Source: When working on merge suggestions and on the dialog label style

## "Destination folder" label is larger than the form's other labels

`MINOR` · fix `TRIVIAL` · UI consistency · 2026-12-22 11:44 EST

In the Watch folder form, the "Destination folder" label is in small caps at the base font size, while every other field label is extra-small. `#watchFolderForm .destination label` sets the size.

Source: When sharing the dialog label style between labels and legends
