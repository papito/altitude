# Improvements

## CONTEXT.md says View settings are chosen per browser tab

`MINOR` · fix `TRIVIAL` · documentation drift · 2026-12-21 09:12 EST

The glossary says View settings are chosen per browser tab, but they live in localStorage and are shared by every tab.

Source: When adding Locations to View settings

## Bundle a page's cell reads into one value

`MINOR` · fix `LOW` · code structure · 2026-12-21 09:12 EST

`cellReadsOf` passes four separate values to the grids. Bundle them into one value.

Source: When reviewing the Locations in View settings change

## Reload the Location rows only after actions that change Locations

`MINOR` · fix `LOW` · performance · 2026-12-21 09:12 EST

Every action that reloads the Location counts also reloads the Location rows in the grid, even when it changes no Location.

Source: When reviewing the Locations in View settings change

## Share one CSS rule for a popover dialog's sentence

`MINOR` · fix `LOW` · code duplication · 2026-12-21 09:43 EST

Seven popover dialogs each have their own copy of the same CSS rule for their sentence. One shared rule would replace them.

Source: When building the new person header

## Context menus, the Crop tool and the Edit panel toggle show a focus ring after a mouse open

`MINOR` · fix `LOW` · UI consistency · 2026-12-21 19:59 EST

These give focus back with a plain `focus()` instead of `common/focus.js`. One opened with the mouse and closed with a key (Escape) shows the ring on its trigger.

Source: When fixing the focus ring after dialogs

## A Curation key may draw a focus ring around the whole Curation window

`MINOR` · fix `TRIVIAL` · UI consistency · 2026-12-21 19:59 EST

The Curation window takes focus and has no outline rule, so pressing a Curation key may draw a ring around all of it. Seen in the code only, not checked in a browser.

Source: When fixing the focus ring after dialogs

## docs/ui/wiring.md says nothing uses a morph swap

`MINOR` · fix `TRIVIAL` · documentation drift · 2026-12-21 19:59 EST

`docs/ui/wiring.md` says nothing uses a morph swap, but `listeners/account.js` uses `swap: "outerMorph"`.

Source: When fixing the focus ring after dialogs

## Remove the mapping of old Import reasons

`MINOR` · fix `TRIVIAL` · dead code · 2026-12-21 21:42 EST

`ImportFile.displayReason` still maps old stored reason texts, such as "SamePersonDetectedTwiceException", to new words. With no users yet, the mapping can go.

Source: When improving error messages and logs

## Show the server's words for a 400 or 404 in failure snackbars

`MINOR` · fix `LOW` · error handling · 2026-12-21 21:42 EST

The server's own words for a 400 or 404 never reach a failure snackbar: the client shows its fallback instead. The 404 words are plain now, so they could be shown.

Source: When improving error messages and logs

## Switch labels undo the dialog label style in two places

`MINOR` · fix `LOW` · code duplication · 2026-12-22 11:44 EST

The labels beside a switch in the Watch folder form and the account form each reset the small-caps label style property by property. The rule that leaves out a label around its input can't reach them, since they stand beside their switch. A shared exception would also change the switch labels in View settings, which are small caps today, so it needs a design choice.

Source: When reviewing the shared dialog label style

## Account info headings copy the dialog label style

`MINOR` · fix `LOW` · code duplication · 2026-12-22 11:44 EST

`#accountInfo h3` repeats the five declarations that dialog labels and legends now share in `core.css`, so a change there would leave these headings behind.

Source: When reviewing the shared dialog label style

## Let the PostgreSQL tests use another database

`MINOR` · fix `LOW` · tests · 2026-12-22 11:44 EST

`Altitude.testConfig` hard-codes the test database on port 5433 and ignores `ALTITUDE_DB_POSTGRES_URL`. A worktree with a PostgreSQL container of its own must edit that line to use it, and without the edit its tests run against the shared database with no warning.

Source: When running the merge suggestions tests on a separate container

## Results and counts stay as they were when a Background task ends

`MINOR` · fix `MEDIUM` · stale page · 2026-12-23 04:38 EST

The footer says "All done" when an Import or a refresh ends, but the page's results and counts are not read again, so new assets show only after the next search. The page hears that assets came or left only from an Admin's own External folder dialog, never from a scan, a Watch folder or an upload in another tab. That needs a decision first: today the page asks the server for nothing when a message of the progress feed arrives (**Do**, `docs/progress.md`), and with this change other people's work would run a user's search again. Follow-up: `plans/todo/after-a-change.md`, whose `afterChange({ came: true })` would suit it.

Source: When checking the todo plans against the Background tasks work

## Edit renders queued in bulk show no Background task

`MINOR` · fix `MEDIUM` · progress reporting · 2026-12-23 04:38 EST

A server start queues every Edit that is not rendered (`EditRenderService.requeuePendingRenders`), and a return or a Restore of Recoverable assets queues theirs (`enqueueUnrendered`). Neither shows on the progress feed: Edit renders were left out because a save makes only one render. The queue could count them with a `QueueTally`, as the purge and refresh queues do. `QueuedPipeline.offerAll` already answers how many it left unqueued, and `whenFailed` is there, but `EditRenderService` uses neither. The task needs a class, a phase and the Permission that sees them.

Source: When checking the todo plans against the Background tasks work

## An operation on a whole search shows no Background task

`MINOR` · fix `UNCLEAR` · progress reporting · 2026-12-23 04:38 EST

A recycle, a restore or a move of everything a search matches runs inside its request and reports nothing to the progress feed, so the Library's other pages do not learn that it is under way. Whether that matters depends on how long such an operation over 100,000 assets holds the Library, which is not measured yet. If it runs long, `ProgressService.track` could show it. Follow-up: `plans/todo/trash-memberships-at-scale.md`.

Source: When checking the todo plans against the Background tasks work

## A backup and the encryption of an existing Library should report as Background tasks

`MINOR` · fix `LOW` · progress reporting · 2026-12-23 04:38 EST

Neither is built: `docs/READINESS.md` lists the backup as missing, and `plans/todo/worked-on/encrypted-libraries.md` leaves out the encryption of an existing Library and a change of its secret, each a rewrite of every file. Whoever builds one should report it through `ProgressService.track` (**A handle**, `docs/progress.md`). A backup would be the first task of the server's scope (`TaskScope.Server`), which only the unit tests reach today.

Source: When checking the todo plans against the Background tasks work
