# Testing patterns

Rules for a Scala test. Running, tags and bundles (a new suite goes on its list in `core/suites/`, or it never runs):
[README-TESTING.md](../README-TESTING.md). The comment that opens every test:
[altitude/AGENTS.md](../altitude/AGENTS.md). JS tests: [scripts/test-js/README.md](../scripts/test-js/README.md).

## Do

- **Integration tests run on SQLite and PostgreSQL unchanged.** Branch on `testApp.dataSourceType` where they differ. A
  test for one engine alone uses `assume`, which marks it canceled on the other, not passed.
- **Unit, SQLite and PostgreSQL tests must pass on Linux, macOS and Windows** (**Tests on every system**). Only the
  Native jars workflow runs all three.
- **An integration bundle's database keeps every earlier test's rows.** Use your own Library and accounts, give a
  Library that you name a random suffix, and never assert on an instance-wide count.
- **Restore in a `finally` whatever outlives the test**: a Setting (`withSetting`), a Library override
  (`saveOverrides(Map(name -> None))`, or `deleteOverrides()` in `afterEach`), a trigger, the file store, the JVM's time
  zone (`IntegrationTestUtil.withJvmTimeZone`) or locale (`withDefaultLocale`).
- **See a concurrency test fail without the fix on PostgreSQL** (`make test-focused-psql`): a deadlock, or a writer that
  waited where it must not. SQLite's one write connection can hide the bug. If the test passes without the fix, rework
  the interleaving.
- **Wait with `Eventually`, never `Thread.sleep`, and bound every wait** (`joined`, `holdUntil`): the test database has
  no `lock_timeout`, so a stuck thread hangs the bundle. Only a check that something does not happen sleeps, long enough
  for it to have happened, with a comment that says why.
- **Tag `SkipCi`** a test that seeds a library's worth of rows, runs a model many times, binds tens of thousands of IDs
  or waits out a long time limit. The jars workflow skips it, so run it yourself after a change that it covers.
- **Use `insertAsset` for a fixture**: indexed and complete, with no file, Preview, faces, Image quality, hash or Scene
  embedding. The much slower `persistAsset` (a random image through the whole import) is for a test that reads a file, a
  Preview or a measurement that it does not set itself.
- **Leave the Scene models off** unless embeddings are the subject (**Scene models in tests**).
- **Put a read that only tests need into `TestContext`**, never into a service.
- **Never name Garage's address or keys**: the Object store bundle also runs against other services, whose bucket keeps
  what a test leaves. Mix in `OnObjectStore`, which gives each test a Library there and empties it.
- **Capture log lines with `LoggedLine`** (`during`; `capturing` to wait on one; `tracedDuring` has TRACE too). A logger
  set up by hand misses the loggers that `logback-test.xml` pins to a level.
- **Search `TestContext`, `IntegrationTestCore` and the traits before you write a helper.** Keep a new one private to
  its suite. When a second suite needs it, move it to the feature's trait; when a second feature does, to
  `IntegrationTestCore` or `TestContext`. Give it a Scaladoc then.

## Integration tests

- Each starts with the context Library and account (a User with no grant, though the test's thread holds every
  Permission), an instance not yet set up, an empty data directory, and the Settings as the test before left them.
- Services act as the context account in the context Library, whatever the test made last. Switch with
  `switchContextUser` and `switchContextRepo`.
- A Library made with `persistRepository` grants nobody until `testContext.grant`.
- To test a Permission rule, narrow the thread's Permissions around the call:
  `RequestContext.permissions.withValue(Permissions.of(Permission.Recycle)) { ... }`.
- For an operation on a whole search, `NarrowedSearch.run` (`WholeSearches`) checks what holds for any such operation.

## Tests on every system

- Get a resource's path from `TestResources.importFile(relPath)`, never from its URL's `getPath`.
- Compare paths as text joined with `/`, or as real paths (macOS' temp folder is under the link `/var`).
- Build an absolute path from the file system's root, never from a literal `/`.
- Expect `System.lineSeparator` at the end of a log line.
- A test that needs POSIX permissions or a directory that has a size must `assume` them before the `try` whose `finally`
  undoes the setup. Otherwise the `finally` itself fails on Windows.
- Root ignores permissions. For a file the server may not read, use `unreadableFiles` or `withPermissions`
  (`ServerDirectories`). For a directory it may not write, check `Files.isWritable` after the change, since
  `withPermissions` cancels a test whose paths stay readable.
- Call a helper that cancels (`IntegrationTestUtil.symbolicLink`, `secondPathOf`, `withPermissions`) before `intercept`
  or `refusal`, never inside: they turn the cancel into a failure.

## The database

`query` and `update` run raw SQL on the current transaction's connection: call them inside
`testApp.txManager.asReadOnly` or `withTransaction`.

| To show | Use |
|---|---|
| Nothing of a Library changed | `testContext.rowsOf(library)` before and after |
| Which index a statement reads | `planOf` or `lookupPlanOf` (`SearchPlans`) inside `atScale(seed)(read)`, since over a few rows the planner's choice means nothing. Tag it `SkipCi` |
| Statements do not grow with the assets, or read no table | `StatementCall.during(f)`, inside the transaction that `f` runs in. `RequestContext.readQueryCount` counts reads only |
| A list's order | `TestContext.NATURAL_NAMES` |

## Fixtures

- Set a measured value that the test depends on (date, coordinates, Image quality, Sequence) with `TestContext`'s
  `setAsset…` helpers.
- Import a file under `altitude/test/resources/import/` with `IntegrationTestUtil.getImportAsset(relPath)`. Make other
  media at test time, so that no binary is added to git:
  - `IntegrationTestUtil.generateRandomImagBytesBgr(dimensions)`: a random PNG. Equal dimensions give equal byte sizes,
    so vary them where size tells files apart.
  - `TestVideos` (MP4 clips), `TestRawFiles` (every `RawFormat`), `BurstFrames.frame(n)` (near-duplicates with different
    checksums and near hashes).

## People and faces

`addTestFacesAndAssets` gives new assets random Faces. To control how alike Faces are, give `addTestFace` the embeddings
`TestContext.unitVector(seed)` (about cosine distance 1 between seeds) and `between(a, b, parts)` (nearer `a` the more
`parts`).

## Scene models in tests

- Fixture imports store no Scene embedding, so Sequence matching uses the perceptual hash.
- Turn the real models on with `withSceneModels { ... }` or `withDescribeModel` for one test, and by overriding
  `usesSceneModels` or `usesDescribeModel` for a suite.
- A ranking or threshold test needs no model: `TestContext.atCosine(embedding, cosine, seed)` is a Scene embedding at
  exactly that cosine to another.

## Directories on the server

- `ServerDirectories` (and `WatchedDirectories`, `ExternalDirectories`, which add scans) gives fresh directories from
  `directory()`, and every test acts as an Admin.
- To show that nothing wrote to a directory, compare `contentsOf(dir)`; call `aged(dir)` first, so that any write shows.
- A scan reads a file only once it has rested: `scanTwice` imports one.
- Stand-ins for what a test machine cannot do, or not in time: `hangingAt`, `secondPathOf`, `testContext.noteVolume`,
  `letDaysPass`, `testContext.letExternalFilesRest`, `testContext.importExternal` (External assets with no scan),
  `confirmedPurge`, and `StandInWatch` for the system's watch (only `TreeWatchTests` waits on the real one). A service
  that the test builds can override `realPaths` or `listings`.
- Give a file that you delete, or rewrite with another picture, some neighbors: with more than half of an External
  folder's files lost, it goes on a Removal hold (**Files that moved, changed or are gone**,
  `docs/external-folders.md`).

## Controller tests

- Each starts with an emptied database, seeded Settings, the instance set up, and no Library or account. Build fixtures
  through the test's instance, never over HTTP. Then `login()`, and send requests to the server that
  `withServer(App) { host => ... }` starts, with `cookies = testContext.cookies`.
- Fixtures act with every Permission, requests with those of the login. `login()` gives a User with no grant in the
  first Library every Permission there. For fewer, grant them first, or use `loginAs(accountType, permissions)`, which
  makes its own account and Library.
- The server is its own instance, `App.altitude`, with its own Settings snapshot and `serverFileStores`. A save through
  `testApp.settings` does not reach it: use `App.altitude.settings.save` or `saveOverrides`. These need no restoring.

## Concurrency

- `contend(first, second)` runs each on its own thread and transaction, and holds `first` open until `second` waits on
  it. Use `contendOutside(first)(second)` when `second` must open its own transactions, as when it also writes files.
- A new thread has no request context or transaction (**Thread handoffs**, `docs/concurrency.md`). Use
  `onAnotherThread(f)` and rethrow the failure it returns after `joined`, or it is lost. A thread you start yourself
  runs `underThisContext(f)`.

### Lock-order tests

`contend` cannot set up a deadlock, which needs three writers, or one stopped mid-statement. The helpers below are
PostgreSQL's, so `assume` it. The test goes in the suite of the service that locks; the order is **Lock order**
(`docs/concurrency.md`).

| To set up | Use |
|---|---|
| Writers that wait in turn on one holder | `whileHolding(first)(writers*)`. Each must wait on a lock before the next starts. The first always waits; wrap a later one that the fix lets through in `ends(…)`: it must end before the holder lets go |
| The same, with work on threads the test does not start (a scan, a pipeline stage) | `workWhileHolding(first)(work)(meanwhile*)` |
| Any other wait | `backendsWaitingOn(holderPid)`, with the holder's `backendPid()`. Never count all waiting backends: other tests' leftovers can be among them |
| A multi-row insert stopped between two rows | `pausingInserts` |
| Two `asset` rows that two scans meet in opposite orders | `assetsOutOfIdOrder` |
| Whole-search operations waiting for the tree's turn | `whileTheTreeIsHeld` (`WholeSearches`) |

To show the deadlock of a row written twice (**A transaction writes a row once**, `docs/concurrency.md`), hold a row
that the transaction waits for between its two writes. Have a writer of a row that the first one's keys name wait behind
it.

## Making things fail

| To have | Use |
|---|---|
| A `DELETE`, `UPDATE` or `INSERT` of a row rejected | `refuse(event, table, rowId)`, which returns the cleanup. One at a time: its trigger has one name. On PostgreSQL, `sqlState` and `once` fail only the first statement, as a deadlock's victim, so a rerun transaction passes |
| A file store that fails | `breakFileStore(repository)`, then `restoreFileStore(repository)` |
| An Object store outage | `fileStores`, or `serverFileStores` in a controller test |
| A stored file that cannot be deleted | `testContext.whileUndeletable(files*)`: works on every system and as root |
| An outside HTTP service | A local stub, stopped in a `finally`. The geocoder's is `NominatimStub` |
| A crash, an exit, or other environment variables | `ChildJvm.run(mainClass, arguments, environment)`. A start that may succeed gets its own data folder (`ChildJvm.prodOver`) |

## What earns a place here

Add an entry only when all three hold:

1. The neighbouring tests and the helper's Scaladoc do not show it.
2. Getting it wrong costs: a test that passes falsely, hangs, flakes, runs slow or fails on another system.
3. Suites of more than one feature need it. Otherwise it goes in the trait's Scaladoc or the feature's guide.

Keep it to one line: when to reach for the helper, and its name. No library behavior, parameters, row per helper of a
family, or code sample. Delete it with its helper or trap. Over the size limit, here or in `scripts/test-js/README.md`,
cut an entry that fails this test before you add one.
