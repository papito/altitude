# Progress: Background tasks and their feed

How the server learns how far along its long-running work is, and tells every open page: the reports, the actor that
keeps them, and the progress feed. Read it before you report the progress of a new process, add a class or a phase, or
change the actor, its times or the feed's message. The import status feed, which swaps HTML into the Import page, is
another feed (**Import history and the status feed**, `docs/import.md`). The words used here (Background task, Import,
Library, Permission) are in [CONTEXT.md](../CONTEXT.md).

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
- **A message is everything its socket may see**, never a change to the one before. So a page keeps nothing, a missed
  message loses nothing, and a reconnect is just a connect.
- **The feed carries no words.** The words for a class, a phase and a state are the UI's. A label is a user's text,
  which the UI escapes.

## How a process reports

The actor takes a report as `ProgressWsActor.Reported`, sent to `Altitude.actorSystem` from any thread. A `Report`
(`models/Progress.scala`) names its task, class, phase and scope, and carries the label, the counts, the state and
`seq`.

- **`seq` orders the reports of one task**, so a report that does not raise it is dropped (**The progress actor**).
- **The scope** is a Library or the server (`TaskScope`). It decides whose pages are told (**Who sees what**).
- **A new class or phase** is a case of `TaskClass` or `TaskPhase`. Its `apiValue` is its name in the feed, and a
  class's `needs` is the Permission needed to see its tasks, if any. The actor and `Progress.frame` stay as they are.

An Import is reported by a listener, and every other process through a handle. So far only a scan uses one (**A scan**).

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
| `start(of)` | A task that its owner ends with `end`, such as one that lasts while a queue has work |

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
folder's `checking` task, below, and then the Import that the scan opens (**An Import**).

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
- **A silent task** shows as `stalled` once it has not reported for `STALLED_AFTER` (2 minutes), and still counts as
  under way. After `DROPPED_AFTER` (1 hour) it is dropped with a WARN, and leaves the list and the sums at once.
- **An ended task** stays in the list for `LISTED_FOR` (1 minute).
- **The sums** keep an ended task's counts until its scope has had nothing under way for `LISTED_FOR`, so a bar fills
  as tasks end and does not jump back. If nothing else of its scope is under way when a task is first shown, the sums
  start anew then, not at its first report.
- **An ended task is remembered** while it is listed or summed, and a report of it is dropped meanwhile. Once it is
  forgotten, a report of it makes a new task. The same goes for a dropped task.
- Tasks are listed in the order of their first reports.

A restart forgets every task. A second server process would know only the tasks reported to it (High availability,
[READINESS.md](READINESS.md)).

## The progress feed

The WebSocket `/progress/r/:repoId/feed` (`Urls.Progress.feed`, `ProgressController.feed`). Every message is the whole
state for its socket, made by `Progress.frame`, with the field names of `Api.Field.Progress`. No page opens the feed
yet.

```json
{
  "running": 2, "done": 370, "total": 550, "unknown": 1,
  "classes": [
    { "class": "upload", "running": 2, "done": 370, "total": 550, "unknown": 1,
      "tasks": [
        { "id": "…", "label": "Holiday", "phase": "importing", "done": 120, "total": 300, "state": "running" },
        { "id": "…", "label": null, "phase": "importing", "done": 14, "total": null, "state": "stalled" },
        { "id": "…", "label": "Wedding", "phase": "importing", "done": 250, "total": 250, "state": "finished" }
      ] }
  ]
}
```

| Field | Of | What it holds |
|---|---|---|
| `running` | the top line, a class | How many of its tasks are under way, stalled ones too |
| `done`, `total` | the top line, a class | The sums of its tasks that are under way and have a total, and of its ended ones while the sums keep them (**The progress actor**). An ended task's `done` is also counted as its total, so a failed one does not keep the bar from filling |
| `unknown` | the top line, a class | How many of its tasks under way have no total. Those are in neither sum |
| `class`, `phase` | a class, a task | The `apiValue` of a `TaskClass` or a `TaskPhase` |
| `id`, `label` | a task | The report's. `label` is null where there is none |
| `done`, `total` | a task | Its own counts. `total` is null while it is not known |
| `state` | a task | `running`, `stalled`, `finished` or `failed` |

- The top line sums the classes that the socket sees, so two accounts' sums can differ.
- The classes come in the order of `TaskClass`. A class is in the message while a task of it is listed or summed, so
  its `tasks` can be empty.
- Once nothing is listed or summed, `classes` is empty and every count is 0.
- **A `total` can be 0 while work is under way**: a line's if none of its tasks has a total above 0, a task's if it has
  nothing to count (**A scan**). A page must not divide by it.

### Who sees what

Every account that can see the Library, except a Guest, may open the feed (**Request Lifecycle**,
`docs/requests-and-access.md`). The handshake takes what the account may see (`Progress.Viewer`) from the login token,
and the actor filters each message by it:

| Class | Its tasks are seen by |
|---|---|
| `upload`, `watch_folder` | A holder of Import |
| `external_folder` | Every account on the feed, as the folder tree shows every account the state of an External folder |
| `purge` | A holder of Purge |

- A socket is sent the tasks of its own Library and, if the account is an Admin, the server's. A change to a task of the
  server is pushed to the Admins' sockets of every Library.
- A task that the account does not see is in none of its sums.
- The viewer is fixed as the socket opens. It cannot go stale: the socket closes when the account's versions change
  (**Request Lifecycle**, `docs/requests-and-access.md`).
