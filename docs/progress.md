# Progress: Background tasks and their feed

Only what the code does not show. The import status feed (`docs/import.md`) and the migration feed are
separate.

## Do

- **A report, and a message of the feed, is the whole state, never a change to it.** Either may be lost, and reports may
  come out of order.
- **Count files or assets, nothing else**: the feed adds the counts of all tasks into one sum.
- **Put no server path and no exception's message into a report**, and no reason why files cannot be reached into the
  feed. Every account but a Guest reads it, and the reasons are an Admin's alone.
- **Decide who sees a task in `Progress.Viewer.sees` only.** Give a class of Library tasks no `needs` only if every
  account on the feed may see them.
- **The actor reads no database, no Setting and no clock.** Its waits are timers, so that tests can move the time.
- **The feed carries no words, and the footer asks the server for nothing.**
- **Give a new class or phase its icon and verb** in `js/stores/background-tasks.js`, and its words in
  `docs/ui/user-facing-messages.md`. No check finds a missing one. A Migration step needs neither.

## What looks like a bug and is not

- An Import shows as stalled while one large file arrives, as it counts files, not bytes.
- Previews queued at start show as stalled for all Libraries but one: the queue does one after another.
- A backup shows as stalled while it copies one large file: the server cannot tell a slow copy from a hung drive.
- The scan for missed faces can finish below its total: it does not count what it leaves for a later scan.
- A task that ends within `SHOWN_AFTER` never shows, even if it failed. The end of a duplicate check is told all the same:
  `duplicate_check` is the ID of the Library's last one to end, and a page reloads its number of Duplicate sets when that
  changes.
- An ended task's counts stay in the sums until its scope is idle, or the sums would jump back. A stalled task does not
  keep the scope busy, or it could hold them for an hour.

## A scan

- The walk is a task only if an Admin's action started the scan (`isAskedFor`), as most other scans find nothing. The
  work that a scan finds always shows.
- In the `checking` task, count also a file that cannot be read or is passed over, or the task never reaches its total.

## A tally

- Call `taken` before the queue is offered an item, then `settled` or `lost` exactly once for it. Otherwise the task ends
  early, or never.
- `settled` means dealt with, not succeeded.
- Take assets that wait for the end of a purge's hold only then, or their task shows as stalled.

## A refresh

Take all of a scan's assets before offering the first, or the task ends and starts again between them. A stage must pass
a dropped one on to `SettleRefreshFlow`, or it is never settled.

## On the page

- The line changes no task while it is hovered or focused, while the panel is open, or under reduced motion, so that it
  does not change under a reader.
- Announce to screen readers only that all is done or that tasks failed, never progress.
