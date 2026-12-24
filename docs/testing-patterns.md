# Testing patterns

The rules for a Scala test, what it starts from, and the helpers and traps that are easy to miss. Read it before you
write or change one. [README-TESTING.md](../README-TESTING.md) tells how to run the tests, how the bundles
work, and that a new suite joins its bundle's list or never runs. The comment that opens every test is described in
[altitude/AGENTS.md](../altitude/AGENTS.md). A JS test has its own guide,
[scripts/test-js/README.md](../scripts/test-js/README.md).

Unless a recipe says otherwise, the helpers belong to `IntegrationTestCore`, so an integration test has them. The
fixtures are `TestContext`'s (`testContext` in a test), and the shared utilities `IntegrationTestUtil`'s, in
`altitude/test/src/altitude/test/`. A helper's Scaladoc tells what it does and takes. This guide tells which one to
reach for.

## Do

- **Make an integration test pass on both engines as it is.** It runs on SQLite and on PostgreSQL. Where they differ it
  asks which one it is on (**Code that differs between the databases**).
- **Write a unit or SQLite test for Linux, macOS and Windows** (**Tests on every system**). Only the Native jars
  workflow tests all three platforms, during manual runs and releases.
- **Share the bundle's database.** It keeps the rows of every test before yours. Make your own Library and accounts,
  give a Library that you name a random suffix, and never assert on a count over the whole instance.
- **Put back what outlives the test, in a `finally`**: a Setting, a trigger, the file store, the JVM's time zone or
  locale. The helpers below do it or answer the cleanup to call.
- **See a concurrency test fail without the fix, on PostgreSQL** (`make test-focused-psql`). SQLite has one write
  connection, so its writers never truly overlap and the bug can pass there.
- **Wait with `Eventually`, never with `Thread.sleep`, and give every wait an end** (`joined`, `holdUntil`). The test
  database has no `lock_timeout`, so a thread stuck on a lock would hang the bundle. Only a check that a thing does not
  happen sleeps, since nothing signals that: long enough for it to have happened, with a comment that says why.
- **Tag `Slow` a test that seeds a library's worth of rows, runs a model many times over, binds tens of thousands of
  IDs or waits out a long time limit.** The tag is `org.scalatest.tagobjects.Slow`; `org.scalatest.tags.Slow` is an
  annotation for a whole suite.
- **Run `make test-with-slow` only when the user asks for it.** To check a `Slow` test that you changed, tag it
  `Focused` too and run `make test-focused-sqlite` or `make test-focused-psql`. Take `Focused` off again when you are
  done.
- **Use `insertAsset` for a fixture**, and `persistAsset` only where the test reads a file, a Preview or a measurement
  that it does not set itself (**Creating assets**).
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
`AnyFunSuite with TestFocus`.

**What an integration test starts from** (`IntegrationTestCore.beforeEach`):

- One Library and one account, which are the context's. The account is a User with no grant, but the test's thread holds
  every Permission, as an Admin's request does.
- An instance that is not set up yet, in the database and in memory, and an empty data directory.
- The Settings as the test before left them, and every row that the tests before wrote.

**What a controller test starts from** (`ControllerTestCore.beforeEach`): an emptied database with the Settings seeded,
an instance that is set up, and no Library or account. **Controller tests** has the rest.

**An instance of the test's own**, as a test of a start or a stop needs, is built by `TestAltitudeApp.build(dbEngine)`
and never by `new Altitude`, which opens the real models.

**Traits to mix in.** Their Scaladocs list the helpers:

| Trait | For a suite about |
|---|---|
| `ServerDirectories` | directories on the server. `WatchedDirectories` and `ExternalDirectories` add the scans of Watch folders and External folders |
| `WholeSearches` | an operation on a whole search (`LibraryService.onMatching`): a `NarrowedSearch`, and its `run`, which checks what holds for any operation |
| `SearchPlans` | the index that a statement reads |
| `BurstFrames` | Sequences: frames that are alike |

### Tests on every system

- Get a resource's path from `TestResources.importFile(relPath)`, or from its URL's URI (`Path.of(url.toURI)`). The
  URL's `getPath` is `/D:/…` on Windows and keeps a space as `%20`.
- Compare paths as text joined with `/`, or as real paths: macOS' temp folder is under `/var`, which is a link.
- Build an absolute path from the file system's root, never from a literal `/`.
- Expect `System.lineSeparator` at the end of a log line.
- Where the behavior cannot be proven without POSIX permissions or a directory that has a size, `assume` them before the
  `try` whose `finally` undoes what the test set, since on Windows that `finally` would fail itself. Where only some
  assertions need them, skip those alone with an `if` (`TempFolderTests`).
- Root reads and writes whatever the permissions say. A test of a file that the server may not read asks
  `unreadableFiles` or runs in `withPermissions` (`ServerDirectories`). One of a directory that it may not write checks
  `Files.isWritable` after the change, since `withPermissions` cancels a test whose paths can still be read.
- Make a symbolic link with `IntegrationTestUtil.symbolicLink`. It cancels the test where the system makes none, as
  Windows does without the privilege.
- Call a helper that cancels (`symbolicLink`, `secondPathOf`, `withPermissions`) before `intercept` or `refusal`, never
  inside: they catch the cancel and report a failure.

## Assertions

`testContext.rowsOf(library)` reads every row of every table that belongs to a Library. Two equal reads mean that
nothing of the Library changed in between:

```scala
val before = testContext.rowsOf(other)
testApp.service.library.recycleAssets(Set(asset.persistedId))
testContext.rowsOf(other) shouldBe before
```

`TestContext.NATURAL_NAMES` is a list of names in the natural order, for a test of a list's order.

## The database

`query(sql, values*)` answers the raw JDBC rows, each a map of column to value, and `update(sql, values*)` writes. Both
run on the connection of the current transaction, so they go inside one:

```scala
val row = testApp.txManager.asReadOnly {
  query("SELECT name FROM person WHERE id = ?", person.persistedId).head
}
testApp.txManager.withTransaction {
  update("UPDATE account SET is_active = ? WHERE id = ?", false, account.persistedId)
}
```

| To show | Use |
|---|---|
| Which index a statement reads | `planOf(statement)` or `lookupPlanOf(sql, values)` of `SearchPlans`, run in `atScale(seed)(read)`: over a test's handful of rows every index costs the same, so the planner's choice means nothing. Such a test is tagged `Slow` |
| That an operation's statements do not grow with its assets, or that it reads no table | `StatementCall.during(f)`, inside the transaction that `f` runs in. `RequestContext.readQueryCount` counts the reads alone |

### Code that differs between the databases

A test asks `testApp.dataSourceType` which engine it is on. One that means something on one engine alone says so with
`assume`, which marks it canceled on the other, not passed:

```scala
assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
```

## Fixtures

### Creating assets

| Helper | What it makes |
|---|---|
| `insertAsset()` | An asset that is stored, indexed and complete, with no file, Preview, faces, Image quality, hash or Scene embedding |
| `insertAssetIn(folder)`, `insertAssetAt(location)` | The same, in a folder or a Location |
| `persistAsset()` | An import of a random image through the whole pipeline. Much slower |

`makeAsset` builds an asset without storing it, for `insertAsset` or a service call. It and `persistAsset` take the
Library, the account, a folder, metadata, `isTriaged` and `isRecycled`; `makeAsset` also a `filename` and a capture
date. A fixture is sorted from the start unless `isTriaged` is set:

```scala
val triaged = testContext.persistAsset(isTriaged = true)
val named = testContext.insertAsset(testContext.makeAsset(filename = "beach.jpg"))
```

A test that depends on a measured value sets it with one of `TestContext`'s `setAsset…` helpers: the dates, the
coordinates, the media type, the Image quality, the Histogram, a Sequence. `insertAsset` leaves none, and `persistAsset`
has whatever its random image gave.

### People and faces

`testContext.addTestFacesAndAssets(people, assetCount)` imports so many assets and gives each a Face of every person.
The people must be persisted first. The Faces are no real ones: their boxes, embeddings and images are random, but
valid.

A recognition test that needs control over how alike two Faces are gives them known embeddings.
`TestContext.unitVector(seed)` is a reproducible one, about a cosine distance of 1 from another seed's, and
`TestContext.between(a, b, parts)` mixes two, nearer `a` the more `parts`:

```scala
val face = testContext.addTestFace(person, asset, TestContext.unitVector(1), sharpness = Some(123.5))
```

### Scene models in tests

Fixture imports store no Scene embedding, so Sequence matching uses the perceptual hash (**Scene models**,
`README-TESTING.md`). `withSceneModels { ... }` turns the real models on for one test, and an override of
`usesSceneModels` for a suite. `withDescribeModel` and `usesDescribeModel` do the same for the Describe model.

A test of a ranking or a threshold needs no model. `TestContext.atCosine(embedding, cosine, seed)` is a Scene embedding
at exactly `cosine` to another, which places an asset just inside or just outside:

```scala
val near = testContext.insertAsset(
  testContext.makeAsset().copy(sceneEmbeddings = SceneEmbeddings(siglip2 = Some(TestContext.atCosine(base, 0.4, seed = 1)))))
```

### Real images and synthesized ones

The files under `altitude/test/resources/import/` are imported as they are, by
`IntegrationTestUtil.getImportAsset("images/exif/gps-north-east.jpg")`: `images/` (`images/exif/` holds the GPS and
orientation cases), `people/` (real faces) and `audio/`.

Make other media at test time, so that no binary is added to git:

- `IntegrationTestUtil.generateRandomImagBytesBgr(dimensions)`: a random PNG. Two of one size in pixels have one size in
  bytes, so a test in which files are told apart by size gives them different dimensions.
- `TestVideos`: MP4 clips of stills, each held for a span (`TestVideos.clip`), and named ones such as `oneFace`,
  `portrait` and `undecodable`.
- `BurstFrames.frame(n)`: one image, shifted and brightened a little more each frame, so the checksums differ and the
  hashes are near.

### Directories on the server

A suite over `ServerDirectories` gets fresh directories from `directory()`, with `image`, `textFile` and `written` to
fill them, and every test acts as an Admin. `contentsOf(dir)` before and after shows whether anything wrote to a
directory; `aged(dir)` sets it all back an hour first, so that any write shows.

- A scan reads a file only once it has rested, so it takes two scans to import one, with the rest let pass in between.
  `scanTwice` of `ExternalDirectories` and `WatchedDirectories` does that.
- Much cannot be had on every test machine, or not in time, and has a stand-in: a directory that hangs (`hangingAt`), a
  second path to one (`secondPathOf`), a volume of its own (`testContext.noteVolume`), the system's watch
  (`StandInWatch`), time that passes (`letDaysPass`, `testContext.letExternalFilesRest`), External assets with no scan
  (`testContext.importExternal`), a confirmed Purge now (`confirmedPurge`). Look through the three traits before you
  write another. A service that the test builds can also override what the app gives it: `realPaths`, `listings`,
  `threads`, `now()`.
- Give a file that a test deletes, or rewrites with another picture, some neighbours. Where more than half of an
  External folder's files are lost so, their assets stay as they are and it goes on a Removal hold (**Files that moved,
  changed or are gone**, `docs/external-folders.md`).
- Leave waiting for the system's own watch to `TreeWatchTests`, whose subject that is.

## Accounts and Permissions

### A second account or Library

More are made with `persistUser` (`persistAdmin()` for an Admin) and `persistRepository`. A Library grants nobody until
`grant` does. The services act as the context account in the context Library, so a test switches them to act as another:

```scala
val other = testContext.persistUser()
val otherLibrary = testContext.persistRepository()
testContext.grant(other, otherLibrary, Permissions.of(Permission.Import))

switchContextUser(other)
switchContextRepo(otherLibrary)
```

With two Libraries in the test, `makeAsset` and `persistAsset` need the `repository` named, and with two accounts the
`user`.

### Narrowing Permissions

A test of a rule that reads Permissions narrows them around the call, since the test's thread holds every one:

```scala
RequestContext.permissions.withValue(Permissions.of(Permission.Recycle)) {
  testApp.service.library.recycleAssets(Set(asset.persistedId))
}
```

## Controller tests

A controller test builds its fixtures through its own instance, never over HTTP, logs in with `login()`, and makes its
requests to a real server that `withServer(App) { host => ... }` starts, with `cookies = testContext.cookies`.
`FolderControllerTests` is a short example to copy.

- The fixtures act with every Permission, the requests with those of the account that is logged in. `login()` grants a
  User every Permission in the first Library when it has no grant there. A test that wants fewer grants them first, or
  uses `loginAs(accountType, permissions)`, which makes the account and its Library.
- The server has an instance of its own, `App.altitude`, with its own snapshot of the Settings. Change one with
  `App.altitude.settings.save(Map(name -> value))`, or override one in the context's Library with `saveOverrides`: a
  save through `testApp` does not reach it. Nothing needs putting back.
- A request expected to fail passes `check = false`, or `requests` throws on a status of 400 and up. A redirect is
  checked with `maxRedirects = 0`, an htmx header with `response.headers.get("hx-redirect")`.
- `Markup` reads rendered HTML: the text a reader sees (`plain`), the hidden fields, a select's options.
- `addExternalFolder(name)` adds an External folder on an empty directory, owned by an Admin whatever account the test
  acts as, and `addExternalAssets(added, count)` puts assets into it.

## Settings in a test

`withSetting(name, value) { ... }` saves a value, runs the block and saves the default back, so the next suite sees the
seeds. A Library override outlives the test too. Revert it with `saveOverrides(Map(name -> None))`, or call
`deleteOverrides()` from `afterEach`.

A unit test builds the Settings that it hands the code with `TestSettings(Map(name -> value))`: its `.server` for code
that takes the Server settings, `TestSettings.library(...)` for code that takes a Library's values. A new Setting joins
`TestSettings.seeds`, which `SettingsServiceTests` compares with the seeded rows.

A new Setting, or a new table that the Settings load reads, stops the PostgreSQL bundle as it starts: its database
keeps the schema and the rows of the run before, and the instance loads the Settings before `TestDatabase.reset`
rebuilds it. Add the row (`INSERT INTO setting … ON CONFLICT DO NOTHING`) or the table to that database once (port
5433), or empty it (`DROP SCHEMA public CASCADE; CREATE SCHEMA public;`); the bundle then rebuilds it.

## Time zone and locale

Code that reads the JVM's default zone or locale is tested under another, which the helper sets back afterwards:
`IntegrationTestUtil.withJvmTimeZone("Asia/Tokyo") { ... }` and `withDefaultLocale(Locale.GERMANY) { ... }`.

## Concurrency

### Two writers at once

`contend(first, second)` runs each on a thread of its own, in its own transaction, and holds `first`'s transaction open
until `second` waits on it: on a row lock on PostgreSQL, on the one write connection on SQLite. The test then checks
what both left:

```scala
val ensured = new ConcurrentLinkedQueue[String]()
def ensure(): Unit = ensured.add(folders.ensurePath(parent.persistedId, Seq("Wedding")).persistedId): Unit

contend(first = ensure(), second = ensure())

ensured.toArray.distinct.length shouldBe 1
```

A second that also writes files opens its transactions itself: `contendOutside(first)(second)`.

A thread inherits neither the request's context nor the transaction (**Thread handoffs**, `docs/concurrency.md`).
`onAnotherThread(f)` starts one that acts as the test's account, in its Library, with its Permissions. A test that
starts a thread itself wraps the work in `underThisContext(f)`. `onAnotherThread` answers the thread and what `f` threw,
which the test rethrows after the join, or the failure is lost:

```scala
val (thread, failure) = onAnotherThread(testApp.service.library.recycleAssets(Set(asset.persistedId)))
joined(thread)
failure.get.foreach(throw _)
```

`joined(thread)` fails the test when the thread still runs after `THREAD_WAIT_SECONDS`. A transaction that a test holds
open waits with `holdUntil(release)`, which fails the holder when the release never comes: one that let go by itself
would commit, and the test would pass without the interleaving it names.

### Lock-order tests

A deadlock needs three writers, or a writer stopped in the middle of a statement, which `contend` cannot set up. These
helpers are PostgreSQL's, so each test `assume`s it. The test belongs to the suite of the service that locks, and its
order is in **Lock order** (`docs/concurrency.md`).

| To set up | Use |
|---|---|
| Several writers that wait in turn on one holder | `whileHolding(first)(writers*)` |
| The same, where the holder is met by work on threads that the test does not start (a scan, a pipeline stage) | `workWhileHolding(first)(work)(meanwhile*)` |
| Any other wait on a holder | `backendsWaitingOn(holderPid)`, with the holder's `backendPid()`. Never count all the waiting backends: another test's leftovers can be among them |

```scala
whileHolding(query("SELECT id FROM person WHERE id = ? FOR UPDATE", t.persistedId): Unit)(
  () => testApp.service.library.deletePurgedAsset(asset.persistedId),
  ends(testApp.service.person.merge(dest = d, source = s): Unit)
)
```

- Every writer of `whileHolding` must wait on a lock before the next one starts, or the test fails, so the interleaving
  is the one that its comment names. Wrap a writer that the fix lets through in `ends(…)`: it must end before the
  holder lets go, where without the fix it would wait. The first writer always waits.
- To show the deadlock of a row written twice (**A transaction writes a row once**, `docs/concurrency.md`), hold a row
  that the transaction waits for between its two writes, and have a writer of a row that the first one's keys name wait
  behind it.
- Narrower set-ups have helpers of their own: a multi-row insert stopped between two rows (`pausingInserts`), two rows
  of `asset` that two scans meet in opposite orders (`assetsOutOfIdOrder`), operations on a whole search that wait for
  the tree's turn (`whileTheTreeIsHeld` of `WholeSearches`).
- **Prove the test**: revert the fix and run it on PostgreSQL. It must fail, with a deadlock or with a writer that
  waited where it must not. If it still passes it proves nothing: rework its interleaving.

## Making things fail

`refuse(event, table, rowId)` has the database reject one row's `DELETE`, `UPDATE` or `INSERT`, and answers the cleanup
that lifts it. Use one at a time, as its trigger has one name. On PostgreSQL it can fail the first statement alone, as
a deadlock's victim does (`sqlState`, `once`), so that a transaction run again gets through:

```scala
val allowDeleting = refuse("DELETE", "import", expired.persistedId)
try {
  intercept[SQLException](testApp.service.imports.prune())
} finally allowDeleting()
```

| To have | Use |
|---|---|
| A file store that fails | `breakFileStore(repository)`, which replaces the Library's `files` directory with a plain file. `restoreFileStore(repository)` puts it back |
| An Object store that is out | `fileStores`, a `SwitchableFileStores`. A controller test's server has its own: `serverFileStores` |
| A stored file that cannot be deleted | `testContext.whileUndeletable(files*)`, which works on every system and for root |
| An outside HTTP service | A local stub, as tests rarely mock. `NominatimStub` is the geocoder's: it answers what the test sets and remembers the request. Stop it in a `finally` |
| A crash, an exit, or a start under other environment variables | `ChildJvm.run(mainClass, arguments, environment)`: a second JVM with the test's classpath, which answers its exit code and its output. Give a start that may succeed a data folder of its own, as `AppStartTests` does |

## Logs

The tests log nothing of the application's, so a test that checks a log line captures it. `LoggedLine.during(f)` runs
`f` and answers the lines written meanwhile, on any thread, with each one's thread, request ID, user, level, logger and
the failure it was logged with.

- `LoggedLine.capturing { lines => ... }` reads the lines as they come, for a test that waits on one.
- Both capture DEBUG and above from every logger under `altitude.core`, with those that `logback-test.xml` pins to a
  level of their own, which a logger set up by hand misses. Filter by `level` for the WARN lines alone.
- `LoggedLine.tracedDuring` has the TRACE lines too, for what `ALTITUDE_LOG_LEVEL=TRACE` would write, such as a check
  that no line holds a password hash.

## What earns a place here

A helper's Scaladoc tells what it does, what it takes and why. This guide gets an entry only when all three hold:

1. The neighbouring tests and the Scaladoc do not show it: an author would miss the helper, or use it wrongly.
2. Getting it wrong costs: a test that passes falsely, hangs, flakes, runs slow or fails on another system.
3. Suites of more than one feature need it. What one feature's suites need goes in its trait's Scaladoc or in the
   feature's guide.

Never add:

- how ScalaTest, Node's runner or another library works;
- a helper's parameters, or a second copy of a rule that `README-TESTING.md` or a feature guide holds;
- a code sample of what a signature or a named test shows. A sample is for an interleaving or a shape that no
  signature shows;
- a row for each helper of a family. Name the trait and one or two of its helpers.

An entry is one line by default: when to reach for the helper, and its name. Delete an entry in the change that
removes its helper or its trap.

Keep this guide under 24 KB and `scripts/test-js/README.md` under 4 KB. Over the budget, cut an entry that fails the
test before you add one.
