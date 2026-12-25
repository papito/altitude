# Describe search on SQLite: the vector scan as the inner loop of a join

## Goals

While the "Kept original" work (https://github.com/papito/altitude/pull/79) was being built, the SQLite bundle failed
from time to time. From `DescribeSearchTests` on, 600 to 840 tests failed with "rows not found". The cause found was in
trunk's code, not that change, and it can happen in production too:

- `SqliteSearchDialect.ranked` joins the matching assets to the `scanned` CTE, sqlite-vector's `vector_full_scan` over
  the SigLIP 2 embeddings, by rowid.
- When stale planner statistics make SQLite run that scan as the inner loop of the join, the vendored sqlite-vector
  (0.9.92, according to the investigation) returns only the first match.
- It also leaves a pooled read connection stuck on an old snapshot, so later reads on that connection miss rows.
- A probe outside the tests reproduced it: `Probe2.java`, kept in the session's scratchpad, which may have been cleared
  since.

Make the Describe ranking correct whatever plan SQLite picks, then upgrade sqlite-vector.

## What to look at

- How the plan flips. Run `EXPLAIN QUERY PLAN` on the ranked statement with fresh statistics and with stale ones (`ANALYZE`
  on a small table, then grow it), and write down which plan puts the scan on the inside.
- The snapshot left on the read connection. Check whether a statement left unfinished or unreset after the short scan
  keeps its read transaction open in the pool.
- sqlite-vector 1.2.0's changelog. Per the investigation it fixes the scan but not the slow plan. Packaging steps for a
  vendored library are in `docs/packaging.md`.

## The change

1. A failing test first: a Describe search whose plan puts the scan on the inside, forced with stale statistics, must rank
   every match. A second read on the same pooled connection must then see current rows.
2. Keep the scan on the outside: mark the `scanned` CTE `AS MATERIALIZED`, or put it on the left of a `CROSS JOIN`, which
   SQLite never reorders. Recommended: `AS MATERIALIZED`, because it says what is meant and keeps the join as it is.
3. Make sure the scan's statement is finished and reset, so the read connection goes back to the pool clean.
4. Upgrade the vendored sqlite-vector to 1.2.0 for all four platforms, following `docs/packaging.md`.

## What to deliver

The fix with its test, then the upgrade, as two changes, and a READINESS line if the stuck snapshot turns out to be a
pool-level risk beyond this statement.

## Out of scope

PostgreSQL's Describe search, which uses its own vector index.

## Found since (2026-12-24)

A SQLite bundle failed the same way during the work on backups, and the investigation reproduced it with the app's own
statements. It adds this:

- **Faces are affected too, and what they save is wrong for good.** `FaceDao`'s nearest Faces (`searchClosestFaceMatches`
  and what shares its statement) leaves the join order to the planner as well. Recognition during an import then compares
  a Face with too few people, and may start a new Person for someone already known. The short list of candidates was
  shown, not a whole import.
- **The leak is the extension's.** It leaves an internal statement unfinalized, so closing every JDBC statement, a
  rollback or a commit does not end the read. The connection stays on its old snapshot, and the write-ahead log grows
  until the server restarts.
- **When it happens.** The planner's statistics were taken (`PRAGMA optimize`) while the table, or a partial index of it,
  was empty or nearly so:

  | Statistics taken with | Then | Found |
  |---|---|---|
  | Triage empty, 303 sorted assets | 40 added to Triage, Describe search in Triage | 1 of 40 |
  | 1 asset in the Library | 60 added, Describe search | 1 of 61 |
  | 1 enrolled Face | 12 people added, nearest Faces | 1 of 13 |
  | 30 enrolled Faces | 12 people added, nearest Faces | 42 of 42 |

- **A small fix that worked** on the failing cases, with the SQL rewritten in the driver: both joins of the Face statement
  as `CROSS JOIN`, which fixes their order in SQLite, and `scanned (asset_rowid, distance) AS MATERIALIZED (` for the
  Describe search. The second may be slow in a large Library with misleading statistics, which was not measured.
- **A test that needs no order of suites**: in one transaction that is rolled back, add one asset, run `ANALYZE`, add
  several more, and expect the Describe search to find them all; the same for the nearest Faces.
