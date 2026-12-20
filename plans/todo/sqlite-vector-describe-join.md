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
