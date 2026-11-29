# Curation: defect fixes, by priority

## Scope

Curation end to end: Sequence assignment at import (`SequenceService`, `SequenceRule`, the `AssetDao` statements), the
image measurements and Scene embeddings that feed it, `CurationRule` and `CurationService`, the Curation routes, the
modal (`alpine/components/curation.js` and its helpers, its templates and CSS), the queue count, and Group by Sequence
with every way into Curation from the grid. Scala paths are relative to `altitude/src/altitude/core/`, JavaScript paths
to `altitude/static/js/`, unless they start with `altitude/` or `scripts/`.

Each item says what the code does, where, and the test that covers it. A test marked PostgreSQL guards a behaviour that
SQLite's one write connection serializes away. The JavaScript tests are Node tests under `scripts/test-js/`, of the
helpers the modal keeps apart from the DOM; the modal itself has no automated test.

Priorities:

- **P1**: a path that would recycle something the user did not choose, fail an import, or hide frames from the grid.
- **P2**: wrong state or misleading output with a workaround, or a cost that grows with the Library.
- **P3**: low impact, rare, or cosmetic.

No path loses a file for good: the trash holds whatever a recycle takes, and a Curation Undo puts back the frames, their
album and Location memberships and the Picks' Sequences. Every Curation and Sequence writer takes the Library's Sequence
turn (`AssetDao.lockSequences`) first and then locks the rows it writes in one pass in ID order, as the library
operations do. Recycle and restore go through `AssetRules.requireRecycle` as the grid's do, a foreign or unknown ID is a
404 before any 403 (`AssetPermissionTests` "Curation answers a foreign or unknown ID as not found, even beside one the
account may not curate"), and every Sequence and Curation statement carries `repository_id`.

## P1

### 1. A resolve judges its set on rows it holds locked

`CurationService.resolve` (`service/CurationService.scala:112-153`) reads the set unlocked only to learn the Picks'
Sequences, then locks the set's live rows and the live frames of those Sequences in one pass in ID order
(`AssetDao.lockLiveFrames`, `liveSequenceMembersStatement`, `dao/jdbc/AssetDao.scala:684-699`) and judges everything on
those rows. A Pick that is not live there refuses the whole resolve ("A Pick is no live asset of the repository"). The
body's `sequenceId` is optional (`routes/api/CurationController.scala:35-41`): a Sequence's set names the Sequence it
was read as, and recycles only the frames still in that Sequence or a Pick's (which a merge may have moved them to), so
a frame moved out of triage or kept by another resolve meanwhile stays; a selection names none and recycles its frames
wherever they are. The answer's `recycled` lists the frames actually recycled.

Tests: `CurationServiceTests` "A Sequence's resolve leaves a frame moved out of triage meanwhile, and a selection's
recycles it", "A Sequence's resolve leaves the frames another resolve kept meanwhile, and follows a merge of its
Sequence", "A resolve whose Pick a grid recycle takes meanwhile is refused and recycles nothing" (PostgreSQL).

### 2. A stage role that falls back never lands on the frame the other role holds

`stageOf` (`alpine/components/curation-stage.js:15-35`), which `showSet` (`curation.js:1074`) calls on every read of a
set, keeps the view's pinned and focused frames where they remain; a role whose frame is gone takes its opening frame,
and the other opening frame when that one is the frame the other role holds. A view that focused its pinned frame on
purpose is kept. A Bundle's recycling reads the set again in the current view, a stage frame's in `viewWithout`
(`:1044`). With two frames on the stage and no Pick, `keepIds` (`:610`) is empty, so Enter keeps nothing on a guess.

Tests: `curation-stage.test.mjs` "A focused frame gone falls back to its opening frame, or to the other one when that is
the pinned frame", "A pinned frame gone falls back to its opening frame, or to the other one when that is the focused
frame", "A role left undefined opens as a new set does, and never on the frame the other role holds".

### 3. "Person missing" takes a strict majority of the Sequence

`CurationRule.poorFaces` (`util/CurationRule.scala:89-111`) finds a Person missing from a frame only when the Person is
in a strict majority of the Sequence's frames (`foundIn * 2 > sequenceSize`). The frame lacks the Person, so that
majority is always at least two frames, and a two-frame Sequence never has a Person missing.

Tests: `CurationRuleTests` "Poor faces: a Person in half of a Sequence's frames, or in one of two, is missing from
none", "Poor faces: in a Sequence, a Person found in most of its frames and missing from this one".

### 4. A frame is judged by its best Face of each Person

`poorFaces` compares the frame's best Face quality of a Person with that Person's best in the other frames; `blurry`
(`:118-144`) judges, of a Person's Faces in the frame, the one that fares best against its similar-size comparison. So a
Person twice in every frame (twins, or two people merged into one) is compared as the face strip shows it
(`CurationSet.faceRows`).

Tests: `CurationRuleTests` "Poor faces: a Person twice in one frame is compared with the other frames, not with itself",
"Poor faces and Blurry: a frame is judged by its best Face of a Person, against the other frames' best".

### 5. The next page's cursor outlives the cell that carries it

Every removal of grid elements runs inside `keepingCursor` (`search-results/infinite-scroll.js:116-151`):
`removeAssetsFromGrid` (`assets/asset-actions.js:94`) and `dropRepeatedCells` (item 11). When the element carrying
`data-app-search-after` leaves, the cursor goes to the grid's last element left (`cursorHeirOf`,
`search-results/cells.js:55`): a cell, or the header of a group the next page continues, which `loadNextPage` reads
through `cursorHolderAfter`. A page spacer left last needs none, as its reload brings its own; `dropPage`
(`search-results/page-window.js:260`) hands its cursor on the same way. An element removed while its own next page is in
flight (`pendingPageLoads`) passes on the cursor that page was asked with once the request settles
(`continueWhenSettled`). A grid left empty with pages still to load is searched again.

Tests: `grid-cursor.test.mjs` "The cursor is on the last cell, or on the header it was handed to, and never on a
spacer", "A cursor whose cell left goes to the grid's last element: a cell, or the header of a group the next page
continues", "No element takes the cursor when a spacer is last, whose reload brings its own, or when nothing is left".
The in-flight hand-off has no automated test.

### 6. An import's assignment locks in the library operations' order, and a deadlock's victim runs again

`SequenceService.assign` (`service/SequenceService.scala:36-44`) takes the Sequence turn and reads the candidates
unlocked (`AssetDao.sequenceCandidatesStatement`, `:475`; `undatedSequenceCandidatesStatement`, `:521`). `locked`
(`:68-74`) then re-reads the matches through `AssetDao.lockSequenceFrames` (`dao/jdbc/AssetDao.scala:402`), which for a
merge also locks every member to be repointed, all in one pass in ID order, as a recycle, a move, a restore or a purge
locks its rows (`lockAssets`). `LibraryService.completeImport` (`service/LibraryService.scala:115`) share-locks the
owner's account first and runs in `TransactionManager.withTransactionRetryingDeadlocks`
(`transactions/TransactionManager.scala:304`): a run PostgreSQL ends with SQLState `40P01` rolls back and runs again in
a transaction of its own, up to `COMPLETION_ATTEMPTS` (3) runs, each retry a WARN naming the asset.

Tests: `SequenceServiceTests` "An assignment and a recycle of its candidates at once both commit", "A merge and a
recycle of a member outside the frame's window at once both commit", "A completing frame and a rename of its importer at
once both commit", "A completion PostgreSQL ends as a deadlock's victim runs again and commits once" (all PostgreSQL);
`TransactionManagerTests` "A write that a deadlock ends runs again in a transaction of its own, up to its attempts, and
a joined one never does".

## P2

### 7. A resolve and a reopen lock their rows in one pass

A resolve's one pass (item 1) holds its Picks, their Sequences' frames and every frame to recycle, a selection's frames
outside those Sequences included. `CurationService.reopen` (`:178-204`) takes the Sequence turn, then the folder tree's
turn that the restore takes (`FolderService.lockTree`), then locks the Picks it stamps and the frames it restores in one
pass in ID order (`AssetDao.lockCompleted`).

Tests: `CurationServiceTests` "A resolve and a recycle of frames of its set at once both commit", "A reopen and a move
of its frames at once both commit" (PostgreSQL).

### 8. A reopen puts back only what its outcome did

A resolve and a Curation recycle answer an Undo sealed by `UndoSigner` (`service/UndoSigner.scala`): a Base64url JSON
payload holding the `Restoration` (`models/Restoration.scala`: the frames recycled, each Pick's cleared Sequence, the
memberships removed, the recycle's `recycledAt`) with the Library, the account and an expiry
(`Const.Curation.UNDO_LIFETIME`, one day), signed with HMAC-SHA256 under a key derived from the instance's persisted
signing key. `reopen` takes the Undo alone; one sealed for another Library or account, expired, rewritten or unsigned is
refused as "This Undo is no longer valid", a 400. It restores only the frames the outcome recycled, never one in the
trash before it. `stampBack` (`:227-235`) puts a Pick back only when it is a still image in triage with no Sequence, and
only into a Sequence some frame still carries or that gets two Picks or more back. A write whose answer is lost is never
sent again: Curation reads the set again (item 28).

Tests: `CurationServiceTests` "A reopen brings back the frames and the Sequences a resolve cleared", "A Pick moved into
a folder before a reopen stays sorted", "A reopen leaves a Pick that a later frame of its burst paired with in the
Sequence they formed", "A reopen puts a Pick back only in a Sequence it would not be alone in", "A resolve with no
Picks, overlapping lists or a Pick that is not live, or a reopen by no outcome's Undo, is refused";
`CurationControllerTests` "A refused outcome is a JSON 400 that changes nothing".

### 9. Undo of a recycling gives back its Picks

`undo` (`curation.js:1904`) reads the set on show again in `viewAfterUndo` (`alpine/components/curation-stage.js:43`):
the current view, the stage frame back where the recycling took it from, and the Picks of the view the recycling left
that the Undo restored, beside the Picks made since.

Test: `curation-stage.test.mjs` "A recycling's Undo gives back the Picks it took, beside the Picks made since, and the
stage frame its place".

### 10. Group by Sequence orders groups by a key no recycle or restore moves

`SearchQueries.groupedBySequence` (`dao/sql/search/SearchQueries.scala:540`) orders groups by each matching Sequence's
first capture over every frame carrying it, the trash's included and whatever the search matches of it, then by its ID.
`afterSequence` (`:566`) tells the anchor's own Sequence by ID before it compares that key. The header names the
Sequence by the same first capture, which may be a recycled frame's. The key moves only when the frames carrying the
Sequence change: a move out of triage of its earliest frames, a Curation Undo putting an earlier Pick back, a merge at
import, a purge. A group already shown can then come again after the cursor, and the grid drops each cell it already
shows as the page lands (`dropRepeatedCells`, item 11).

Tests: `SearchCursorTests` "Recycling the frame that set a Sequence's first capture moves no group, so nothing of it
repeats", "Restoring a Sequence's earliest frame moves no group, so none is skipped", "Moving a Sequence's earliest
frame out of it moves its group, so the next page repeats what was shown of it"; `SearchGroupingTests` "Sequence groups
are in the order of their first capture, whatever its frames, with No sequence last".

### 11. An appended page brings no second cell of an asset

`dropRepeatedCells` (`search-results/infinite-scroll.js:249-284`) drops each arriving cell whose ID the grid already
shows, inside `keepingCursor`, and an arriving header left with no cell under it unless it holds the cursor. A Pick a
resolve cleared keeps its cell under its old header, and its later match under No sequence is dropped. The footer total
and the headers' counts are the server's counts of matches, which a repeat does not change. No automated test covers the
client side.

### 12. Closing Curation searches again when the cells cannot tell the counts

The `curationClosed` listener (`listeners/curation.js:211-239`) runs the search again when the map shows, when any
recycled ID has no cell (a walk of the queue leaves most frames on pages not loaded), under Curate own alone (a Curate
button counts the account's own frames, `CurationService.curatableFrameCounts`), and when a write's outcome is unknown.
Otherwise it removes the recycled cells (`removeAssetsFromGrid`) and the cleared Sequences' Curate buttons
(`removeCurateButtons`). Asset detail opened from the Detail panel resumes once that search answers, on the asset's cell
in the new grid (`resumeAssetDetail`). No automated test.

### 13. A Curation recycling's Undo puts back album and Location memberships

`LibraryService.recycleAssets` (`service/LibraryService.scala:429-454`) stamps the recycled rows with one `recycled_at`,
reads their album and Location memberships before it removes them, and answers both (`RecycleResult`); the Undo carries
them (item 8). `reopen` restores only the frames whose `recycled_at` is still the outcome's (`AssetDao.getRecycledAt`),
so an Undo replayed after its frames were restored and recycled again restores nothing. The frames that leave the trash
go back into the albums and Locations that still exist (`MembershipService.restoreMemberships`). A restore and a move
out of the trash clear the stamp. The footer note (`recycledInAlbumOrLocationNote`, `curation.js:633`) says that
recycling takes a frame out of its album or Location and only Undo puts it back. The grid's own Recycle and restore put
back no membership.

Tests: `CurationServiceTests` "A reopen puts the recycled frames back in the albums and Locations they left, a Curation
recycling's as well", "A recycle stamps its frames with one moment, which a restore and a move out of the trash clear",
"An Undo replayed after its frames were restored and recycled again restores nothing and puts nothing back";
`CurationControllerTests` "Recycle answers the frames it recycled and an Undo that puts them back in their albums".

### 14. The Loupe shows the frame on show, one rung per notch, at device pixels

- A pane loading a new frame shows no lens (`.pane.loading .loupe`, `altitude/static/css/htmx/curation_set.css:303-306`;
  `isPaneLoading`, `curation.js:658`), and the Loupe redraws on the new image's `load` (`onImageSettled`).
- The wheel steps one rung per `WHEEL_STEP_PX` (100 px) of scroll it adds up (`wheelStepper`, `common/loupe.js:191`); a
  mouse wheel's notch is one rung, and a turn of direction or a pause of `WHEEL_IDLE_MS` (250 ms) starts the sum again.
- A level counts device pixels per original pixel (`measureLens`, `:326`): the background is sized in device pixels and
  placed on their grid, so 100% is pixel-exact at any `devicePixelRatio`.

Tests: `loupe.test.mjs` "A wheel's notch is one rung, and a swipe climbs as far as it scrolls", "A turn of direction
starts the sum again, and a wheel in lines or pages steps by the same distance", "A pause ends a gesture, so what it
scrolled short of a rung does not carry into the next", "A mouse wheel's notch is a rung whatever its size, while a
trackpad's deltas add up", "A level at or below the pane's own scale shows the next rung above it, in device pixels",
"At 100% each original pixel is one device pixel, laid on the device grid at any display scaling".

### 15. A date with no time, and a modification time, date an image but pair none

`CaptureDateResolver` (`util/CaptureDateResolver.scala:60-94`) records an XMP creation date with no time of day as
`XmpDateOnly` and `xmp:ModifyDate` as `XmpModifyDate` (`models/CaptureDateSource.scala`), both below every source with a
time of day. Neither is in `SequenceRule.CameraClockSources` (`util/SequenceRule.scala:23-28`), so an image dated by one
is neither dated nor undated for the rule and joins no Sequence.

Tests: `CaptureDateResolverTests` "An XMP date with no time and the XMP modification time give way to any capture time
with a time of day"; `SequenceRuleTests` "An image is eligible when it is a triaged still with a hash and a camera or
file-name time, or no time at all".

### 16. Blurry's "similar size" is judged at the measurement box

`CurationRule.isSimilarSize` (`util/CurationRule.scala:210-216`) scales each Face's box area by its frame's fit into the
1280 box (`ImageMeasurement.fitScale`, `util/ImageMeasurement.scala:134-135`, never above 1), so a face framed alike in
a 45 MP frame and a 12 MP one is compared, and one of the same pixel width is not.

Test: `CurationRuleTests` "Blurry: a similar size is judged at the measurement box, so frames of two resolutions compare
by their framing".

### 17. Import, queue and walk costs are bounded

- **Dated candidates.** `sequence.max_gap_ms` is a whole number from 1 to 600,000 (10 minutes;
  `models/Settings.scala:328-334`). `sequenceCandidatesStatement` tests the owner, the size, the camera model and the
  source in SQL and takes no lock; `getSequenceCandidates` streams the rows and keeps only the matches' embeddings.
- **Undated cap.** A fixed `Const.Sequence.UNDATED_CANDIDATES` (10,000), walked newest first through
  `asset_triage_undated` (repository, owner, width, height, import time).
- **Sequence index.** `asset_sequence ON asset (repository_id, sequence_id) WHERE sequence_id IS NOT NULL`, in both
  `all.sql` schemas; the queue, its count, a set's window, a resolve's locking read and the grouped pages read through
  it.
- **Read-ahead.** `createReadAhead` (`alpine/components/curation-read-ahead.js:42`) reads the next open row's set once,
  in the last move's direction, and preloads its opening frames; the walk takes that fragment when it reaches the row,
  awaiting a read still on its way, so each set is rendered once (`preloadNextSet`, `curation.js:1499`). A set is taken
  only within `PRELOADED_SET_LIFETIME_MS` (60 s) and with no write to its Sequence since (`readAhead.forget` on each
  write); one not taken stops its image loads (`stopImages`).

Tests: `SequenceServiceTests` "The dated read returns only the matches at the frame's size and on its camera, and counts
the rows it scanned", "The undated read returns only the matches and counts the rows it scanned", "A service built with
a cap of one compares the newest undated frame only", "The candidates are read through the triage capture-day index" and
"The undated candidates are walked backwards through the undated triage index" (Slow); `CurationServiceTests` "The
queue, its count, a Sequence's window and its count, and a resolve's locking read go through the Sequence index" (Slow);
`SearchGroupingTests` "A page grouped by Sequence reads its frames and counts through the Sequence index" (Slow);
`SettingsServiceTests` "The hash distance and the Sequence gap are capped, and an uncapped whole number takes any large
value"; `curation-read-ahead.test.mjs` (nine tests).

## P3

18. **Only a measured frame is "The only frame with no problem".** `CurationSet.soleContender`
    (`models/CurationSet.scala:100-102`) requires the sole Contender to be measured. Test: `CurationRuleTests` "An
    unmeasured frame is a Contender whatever its Faces, and its Faces still count for the others".
19. **A notice says which readings hold for every frame.** `CurationRule.noticeOf` (`util/CurationRule.scala:185-191`)
    names the tests every frame fails, else every test some frame fails with `anyOf`, each at its mildest reading; the
    set reads "Every frame is Too dark: …" or "Every frame is Too dark by one of: …", each reading with its limit
    (`altitude/views/htmx/curation_set.scala.html:52-54`). Tests: `CurationRuleTests` "Notices: every frame by different
    tests is still a notice, naming a test all share when there is one"; `CurationActionControllerTests` "A notice says
    when each frame is past only one of its readings, and every reason reads its numbers apart".
20. **No threshold flags every frame.** `curation.face_quality_gap` is above 0, `clipped_fraction`, `crushed_fraction`
    and `luminance_gap` above 0 and at most 1 (`minExclusive`, `models/Settings.scala:366-423`), and a `CrossRule`
    (`:539-545`) keeps the dark limit under the bright one, reported on the field that was submitted. Tests:
    `SettingsServiceTests` "The Curation thresholds are Live settings of the Triage section, and a test that flags at a
    value takes no 0", "The dark limit is under the bright limit".
21. **Reasons read their numbers apart.** `ReadingFormat` (`util/ReadingFormat.scala`), which the set's template uses,
    writes in `Locale.ROOT` with the fewest decimals at which a reading tells from its limit on the right side of it and
    no nonzero number reads as 0. Tests: `ReadingFormatTests` (three tests); `CurationActionControllerTests` as in 19.
22. **The ID lists of `resolve` and `recycle` are capped.** `requireSetSize` (`service/CurationService.scala:246-248`)
    refuses more than `Const.Curation.MAX_SET_FRAMES` (100) IDs before anything is read, a 400. Test:
    `CurationControllerTests` "A refused outcome is a JSON 400 that changes nothing".
23. **The Detail panel's Curation row is the viewer's.** `setSizeOf` (`:55-63`) answers none for another account's frame
    under Curate own. Test: `AssetPermissionTests` "Curate own is shown only its own frames in Curation".
24. **A tampered cursor is a 400.** `SearchQueries.cursorKey` (`dao/sql/search/SearchQueries.scala:882-888`) turns a key
    that does not parse into `SearchCursor.malformed`, as `SearchCursor`'s decoding does for the rest of the token, and
    `SearchResultsController` answers a `SearchCursorException` with a 400. Tests: `SearchCursorTests` "A cursor is
    rejected for a different scope or ordering, and when malformed", "A cursor whose values were edited is refused for
    the search it names".
25. **The asset API parses its bodies inside `answeringJson`.** Every route of `routes/api/AssetController.scala` reads
    its IDs with `uuidsOf` and `uuidOf`, so a malformed body or an ID that is no UUID is a JSON 400 that reaches no
    statement. Tests: `AssetControllerTests` "A malformed body, or an ID that is not a UUID, is a JSON 400 on every
    asset route and changes nothing"; `BaseControllerTests` "A JSON route's bad request is a JSON 400 saying why, as a
    plain-text route's is".
26. **A double click on a write acts once.** `dropRepeatedClick` (`curation.js:1230`), through
    `createRepeatedClickGuard` (`alpine/components/curation-input.js:51`), drops the later clicks on any button of a run
    that began on a write's control (`data-app-click-once`: Recycle, Resolve, Keep all, Undo). Only the arrows and the
    Loupe's steps repeat on a held key. Test: `curation-input.test.mjs` "A double click's later clicks are dropped only
    after a first click on a write, wherever they land".
27. **Try again never stays on a done row.** With no set on show, `readQueueFrom` (`curation.js:1368`) reads on from the
    move's starting row as after an outcome, so the walk shows a set or the end state. No automated test.
28. **Every Curation request and write is bounded.** Every request gives up after `REQUEST_TIMEOUT_MS` (60 s,
    `alpine/components/curation-writes.js:13`), the shell's load included (`loadCurationShell`). On the server each
    write runs in `TransactionManager.withTransactionWithin(Const.Curation.WRITE_LIMIT)` (45 s,
    `transactions/TransactionManager.scala:289`): the connection's borrow (on SQLite, the one write connection) waits no
    longer than the time left, each statement first takes the time left (`transactions/DeadlineConnection.scala`, on
    PostgreSQL as `SET LOCAL lock_timeout` and `statement_timeout`), and a wait run out rolls back and is a
    `LibraryBusyException`, a 409. While a write is out the shell is `aria-busy` and the header's spinner shows after a
    second (`postWrite`, `curation.js:1708`). A write with no answer of the server's own (`isOutcomeUnknown`) leaves the
    unread state, whose Try again reads the set again. `onClosed` (`:1741`) tells the grid at once; with a write out it
    searches again on close and once more when the write settles (`curationWriteSettled`). Tests:
    `curation-writes.test.mjs` (two tests); `TransactionManagerTests` "A write within a limit gives up once its waits
    together pass the limit, saving nothing", "A write within a limit waits for a pooled connection no longer than its
    limit"; `CurationServiceTests` "A Curation write that cannot have the database within its limit gives up and saves
    nothing"; `BaseControllerTests` "A write that gave up on a busy library is a 409 saying so, JSON or plain text".
29. **Keys work on any layout.** `curationKeyOf` (`alpine/components/curation-input.js:22`) names a letter of another
    script by its QWERTY place (`event.code`), Shift+1 and Shift+2 by code, and any other key with Shift held as
    nothing, so Shift+Enter does not resolve. Tests: `curation-input.test.mjs` "A letter is the letter it types, and on
    another script's layout the letter of its place", "Shift+1 and Shift+2 recycle, AZERTY's shifted digit picks, and
    Shift with any other key is nothing", "The other keys are their names, lowercased".
30. **Accessibility.** Sequence rail rows are buttons, the rail one Tab stop moved by the arrows (`paintRailTabStop`,
    `moveRailFocus`), a done row `aria-disabled` (`altitude/views/htmx/curation_queue.scala.html:16-24`); the Pinned,
    Keep and Dealt with marks are `role="img"` with an `aria-label`; the focused frame's preview is `aria-current`
    (`altitude/views/htmx/curation_set.scala.html:100-103`); L shows the Loupe over the focused frame's center, and +
    (or =) and - step it. No automated test.
31. **Native and browser memory.** `ImageUtil.decode` (`util/ImageUtil.scala:38-44`) releases its `MatOfByte` at once,
    and `ImageUtil.encodePng` its own, which `FaceDetectionService` uses for the face crops. DINOv2's center crop crops
    a source longer than 16:1 before it resizes (`OnnxSceneEmbedder.CROP_FIRST_ASPECT`, `util/SceneEmbedder.scala`). A
    strip past about 2560:1 keeps one pixel across in `ImageMeasurement.fitToBox`, so it is measured and hashed. The
    modal keeps the last `CLIPPING_READS_KEPT` (4) Clipping reads (`clippingOf`, `curation.js:750`). Tests:
    `SceneEmbedderTests` "DINOv2 crops an image longer than 16:1 before it resizes, and fits one at 16:1 whole as
    before"; `ImageMeasurementTests` "A strip too thin to keep a pixel across when fitted is measured, with its hash".
32. **A Sequence is one owner's.** `SequenceRule.matches` (`util/SequenceRule.scala:61-65`) requires one owner, the
    account that imported both frames (or the Admin its assets moved to), and both candidate statements bind the owner
    (`sequenceCandidatesWhere`, `dao/jdbc/AssetDao.scala`); `completeImport` pairs by the owner the row holds. Tests:
    `SequenceRuleTests` "Frames of two owners never match, dated or undated, however alike"; `SequenceServiceTests` "A
    frame of another account does not pair, dated or undated, and is never scanned", "A frame whose account is deleted
    during its import pairs as the Admin's frame it became".
33. **Small accuracies.**
    - The report's "Kept N, recycled M" (`settle`, `curation.js:1787`) takes M from the answer's `recycled`; N is the
      Picks, all kept, since a resolve with a Pick that is not live is refused whole (item 1, and its tests).
    - A rail row's count and cover follow each read of its set (`paintQueueRow`, `:1148`, from `data-sequence-frames`
      and `data-cover-src`).
    - The two stage strips share the taller Histogram's scale (`histogramOf`, `:682`; `onSharedScale`,
      `common/histogram.js:73`). Test: `histogram.test.mjs` "Two Histograms share the scale of the taller: the lower one
      shrinks and the taller stays".
    - `preloadOnly` (`:388`) leaves the just-focused frame's preload running, as its pane takes the same request.
    - `onImageSettled` (`:724`) passes over an event of a source the image has left (`!imageEl.complete`).
    - Asset detail resumes after Curation only when no dialog is active or opening (`isModalActiveOrOpening`,
      `common/modal.js:98`).

## Verification

`make test` runs the Node tests (`node --test 'scripts/test-js/*.test.mjs'`) and the suite bundles on both engines,
the Slow tests left out; `make test-with-slow` runs those too. A PostgreSQL test runs under `make test-psql`, or tagged
focused under `make test-focused-psql`.
