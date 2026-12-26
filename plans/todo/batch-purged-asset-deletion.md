# Delete purged assets in batches

## Goals

- Emptying a large Trash takes seconds on This server, not minutes, on both engines.
- The purge queue keeps its promises: files go before rows, a failure keeps back only its own asset, and each asset that
  enters the queue leaves it once.
- A purge and the prune of the Import history cannot deadlock.

## Where things stand

The purge queue opens four transactions for each asset: whether it is a Recoverable asset, the move of its covers, the read
of its Faces, and the delete of its row (`PurgeService.deletePurgedAsset`). It works on one asset at a time.
`DeletePurgedFromDBFlow` has `mapAsync(app.parallelism)`, but its body finishes the work before it returns a `Future`, so
nothing runs in parallel.

Measured on SQLite, with 66,000 assets that have no files and no Faces, in single runs on a shared machine:

| What | Time |
|---|---|
| The whole queue, before the fix of `AssetDao.lockPurged` | 132 s |
| The whole queue, with a trial version of that fix | 24.5 s |
| Of it, the last stage, one asset a transaction | 14.4 s |
| A trial of the last stage's statements over sets, 500 assets a transaction | 1.8 s |

On PostgreSQL nothing is measured by step. The whole test once took 7 min 45 s, about 7 ms for each asset, before the fix.

## Assumptions

Check these first. If one is wrong, change the plan before the code.

- The fix of `AssetDao.lockPurged` (Trello card 1153) is on `trunk`.
- On PostgreSQL most of the time goes into round trips and one commit for each asset. This was read from the code. Waiting
  for the disk at each commit is not it: turning that wait off made no difference in an earlier trial (47 seconds for 8,001
  assets, against 46 and 53). Group 1 settles it.
- 500 assets in one transaction hold their locks, and SQLite's one write connection, for a few tens of milliseconds. The
  trial took 13 ms, without Faces.
- `PersonService.lockAssetPeople` and `deleteUnnamedPeopleWithoutFaces` take sets already and need no change.

## Tasks

### 1. Measure PostgreSQL

1. Time the stages of a purge of 66,000 assets on PostgreSQL, with nothing else running: the marking, each of the first two
   stages, and in the last one the lock, the people, the `DELETE` and the commit. Seed with `seedCopies` in a temporary test.
2. Do it again with assets that have Faces, albums and an Import file, as real ones do.
3. Read the plan of `AssetDao.lockPurgedStatement` there with `EXPLAIN (ANALYZE, BUFFERS)`.
4. Go on only if the last stage is a large part of the time. If the first two weigh more, plan those first.

### 2. The Import files' lock order

`docs/READINESS.md` notes a possible deadlock: a purge's delete clears `import_file.asset_id` in an order of the database's
own (`ON DELETE SET NULL`), and the prune deletes the same rows in another. A batch reaches more of those rows in one
transaction, so this comes before the batches.

5. Write the two-writer test on PostgreSQL and see it deadlock (**Lock-order tests**, `docs/testing-patterns.md`). If it
   cannot, say why in the pull request, and keep the locks below only if the batches need them.
6. Before its delete, the purge locks the Import files that name its assets, in ID order, by a statement of its own.
7. The prune (`ImportDao.deleteClosedBefore`) locks the files of the Imports it deletes, in ID order, after the Imports.
8. Update both rows in **What each writer takes** (`docs/concurrency.md`), and the note in `docs/READINESS.md`.

### 3. Delete a set of assets

9. `AssetDao.lockPurged` and `leaveStackOf` take a set, bound with `$inIdSet`. The lock answers the IDs it may delete. It
   keeps its shape: the `IN` that finds the rows by their indexes, and the conditions outside. The plan test without SQLite
   statistics covers the new statement.
10. `PurgeService.deletePurgedAsset` becomes a delete of a set, in one transaction with one order: the assets by ID, with
    those that still name one as their primary; the people of their Faces by ID; the Import files by ID; then the Stacks'
    pointers, the `DELETE`, and the unnamed people left with no Face.
11. An ID that the lock does not answer is left out and logged at DEBUG, as now: gone already, not marked for purging, or a
    Recoverable asset. It fails nothing.
12. `EditRenderService.forget` runs for each deleted asset, after the commit.

### 4. Batches in the queue

13. `DeletePurgedFromDBFlow` groups up to about 500 assets of one Library. It takes what is waiting and never holds a single
    asset back to fill a batch, so the purge of one photo is as quick as now. Replace the `mapAsync` with one that states
    that batches run one after another.
14. A batch that fails is run again one asset at a time. Only an asset that fails alone is logged at ERROR and stays marked for
    purging.
15. Call `settled` once for each asset of a batch, whatever became of it, in a `finally`. The Background task counts by it, and
    the daily job queues again only what has left the queue.
16. Call `finishRemovals` once after a batch that held an External asset, not once for each.
17. Leave the first two stages as they are, so an asset reaches a batch only after its covers have moved and its files are
    gone. A batch may hold assets that different accounts purged. The delete needs the Library alone.

## Tests

Test-first, each on SQLite and PostgreSQL:

- A batch deletes its assets, their Faces, Edits and memberships, and the unnamed people left with no Face. A named Person
  stays.
- The database refuses one row of a batch (`refuse`): the others are deleted, that one stays marked, and the Background task
  still ends.
- A batch holds a Recoverable asset, one already gone and one not marked: none is touched and the rest are deleted.
- A batch holds a Stack's primary, and assets in the Trash that still name it.
- Assets of two Libraries are purged together: each batch stays in its Library.
- The number of statements does not grow with the assets of a batch (`StatementCall.during`).
- The last asset of a removed External folder is purged in a batch: the External folder is deleted.
- On PostgreSQL, a batch meets an account write, a merge of people and the prune of the Import history without a deadlock.

## What to deliver

- The change, in one pull request for group 2 and one for groups 3 and 4.
- The times before and after on both engines, for 66,000 assets, in the pull request.
- `docs/library-operations.md` (**The purge queue**) and `docs/concurrency.md` updated where they say how the last step runs.

## Out of scope

- Deleting files several at a time, and giving each Library a queue of its own. `docs/READINESS.md` has both.
- Batches in the first two stages, unless group 1 shows that they matter.
- Move, recycle, restore and the marking for purging: each is one transaction over a set already, and stays so.
