# Progress: Background tasks and their feed

How the server learns how far along its long-running work is, and tells every open page: the reports, the actor that
keeps them, the progress feed, and what the main page's footer shows of it. The feed also says whether the Library's
files can be reached. Read it before you report the progress of a new process, add a class or a phase, or change the
actor, its times, the feed's message or the footer's line and panel.
The import status feed, which swaps HTML into the Import page, is another feed (**Import history and the status feed**,
`docs/import.md`), and so is the migration page's (**The migration feed**, `docs/migrations.md`). The words used here
(Background task, Import, Library, Permission) are in [CONTEXT.md](../CONTEXT.md).

## Do

Reports:

- **Report through a `TaskHandle`**, and an Import through `Report.of`. Nothing else makes a `Report`, so no process
  can send a change in place of a state (**A handle**).
- **A report is the whole state of its task, never a change to it**, and its `seq` rises with every change to the
  task. The actor keeps the latest and drops the rest, so a report may be lost, late or out of order.
- **Give a task an ID that no other task has**, in any Library or class. The actor knows a task by its ID alone.
- **End every task** with a report that is `Finished` or `Failed`, and report nothing about it afterwards. A task
  that only goes silent shows as stalled, and is dropped after an hour. `track` and `trackAsync` end theirs. Whoever
  calls `start` ends that task.
- **Call `settled` or `lost` exactly once for every item that a tally has taken**, and take it before it is offered
  to the queue. Otherwise its task never ends, or ends before its last item (**A tally**).
- **Never block in an `onReport` listener.** It runs under the handle's lock, on the thread of the work or of
  the handle's timer.
- **Count files or assets**, since the feed adds the counts of all tasks into one sum. Leave `total` empty while it is
  not known.
- **Put no path on the server and no exception's message into a report.** A label is a name that a user gave, and the
  feed gives no reason for a failure: the log does.

The actor and the feed:

- **`Progress.Viewer.sees` alone decides who sees a task.** `TaskClass` names the Permission that each class takes, if
  any. Add no check of your own to a controller or a page.
- **The actor reads no database, no Setting and no request context.** A message brings all that it needs.
- **Every wait is a timer of the actor**, never a read of the clock, so that `ProgressWsActorTests` can move the time.
- **A message is everything its socket may see**, never a change to the one before. So a page replaces the one it
  has, a missed message loses nothing, and a reconnect is just a connect.
- **The feed carries no words.** The words for a class, a phase and a state are the UI's. A label is a user's text,
  which the UI escapes.
- **The feed names no reason why files cannot be reached**, as every account but a Guest reads it, and the reason is an
  Admin's alone.
- **The page draws what the feed says, and no more.** It adds up no progress and asks the server for nothing
  (**On the page**).

## How a process reports

The actor takes a report as `ProgressWsActor.Reported`, sent to `Altitude.actorSystem` from any thread. A `Report`
(`models/Progress.scala`) names its task, class, phase and scope, and carries the label, the counts, the state and
`seq`.

- **`seq` orders the reports of one task**, so a report that does not raise it is dropped (**The progress actor**).
- **The scope** is a Library or the server (`TaskScope`). It decides whose pages are told (**Who sees what**).
- **A new class or phase** is a case of `TaskClass` or `TaskPhase`. Its `apiValue` is its name in the feed, and a
  class's `needs` is the Permission needed to see its tasks, if any. The actor and `Progress.frame` stay as they are.
  The page needs a class's icon and a phase's words in `js/stores/background-tasks.js`.

An Import is reported by a listener, and every other process through a handle: a scan, a backup or a Migration step
through its own (**A scan**, **A backup**, **A Migration step**), and a purge, a refresh or the Previews after a Server
restore through their queue's tally (**A tally**, **A purge**, **A refresh**, **Previews after a Server restore**).

### An Import

The `ImportService.onChange` listener in `Altitude.scala` sends `Report.of` for every committed change to an Import:

- `seq` is `Import.progress`, which also orders the import status feed: the listener may be told of changes out of
  order (**Import history and the status feed**, `docs/import.md`).
- The task has the Import's ID, its source as the class, the phase `importing` and the Import's name as the label.
- `done` counts the files settled, and `total` those expected. An upload opened without a number of files has no total
  until it is marked complete.
- An Import in progress is `Running` and a closed one `Finished`. None is `Failed`: what became of each file is in the
  Import history.
- An upload counts files, not bytes. While one large file arrives it reports nothing, and shows as stalled after 2
  minutes.

### A handle

A process names its task with a `TaskOf` (the class, the phase, the scope and the label) and is given a `TaskHandle`
by `app.service.progress` (`ProgressService`). The handle makes the task's ID, keeps its counts and sends its reports.

| Call | For |
|---|---|
| `track(of)(work)` | Work that is done when it returns. The task ends as finished then, or as failed if the work throws; the exception still reaches the caller. Work that answers a `Future` does not compile: its task would end too soon |
| `trackAsync(of)(work)` | Work that is done when its `Future` is. The task ends as finished or failed with it |
| `start(of)` | A task that its owner ends with `end`, as a tally does (**A tally**) |

- `advance` adds to the items done, and `expect` to the total: a task has no total until its first `expect`. Any
  thread may call them.
- **A handle reports at three moments:**
  - as the task starts, running, with nothing done and no total;
  - `ProgressService.REPORT_AFTER` (250 ms) after the first change not yet reported, with the counts as they are
    then. Many changes make one report, so a hot loop sends at most 4 a second, and the last change is always sent;
  - at `end`, at once, with the last counts and the state.
- After `end`, a call does nothing.
- The counts are read, numbered and sent under the handle's lock, so a task's reports are sent in the order of their
  `seq`.
- Nothing that a handle does throws into the work. A listener's exception is logged. So is a timer refused by the
  scheduler, as when it has stopped: that task then does not report again until its end.
- `TaskHandle.none` counts and reports nothing, for work that nobody asked for. `track` with `isReported = false`
  starts no task and runs the work with this handle.
- `ProgressService.onReport` adds a listener of every handle's reports. `Altitude.scala` registers the one that sends
  them to the actor, and a test registers its own.
- The timer runs on the actor system's scheduler, so `ProgressServiceTests` moves the time as the actor's tests do.
  The stop does not cancel it: it fires once, and the actor system outlives `Altitude.cleanup`.

### A scan

A scan first looks for work: it walks its directory and remembers what it found. That part is a task only if somebody
asked for the scan, because a round's scans mostly find nothing. The work that it finds always shows: an External
folder's `checking` task, below, then the Import that the scan opens (**An Import**), and an External folder's refresh
(**A refresh**).

| Scan | Asked for by | Its `scanning` task |
|---|---|---|
| A Watch folder's (`WatchFolderService.scan`) | Scan now | Of class `watch_folder`, labelled with the Watch folder's name. `walkAndRemember` runs in `track` |
| An External folder's (`ExternalScan.scan`) | Scan now, or anything else an Admin does that starts a scan, such as an edit or a Restore (`scanNow`, `restore`) | Of class `external_folder`, labelled with the External folder's name. The walk and `ExternalMemory.remember` run in `track` (`ExternalRuns.begin`) |

- `isAskedFor` tells either scan whether somebody asked for it. Its task belongs to the directory's Library and
  counts each file as the walk finds it, with no total.
- **Nobody asked for** a round's scan, a scan that a change in an External folder's directory starts, or the scans that
  follow another (`LookAgain`), even if somebody asked for that one.
- **An External folder's scans that wait for another start as one** (**Scans**, `docs/external-folders.md`), which
  counts as asked for if any of them was.
- **A scan that does not reach its walk starts no task**: one refused while another runs, one of a Watch folder or
  External folder that is paused or removed, or whose directory is found unavailable before the walk, and one of a
  Watch folder whose destination is in the Trash.
- **A scan that stops early ends its task as finished**: the walk met one of the app's own directories, an External
  folder's directory could not be listed or is empty though it had originals, or the Watch folder or External folder
  was removed or given another path meanwhile. The Watch folder's card, the External folder's dialog or the log says
  why. Only an exception ends the task as failed.

**The `checking` task** is an External folder's alone. Before it offers any file, a scan that is not quiet (**Scans**,
`docs/external-folders.md`) reads the originals that were rewritten and the files that may be moved originals
(`ExternalMoves.follow`, in `trackAsync`). Whatever started the scan, those reads are a task of class
`external_folder`, labelled with the External folder's name:

- **It counts each file to read once its read has ended.** The total comes in two parts: the rewritten originals when
  the task starts, and the files that may be moved originals once the rewritten ones are read.
- **A file that cannot be read counts too**, and so does one that the scan passes over, because it changed since the
  walk or because the scan has stopped, as when the server stops or the External folder is paused, edited or removed.
  So a scan that stops counts the rest within moments, and its task ends as finished, at its total.
- **It ends once the moves are written**, and as failed only if the scan fails.
- **A quiet scan has no such task.** One that is not quiet but has nothing to read has a task with a total of 0, which
  lasts while the moves are worked out and written: usually too short to be shown.

### A tally

The work of a queue arrives and settles piece by piece, on several threads, so no single call spans one of its tasks.
A `QueueTally` (`pipeline/QueueTally.scala`) counts what one queue is handed and what has left it, for each key, and
reports a key's items as one task: from the first item taken to the last settled. A key names what the items of one
task belong to, a Library or an External folder. The tally is made with the queue's class and phase, and holds a handle
from `start` for each key that has items left. The purge, refresh and preview queues each have a tally.

| Call | When | What it does |
|---|---|---|
| `taken(key, scope, label, items)` | Before the queue is offered the items | Adds them to the total. Unless the key has a task under way, one starts, with that scope and label |
| `settled(key, items)` | Items have left the queue, whatever became of them | Adds them to the items done |
| `lost(key, items)` | Items counted as taken never entered the queue, as when it refuses them: `QueuedPipeline.offerAll` answers how many | Takes them off the total |
| `failAll()` | The queue's stream has failed: each queue calls it from its `whenFailed` (**The queues**, `docs/import.md`) | Ends every task as failed |

- **A task ends as finished once nothing is left of its key**: as many items have settled or been lost as were taken.
  The tally then forgets the key, as `failAll` forgets every key: the next item taken starts a new task. A task whose
  items were all lost ends with a total of 0.
- **An item that is never settled or lost keeps its task from ending**, as when the queue's own supervision drops it
  before the stage that settles it (**The queues**, `docs/import.md`). No stage relies on that supervision
  ([READINESS.md](READINESS.md)). The task shows as stalled and is dropped after an hour (**The progress actor**). The
  key's later items still join it: it shows again, short of its total by the items never counted, until a restart or
  `failAll`.
- **An item settled or lost twice can end its task while another item is still in the queue.**
- **A `settled` or `lost` for a key with no task under way does nothing**: after the task's end, after `failAll`, or
  for an item that was never taken. A task counts no more than it has left: if more settle than were taken, it ends at
  its total and the rest are not counted. Taking no items starts no task.
- Any thread may call a tally, and nothing that it does throws. Its lock covers the counts of every key, so an item
  that settles cannot end a task that has just been handed more.
- A tally reads no database and no request context.

### A purge

A Library's purge is one task of class `purge` and phase `purging`, with no label. It lasts from when the first of its
assets is handed to the purge queue until the last one is settled (**The purge queue**, `docs/library-operations.md`).
`PurgePipelineService` holds the queue's tally, keyed by Library ID.

- **`enqueue` takes each Library's assets before it offers them**, whoever hands them over: a purge of the Trash,
  Purge now, or the daily job and a server start, which purge what a Recovery window has ended for and queue the
  purge-pending assets again. Assets handed over while the Library's task is under way join it, but for those still in
  the queue, which `enqueue` passes over.
- **Assets handed over while the queue is held** (**The hold**, `docs/library-operations.md`) are taken when the hold
  ends, so none shows as stalled meanwhile.
- **The last stage settles every asset that reaches it** (`DeletePurgedFromDBFlow`), even one whose row is already gone
  or cannot be deleted. **The stages before it settle each asset that they drop** (`PurgeStage`): a Recoverable asset,
  or one whose covers cannot be moved or whose files cannot all be deleted. So the task counts the assets that have
  left the queue, not those purged. The log says which stay purge-pending.
- **Assets that the queue refuses are lost**, as when the server is stopping: `enqueue` takes them off the total, and
  they stay purge-pending.

### A refresh

The refresh of an External folder's assets whose originals were rewritten is one task of class `external_folder` and
phase `refreshing`, labelled with the External folder's name. It lasts from when a scan hands the first of them to the
refresh queue until the last one is settled (**Refresh of an External asset**, `docs/import.md`).
`RefreshPipelineService` holds the queue's tally, keyed by External folder ID.

- **`ExternalRefreshes.offerAll` takes all the assets that a scan hands over before it offers the first**, whatever
  started the scan. Those of a later scan join the task while it is under way. Nothing else offers to the queue, so
  every asset in it was taken.
- **`offerAll` settles each asset that it passes over**: one still in the queue from an earlier scan, one whose file
  changed since the walk or no longer reads as it did, one that was removed meanwhile, and every one left once the
  scan has stopped, as when the server stops or the External folder is paused, edited or removed.
- **The last stage settles every asset that was queued** (`SettleRefreshFlow`). A stage that drops a refresh passes
  it on, so a dropped one is settled there too. The task therefore counts the assets dealt with, not those refreshed.
- **Assets that never reach the queue are lost**: the one that the queue refuses, as it is closed or down then, and
  those after it, or those left if `offerAll` fails, which fails its scan. They are taken off the total, and a later
  scan hands them over again.

### Previews after a Server restore

A start makes the Previews that a Server restore did not have (**What differs on the restored server**,
[backup.md](backup.md)). Those of one Library are one task of class `preview` and phase `restoring_previews`, labelled
with the Library's name. It lasts from when the start queues them (`PreviewService.queueMissing`) until the last one is
settled. `PreviewService` holds the queue's tally, keyed by Library ID.

- **It counts the Previews dealt with, not those made.** The log says which could not be made.
- **The tasks of all Libraries start at once, but the queue does one Library after another**, so one that waits shows as
  stalled after 2 minutes.
- **Previews that the queue refuses are lost**, as when the server is stopping. The next start queues them again.

### A backup

A run of `BackupService` (**A run**, [backup.md](backup.md)) is one task of the server, of class `backup` and phase
`backing_up`, with no label. It runs in `track`, from before its start is recorded until the old Backups are deleted.

- **It counts the files that the run has dealt with**, those taken over from the latest Backup too. It has no total until
  the database is copied, and the page says that instead of a count. Files that appear meanwhile can raise the total.
- **It ends as failed if the run fails or is stopped.** One that only misses originals ends as finished, and
  `BackupService.status` tells of them.
- **It reports nothing while the database or one file is copied, or while old Backups are deleted**, so it shows as
  stalled after 2 minutes of that, and is dropped after an hour (**The progress actor**). This is on purpose: the server
  cannot tell a slow copy from a drive that does not answer, and "no recent updates" is true of both. The next file makes
  it show again. What tells Admins of a run that has read and written nothing for an hour is `BackupService.status`.

### A scan for missed faces

A run of `FaceScanService` (**The scan for missed faces**, `docs/faces.md`) is one task of the Library, of class `people`
and phase `finding_faces`, with no label. Its total is the assets that it found unmarked as it began. An asset that it
leaves for a later scan is not counted as done, so a task can end as finished below its total.

### A Migration step

A Migration runs before there is an `Altitude`, on an actor system of its own (**Startup**, [runtime.md](runtime.md)). Each
of its steps is a task of the server, of class `migration` and phase `migrating`, with no label. It never reaches the
progress actor or the progress feed, so the main page needs no icon and no words for it. Its reports only bring its
counts to the feed of the migration page (**The migration feed**, [migrations.md](migrations.md)).

## The progress actor

`ProgressWsActor` keeps the latest report of every task and every open socket, in memory.

- **A report** of a task that has already ended, or with a `seq` no higher than the task's, is dropped. Any other
  replaces the one that the actor had.
- **A task is shown once it is `SHOWN_AFTER` old** (1 second). One that ends sooner is never shown and is in no sum.
- **A push** goes out `PUSH_AFTER` (1 second) after the first change since the last push, to the sockets of each
  Library that changed. Many changes make one message, and a new task reaches a page up to 2 seconds after its first
  report.
- **A new socket** is sent its message at once, even when nothing is under way. That message is the feed's first:
  there is no greeting.
- **A silent task** shows as `stalled` once it has not reported for `STALLED_AFTER` (2 minutes). It still counts as
  under way, with its own counts, and its next report makes it `running` again. After `DROPPED_AFTER` (1 hour) it is
  dropped with a WARN, and leaves the list and the sums at once.
- **An ended task** stays in the list for `LISTED_FOR` (1 minute).
- **The sums** keep an ended task's counts until its scope has been idle for `LISTED_FOR`, so a bar fills as tasks end
  and does not jump back. A scope is idle while it has no tasks under way except stalled ones: a stalled task would
  otherwise hold the sums until it is dropped.
  - The wait starts when a task ends or stalls and its scope is then idle.
  - A stalled task that reports again during the wait cancels it, and the sums are kept. If it reports only after the
    wait, the ended tasks are already out of the sums.
  - If a task is first shown while its scope is idle, the sums start anew then, not at its first report.
- **An ended task is remembered** while it is listed or summed, and a report of it is dropped meanwhile. One that
  ended with no total is in no sum, but is remembered just as long. Once an ended task is forgotten, a report of it
  makes a new task. The same goes for a dropped task.
- Tasks are listed in the order of their first reports.
- **The state of each Library's files** is the one told last. `FileStores.onChange` tells the actor of each change
  (`FilesChanged`), which is pushed as a change to a task is, to that Library's sockets alone. A change of the reason
  alone is not pushed, as the message would be the same. A new socket brings the state as it was read when the socket
  opened. The actor uses it only if it has been told nothing of that Library yet, as a change may have come since.

A restart forgets every task. A second server process would know only the tasks reported to it (High availability,
[READINESS.md](READINESS.md)).

## The progress feed

The WebSocket `/progress/r/:repoId/feed` (`Urls.Progress.feed`, `ProgressController.feed`). Every message is the whole
state for its socket, made by `Progress.frame`, with the field names of `Api.Field.Progress`. The main page
(Browse, Triage and the Trash) opens the feed for every account but a Guest, and `js/listeners/background-tasks.js`
hands each message to the `backgroundTasks` store (**Alpine.js Stores**, `docs/ui/wiring.md`).

```json
{
  "running": 3, "done": 410, "total": 670, "unknown": 1,
  "classes": [
    { "class": "upload", "running": 2, "done": 370, "total": 550, "unknown": 1,
      "tasks": [
        { "id": "…", "label": "Holiday", "phase": "importing", "done": 120, "total": 300, "state": "running" },
        { "id": "…", "label": null, "phase": "importing", "done": 14, "total": null, "state": "stalled" },
        { "id": "…", "label": "Wedding", "phase": "importing", "done": 250, "total": 250, "state": "finished" }
      ] },
    { "class": "purge", "running": 1, "done": 40, "total": 120, "unknown": 0,
      "tasks": [
        { "id": "…", "label": null, "phase": "purging", "done": 40, "total": 120, "state": "running" }
      ] }
  ],
  "files": "reachable"
}
```

| Field | Of | What it holds |
|---|---|---|
| `running` | the top line, a class | How many of its tasks are under way, stalled ones too |
| `done`, `total` | the top line, a class | The sums of its tasks that have a total: those under way, and the ended ones while the sums keep them (**The progress actor**). An ended task's `done` is also counted as its total, so a failed one does not keep the bar from filling. A task that ended with no total, as a scan's walk does, is in neither sum: the files that it found are not work done |
| `unknown` | the top line, a class | How many of its tasks under way have no total. Those are in neither sum |
| `class`, `phase` | a class, a task | The `apiValue` of a `TaskClass` or a `TaskPhase` |
| `id`, `label` | a task | The report's. `label` is null where there is none |
| `done`, `total` | a task | Its own counts. `total` is null while it is not known |
| `state` | a task | `running`, `stalled`, `finished` or `failed` |
| `files` | the Library | The state of its files (**Object stores**, `docs/runtime.md`): `reachable`, `unreachable` or `not_checked`. The last is no outage. On This server always `reachable` |

- The top line sums the classes that the socket sees, so two accounts' sums can differ.
- The classes come in the order of `TaskClass`. A class is in the message while a task of it is listed or summed, so
  its `tasks` can be empty.
- Once nothing is listed or summed, `classes` is empty and every count is 0.
- **A `total` can be 0 while work is under way**: a line's if none of its tasks has a total above 0, a task's if it has
  nothing to count (**A scan**). A page must not divide by it.

### Who sees what

Every account that can see the Library, except a Guest, may open the feed (**Request Lifecycle**,
`docs/requests-and-access.md`). The handshake takes what the account may see (`Progress.Viewer`) from the login,
and the actor filters each message by it:

| Class | Its tasks are seen by |
|---|---|
| `upload`, `watch_folder` | A holder of Import |
| `external_folder` | Every account on the feed, as the folder tree shows every account the state of an External folder |
| `purge` | A holder of Purge |
| `preview` | Every account on the feed, as the grid shows every account which Previews are missing |
| `backup` | An Admin, as its tasks are the server's |
| `people` | Every account on the feed, as the People tab is |

- A socket is sent the tasks of its own Library and, if the account is an Admin, the server's. A change to a task of the
  server is pushed to the Admins' sockets of every Library.
- A task that the account does not see is in none of its sums.
- The viewer is fixed as the socket opens. It cannot go stale: the socket closes when the account changes
  (**Request Lifecycle**, `docs/requests-and-access.md`).

## On the page

The main page's footer shows the Background tasks to every account that opens the feed: one on a line, and all of them
in the panel that a click on the line opens. `js/stores/background-tasks.js` works out what both show, and
`includes/background_tasks.scala.html` draws it. The words are in [user-facing-messages.md](ui/user-facing-messages.md)
(**Background tasks**).

- **The line** shows one task that is under way: its name, a bar, and its percentage, or its count if it has no total. A
  stalled task says so instead. Beside it are counts of the other tasks under way and of the failed ones. With no task
  and no outcome to show, the line is hidden unless its panel is open.
- **The tasks take turns on the line**, in the feed's order, 4 seconds apiece. Stalled ones have a turn only when
  nothing else is under way. The turns wait while the pointer or the keyboard focus is on the line, while the panel is
  open, and always under reduced motion, so that nothing changes as a user reads or clicks it. When the task on the line
  ends, the next one replaces it at once, even while the turns wait.
- **The panel** lists every task that the feed lists except finished scans and checks, as the work they find is a task
  of its own. The browser alone keeps whether it is open (`popover="auto"`). Escape closes it in its turn
  (`js/global.js`) and returns the focus to the line (`js/common/footer-panels.js`).
- **A snackbar message covers the line** while it shows (**Snackbar**, `docs/ui/dialogs.md`), so an error hides the
  progress until dismissed. The line can still take the focus, and shows while the keyboard has it there.
- **The outcome** takes the task's place on the line once nothing is under way, until a new task starts:
  - Finished work shows for 5 seconds, and only on a page that saw the task under way. A task that leaves the list
    unfinished has no outcome.
  - If only scans and checks finished, the outcome names the folder scanned. That also covers the moment before the
    refresh or the Import that follows is shown.
  - Failed tasks show for as long as the feed lists them, on any page. Finished work is not mentioned beside them.
- **A lost connection** empties the line and the panel at once, as what they say may be out of date. The page does not
  report it, and the next message fills them again. A hidden tab closes its own socket but keeps its last message, to
  show the outcome on return.
- **Screen readers are told** only that all is done or that tasks failed. The name of the line's button leaves out the
  progress, which the panel's rows have as text.
- **What `files` changes on the page** is not the footer's: **Files that cannot be reached** (`docs/ui/results.md`).
