# Altitude DAM – Agent Guide

The rules for every change. What an area needs beyond them is in its topic doc: the root [AGENTS.md](../AGENTS.md) says
which to read before you start.

## Do

These apply to every change, server or frontend.

- **Each fact has one home, updated in the same change as the code.** Most changes touch no guide.
  - What one class, method, statement or constant does, and why: its comment.
  - What holds across several files and none of them shows (an order, an invariant, a contract between server and
    client): the topic doc that owns the area.
  - What every change must follow: this guide, or [views/AGENTS.md](views/AGENTS.md) for the frontend.
  - A domain term: the glossary, [CONTEXT.md](../CONTEXT.md). A security, data safety or operational readiness item
    that a change closes or opens: [docs/READINESS.md](../docs/READINESS.md).
  - The words of a message a user reads (a dialog, a snackbar, a notice, an empty state):
    [docs/ui/user-facing-messages.md](../docs/ui/user-facing-messages.md). Other docs say what happens and refer there.
  - Nowhere: lists of tests or callers that a search finds, how a change was verified, what the code did before.
- **Guides stay small**, because a long one reaches an agent cut short. The root guide, which only routes, stays under
  5 KB, this one and `views/AGENTS.md` under 20 KB, a topic doc under 40 KB. Rewrite the paragraph that is there rather
  than add one beside it, and trim or split a guide before adding past its limit.
- When adding or changing behavior, review the nearby comments and docstrings, update them, and warn about any that
  contradict the code.
- Comment any logic that is not trivial, unless the comment only restates the code (a simple getter, setter or
  similar). A comment that starts "This is needed because..." or "This exists to work around..." is a cue to consider
  refactoring the need away.
- Log important events at INFO and events useful for debugging at DEBUG; events too noisy for DEBUG go to TRACE where
  available.
- Extract logic that appears more than once, the same or similar, into a shared function.

### Server-side

- Use test-driven development with a strict red-green-refactor cycle, using integration tests. Skip TDD for
  documentation-only or configuration-only changes and for frontend-facing code.
- Run only narrow, focused tests while working on a long task (that means controller, sqlite, postgres), and the sqlite suite when needed to check larger changes. Only run the full test suite at the end of the run.
- Write the minimal code that keeps clarity, readability and maintainability. Minimal does not mean leaving dead or
  redundant code behind after a change or refactor.
- **DO NOT add new migrations or bump the schema version.** A schema change goes into the original definitions of both
  `all.sql` files, and a database is recreated (**Schema migrations**, `docs/database.md`).
- **Controllers call services, services call DAOs**; no layer is skipped. Only services open transactions: a public
  service method that reaches a DAO wraps itself in `withTransaction` or `asReadOnly`, and what must be atomic is one
  method under one wrapper (**Transaction boundaries**, `docs/database.md`).
- **Every row belongs to a Library.** DAOs add `repository_id` to their generic statements; a hand-written one carries
  it itself (**Repository scoping**, `docs/database.md`). What an account cannot reach is a 404, as if it did not exist.
- **Every route says who may call it**: `@requireLogin()`, then at most one gate, and a row in `RouteTableTests`
  (**Permissions on routes**, `docs/requests-and-access.md`).
- **Take locks in the one order**, and write each row once in a transaction (**Lock order**, `docs/concurrency.md`).
- **A thread started for work inherits nothing of the request**, neither the Library nor the transaction
  (**Thread handoffs**, `docs/concurrency.md`).
- **Both database engines behave alike.** SQLite and PostgreSQL run the same tests, and a statement that differs goes
  through the members that the engine overrides fill in (**DAO / Service Layer**, `docs/database.md`).
- **Nothing writes to an External folder's directory**, and a Watch folder deletes a file only past every check
  (`docs/external-folders.md`, `docs/watch-folders.md`).
- Never instantiate a service or a DAO: inject `app: Altitude` and use `app.service.*` and `app.DAO.*`.
- A value an Admin tunes is a Setting, read from `app.settings.server` or, with a Library bound,
  `app.settings.library` when it is needed, never in a constructor (**Settings**, `docs/runtime.md`).

### Tests

- Every test opens with a Scaladoc comment, the first thing in its body, in this format: the sections in this order, a
  blank ` *` line after each name and between sections.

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
     * The triaged asset is counted nowhere, not even in the root.
     */
  ```

- `Setup:` (the state the test starts from) and `Assertions:` (the behavior it proves) are required. `Mocks:` (what the
  test mocks and why) and `Edge cases:` (the boundary or exclusion the test also proves) appear only when they apply.
  There are no other sections.
- Write the sections as plain sentences about behavior, not a line-by-line retelling of the code. A `//` comment in the
  body still explains one specific line.
- When a test changes, its comment changes with it.
- The Unit and SQLite suites run on Linux, macOS and Windows: paths, line ends and permissions differ. The rules, the
  fixtures and the helpers are in [docs/testing-cookbook.md](../docs/testing-cookbook.md).

## Architecture Overview

Altitude is a Scala 3 application built with Mill: Cask serves HTTP, Twirl renders the templates, Pekko Streams runs the
import and purge pipelines, ScalaSql and JDBC reach SQLite or PostgreSQL, OpenCV and FFmpeg (through Bytedeco) decode
media, OpenCV also runs the face models and ONNX Runtime the Scene and Describe models, ICU4J orders names, and
directory-watcher reports changes in External folders. The versions are in `build.mill`.

- `App.scala` is the one entry point. It registers every route (`allRoutes`), builds `new Altitude()`, and runs the
  startup tasks before the server listens (**Startup**, `docs/runtime.md`).
- `Altitude.scala` is the dependency-injection root: the config, the Settings, the transaction manager, the DAOs, the
  migration, the models and then the services, in a fixed order that its comments explain. A new component keeps to it.
- `object DAO` in it picks each DAO's engine variant. The services know no engine.
- The frontend is server-rendered HTML with htmx and Alpine. It starts from `static/js/frontend-app.js`, a thin
  composition root; feature logic lives in the module folders beside it (`docs/ui/wiring.md`).
- In the code a Library is a `Repository` and an account a `User`.
- A model (`core/models/`) is what services and DAOs exchange, never JSON. Its companion's `JsonCodec` writes
  snake_case keys; an API of another shape builds its `ujson.Obj` in the controller.

| Under `altitude/` | What it holds |
|---|---|
| `src/altitude/core/routes/` | Controllers: `web/` pages, `web/partial/` htmx fragments, `api/` JSON; `decorators.scala` has every gate |
| `src/altitude/core/service/` | Services; `scan/` is what Watch folders and External folders share, and the External folders' own scans |
| `src/altitude/core/dao/` | DAO traits; `jdbc/` the shared statements, `postgres/` and `sqlite/` the engines', `sql/` typed tables and the search |
| `src/altitude/core/pipeline/`, `actors/` | The import, refresh, purge and edit-render queues; the import status feed |
| `resources/` | `migrations/<engine>/all.sql`, the config defaults (`reference.conf`, `environment.conf`), logging |
| `views/`, `static/` | Twirl templates (edit here, never the generated copies under `out/`), JS, CSS |
| `test/` | Unit, SQLite, PostgreSQL and Controller suites; `scripts/test-js/` at the root has the client modules' |

Files whose names do not say what they hold: `Urls.scala` (every route the server links to), `service/AssetRules.scala`
(Permissions that depend on the asset), `routes/SearchRequestParser.scala` (the one parser of search parameters),
`routes/BatchOpForm.scala` (what a Batch op acts on), `util/SceneEmbedder.scala` (also the one ONNX Runtime
environment), `models/EditRecipe.scala` (the Edit), `models/Settings.scala` (the registry of every Setting).

## Build & Test Commands

```sh
make compile              # always do this after editing
make watch                # hot-reload dev server on port 8080
make db                   # dev and test Postgres containers
make lint                 # eslint --fix, prettier, scalafix, scalafmt
make test                 # `make test-js`, then all four bundles at once, about 4 minutes (needs Docker)
make test-js              # the client modules' tests under Node, seconds
make test-unit            # one bundle; also test-sqlite, test-controllers and test-psql (the last needs Docker)
make test-focused         # tests tagged `Focused`, every bundle; also test-focused-sqlite, -psql, -unit, -controllers
make test-with-slow       # NEVER run it unless the user asks for it
make clear-db             # drops the dev database and its stored files
make sample-images        # photos to fill a Library for a browser check, downloaded once; prints their folder
```

- **Run no Scala tests if only the frontend changed** (Twirl templates, CSS, JS, HTML): verify it in the browser. After
  a change to a module that `scripts/test-js/` imports, run `make test-js`.
- Without Docker, run `test-unit`, `test-sqlite` and `test-controllers` one at a time, and `make test-js`.
- To focus a test, tag it: `test("my wip test", Focused) { ... }`. A `Slow` test that you changed runs only focused.
- Mill is run as `./mill`, never an installed `mill`, and through the `Makefile`, which sets `ALTITUDE_ENV`: a
  `./mill altitude.run` by hand runs as prod.
- The stylesheet is a build output, linked by a content hash. A CSS edit needs a recompile and a restart, which
  `make watch` does. `./mill altitude.resources` refreshes the JS alone, and leaves the running server linking a
  stylesheet that is gone.
- A new script that runs in an image or by `sh` or `bash`, and is no `*.sh`, gets a line in `.gitattributes`: with CRLF
  line ends its shebang fails.
- Packaging, the Docker image, the release and the smoke tests: [docs/packaging.md](../docs/packaging.md).
