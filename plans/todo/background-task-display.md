# Background tasks in the footer

## Goals

- While the server works on something long, the footer of Browse, Triage and the Trash says what, and how far along it is.
- A click lists every task under way, as IntelliJ IDEA does with its background processes.
- With nothing running, the footer is as it is today.
- The page only draws what the progress feed sends. It counts nothing and asks for nothing.

## In plain words

```text
 ┌ Background tasks ───────────── × ┐
 │ 📁 Importing Holiday  124 of 300 │
 │    ━━━━━━━━━━━────────────────── │
 │ 👁 Scanning NAS photos 996 found │
 │    ────━━━━───────────────────── │
 │ ✓  Purging assets     1,000 done │
 └──────────────────────────────────┘
 Importing Holiday ━━━──── 41%  +1 more      Move to…  Move to Trash  3 selected  ×
 └────────── the line ─────────────────┘     └──────────── the Batch ops ─────────┘
```

The design was chosen in `plans/todo/background-task-display-playground.html`. Its simulated feed and its script are a
mockup: take the look and the words from it, not the code.

## Before starting

- **Group B of `background-task-progress.md` must be committed**: the feed, `Urls.Progress.feed` and `docs/progress.md`.
- Its groups C and D are not needed to build this. Until they land, only Imports show. Scans, checks, refreshes and
  purges appear as those groups report them, with no change here.
- The `triage-button-refactor` branch changes other rules of `css/includes/batch_ops.css`, the template beside it and
  `IndexControllerTests`. Whichever comes second rebases.

## Where this comes from

Paths below are under `altitude/static/` and `altitude/views/`. Checked in the code, and on the real Trash page in
Chrome:

- **Browse, Triage and the Trash are one page**, `index.scala.html`. Its footer holds the second copy of the Batch ops,
  and nothing else.
- **CSS alone can move the Batch ops.** The footer's copy is placed by the toolbar copy's left edge. With the line as a
  second anchor, `left: max(…)` moved it from 220 px to 414 px beside a line of 24rem, and back once the line was gone. At
  a window of 700 px the two still did not overlap.
- **The browser can own the panel.** With `popover` and `popovertarget`, a click opened it above the line, Escape closed
  it and gave the focus back, and a success message left it open.
- **Success and warning messages lie over the footer's lower left corner** (`#snackbarNotices`).
- **`hx-ws` closes its socket while the tab is hidden** and connects again as it shows. Each message is the whole state,
  so nothing has to be caught up. It swaps nothing for a message with no `content`, but would swap in one that is no JSON.
- **After a refused handshake `hx-ws` tries again for ever**, at most once a minute after the first few tries. The page
  cannot tell a refusal from a server that is down.
- **A scan and the Import that follows it are two tasks.** The feed shows a task about 1 to 2 seconds after its first
  report, so for a moment neither is under way.

## Decisions

| # | Question | Decision |
|---|---|---|
| D1 | Which pages? | The main page alone, for every account but a Guest. The Import page keeps its own feed, so no page has two sockets and `js/import-status.js` stays as it is. |
| D2 | What is on the line? | One task: its name, a bar, its percentage, then "+2 more". A task with no total has a moving bar and what it has so far. |
| D3 | Which task? | Each in turn, 4 seconds apiece, in the feed's order. Stalled ones take a turn only when nothing else moves. |
| D4 | When do the turns wait? | While the pointer or the focus is on the line, while the panel is open, and always under reduced motion. Otherwise what a user is about to click or read changes under them. |
| D5 | What is in the panel? | Every task the feed lists, in one list, each with its bar below its name and count. Finished ones stay for the feed's minute, with a check mark and no bar. |
| D6 | And a finished scan? | It is not in the panel: the Import that follows is a task of its own. |
| D7 | What does the line say at the end? | "All done" for 5 seconds. "1 task failed" for as long as the feed lists it. If only a scan ended, "Scanned NAS photos" for those 5 seconds, which also covers the gap before its Import shows. |
| D8 | When does it say "All done"? | Only if this page saw a task under way in its message before. A page that opens on finished tasks says nothing. |
| D9 | A failure while others run? | An error icon and the number at the line's end. The row in the panel says "Failed at 290 of 300". No reason: the feed gives none. |
| D10 | Who gives way in the footer? | The Batch ops. Where the line is in their way (the Trash, or an explorer not docked left) they move right, and no longer stand under the toolbar's. |
| D11 | Where do the messages go? | Just above the footer, on every page, so that a message has one place in the whole app. |
| D12 | What if the connection is lost? | The line goes at once, since what it says may be out of date, and comes back with the next message. The page goes on trying and says nothing: unlike the Import page, nobody is waiting on it. |
| D13 | Who keeps the panel open or closed? | The browser. No flag repeats it, and the line stays while the panel is open. |
| D14 | Stripes on the bars? | None: plain accent. A stalled bar has the warning color and a failed one the error color. |
| D15 | Is it read out? | "All done" and "1 task failed" alone, by `announcePolitely`. The bars are `aria-hidden`, as the Import history's are, since the text says the same. |

## The words

| Where | Text |
|---|---|
| A task, by its phase | Importing {name} · Scanning {name} · Checking {name} · Refreshing {name} · Purging assets |
| An upload with no name | Importing files |
| Its count on the line | {n}% · {n} found (a scan) · {n} done (any other with no total) · Stalled |
| Its count in the panel | {n} of {total} · {n} found · {n} done · Stalled at {n} of {total} · Failed at {n} of {total} |
| The others on the line | +{n} more |
| The end | All done · Scanned {name} · 1 task failed · {n} tasks failed |
| The panel | Background tasks (its title) · No background tasks |

Without a total, "Stalled at" and "Failed at" are followed by "{n} found" or "{n} done". Counts are written by
`toLocaleString()`, as the uploads' are. A percentage is rounded down, so that 100% is never early.

| A task | Its icon |
|---|---|
| An upload, a Watch folder's or an External folder's task | The Import history's: `fa-folder` or, with no name, `fa-file` · `fa-binoculars` · `fa-eye` |
| A purge | `fa-fire`, as on Purge |
| Finished, failed | `fa-check-circle`, `fa-exclamation-circle` |

## The design

### The store

`js/stores/background-tasks.js`, registered in `app-stores.js` as `Const.state.backgroundTasks`. It keeps the feed's
latest message and whose turn it is, and is free of the DOM, so that `make test-js` runs it under Node.

```js
receive(message)   // the feed's latest: replaces the one before
forget()           // the connection is lost: nothing is known
turn()             // the next task on the line

get tasks()        // the panel's rows: every listed task with its class, but for finished scans
get shown()        // the task on the line, as a list of one or none
get others()       // how many more are under way
get failed()       // how many of those listed failed
get outcome()      // "All done" and the like, once nothing is under way, or ""
```

- `turn()` goes on from the ID of the task shown, not from its place, as tasks come and go between two turns. If the task
  shown ends, the next one takes its place at once.
- `receive` compares the message with the one before: the tasks that were under way and no longer are decide the outcome
  (D7, D8). It starts the 5 seconds, which a new task cuts short.
- The words, icons and percentages are functions of this module, one call for each binding. A new `TaskClass` or
  `TaskPhase` needs its words here, which `docs/progress.md` says where it tells how to add one.

### The feed

- `index.scala.html` loads `hx-ws.js` and, for a member, has an empty element with `hx-ws:connect="@Urls.Progress.feed()"`
  and `data-app-progress-feed`. It is outside the footer, whose element is the source of the Batch ops' requests.
- `js/listeners/background-tasks.js` listens on the body and passes over any event that is not of that element, so that a
  second feed on the page would do no harm.
- A message is read before `hx-ws` handles it (`waitUntil`) and given to `receive`. One that is no JSON is cancelled.
- A close calls `forget()`, unless the tab is hidden: the socket closes then by design, and the message kept lets the page
  say "All done" on return.
- A change of the account's own password already reconnects every socket (`js/listeners/account.js`).

### The line and the panel

`includes/background_tasks.scala.html`, first in the footer, with `css/includes/background_tasks.css`.

- The line is a button of 24rem, or the window's width less its padding, with `popovertarget`. A long name ends in an
  ellipsis and has a `title`.
- The panel is `popover="auto"`, 27rem wide, anchored above the line, on the floating surface that every panel wears
  (**Borders and shadows**, `docs/ui/themes.md`). It is as tall as its rows, up to 60% of the window, then it scrolls. Its
  title bar has the × of the popover dialog.
- The line shows while a task is under way, while there is an outcome, or while the panel is open. The last is a
  `:has(:popover-open)` in the CSS (D13).
- **A bar never slides from one task's share to another's.** The line's task is an `x-for` of one, keyed by its ID, so
  that each task has a bar of its own. The panel's rows are keyed the same way.
- A bar's width moves over a second, the feed's pace. That and the moving bar are in a
  `@media (prefers-reduced-motion: no-preference)` block. Without them a bar with no total stands still.
- Nothing in it has a `name`: htmx would send it with every Batch op.

### Sharing the footer

```css
footer .batch-ops {
    left: max(anchor(--batch-ops left, var(--space-8)), anchor(--background-tasks right, 0px) + var(--space-8));
}

/* Beside a line alone: with none, the width is today's */
footer:has(> .background-tasks:not([hidden])) .batch-ops {
    max-width: calc(100vw - 3 * var(--space-8) - anchor-size(--background-tasks width, 0px));
}
```

Tried on the real page: with the line gone, both the place and the width are today's again. The `:has()` follows however
the line is hidden in the end. To be a valid anchor, the line has to be in the footer's flow and before the Batch ops.

## Tasks

### A. The store and the feed (S)

Nothing is seen yet.

1. The store, its name in `Const.state`, and its registration.
   - Done when `scripts/test-js/background-tasks.test.mjs` passes with the cases of **Tests**.
2. The feed's element and script in `index.scala.html`, and the listener, registered in `js/listeners/index.js`.
   - Done when an upload in another tab fills `Alpine.store("backgroundTasks").message` in Browse, a hidden tab catches
     up as it shows, and a Guest's page opens no socket.
   - Docs: **HTMX 4 conventions** and **Alpine.js Stores** in `docs/ui/wiring.md`, which say that the Import page alone uses
     a WebSocket; **The progress feed** in `docs/progress.md`, which says that no page opens it.

### B. The line and the panel (M)

3. The template, its styles, and their `@import` in `app.css`.
   - Done when each state of **Checking it** looks as the playground shows it, in both themes.
4. The turns, in the listener: every 4 seconds, unless one of the reasons of D4 holds.
5. Escape, in the order that `js/global.js` keeps: after the open context menu, with the focus back on the line. Its header
   lists the order.
   - Done when, with the map's crowded-pin panel open too, one press closes the background tasks alone.
   - Docs for the group: a section **On the page** in `docs/progress.md` (what the line shows, the turns, the end), and
     under **How a process reports** that a new class or phase needs its words and icon in the store; the words in part 5 of
     `docs/ui/user-facing-messages.md`.

### C. Sharing the footer (S)

6. The Batch ops move over.
   - Done when, in the Trash and with the explorer docked on each side, nothing overlaps at 1440, 1100 and 900 px, and
     with no line the Batch ops stand where they do today, to the pixel.
   - The comment of the `footer .batch-ops` rule tells of the second anchor. **Batch ops** in `docs/ui/batch-ops.md` and
     the line on their copy in `docs/ui/results.md` say when the two copies are not aligned.
7. The success and warning messages, `--space-3` above the footer.
   - Done when a message covers neither the line nor the Batch ops, on the main page and on a nav page, and still keeps to
     the left of the general modal's box.
   - The rule's comment in `core.css`, which says "over the footer", follows.

## Tests

- **`scripts/test-js/background-tasks.test.mjs`**, on messages of the feed's shape and a mocked clock:
  - The turns: in order, past a stalled task, from a task that ended, and with a single task.
  - A task with no total, and a percentage that is not 100 before the end.
  - A finished scan is in no row; a finished Import is.
  - The end: after a task that finished, after one that failed, after a scan alone, on a page that saw nothing run, and cut
    short by a new task.
  - `forget()` leaves nothing, and no outcome after it.
- **`IndexControllerTests`**: a member's page has the feed's element in every view, once, and a Guest's has none. The
  footer still has no named field, which a test there checks already.
- **Not tested**: the words, the look and the 4 and 5 seconds themselves.

No Scala test covers the rest. Run `make test-js` and the controller tests.

## Checking it

In the browser, on an isolated server beside the dev server, in both themes:

- For real: upload the folder that `make sample-images` prints in one tab, and watch Browse in another.
- For what is hard to bring about, give the store a message by hand:
  `Alpine.store("backgroundTasks").receive({…})`. The states: one task, three, twelve, a scan, a stalled task alone, a
  failure beside others, a failure at the end, all done.
- With the keyboard alone: Tab to the line, Enter, Tab to the ×, Escape.
- With reduced motion on, nothing moves, the turns included.
- In Firefox and Safari: the panel opens above the line, and the Batch ops do not overlap it.

## Risks

- **The Batch ops move under the pointer** as a line comes or goes, in the Trash or with the explorer docked elsewhere. A
  click can land on the button beside the one meant. Purge and Restore ask first, but Move to Trash of picked assets runs
  at once, and is undone by a Restore from the Trash.
- **A message covers the panel's last rows** for the 3 to 10 seconds it stays, since both open from the same corner.
- **An upload ends when its page is left.** Whoever starts one and goes to Browse sees only the files that had already
  arrived, not the whole folder.
- **A stalled upload stays for an hour** if its page closed without a word, as `docs/READINESS.md` says.
- **An account that lost its Library** goes on trying from a page left open, and each refusal is a WARN in the server's
  log, once a minute while the tab shows. Its next click leaves the page.

## Rejected

- **All tasks added up in one bar.** A backup of 100,000 files would hide an upload of 50.
- **The line shrinks to a ring beside the Batch ops.** It keeps them aligned, but hides the name of the task where the
  room is short. In the playground under "Line shrinks".
- **The lower right corner.** The Batch ops and the messages are seldom there, but the left was chosen.
- **The newest task first, as IntelliJ has it.** The feed groups its tasks by class and does not say when one began.
- **A menu of the `contextMenu` component** for the panel. It closes on scroll and takes the arrow keys, for actions that
  the panel does not have.

## Out of scope

- The feed, its messages and its pace (`background-task-progress.md`), and telling an account's own uploads from others'.
- Cancelling a task, and links from a task to its page.
- Refreshing the grid or the counts when a task ends.
- Uploads that go on after their page is left.
- A backup, which adds its words and icon when it is built.
