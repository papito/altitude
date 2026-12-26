# Progress: Background tasks and their feed

How long-running work reports its progress, the actor that keeps the reports, the progress feed, and what the main
page's footer shows of it. The import status feed (**Import history and the status feed**, `docs/import.md`) and the
migration feed (**The migration feed**, `docs/migrations.md`) are others.

## Do

Reports:

- **Report through a `TaskHandle`** of `ProgressService`, and an Import through `Report.of`. Nothing else makes a
  `Report`.
- **A report is the whole state of its task, never a change to it**, and its `seq` rises with every change. The actor
  keeps the latest and drops the rest, so a report may be lost, late or out of order.
- **End every task, once.** A task that only goes silent shows as stalled, and is dropped after an hour. `track` and
  `trackAsync` end theirs. Whoever calls `start` ends that task.
- **Call `settled` or `lost` exactly once for every item that a tally has taken**, and `taken` before the queue is
  offered the item. Otherwise its task never ends, or ends before its last item (**A tally**).
- **Count files or assets**, since the feed adds the counts of all tasks into one sum. Leave `total` empty while it is
  not known.
- **Put no path on the server and no exception's message into a report.** A label is a name that a user gave, and the
  log has the reason for a failure.

The actor and the feed:

- **`Progress.Viewer.sees` alone decides who sees a task**, by the Permission that `TaskClass` names. Add no check of
  your own to a controller or a page.
- **The actor reads no database, no Setting and no request context.** A message brings all that it needs.
- **Every wait is a timer of the actor**, never a read of the clock, so that `ProgressWsActorTests` can move the time.
- **A message is everything its socket may see**, never a change to the one before. So a missed message loses nothing,
  and a reconnect is just a connect.
- **The feed carries no words.** The words for a class, a phase and a state are the page's, which also escapes the
  label.
- **The feed names no reason why files cannot be reached**: every account but a Guest reads it, and the reason is an
  Admin's alone.
- **The page draws what the feed says, and no more.** It adds up no progress and asks the server for nothing.

## How a process reports

`ProgressService` has the contract of a handle: `track`, `trackAsync` for work that answers a `Future`, and `start` for
a task that its owner ends. `Altitude.scala` sends the reports of all handles, and `Report.of` for every committed
change to an Import, to `ProgressWsActor`. The `seq` of an Import's reports is `Import.progress`.

**A new class or phase** is a case of `TaskClass` or `TaskPhase`. No check compares these with the page, which needs in
`js/stores/background-tasks.js` an icon for a class (`CLASS_ICONS`) and a verb for a phase (`VERBS`, and `UNNAMED` where
its tasks have no label), and the words in [user-facing-messages.md](ui/user-facing-messages.md).

What the code of each process does not say of its task:

- **An Import** counts files, not bytes. While one large file arrives it reports nothing, and shows as stalled.
- **Previews after a Server restore**: the tasks of all Libraries start at once, but the queue does one Library after
  another, so those that wait show as stalled.
- **A backup** reports nothing while the database or one file is copied, or while old Backups are deleted, so it shows
  as stalled and may be dropped until the next file. This is on purpose: the server cannot tell a slow copy from a drive
  that does not answer. `BackupService.status` tells Admins of a run that hangs, and of originals that a finished run
  missed.
- **The scan for missed faces** does not count an asset that it leaves for a later scan as done, so its task can finish
  below its total.
- **A Migration step** (`MigrationFeed`) runs before there is an `Altitude`. Its reports never reach the progress actor,
  only the migration page, so the main page needs no icon and no words for it.

### A scan

A scan first walks its directory and remembers what it found. Most of a round's scans find nothing, so **that part is a
`scanning` task only if somebody asked for the scan** (`isAskedFor`). The work that it finds always shows: an External
folder's `checking` task, then the Import that the scan opens, and an External folder's refresh.

- **Asked for** are Scan now and anything else an Admin does that starts a scan, such as an edit or a Restore of an
  External folder. A round's scan, one that a change in the directory starts, and those that follow another
  (`LookAgain`) are not. External folder scans that wait for another start as one, which is asked for if any of them
  was.
- **A scan that is refused before its walk starts no task**, and one that stops during it ends its task as finished: the
  Watch folder's card, the External folder's dialog or the log says why. Only an exception ends the task as failed.
- **The `checking` task** (`ExternalMoves.follow`) covers the reads of originals that were rewritten and of files that
  may be moved originals, whatever started the scan. Count every file there, also one that cannot be read or is passed
  over, or a scan that stops never reaches its total. A quiet scan (**Scans**, `docs/external-folders.md`) has no such
  task.

### A tally

The items of a queue arrive and settle one by one, on several threads. A `QueueTally` counts them for each key, such as
a Library's ID, and reports a key's items as one task, from the first taken to the last settled. Items taken meanwhile
join it. The purge, refresh and preview queues each have one.

- **`settled` means that the item has left the queue**, whatever became of it. So a task counts the items dealt with,
  not those that succeeded. `lost` is for items that never entered the queue, such as those that
  `QueuedPipeline.offerAll` answers as refused.
- **Give the queue a `whenFailed` that calls `failAll`** (**The queues**, `docs/import.md`).
- **An item that is never settled or lost keeps its key's task from ending**, as when the queue's own supervision drops
  it before the stage that settles it. Later items of the key join that task, which stays short of its total until a
  restart or `failAll` ([READINESS.md](READINESS.md)). An item settled twice can end the task while another is still in
  the queue.

### A purge

One task for each Library, with the tally in `PurgePipelineService` (**The purge queue**, `docs/library-operations.md`).
The last stage settles every asset that reaches it, and a stage before it settles each asset that it drops
(`PurgeStage`). So the task counts the assets that have left the queue, not those purged. Assets that wait for the end
of the hold are taken only then, or their task would show as stalled.

### A refresh

One task for each External folder, with the tally in `RefreshPipelineService` (**Refresh of an External asset**,
`docs/import.md`). `ExternalRefreshes.offerAll` takes all the assets that a scan hands over before it offers the first,
settles each that it passes over, and is the only one that offers to the queue. `SettleRefreshFlow` settles every asset
that was queued, a dropped one too, so a stage has to pass a dropped refresh on.

## The progress actor

`ProgressWsActor` keeps the latest report of every task, the state of each Library's files and every open socket, in
memory. Its constants have the times, and its comments the rules for a task that is young, silent or ended.

- **The sums keep an ended task's counts until its scope has been idle for `LISTED_FOR`**, so a bar fills as tasks end
  and does not jump back. A scope counts as idle while its only tasks under way are stalled ones, or one of those would
  hold the sums until it is dropped.
- **An ended task is remembered while it is listed or summed**, so that a late report does not bring it back.
- **The state of each Library's files** is the one told last (`FileStores.onChange`, `FilesChanged`). The state that a
  new socket brings counts only if the actor has been told nothing of that Library yet, as a change may have come since
  it was read.

## The progress feed

The WebSocket `ProgressController.feed`, which the main page (Browse, Triage and the Trash) opens for every account but
a Guest. `Progress.frame` makes each message, with the field names of `Api.Field.Progress`, and
`js/listeners/background-tasks.js` hands it to the `backgroundTasks` store.

- `done` and `total`, of the top line and of a class, sum the tasks that have a total. `unknown` counts those under way
  that have none. The files that a scan's walk found are in no sum, as they are not work done.
- **A `total` can be 0 while work is under way**, so never divide by it. A class's `tasks` can be empty while it is
  summed.
- The top line sums what the account may see, so two accounts' sums can differ.
- `files` is the state of the Library's files (**Object stores**, `docs/runtime.md`): `reachable`, `unreachable` or
  `not_checked`, which is no outage. On This server it is always `reachable`. What it changes on the page is **Files
  that cannot be reached** (`docs/ui/results.md`).

### Who sees what

A socket is sent the tasks of its own Library whose class's `needs` the account holds and, for an Admin, the server's. A
task that the account does not see is in none of its sums. The classes with no `needs` are meant for every account on
the feed: `external_folder`, `preview` and `people` show what the folder tree, the grid and the People tab show
everybody. A `backup` is hidden by its scope, the server.

## On the page

`js/stores/background-tasks.js` works out what the footer's line and its panel show, and
`includes/background_tasks.scala.html` draws it.

- **The line** shows one task under way, or the outcome once nothing is. **The tasks take turns on it**, stalled ones
  only when nothing else is under way. The turns wait while the pointer or the keyboard focus is on the line, while the
  panel is open, and always under reduced motion, so that nothing changes as a user reads or clicks it.
- **The panel** leaves out finished scans and checks, as the work they found is a task of its own. If only those
  finished, the outcome names the folder scanned rather than say that all is done.
- **Finished work has an outcome only on a page that saw it under way**, and never beside a failure. Failed tasks show
  on any page for as long as the feed lists them.
- **A snackbar message covers the line** while it shows (**Snackbar**, `docs/ui/dialogs.md`). The line can still take
  the focus, and shows while the keyboard has it there.
- **A lost connection** empties the line and the panel at once, as what they say may be out of date, and the page does
  not report it. A hidden tab closes its own socket but keeps its last message, to show the outcome on return.
- **Screen readers are told** only that all is done or that tasks failed. Leave the progress out of the name of the
  line's button, or a screen reader may read out each change of it. The panel's rows have it as text.
