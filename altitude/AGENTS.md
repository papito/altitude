# Altitude DAM – Agent Guide

This guide applies to every change. The root [AGENTS.md](../AGENTS.md) lists the topic guides to read for your task.

## Do

- **Each fact has one home, updated in the same change as the code.** Most changes touch no guide.
  - What one class, method, statement or constant does, and why: its comment. Correct a nearby comment that your change
    makes wrong, and warn about any that contradicts the code.
  - An ordering rule, invariant or contract that spans several files and that no single file explains: its topic guide.
  - What every change must follow: this guide, or [views/AGENTS.md](views/AGENTS.md) for the frontend.
  - A domain term: the glossary, [CONTEXT.md](../CONTEXT.md).
  - The words of a message a user reads: [docs/ui/user-facing-messages.md](../docs/ui/user-facing-messages.md). Other
    guides describe the behavior and link to it.
  - What a person sees or does: its Help page too ([docs/ui/help.md](../docs/ui/help.md)).
  - Keep lists of tests or callers, verification notes and accounts of past behavior out of the guides.
- **Keep guides within their size limits** (`scripts/checks/docs.test.mjs`) so agents receive the full text: update the
  existing paragraph, and shorten or split a guide before it exceeds its limit.
- **Put a rule that a script can check into `scripts/checks/`**, ESLint or Stylelint, and explain it in the failure
  message. The guide then needs one line at most.

### Server-side

- Use test-driven development with a strict red-green-refactor cycle, using integration tests. Skip it for
  documentation, configuration and frontend-facing code.
- During a task, run only the focused tests that matter; run the full suite once, at the end.
- **The schema is frozen, so every change to it needs a new schema version**: edit both `all.sql` files, and add steps
  that make the same change to an existing database (`.claude/skills/make-migration/SKILL.md`).
- **Controllers call services, and services call DAOs.** Only services open transactions: wrap DAO access in
  `withTransaction` or `asReadOnly` in the public service method, with all work that must be atomic in one wrapper
  (**Transaction boundaries**, `docs/database.md`).
- **Every row belongs to a Library.** DAOs add `repository_id` to their generic statements; handwritten SQL must include
  it (**Repository scoping**, `docs/database.md`). Return 404 for resources the account cannot access.
- **Declare who can call each route** with `@requireLogin()` followed by at most one gate, and add a row in
  `RouteTableTests` (**Permissions on routes**, `docs/requests-and-access.md`).
- **Take locks in the one order**, and write each row once in a transaction (**Lock order**, `docs/concurrency.md`).
- **Worker threads start without request context**, including the Library and transaction: bind it explicitly
  (**Thread handoffs**, `docs/concurrency.md`).
- **Both database engines behave alike** and run the same tests. SQL that differs between SQLite and PostgreSQL goes
  through the DAO members that each engine implements (**DAO / Service Layer**, `docs/database.md`).
- **Nothing writes to an External folder's directory.** Delete a file from a Watch folder only after it passes every
  required check (`docs/external-folders.md`, `docs/watch-folders.md`).
- **Never build a service or a DAO yourself**: `Altitude.scala` does (**Wiring a service**).
- Values an Admin can configure are Settings. Read them when needed, never in a constructor, from
  `SettingsService.server` or, with a Library bound, `SettingsService.library` (**Settings**, `docs/runtime.md`).

### Tests

- Start each test body with a Scaladoc comment about behavior, not a retelling of the code. `Setup:` and `Assertions:`
  are required; `Mocks:` and `Edge cases:` appear, in this order, only when they apply. Change it with the test.

  ```scala
  test("Folder tree JSON carries recursive asset counts") {

    /**
     * Setup:
     *
     * folder1 with its child folder1_1: two assets in folder1_1, one in folder1, and one triaged asset outside any folder.
     *
     * Mocks:
     *
     * External service is mocked to avoid outside HTTP calls.
     *
     * Assertions:
     *
     * The tree nests folder1_1 under folder1, and each folder's asset count includes the folders below it.
     *
     * Edge cases:
     *
     * All folder counts, including the root count, exclude the asset in Triage.
     */
  ```

- In Claude Code, a `Read` of more than 80 lines of a test file shows each test comment as `/** hidden */`. Before
  you change a test, read its comment with a `Read` of 80 lines or fewer.
- The Unit, SQLite and PostgreSQL suites also run on Windows and Linux, where paths, line endings and permissions
  differ. The rules, fixtures and helpers are in [docs/testing-patterns.md](../docs/testing-patterns.md).

## Architecture Overview

Scala 3 built with Mill: Cask (HTTP), Twirl (templates), Pekko Streams (import and purge pipelines), ScalaSql and JDBC on
SQLite or PostgreSQL, OpenCV and FFmpeg through Bytedeco (media, face models), ONNX Runtime (Scene and Describe models).

- `App.scala` is the one entry point. It registers every route (`allRoutes`) except those served during a Migration
  (`MigrationApp.scala`), prepares the database, builds the `Altitude`, and runs the startup tasks before the app is
  served (**Startup**, `docs/runtime.md`).
- `Altitude.scala` is the dependency-injection root. It builds everything in a fixed order that its comments explain.
- `app.DAO` is the engine's set of DAOs, chosen once in `Daos.scala`. A new DAO gets a line in the `Daos` trait and in
  both `PostgresDaos` and `SqliteDaos`.
- The frontend is server-rendered HTML with htmx and Alpine (`docs/ui/wiring.md`).
- In the code a Library is a `Repository` and an account a `User`.
- Services and DAOs exchange models from `core/models/`, whose companion `JsonCodec` writes snake_case keys. A controller
  builds a `ujson.Obj` when an API needs another shape.

**Wiring a service.** A new service, or a new part of one, takes each service, each DAO and the `TransactionManager` it
needs as a constructor parameter of its own, and is built in `object service` of `Altitude.scala` below all that it names.
There, a service named above its own line is still null: the compiler does not report it, and `StartupTests` finds it
only where a service keeps it. Services given `app: Altitude`, the pipeline flows and the controllers use
`app.service.*` and `app.DAO.*` as they run, never while they are built. Convert a class when you change what it depends
on, not in a sweep. Where two services would need each other, move what they share into one of them or into a third.

| Under `altitude/` | What it holds |
|---|---|
| `src/altitude/core/routes/` | Controllers for pages in `web/`, htmx fragments in `web/partial/` and JSON APIs in `api/`; all gates in `decorators.scala`; the shared parsers of a search (`SearchRequestParser`) and of what a Batch op acts on (`BatchOpForm`) |
| `src/altitude/core/Urls.scala` | Every route the server links to |
| `src/altitude/core/service/` | Services. `scan/`: Watch folder and External folder scans. `filestore/`: each Library's files, on This server or an Object store. `AssetRules.scala`: Permissions that depend on the asset. |
| `src/altitude/core/dao/` | DAO traits, shared statements in `jdbc/`, the engines' own in `postgres/` and `sqlite/`, typed tables and search in `sql/` |
| `src/altitude/core/models/` | Models, with the registry of all Settings (`Settings.scala`) and the Edit (`EditRecipe.scala`) |
| `src/altitude/core/pipeline/`, `actors/` | Import, refresh, purge and preview queues; the import status and progress feeds |
| `resources/` | `migrations/<engine>/all.sql`, the pages of Help (`help/`), the config defaults (`reference.conf`, `environment.conf`), logging |
| `views/`, `static/` | Twirl templates (edit here, never the generated copies under `out/`), JS, CSS |
| `test/` | Unit, SQLite, PostgreSQL, Controller and Object store suites. The client modules' tests are in the root `scripts/test-js/`. |

## Build & Test Commands

```sh
make compile              # always do this after editing
make watch                # hot-reload dev server on port 8080
make db                   # dev and test Postgres containers, and Garage, the tests' Object store
make lint                 # run once at the end of a task, before the final tests; it rewrites files
make check                # the rules of the guides that a script can check, seconds; hooks run it too
make test                 # check, test-js, then all five bundles at once, about 4 minutes (needs Docker)
make test-js              # the client modules' tests under Node, seconds
make test-unit            # one bundle; also test-sqlite, test-controllers, test-psql and test-object-store (the last two need Docker)
make test-focused         # tests tagged `Focused`, every bundle; also test-focused-sqlite, -psql, -unit, -controllers, -object-store
make test-flaky           # tests tagged `Flaky`, which every other target but the focused ones skips
make clear-db             # drops the dev database and the files stored on this machine, not those on an Object store
make sample-images        # photos to fill a Library for a browser check, downloaded once; prints their folder
make migration-demo       # the upgrade page and a slow Migration, on a scratch database (FAIL=1 fails a step once, PORT=<port>)
make guide-figures        # only when the user asks: the user guide's animated SVGs, made from the platform jar (SCENE=<name>, FRESH=1)
```

- **Run no Scala tests if only the frontend changed** (Twirl templates, CSS, JS, HTML): verify it in the browser. After
  a change to a module that `scripts/test-js/` imports, run `make test-js`.
- Without Docker, run `test-unit`, `test-sqlite` and `test-controllers` one at a time, and `make test-js`.
- To focus a test, tag it: `test("my wip test", Focused) { ... }`.
- Use the Makefile targets: `./mill altitude.run` on its own runs in production mode.
- After a CSS edit the server must restart, which `make watch` does: it links the stylesheet by its content hash.
  `./mill altitude.resources` alone refreshes the JavaScript and leaves the server on the old stylesheet.
- A new script that an image, `sh` or `bash` runs needs a `.gitattributes` rule for LF unless it ends in `.sh`.
- Packaging, the Docker image, the release and the smoke tests: [docs/packaging.md](../docs/packaging.md).
