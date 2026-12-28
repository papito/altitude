# Progress: Background tasks and their feed

The import status feed (**Import history and the status feed**, `docs/import.md`) and the migration feed (**The
migration feed**, `docs/migrations.md`) are separate.

## Do

Reports:

- **Make a `Report` only through a `TaskHandle`** of `ProgressService`, or `Report.of` for an Import.
- **A report is the whole state of its task, never a change to it**, and its `seq` rises with every change. Reports may
  be lost, late or out of order.
- **End every task that you `start`.** `track` and `trackAsync` end theirs.
- **In a tally, call `taken` before the queue is offered an item, then `settled` or `lost` exactly once** for it, or the
  task never ends, or ends early (**A tally**).
- **Count files or assets**, since the feed adds the counts of all tasks into one sum. Leave `total` empty while it is
  not known.
- **Put no path on the server and no exception's message into a report.** A label is a name that a user gave, and the
  log has the reason for a failure.

The actor and the feed:

- **`Progress.Viewer.sees` alone decides who sees a task** (**Who sees what**). Add no check to a controller or a page.
- **The actor reads no database, no Setting and no request context.**
- **Every wait is a timer of the actor**, never a read of the clock, so that `ProgressWsActorTests` can move the time.
- **A message is everything its socket may see**, never a change to the one before.
- **The feed carries no words.** The page has the words for a class, a phase and a state, and escapes the label.
- **The feed names no reason why files cannot be reached**: every account but a Guest reads it, and the reason is an
  Admin's alone.
- **The footer draws what the feed says.** It adds up no progress and asks the server for nothing.

## How a process reports

The `seq` of an Import's reports is `Import.progress`. `Altitude.scala` hands all reports to `ProgressWsActor`.

**A new class or phase** is a case of `TaskClass` or `TaskPhase`. No check compares these with the page, which needs:

- in `js/stores/background-tasks.js`, an icon for a class (`CLASS_ICONS`) and a verb for a phase (`VERBS`, and `UNNAMED`
  where its tasks have no label);
- the words in [user-facing-messages.md](ui/user-facing-messages.md).

Some tasks show as stalled while they work:

- An Import, while one large file arrives, as it counts files, not bytes.
- Previews queued at start: the tasks of all Libraries begin at once, but the queue does one Library after another.
- A backup, while it copies the database or one file, or deletes old Backups. This is on purpose: the server cannot
  tell a slow copy from a drive that does not answer (`BackupService.status` reports a run that hangs).

The scan for missed faces does not count an asset that it leaves for a later scan, so its task can finish below its
total.

**A Migration step** runs before there is an `Altitude`. `MigrationFeed` passes its counts to the migration page, not to
the progress actor, so the main page needs no icon and no words for it.

### A scan

- **The walk is a `scanning` task only if somebody asked for the scan** (`isAskedFor`), as most of a round's scans find
  nothing. The work that a scan finds always shows.
- **Asked for** are Scan now and anything else an Admin does that starts a scan, such as an edit or a Restore of an
  External folder. A round's scan, one that a change in the directory starts, and one that follows another
  (`LookAgain`) are not. External folder scans that wait for another start as one, asked for if any of them was.
- A scan refused before its walk starts no task. Only an exception ends a scan's task as failed, so one that is stopped
  ends as finished.
- In the `checking` task (`ExternalMoves.follow`), count every file, also one that cannot be read or is passed over, or
  a scan that stops never reaches its total. A quiet scan has no such task (**Scans**, `docs/external-folders.md`).

### A tally

A `QueueTally` reports the queued items of a key, such as a Library's ID, as one task, from the first taken to the last
settled. Items taken meanwhile join it.

- `settled` counts an item as dealt with, whatever became of it, so a task does not count successes. `lost` takes it off
  the total, as for the items that `QueuedPipeline.offerAll` answers as refused.
- **Give the queue a `whenFailed` that calls `failAll`** (**The queues**, `docs/import.md`).

### A purge

One task for each Library (**The purge queue**, `docs/library-operations.md`). **Build a stage that can drop an asset
with `PurgeStage`**, which settles it. Assets that wait for the end of the hold are taken only then, or their task would
show as stalled.

### A refresh

One task for each External folder (**Refresh of an External asset**, `docs/import.md`). **Offer to the refresh queue
only through `ExternalRefreshes.offerAll`**, which takes all of a scan's assets before it offers the first, and settles
those that it passes over. `SettleRefreshFlow` settles each queued one, so a stage must pass a dropped one on.

## The progress actor

`ProgressWsActor` keeps everything in memory. Its constants have the times.

- A task shows only once it has run for `SHOWN_AFTER`: one that ends sooner never shows, even if it failed.
- A silent task is stalled, then dropped, and a later report brings it back.
- **The sums keep an ended task's counts until its scope has been idle for `LISTED_FOR`**, so that they do not jump
  back. A stalled task does not keep its scope busy, or it could hold the sums until it is dropped.
- An ended task is remembered while it is listed or summed, so that a late report does not bring it back.
- The state of the files that a new socket brings counts only if the actor has none for that Library yet, as it may be
  older than the last `FilesChanged`.

## The progress feed

`ProgressController.feed` is a WebSocket that the main page opens for every account but a Guest. `Progress.frame` makes
each message, and `js/listeners/background-tasks.js` receives it.

- The page reads only `files` and each class's name and `tasks`, not the sums (`running`, `done`, `total`, `unknown`).
- **A `total` can be 0 while work is under way**, so never divide by it. A class's `tasks` can be empty while it is
  summed.
- `files` is `reachable`, `unreachable` or `not_checked`, which is no outage (**Object stores**, `docs/runtime.md`).
  What it changes on the page is **Files that cannot be reached** (`docs/ui/results.md`).

### Who sees what

A socket is sent the tasks of its own Library whose class's `needs` the account holds and, for an Admin, the server's. A
task that the account does not see is in none of its sums. Give a class of Library tasks no `needs` only if every
account on the feed may see them, as `external_folder`, `preview` and `people` show what the folder tree, the grid and
the People tab show everybody. A `backup` is hidden by its scope, the server.

## On the page

`js/stores/background-tasks.js` works out what the footer's line and its panel show, and
`includes/background_tasks.scala.html` draws it.

- The tasks take turns on the line. The turns wait while the pointer or the keyboard focus is on it, while the panel is
  open, and always under reduced motion, so that it does not change under a reader.
- Put a phase that only looks for work in `looksForWork`: once finished, it leaves the panel, as what it found is a
  task of its own.
- A snackbar message covers the line (**Snackbar**, `docs/ui/dialogs.md`). The line can still take the focus, and shows
  while the keyboard has it there.
- Announce to screen readers only that all is done or that tasks failed, never each change of progress.
