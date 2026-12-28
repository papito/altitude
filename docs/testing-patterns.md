# Testing patterns

The rules for a Scala test, and the helpers and traps that are easy to miss. [README-TESTING.md](../README-TESTING.md)
tells how to run the tests and how the bundles work, [altitude/AGENTS.md](../altitude/AGENTS.md) describes the comment
that opens every test, and [scripts/test-js/README.md](../scripts/test-js/README.md) is the guide for JS tests.

Unless a recipe says otherwise, the helpers belong to `IntegrationTestCore`, the fixtures to `TestContext`
(`testContext` in a test), and the shared utilities to `IntegrationTestUtil`, in `altitude/test/src/altitude/test/`. A
helper's Scaladoc tells what it does and takes. This guide tells which one to reach for.

## Do

- **Make an integration test pass on both engines as it is.** Where they differ it asks `testApp.dataSourceType`. A test
  that means something on one engine alone says so with `assume`, which marks it canceled on the other, not passed.
- **Write a unit or SQLite test for Linux, macOS and Windows** (**Tests on every system**). Only the Native jars
  workflow runs all three.
- **Share the bundle's database.** It keeps the rows of every test before yours. Make your own Library and accounts,
  give a Library that you name a random suffix, and never assert on a count over the whole instance.
- **Put back what outlives the test, in a `finally`**: a Setting, a Library override, a trigger, the file store, the
  JVM's time zone or locale. The helpers below do it or answer the cleanup to call.
- **See a concurrency test fail without the fix, on PostgreSQL** (`make test-focused-psql`), with a deadlock or a writer
  that waited where it must not. SQLite has one write connection, so its writers never truly overlap and the bug can
  pass there. A test that still passes without the fix proves nothing: rework its interleaving.
- **Wait with `Eventually`, never with `Thread.sleep`, and give every wait an end** (`joined`, `holdUntil`). The test
  database has no `lock_timeout`, so a thread stuck on a lock would hang the bundle. Only a check that a thing does not
  happen sleeps, since nothing signals that: long enough for it to have happened, with a comment that says why.
- **Tag `SkipCi` a test that seeds a library's worth of rows, runs a model many times over, binds tens of thousands of
  IDs or waits out a long time limit.** Run it yourself after a change that it covers, since the workflow skips it.
- **Use `insertAsset` for a fixture**, and the much slower `persistAsset` only where the test reads a file, a Preview or
  a measurement that it does not set itself (**Creating assets**).
- **Leave the Scene models off** unless the embeddings are the test's subject (**Scene models in tests**).
- **Put a read that only tests need into `TestContext`**, never into a service.
- **Never name Garage's address or keys**: the Object store bundle also runs against other services, whose bucket keeps
  what a test leaves. `OnObjectStore` gives a suite the Library, and empties it.
- **Capture log lines with `LoggedLine`**, not with a logger set up by hand (**Logs**).
- **Search for a helper before you write one**: `TestContext`, `IntegrationTestCore` and the traits. Keep a new one
  private to its suite. Move it up only when a second suite needs it: to the feature's trait, or to
  `IntegrationTestCore` or `TestContext` when a second feature does. Give it a Scaladoc then.
- **Add to this guide only what earns a place** (**What earns a place here**). A new helper adds nothing here by
  default.

## Test Structure

An integration test extends `IntegrationTestCore`, a controller test `ControllerTestCore`, and a unit test
`AnyFunSuite with TestFocus`. A test of a start or a stop builds an instance of its own with
`TestAltitudeApp.build(dbEngine)`.

**An integration test starts from** one Library and one account, which are the context's, an instance that is not set up
yet, an empty data directory, and the Settings as the test before left them. The account is a User with no grant, but
the test's thread holds every Permission, as an Admin's request does.

**Traits to mix in.** Their Scaladocs list the helpers:

| Trait | For a suite about |
|---|---|
| `ServerDirectories` | directories on the server. `WatchedDirectories` and `ExternalDirectories` add the scans of Watch folders and External folders |
| `WholeSearches` | an operation on a whole search (`LibrarySearchService.onMatching`): a `NarrowedSearch`, and its `run`, which checks what holds for any operation |
| `SearchPlans` | the index that a statement reads |
| `BurstFrames` | Sequences: frames that are alike |

### Tests on every system

- Get a resource's path from `TestResources.importFile(relPath)`, never from its URL's `getPath`.
- Compare paths as text joined with `/`, or as real paths: macOS' temp folder is under `/var`, which is a link.
- Build an absolute path from the file system's root, never from a literal `/`.
- Expect `System.lineSeparator` at the end of a log line.
- Where the behavior cannot be proven without POSIX permissions or a directory that has a size, `assume` them before the
  `try` whose `finally` undoes what the test set, since on Windows that `finally` would fail itself.
- Root reads and writes whatever the permissions say. A test of a file that the server may not read asks
  `unreadableFiles` or runs in `withPermissions` (`ServerDirectories`). One of a directory that it may not write checks
  `Files.isWritable` after the change, since `withPermissions` cancels a test whose paths can still be read.
- Call a helper that cancels (`IntegrationTestUtil.symbolicLink`, `secondPathOf`, `withPermissions`) before `intercept`
  or `refusal`, never inside: they catch the cancel and report a failure.

## The database

`query(sql, values*)` and `update(sql, values*)` run raw SQL on the connection of the current transaction, so they go
inside `testApp.txManager.asReadOnly` or `withTransaction`.

| To show | Use |
|---|---|
| That nothing of a Library changed | `testContext.rowsOf(library)` before and after: every row of every table that belongs to it |
| Which index a statement reads | `planOf(statement)` or `lookupPlanOf(sql, values)` of `SearchPlans`, run in `atScale(seed)(read)`: over a test's handful of rows the planner's choice means nothing. Such a test is tagged `SkipCi` |
| That an operation's statements do not grow with its assets, or that it reads no table | `StatementCall.during(f)`, inside the transaction that `f` runs in. `RequestContext.readQueryCount` counts the reads alone |
| A list's order | `TestContext.NATURAL_NAMES`, names in the natural order |

## Fixtures

### Creating assets

`insertAsset()` stores an asset that is indexed and complete, with no file, Preview, faces, Image quality, hash or Scene
embedding. `persistAsset()` imports a random image through the whole pipeline. A fixture is sorted from the start unless
`isTriaged` is set. `makeAsset` builds one without storing it:

```scala
val named = testContext.insertAsset(testContext.makeAsset(filename = "beach.jpg"))
```

A test that depends on a measured value (a date, coordinates, Image quality, a Sequence) sets it with one of
`TestContext`'s `setAsset…` helpers. `insertAsset` leaves none, and `persistAsset` has whatever its random image gave.

### People and faces

`addTestFacesAndAssets` gives new assets random Faces of persisted people. A test that needs control over how alike two
Faces are gives `addTestFace` known embeddings: `TestContext.unitVector(seed)` is about a cosine distance of 1 from
another seed's, and `TestContext.between(a, b, parts)` mixes two, nearer `a` the more `parts`.

### Scene models in tests

Fixture imports store no Scene embedding, so Sequence matching uses the perceptual hash. `withSceneModels { ... }` turns
the real models on for one test, and an override of `usesSceneModels` for a suite. `withDescribeModel` and
`usesDescribeModel` do the same for the Describe model.

A test of a ranking or a threshold needs no model. `TestContext.atCosine(embedding, cosine, seed)` is a Scene embedding
at exactly `cosine` to another, which places an asset just inside or just outside.

### Real images and synthesized ones

The files under `altitude/test/resources/import/` are imported as they are, by
`IntegrationTestUtil.getImportAsset("images/exif/gps-north-east.jpg")`. Make other media at test time, so that no binary
is added to git:

- `IntegrationTestUtil.generateRandomImagBytesBgr(dimensions)`: a random PNG. Two of one size in pixels have one size in
  bytes, so a test in which files are told apart by size gives them different dimensions.
- `TestVideos`: MP4 clips of stills.
- `TestRawFiles`: raw files in every `RawFormat`, with the tags and JPEGs that a test needs.
- `BurstFrames.frame(n)`: near-duplicates of one image, with different checksums and near hashes.

### Directories on the server

A suite over `ServerDirectories` gets fresh directories from `directory()`, and every test acts as an Admin.
`contentsOf(dir)` before and after shows whether anything wrote to a directory. `aged(dir)` sets it all back an hour
first, so that any write shows.

- A scan reads a file only once it has rested, so it takes two scans to import one: `scanTwice`.
- What cannot be had on every test machine, or not in time, has a stand-in: a directory that hangs (`hangingAt`), a
  second path to one (`secondPathOf`), a volume of its own (`testContext.noteVolume`), the system's watch
  (`StandInWatch`), time that passes (`letDaysPass`, `testContext.letExternalFilesRest`), External assets with no scan
  (`testContext.importExternal`), a confirmed Purge now (`confirmedPurge`). A service that the test builds can also
  override what the app gives it, such as `realPaths` or `listings`.
- Give a file that a test deletes, or rewrites with another picture, some neighbours. Where more than half of an
  External folder's files are lost so, their assets stay as they are and it goes on a Removal hold (**Files that moved,
  changed or are gone**, `docs/external-folders.md`).
- Leave waiting for the system's own watch to `TreeWatchTests`, whose subject that is.

## Accounts and Permissions

- More accounts and Libraries are made with `persistUser`, `persistAdmin` and `persistRepository`. A Library grants
  nobody until `testContext.grant` does.
- The services act as the context account in the context Library, whatever the test made last. Switch them with
  `switchContextUser` and `switchContextRepo`.
- A test of a rule that reads Permissions narrows them around the call, since the test's thread holds every one:
  `RequestContext.permissions.withValue(Permissions.of(Permission.Recycle)) { ... }`.

## Controller tests

A controller test starts from an emptied database with the Settings seeded, an instance that is set up, and no Library
or account. It builds its fixtures through its own instance, never over HTTP, logs in with `login()`, and makes its
requests to the server that `withServer(App) { host => ... }` starts, with `cookies = testContext.cookies`.
`FolderControllerTests` is a short example to copy.

- The fixtures act with every Permission, the requests with those of the account that is logged in. `login()` grants a
  User every Permission in the first Library when it has no grant there. A test that wants fewer grants them first, or
  uses `loginAs(accountType, permissions)`, which makes the account and its Library.
- The server has an instance of its own, `App.altitude`, with its own snapshot of the Settings and its own
  `serverFileStores`. A save through `testApp.settings` does not reach it: use `App.altitude.settings.save` or
  `saveOverrides`. Nothing needs putting back.
- A request expected to fail passes `check = false`, or `requests` throws on a status of 400 and up. A redirect is
  checked with `maxRedirects = 0`.
- `Markup` reads rendered HTML: the text a reader sees (`plain`), the hidden fields, a select's options.

## Settings in a test

`withSetting(name, value) { ... }` saves the default back afterwards. A Library override outlives the test too: revert it
with `saveOverrides(Map(name -> None))`, or call `deleteOverrides()` from `afterEach`. A unit test builds its Settings
with `TestSettings`. `IntegrationTestUtil.withJvmTimeZone` and `withDefaultLocale` change the JVM's default zone and
locale for a block.

## Concurrency

### Two writers at once

`contend(first, second)` runs each on a thread of its own, in its own transaction, and holds `first`'s transaction open
until `second` waits on it. The test then checks what both left. A second that also writes files opens its transactions
itself: `contendOutside(first)(second)`.

A thread inherits neither the request's context nor the transaction (**Thread handoffs**, `docs/concurrency.md`).
`onAnotherThread(f)` starts one that acts as the test's account, in its Library, with its Permissions, and a test that
starts a thread itself wraps the work in `underThisContext(f)`. `onAnotherThread` answers the thread and what `f` threw,
which the test rethrows after the join, or the failure is lost:

```scala
val (thread, failure) = onAnotherThread(testApp.service.library.recycleAssets(Set(asset.persistedId)))
joined(thread)
failure.get.foreach(throw _)
```

A transaction that a test holds open waits with `holdUntil(release)`, which fails the holder when the release never
comes: one that let go by itself would commit, and the test would pass without the interleaving it names.

### Lock-order tests

A deadlock needs three writers, or a writer stopped in the middle of a statement, which `contend` cannot set up. These
helpers are PostgreSQL's, so each test `assume`s it. The test belongs to the suite of the service that locks, and its
order is in **Lock order** (`docs/concurrency.md`).

| To set up | Use |
|---|---|
| Several writers that wait in turn on one holder | `whileHolding(first)(writers*)` |
| The same, where the holder is met by work on threads that the test does not start (a scan, a pipeline stage) | `workWhileHolding(first)(work)(meanwhile*)` |
| Any other wait on a holder | `backendsWaitingOn(holderPid)`, with the holder's `backendPid()`. Never count all the waiting backends: another test's leftovers can be among them |
| A multi-row insert stopped between two rows | `pausingInserts` |
| Two rows of `asset` that two scans meet in opposite orders | `assetsOutOfIdOrder` |
| Operations on a whole search that wait for the tree's turn | `whileTheTreeIsHeld` of `WholeSearches` |

```scala
whileHolding(query("SELECT id FROM person WHERE id = ? FOR UPDATE", t.persistedId): Unit)(
  () => testApp.service.purge.deletePurgedAsset(asset.persistedId),
  ends(testApp.service.person.merge(dest = d, source = s): Unit)
)
```

- Every writer of `whileHolding` must wait on a lock before the next one starts, or the test fails, so the interleaving
  is the one that its comment names. Wrap a writer that the fix lets through in `ends(…)`: it must end before the
  holder lets go, where without the fix it would wait. The first writer always waits.
- To show the deadlock of a row written twice (**A transaction writes a row once**, `docs/concurrency.md`), hold a row
  that the transaction waits for between its two writes, and have a writer of a row that the first one's keys name wait
  behind it.

## Making things fail

| To have | Use |
|---|---|
| A row whose `DELETE`, `UPDATE` or `INSERT` the database rejects | `refuse(event, table, rowId)`, which answers the cleanup that lifts it. Use one at a time, as its trigger has one name. On PostgreSQL it can fail the first statement alone, as a deadlock's victim does (`sqlState`, `once`), so that a transaction run again gets through |
| A file store that fails | `breakFileStore(repository)`, and `restoreFileStore(repository)` to put it back |
| An Object store that is out | `fileStores`, a `SwitchableFileStores`, or a controller test's `serverFileStores` |
| A stored file that cannot be deleted | `testContext.whileUndeletable(files*)`, which works on every system and for root |
| An outside HTTP service | A local stub, as tests rarely mock. `NominatimStub` is the geocoder's. Stop it in a `finally` |
| A crash, an exit, or a start under other environment variables | `ChildJvm.run(mainClass, arguments, environment)`, a second JVM. Give a start that may succeed a data folder of its own (`ChildJvm.prodOver`) |

## Logs

The tests log nothing of the application's. `LoggedLine.during(f)` runs `f` and answers the lines written meanwhile, on
any thread. `LoggedLine.capturing` reads them as they come, for a test that waits on one. Both capture DEBUG and above,
also from the loggers that `logback-test.xml` pins to a level of their own, which a logger set up by hand misses.
`LoggedLine.tracedDuring` has the TRACE lines too, as for a check that no line holds a password hash.

## What earns a place here

A helper's Scaladoc tells what it does, what it takes and why. This guide gets an entry only when all three hold:

1. The neighbouring tests and the Scaladoc do not show it: an author would miss the helper, or use it wrongly.
2. Getting it wrong costs: a test that passes falsely, hangs, flakes, runs slow or fails on another system.
3. Suites of more than one feature need it. What one feature's suites need goes in its trait's Scaladoc or in the
   feature's guide.

Never add how ScalaTest, Node's runner or another library works, a helper's parameters, a row for each helper of a
family, or a code sample of what a signature or a named test shows. An entry is one line by default: when to reach for
the helper, and its name. Delete an entry in the change that removes its helper or its trap.

When this guide or `scripts/test-js/README.md` is over its size limit, cut an entry that fails the test before you add
one.
