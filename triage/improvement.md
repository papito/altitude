# Improvements

## CONTEXT.md says View settings are chosen per browser tab

`MINOR` · fix `TRIVIAL` · documentation drift · 2026-12-21 09:12 EST

The glossary says View settings are chosen per browser tab, but they live in localStorage and are shared by every tab.

Source: When adding Locations to View settings

## Bundle a page's cell reads into one value

`MINOR` · fix `LOW` · code structure · 2026-12-21 09:12 EST

`cellReadsOf` passes four separate values to the grids. Bundle them into one value.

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

Neither is built: `docs/READINESS.md` lists the backup as missing, and `../plans/todo/encrypted-libraries.md` leaves out the encryption of an existing Library and a change of its secret, each a rewrite of every file. Whoever builds one should report it through `ProgressService.track` (**A handle**, `docs/progress.md`). A backup would be the first task of the server's scope (`TaskScope.Server`), which only the unit tests reach today.

Source: When checking the todo plans against the Background tasks work

## Fail the build for a non-exhaustive match in the tests too

`MINOR` · fix `TRIVIAL` · build hygiene · 2026-12-23 06:52 EST

With `plans/todo/import-drop-causes.md`, `build.mill` turns the exhaustivity warning (E029) into an error for main sources only, because one match in `FaceRecognitionServiceTests`, on a sorted list, names only the shape it expects. Fix that match, then widen the flag to the whole build.

Source: When executing `plans/todo/import-drop-causes.md`

## The Twirl warning filter in build.mill silences nothing

`MINOR` · fix `TRIVIAL` · build hygiene · 2026-12-23 06:52 EST

`-Wconf:msg=.*E198.*&src=…compileTwirl…:s` matches no warning: a full compile prints about 739 warning lines for the generated templates. `id=E198` is probably what was meant; not tested.

Source: When executing `plans/todo/import-drop-causes.md`

## Remove the unused imports in the test suites

`MINOR` · fix `TRIVIAL` · build hygiene · 2026-12-23 06:52 EST

About 30 unused imports on `trunk`, for example in `FaceRecognitionServiceTests`, `MetadataParserTests` and `ImportPipelineServiceTests`.

Source: When executing `plans/todo/import-drop-causes.md`

## The results route builds its JSON refusal by hand

`MINOR` · fix `TRIVIAL` · consistency · 2026-12-23 09:35 EST

`SearchResultsController.htmxSearchResults` writes the JSON body of its format refusal itself where `BaseController.jsonError` would do.

Source: When executing `plans/todo/search-filters-one-value.md`

## Other requests may send a search whose results are not on the page yet

`MINOR` · fix `UNCLEAR` · frontend consistency · 2026-12-23 09:35 EST

The search parameters store holds a submitted search before its results land. The map's cell request now sends the search whose results are shown (`shownQueryString`) for that reason. The other callers of the store's `toQueryString` that concern the visible results were not checked for the same gap.

Source: When reviewing `plans/todo/search-filters-one-value.md` (pull request #104)

## The pre-commit hook checks the working tree, not what is staged

`MINOR` · fix `LOW` · tooling · 2026-12-23 09:35 EST

The hook's `checkFormatAll` reads the files on disk. A commit of a staged subset passes or fails by the formatting of files that are not in it.

Source: When executing `plans/todo/assets-leave-and-rejoin.md`

## The External folder controller recognizes the imported-meanwhile refusal by its message

`MINOR` · fix `TRIVIAL` · error handling · 2026-12-23 09:35 EST

`ExternalFolderController` matches `IllegalOperationException(C.Msg.Err.CONTENT_IMPORTED_MEANWHILE)`. With pull request #105 the refusal has a type, `ContentImportedMeanwhileException`, which the controller could match instead.

Source: When executing `plans/todo/assets-leave-and-rejoin.md`

## PostgreSQL test runs of two sessions wipe each other's schema

`MEDIUM` · fix `MEDIUM` · tests · 2026-12-23 09:35 EST

Every PostgreSQL test run drops and rebuilds the schema of the shared test database on port 5433 when it starts. A run that starts while another is under way aborts the other with `relation "asset" does not exist`. On 2026-12-23 a full PostgreSQL run, three minutes in, was lost this way to a focused run from another repository's session. Nothing makes a run wait for another or tells it that one is under way.

Source: When executing `plans/todo/assets-leave-and-rejoin.md`

## A failure to queue Edit renders for returned assets is logged without their IDs

`MINOR` · fix `TRIVIAL` · logging · 2026-12-23 09:35 EST

With pull request #105, `LiveAssets.rejoin` registers `enqueueUnrendered` with a bare `txManager.afterCommit`. A failure there is logged by `TransactionManager` at WARN with no asset IDs, while the cover step beside it logs at ERROR with the IDs. Trunk logs it the same way.

Source: When reviewing `plans/todo/assets-leave-and-rejoin.md` (pull request #105)

## LiveAssetsTests keys its ways back by strings

`MINOR` · fix `LOW` · test maintainability · 2026-12-23 09:35 EST

In `LiveAssetsTests` (pull request #105) the ways back are keyed by strings and matched non-exhaustively, and the kind of a way is worked out in three places. `toTrash` and `asRecoverable` share one `Util.utcNow` taken when the suite is built, minutes before the tests run. A small private enum for the ways back and one predicate for "Recoverable" would fix the first two.

Source: When reviewing `plans/todo/assets-leave-and-rejoin.md` (pull request #105)

## Standing.Live includes assets in the Trash, unlike the glossary's Live asset

`MINOR` · fix `LOW` · terminology · 2026-12-23 09:35 EST

Pull request #105 adds **Live asset** to `CONTEXT.md`: among other things, an asset that is not in the Trash. `AssetDao`'s `Standing.Live` also covers an asset in the Trash. Its Scaladoc says so, but the case could be renamed instead.

Source: When reviewing `plans/todo/assets-leave-and-rejoin.md` (pull request #105)

## Two plans in plans/todo name helpers that LiveAssets replaces

`MINOR` · fix `TRIVIAL` · documentation drift · 2026-12-23 09:35 EST

`plans/todo/after-a-change.md` and `plans/todo/external-removal-recovery.md` name `leaveEverything` and `refusingAContentImportedMeanwhile`. Pull request #105 deletes the first and moves the second into `LiveAssets`.

Source: When reviewing `plans/todo/assets-leave-and-rejoin.md` (pull request #105)

## RouteTableTests would accept a body field sent in the query of a route that takes cask.QueryParams

`MINOR` · fix `LOW` · test coverage · 2026-12-23 09:35 EST

With pull request #104, a named ID field of a route that takes `cask.QueryParams` may be sent in a probe's query. The rule is keyed on `takesQuery` alone. All six such routes are GETs that read no body today, but for a later route that takes `cask.QueryParams` and also reads a body, the tests would accept a body field sent in the query.

Source: When reviewing `plans/todo/search-filters-one-value.md` (pull request #104)

## Lint and format the JS test suites

`MINOR` · fix `LOW` · tooling · 2026-12-23 10:55 EST

The `lint` and `format` scripts of `package.json` cover `altitude/static/js/**` only, so `make lint` never touches `scripts/test-js/`. As configured, ESLint cannot parse `scripts/test-js/batch-op.test.mjs` ("Unexpected token ?"), and Prettier reports `scripts/test-js/batch-op-dialog.test.mjs` as unformatted.

Source: When executing `plans/todo/after-a-change.md`

## Curation's listeners have no JS test

`MINOR` · fix `MEDIUM` · test coverage · 2026-12-23 10:55 EST

No suite under `scripts/test-js/` registers `listeners/curation.js`. Only the table test of the after-change module covers the facts that `curationChanged`, `curationWriteSettled` and the closing of Curation give `afterChange`, and it does not go through the listeners, so a listener that passed the wrong facts would fail no test.

Source: When reviewing `plans/todo/after-a-change.md` (pull request #106)

## The `countsOnly` key of `peopleChanged` is untested in the merge suggestions and in `frontend-app.js`

`MINOR` · fix `MEDIUM` · test coverage · 2026-12-23 10:55 EST

No suite loads `alpine/components/merge-suggestions.js` or `frontend-app.js`. If the key were misspelled where the `people` reload announces `peopleChanged`, or if the merge suggestions ignored it, the page would fetch the merge suggestions again after every change to assets, and no test would fail. The Triage listener's handling of the key is tested.

Source: When reviewing `plans/todo/after-a-change.md` (pull request #106)

## Keep an Import from showing as stalled while a large file is being stored

`MEDIUM` · fix `LOW` · progress reporting · 2026-12-23 13:21 EST

An Import reports only when a file settles, so it shows "No recent updates" after 2 minutes on one file and leaves the footer after an hour. With an Object store (`plans/todo/object-store.md`, task 10) this would be common: at 20 Mbps, 2 minutes is about 300 MB. Files settle in upload order, so one large Video also holds back the count of those behind it.

Possible fix: a message to `ProgressWsActor` that a task is still alive, sent as each part of an upload is stored. It restarts the task's silence timers and changes no counts. Repeating the Import's last report would not do: the actor drops a report that does not raise `seq`.

Source: When comparing `plans/todo/object-store.md` with the progress feed (pull request #101)
## The health check always answers "ok"

`MEDIUM` · fix `MEDIUM` · operations · 2026-12-24 05:25 EST

`HealthController` returns `{"status":"ok"}` without checking anything, and the Docker image's `HEALTHCHECK` relies on it. Docker therefore reports a server as healthy when its database is unreachable, its disk is full, or its import stream has failed and refuses every upload. Add a readiness check that covers the database, the queues and free disk space, and keep a separate check that only says the server is running. `docs/READINESS.md` lists the same gap under "Running and upgrading".

Source: When comparing Altitude's deployment and maintenance with Immich's

## Call a web address after each backup

`MINOR` · fix `LOW` · operations · 2026-12-23 13:36 EST

A failed or missed backup shows only inside Altitude: on the Backup page and as a mark in the nav. An optional web address, called after each backup with its outcome, would let a service such as Healthchecks or ntfy alert an Admin who is away, also when the server is down and no backup runs at all.

Source: When planning backup and Server restore

## Small gaps left in the Server restore

`MINOR` · fix `LOW` · Server restore · 2026-12-24 03:11 EST

Found when the Server restore was reviewed, and left as they are. None loses data. In `ServerRestore.scala` unless noted:

- The space for SQLite's database is checked on the Data directory's disk, also where `/data/db` is a volume of its own.
- `backup.json` is read whole before its format version, so a later format may be called damaged instead of newer.
- `adapt` names today's columns, but runs before the migration of an older Backup. It matters once there are migrations.
- If someone starts the server during a SQLite restore, the message says that the restore may be complete, which it is not.
- Each file is flushed to the disk on its own, which may add most of an hour for hundreds of thousands of files.
- On Windows, a virus scanner that has a new file open can make the last rename fail, and the copy is then deleted.
- If the lock file cannot be deleted, a complete restore is reported as failed.
- On Windows, a path that ends in a backslash inside quotes is refused with a stack trace.
- `docs/backup.md` does not say to restore only a Backup that you trust, though its SQL runs on the database.
- `ServerRestoreTests`: one check of the counts left out can hardly fail, and the failure after the files are in place and the lock of a second process have no test.

Source: When reviewing `plans/done/backup-and-server-restore.md`

## Seven `<p>` elements are used as flex rows

`MINOR` · fix `LOW` · semantic markup · 2026-12-24 14:17 EST

Seven `<p>` elements hold rows of controls or facts, not a sentence, and are laid out with flex. A `<div>` or a list would fit better. Under `altitude/views/`:

- `htmx/external_history.scala.html:148`
- `htmx/external_history_files.scala.html:97`
- `htmx/import_files.scala.html:48`
- `htmx/import_history.scala.html:59`
- `htmx/view_image_detail_modal.scala.html:88` and `:89`
- `includes/edit_panel.scala.html:148`

The `.panel-keys p` rules in `static/css/htmx/detail_panel.css` must change with the last three.

Source: When investigating the Trello card "Audit usage of the p tag"

## The nav doesn't fit a window narrower than about 1,080 px

`MINOR` · fix `MEDIUM` · responsive layout · 2026-12-24 15:33 EST

An Admin's nav needs about 1,080 px on User Preferences and 1,108 px on Library: Statistics, with icons alone and the dev-only Style Guide entry. In a narrower window every page with the nav scrolls sideways, and its content is laid out at the nav's width, not the window's. A third breakpoint could shorten or hide the name of the settings page in the Settings entry.

Source: When working on "Repo stats"

## Only the tests still need commons-dbutils

`MINOR` · fix `LOW` · dependencies · 2026-12-24 15:33 EST

Since PR #131 the app maps its rows itself, but the tests call the library's `QueryRunner` in about 20 places, mostly in `TestContext.scala`, so it stays a test dependency. A small helper over `RequestContext.getConn` that binds with `BaseDao.bind` would replace it.

Source: When fixing "Replace commons-dbutils with a small row mapper"

## Only tests set a metadata filter on a search

`MINOR` · fix `LOW` · dead code · 2026-12-24 18:06 EST

No request sets `SearchQuery.metadataFilters`; only tests do. The code in `SearchQueries` that builds those filters is therefore unused in the app. Remove it with its tests, unless a search by metadata value is planned.

Source: When fixing "Remove the Query operators that always throw"

## The smoke scripts don't check that a login survives a restart

`MINOR` · fix `LOW` · test coverage · 2026-12-24 18:06 EST

With sessions in the database (PR #138), a restart no longer logs anyone out. The smoke scripts still sign in again after the restart, so they would not notice if that broke. They could keep the cookie from before the stop and open a page with it.

Source: When fixing "Replace JPaseto tokens with database sessions"

## Purging a very large Trash is slow on PostgreSQL

`MEDIUM` · fix `UNCLEAR` · performance · 2026-12-25 08:20 EST

Purging 66,001 assets takes 7 to 10 minutes on PostgreSQL and about 1 minute on SQLite. The test "The Trash can be emptied even if its asset count exceeds the statement parameter limit" gives up after 10 minutes, so it failed when other suites kept the machine busy. PR #145 turned it off on both engines, and https://trello.com/c/pmb6RnVd is the card to turn it back on. A faster purge would make that easy. The cause is not known. Turning off PostgreSQL's wait for the disk at each commit made no difference (47 seconds for 8,001 assets, against 46 and 53). Trunk was as slow before PR #140.

Source: When running the full test suite on PRs #140 to #142

## "Unknown datasource" names no config key

`MINOR` · fix `TRIVIAL` · error handling · 2026-12-25 08:20 EST

A wrong `db.engine` stops the start with "Unknown datasource [x]", which names neither the key nor the values it accepts. The message is in `Daos.scala` and `TransactionManager.scala`.

Source: When fixing "Choose the database engine's DAOs once"

## No test covers the sort of assets left in Triage at the start

`MINOR` · fix `LOW` · test coverage · 2026-12-25 08:20 EST

If the server stops while Triage is being turned off, the next start sorts what is left (`TriageService.endTriageWhereOff`). No test calls it.

Source: When working on "Allow to disable major features"

## Restoring a Backup that holds Stacks was never tried

`MINOR` · fix `LOW` · test coverage · 2026-12-25 08:20 EST

An asset in a Stack refers to another asset of the same table (`stack_primary_id`). No test makes a Backup with a Stack in it and restores it. On PostgreSQL the order in which the rows come back could matter.

Source: When working on "Idea of a Set"

## Unload the import's models while nobody imports

`MINOR` · fix `MEDIUM` · memory · 2026-12-25 08:20 EST

A server that imports now and then keeps about 1.1 GB in use all the time for the import's models. They could be closed after some minutes without an import, and the next import would then start a little later. An early version of PR #142 did this for servers where Import was off (`OnDemand.scala` and `closeIdleModels` in commit `3916d75d4`). It was dropped when Import became a line in the config file.

Source: When working on "Option to disable import pipeline"

## docs/concurrency.md names only two of the four transactions that are retried after a deadlock

`MINOR` · fix `TRIVIAL` · documentation drift · 2026-12-25 08:20 EST

**Retried deadlocks** says that only an import's completion and a refresh run again. The sort of all of Triage and the face scan do too, since PR #140.

Source: When fixing "Reduce the service locator, starting with LibraryService"

## The External folder tests don't wait for the render of the Edit they save

`MINOR` · fix `LOW` · flaky test · 2026-12-25 08:20 EST

`workOn` in `ExternalDirectories.scala` saves an Edit and goes on. The render may then change `edit_rev` between two reads of the asset. That failed "A wrong path missing one file leaves assets untouched, and correcting the path preserves them" once. Rendering the Edit at once would fix it, as `ObjectStoreExportTests` does.

Source: When testing "Option to disable import pipeline"

## Tests of the services split from LibraryService still sit in its suites

`MINOR` · fix `LOW` · test organization · 2026-12-25 08:20 EST

PR #146 split `LibraryService` into six services. Some tests of the sort, Triage and purging are still in `LibraryServiceTests` and `LibraryServiceRecycleTests`.

Source: When fixing "Reduce the service locator, starting with LibraryService"

## The slow walk test fails when a CI machine stalls for 300 ms

`MINOR` · fix `LOW` · flaky test · 2026-12-25 11:02 EST

"A slow walk can finish as long as it continues making progress" (`ListingsTests.scala`) walks ten files at 100 ms each and allows a stall of 300 ms. A busy GitHub macOS runner paused for longer once, and the walk was reported as not answering. A larger gap between the two numbers would fix it.

Source: When GitHub's checks ran on PR #142

## The Triage index test insists on one of two equal indexes

`MINOR` · fix `LOW` · flaky test · 2026-12-25 11:02 EST

"The triage view reads the indexes of the triaged assets alone" (`SearchServiceTests.scala`) means to show that the Library is never read whole. On PostgreSQL its check of the flat page accepts `asset_triage_created` alone. With three triaged assets `asset_triage_date_taken` costs about the same, and the planner picked it in 1 of 9 full runs. Accepting either index, or seeding more triaged assets, would fix it.

Source: When running the full test suite on trunk after PR #146

## Warn about shortcuts that the browser keeps for itself

`MINOR` · fix `LOW` · keyboard shortcuts · 2026-12-25 12:58 EST

The shortcut editor accepts keys such as Ctrl/Cmd+W, T and N without a word. Browsers usually keep these for themselves, so the shortcut would never act. The editor could warn about them or refuse them.

Source: When investigating "Are all hot keys working?"

## Curation calls one action both "Recycle Bundle" and "Trash"

`MINOR` · fix `TRIVIAL` · wording · 2026-12-25 12:58 EST

The shortcut hint says "Recycle Bundle" (`curation_set.scala.html`), while the button for the same action says "Trash".

Source: When building the playground for "Shortcut keys get cut off in curation view"

## The server log doesn't say who moved, recycled or restored picked assets

`MINOR` · fix `TRIVIAL` · logging · 2026-12-28 15:10 EST

A move to an existing folder, a recycle and a restore of picked assets write no INFO line (`LibraryService.moveAssetsToFolder`, `recycled`, `restoreRecycledAssets`). Other changes, such as a date shift, write one with the number of assets. So the log can't show which account made these changes.

Source: When investigating "Detailed audit log"

## The External folder history leaves out moved, renamed and refreshed files

`MINOR` · fix `MEDIUM` · observability · 2026-12-28 15:10 EST

When a scan moves or renames an External asset with its file (`ExternalAssetService.placeExternalAssets`), or refreshes it from a rewritten file (`recordRefresh`), nothing is recorded for the user. A photo then changes with no trace of why.

Source: When investigating "Detailed audit log"

## Account events are stored but never shown or deleted

`MINOR` · fix `MEDIUM` · observability, data retention · 2026-12-28 15:10 EST

`AuditService` writes logins, password changes and account changes to `audit_event`, but no page shows them. Old rows are never deleted, so the table only grows, and the names and email addresses of deleted accounts stay in it.

Source: When investigating "Detailed audit log"

## Changing a Custom field value in Asset detail has no Undo

`MINOR` · fix `LOW` · consistency · 2026-12-28 15:10 EST

The same change made through a Batch op offers Undo. The Detail panel's changes (`CustomFieldValueService.addToOne`, `removeFromOne`, `clearOne`) don't.

Source: When investigating "Detailed audit log"

## Curation opened on picked assets says "No sequences left"

`MINOR` · fix `LOW` · user-facing text · 2026-12-28 20:38 EST

When Curation opens on selected assets, its header shows "No sequences left", though the user never asked for Sequences. Triage already did this, and Browse will too once PR #173 is merged.

Source: When working on "Curate Selection should be in Browse"

## No test runs the Undo of Remove from stack against another change at the same moment

`MINOR` · fix `LOW` · test coverage · 2026-12-29 14:03 EST

PR #180 adds an Undo to "Remove from stack" in asset details. No two-thread test on PostgreSQL checks that it waits for a move, a recycle or another Stack change of the same assets. It takes the same locks in the same order as the other Stack operations, so no fault is known. `StackOperationsTests` has such tests for stacking and could hold this one.

Source: When working on "Stack unstack undo"

## A Library whose Object store is gone for good can't be deleted

`MEDIUM` · fix `MEDIUM` · product decision · 2026-12-29 15:59 EST

A delete is refused while the Library's Object store can't be reached, which is right for an outage. If the bucket or the store is gone for good, the Library can never be deleted in the app. One way out is a second choice that deletes the records and says the files, if any, are left.

Source: When working on "Repository management" (PR #181)

## Delete a Library's Object store files in batches

`MINOR` · fix `LOW` · performance · 2026-12-29 15:59 EST

The removal sends one request per file, eight at a time, so a very large Library can take hours. The S3 API deletes up to 1,000 objects in one request, if the supported stores offer it.

Source: When working on "Repository management" (PR #181)

## Deleting a Library during an import logs two errors for each file left

`MINOR` · fix `LOW` · logging · 2026-12-29 15:59 EST

The import's remaining files fail, as they should, but each writes two errors to the log.

Source: When working on "Repository management" (PR #181)

## No page shows who changed a Setting, an Override or a Feature

`MINOR` · fix `MEDIUM` · observability · 2026-12-29 23:10 EST

`SettingsService.save` and `saveOverrides` write each change to the server's log alone, where only the account's ID says who made it. An Admin without access to the log can't find out who turned a Feature off.

Source: When investigating "Audit, recent changes, delayed undo"

## Thumbnails can be dragged when there is nowhere to drop them

`MINOR` · fix `LOW` · drag and drop · 2027-01-02 01:50 EST

If an account may organize but not recycle, and all explorer features and the Fields tab are off, thumbnails can still be dragged although no drop target exists (`static/js/dragdrop/index.js`). It should log no error. Found by reading the code, not seen happening.

Source: When fixing "Dragging an item in the Trash logs a JavaScript error"

## The check for a held Shift, Ctrl or Cmd key is repeated in five places

`MINOR` · fix `LOW` · duplication · 2027-01-02 01:50 EST

With PR #199, five places test the modifier keys of a click or drag themselves. Three of them could use `boxModeOf` of `static/js/search-results/box-selection.js`.

Source: When reviewing PR #199
