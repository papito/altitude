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
| 12 | The screen | The whole list of steps, each with a name written for users. |

## Design

### Steps and versions

- One registry lists the versions, each with its ordered steps. A step has a key that never changes and a title for users.
- **A script step** is one SQL file per engine, `migrations/<engine>/<version>/<key>.sql`.
- **A data step** answers how many items it has, and does one batch after a given position. It gets a connection, the
  stored files and the models. It uses its own SQL and never a service or a DAO: those are written for the newest
  schema, and the step may run several versions before it.
- Every script is found and read before the first step runs, as `migrate()` does today.

### What the database records

Both additions go into `all.sql` now, so that the first release already has them:

- **`system.upgrading_to`**: the version being migrated to, or NULL. It is set when an Admin starts the Migration, after
  the snapshot, and cleared with the last version's stamp. While it is set, a start resumes without a click.
- **`migration_step`**: a row for each step begun, with its version, key, position, items done, total and end time.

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

### The screen

- **Waiting**: what will happen, the number of assets, the list of steps, that it can take hours and can only be undone
  from a backup, that photos are not in the snapshot, and the Start form. The PostgreSQL command and tick box show there.
- **Running**: "Step 3 of 5", each finished step with how long it took, the current one with its bar, counts and time
  left, and the steps to come. A script has no bar, only the time elapsed.
- **Failed**: which step, that finished work is kept, that the log has the reason, and both ways out: try again, or
  restore the backup and start the previous version. On SQLite it names the snapshot file, without its folder.
- **Starting**: shown after the last step, until the app answers. The page then opens the login page.

The agreed sketch of the first two states:

```
 WAITING                                    RUNNING
 Altitude needs to upgrade its database     Upgrading the database
 Altitude is unavailable until then.        You can close this page. The upgrade
                                            continues on the server.
 96,214 assets · 5 steps
  1  Save a copy of the database            Step 3 of 5
  2  Add storage for captions               ✓ Save a copy of the database     41 s
  3  Move captions to their new place       ✓ Add storage for captions         2 s
  4  Add ratings                            ▶ Move captions to their new place
  5  Build the ratings index                  ████████░░░░░░░  41,200 of 96,214
                                              About 12 minutes left in this step
 Time left appears during each step.        ○ Add ratings
 Large Libraries can take hours.            ○ Build the ratings index
 To undo this, restore a backup.
                                            Started 14:02

 Username or email  [            ]
 Password           [            ]
 [ Start upgrade ]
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
3. **Add the steps and their registry**, empty in the app and passed in by tests. Remove the unused `migrateVersion`.
   *Why: a version needs scripts, code and an order.*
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

13. **Add `MigrationWsActor`**, in the migration phase's own actor system. It sends the whole state as a socket opens and
    at most once a second after a change, and never drops or stalls a step. Steps count through a `TaskHandle`, which needs
    a class and a phase of its own in `TaskClass` and `TaskPhase`. A count advances only once its batch is saved.
14. **Add the page and its module**, in the login page's style, with its four states, the time left, and the move to the
    login page. Screen readers hear a step's start, a failure and the end, not each count.
15. **Add its texts** to `docs/ui/user-facing-messages.md`.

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
    - A title names no table, path or Library.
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

10. A new socket gets the whole plan at once, with the steps not yet started.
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
