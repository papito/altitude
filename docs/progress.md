# Progress: Background tasks and their feed

How the server learns how far along its long-running work is, and tells every open page: the reports, the actor that
keeps them, and the progress feed. Read it before you report the progress of a new process, add a class or a phase, or
change the actor, its times or the feed's message. The import status feed, which swaps HTML into the Import page, is
another feed (**Import history and the status feed**, `docs/import.md`). The words used here (Background task, Import,
Library, Permission) are in [CONTEXT.md](../CONTEXT.md).

## Do

Reports:

- **A report is the whole state of its task, never a change to it**, and its `seq` rises with every change to the
  task. The actor keeps the latest and drops the rest, so a report may be lost, late or out of order.
- **Give a task an ID that no other task has**, in any Library or class. The actor knows a task by its ID alone.
- **End every task** with a report that is `Finished` or `Failed`, and report nothing about it afterwards. A task
  that only goes silent shows as stalled, and is dropped after an hour.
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

**An Import** is reported by the `ImportService.onChange` listener in `Altitude.scala`, which sends `Report.of` for
every committed change to it:

- `seq` is `Import.progress`, which also orders the import status feed: the listener may be told of changes out of
  order (**Import history and the status feed**, `docs/import.md`).
- The task has the Import's ID, its source as the class, the phase `importing` and the Import's name as the label.
- `done` counts the files settled, and `total` those expected. An upload opened without a number of files has no total
  until it is marked complete.
- An Import in progress is `Running` and a closed one `Finished`. None is `Failed`: what became of each file is in the
  Import history.
- An upload counts files, not bytes. While one large file arrives it reports nothing, and shows as stalled after 2
  minutes.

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
