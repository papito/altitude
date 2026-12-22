# Controller tests: serve on a free port

## Goals

`ControllerTestCore.withServer` serves the app under test on the fixed port 8081. Two Controller bundles running at once
on one machine collide: on 2026-12-19, a run in one worktree had four `IndexControllerTests` fail with
`java.net.BindException: Address already in use`, because another worktree's tests held the port. Rerun alone, they
passed.

Let any number of Controller runs share a machine, from worktrees or a second checkout.

## The change

- Start the Undertow server on port 0, so the system picks a free port, and hand `f` the address it bound. Undertow
  reports the bound address in `server.getListenerInfo`.
- Check no other test or helper assumes 8081: a search of `altitude/test/` and the docs for the number.
- Say in `withServer`'s comment why the port is not fixed.

## Tests

The Controller bundle passing is the test. Prove the change by running two Controller bundles at once from two worktrees,
each with its own Mill output folder; both must pass.

## What to deliver

The change and its comment, in one commit.

## Out of scope

The PostgreSQL test database on port 5433, which every worktree shares and each run's `TestDatabase.reset` empties. That
needs a database per run or a lock across runs, and is a larger change.
