# Testing Altitude #

How the tests are organized, how to run them, and what to know before writing one. The development setup is in
[README.md](README.md#development-setup).

## Before the first run

* The Postgres integration tests need the Postgres test database (`altitude-core-postgres-test`, on port 5433), and
  so Docker. Every make target that runs them starts it when it is down and waits until it accepts connections
  (`make test-db`); `make db` starts it together with the dev one. Each checkout has a database of its own there, so
  worktrees can run the tests at the same time ([Integration tests](#integration-tests)).
* The Object store tests need Docker too, for Garage, an S3-compatible server (`altitude-core-garage-test`, on port
  13900). `make test-db` and `make db` start it too, and `make test-garage` starts it alone.
* The first test run downloads the model files (about 1.6 GB) into the Models directory, the same one the dev server
  uses ([Models](README.md#models)), so a machine downloads them once. The download is logged, so the run does not look
  hung.

## Running the tests

```sh
make test              # the JS tests, then every bundle at once (starts Postgres and Garage if they are down)
```

One bundle at a time:

    make test-unit
    make test-sqlite
    make test-psql
    make test-controllers
    make test-object-store
    make test-js

`make test` runs the bundles in parallel, each in its own JVM and its own folder,
`out/altitude/test/testOnly.dest/<bundle class>/`. The bundle's output is in `worker-0.log` there, and its sandbox is
`worker-0/sandbox`. The merged report is `out/altitude/test/testOnly.dest/test-report.xml`. The run takes as long as
the slowest bundle, a few minutes.

The tests log nothing of the application's: `altitude/test/resources/logback-test.xml` silences it. To see a logger's
lines, raise its level there for the run.

### Running a tagged test(s)

Tag the test as `Focused`:

```scala
test("work in progress", Focused) {
}
```

Then:

    make test-focused

For integration tests, **this runs the test twice, once for each database**. To run the one bundle:

    make test-focused-sqlite
    make test-focused-psql
    make test-focused-controllers
    make test-focused-unit
    make test-focused-object-store

A name filter (`-z`) does not reach the tests inside a bundle, so `Focused` is the way to pick one test.

### Tests that CI skips

A test that seeds a library's worth of rows, runs a model many times over, or binds tens of thousands of IDs is tagged
`SkipCi` (`TestFocus`):

```scala
test("A selection larger than a statement's parameter limit is added to an album", SkipCi) {
}
```

The make targets run them. Only the jars workflow skips them.

### Flaky tests

A test that does not pass every time or on every system, and is not fixed yet, is tagged `Flaky` (`TestFocus`), with a
comment that says why:

```scala
// On Windows the lock file cannot be read while it is locked
test("A Server restore that is refused leaves the server as it was", Flaky) {
}
```

Every target skips it but `make test-flaky`, which runs all of them in every bundle, and the focused ones. The jars
workflow skips it too. To run one flaky test, focus it.

## How the tests work

There are five kinds of tests:

| Kind | What they test | Bundle | Runs against |
|---|---|---|---|
| Integration | The services, with a real database (`altitude/test/src/altitude/core/integration/`) | `SqliteSuiteBundle`, `PostgresSuiteBundle` | SQLite, then Postgres |
| Controller | The web interface, over HTTP (`altitude/test/src/altitude/core/controller/`) | `ControllerSuiteBundle` | SQLite |
| Object store | What needs a real Object store (`altitude/test/src/altitude/core/integration/`) | `ObjectStoreSuiteBundle` | Garage |
| Unit | Models and functions, without a database (`altitude/test/src/altitude/core/unit/`) | `UnitSuiteBundle` | Nothing |
| JS | The browser's DOM-free modules (`scripts/test-js/`) | None: `make test-js` | Node's built-in runner, no dependencies |

### Bundles

The Scala tests run only through the bundles in `altitude/test/src/altitude/core/suites/`. The suites of each kind are
listed in one place: `AllIntegrationTestSuites`, `AllControllerTestSuites`, `AllUnitTestSuites` and, for the Object
store tests, `ObjectStoreSuiteBundle` itself. A new suite is added to its list, or it never runs.

Every suite is annotated `@DoNotDiscover`, because the bundles run it: if the test runner found it too, it would run
twice, once on its own and once in its bundle.

### Integration tests

The integration suites run **twice**, under `SqliteSuiteBundle` and under `PostgresSuiteBundle`, with no change to
the tests. Each bundle builds its own app instance (`TestAltitudeApp.build`) on its database engine, and resets the
database before its suites run: every table dropped, the schema created again and the Settings seeded
(`TestDatabase.reset`). The database then keeps every test's accounts and Libraries, so each test makes its own
(`TestContext`), with unique names.

SQLite has one write connection, which serializes the writers, so a concurrency bug can pass there. A test of
concurrent writes has to fail on Postgres first (`make test-focused-psql`).

On Postgres each run creates its checkout's database anew: `altitude-test-<folder>-<hash of the path>`. It is left for a
look after the run, and stays when a worktree is deleted. Two runs in one checkout still break each other. To list the
databases, and to drop one:

    docker exec altitude-core-postgres-test psql -U altitude-test -l
    docker exec altitude-core-postgres-test dropdb -U altitude-test <name>

### Controller tests

The controller tests run once, under SQLite. Each test starts a real HTTP server (Undertow, on a free port) that serves
the app, and makes its requests to it over HTTP (`ControllerTestCore.withServer`).

The server has an app instance of its own, over the same SQLite file as the test's instance. Before each test, the
database is reset and the server's instance loads the Settings again, so a test never sees another's rows. A test
builds its fixtures through its own instance, never over HTTP.

A test logs in the way a person does: `login()` posts the test account's email and password to `/login` and keeps the
session cookies for the requests that follow. There is no test-only way in. `loginAs(accountType, permissions)` logs
in an account with the Permissions the test names.

### Object store tests

They run against Garage, with the bucket and keys of `compose.test.yaml`. To run them against another service, set all
of these, or the tests stop and name what is missing:

    ALTITUDE_TEST_OBJECT_STORE_ENDPOINT
    ALTITUDE_TEST_OBJECT_STORE_REGION
    ALTITUDE_TEST_OBJECT_STORE_BUCKET
    ALTITUDE_TEST_OBJECT_STORE_ACCESS_KEY
    ALTITUDE_TEST_OBJECT_STORE_SECRET_KEY

### Scene models

The test instances have the Scene models (DINOv2, SigLIP 2) switched off: an import runs no model pass, which would
take about 0.75 s an image, and stores no Scene embedding. A suite whose subject is the embeddings turns the models on
for all its tests (`override def usesSceneModels = true`, `usesDescribeModel = true`), or for one test
(`withSceneModels { ... }`, `withDescribeModel { ... }`). The Scene answers are cached by the image's pixels, so an
image imported test after test is embedded once.

### On every system

The unit, SQLite and PostgreSQL suites and the JS tests also run on Linux, macOS and Windows, in the jars workflow
(`.github/workflows/jars.yml`). On a pull request, macOS runs the JS tests alone, and only Linux x86-64 runs the
PostgreSQL suite: run the suites on a Mac before you merge. What a test must do for that is in **Tests on every system**
(`docs/testing-patterns.md`).

### Checks

`make check` runs the suites in `scripts/checks/`, which read the sources and the documents and need no build. They hold
the rules of the guides that a script can check: links and sizes of the guides, markup of the templates, comments of the
tests, the frozen schema, values repeated on the client, and the hooks of Claude Code. The pre-commit hook and the
Checks workflow (`.github/workflows/checks.yml`) run them too.

## Writing a test

The comment that opens every test is described in [altitude/AGENTS.md](altitude/AGENTS.md), under **Tests**. The rules for
a Scala test, what it starts from and recipes are in [docs/testing-patterns.md](docs/testing-patterns.md): raw SQL,
fixtures and media, accounts and Permissions, controller requests, Settings, concurrency, failure injection and log
capture. Those for a JS test are in [scripts/test-js/README.md](scripts/test-js/README.md).
