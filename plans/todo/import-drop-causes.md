# Classify each import failure once

## Goals

- Classify each import failure once and record its kind, the reason shown in Import history, and how to log it.
- Every caller uses the same failure classification and maps it to its own outcome. `WatchFolderService` alone
  decides when a file is `handled`, the state that permits deletion of a user's file.
- A server shutdown during Import leaves the Watch folder file's retry count unchanged.
- Fix three reachable outcomes, each with a test that fails first. The type change also rules out drops with no cause.

## In plain words

When a file fails to import, the app decides whether to try again. An undecodable file gets no retry. A full disk or
server shutdown leaves the file eligible for another try without counting an attempt. Most other failures count as
one attempt, up to a limit of three. Today eight places classify failures and disagree on some of them. A server
shutdown currently counts as an attempt for Watch folder files.

Classify the failure once. Each caller uses that kind to decide whether to retry, count an attempt, or stop.

| Kind of failure | The Import history says | A Watch folder | An External folder |
|---|---|---|---|
| The Library has it already | Duplicate | The outcome depends on where the existing copy is stored | Duplicate |
| Its type is not supported | Unsupported | Never tries again | Never tries again |
| It cannot be decoded | Failed | Never tries again | Never tries again |
| Its folder has an External folder's name | Failed | Retries later without counting an attempt | Cannot happen |
| Not the file's fault | Failed | Unchanged | Unchanged |
| The file's fault, or unknown | Failed | Counts an attempt | Counts an attempt |

The exact verdicts, with their exceptions, are in the table under **The deepened module**.

## Where this comes from

An architecture review named this as a deepening candidate. Paths are under `altitude/src/altitude/core/`. Checked in
the code:

- `PipelineUtils.guarded` makes whatever a stage throws the cause of a drop (`InvalidAsset.cause`). Eight matches in
  five files then judge it: `isExpectedDrop`, `isStoreFailing` and `dropReason` (`pipeline/PipelineUtils.scala`),
  `whatBecame` (`service/WatchFolderService.scala`), `isNoFaultOfFile` and `failed`
  (`service/scan/ExternalRefreshes.scala`), `settle` (`service/scan/ExternalScan.scala`) and `settleDropped`
  (`service/ImportService.scala`). Five more places ask them: `AssetErrorLoggingSink`, `WatchFolderService.take`,
  `ScanRun.offerAll`, `ImportService.upload` and `LibraryService.addAsset`.
- `UnsupportedMediaTypeException | ImageException | VideoException` is written out in four of the matches.
- `whatBecame` tells two `ImportDestinationException`s apart by message text. The text takes two hops to get there:
  `FolderService.nameTaken` puts `FOLDER_NAME_EXTERNAL` into a `DuplicateException`, and `LibraryService.sortInto` wraps
  that message into the new exception's.
- `docs/import.md` disagrees with itself: **Do** says four places, **Failures** says five.
- Past causes show the cost. `SceneEmbedderClosedException` was added to `PipelineUtils` (commit 7fb3fc79) and later to
  `isNoFaultOfFile` (1ae12068). `whatBecame`, which was there both times, never got it.

If the import queue outlasts shutdown, the Scene embedder can close while an image is still waiting. `Altitude.cleanup`
stops scans and tries to drain the queues before closing the embedder, then closes the database. If the drain times
out, `AssetService.measureImage` rethrows the failure, the pipeline records "Interrupted by a restart", and
`WatchFolderService.settled` receives the cause. `whatBecame` falls back to `fileDao.failed`, which counts an attempt
while the database pool is still open. Three interruptions can stop retries for a valid file. **The states of a file**
(`docs/watch-folders.md`) already specifies that shutdown leaves the file's state and retry count unchanged. External
folder tests cover that behavior.

### The matrix today

"Unchanged" means no state update or retry attempt. ° marks an unreachable outcome. Bold marks an unintended outcome.

| Cause | Log | Reason recorded in Import history | Import file | Watch folder | External import | Refresh |
|---|---|---|---|---|---|---|
| `DuplicateException` | INFO | the copy's place | `duplicate` of a completed asset, else `failed` | by the copy: `handled`; `final` for an External asset's or the asset's own stored file; unchanged with none | `duplicate` with a completed copy, else unchanged | unchanged |
| `UnsupportedMediaTypeException` | INFO | fixed | `unsupported` | `final` | `final` | stop retrying immediately |
| `ImageException`, `VideoException` | INFO | fixed | `failed` | `final` | `final` | stop retrying immediately |
| `SamePersonDetectedTwiceException` | INFO | fixed | `failed` | attempt | attempt | ° |
| `ImporterUnavailableException` | INFO | its message | `failed` | unchanged | unchanged | unchanged |
| `ImportDestinationException`: destination in the Trash | INFO | its message | `failed` | unchanged | attempt ° | ° |
| the same: an External folder in the way | INFO | its message | `failed` | `retry`, no attempt | attempt ° | ° |
| the same: a name refused or taken | INFO | its message | `failed` | attempt | attempt | ° |
| `ExternalFolderClosedException`, `FileChangedException` | INFO | its message | `failed` | attempt ° | unchanged | unchanged |
| `SceneEmbedderClosedException` | INFO | "Interrupted by a restart" | `failed` | **attempt** | unchanged | unchanged |
| `UnreadableFileException` | ERROR | fixed | `failed` | attempt | attempt | attempt |
| `StorageException` | ERROR | "Storage error" | `failed` | unchanged | unchanged | unchanged |
| `SQLException`, the database's own failure | ERROR | "Unknown error" | `failed` | unchanged | unchanged | unchanged |
| `SQLException`, a refusal (`BaseDao.isRefusal`) | ERROR | "Unknown error" | `failed` | attempt | attempt | **unchanged** |
| `QueryTimeoutException` (PostgreSQL's read limit) | ERROR | "Unknown error" | `failed` | **attempt** | **attempt** | attempt ° |
| any other cause | ERROR | "Unknown error" | `failed` | attempt | attempt | attempt |
| `QueueRefusedException` (never a stage's) | by the queue | fixed | `failed` | unchanged, by `ScanRun.offerAll` | unchanged | unchanged |
| no cause (`InvalidAsset.cause` is an `Option`) ° | none | "Unknown error" | `failed` | **`handled`: reads as imported** | nothing | nothing |

Deliberate differences, each recorded in a guide or a comment, all kept:

- A Watch folder's duplicate of an External asset is `final`, never `handled` (**Do**, `docs/watch-folders.md`).
- Unsupported and undecodable files are both `final` for the scans (**Do**, `docs/import.md`), but only the first is the
  Import file outcome `unsupported` (`CONTEXT.md`).
- A destination in the Trash leaves a Watch folder's file as it was, and an External folder in the way makes it `retry`
  with no attempt (**The states of a file**; **An External folder in the way**, `docs/import.md`).
- A refresh leaves a duplicate as it was, for `Losses` to judge (`ExternalRefreshes.failed`).
- A cause that no match names counts an attempt (**Do**, `docs/watch-folders.md`; the table in **Failures**).

Unrecorded, but kept: an uncreatable folder name and `SamePersonDetectedTwiceException` count attempts, though neither
passes on a second try; `UnreadableFileException` is logged with its stack trace, though it is an anticipated cause.

Accidental:

1. **Watch folder shutdown.** Three interrupted imports can exhaust retries for a valid file.
2. **Refresh, a refused write.** `failed` matches any `SQLException`, while its comment and `docs/external-folders.md`
   describe database failures. When the database rejects an update to a changed original, every scan retries it and
   logs a WARN without counting an attempt or adding it to the scan summary.
3. **PostgreSQL read timeout.** PostgreSQL read timeouts currently count against the file. `QueryTimeoutException`
   falls outside `isStoreFailing`'s `SQLException` check, even though `BaseDao.isRefusal` treats database overload
   as a database failure. This has not been observed in practice.

The existing type also allows an `InvalidAsset` without a cause to be treated as a successful import by scan callers.
Every current drop includes a cause.

## Decisions

| # | Question | Decision |
|---|---|---|
| D1 | What is shared? | A cause's kind, reason and log level. Never an asker's state. |
| D2 | The kinds | Six: `Duplicate`, `Unsupported`, `Undecodable`, `ExternalInTheWay`, `NoFaultOfFile`, `FaultOfFile`. |
| D3 | Is a failing store its own kind? | No. It is `NoFaultOfFile`: no asker gives it another state. The refresh's WARN for it follows `isExpected`. |
| D4 | Where, and what is it called? | `pipeline/DropCause.scala`: `DropCause`, with `DropCause.Kind` and `DropCause.of`. No glossary term: "drop" is the guides' word for code, and users read Import file outcomes. |
| D5 | When is the failure classified? | Classify the exception when the drop is created. `InvalidAsset.cause` becomes a required `DropCause`. |
| D6 | Reason and log level | They sit in the cause's row beside its kind. Neither follows from the kind. |
| D7 | A cause with no row | `FaultOfFile`, "Unknown error", ERROR with its stack trace: today's default for every asker, in one line. |
| D8 | How is it exhaustive? | `Kind` is a closed enum, and every caller matches each kind explicitly. A non-exhaustive match becomes a compile error. A table-driven unit test covers every listed exception and the fallback. |
| D9 | `BaseDao.isRefusal` | It moves behind `DropCause.of`, its one caller. |
| D10 | The two `ImportDestinationException`s | One type that carries `why`: `InTrash`, `ExternalInTheWay` or `Uncreatable`. No asker reads a message. |
| D11 | How does `sortInto` identify an External folder name conflict? | Recheck the name conflict with `ImportService.externalInTheWay` while import completion holds the folder-tree turn. External folder creation and rename acquire the same turn. |
| D12 | Failures before the pipeline | `WatchFolderService.take`, `ImportService.upload` and `ScanRun.offerAll` judge theirs with `DropCause.of` too. |
| D13 | The Watch folder bug | Fixed first, alone, by one case in `whatBecame`. The refactor then removes the case. |
| D14 | The other accidental verdicts | Fixed before the refactor, in today's code, so that the refactor changes no reachable verdict. |
| D15 | Cells that cannot be reached | Each takes the verdict of its kind (**Risks**). |
| D16 | Are the askers' mappings unit-tested? | No. They stay private: integration tests prove one case per kind per asker. |

## The deepened module

`DropCause` answers one question: what does this failure mean for the file? A caller hands it a `Throwable` and gets a
value with four facts. Outside it, nothing judges a drop by an exception's class or message.

```scala
final case class DropCause private (failure: Throwable, kind: DropCause.Kind, reason: String, isExpected: Boolean)

object DropCause:
  enum Kind:
    case Duplicate        // The Library has the file's content
    case Unsupported      // The importer does not support this media type
    case Undecodable      // The importer supports the type but cannot decode the file
    case ExternalInTheWay // Its folder would have the name of an External folder
    case NoFaultOfFile    // Says nothing of the file: a stop, the app's own store or database, the importer,
                          // the External folder, a destination in the Trash, a file that changed while it was read
    case FaultOfFile      // Held against the file: any other cause, one with no row too

  def of(failure: Throwable): DropCause
```

- **Behind the seam:** the one table of causes, each row with its kind, reason and `isExpected`; `BaseDao.isRefusal`;
  the `why` of an `ImportDestinationException`; the default row. It is pure, so it is tested with no database.
- **With the guard:** which failure is the cause (`causeOf`, `lookedAtTwice`), and the log line.
- **With each asker:** which of its own states each kind maps to. `whatCopyBecame` and every condition of **Deletion**
  stay where they are.

| Kind | Import file | Watch folder | External import | Refresh |
|---|---|---|---|---|
| `Duplicate` | `duplicate`, or `failed` with no completed copy | `whatCopyBecame` | `duplicate`, or unchanged | unchanged |
| `Unsupported` | `unsupported` | `final` | `final` | stop retrying immediately |
| `Undecodable` | `failed` | `final` | `final` | stop retrying immediately |
| `ExternalInTheWay` | `failed` | `retry`, no attempt | attempt ° | attempt ° |
| `NoFaultOfFile` | `failed` | unchanged | unchanged | unchanged |
| `FaultOfFile` | `failed` | attempt | attempt | attempt |

## Changes

A to C are small, change today's code and can each merge alone. D is the refactor and needs C. E needs D. Run test
names, comments and guide text through `fix-english` as they are written.

### A. Watch folder retry counts survive shutdown unchanged

1. **Test first**, `WatchFolderServiceTests`: "A shutdown during Import leaves the Watch folder retry count unchanged".
   A Watch folder on a directory with one image that a first scan has seen. `MAX_ATTEMPTS + 1` scans
   each run inside `withSceneEmbedderClosed`. It proves that each scan offers the file, records it failed with
   `ImportService.INTERRUPTED`, and leaves it `seen` with no attempt and in its directory, and that the next scan
   imports it. Today the first scan leaves `retry` with one attempt, and the third exhausts retries.
2. `WatchFolderService.whatBecame`: add `case Some(_: SceneEmbedderClosedException) => Settled.Untouched`. Name the stop
   in the Scaladoc of `settled`.

Guides: none. **The states of a file** already says it. Run `make test-focused-sqlite` with the test tagged `Focused`,
untag it, then run `make test-sqlite` and `make test-psql`.

### B. Two database failures, judged as the guides say

3. **Test first**, `ExternalFolderRefreshTests`: "A changed original stops retrying after three database refusals".
   An External folder from `archiveOf`, one picture rewritten with another, and `refuse` on the update of
   that asset's row. It proves three attempts, then `(State.Changed, MAX_ATTEMPTS)`, a scan note that names the file,
   and an asset left as it was. Today the attempts stay 0. If the scan itself updates that row, refuse
   `UPDATE OF checksum`, which `AssetDao.setOfFile` alone writes.
4. `ExternalRefreshes.failed`: replace `case _: StorageException | _: SQLException` by
   `case _ if PipelineUtils.isStoreFailing(cause)`.
5. **Test first**, `PipelineUtilsTests`: "A PostgreSQL read timeout is classified as a database failure".
   Then `isStoreFailing` gains `case _: QueryTimeoutException => true`.

Guides: none; the code catches up with them. Update the two Scaladocs. Run `make test-unit`, `make test-sqlite`,
`make test-psql`.

### C. An Import destination's failure says which it is

6. `Exceptions.scala`: `ImportDestinationException(why: ImportDestinationException.Why, msg: String)`, with
   `enum Why { case InTrash, ExternalInTheWay, Uncreatable }` in its companion.
7. `ImportService.destinationOf` throws `InTrash`. `LibraryService.sortInto` throws `Uncreatable` for a
   `ValidationException`. For a `DuplicateException` it asks
   `app.service.imports.externalInTheWay(Some(destination.persistedId), folderPath)`: a reason makes it
   `ExternalInTheWay` with that reason, none makes it `Uncreatable`. Keep the existing messages. Explain that the
   recheck runs while import completion holds the folder-tree turn shared with External folder creation and rename.
8. `WatchFolderService.whatBecame`: the two guards read `why`.

No behavior changes. Must stay green: `WatchFolderServiceTests` "An External folder name conflict during import defers
the file without counting an attempt", "A folder name conflict with an External folder is recorded once and retried
when the name is free" and "Recycling the destination stops the scan without counting an attempt for its queued file";
the `ImportDestinationException` tests of `ImportPipelineServiceTests`; `ExternalFolderScanTests` "A file with repeated
Import failures is tried on three scans and then set aside".

Guides: `docs/import.md`, **Failures**: delete the sentence on telling the two apart by message. Run
`make test-sqlite`, `make test-psql`.

### D. `DropCause`: one judgment, read by every asker

9. **Test first.** Add a corrupt PNG to `WatchFolderServiceTests` "With deletion enabled, a Watch folder removes imported
   and duplicate files and the directories they leave empty". Verify that the Import records a failure, the Watch
   folder marks the file `final`, and the original remains on disk.
10. **Test first**, new unit suite `DropCauseTests`, added to `AllUnitTestSuites`: one table with a row for every cause
    of the matrix, giving its kind, reason and `isExpected`. It covers the three `why`s, `SQLException` as each engine
    raises a refusal and a failure of its own (an SQLState, a `SQLiteException` code), the row of B,
    `QueueRefusedException`, and an unnamed exception whose message names a path, which gets the default row. Reasons
    are compared with their constants.
11. `pipeline/DropCause.scala` as sketched. `of` is the one match on exception classes.
12. `PipelineTypes.InvalidAsset.cause: DropCause`. The companion's `apply(dataAsset, failure)` judges, so
    `CheckDuplicateFlow` and `RecognizeFacesFlow` stay as they are. `PipelineUtils.guarded` logs by `isExpected`;
    `isExpectedDrop`, `isStoreFailing` and `dropReason` go. `AssetErrorLoggingSink` reads `isExpected`.
    `LibraryService.addAsset` throws `invalid.cause.failure`.
13. `SettleImportFileFlow` and `SettleRefreshFlow` hand on `Some(cause)` for a drop and `None` for an import. With D5 a
    drop can no longer read as an import. `SettleRefreshFlow` keeps its `settled` parameter and the `finally` that calls
    it for every refresh, dropped or not: the External folder's Background task counts each one there (**A refresh**,
    `docs/progress.md`).
14. `ImportService.settleDropped(fileId, asset, cause: DropCause)` matches the kind: `Duplicate` as today,
    `Unsupported`, and the other four `failed`, each with `cause.reason`. `upload` and `ScanRun.offerAll` take
    `DropCause.of(failure).reason`.
15. `WatchFolderService`: `settled`, `settle` and `whatBecame` take `Option[DropCause]`. `whatBecame` matches the kind
    as in the table; the case of A and the guards of C go. `take` leaves a file as it was when its failure is
    `NoFaultOfFile`, and counts any other as unreadable, as today.
16. `ExternalScan.settled` and `settle`, `ExternalRefreshes.ended`, `failed` and `readFor`: the same, by the table.
    `failed` logs a `NoFaultOfFile` or `Duplicate` cause at DEBUG when it `isExpected` and at WARN otherwise, as today.
    `object ExternalRefreshes` goes with `isNoFaultOfFile`. `offerAll` is not edited, but what it counts depends on
    what `readFor` does: a file for which `readFor` answers none is settled as passed over, and a failure that
    `readFor` lets out takes the rest off the Background task and fails the scan. So `readFor` goes on answering none
    for a file that it cannot read.
17. Tests that follow the types: `invalid.cause.get` becomes `invalid.cause.failure` (about 24 places, most in
    `ImportPipelineServiceTests`); `WatchFolderDeletionTests.offeredBy`; `ExternalFolderDeletionTests`;
    `PipelineUtilsTests`, whose test of B moves into the table of `DropCauseTests`.
18. `ImportServiceTests` "An Import file dropped by the pipeline records the reason it was dropped" shrinks to one row
    per kind: a duplicate with a completed copy and one without, unsupported, and one failed. The row with no cause
    goes: there is no such drop. The reasons are in the unit table.
19. `build.mill`: `-Wconf:id=E029:e` in `scalacOptions` (the exhaustivity warning; check the ID in a compile's output),
    so a match that misses a kind fails the build. If matches outside this plan fail, narrow it with `&src=` to the
    four asker files and log the others in `triage/improvement.md`.

Must stay green, as the proof of each kind for each asker:

- Watch folder: "With deletion enabled…" (imported, `Duplicate`, `Unsupported`, `Undecodable`); `ExternalAssetTests`
  and "A duplicate of an asset is neither deleted nor tracked if it is the asset's own stored file" (a duplicate that
  is `final`); "Storage failures do not count as attempts…" and "Recycling the destination…" (`NoFaultOfFile`); "An
  External folder name conflict during import…" (`ExternalInTheWay`); "Three unsuccessful imports suspend retries…"
  (`FaultOfFile`); all of `WatchFolderDeletionTests`.
- External folder: "Scanning records each file's outcome…"; "A Storage failure does not count as a file attempt…";
  "Pausing, changing the file during Import or stopping the server…"; "A file with repeated Import failures…".
- Refresh: "An unsupported replacement leaves the asset intact…"; "A failure on the last refresh write…"; "An
  original replaced with a duplicate…"; "Pausing an External folder prevents refreshes…"; the test of B; "A refresh's
  Background task ends despite dropped or passed-over files", which fails if a drop is no longer settled.

Guides:

- `docs/import.md`. **Do**: a new drop cause gets its row in `DropCause.of` (kind, reason, expected or not), and a new
  kind is named by every asker, or the build fails. **Failures**: the table of five places becomes the six kinds, what
  each says of the file, and the default row. What a scan makes of a kind stays in the two scan guides.
- `docs/watch-folders.md`. **Do**: `whatBecame` maps a kind and names no cause; only an import that completed and a
  duplicate of a completed asset are `Handled`. **The states of a file**: `DropCause.Kind.NoFaultOfFile` in place of
  `PipelineUtils.isStoreFailing`. `docs/external-folders.md`, **Do**: the same for its two functions.
- `docs/READINESS.md`: the full-disk entry links `[DropCause]`. `CONTEXT.md`: nothing.
- Comments that name the removed functions: `Const.Msg.Err.UNKNOWN_FAILURE`, `ImportService.INTERRUPTED`,
  `PipelineUtils.lookedAtTwice`, `WatchFolderService.settled` and `take`, `ExternalRefreshes.failed`.

Run `make test-unit`, `make test-sqlite`, `make test-psql`, then `make lint`.

### E. Fewer scan tests

20. `ExternalFolderScanTests` "Pausing, changing the file during Import or stopping the server does not consume a file
    attempt": drop the stop leg, and the stop from its name.
21. `WatchFolderServiceTests`: delete the test of A.
22. `WatchFolderServiceTests`: let the Watch folder of "Three unsuccessful imports suspend retries until an Admin
    retries the failed files" delete imported files, so its last scan also deletes the file. Then delete "A Watch
    folder that deletes imported files never touches a file whose import failed", which proves nothing more.

No guide changes. No changed test is tagged `Slow`. Run `make test-sqlite`, `make test-psql`.

## Tests

- **Exist:** `PipelineUtilsTests` (4 tests, none of a verdict), the 10-row table of `ImportServiceTests`, and the scan
  suites named above, which prove verdicts one scan at a time.
- **New:** `DropCauseTests` (D), the stop test (A), the refused refresh (B), the corrupt PNG (D).
- **Replaced:** the `ImportServiceTests` table by the unit table and one row per kind; the read-limit test by its row.
- **Deleted in E:** two stop cases and one repeated case. `ImportServiceTests` "Measuring an upload after the Scene
  embedder closes…" still proves that a stop's refusal becomes the drop's cause, the unit table its kind, and the
  tests of D what each asker makes of that kind.
- **Little else can shrink.** Every other scan test of a cause also proves something of the scan around it: it stops,
  the file is deleted later, the Import closes, the second look runs.
- No test asserts UI copy: reasons are compared with their constants. Every test can fail.

## Risks

- **Cells that cannot be reached take their kind's verdict.** A Watch folder's file with `FileChangedException` or
  `ExternalFolderClosedException`, and an External folder's file with a destination in the Trash, go from an attempt to
  as it was. The first two are raised for a file of an External folder alone; `completeImport` asks `requireOpenFor`
  before the destination, and `recycleEmptied` never recycles a top folder.
- **`take` asks a wider question** than `isStoreFailing`. Staging a file and adding its Import file throw none of the
  other `NoFaultOfFile` causes.
- **`sortInto` reads once more**, on a path that fails anyway. An External folder holds a name only at the top level,
  so "the first folder's name is an External folder's" and "`ensurePath` refused it for that" are the same fact.
- **The compiler flag** may flag matches elsewhere, among them matches in the progress code, which is newer than this
  plan. Task 19 says what to do then.
- **D changes signatures across the pipeline.** A site that is missed does not compile.
- **Shared files.** Plans written beside this one touch other methods of `WatchFolderService`, `LibraryService`,
  `ExternalScan` and `Exceptions.scala`. If one gives a refused folder name a typed reason first, `sortInto` reads that
  in place of the second ask of D11.
- **The progress work came first.** The refresh queue counts its assets for a Background task:
  `ExternalRefreshes.offerAll` takes them, and `SettleRefreshFlow` settles each one, dropped or not (**A tally**,
  `docs/progress.md`). An asset that is settled twice, or not at all, leaves that task wrong, so tasks 13 and 16 keep
  the taking and the settling as they are. That work also added tests to four suites this plan edits:
  `ImportPipelineServiceTests`, `WatchFolderServiceTests`, `ExternalFolderRefreshTests` and `ExternalFolderScanTests`.

## Rejected

- **Each asker's verdict in the module**: a row per cause with its Watch folder, External folder and refresh states.
  The most local, but the pipeline would then decide `handled`, far from the conditions of **Deletion**.
- **A closed enum of causes, matched in full by every asker.** Exhaustive, but each of four askers keeps about fourteen
  cases. The verdicts stay spread; only their omission is caught.
- **The kind on the exception class**, by a sealed trait. `DuplicateException`, `StorageException` and `SQLException`
  mean other things outside an import, and a driver's exception cannot carry it.
- **Three functions over a raw `Throwable`** (`kindOf`, `reasonOf`, `isExpected`), asked by each asker. A smaller diff,
  but three tables to keep alike, a judgment made again by every asker, and the `None` cause stays.
- **A kind for a failing store**, as the review proposed, and **one `Final` kind** for unsupported and undecodable. No
  asker gives the first a state of its own; the second sends `ImportService` back to the exception's class.
- **Three exception types for the destination.** One type with `why` leaves every catch and test of it as it is.
- **Reading `DuplicateException.message` in `sortInto`.** It moves the text match one hop and keeps it.
- **A table type with a field per kind**, to force exhaustiveness with no compiler flag. Clumsier than a `match`.
- **Untouched or `final` for an unrecognized cause.** Unlimited retries would keep logging the same failure. Giving up
  immediately could leave a valid file unimported after a transient error. Keep the three-attempt limit.

## Out of scope

- `triage/bugs.md`, "A file that fails outside a pipeline stage stays pending until a restart": **out.** That element
  reaches no sink and has no `InvalidAsset`, so there is no cause to judge. Its fix belongs to
  `QueuedPipeline.resumeOnFailure`; a drop made there would pass through `DropCause.of` like any other. In the purge and
  refresh queues the same loss keeps a Background task from ending (`docs/READINESS.md`, Running and upgrading), so a
  fix there must also count the element as settled.
- `triage/improvement.md`, "Remove the mapping of old Import reasons": **out.** `ImportFile.displayReason` rewrites
  stored texts as a template shows them. It shares no code with the judgment, and its one caller is a Twirl template,
  which is checked in the browser.
- `SamePersonDetectedTwiceException` as `final`. A change of verdict that nobody asked for.
- `LibraryService.completeRefresh` stores Faces through the same `store` that `RecognizeFacesFlow` guards, and has no
  such guard: a `DuplicateException` from it would read as duplicate content. Not shown to be reachable. Log it.
- The text match on a form's refusal in `WatchFolderService` (`EXTERNAL_FOLDER_READ_ONLY`), and what
  `ExternalScan.take` and `returnedOrOffered` make of a failure to read or to return a file.

## Open questions for Andrei

1. **Group B changes two verdicts that nobody reported.** Options: keep B; keep only the refused refresh; drop B, and
   have the refresh leave the file as it was on any `SQLException`. Recommended: keep B. Both follow what the guides
   say.
2. **How far should the exhaustiveness check reach?** Options: the whole build (`-Wconf:id=E029:e`); the four asker
   files only; a warning as today. Recommended: the whole build, narrowed only if other code fails.
3. **Group E deletes the two end-to-end stop cases**, one of them written in A. Options: delete both; keep the Watch
   folder's; keep both. Recommended: delete both. The chain is proven link by link, and each case costs a scan.

## Grilling session

1. **Is the Watch folder bug real?** Yes, read in `Altitude.cleanup`, `measureImage`, `SettleImportFileFlow` and
   `whatBecame`. The other reading, that the settle cannot commit so late, fails: the pool closes steps later.
2. **How is it fixed first?** One case in `whatBecame`. Calling `isNoFaultOfFile` there starts the refactor in the fix.
3. **What is shared?** Kind, reason and log level. Not states: the two scans differ on purpose, and `handled` deletes.
4. **Which kinds?** The six of D2, the coarsest split that every asker's states need. The review's five lack the split
   that the Import record needs, and carry a store kind that no state needs.
5. **Is a failing store a kind?** No. Only the refresh's log line tells it apart, and `isExpected` does that.
6. **Unsupported and undecodable: one kind or two?** Two. One kind sends `ImportService` back to the exception's class.
7. **Does an External folder in the way earn a kind for one cause?** Yes: a Watch folder gives it a state of its own.
   As `NoFaultOfFile`, every scan would read and fail such a file again.
8. **Where does it live?** `pipeline/DropCause.scala`, beside the guard that makes drops, where the scans already
   import from. In `service/scan` the pipeline would depend on the scans.
9. **Does the glossary need a term?** No. A user sees outcomes and states, which already have terms.
10. **Judged once, or by each asker?** Once, as the drop is made. Judged lazily, today's types stay, but each asker
    judges again and a missing cause can still read as an import.
11. **How are open exception classes made exhaustive?** They cannot be. What can: one table, one default line, a
    closed `Kind` that every asker must name. A sealed family of our own exceptions still lets a stage throw anything.
12. **What does an unknown cause default to?** The file's fault, deliberate for each asker: the guides say so for the
    scans, a test proves it for the External folder, and the Import record says "Unknown error".
13. **Do reason and log level follow from the kind?** No: `NoFaultOfFile` holds expected and unexpected causes.
14. **Does `isRefusal` move behind it?** Yes. `DropCause.of` is its only caller afterwards.
15. **Distinct destination exceptions, or a value?** A value, `why`: fewer types, and no catch or test changes.
16. **Any other match on a message?** None in an asker. `sortInto` relied on one; it now asks the folders.
17. **Do failures before the pipeline go through it?** Yes: the same reasons, the same no-attempt rule in `take`.
18. **The refused refresh and the read limit: fix or keep?** Fix, before the refactor, so that the refactor is pure.
    Keeping them needs a special case in the refresh's mapping, to preserve an accident.
19. **Cells that cannot be reached?** They follow their kind. Today's value would need causes named in the askers.
20. **Unit tests for each asker's mapping?** No. That exposes `Settled` for tests alone; each asker's own interface
    proves one case per kind.
21. **Which scan tests shrink?** Those of E and the table of `ImportServiceTests`. The rest prove more than a verdict.
22. **Are the two triage items in?** Both out, for the reasons under **Out of scope**.
23. **In what order?** A, B and C in any order; D after C; E after D. A and B may merge without the rest.
