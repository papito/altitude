# Altitude DAM – Agent Guide

This guide applies to every change. The root [AGENTS.md](../AGENTS.md) lists the topic guides to read for your task.

## Do

- **Each fact has one home, updated in the same change as the code.** Most changes touch no guide.
  - What one class, method, statement or constant does, and why: its comment.
  - Document ordering rules, invariants and contracts in the relevant topic guide when they span several files and no
    single file explains them.
  - What every change must follow: this guide, or [views/AGENTS.md](views/AGENTS.md) for the frontend.
  - A domain term: the glossary, [CONTEXT.md](../CONTEXT.md). Update [docs/READINESS.md](../docs/READINESS.md) when a
    change introduces or resolves a security, data safety or operational readiness issue.
  - The words of a message a user reads (a dialog, a snackbar, a notice, an empty state):
    [docs/ui/user-facing-messages.md](../docs/ui/user-facing-messages.md). Other guides describe the behavior and link to
    the message reference.
  - Keep searchable lists of tests or callers, verification notes and accounts of past behavior out of the guides.
- **Keep guides within their size limits** so agents receive the full text. The root guide only points to other guides
  and stays under 5 KB. This guide and `views/AGENTS.md` stay under 20 KB each. Topic guides stay under 40 KB each;
  the testing guides have tighter limits of their own (**What earns a place here**, `docs/testing-patterns.md`). Update
  the existing paragraph where possible. If the guide would exceed its limit, shorten or split it first.
- When adding or changing behavior, review the nearby comments and docstrings, update them, and warn about any that
  contradict the code.
- Comment nontrivial logic where the code leaves something unexplained. If a comment starts with “This is needed
  because…” or “This exists to work around…”, consider whether a refactor could remove the need for it.
- Log important events at INFO and events useful for debugging at DEBUG; events too noisy for DEBUG go to TRACE where
  available.
- Extract identical or similar logic into a shared function when it appears in several places.

### Server-side

- Use test-driven development with a strict red-green-refactor cycle, using integration tests. Skip TDD for
  documentation-only or configuration-only changes and for frontend-facing code.
- During a long task, run only the relevant focused controller, SQLite or PostgreSQL tests. Run the SQLite suite when
  you need broader coverage, and save the full suite for the end.
- Keep the implementation as small as possible while preserving readability and maintainability. Remove dead or
  redundant code when you change or refactor it.
- **The schema is frozen, so every change to it needs a new schema version.** Edit both `all.sql` files, and add a
  version whose steps make the same change to an existing database (`docs/migrations.md`).
- **Controllers call services, and services call DAOs.** Only services open transactions. Wrap DAO access in
  `withTransaction` or `asReadOnly` within the same public service method. Keep all work that must be atomic within
  one method and one wrapper (**Transaction boundaries**, `docs/database.md`).
- **Every row belongs to a Library.** DAOs add `repository_id` to their generic statements. Include `repository_id`
  explicitly in handwritten SQL (**Repository scoping**, `docs/database.md`). Return 404 for resources the account
  cannot access.
- **Declare who can call each route** with `@requireLogin()` followed by at most one gate, and add a row in
  `RouteTableTests` (**Permissions on routes**, `docs/requests-and-access.md`).
- **Take locks in the one order**, and write each row once in a transaction (**Lock order**, `docs/concurrency.md`).
- **Worker threads start without request context**, including the Library and transaction. Bind the context explicitly
  when the work needs it (**Thread handoffs**, `docs/concurrency.md`).
- **Both database engines behave alike.** SQLite and PostgreSQL run the same tests. Use the DAO members implemented
  by each engine for SQL that varies between SQLite and PostgreSQL (**DAO / Service Layer**, `docs/database.md`).
- **Nothing writes to an External folder's directory.** Delete a file from a Watch folder only after it passes every
  required check (`docs/external-folders.md`, `docs/watch-folders.md`).
- **A new service, or a new part of one, names what it needs**: each service, each DAO and the `TransactionManager` is a
  constructor parameter of its own, never `app: Altitude` (**Wiring a service**).
- **Never build a service or a DAO yourself**: `Altitude.scala` does. Existing code that is given `app: Altitude`, the
  pipeline flows and the controllers use `app.service.*` and `app.DAO.*`. Convert a class when you change what it
  depends on, not in a sweep.
- Values an Admin can configure are Settings. Read them when needed from `SettingsService.server` or, with a Library
  bound, `SettingsService.library` (`app.settings`). Keep those reads out of constructors (**Settings**,
  `docs/runtime.md`).

### Tests

- Start each test body with a Scaladoc comment. Use the section order shown below, with a blank ` *` line after each
  heading and between sections.

  ```scala
  test("Folder tree JSON carries recursive asset counts") {

    /**
     * Setup:
     *
     * A logged-in user's repository with folder1 and its child folder1_1: two imported assets in folder1_1, one in folder1, and
     * one triaged asset outside any folder.
     *
     * Mocks:
     *
     * External service is mocked to avoid outside HTTP calls.
     *
     * Assertions:
     *
     * The folder tree API nests folder1_1 under folder1 under the root, and gives each folder its number of children and an asset
     * count that includes the assets of every folder below it.
     *
     * Edge cases:
     *
     * All folder counts, including the root count, exclude the asset in Triage.
     */
  ```

- `Setup:` (the state the test starts from) and `Assertions:` (the behavior it proves) are required. `Mocks:` (what the
  test mocks and why) and `Edge cases:` (the boundary or exclusion the test also proves) appear only when they apply.
  There are no other sections.
- Write the sections as plain sentences about behavior, not a line-by-line retelling of the code. A `//` comment in the
  body still explains one specific line.
- When a test changes, its comment changes with it.
- In Claude Code, a `Read` of more than 80 lines of a test file shows each test comment as `/** hidden */`. Before
  you change a test, read its comment with a `Read` of 80 lines or fewer.
- The Unit and SQLite suites run on Linux, macOS and Windows, where paths, line endings and permissions differ. The
  rules, fixtures and helpers are in [docs/testing-patterns.md](../docs/testing-patterns.md).

## Architecture Overview

Altitude is a Scala 3 application built with Mill. Cask serves HTTP and Twirl renders the templates. Pekko Streams runs
the import and purge pipelines. ScalaSql and JDBC connect to SQLite or PostgreSQL. OpenCV and FFmpeg (through Bytedeco)
decode media. OpenCV also runs the face models, and ONNX Runtime runs the Scene and Describe models. ICU4J sorts names,
directory-watcher reports changes in External folders, and the AWS SDK talks to Object stores. See `build.mill` for
versions.

- `App.scala` is the one entry point. It registers every route (`allRoutes`) except those served during a Migration
  (`MigrationApp.scala`), prepares the database, builds the `Altitude`, and runs the startup tasks before the app is
  served (**Startup**, `docs/runtime.md`).
- `Altitude.scala` is the dependency-injection root: the config, the Settings, the transaction manager, the DAOs, the
  schema, the models and then the services, in a fixed order that its comments explain. A new component keeps to it.
- `app.DAO` is the engine's set of DAOs: `PostgresDaos` or `SqliteDaos`, chosen once in `Daos.scala`. Services use the
  shared DAO interfaces. A new DAO gets a line in the `Daos` trait and in each of the two.
- The frontend is server-rendered HTML with htmx and Alpine. It starts from `static/js/frontend-app.js`, a thin
  composition root; feature logic lives in the module folders beside it (`docs/ui/wiring.md`).
- In the code a Library is a `Repository` and an account a `User`.
- Services and DAOs exchange models from `core/models/`. Each model's companion `JsonCodec` writes snake_case keys.
  Controllers build a `ujson.Obj` when an API requires a different shape.

**Wiring a service.** A service that names what it needs is built in `object service` of `Altitude.scala`, below all that
it names. A service named above its own line is still null there, which the compiler does not tell: `StartupTests` finds a
null that a service holds, but not one that it only uses while it is built. The services that are given `app` are built
first. They find the others through it as they run, and use none while they are built. Where two services would need each
other, move what they share into one of them or into a third.

| Under `altitude/` | What it holds |
|---|---|
| `src/altitude/core/routes/` | Controllers for pages in `web/`, htmx fragments in `web/partial/` and JSON APIs in `api/`. `decorators.scala` contains all gates. |
| `src/altitude/core/service/` | Services. `scan/` contains shared Watch folder and External folder scan logic, plus scans specific to External folders. `filestore/` contains the store of each Library's files, on This server or an Object store. |
| `src/altitude/core/dao/` | DAO traits, shared statements in `jdbc/`, engine-specific implementations in `postgres/` and `sqlite/`, and typed tables and search in `sql/`. |
| `src/altitude/core/pipeline/`, `actors/` | Import, refresh, purge, edit-render and preview queues, plus the import status and progress feeds |
| `resources/` | `migrations/<engine>/all.sql`, the config defaults (`reference.conf`, `environment.conf`), logging |
| `views/`, `static/` | Twirl templates (edit here, never the generated copies under `out/`), JS, CSS |
| `test/` | Unit, SQLite, PostgreSQL, Controller and Object store suites. The root `scripts/test-js/` directory contains the client module tests. |

### Other source files

- `Urls.scala` (every route the server links to)
- `service/AssetRules.scala` (Permissions that depend on the asset)
- `routes/SearchRequestParser.scala` (the shared search parameter parser)
- `routes/BatchOpForm.scala` (what a Batch op acts on)
- `util/SceneEmbedder.scala` (also defines the single ONNX Runtime environment)
- `models/EditRecipe.scala` (the Edit)
- `models/Settings.scala` (the registry of all Settings)

## Build & Test Commands

```sh
make compile              # always do this after editing
make watch                # hot-reload dev server on port 8080
make db                   # dev and test Postgres containers, and Garage, the tests' Object store
make lint                 # run once at the end of a task, before the final tests: eslint --fix, prettier, scalafix, scalafmt
make test                 # `make test-js`, then all five bundles at once, about 4 minutes (needs Docker)
make test-js              # the client modules' tests under Node, seconds
make test-unit            # one bundle; also test-sqlite, test-controllers, test-psql and test-object-store (the last two need Docker)
make test-focused         # tests tagged `Focused`, every bundle; also test-focused-sqlite, -psql, -unit, -controllers, -object-store
make test-flaky           # tests tagged `Flaky`, which every other target skips: they do not pass every time or on every system
make clear-db             # drops the dev database and the files stored on this machine, not those on an Object store
make sample-images        # photos to fill a Library for a browser check, downloaded once; prints their folder
make migration-demo       # the upgrade page and a slow Migration, on a scratch database (FAIL=1 fails a step once, PORT=<port>)
make guide-figures        # the user guide's animated SVGs → static/images/guide/, made from the platform jar (SCENE=<name>, FRESH=1)
```

- **Run no Scala tests if only the frontend changed** (Twirl templates, CSS, JS, HTML): verify it in the browser. After
  a change to a module that `scripts/test-js/` imports, run `make test-js`.
- Without Docker, run `test-unit`, `test-sqlite` and `test-controllers` one at a time, and `make test-js`.
- To focus a test, tag it: `test("my wip test", Focused) { ... }`.
- Use the Makefile targets. They invoke the project's `./mill` and set `ALTITUDE_ENV` where needed. Running
  `./mill altitude.run` directly uses production mode by default.
- The server links to the compiled stylesheet by its content hash. Use `make watch` to recompile and restart after CSS
  edits. Running `./mill altitude.resources` alone refreshes the JavaScript and leaves the server pointing to an old
  stylesheet path.
- If a new script has an extension other than `.sh`, or no extension, add a `.gitattributes` rule for LF line endings
  when the script runs in an image or via `sh` or `bash`. CRLF breaks the shebang.
- Packaging, the Docker image, the release and the smoke tests: [docs/packaging.md](../docs/packaging.md).
