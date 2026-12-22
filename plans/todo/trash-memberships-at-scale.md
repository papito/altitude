# Recycle and restore at scale, with the memberships they now keep

## Goals

A recycle now keeps every asset's album and Location memberships aside in `recoverable_membership`, and every way out of
the Trash puts them back (pull request https://github.com/papito/altitude/pull/78). `docs/READINESS.md` says that a
recycle over a whole search pays for those rows too, marked as unconfirmed.

Measure it, and confirm or drop that note.

## What to look at

- A whole-search recycle, a Restore of the whole Trash and a move of it out of the Trash, over 100,000 assets, each in an
  album and a Location, on SQLite and on PostgreSQL.
- Time, and how long each one holds the write connection (SQLite) or its row locks (PostgreSQL).
- Compare a run with the same assets in no album or Location, to see what the memberships add.
- `ExternalFolderScaleTests` measures an External folder's removal the same way; follow its shape. `atScale` and the
  seeding helpers are described in `docs/testing-patterns.md`.

## What to deliver

A Slow-tagged scale test like `ExternalFolderScaleTests`, the numbers in its pull request, and the READINESS note
confirmed with them or dropped. If a statement is the slow part, a plan to fix it rather than the fix.

## Out of scope

Renaming `recoverable_membership` (for example to `recycled_membership`), which waits for the next schema change.
