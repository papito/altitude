# Centralize how assets enter and leave the live Library

## Goals

- One module checks for duplicate content, guards the asset write, and updates Library stats and People counts. It
  preserves album and Location memberships and Recoverable file locations, and schedules cover changes after commit.
- The six operations of `LibraryService` keep what is their own: the rows they lock, Permission rules, folders, the
  External folder's memory and history, and what they answer.
- The shared promises are proved once, at the module's interface, in a table of each way out and each way back.
- Behavior stays the same except for three changes, each tested first (D10, D12, D13).

## In plain words

Moving an asset to Trash or making it Recoverable removes it from live counts and memberships. Each of the four
ways back reverses those changes if its content is available. Both directions also update People counts and covers.
Today each of the six operations implements those steps separately. This plan moves the shared steps into `LiveAssets`.

```text
 Ways out                              Ways back
 Move to Trash ──┐                 ┌── Restore
 File removed ───┤                 ├── Move out of the Trash
                 ▼                 ├── File came back
           ┌────────────┐          ├── External folder Restore
           │ LiveAssets │◀─────────┘
           └────────────┘
  counts · albums · Locations · people · covers · duplicate check
```

If a live asset already has the same content, leave the returning asset in its current state and report the live asset
that blocked it.

## Where this comes from

An architecture review found that `recycleAssets`, `removeExternalAssets`, `restoreRecycledAssets`,
`moveAssetsToFolder`, `returnExternalAsset` and `restoreExternalAssets` each assemble one protocol by hand. Four helpers
are shared (`leaveEverything`, `rejoinEverything`, `leavingTheTrash`, `refusingAContentImportedMeanwhile`), and they are
too shallow: the steps around them are the ones that go wrong. `docs/library-operations.md` **Do** states the protocol
as instructions to callers.

Confirmed in the code: ten stats call sites, six of them here, each with a hand-made `after` row; two copies of
the content fold; three translations of a violation of `AssetDao.LIVE_CHECKSUM_INDEX`; `returnExternalAsset` safe only
through its one caller; three try-and-log wrappers for the covers; `dropPlaces` and `enqueueUnrendered` written twice.
What the code adds to the review:

- When `removeExternalAssets` runs inside a caller's transaction, it currently reassigns covers before the outer
  commit and updates the same Person rows again. Both `contend` and `ExternalFolderScaleTests` wrap removal in a
  transaction. The scale test counts the cover writes for that reason.
- The Scaladoc gives the tree's turn, not the covers, as the reason for "called in no transaction".
- `TransactionManager.afterCommit` already catches a failing action and logs it at WARN. The wrappers add a message and
  a level: ERROR for a removal, WARN for the other two.
- `ExternalReturns.returned` asks more than the fold: also whether the new content of a file matched by its picture
  is free. `asset_01` does not guard that, as the asset keeps its checksum until it is refreshed.
- A restore's folder step need not come between the row write and the stats: folder rows and names have no place in
  the **Lock order**, as whoever writes one holds the tree's turn.
- `recycleAssets` takes no turn for assets given by ID, so only the ways back share the tree's turn.
- `plans/todo/external-removal-recovery.md` is built. What it left open is `recovery-crash-and-random-scan-checks.md`.

## Decisions

| # | Question | Decision |
|---|---|---|
| D1 | Which operations? | The six. A sort, a purge's mark, the end of a Recovery window, an import's completion and a refresh stay out: none crosses between live and not live. |
| D2 | The full module or a smaller step? | The full module, in groups that each stand alone. A is the smaller step for the covers, and A with B for the ways out. |
| D3 | Its name | `LiveAssets`, with `leave` and `rejoin`. The glossary gets **Live asset** (task 7). |
| D4 | Where it lives | A class of its own, `service/LiveAssets.scala`, held privately by `LibraryService`, as `ExternalFolderService` holds `ExternalHistory`. Not in `Altitude.service`. |
| D5 | Who locks? | The caller locks the asset rows. `LiveAssets` checks that their current states support the requested transition. |
| D6 | Who writes the row? | The module, by a named way: two ways out, four ways back, each one of today's `AssetDao` statements. |
| D7 | How do the stats follow the write? | A private function for each direction runs the transition's DAO statement and returns the resulting asset state for stats accounting. `rejoin` also returns those rows to its caller. |
| D8 | Content check and guard | Both run inside `rejoin`, which returns restored rows and a map from each skipped asset ID to the matching live asset ID. |
| D9 | What does a file return check? | Before creating a folder, `ExternalReturns` checks both the asset's stored checksum and the returning file's current checksum. `rejoin` rechecks the stored checksum. |
| D10 | What if a concurrent import takes the content after the initial check? | Raise `ContentImportedMeanwhileException` and roll back the return. Today the write fails on `asset_01`. |
| D11 | The refusal's type | `ContentImportedMeanwhileException`, a plain class that extends `IllegalOperationException` with today's message. Every route answers it as before, and `ExternalReturns` catches it by type. |
| D12 | Covers after commit | Schedule cover changes after the outermost commit. Log failures at ERROR and keep the completed asset transition. This changes removal timing and replaces two WARN logs. |
| D13 | `removeExternalAssets` inside a transaction | Allowed where the caller has locked no row yet, as for `onMatching`. |
| D14 | Kept places and Edit renders | Inside: `keepPlaces` with the removal's row write, `dropPlaces` and `enqueueUnrendered` with a Recoverable asset's way back. |
| D15 | Folder work | The caller's, before or after the one call. A restore restores folders after `rejoin`. A Move writes its live rows itself. |
| D16 | DAO and `AssetService` | No statement changes. `AssetService.setRecycled` loses its last caller and goes. |
| D17 | Tests | A new suite at the module's interface, four table tests. Fourteen per-operation copies go once the table is proven (group D). |
| D18 | Order with other plans | Before `trash-memberships-at-scale.md`. The crash checks of the Recovery window can run before or after. |

## The deepened module

`LiveAssets` takes locked asset rows and the requested transition. Each transition selects an existing DAO statement
and produces the resulting asset state for stats accounting.

```scala
class LiveAssets(app: Altitude):
  def leave(assets: List[Asset], how: Leaving): Unit
  def rejoin(assets: List[Asset], how: Rejoining): Rejoined

object LiveAssets:
  enum Leaving:
    case ToTrash(at: OffsetDateTime)                      // AssetDao.setRecycled
    case AsRecoverable(at: OffsetDateTime)                // AssetDao.setRemoved
  enum Rejoining:
    case OutOfTrash                                       // AssetDao.setRecycled, with no stamp
    case OutOfTrashInto(folderId: String)                 // AssetDao.moveTo
    case WithItsFile(folderId: String, fileName: String)  // AssetDao.setReturned, one asset
    case WithItsExternalFolder                            // AssetDao.setRestored
  case class Rejoined(back: List[Asset], stayed: Map[String, String])
```

What a caller has to know:

- Call it in the transaction that locked the rows, and `rejoin` under the tree's turn. Hand the rows over as locked.
- `leave` takes live rows. `rejoin` takes rows in the Trash for its first two ways and Recoverable assets for the other
  two. Anything else is an `IllegalArgumentException`, and so is more than one row for `WithItsFile`.
- `rejoin` returns restored rows as `back` and a map from each skipped asset ID to the matching live asset ID as
  `stayed`. If two input assets have the same content, the first is restored and blocks the second.
- `rejoin` throws `ContentImportedMeanwhileException` if an import's insert of the same content commits while it runs.
  The whole transaction must then roll back.
- The module writes each of these rows once. The caller writes none of them in the same transaction, and has nothing
  left to do after the commit.

Behind the seam, in this order (**Lock order**: assets, stats, people, then what hangs off them):

1. `rejoin` alone: which contents live assets hold (`AssetService.liveWithContent`), folded over the rows.
2. The transition's DAO statement and its resulting asset state. For `rejoin`, run the write inside the content guard.
3. `StatsService.transition`. A row counts on each side unless it is a Recoverable asset there.
4. The people's counts (`recycleFacesForAssets`, `restoreFacesForAssets`), and on the way back the covers kept for the
   assets (`takeMovedCovers`).
5. The memberships: `keepMemberships` and the two removals, or `returnMemberships`.
6. A Recoverable asset's place: `keepPlaces`, or `dropPlaces`.
7. With `afterCommit`: the covers off (`moveCoversOffInTrash`, `moveCoversOffRecoverable`) or back (`restoreCovers`),
   and for a Recoverable asset that came back `enqueueUnrendered`.

The module tells the Trash from a Recoverable asset in one place: steps 3, 6 and 7 read it off the way.

What stays with the callers: the tree's turn and the locks, `AssetRules`, a restore's 404, a Move's destination, new
folder, live rows and `enterBrowse`, a restore's folders, the mirrored folder and the Search document of a return,
`recycleEmptied`, the removal's `after`, `linkReturned`, every history entry, and each answer.

The seam is real: six callers cross it, and the table test crosses it the same way. What it depends on (the database,
the people, the albums and Locations) runs as it is in the integration suites, so it needs no adapter.

## Changes

Before A, run the suites named below on trunk for a green baseline. Test names, comments and guide text go through
fix-english, the shorter version; `make lint` and a self-review end each group.

### A. A removal's covers wait for the outermost commit (S)

1. **Test first**, `ExternalFolderRemovalTests`: "A removal inside a caller's transaction moves covers only after it
   commits". An External folder with three assets (`withImages`). A Person has their cover on a Face of the first and a
   Face on the second. `removeExternalAssets` of the first runs inside `testApp.txManager.withTransaction`. Inside it,
   the cover is still on the first asset's Face and no move is kept (`coversMovedOf`). After it, the cover is the other
   Face and the move is kept. Red today: the move runs inside the transaction.
2. `LibraryService.removeExternalAssets`: register the cover move with `txManager.afterCommit` inside its transaction,
   as `recycleAssets` does, in place of the call after it. In its Scaladoc, "So it is called in no transaction" becomes
   the rule of `onMatching`: a caller with a transaction of its own calls it before it locks a row.
3. `ExternalFolderScaleTests`, "Removal and deletion write each affected asset row once and use a fixed number of
   statements": call `person.moveCoversOffRecoverable(ids)` inside the counted block, so the count still includes the
   cover move, and say so in its comment.

Stay green: `ExternalFolderRemovalTests` (its two-thread tests now see the cover move after the commit, as a server
does), `ExternalFolderDeletionTests`, `RecoverableAssetTests`. Guide: `docs/external-recovery.md` **A removal**, "once
it has committed" becomes "once the outermost transaction has committed". Run: `make test-sqlite`, `make test-psql`.

### B. `LiveAssets.leave` (M)

4. **Test first**: new suite `LiveAssetsTests` (integration, with `ExternalDirectories`, listed in
   `AllIntegrationTestSuites`), on `LiveAssets(testApp)`. Each test locks rows as an operation does
   (`getAssetsToRecycle`, `lockCompleted`) and calls the module in a transaction. Red: the class is not there.
   - "Each way out takes assets from the stats, people, albums and Locations and keeps what a way back needs": for
     `ToTrash` and `AsRecoverable`, with two assets and with six, the Trash's including a sorted and a triaged one. Each
     is in two albums and two Locations and carries the covers of two people. Keep one unaffected asset live as a
     control. After the commit, verify that stored counts and byte totals agree with `stats.reconcile()`. The People
     counts, albums, and Locations reflect only the control asset. The removed assets retain their saved memberships,
     and each recorded cover move points to a Face on the control asset. A Recoverable asset retains its file location
     (`unheld` is empty). Both sizes run the same number of statements (`StatementCall`).
   - "Covers move only after the outermost commit, and a failure then leaves the assets out": for both ways, inside
     the transaction the covers are as they were. With the cover write refused (`refuse`), the rows, stats and counts
     stand, one line is logged at ERROR and no move is kept.
5. New `altitude/src/altitude/core/service/LiveAssets.scala`: the class, `Leaving` and `leave`, wrapped in
   `txManager.withTransaction` (`TransactionBoundaryTests` asks for it). The body is what `recycleAssets`,
   `removeExternalAssets` and `leaveEverything` do today, in the order above. One private function runs the way's
   statement and answers the rows as they count after: recycled for `ToTrash`, none for `AsRecoverable`. One private
   helper registers an action with `afterCommit` and logs its failure at ERROR with the asset IDs. The Scaladoc of the
   class is the one home of the order and of why each step is there. Empty input does nothing.
6. `LibraryService`: `private val liveAssets = LiveAssets(app)`. `recycleAssets` keeps its lock, `AssetRules`, the
   External IDs and the stamp, and calls `leave(…, ToTrash(recycledAt))`. `removeExternalAssets` keeps the turn, the
   lock, `recycleEmptied` and `after`, and calls `leave(…, AsRecoverable(at))`. Delete `leaveEverything`, the
   `moveCoversOffInTrash` and `moveCoversOffRecoverable` wrappers and both `stats.transition` lines.
7. `CONTEXT.md`, a new entry after **Recoverable asset**: "**Live asset**: An asset that is neither in the Trash, nor a
   Recoverable asset, nor being purged. Only a live asset is in albums and Locations and counts for the people on it.
   A cover belongs on a Face on a live asset. A failed reassignment can leave the old cover in place. No two live
   assets of a Library have the same content. _Avoid_: Active asset, Visible asset."

Stay green: `LibraryServiceRecycleTests`, `ExternalFolderRemovalTests`, `ExternalFolderDeletionTests`,
`ExternalFolderScaleTests`, `CurationServiceTests`, `AccountManagementTests`, `FaceCorrectionTests`, `AlbumServiceTests`
and `LocationServiceTests` (their races with a recycle), `TransactionBoundaryTests`.
Guides: `docs/library-operations.md`, the opening names `LiveAssets.scala` beside `LibraryService.scala`, and **Do**
gains "Take an asset out of the live ones only through `LiveAssets.leave`, on the rows the operation locked".
`docs/external-recovery.md` **A removal** names `LiveAssets.leave` for what the removal writes. `docs/READINESS.md`,
the Data safety item on recycling: `leaveEverything` and `moveCoversOffInTrash` become `[LiveAssets]` `leave`, with its
link. Run: `make test-unit`, `make test-sqlite`, `make test-psql`, `make test-controllers`.

### C. `LiveAssets.rejoin` (L)

8. **Test first**, `LiveAssetsTests`:
   - The first test becomes "Each way out and each way back…". After each way out, an album and a Location are deleted
     and one Person is given another cover. Then each way back that fits: `OutOfTrash` and `OutOfTrashInto` after
     `ToTrash`, `WithItsFile` and `WithItsExternalFolder` after `AsRecoverable`. After the commit: the stats and counts
     are back and `reconcile()` repairs nothing; the asset is in the album and the Location that are left; the
     unchanged cover is back and the changed one stays; nothing is still kept for it; `back` equals the rows read again
     in flags, folder and name. Both sizes run the same number of statements.
   - "Restore skips duplicate content and reports the matching live asset". For each transition, set up a live copy of
     one asset's content. Verify that the duplicate stays in its current state with its saved data and that `stayed`
     maps its ID to the live copy. The other assets return. For two copies in one call, restore the first and skip the
     second. After the live copy leaves, verify that a second call restores the skipped asset.
   - The covers test gains the ways back: inside the transaction no cover is given back, and a refused cover write
     leaves the assets back, logged at ERROR.
   - PostgreSQL, "A concurrent import of matching content rolls back the entire restore". For each transition,
     use `contend` to hold an insert of matching content open while `rejoin` runs. When the insert commits, verify
     that `rejoin` throws `ContentImportedMeanwhileException` and the transaction rolls back. Verify that the test
     fails without the guard.
9. **Test first**, `ExternalFolderReturnTests`. "A return blocked by a live duplicate creates no folder".
   In one transaction a Recoverable asset is locked (`lockRecoverable`), a live copy of its content is there,
   and `returnExternalAsset` is called for a path in a new directory. It is refused with
   `ContentImportedMeanwhileException`, the asset stays a Recoverable asset and no folder mirrors the directory. Red
   today: an `SQLException`.
10. `LiveAssets`: `Rejoining`, `Rejoined` and `rejoin`. The fold is the one of `restoreExternalAssets`, which keeps the
    holder. The guard is `refusingAContentImportedMeanwhile`, moved, and throws `ContentImportedMeanwhileException`, new
    in `Exceptions.scala` with the message of today. One private function runs the way's statement and answers the rows
    as they are now: `isRecycled = false`, with the folder, and the file name of `WithItsFile`.
11. `LibraryService`:
    - `restoreRecycledAssets`: turn, lock, 404, `AssetRules`, `rejoin(…, OutOfTrash)`, then `restoreFoldersOf(back)`.
    - `moveAssetsToFolder`: turn, destination, lock, `AssetRules`, `AssetService.moveTo` for the live rows,
      `rejoin(recycled, OutOfTrashInto(dest))`, then `enterBrowse` over the live rows and `back`. No stats line: a live
      row changes no bucket.
    - `returnExternalAsset`: `mirrorOf`, then `rejoin(List(asset), WithItsFile(…))`. An asset that stayed throws the
      refusal, with a comment on why only an import that committed since can be the cause. Then the Search document.
    - `restoreExternalAssets`: lock, `restoreExternal`, `rejoin(…, WithItsExternalFolder)`. `stayed` is the answer's
      `contentTaken`.
    - Delete `leavingTheTrash`, `TrashExit`, `refusingAContentImportedMeanwhile`, `rejoinEverything`, `giveCoversBack`,
      the second fold, and the `dropPlaces` and `enqueueUnrendered` lines of the last two operations.
12. `ExternalReturns.returned`: the catch of the index violation becomes one of `ContentImportedMeanwhileException`.
    Its own check of both contents stays, with a comment that the file's new content is the question `asset_01` does
    not ask. `ExternalFolderController` still matches the message, which is unchanged.
13. Delete `AssetService.setRecycled`, which nothing calls any more: `ExternalFolderServiceTests` calls the DAO in a
    transaction, as `LibraryServiceRecycleTests` does. The comment on the `AssetDao` trait names `LiveAssets` for the
    ways back.

Stay green, PostgreSQL's two-thread tests among them: `LibraryServiceRestoreTests`, `ExternalFolderReturnTests`,
`ExternalFolderRestoreTests`, `ExternalFolderPurgeTests` (a return against the end of its window and against Purge
now), `FolderServiceTests` (a restore against the sweep, a folder delete and a second restore), `CurationServiceTests`
(a reopen against a move), `StatsServiceTests`, `ExternalFolderScaleTests`, `ExternalFolderScanTests`.
Guides:
- `docs/library-operations.md` **Do**: the bullet on `leavingTheTrash` shrinks to "Bring an asset back among the live
  ones only through `LiveAssets.rejoin`, on rows locked under the tree's turn: a duplicate of a live asset stays as it
  is and is named in the answer". Why no membership may be left kept moves to the module's Scaladoc.
- `docs/concurrency.md` **What each writer takes**, "Move, restore": a restore's folder names follow the memberships.
- `docs/external-recovery.md` (**A return** step 4, **Deletion and Restore**), `docs/faces.md` (**Covers and people
  with no Face**) and the READINESS item name `LiveAssets.rejoin` where they name the deleted helpers.

Run: `make test-unit`, `make test-sqlite`, `make test-psql`, `make test-controllers`.

### D. Remove redundant operation-level tests (M)

14. Verify that `LiveAssetsTests` fails when any shared step is removed. In a scratch change, remove each stats,
    People count, membership, file location, or cover step, the content check, and the guard individually. Discard
    each scratch change after checking the failure.
15. Delete the operation-level tests listed under **Tests** once the table covers their assertions.
16. `docs/READINESS.md`, the same item: `[LiveAssetsTests]` joins the suites it names. `docs/library-operations.md`
    **Do**, "Write sets": `LiveAssetsTests` fails if a way runs more statements for more assets.

Run: `make test-sqlite`, `make test-psql`.

## Tests

**Today.** `LibraryServiceRecycleTests` 20, `LibraryServiceRestoreTests` 22, `ExternalFolderRemovalTests` 23,
`ExternalFolderReturnTests` 10, `ExternalFolderRestoreTests` 10, `StatsServiceTests` 17, `RecoverableAssetTests` 8. The
Trash's suites already run a table of ways in and out (`throughTheTrash`). The External folder's suites prove the same
promises again through real directories and scans.

**New.** `LiveAssetsTests`, four tests (tasks 4 and 8), and one test each in `ExternalFolderRemovalTests` (task 1) and
`ExternalFolderReturnTests` (task 9).

**Replaced by the table** (task 15):

- `LibraryServiceRestoreTests`: "Restoring or moving an asset out of the Trash reinstates its former cover unless that
  cover changed", "A duplicate left in the Trash by a restore keeps its albums and Locations until it leaves", "A
  recycled asset stays in the Trash if a live copy already exists", "Restore skips assets with live copies and restores
  the rest", "Moving assets out of the Trash skips copies of content already live or restored by the same move", "A
  concurrent import of the same content prevents a move or restore out of the Trash", "Restoring assets returns them to
  Triage or Browse and updates the corresponding counts".
- `LibraryServiceRecycleTests`: "Moving a recycled triaged asset into a folder counts it in Triage again".
- `StatsServiceTests`: "Recycling multiple assets updates Trash counts and byte totals" and the three on a recycled
  triaged asset that is moved or restored.
- `ExternalFolderRemovalTests`: "After removal commits, cover reassignment can fail without reversing the removal".
- `ExternalFolderReturnTests`: "A returning asset omits deleted albums and does not overwrite covers changed since
  removal".

**Kept**, as each proves what is the operation's own, or that it reaches the module: the table of memberships through
every way into the Trash and out of it (`throughTheTrash`, with the twins over a whole search and the folder delete); a
move of live and recycled assets together; the two tests of operations that take turns over copies of one content
("Concurrent moves of identical copies out of the Trash serialize, and the second copy stays there" and "A restore and
a move out of the Trash for copies of the same content serialize in either order"); a restore's folders and its fixed
number of statements; "The Trash keeps all copies of the same content, and only one can be restored", for the import's
side of `asset_01`; every other PostgreSQL two-thread test, as each operation's Lock order is still its own; and the
External folder's own (which files a scan removes, how a file is matched to an asset, the history, the refusal of a
whole Restore, a return against an import, the fixed statements of a removal and a Restore).

## Risks

- **A flag for each difference.** The rule that keeps the module deep: `leave` and `rejoin` take no Boolean and no
  optional argument. A new variation is a new way with a row write of its own, or it stays with its caller.
- **Order.** Four steps move: a restore's folders after the memberships, a Move's live rows in a statement of their
  own, a removal's places before `recycleEmptied`, a return's place before its Search document. None changes the order
  of turns, accounts, assets, stats or people. The PostgreSQL bundle is the check.
- **Fewer tests.** D deletes fourteen. Task 14 and the check in task 15 are the guard, and D can wait.
- **The return asks twice**: one more read by `asset_01` for each file that brings an asset back.
- **A class over a case class.** `ContentImportedMeanwhileException` extends `IllegalOperationException`, a case class,
  which nothing does today. If the compiler or the linter refuses it, `rejoin` throws `IllegalOperationException` with
  that message, as today, and `ExternalReturns.returned` matches the message, as `ExternalFolderController` does.
- **Based on reading alone.** Nothing here was compiled or run.
- **Other plans** are being written for `LibraryService` (the whole-search twins), the External scans and
  `Exceptions.scala`. This one touches neither `onMatching` nor a controller, and changes one catch in
  `ExternalReturns`.

## Rejected

- **The caller writes the row through a function that the module wraps** (`rejoining(assets)(write)(after)`). It takes
  any write, but the caller still builds the `after` row by hand, and three arguments must agree. Less depth, and the
  stats stay spread over six callers. Nothing needs a write that has no name.
- **The asset's state as one DAO write** (`AssetDao.setStanding(ids, change)`, the stats counted from the change). It
  makes all ten stats sites safe and nothing else: the content check, the guard, the covers and the order stay with
  the callers. It also rewrites six statements whose cost was measured. Kept from it: the write and the rows it leaves
  are one function.
- **The six operations in the module.** Its interface would be today's six signatures: every caller changes, for no
  depth. **A template with hooks** would hide the order in a runner behind six adapters of one trait.
- **Only the stats and the covers.** It leaves the two folds, the unguarded return and the **Do** bullet. A and B are
  that step, and the work can stop after them.
- **The module locks by ID.** Callers decide on the locked rows first: Permission rules, a 404, a file's new content.
- **A proof of the lock in the types** (an opaque `Locked[Asset]` that only the locking reads make). It would close
  D5's gap for good, and it changes every `getAssetsTo…` caller. A plan of its own, if a caller ever gets it wrong.
- **Stats kept by database triggers.** They could not disagree with a write at all. SQLite has only row triggers, so
  100,000 rows would be 100,000 stat writes, and neither engine would write the stat rows in dimension order.
- **A lazy way or an extra content for the return**, to ask once: an argument for one caller.
- **In `Altitude.service`, or in `AssetService`.** The first lets any caller skip `AssetRules`. The second sits below
  the people, albums, Locations and stats that the module drives.
- **Telling the refusal by its message**, as `ExternalFolderController` does: one more comparison of text.

## Out of scope

- A sort, `markForPurging`, `purgeRecoverable`, `completeImport` and `completeRefresh`: their stats line sits beside
  their row write already.
- `AssetService`'s other pass-throughs, and the mix of `app.service.asset` with `app.DAO.asset`: a habit of naming,
  spread over Curation, the people and the scans.
- `PersonService.purgeFaceFiles`. Five of its seven call sites call it right after their own transaction, which is
  before the commit when they join a caller's. No server path does. Registering it with `afterCommit` inside the method
  would fix all seven: a plan of its own. So is reducing to two the six `PersonService` methods that only
  `LiveAssets` calls now.
- The translation of `asset_01` in `AssetService.setOfFile` (a refresh) and `BaseService.add` (an import): both mean a
  duplicate, not a way back. Any schema change, a rename of `recoverable_membership` among them.

## Open questions for Andrei

1. **The glossary.** `LiveAssets` rests on "live", which the guides use and the glossary lacks. Add **Live asset**
   (task 7), keep the name with no entry, or name the module without the word. Recommended: add it.
2. **The level of a failed cover step.** ERROR for all three, WARN for all three, or as today. Recommended: ERROR, as
   other failed housekeeping is logged and as the removal's test expects.
3. **Covers left on Faces in the Trash.** A failed move leaves them there until a restore or a purge, while the daily
   job repairs a Recoverable asset's. READINESS records this as accepted. Leave it, or add the same repair.
   Recommended: leave it here; it is about ten lines in a plan of its own once both moves sit in `LiveAssets`.
4. **Order.** Run the `trash-memberships-at-scale.md` measurements after this refactor, or run them first for a
   baseline. The recommendation is to refactor first. The measured SQL statements stay the same, and shared
   performance fixes can land in `LiveAssets`.
5. **How much D deletes.** As listed, or keep the PostgreSQL test of an import against a restore at the operation too.
   Recommended: as listed.

## Grilling session

1. **One protocol or six look-alikes?** One: all six write the row, the stats, the people's counts and the
   memberships in one order, and four check the content. Other: six, with shared helpers. What differs fits around one
   call (15).
2. **Which operations?** The six. Others: every stats writer, or the purge too. Only these cross between live and not
   live, which is what the Faces, memberships, covers and `asset_01` follow.
3. **A smaller step?** The full module, staged. Others: stats and covers only, or covers only. Those leave the content
   fold in two places and the return unguarded, and A with B is that step anyway.
4. **The name?** `LiveAssets`, `leave`, `rejoin`. Others: `AssetPassage`, `LibraryMembership`, `Trash`. "Live" is the
   code's word (`liveWithContent`, `shareLockLive`); membership means albums; the Trash is half of it.
5. **Where?** Beside `LibraryService`, held by it. Others: private methods there, `AssetService`, the registry. A file
   of its own is one home and a test surface; the registry opens it to callers that skip Permission rules.
6. **Rows or IDs?** Locked rows. Other: IDs, locked inside. Each caller decides on the rows as locked, and the locks
   differ by caller.
7. **Who writes the row?** The module, by a way. Other: the caller, through a wrapped function. Only a named way lets
   the module know what the rows are afterwards.
8. **How do the stats follow?** From the rows that the write function answers. Others: a second read, a trigger, a
   `copy` in each caller. One function is the only place where they could differ, and the table's `reconcile()` compares
   them with the database.
9. **Check and guard as one?** Yes, in `rejoin`. Other: a check the caller calls first. Apart, a caller can skip one,
   as `returnExternalAsset` does today.
10. **The return's own check?** It stays, and the module asks again. Others: an extra argument, a lazy way. The
    question about the file's new content is the scan's, and is answered before a folder is made.
11. **A content taken between the two reads?** Refused as imported meanwhile. Other: answered as taken, and committed.
    A rollback leaves no empty folder, and the cause is an import that committed since.
12. **The refusal's type?** A subclass of `IllegalOperationException`. Other: match the message, as a controller
    does. Routes answer it unchanged, and the scan needs no comparison of text.
13. **Covers after the commit?** `afterCommit`, ERROR, the change stands. Others: `afterCommit`'s own WARN with no
    message, or two levels. The asset IDs are worth a line, and one kind of failure has one level.
14. **A removal inside a transaction?** Allowed before any row lock. Other: go on forbidding it in a comment. Tests do
    it today, and the cover move then breaks **A transaction writes a row once**.
15. **Folder work, and a Move's live rows?** The caller's, around the call. Others: a hook between the write and the
    stats; the live rows handed in too. Folders have no place in the Lock order, and a live row rejoins nothing.
16. **Places and renders?** Inside. Other: with the callers. The flag and the place are written together by rule, and
    both ways back queue the renders.
17. **One asset or many?** Lists; `WithItsFile` takes one. Other: a place for each asset. Returns come a file at a time.
18. **DAO changes?** None. Other: one generated statement. The six are measured and held by `CHECK`s.
19. **Where is the table?** At the module's interface. Other: through the operations. There a removal and a return
    each take a deleted file and two scans; at the module each is one call.
20. **When do the old tests go?** In D, once the table is proven. Others: with B and C; never. Until then they are the
    safety net. The two-thread tests, except the guard's, stay at the operations, which still lock.
21. **Order with other plans?** Before the scale measurement. Other: after it, with a baseline. No measured statement
    changes. The recovery plan is built; its crash checks find the removal's cover point in `LiveAssets.leave`.
22. **Guides?** The protocol goes to the module's Scaladoc, and **Do** keeps two short rules. Other: describe the
    module in the guide. A fact has one home.
