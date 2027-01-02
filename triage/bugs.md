# Bugs

## Faces in "Change cover image" can't be chosen by keyboard

`MINOR` · fix `LOW` · accessibility · 2026-12-21 08:39 EST

The faces in a person's "Change cover image" dialog are images with a click handler, so the keyboard can't reach or choose them.

Source: When building the person header playground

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

## A scan that stops early shows as "Scanned {name}" in the footer

`MINOR` · fix `MEDIUM` · misleading message · 2026-12-23 04:38 EST

A scan's walk stops early when its directory cannot be listed, is empty though it had originals, or holds one of the app's own directories. Its Background task still ends as finished, so the footer says "Scanned {name}", as after a scan that ran to its end. The feed gives no reason, so only the Watch folder's card or the External folder's dialog says what happened. Follow-up: `plans/todo/failure-scenarios.md`, whose answers on what an Admin is told should cover the footer.

Source: When checking the todo plans against the Background tasks work

## A purge's or a refresh's Background task never ends if its queue loses an asset

`MINOR` · fix `MEDIUM` · error handling · 2026-12-23 04:38 EST

The purge and refresh queues count their assets for a Background task. An asset that the queue's last-resort supervision drops (`QueuedPipeline.resumeOnFailure`) is never counted as settled, so its task shows as stalled and leaves the feed after an hour, and every later purge or refresh of that Library or External folder joins the same task, which stays short of its total until a restart. It has the same cause as "A file that fails outside a pipeline stage stays pending until a restart", above. `docs/READINESS.md` (Running and upgrading) proposes that the tally fail a task in which nothing has settled for a while.

Source: When checking the todo plans against the Background tasks work

## Add User puts the focus on the name field after a refusal, not on the first refused field

`MINOR` · fix `LOW` · keyboard focus · 2026-12-23 06:52 EST

After a refused Add User submission the form comes back with the focus on the name field, whichever field was refused. `account_form` always names `#field-accountName` as its autofocus selector, while **Adding a dialog** (`docs/ui/dialogs.md`, step 6) says a form of several fields names the first refused one. Seen with an empty username, a bad email and mismatched passwords; the templates and JS are the same on `trunk`.

Source: When checking refused forms in the browser for `plans/todo/dialog-form-refusals.md`

## Settings page loses keyboard focus after a refused save

`MINOR` · fix `LOW` · keyboard focus · 2026-12-23 06:52 EST

After Save is refused on the Settings page (for example "plenty" in a whole-number Setting), the form is replaced and the focus falls to `body`. Seen with a click on Save, on a branch that returns the same response as `trunk`; not checked on `trunk` itself.

Source: When checking refused forms in the browser for `plans/todo/dialog-form-refusals.md`

## A refresh stores Faces with no guard against a duplicate

`MINOR` · fix `LOW` · error handling · 2026-12-23 06:52 EST

`LibraryService.completeRefresh` stores Faces through the same `store` that `RecognizeFacesFlow` guards, and has no such guard. A `DuplicateException` from it would be classified as duplicate content (`DropCause.Kind.Duplicate`, once `plans/todo/import-drop-causes.md` is merged), which a refresh leaves unchanged with a DEBUG line on every scan. Not shown to be reachable.

Source: When executing `plans/todo/import-drop-causes.md`, which leaves it out of scope

## The note for an original that the refresh gave up on always blames the file

`MINOR` · fix `LOW` · user-facing messages · 2026-12-23 06:52 EST

`ORIGINAL_GIVEN_UP` and `ORIGINALS_GIVEN_UP` say the file "can no longer be read as an image or video", even when the refresh gave up after three database refusals or three failed reads.

Source: When executing `plans/todo/import-drop-causes.md`

## The parts of a cursor fingerprint are joined unescaped

`MINOR` · fix `LOW` · search correctness · 2026-12-23 09:35 EST

`SearchCursor.fingerprintOf` joins its parts with `|`, and `canonical` joins values with `,` and `;`. Search text or an ID that holds one of those characters could give two different searches the same fingerprint, so the cursor of one search would continue the other. This was already so before the fingerprint was derived from `SearchQuery.asked`.

Source: When executing `plans/todo/search-filters-one-value.md`

## The Add button of the add-to-album or add-to-Location dialog may do nothing when clicked as the dialog appears

`MINOR` · fix `UNCLEAR` · dialogs · 2026-12-23 10:55 EST

In a browser check driven by Playwright, a click on the Add button of the add-to-album or add-to-Location dialog sent no request when the click came the instant the dialog appeared. After a wait of 600 ms the click worked every time. The failure was seen under automation only and was not compared with trunk, so it may be older than the change being checked. A person would most likely meet it by pressing Enter as the dialog opens.

Source: When running the browser checks of `plans/todo/after-a-change.md` (pull request #106)

## A purge's Background task ends as finished even when assets could not be purged

`MEDIUM` · fix `LOW` · progress reporting · 2026-12-23 13:21 EST

`DeletePurgedFromDBFlow` settles every asset that reaches it, including one whose row could not be deleted, so the task ends as finished and the footer can say "All done" while assets are still marked for purging. Only the log says so. `plans/todo/object-store.md` makes this more likely: with its task 6, an asset whose files cannot be deleted also stays marked, so a purge during an outage would run quickly to its total and look successful.

Possible fix: let `QueueTally` record that an item failed, and end the key's task as `Failed` if any did.

Source: When comparing `plans/todo/object-store.md` with the progress feed (pull request #101)

## "Use files" and "Reset shortcuts" dialogs have extra space around their text

`MINOR` · fix `TRIVIAL` · UI consistency · 2026-12-24 14:17 EST

The dialogs in `take_over_files_dialog.scala.html` and `reset_shortcuts_dialog.scala.html` keep the browser's default paragraph margins, because no stylesheet has a rule for `#takeOverFiles` or `#resetShortcutsDialog`. Their text has 14px of extra space above and below, which the other dialogs don't have. This was measured on a copy of the markup, not in the running dialogs.

Possible fix: `margin: 0` on the paragraphs, plus a grid `row-gap` on the body of `#takeOverFiles`. The shared rule proposed in `improvement.md` ("Share one CSS rule for a popover dialog's sentence") could cover both.

Source: When investigating the Trello card "Audit usage of the p tag"

## After a fast flick, the next drag sometimes doesn't start

`MINOR` · fix `UNCLEAR` · drag and drop · 2026-12-24 15:33 EST

After an asset is dragged and let go in one fast flick, the next drag sometimes does not start. Trunk did the same before the drop target fix (PR #129), so that change did not cause it. The cause was not looked into.

Source: When fixing "Dragging a selection misaligns with drop target"

## An import and the face scan may create two People for one new person

`MINOR` · fix `MEDIUM` · concurrency · 2026-12-25 08:20 EST

An import matches faces to people one asset at a time, and so does the scan for missed faces (PR #140), but nothing keeps the two from running at once. If both meet the same new person at that moment, neither sees the other's Person yet, and each may create one. The user can merge the two. This comes from reading the code and was not reproduced.

Source: When working on "Allow to disable major features"

## The Folders help promises new photos even with Import off

`MINOR` · fix `TRIVIAL` · user-facing text · 2026-12-25 08:20 EST

The text under the Folders switch says that Watch folders and External folders "still import new photos" while Folders is off. Once a server can have Import turned off in its config file (PR #142), that is not true there: neither is scanned. The text is in `Feature.scala`.

Source: When working on "Option to disable import pipeline"

## A test about a deleted External folder failed once for no known reason

`MINOR` · fix `UNCLEAR` · flaky test · 2026-12-25 08:20 EST

The controller test "Only history routes serve a deleted External folder during recovery and report it as purged once it is gone" deleted a folder and found 0 assets instead of 1. It happened once, on 2026-12-24, and not again in several full runs or in almost 3,000 repeats of that step. If the app is at fault and not the test, deleting an External folder can miss an asset.

Source: When testing "Option to disable import pipeline"

## Space as the Previous or Next asset shortcut closes Asset detail

`MEDIUM` · fix `TRIVIAL` · keyboard shortcuts · 2026-12-25 12:58 EST

Give Next asset the Space key (a swap with Play), open a photo from the grid and press Space: Asset detail closes. `runDetailShortcut` (`static/js/global.js`) returns for these two shortcuts before `event.preventDefault()`, so Space also presses the focused × button. For the same reason the browser is not stopped from acting on keys such as Ctrl/Cmd+R. Calling `preventDefault` in that branch fixed the Space case in a trial.

Source: When investigating "Are all hot keys working?"

## Resetting Redo or Loupe in can silently undo another shortcut's change

`MEDIUM` · fix `LOW` · keyboard shortcuts · 2026-12-25 12:58 EST

Change Loupe in to G and Loupe out to `=`, then reset Loupe in: Loupe out goes back to `-` with no message. The same happens with Redo and Ctrl/Cmd+Y, and when the default is typed in the editor. `ShortcutService.reset` and `ShortcutKeys.taken` check the default key, but not the alias that comes back with it. `ShortcutKeys.parse` then drops the conflicting change.

Source: When investigating "Are all hot keys working?"

## With Play on another key, Space closes Asset detail

`MINOR` · fix `LOW` · keyboard shortcuts · 2026-12-25 12:58 EST

Asset detail opens with the focus on its × button. Once Play no longer uses Space, Space presses that button. Opening with the focus somewhere else would fix it.

Source: When investigating "Are all hot keys working?"

## Escape over the video player's help closes Asset detail too

`MINOR` · fix `LOW` · keyboard shortcuts · 2026-12-25 12:58 EST

Click the video player, press `?` for its help, then Escape: both the help and Asset detail close. The Escape chain in `static/js/global.js` does not know about the player's dialog, which is inside media-chrome.

Source: When investigating "Are all hot keys working?"

## The date calendar's arrow keys stop at 1 January while December is showing

`MINOR` · fix `UNCLEAR` · keyboard navigation · 2026-12-25 12:58 EST

In a date range field, press Enter, then the down arrow until 1 January. From there the arrows do nothing and each press logs a page error. Flatpickr 4.6.13 compares month numbers without the year when it shows two months (`showMonths` in `date-range.js`).

Source: When investigating "Are all hot keys working?"

## A page left open while a shortcut changes mixes old and new keys

`MINOR` · fix `LOW` · keyboard shortcuts · 2026-12-25 12:58 EST

The page answers to the old keys until it is reloaded, but the next asset opened in it shows the new keys in the Detail panel's legend. The page reads the keys once (`static/js/common/shortcuts.js`), and the legend comes from the server each time.

Source: When investigating "Are all hot keys working?"

## Recycle left and Recycle right can't be pressed on an AZERTY keyboard

`MINOR` · fix `MEDIUM` · keyboard shortcuts · 2026-12-25 12:58 EST

AZERTY types its digits with Shift, so Shift+1 is read as 1, which is Keep left. The default keys of Recycle left and Recycle right are therefore out of reach (`static/js/common/shortcut-keys.js`). Seen with simulated key events, not on a real keyboard.

Source: When investigating "Are all hot keys working?"

## A shortcut recorded with Option on a Mac may not work on Windows

`MINOR` · fix `MEDIUM` · keyboard shortcuts · 2026-12-25 12:58 EST

Option+1 on a Mac is recorded as "Alt+¡", the symbol it types, so the same account on Windows could not press it (`static/js/common/shortcut-keys.js`). Seen with simulated key events, not on real keyboards.

Source: When investigating "Are all hot keys working?"

## Several Edit sections stay visible after very fast tab switching

`MINOR` · fix `UNCLEAR` · Edit panel · 2026-12-25 12:58 EST

Click the Light tab and press the right arrow 8 times with no pause: up to four sections stay visible, and the page logs "u is not a function". It did not happen with 10 ms between presses. The sections use `x-show` in `edit_panel.scala.html`; the cause was not traced.

Source: When investigating "Are all hot keys working?"

## Keeping a frame in Curation pushes the right photo under the Sequences list

`MEDIUM` · fix `LOW` · responsive layout · 2026-12-25 12:58 EST

In a window 1280 px wide with the Sequences list open, keeping a frame pushes the right photo, its Trash button and Next under that list. At 1440 px it moves by 44 px. `#curationCompare` (`curation_set.css`) declares no column, so the footer's minimum width stretches it. In narrow windows the photos also change height as a frame is kept, against the rule in `docs/ui/curation.md`. The playground's designs fix both: `plans/curation-shortcut-panel-playground.html` on the branch `redesign-curation-shortcut-panel`.

Source: When building the playground for "Shortcut keys get cut off in curation view"

## Monospace text falls back to Courier in Chrome on a Mac

`MINOR` · fix `TRIVIAL` · fonts · 2026-12-25 12:58 EST

`--font-nav` (`core.css`) names no font that Chromium found on this Mac, so the nav and other text that uses it are drawn in Courier. Adding `Menlo` to the list should fix it.

Source: When building the playground for "Shortcut keys get cut off in curation view"

## The Library isolation test on refresh and rendering failed once

`MINOR` · fix `LOW` · flaky test · 2026-12-25 17:07 EST

"Another Library's asset cannot be refreshed or queued for rendering and loses no Face" (`RepositoryIsolationTests.scala`) failed once on PostgreSQL in a full run on a busy machine, then passed in a second full run and six runs alone. The Edit's row had `last_rev` 2 instead of 1 at the end. The setup renders the Edit itself so that the render queued by the save has nothing to write. That queued render may have started before and finished later. This was read from the rows and the code, not seen in a log. Waiting for the render queue to empty in the setup should fix it.

Source: When running the full test suite on PR #152

## The swapped-volumes test fails when macOS won't eject its disk image

`MINOR` · fix `LOW` · flaky test · 2026-12-28 15:48 EST

"Swapping mounted volumes with the same file names preserves the original assets" (`ExternalFolderDoubtTests.scala`) failed once on macOS CI, in the PostgreSQL suite: `hdiutil: couldn't eject "disk9" - Resource busy`, exit code 16. The test's `run` cancels the test when a disk command hangs, but fails it when the command answers that the disk is busy. Trying the eject again, or cancelling the test for that answer too, would fix it.

Source: When checking CI on PR #168

## The PR body hook rejects a valid body file followed by ";"

`MINOR` · fix `TRIVIAL` · developer tooling · 2026-12-28 20:38 EST

`.claude/hooks/check-pr-body.mjs` reads the path after `--body-file` up to the next space or quote. In `gh pr create --body-file /tmp/body.md; echo done`, it takes the `;` as part of the file name, doesn't find the file, and refuses the command. Leaving `;`, `&` and `|` out of an unquoted path would fix it.

Source: When working on "Curate Selection should be in Browse"

## Curation can bring back an old lone frame after a write with no answer

`MINOR` · fix `LOW` · error handling · 2026-12-29 03:38 EST

In the Curation queue, leaving a Sequence saves what its stage showed. Returning to the Sequence does not clear that saved view. If a later write there gets no answer, Try again shows the saved view, not the latest one. Example: leave frame X alone, go to the next Sequence, come back, show X beside Y, and trash Y. If that request times out, Try again shows X alone, and Enter then keeps X and trashes the others. Keep marks removed since the return can come back the same way. This was read from the code (`readQueueFrom` and `rememberedViews` in `curation.js`), not reproduced. Deleting the saved view once it is used should fix it.

Source: When reviewing PR #176

## The removal of a deleted Library can fail forever if its Object store refuses

`MINOR` · fix `LOW` · error handling · 2026-12-29 15:59 EST

The background removal needs the Library's marker on the Object store to name this server. Two cases never pass: a Backup taken during a removal and restored on a new server, and a store taken out of the config, or a bucket deleted, before the removal ends. The hidden rows then stay, and an error is logged every 10 minutes (`LibraryRemovalService`, `ObjectStoreService.deleteAll`). Read from the code, not reproduced.

Source: When working on "Repository management" (PR #181)

## An upload under way can leave a file behind when its Library is deleted

`MINOR` · fix `MEDIUM` · data handling · 2026-12-29 15:59 EST

The removal stops new uploads but does not wait for one that has started. If a large file is still uploading to an Object store as a small Library is removed, the file can arrive after the last cleanup and stay in the bucket with no record of it. Unfinished multipart uploads stay too. Read from the code, not reproduced.

Source: When working on "Repository management" (PR #181)

## Creating a Library and renaming another to the same name at once can deadlock on PostgreSQL

`MINOR` · fix `LOW` · concurrency · 2026-12-29 15:59 EST

`addRepositoryInContext` writes the name and then locks the Admins. `rename` locks the Admins and then writes the name. If both use one name at the same moment, one can end with a server error instead of "name taken". Locking the Admins first in both would fix it. Read from the code, not reproduced.

Source: When working on "Repository management" (PR #181)

## Freeing a deleted Library's Watch folder paths locks the rows in no set order

`MINOR` · fix `LOW` · concurrency · 2026-12-29 15:59 EST

`WatchFolderDao.freePaths` updates several rows without locking them in ID order first, which `docs/concurrency.md` asks for (**Adding a lock**). It could deadlock with an account write on the same Watch folders. No PostgreSQL test runs a Library's delete against an import, an account's delete or another Library's delete at the same moment. The deadlock is suspected, not reproduced.

Source: When working on "Repository management" (PR #181)

## An Admin's open page isn't told that its Library was deleted

`MINOR` · fix `TRIVIAL` · user feedback · 2026-12-29 15:59 EST

`RepositoryService.delete` tells only the accounts with a grant, and Admins have none. Their feeds stay open on a Library that is gone until they go to another page. No data leaks.

Source: When working on "Repository management" (PR #181)

## An account form open while a Library is removed can be refused as changed

`MINOR` · fix `LOW` · error handling · 2026-12-29 15:59 EST

Grants in a deleted Library count in the form's state until the removal ends (`UserService.editState`). A form opened before that and saved after it is refused with "account changed", though nobody changed the account.

Source: When working on "Repository management" (PR #181)

## Download in Asset detail gives no message when a stack's main asset can't be read

`MINOR` · fix `LOW` · error handling · 2026-12-29 23:10 EST

The Download button of PR #182 asks `ExportController.check` first, which answers for the whole Stack. If the file of the primary is gone but another member's can be read, the check passes, and the download then fails with a 404 that only the browser shows. This needs a Stack of External assets whose primary's file is away. Found by reading the code, not seen happening.

Source: When working on "Add download icon and single file download to detail"

## WebM and most MKV videos can't be imported

`MEDIUM` · fix `LOW` · import · 2026-12-30 10:03 EST

Tika reports WebM files and ordinary MKV files as `application/x-matroska`. The import takes only `image/*` and `video/*` types (`IntakeService.SUPPORTED_MEDIA_TYPES`), so it refuses them as unsupported. Seen by importing sample files. Only MKV files with an old mkvmerge-style header get through. A fix has to tell WebM from MKV, and `AssetType.fileExtension` already gives `webm` and `mkv` for their `video/` types.

Source: When reviewing "Store originals with a file extension" (PR #186)

## A Backup made before originals had file extensions restores without a warning, but its originals can't be opened

`MINOR` · fix `LOW` · backup · 2026-12-30 10:03 EST

PR #186 stores originals as `<asset-id>.<extension>`, and `Backup.FORMAT_VERSION` is still 1. So `ServerRestore` accepts an earlier Backup and restores its originals under their old names, which Altitude doesn't look for. No Preview is queued to be made again either. Refusing such a Backup would be clearer. Found by reading the code, not seen happening.

Source: When reviewing "Store originals with a file extension" (PR #186)

## The list of files that a Server restore left out can name a misnamed file as an original

`MINOR` · fix `LOW` · backup · 2026-12-30 10:03 EST

`ServerRestore.listLeftOut` takes any file under `files/` whose name starts with an asset's ID as its original. `BackupWriter.takeOut` asks for the exact name. If a misnamed file such as `<asset-id>.bak` is damaged in the Backup, the list tells the Admin to copy it back to a path that Altitude never reads, though the real original may have been restored. Found by reading the code, not seen happening.

Source: When reviewing "Store originals with a file extension" (PR #186)

## A Detail panel test expects the file name that the panel no longer shows

`MEDIUM` · fix `TRIVIAL` · tests · 2027-01-02 01:50 EST

`AssetActionControllerTests` "The Detail panel lists the asset's Faces with details and links, marks Hidden people and omits bad matches" expects the panel to include the asset's file name. PR #194 removed the File line from the panel, so the test fails every time on trunk, and with it `make test`. Drop the check, or put the name back if its removal was not intended.

Source: When running the full test suite on PRs #198 to #201

## A test run can report no failures although a test failed

`HIGH` · fix `UNCLEAR` · tests · 2027-01-02 01:50 EST

Two separate runs of `make test-sqlite` logged a test as `*** FAILED ***`, but ended with "failed 0" and exit code 0. At least one of them was a real failure, caused by a change under way. The controller suite did count its failure in a full run, so this may concern only some suites. The cause is not known. Until it is, search the log for `FAILED`.

Source: When fixing "External folder goes on hold for more than half of the files" and "Library History lists an External folder as Paused twice"

## The test that a missing file's asset becomes recoverable failed once

`MINOR` · fix `UNCLEAR` · flaky test · 2027-01-02 01:50 EST

"A missing file's asset becomes recoverable after two confirming scans or Admin removal" (`ExternalFolderRemovalTests.scala`) failed once in a full SQLite run: the stored removal time was two minutes before the time the test took at its start. It passed three times alone, and in a later full run on SQLite and PostgreSQL. That later run included PR #201, which changes this test and the clock helper it uses. The cause is not known.

Source: When fixing "Library History lists an External folder as Paused twice" (PR #200)

## An External folder can still go on hold for files that came back

`MINOR` · fix `HIGH` · External folders · 2027-01-02 01:50 EST

PR #201 stops counting a removed asset once it comes back. Files without an asset, such as sidecars and duplicates, still count for 24 hours after they return, because the database does not record which of them were removed. The same happens when only some of a removal's assets came back, or when another removal of the last 24 hours is still missing. The folder can then go on hold although few files are affected. Nothing is removed. A fix needs a schema change that records each removed file. Found by reading the code, not seen happening.

Source: When reviewing PR #201
