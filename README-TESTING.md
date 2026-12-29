# Testing Altitude #

The commands are in [altitude/AGENTS.md](altitude/AGENTS.md), under **Build & Test Commands**. The rules for writing a
test are in [docs/testing-patterns.md](docs/testing-patterns.md) and [scripts/test-js/README.md](scripts/test-js/README.md).

## Running

* The first run downloads the model files (around 2GB) ([Models](README.md#models)).
* `make test` gives each bundle its own folder, `out/altitude/test/testOnly.dest/<bundle class>/`: the output is
  `worker-0.log` there, the sandbox `worker-0/sandbox`. The merged report is `testOnly.dest/test-report.xml`.
* A name filter (`-z`) does not reach the tests inside a bundle. To run one test, tag it `Focused`.
* The tests log nothing of the application's. To see a logger's lines, raise its level in
  `altitude/test/resources/logback-test.xml`.
* A pull request runs no Scala suite on macOS, and the PostgreSQL suite on Linux x86-64 only: run the suites on a Mac
  before you merge.

## Suites

* Add a new suite to its list in `altitude/test/src/altitude/core/suites/` (`AllIntegrationTestSuites`,
  `AllControllerTestSuites`, `AllUnitTestSuites`, or `ObjectStoreSuiteBundle` itself), or it never runs.
* Annotate it `@DoNotDiscover`, or it runs twice: once in its bundle and once on its own.
* Tag `Flaky` a test that does not pass every time or on every system and is not fixed yet, with a comment that says
  why. Only `make test-flaky` and the focused targets run it.

## The Postgres test databases

Each checkout has its own database, `altitude-test-<folder>-<hash of the path>`, so worktrees can run the tests at the
same time. Two runs in one checkout break each other. A run creates the database anew and leaves it afterwards, and it
stays when the worktree is deleted. To list the databases, and to drop one:

    docker exec altitude-core-postgres-test psql -U altitude-test -l
    docker exec altitude-core-postgres-test dropdb -U altitude-test <name>

## Another Object store

The Object store tests run against Garage. To run them against another service, set every
`ALTITUDE_TEST_OBJECT_STORE_*` variable that `TestObjectStore` names.
