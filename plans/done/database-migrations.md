# Database and data migrations

## In plain words

A new version of Altitude sometimes needs its data arranged differently. Today it can't do that while showing you
anything: the page simply doesn't load. With this plan, Altitude opens a small waiting room first. It lists what has to
be done, waits for an Admin to press Start, saves a copy of the database, and works through the list while everyone can
watch. When the list is done, the normal app opens at the same address.

```
 new version starts
        |
 is the database behind? -- no --> open Altitude as usual
        | yes
 show the list and wait for an Admin
        | Start
 save a copy of the database (SQLite; on PostgreSQL the Admin confirms having a backup)
        |
 do the next step, saving as it goes <--+
        |                               |
        +-- more steps or versions -----+
        |
 open Altitude
```

It works like a long book with a bookmark: if the power goes out, it carries on from the bookmark and not from page one.

| If this happens | Then |
|---|---|
| The database is several versions behind | Each version's changes are made in turn, oldest first |
| The server restarts partway through | It carries on by itself, with no second click |
| A step fails | It stops, keeps what is done, and an Admin can try again |
| An older Altitude opens a newer or half-changed database | It refuses to start, so it can't do any damage |

## Goals

As requested:

- Add a proper database and data migration feature to the system.
- Communicate clearly to the user what is happening and how long it will take.
- Use the actor-based background job reporting (`1d0059de`) for real-time updates.
- Show the migration screen when an updated version starts on a database that is one or more versions behind.
- Apply every version's changes in order until the database has caught up.

## Decisions

| # | Question | Decision |
|---|---|---|
| 1 | When the schema freezes | At the first release. This plan builds and proves the feature with test-only versions. Until then the rule stands: edit `all.sql`, add no migration, keep `schemaVersion` at 2. |
| 2 | What must finish before the app opens | Everything a version needs, however long it takes. No backfills run after the start. |
| 3 | Interruption | A version is an ordered list of steps. A script is one transaction. A data step commits in batches, each with its position, and resumes from the last one. The version is stamped after its last step. |
| 4 | Who begins it | It waits for a click. The click approves the whole Migration, so a restart partway through resumes by itself. |
| 5 | Who may click | An Admin, with their username or email and password. Anyone may see the page and its progress, which name no Library, account, path or error. |
| 6 | Snapshot | Automatic on SQLite, before the first step. On PostgreSQL, the page shows the `pg_dump` command and requires a tick box. |
| 7 | Time estimate | Measured only, for the current step. Nothing is estimated before the start. |
| 8 | Serving the screen | Two phases in one process, on the same port: a small migration server, then the app. |
| 9 | Live updates | Steps report through `TaskHandle`. A new `MigrationWsActor` holds the whole plan and feeds the page. `ProgressWsActor` does not change. |
| 10 | Failure | The server stays up, and the page says which step failed. An Admin can try again. |
| 11 | Fresh databases | `all.sql` always describes the newest schema. After the freeze, a test compares it with an upgraded database. |
| 12 | The screen | The status and the form beside a timeline of every step, under a heading for each database version. |
| 13 | What a step tells users | Its `StepMessage`: a title and, if it needs one, a detail. The registry holds it, and the feed carries it to the page. |

## Design

### Steps and versions

- One registry lists the versions, each with its ordered steps. A step has a key that never changes and a message for
  users (**What the page is told**).
- **A script step** is one SQL file per engine, `migrations/<engine>/<version>/<key>.sql`.
- **A data step** answers how many items it has, and does one batch after a given position. It gets a connection, the
  stored files and the models. It uses its own SQL and never a service or a DAO: those are written for the newest
  schema, and the step may run several versions before it.
- Every script is found and read before the first step runs, as `migrate()` does today.

### What the database records

Both additions go into `all.sql` now, so that the first release already has them:

- **`system.upgrading_to`**: the version being migrated to, or NULL. It is set when an Admin starts the Migration, after
  the snapshot, and cleared with the last version's stamp. While it is set, a start resumes without a click.
- **`migration_step`**: a row for each step begun, with its version, key, position, items done and in total, and its
  start and end times.

A batch saves its position only if the stored one is still the one it read. A second server on the same PostgreSQL
database therefore stops instead of doing the work twice.

### What a start does

| Database | Start |
|---|---|
| Empty | Creates the schema from `all.sql`, as today |
| At this version | Starts the app, as today |
| Behind, not set up yet | Migrates without waiting, since there is no Admin and nothing to lose |
| Behind, `upgrading_to` empty | Shows the page and waits for an Admin |
| `upgrading_to` set, no higher than this version | Shows the page and resumes, then continues to this version |
| Newer, or `upgrading_to` higher than this version | Refuses to start, naming both versions |

### What must stay readable in every later version

The migration server reads the old schema with small statements of its own. These keep their names and meaning, or the
statements handle both shapes:

- `system`: `version`, `upgrading_to`, `is_initialized`
- `migration_step`: every column
- `account`: `username_key`, `email_key`, `password_hash`, `account_type`, `is_active`
- the number of rows in `asset`

### What the page is told

Two models, in `core/models/`, carry everything about the steps to the page:

```scala
/** What a step tells users. It names no table, path or Library. */
final case class StepMessage(title: String, detail: Option[String] = None)

/** The whole state of the Migration, never a change to it */
final case class MigrationStatus(state: MigrationState, snapshot: Option[String], steps: List[StepStatus])
```

- **A step's message is written once**, in the registry. The snapshot belongs to no version, so its message is a
  constant next to the registry. The database stores a step's key and never its message, so a message can be reworded.
- **A `StepStatus`** is a step's key, version and message, with its state, counts and times.
- **`TaskHandle` reports only the counts** of the step under way. The code that runs the steps tells the actor when one
  starts, finishes or fails.
- **The page has its own words** for everything that is the same in every Migration: the headings, notices and forms.
  The number of assets and the database engine cannot change while it is open, so they are in its HTML.

A status travels one way, over a WebSocket:

```
 registry: key + StepMessage ─┐
 the runner: start, end, fail ┼─> MigrationWsActor ── MigrationStatus as JSON ──> the page's module ──> timeline
 TaskHandle: counts ──────────┘    keeps the latest     WebSocket /migration/feed    replaces its state
```

- **The server pushes, and the page never polls for progress.** The page gets the status when its socket opens, then
  after a change, at most once a second.
- **Every message is whole**, so the page replaces what it had. A missed message does no harm, and a reconnect or a
  second page needs no special handling.
- **The socket needs no login**, because the page is open to anyone. Its origin is still checked, as on the other feeds.
  It belongs to no account or Library, so the actor keeps its own set of sockets, not a `FeedSockets`.
- **The page listens through `hx-ws`**, like the progress feed, but swaps in no HTML. It sets titles and details as
  text, never as HTML.
- **A hidden tab stays connected**, so that its title keeps showing the progress. `hx-ws` closes a hidden tab's socket
  by default, so this page sets `pauseOnBackground` to false in its `htmx-config`.
- **When the socket closes**, the page asks the health check until it answers. If the app is ready, the page opens the
  login page. Otherwise the socket connects again.
- **Unlike the progress feed, this one carries the text to show**, because the steps differ from version to version.
- **The Start form is not on the socket.** It is a normal POST, and a refusal comes back in its response.

An example:

```json
{
  "state": "running", "now": 1798121520000, "snapshot": "altitude-v2-2026-12-24-1402.db",
  "steps": [
    { "key": "move-captions", "version": 3, "state": "running",
      "message": { "title": "Move captions to their new place", "detail": "This step reads every photo." },
      "done": 41200, "total": 96214,
      "started_at": 1798120980000, "ended_at": null, "resumed_at": null, "resumed_from": null }
  ]
}
```

| Field | Of | What it holds |
|---|---|---|
| `state` | the Migration | `waiting`, `running`, `failed` or `starting`. The page works out by itself that the connection is lost |
| `now` | the Migration | The server's time when it sent this. The page works out times from it, as the browser's clock may be wrong |
| `snapshot` | the Migration | The name of the snapshot file, without its folder. Null until there is one, and on PostgreSQL |
| `version` | a step | The version being migrated to. Null for the snapshot |
| `message` | a step | Its `StepMessage`. `detail` is null if there is none |
| `state` | a step | `waiting`, `running`, `finished` or `failed`. The reason for a failure is not sent |
| `done`, `total` | a step | The items saved so far, and the items in all. `total` is null for a script and the snapshot |
| `started_at`, `ended_at` | a step | Null until then |
| `resumed_at`, `resumed_from` | a step | When it last resumed, and the items done by then. Null if it never has. The time left is measured from here |

### The screen

The agreed look is in [database-migrations-playground.html](database-migrations-playground.html), with four controls
changed from their defaults: Layout to "Side by side", List to "Timeline", Database versions to "As headings", and
"Cannot be undone" to "Warning notice". The page takes its words from the playground, except the names of the steps.
Those, and the steps' speeds, are made up.

- **The card** is styled like the login page's, but about 58rem wide, and sits under the brand. The status and the
  form are on the left, the steps on the right. In a narrow window they stack: the status, the steps, then the form.
- **The steps** are a timeline: each has a numbered circle, joined to the next by a line. When a step finishes, its
  circle gets a check, and the circle and its line fill with the accent color. The current step's circle has a
  spinner, and a failed step's circle has an error mark.
- **A step's detail**, if it has one, is in muted text under its title until the step finishes. The playground does not
  show it.
- **The headings** over the steps are "Database version 3" and so on, the versions being migrated to. The SQLite
  snapshot is under "Preparation".
- **The browser tab** shows the step, and its percentage if it counts items: "42% · Step 3 of 5 · Altitude".

What each state shows:

- **Waiting**: what will happen, the numbers of assets and steps, that it can take hours, and the Start form. A
  warning notice says that the upgrade can only be undone by restoring a backup. On SQLite it adds that photos are not
  in the snapshot. On PostgreSQL it says to make a backup first, and the command and the tick box follow the notice.
- **Running**: "Step 3 of 5", when the upgrade started, and that the page can be closed. In the timeline, a finished
  step shows the time it took. The current step shows its bar, counts and time left or, if it is a script, only the
  time elapsed. The times come from `migration_step`, which has no row for the snapshot. After a restart, the snapshot
  therefore shows no time, and the upgrade's start is that of the first step after it.
- **Connection lost**: a warning notice says that the page is reconnecting and that the progress shown may be out of
  date. The time left is hidden. Once the server answers, the page shows the state it is in, or opens the login page
  if the app is running.
- **Failed**: which step, that finished work is kept, that the log has the reason, and both ways out: try again, or
  restore the backup and start the previous version. On SQLite it names the snapshot file, without its folder. If the
  snapshot itself failed, the page says instead that nothing was changed and there is nothing to restore.
- **Starting**: shown after the last step, until the app answers. The page then opens the login page.

The first two states:

```
 WAITING
 Altitude needs to upgrade its database         │  PREPARATION
 Altitude is unavailable until the upgrade      │  (1) Save a copy of the database
 is done. An Admin can start the upgrade here.  │   │
                                                │  DATABASE VERSION 3
 96,214 assets · 5 steps                        │  (2) Add storage for captions
                                                │   │
 Some steps show the time left while they run.  │  (3) Move captions to their new place
 Upgrading large Libraries can take hours.      │   │
 ┌────────────────────────────────────────────┐ │  DATABASE VERSION 4
 │ ⚠ The upgrade can only be undone by        │ │  (4) Add ratings
 │   restoring a backup. Step 1 saves a copy  │ │   │
 │   of the database. Your photos are not     │ │  (5) Build the ratings index
 │   included in it.                          │ │
 └────────────────────────────────────────────┘ │
 Email or username      Password                │
 [                 ]    [                 ]     │
                             [ Start upgrade ]  │

 RUNNING
 Upgrading the database                         │  PREPARATION
 You can close this page. The upgrade           │  (✓) Save a copy of the database          41 s
 continues on the server.                       │   ┃
                                                │  DATABASE VERSION 3
 Step 3 of 5                                    │  (✓) Add storage for captions              2 s
                                                │   ┃
 Started at 14:02                               │  (◌) Move captions to their new place
                                                │   │  ████████░░░░░░░░░░░
                                                │   │  41,200 of 96,214    About 12 minutes left
                                                │   │                      in this step
                                                │  DATABASE VERSION 4
                                                │  (4) Add ratings
                                                │   │
                                                │  (5) Build the ratings index
```

The time left is the items left divided by the step's average speed since it began or resumed. It appears after 10
seconds and one saved batch, is rounded, and says "less than a minute" rather than reach zero.

## Tasks

### Steps, saved progress and the snapshot

1. **Separate the migration from `Altitude`.** Move the assembly of the config, with the SQLite URL, out of the
   constructor, and have `MigrationService` take the config and a transaction manager instead of `app`. The constructor
   then only creates a fresh schema and refuses a database that is not current. *Why: the Migration has to run before an
   `Altitude` can be built.*
2. **Add `system.upgrading_to` and `migration_step`** to both `all.sql` files, with the trigger, the row class and a DAO
   that is not scoped to a Library (**A new table or column**, `docs/database.md`). *Why: a release cannot learn later to
   refuse a half-migrated database.*
3. **Add the steps, `StepMessage` and the registry.** The app's registry starts empty, and tests pass in their own.
   Remove the unused `migrateVersion`. *Why: a version needs scripts, code, an order and words for users.*
4. **Run the steps**: read every script first, skip finished steps, resume a data step at its position, save each batch
   with its position in one transaction, stamp each version after its last step, and refuse a newer database. Log each
   version, step and resume at INFO, and each batch at DEBUG. *Why: this is what makes a Migration of hours survivable.*
5. **Run SQLite scripts with foreign keys off**, and fail the step before its commit if `PRAGMA foreign_key_check` finds
   anything. *Why: SQLite changes a constraint by rebuilding its table, and dropping the old one would run
   `ON DELETE CASCADE`. The setting cannot change inside a transaction, so it belongs to the connection.*
6. **Take the SQLite snapshot** with `VACUUM INTO`, beside the database, under a temporary name. Flush it to disk, then
   rename it to a name with the version and time. Check the free space first, and delete the file if the copy fails. It is
   the first step on the list, but has no row in `migration_step`. *Why: a Migration cannot be undone, and SQLite does not
   promise that the copy survives a power cut until it is flushed.*

### The migration server

7. **Decide in `App.start` which phase to begin** (**What a start does**), before anything loads that only the app needs.
8. **Serve the migration phase** from a cask app of its own: the page, the Start route, the feed, static files and health.
   Every other page answers 503 with the migration page, and `/api/` a 503 in JSON. None of its routes may touch
   `App.altitude`, which does not exist yet. *Why: that access would begin a second start.*
9. **Check the Start form** with a small statement against `account` and the existing password check. A refusal says the
   same whatever the reason. Log a refusal with the client's address, and a start with the account's ID. Try again uses the
   same form.
10. **Hand the port over**: keep one Undertow server and swap its handler once the app is built. The migration phase
    closes its actor system and connections before `Altitude` opens its own. *Why: the port must not close between the two,
    or a health check or the page could fail.*
11. **Answer the health check with 200** in both phases, with the status `migrating` or `starting` until the app is ready.
    *Why: a container marked unhealthy may be restarted in the middle of the work.*
12. **Stop cleanly**: a stop lets the current batch commit, within the time a stop already has, and starts no other. A
    script that is cut off rolls back.

### The feed and the screen

13. **Add `MigrationStatus` and `MigrationWsActor`** (**What the page is told**), the actor in the migration phase's own
    actor system and the field names in `Api.Field`. It sends the status when a socket opens, and again after a change,
    at most once a second. Unlike `ProgressWsActor`, it never marks a silent step as stalled or drops it. Steps count
    through a `TaskHandle`, which needs a class and a phase of its own in `TaskClass` and `TaskPhase`. A count advances
    only once its batch is saved.
14. **Add the page and its module** as **The screen** describes: the five states, the timeline, the time left, the tab's
    title, and the move to the login page. It uses the tokens and shared classes of `core.css`, not the playground's
    copies. Screen readers hear a step's start, a failure and the end, not each count.
15. **Add the page's texts**, taken from the playground without its made-up step names, to
    `docs/ui/user-facing-messages.md`.

### Demo and guides

16. **Add `make migration-demo`**: a main class in the test sources that starts the real migration server on a throwaway
    SQLite database, with the test versions slowed down. An option makes a step fail. *Why: no real Migration will show the
    screen before the first release after the freeze.*
17. **Write `docs/migrations.md`** and give it a row in the root `AGENTS.md`. Its **Do** section holds the rules for
    authors:
    - A step that has shipped is never edited, reordered or removed. A fix goes into a later version, except a step that
      fails for some users, which may be corrected if its result stays the same.
    - A step never changes or deletes an original.
    - A batch that touches files must be safe to repeat, since a crash can come between the files and the commit.
    - One bad item fails the step, unless the step skips it on purpose, counts it and logs it.
    - A step uses no service and no DAO, and keeps **What must stay readable in every later version**.
    - A step's message names no table, path or Library, since anyone can read it.
    - A data step that updates rows sets off their `updated_at` triggers, so it must not reorder the Date Updated sort.
18. **Update the other guides**: **Startup** and **Shutdown** in `docs/runtime.md`, **Schema migrations** in
    `docs/database.md`, and the items on migrations and on upgrades in `docs/READINESS.md`. Both READMEs get a section on
    upgrading: back up, start the new version, press Start, and how to restore and go back.

## Tests

Test-only versions 3 and 4 hold a script, a slow data step and a step that touches files.

**`MigrationTests`** (new, both engines)

1. A database two versions behind gets every step of both versions in order, and each version is stamped only after its
   last step.
2. A data step stopped partway resumes after its last committed batch, and finished steps do not run again.
3. A failed step keeps the finished work, leaves the version unstamped, and completes on a second try.
4. A database that is newer, or half migrated by a newer version, is refused with a message naming both versions.
5. On SQLite, the snapshot opens as a database at the old version. If it cannot be written, nothing is migrated.

**`MigrationServerTests`** (new, a real server on a free port)

6. While waiting, pages show the migration page, API calls get a 503 and the health check answers 200.
7. Start is refused for a wrong password, a User, a Guest and a deactivated Admin, in one table-driven test, and nothing
   changes.
8. An Admin's Start migrates the database, and the same port then serves the login page.
9. A server restarted partway through resumes without a new Start.

**`MigrationWsActorTests`** (new, unit)

10. A new socket gets the whole plan at once: every step with its message, also those not yet started.
11. Many reports become at most one message a second, and the last state is always sent.
12. A step silent for over an hour still shows as running, and a failed one carries no error text.

**`migration.test.mjs`** (new, JS)

13. The time left comes from the measured speed, stays hidden until there is enough to measure, and never reaches zero or
    goes negative while the step runs.

**`StartupTests`** (existing): the test of a missing script is adapted to steps.

## Freeze checklist, for the first release

Not part of this plan's tasks. Do these in the change that prepares the first release:

- Keep the release's two `all.sql` files as test fixtures.
- Add the test that upgrades a database from those fixtures and compares it with a fresh one: tables, columns, types,
  defaults, constraints, indexes and triggers, on both engines.
- Replace the rule "never add a migration" in `altitude/AGENTS.md` and `docs/database.md` with the rules for adding a
  version: both `all.sql` files, a script for each engine, and `schemaVersion`.
- Remove "a newer version is not promised to open an older version's database" from both READMEs.

## Known limits

- An Admin who has forgotten their password cannot start the Migration. Altitude has no account recovery yet
  (`docs/READINESS.md`), so the way out is to go back to the previous version.
- The snapshot covers the database alone. Photos and other stored files need a backup of their own.
- Altitude does not take or check a PostgreSQL backup. It trusts the tick box.
