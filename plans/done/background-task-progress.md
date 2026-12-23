# Progress of background tasks

## Goals

- One actor collects the progress of every long-running process and tells every open page as it happens.
- From it a page can show one bar for everything under way, one bar for each class of task, and each task of a class
  with its own progress.
- A new process, such as a backup, reports in a few lines and changes nothing in the actor or the feed.
- A report may be lost, late or out of order, and a task may die without a word. The feed stays true, and the work is
  never slowed or failed by it.

The UI is out of scope. This plan fixes what the UI is given (**The feed**).

## In plain words

Today only the Import page shows progress, and only for Imports. A purge of 10,000 assets, or the first scan of
a large External folder, shows a status word at most.

Each of these processes will now send short messages to one actor: "I am this task, I have done 320 of 1,000". The
actor keeps the latest message of each task, adds them up, and sends the result to every open page at most once a
second. It is built and wired as the actor behind the Import page is today.

```text
 an Import ────────┐                              ┌─▶ a page in Library A, an Admin's
 a scan ───────────┤   "320 of 1,000"   ┌───────┐ │
 a refresh queue ──┼───────────────────▶│ actor │─┼─▶ a page in Library A, without Import
 a purge ──────────┤                    └───────┘ │
 later: a backup ──┘                              └─▶ a page in Library B
```

| Class | A bar for it shows |
|---|---|
| Uploads | each upload, by files settled |
| Watch folders | a scan somebody asked for, then its Import |
| External folders | a scan somebody asked for, moved and changed files checked, new files imported, changed assets refreshed |
| Purges | the Library's purge, by assets |

## Where this comes from

The first version of this plan compared three architectures and left six decisions open. The actor system, used as it is
today, was then chosen, and all six are decided below. Paths are under `altitude/src/altitude/core/`. Checked in the
code:

- **The pattern exists.** `ImportStatusWsActor` is a child of `AltitudeActorSystem`, is sent plain messages by listeners
  that `Altitude.scala` registers, keeps its state and its sockets in memory, uses the actor's timers, and is supervised
  to resume. It tells after the commit, drops a state no further along than the one it has, drops a socket whose send
  fails, and closes an account's sockets when its versions change.
- **`ImportService.onChange` already carries all that a bar needs**: `total`, `pending`, `expectedTotal`, `isInProgress`
  and `source`. The upload page sends `expectedFiles`, and both kinds of scan open their Import with it.
- **Rounds of scans mostly find nothing.** A scan of 100,000 files takes about a second on a local disk and a minute on
  a share (`ScanPace`), and a round may come every 2 minutes.
- **`ExternalMoves.follow` can run for hours** before any Import is opened: it reads the files that may have moved, and
  those that changed. By its own comment, 100,000 photos that were tagged take about four hours. Nothing counts them.
- **The purge queue drops elements on purpose.** `DeletePersonFilesFlow` ends an asset that is Recoverable or whose
  covers cannot be moved. A count of what leaves the queue would never meet the count of what entered it.
- **An Edit has one render for each save**, 1.5 seconds after the last, and the Edit panel already asks for its status.
- **cask writes to a socket from an actor of its own, whose queue has no bound** (`WsChannelActor`). A send never blocks
  the actor, and a stalled page piles up at most one frame a second until its connection ends.

## Decisions

| # | Question | Decision |
|---|---|---|
| D1 | Which architecture? | One typed actor, `ProgressWsActor`, beside `ImportStatusWsActor` and in its style. No Pekko Streams: no stream for each task, no tap on a queue. |
| D2 | What is a report? | The whole state of one task, never a change to it, with a number that rises. The actor keeps the highest and drops the rest. |
| D3 | Who keeps a hot loop from flooding the mailbox? | The task's handle. It arms one timer of the actor system's scheduler and sends the latest counts when that fires, so at most 4 reports a second. |
| D4 | Which processes report? | Imports of all three sources, scans, a scan's check of moved and changed files, refreshes and purges (**The tasks**). |
| D5 | Which do not? | Edit renders: each save makes one, which the Edit panel already follows. The daily job and the SQLite optimizer, which nobody waits for; the purge that the daily job starts does show. |
| D6 | Does every scan show? | Looking for work shows only where somebody asked for it: Scan now, and the scan that follows what an Admin does to an External folder. Work that was found always shows, whatever started the scan. |
| D7 | What is one task of a queue? | A purge: one for each Library. A refresh: one for each External folder. It lasts from the first asset queued to the last one settled. |
| D8 | What does a task count? | Items: files or assets. One with no total yet (a walk) is counted apart and is in no sum. |
| D9 | When does a finished task leave the sums? | Only once nothing else in its Library is under way. So a bar fills, and does not jump back as tasks finish. |
| D10 | What of a task that goes silent? | It shows as stalled after 2 minutes and is dropped, with a WARN, after an hour. A later report brings it back. The actor asks nobody and reads no database. |
| D11 | What of a failed task? | It is told as `failed` and leaves as a finished one does. The feed gives no reason: the log and the task's own record do, and a reason could name a path. |
| D12 | Who gets a feed? | Every account but Guests, as the import status feed refuses them too. |
| D13 | Who sees which class? | Each class names the Permission it takes, or none. Uploads and Watch folders: Import. Purges: Purge. External folders: none, as the folder tree shows their status to all. |
| D14 | Whose tasks does a page show? | Its own Library's and, for an Admin, the server's. Not another Library's, as everything else in the app belongs to one Library. |
| D15 | One socket or two on the Import page? | Two. The import status feed takes Import and sends HTML to swap. This one is for every page and sends numbers. They share the code, not the connection. |
| D16 | The names | **Background task** in the glossary, with a class. In the code: `TaskClass`, `TaskPhase`, `TaskScope`, `Report`, `TaskHandle`. Not Job or Run, which the glossary rules out for an Import. |
| D17 | A record of finished tasks? Cancelling one? | Neither. A process that needs a record builds its own, as Imports have. The socket is two-way, so a cancel needs no new channel. |
| D18 | The server's own tasks | The scope exists from the start, though its first user will be a backup: it is one case and one rule, and the third goal asks for it. |

## The tasks

| Class | Phase | Begins | Counts | Ends |
|---|---|---|---|---|
| `upload` (Import) | `importing` | The Import opens | Files settled, of those expected | The Import closes |
| `watch_folder` (Import) | `scanning` | A scan that was asked for | Files found, with no total | What was found is remembered |
| | `importing` | The Import opens | As above | The Import closes |
| `external_folder` (none) | `scanning` | A scan that was asked for | Files found, with no total | What was found is remembered |
| | `checking` | A scan finds files that changed or may have moved | Files read, of those to read | The moves are written |
| | `importing` | The Import opens | As above | The Import closes |
| | `refreshing` | A scan hands over the files that were rewritten | Assets settled, of those handed over | The last one settles |
| `purge` (Purge) | `purging` | Assets are handed to the purge queue | Assets settled, of those handed over | The last one settles |

The label is the Import's name (none for an upload of loose files), the Watch folder's name or the External folder's
name. A purge has none. A label is never a path on the server.

## The design

### The report

`models/Progress.scala`:

```scala
enum TaskClass(val dbValue: String, val needs: Option[Permission])
enum TaskPhase(val dbValue: String)
enum TaskState:
  case Running, Finished, Failed
enum TaskScope:
  case Library(repositoryId: String)
  case Server

final case class Report(
    id: String,             // the Import's, or one that the handle made
    taskClass: TaskClass,
    phase: TaskPhase,
    scope: TaskScope,
    label: Option[String],
    done: Long,
    total: Option[Long],    // none while it is not known
    state: TaskState,
    seq: Long)              // the highest of a task is its latest

object Report:
  def of(repositoryId: String, anImport: Import): Report
```

`Report.of` reads the committed Import: `done` is `total - pending`, `total` is `expectedTotal`, and none for an upload
that did not say how many files are coming. `seq` is the sum by which `ImportStatusWsActor` orders an Import's states
today. It moves to `Import.progress`, which both then use.

### How a process reports

| Way | For | How |
|---|---|---|
| The listener | Imports | `Altitude.scala` sends `Report.of` from the `ImportService.onChange` listener that is there. No process changes, and nothing more is read. |
| A handle | Scans, their checks, later a backup | `ProgressService.track` runs the work and ends the task however the work ends. |
| A tally | Purges, refreshes | `QueueTally` holds one handle for each Library or External folder, and ends it when nothing is left of it. |

```scala
class ProgressService(app: Altitude):
  def track[A](of: TaskOf)(work: TaskHandle => A)(using NotGiven[A <:< Future[?]]): A
  def trackAsync[A](of: TaskOf)(work: TaskHandle => Future[A])(using ExecutionContext): Future[A]
  def start(of: TaskOf): TaskHandle     // for one that ends itself, as a tally does
  def onReport(listener: Report => Unit): Unit

final class TaskHandle:
  def advance(items: Long = 1): Unit    // from any thread
  def expect(items: Long): Unit         // adds to the total
  def end(state: TaskState = TaskState.Finished): Unit
```

- `TaskOf` is the class, phase, scope and label. `track` does not compile for work that returns a `Future`, which would
  end the task as the work begins.
- `advance` and `expect` add to the counts. If no timer is armed they arm one of 250 ms, which sends the counts as they
  are then. So the last change is always sent, and a loop over 100,000 files sends 4 reports a second.
- The counts are read, numbered and sent under the handle's lock, so the reports of a task arrive in order. Nothing is
  sent after `end`, and nothing that a handle does throws into the work.
- `TaskHandle.none` counts nothing, for a scan that nobody asked for.
- `onReport` follows `ImportService.onChange`: `Altitude.scala` registers the one listener that sends to the actor, and
  a test registers its own.

### The actor

`actors/ProgressWsActor.scala`, spawned by `AltitudeActorSystem` and supervised to resume. It reads no database, no
Setting and no request context. Each rule of time is a timer of the actor, so that a test moves the clock.

- **A report** is dropped if its `seq` is no higher than the one known, or if its task has ended.
- **A task is shown once it is 1 second old.** One that ends sooner is never shown and is in no sum.
- **A push** goes out 1 second after the first change since the last push, to the sockets of each Library that changed.
  It is everything the socket may see, so nothing can be missed, and a reconnect is just a connect.
- **A new socket** is sent its frame at once, also where nothing is under way.
- **An ended task** is listed for 1 minute, and remembered for as long, so that a late report does not bring it back.
- **The sums** keep the counts of ended tasks until the scope has had nothing under way for that minute. A task that
  starts while nothing is under way starts them anew.
- **A silent task** is told as `stalled` after 2 minutes without a report, and dropped after an hour.

`Progress.frame` makes the feed from the tasks of a scope and what a viewer may see. It is a pure function:

- A class's `done` and `total` are the sums of its tasks that have a total, and the top line sums the classes.
- An ended task counts what it did as its total too, so a failed one does not hold the bar short of its end.
- `unknown` is how many tasks under way have no total.

### The feed

The WebSocket `/progress/r/:repoId/feed` (`Urls.Progress.feed`, `ProgressController`). A page shows each message as it
is and keeps nothing.

```json
{
  "running": 3, "done": 1570, "total": 4300, "unknown": 1,
  "classes": [
    { "class": "watch_folder", "running": 2, "done": 370, "total": 1000, "unknown": 0,
      "tasks": [
        { "id": "…", "label": "Camera uploads", "phase": "importing", "done": 120, "total": 300, "state": "running" }
      ] }
  ]
}
```

- `state` is `running`, `stalled`, `finished` or `failed`. A stalled task counts as running.
- `total` and `label` are null where there is none.
- `running` is 0 once all is done. A minute later the classes are empty.
- The message names no `target`, so `hx-ws` swaps nothing, and a listener reads it, as with the Watch folders' message.
- The words for a class, a phase and a state belong to the UI. The label is a user's text: the UI escapes it.

### Access

- The handshake makes the checks of `ImportController.pipelineStatus` in their order: the Origin (403), the login (401),
  the Library (404), a Guest (403). It then reads what the account may see, the classes by their Permission and whether
  it is an Admin, and hands that to the actor with the socket.
- The actor filters by that alone. It cannot go stale: a change of the account's grants or type raises its versions, and
  `CloseAllFor` closes the socket.

## Changes

Each group is a change of its own, test first, and leaves the app working.

### A. Share the sockets and the handshake (S)

No behavior changes: today's tests stay as they are and stay green.

1. `actors/FeedSockets.scala`: the open sockets by Library and account, each with a value of the feed's own; adding,
   removing, `sendOrDrop` and closing an account's. `ImportStatusWsActor` uses it, with no value.
2. The handshake of `pipelineStatus` moves to a helper of `BaseController`, which takes the feed's name for the log, the
   check of the account, and what to do as the socket opens and closes. `pipelineStatus` calls it.

### B. The actor, fed by Imports (L)

The UI can be built from here on.

3. `Import.progress`, moved from `ImportStatusWsActor`.
4. `models/Progress.scala`: the types, `Report.of` and `Progress.frame`.
5. `ProgressWsActor`, with its case in `AltitudeActorSystem`.
6. `ProgressController`, `Urls.Progress.feed`, the route in `App.allRoutes`.
7. `Altitude.scala`: the listeners of Imports and of account versions send to this actor too.
8. Docs:
   - a new guide, `docs/progress.md` (its **Do**, how a new process reports, the actor's rules, the feed), with its row
     in the root `AGENTS.md`;
   - **Thread handoffs** in `docs/concurrency.md`, and the paragraph on WebSocket endpoints in
     `docs/requests-and-access.md`;
   - **Background task** in `CONTEXT.md`;
   - the WebSocket items of `docs/READINESS.md`, and there, that an upload which its page never closes shows as stalled
     for an hour.

### C. Handles: scans and their checks (M)

9. `service/ProgressService.scala` with `TaskHandle`, and its listener in `Altitude.scala`.
10. `DirectoryWalk.walk` takes `onFile`, called for each file found.
11. Watch folders: `scanNow` tells `scan` that it was asked for, and `prepare` is then tracked.
12. External folders: `scanNow` and a Restore tell `scanAndLookAgain` the same. A scan that waits for another to end
    keeps it. The looks that follow a scan, and a scan that a change in the directory starts, were not asked for.
    `ExternalRuns.begin` is tracked where the scan was.
13. `ExternalMoves.follow` is tracked with `trackAsync` unless the scan is quiet, and expects the files that it is about
    to read.

### D. Tallies: purges and refreshes (M)

14. `pipeline/QueueTally.scala`: `taken(key, label, n)`, `settled(key, n)`, `lost(key, n)` (which lowers the total) and
    `failAll()`.
15. `QueuedPipeline.offerAll` answers how many it left unqueued, and `whenFailed` runs once the stream has failed. Edit
    renders ignore both.
16. Purges: `enqueue` takes, the last stage settles, and so does `DeletePersonFilesFlow` for an asset that it drops.
    What is left unqueued is lost, and a failed stream fails the task.
17. Refreshes: `ExternalRefreshes.offerAll` takes them all at once, and settles each that it passes over.
    `SettleRefreshFlow` settles the rest, dropped ones too.

### Later: a backup

`app.service.progress.track(TaskOf(TaskClass.Backup, TaskPhase.Copying, TaskScope.Server, label = None))(handle => …)`,
plus one case in each of two enums, and the UI's words.

## Tests

- **Unit, `ProgressTests`:** `Report.of` for each source, with and without `expectedFiles`; `Progress.frame` as a table:
  sums, tasks with no total, ended and failed tasks, what each viewer sees, the server's scope for an Admin alone.
- **Unit, `ProgressWsActorTests`**, on a clock that the test moves, as `ImportStatusWsActorTests` is: a late report, a
  task younger than a second, one push for many changes, a full frame for a new socket, a finished task that stays in
  the sums, sums that start anew, a silent task, another Library's sockets, `CloseAllFor`, a broken socket.
- **Unit, `ProgressServiceTests`**, on the same clock: many advances make one report, the last change is sent, the work
  that throws or whose future fails ends as failed, nothing is sent after the end, a listener that throws does not reach
  the work.
- **Integration, both engines**, through `onReport`: a scan that was asked for reports and one of a round does not;
  files that changed or moved are counted; a refresh settles with a dropped file in it; a purge ends with a Recoverable
  asset among what it was handed; `offerAll` on a closed queue ends its task.
- **Controller:** the four refusals of the handshake; an account without Import sees no upload, one without Purge no
  purge; the socket closes as the account changes; a row in `RouteTableTests`, whose `Access` gets a `MemberInRoute`.
- **Not tested:** the times themselves, and the words, which are the UI's.

## Risks

- **A report that is a change, not a state,** would spoil the counts. Only the handle and `Report.of` make reports, so a
  new process cannot send one.
- **An element is lost without a trace**, by a queue's last-resort supervision or a development restart. Its tally never
  reaches the end, so the task stalls and is dropped after an hour, and that Library's next purge stays short by as many
  until a restart. No stage relies on that supervision.
- **One large file.** An upload of a 50 GB Video reports nothing until it arrives, so it shows as stalled, and is gone
  after an hour until the file settles. Counting bytes would answer it, and is not worth a second unit in the sums yet.
- **Items are no measure of work.** A Video and a small image count the same, and files and assets share one bar.
- **A frame grows with the tasks of its Library.** Tens are fine, and ended ones leave after a minute. Only hundreds at
  once would call for sending a class's tasks on request.
- **Removals after a scan are not shown.** They are few transactions with nothing to count between them.
- **A second server process** would see half of the tasks, as with the queues and the sockets (High availability,
  `docs/READINESS.md`).
- **Other plans.** `import-drop-causes` changes other lines of `WatchFolderService`, `ExternalScan` and
  `ExternalRefreshes`. Whichever comes second rebases groups C and D.

## Rejected

- **Streams from end to end** (`MergeHub`, `BroadcastHub`). Good at flow, but a page that comes late needs the state
  from inside the stream, one failure stops every Library's feed, and closing an account's sockets needs an actor again.
- **A stream for each task**, in front of the actor. The first version's way to thin reports. One timer does it.
- **A tap on `QueuedPipeline`.** It does not know the Library or the External folder of what leaves, and never sees what
  a stage drops.
- **A registry that pages poll.** The smaller build, but each open tab asks for ever, and it leaves the actor system.
- **One actor for both feeds.** The import status feed sends HTML for one Import, at another pace and to other accounts.
- **Asking a task's owner whether it still runs.** It brings the database into the actor, to learn what an hour of
  silence tells well enough.
- **One bar for every Library the account can open.** One Library's folder names would show on another's pages.
- **Showing each round's walk.** On a share that is a bar for a minute, again and again, about nothing found.

## Out of scope

- The UI: the bar, the classes, the list of tasks, their words.
- Cancelling or pausing a task, and a record of finished tasks.
- The import status feed's messages and pace, which stay.
- Closing an upload that its page left open (`docs/READINESS.md`).
- Model downloads at the start: no page is served yet.
