# Testing cookbook

The rules for a test, what it starts from, and recipes for common checks and fixtures. Read it before you write or
change one. [README-TESTING.md](../README-TESTING.md) tells how to run the tests, how the bundles work, and that a new
suite joins its bundle's list or never runs. The comment that opens every test is described in
[altitude/AGENTS.md](../altitude/AGENTS.md).

Unless a recipe says otherwise, the helpers belong to `IntegrationTestCore`, so an integration test has them. The
fixtures are `TestContext`'s (`testContext` in a test), and the shared utilities `IntegrationTestUtil`'s, in
`altitude/test/src/altitude/test/`.

## Do

- **Make an integration test pass on both engines as it is.** It runs on SQLite and on PostgreSQL. Where they differ it
  asks which one it is on (**Code that differs between the databases**).
- **Write a unit, SQLite or JS test for Linux, macOS and Windows** (**Tests on every system**). Only the jars workflow
  runs them on all three, on a push to trunk or by hand, so a mistake shows late.
- **Share the bundle's database.** It keeps the rows of every test before yours. Make your own Library and accounts,
  give a Library that you name a random suffix, and never assert on a count over the whole instance.
- **Put back what outlives the test, in a `finally`**: a Setting, a trigger, the file store, the JVM's time zone or
  locale. The helpers below do it or answer the cleanup to call.
- **See a concurrency test fail without the fix, on PostgreSQL** (`make test-focused-psql`). SQLite has one write
  connection, so its writers never truly overlap and the bug can pass there.
- **Wait with `Eventually`, never with `Thread.sleep`, and give every wait an end** (`joined`, `holdUntil`). The test
  database has no `lock_timeout`, so a thread stuck on a lock would hang the bundle.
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
- **Capture log lines with `LoggedLine`**, not with a logger set up by hand (**Logs**).
- **In a JS test, put a stand-in in place of a browser storage before a module reads it** (**JS tests**).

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
| `WholeSearches` | an operation on a whole search |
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

### Check that a collection is sorted

On a failure, ScalaTest prints both lists, so the item out of place shows:

```scala
val dates = myCollection.map(_.createdAt.get)
dates shouldBe dates.sortWith(_.isAfter(_))
```

`TestContext.NATURAL_NAMES` is a list of names in the natural order, for a test of a list's order.

### Say which item failed

An assertion in a loop, or one on a long text, gets a clue, which the failure prints before its own message:

```scala
for (path <- List(s"r/$repoId", s"pipeline/r/$repoId", s"settings/r/$repoId")) {
  withClue(s"[$path]: ") {
    requests.get(s"$host/$path", cookies = testContext.cookies, check = false).statusCode shouldBe 200
  }
}
```

### Check that a Library was left alone

`testContext.rowsOf(library)` reads every row of every table that belongs to a Library. Two equal reads mean that
nothing of the Library changed in between:

```scala
val before = testContext.rowsOf(other)
testApp.service.library.recycleAssets(Set(asset.persistedId))
testContext.rowsOf(other) shouldBe before
```

## The database

### Making arbitrary DB queries

`query(sql, values*)` answers the raw JDBC rows, each a map of column to value. It runs on the connection of the
current transaction, so it goes inside one:

```scala
val row = testApp.txManager.asReadOnly {
  query("SELECT name FROM person WHERE id = ?", person.persistedId).head
}
row("name") shouldBe "Gemma"
```

### Updating DB records with arbitrary SQL

`update(sql, values*)`, inside a transaction that writes:

```scala
testApp.txManager.withTransaction {
  update("UPDATE account SET is_active = ? WHERE id = ?", false, account.persistedId)
}
```

A table whose rows are never written again refuses any update (`<table>_append_only`, the External folder history's).
Write such a row as of the time the test needs: `testApp.DAO.externalHistory.add(entry)` stores an entry at its
`createdAt` (`aged` in `ExternalFolderHistoryTests`).

### Code that differs between the databases

```scala
testApp.dataSourceType match {
  case Const.DbEngineName.POSTGRES => // ...
  case _ => // SQLite
}
```

A test that means something on one engine alone says so with `assume`, which marks it canceled on the other, not passed:

```scala
assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
```

A timestamp that a test binds goes through `getSqlDateTime(timestamp)`, which gives the engine's storage form. SQLite
compares stored text, so another spelling sorts wrong. For an asset's dates there are helpers (**Setting what an import
would have found**).

### Which index a query reads

A suite that mixes in `SearchPlans` reads the engine's plan: `planOf(statement)` for a search statement,
`lookupPlanOf(sql, values)` for a hand-written one. Over a test's handful of rows every index costs the same, so the
planner's choice means nothing until there are a library's worth. `atScale(seed)(read)` adds them, analyzes the tables,
runs `read` and rolls it all back. Such a test is tagged `Slow`:

```scala
val plan = atScale(seedCopies(template.persistedId, copies = 5000, folders = 500))(planOf(statement))

withClue(plan) {
  (plan should not).include(if (isPostgres) "Seq Scan on asset" else "SCAN asset")
}
```

### The statements a piece of code runs

`StatementCall.during(f)` answers every call that `f` makes of the statements of the transaction it runs in, each with
its method and its SQL; `isRun` tells the calls that run one. With it a test shows that the statements of an operation
do not grow with its assets, or that it does not read a table:

```scala
testApp.txManager.withTransaction {
  StatementCall.during(testApp.service.library.restoreRecycledAssets(assetIds)).count(_.isRun)
}
```

`RequestContext.readQueryCount` counts the reads alone.

## Fixtures

### Creating assets

| Helper | What it makes |
|---|---|
| `insertAsset()` | An asset that is stored, indexed and complete, with no file, Preview, faces, Image quality, hash or Scene embedding |
| `insertAssetIn(folder)`, `insertAssetAt(location)` | The same, in a folder or a Location |
| `persistAsset()` | An import of a random image through the whole pipeline. Much slower |

```scala
val assets = List.fill(500)(testContext.insertAsset())
```

### Creating assets with custom data

`persistAsset` takes a `repository`, `user`, `folder`, `metadata`, `isTriaged` and `isRecycled`. `makeAsset` builds an
asset without storing it, for `insertAsset` or a service call. It also takes a `filename` and a capture date
(`originalCreatedAt`, with its `originalCreatedAtSource`):

```scala
val triaged = testContext.persistAsset(isTriaged = true)
val inFolder = testContext.persistAsset(folder = Some(folder))
val named = testContext.insertAsset(testContext.makeAsset(filename = "beach.jpg"))
```

A fixture is sorted from the start unless `isTriaged` is set. To sort a triaged one in the test,
`testApp.service.library.sortAssets(ids)` leaves each asset in its folder and puts one that has none into the root
folder. `sortIntoFolder(ids, folderId)` first moves the assets into a folder of the test's choosing, out of the Trash
too.

### Setting what an import would have found

A test that depends on a measured value sets it, as `insertAsset` leaves none and `persistAsset` has whatever its random
image gave:

| Helper | What it sets |
|---|---|
| `setAssetDates(assetId, taken, imported)` | The capture time and the import time |
| `setAssetUpdatedAt(assetId, updated)` | The time of the last update |
| `setAssetCoordinates(assetId, latitude, longitude)` | The place, as an import of a geotagged file would |
| `setAssetType(assetId, assetType)` | The media type, so that an image can stand for a Video |
| `setAssetImageQuality(assetId, quality)` | The Image quality metrics, or `None` for unmeasured |
| `setAssetHistogram(assetId, histogram)` | The Histogram, or `None` |
| `setAssetSequence(assets, sequenceId)` | A Sequence for assets still in triage. Stamp it after every fixture is persisted |

### Creating assets with people and faces

```scala
val people = List.fill(2)(testApp.service.person.addPerson(Person()))
testContext.addTestFacesAndAssets(people, assetCount = totalAssets)
```

This imports `totalAssets` assets and gives each a Face of every person. The people must be persisted first. The Faces
are no real ones: their boxes, embeddings and images are random, but valid.

A recognition test that needs control over how alike two Faces are gives them known embeddings.
`TestContext.unitVector(seed)` is a reproducible one, about a cosine distance of 1 from another seed's, and
`TestContext.between(a, b, parts)` mixes two, nearer `a` the more `parts`:

```scala
val face = testContext.addTestFace(person, asset, TestContext.unitVector(1), sharpness = Some(123.5))
```

A Face not stored yet, as detection hands it to recognition, is `TestContext.detection(features)`, with random crops.
`TestContext.detectedFace(features)` is the Face alone.

### A search to run an operation on

A suite of an operation on a whole search (`LibraryService.onMatching`) mixes in `WholeSearches`. A `NarrowedSearch` has
assets that match a folder, a Person and, in Browse, Search text, and beside them its Exclusion and an asset that misses
each filter. `run` checks what holds for any operation: a description is refused, and the assets in `left` stay as they
are. It also adds one more match after the count, which an operation takes too, or a purge leaves. So the test asserts
only what its own operation does:

```scala
val search = new NarrowedSearch()
search.run(testApp.service.library.recycleMatching) shouldBe 3
```

### Scene models in tests

Fixture imports omit Scene embeddings by default, so Sequence matching uses the perceptual hash. Use
`withSceneModels` when an integration test needs the embeddings produced by a real import, or override
`usesSceneModels` when a whole suite needs them. The switch opens the models on the test thread so load failures
reach the test.

Describe tests can enable the real text tower with `withDescribeModel` or `usesDescribeModel`. That tower loads on
the first description. For database ranking or threshold tests, supply embeddings with known similarities to keep
the fixture independent of the model.

### Scene embeddings at a chosen similarity

`TestContext.atCosine(embedding, cosine, seed)` is a Scene embedding at exactly `cosine` to another. With it a search or
Sequence test places an asset just inside or just outside a threshold, with no model run:

```scala
val near = testContext.insertAsset(
  testContext.makeAsset().copy(sceneEmbeddings = SceneEmbeddings(siglip2 = Some(TestContext.atCosine(base, 0.4, seed = 1)))))
```

### Real images and synthesized ones

The files under `altitude/test/resources/import/` are imported as they are: `images/` (`images/exif/` holds the GPS and
orientation cases), `people/` (real faces) and `audio/`. They are for tests: a browser check fills its Library with
the sample images of `make sample-images` (**Checking in the browser**, `altitude/views/AGENTS.md`).

```scala
val importAsset = IntegrationTestUtil.getImportAsset("images/exif/gps-north-east.jpg")
val asset = testApp.service.library.addAsset(testApp.service.library.convImportAsset2dataAsset(importAsset))
```

Make other media at test time, so that no binary is added to git:

- `IntegrationTestUtil.generateRandomImagBytesBgr(dimensions)`: a random PNG. Two of one size in pixels have one size in
  bytes, so a test in which files are told apart by size gives them different dimensions.
- `TestVideos`: MP4 clips of stills, each held for a span
  (`TestVideos.clip(Seq(TestVideos.person("affleck.jpg", 3), TestVideos.black(2)))`), and named ones such as `oneFace`,
  `portrait` and `undecodable`, each encoded once a JVM.
- `BurstFrames`: `BurstFrames.frame(n)` is one image, shifted and brightened a little more each frame, so the checksums
  differ and the hashes are near. `importFrame(bytes)` imports one with a camera and a capture time.

### Directories on the server

A suite over `ServerDirectories` gets fresh directories from `directory()`, with `image`, `textFile` and `written` to
fill them. Every test acts as an Admin, `admin`, and its Watch folders and External folders are deleted after it.
`contentsOf(dir)` before and after shows whether anything wrote to a directory; `aged(dir)` sets it all back an hour
first, so that any write shows.

A scan reads a file only once it has rested, so it takes two scans to import one, with the rest let pass in between.
`scanTwice` of `ExternalDirectories` and `WatchedDirectories` does that:

```scala
val dir = directory()
image(dir, "2026/beach.png")
val archive = external(dir)
scanTwice(archive) shouldBe ScanResult.Scanned(1)
```

A test that scans by itself waits until nothing is under way (`settle`), and then calls
`testContext.letExternalFilesRest()` or `letWatchedFilesRest()`.

Much else cannot be had on every test machine, or not in time:

| To have | Use |
|---|---|
| Time pass for an External folder: a missing file gone for good, a day's wait over | `testContext.letExternalFilesRest(Duration.ofDays(1))`. Two minutes by default; a negative time is a clock set back |
| Files on a volume of their own | `testContext.noteVolume(archive, "usb")`, then move that directory away. On macOS alone a test can mount a disk image (`ExternalFolderRemovalTests`) |
| A directory that hangs | `hangingAt(directory, release, limit)(asked)` as the `realPaths` of a service |
| Something done between a scan's read of its row and what it writes of it | `askedFirst(directory)(once)` as the `realPaths` of a service |
| A listing that hangs, or a change that slips into one, before an imported file is deleted | `Listings(stall, looking)` as the `listings` of a `WatchFolderService`: `looking` is called with each entry |
| A change that the system tells of, or a watch that fails, hangs or is refused | `StandInWatch` in `scheduling(service, watch = Some(root => new StandInWatch(root)))`, which also hands the test the rounds to run |
| A wait asserted to the second | `now()` of an `ExternalFolderService`, overridden with a time that only the test lets pass (`ExternalFolderWatchTests`) |
| Fewer threads than the app has | `threads` of an `ExternalFolderService` |
| Two real paths to one directory | `secondPathOf(dir)`, on macOS alone |
| One share mounted twice, with nothing to tell it by | A second directory with hard links to the files. For another protocol, copies of the same size (`WatchFolderDeletionTests`, `mirrored` and `copied`) |
| A rewritten file that is read and not refreshed yet | `readOnly(archive)` (`ExternalDirectories`). Otherwise one scan does both |
| External assets with no scan | `testContext.importExternal(archive, "2026/beach.png")`, or `offeredExternal` and then `runImport` to change something between a file's description and its import |
| A Recovery window ended, and a scan walked since | `letDaysPass(days)` (`ServerDirectories`): every removal and deletion of the Library so much earlier, and all that the scans stamped but their last walk; then `externalFolders.endRecoveryWindows()`. A window raised past 90 days needs the history raised too, or set to 0 |
| Purge now as an Admin confirms it | `confirmedPurge(target)`: with the bound that its confirmation would show now |
| A removed External folder whose rows are still there | Any within its Recovery window. To let them go, Purge now (`confirmedPurge(PurgeNowTarget.Deleted(id))`) or `letDaysPass(31)` and `endRecoveryWindows()`; `refuse("DELETE", "asset", assetId)` keeps one past that, until it is lifted and `library.requeuePurgePending()` runs |
| A removed External folder marked as purged now, its row still there | `testApp.DAO.externalFolder.setPurged(id)` in a transaction: Purge now itself has the row go once the purge queue has taken its assets |
| A Restore and the scan it starts, both over | `externalFolders.restore(id)`, then `settle(archive)`: the scan starts as the Restore commits. Pause the External folder before its deletion for a Restore that starts none, as a lock test wants |

A service built by the test stands in for the app's:

```scala
val hanging = hangingAt(dir, release, limit = 100.millis)(())
val service = new WatchFolderService(testApp) { override protected def realPaths: RealPaths = hanging }
```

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

A controller test builds its fixtures through its own instance, never over HTTP, logs in, and makes its requests to a
real server that `withServer(App)` starts:

```scala
testContext.persistRepository()
val repoId = testContext.repository.persistedId
login()

withServer(App) {
  host =>
    testContext.persistAsset()
    val response = requests.get(s"$host/api/folder/r/$repoId/tree", cookies = testContext.cookies)

    response.statusCode shouldBe 200
    val root = ujson.read(response.text())
    root("numOfAssets").num shouldBe 1
}
```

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
- `FolderControllerTests` is a short example to copy.

## Settings in a test

`withSetting` saves a value, runs the block and saves the default back, so the next suite sees the seeds:

```scala
withSetting(Settings.FACE_RECOGNITION_HNSW_EF_SEARCH, "150") {
  // ...
}
```

A Library override outlives the test too. Revert it with `saveOverrides(Map(name -> None))`, or call
`deleteOverrides()` from `afterEach`: it deletes the overrides of the test's Libraries and reloads the Settings.

A unit test builds the Settings that it hands the code with `TestSettings`: the Defaults, the seeds with its own values
over them. Code that takes the Server settings takes their `.server`, and code that takes a Library's values takes
`TestSettings.library(...)`, a Library with no override. A new Setting joins `TestSettings.seeds`, which
`SettingsServiceTests` compares with the seeded rows.

```scala
val settings = TestSettings(Map(Settings.MAP_GEOCODER_ENABLED -> "true", Settings.MAP_GEOCODER_URL -> stub.url)).server
```

A new Setting, or a new table that the Settings load reads, stops the PostgreSQL bundle as it starts: its database
keeps the schema and the rows of the run before, and the instance loads the Settings before `TestDatabase.reset`
rebuilds it. Add the row (`INSERT INTO setting … ON CONFLICT DO NOTHING`) or the table to that database once (port
5433), or empty it (`DROP SCHEMA public CASCADE; CREATE SCHEMA public;`); the bundle then rebuilds it.

## Time

### Wait for something to happen

Work on another thread (an import, a render, a scan) is waited for with ScalaTest's `Eventually`, which retries the
block until it passes or the time is up:

```scala
Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(100, Millis))) {
  importedCount() shouldBe batchSize
}
```

### Check that something does not happen

This is the one use of a fixed wait, since nothing signals that a thing did not happen. It is long enough for the thing
to have happened, and a comment says why:

```scala
// Long enough for the queue to have refused the offers it has no room for, if it refuses any
Thread.sleep(500)
offers.flatMap(_.value).filter(_.isFailure) shouldBe empty
```

### The JVM's time zone and locale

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
| A multi-row insert stopped between two rows | `pausingInserts(table)`, while a holder has `INSERT_PAUSE_KEY` (`AlbumServiceTests`) |
| Two scans of `asset` that meet its rows in opposite orders | `assetsOutOfIdOrder()`, with `SET LOCAL enable_<scan> = off` in each writer to force its plan |
| Operations on a whole search that wait for the tree's turn | `whileTheTreeIsHeld(recycled, arriving)(operations*)` (`WholeSearches`) |
| A return of a Recoverable asset stopped with all it locks held | `workWhileHolding(heldPlace(assetId))(externalFolders.scan(id))(meanwhile*)`: the return deletes the asset's `recoverable_asset` row last (`ExternalFolderReturnTests`). The other first: `workWhileHolding(other())(externalFolders.scan(id))()` |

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
- To put two rows that are there already in a physical order, write the one that is to be first, then the other until it
  comes after it, all in one transaction (`closedOutOfIdOrder` in `ImportServiceTests`). A write takes a free place
  before the first row if there is one, and a place left in a transaction is not free again before it ends, so they run
  out. With a transaction for each write the two can change places for good, and the test fails now and then.
- **Prove the test**: revert the fix and run it on PostgreSQL. It must fail, with a deadlock or with a writer that
  waited where it must not. If it still passes it proves nothing: rework its interleaving.

## Making things fail

### A database write that fails

`refuse(event, table, rowId)` has the database reject one row's `DELETE` or `UPDATE OF <column>`, or the `INSERT` of a
row by its `asset_id` (a membership), or by another column given as `key` (`refuse("INSERT", "external_history",
externalFolderId, key = "external_folder_id")` fails every entry of the External folder history of one External folder,
and so the change it records), and answers the cleanup that lifts it. Use one at a time, as its trigger has one name:

```scala
val allowDeleting = refuse("DELETE", "import", expired.persistedId)
try {
  intercept[SQLException](testApp.service.imports.prune())
} finally allowDeleting()
```

On PostgreSQL it takes a SQLState and can refuse the first statement alone, so that a transaction run again gets
through: `refuse("UPDATE", "asset", id, sqlState = Some("40P01"), once = true)` fails an asset's first update as a
deadlock's victim.

### A file store that fails

`breakFileStore(repository)` replaces the Library's `files` directory with a plain file, so storing any asset there
fails. `restoreFileStore(repository)` puts it back.

### An outside service

Tests rarely mock: an HTTP service is replaced by a local stub. `NominatimStub` is the geocoder's. It answers what the
test sets and remembers the request:

```scala
val stub = NominatimStub()
stub.response = (200, """[{"place_id": 1, "display_name": "Paris", "lat": "48.85", "lon": "2.35"}]""")
stub.start()
try {
  // the code under test, with Settings.MAP_GEOCODER_URL set to stub.url
  stub.lastQuery.get should include("Paris")
} finally stub.stop()
```

### Something a test JVM cannot do

A crash, an exit, or a start under other environment variables runs in a second JVM with the test's classpath.
`ChildJvm.run(mainClass, arguments, environment)` answers its exit code and its output, and kills it at a timeout.
`ChildJvm.start` returns it running, for a test that acts on it meanwhile:

```scala
val (exitCode, output) = ChildJvm.run(
  "altitude.core.App",
  Seq.empty,
  environment => environment.put("ALTITUDE_ENV", "dve"),
  // The prod logging configuration, in place of the test run's, which silences the application
  jvmOptions = Seq("-Dlogback.configurationFile=logback.xml")
)
exitCode shouldBe 1
output should include("which names no environment")
```

Give a start that may succeed a data folder of its own, as `AppStartTests` does, so that it writes nowhere shared.

## Logs

The tests log nothing of the application's, so a test that checks a log line captures it. `LoggedLine.during` runs a
block and answers the lines written meanwhile, on any thread, with each one's thread, request ID, user, level, logger,
and the class of the throwable logged with it, if any:

```scala
val lines = LoggedLine.during(importStatusHandshake(host, guestCookies, guestPath) shouldBe Left(403))
val refusal = lines.filter(_.message.contains("Refused an import status handshake of Guest"))
refusal should have size 1
refusal.head.user shouldBe Some(guest.persistedId)
```

- `LoggedLine.capturing { lines => ... }` reads the lines as they come, for a test that waits on one.
- Both capture DEBUG and above from every logger under `altitude.core`, with those that `logback-test.xml` pins to a
  level of their own, which a logger set up by hand misses. Filter by `level` for the WARN lines alone.
- `LoggedLine.tracedDuring` has the TRACE lines too, for what `ALTITUDE_LOG_LEVEL=TRACE` would write, such as a check
  that no line holds a password hash.
- `onRequestThread` tells a line that the server's request thread wrote from one of a pipeline, an actor or the test.

## JS tests

A suite is `scripts/test-js/<name>.test.mjs`, run by Node's built-in runner with no dependency installed. It runs the
page's own modules, with Alpine's own stores and effects, on stand-ins for what they touch of the browser. After a
change to a module that a suite imports, run `make test-js`, which takes seconds; a search of `scripts/test-js/` for
the module's name tells.

The stand-ins are in `stand-ins.mjs`. They go in place before the first `import()` of a module of the page, as a static
import would load first:

| The module needs | Use |
|---|---|
| Alpine, the document or the axios client | `standInForBrowser({ page, http })`: `page` is what the modules find in the document, `http` what the server answers. The document and its body take and dispatch events |
| The browser's storages alone | `standInForStorage()`, which answers what each keeps as a `Map`. Clear both in `beforeEach` |
| A storage that remembers | `globalThis.localStorage = keepingStorage()` in `beforeEach`. Those of `standInForBrowser` drop what is written |
| A storage that the browser refuses | `refusingStorage()`, set as late in the test as it allows: from there on every module that reads the storage gets it |
| Elements that it builds | `StandInElement`, which keeps its children and attributes (`folder-menu.test.mjs`) |
| htmx | A `globalThis.htmx` of the suite's that notes each request (`batch-op.test.mjs`), or holds it until the test answers and tells of it by htmx's own events (`batch-op-dialog.test.mjs`) |

- **A module reads a storage only behind a stand-in.** Node has storages of its own from version 25 on, which keep what
  one test wrote for the next. `make test-js` and the jars workflow turn them off (`--no-experimental-webstorage`), so a
  read that no suite provided for throws on every version. Pass the flag when you run one suite by hand.
- **Hold a request back to test what happens while it is out**: the stand-in answers a promise that the test resolves,
  in the order it is about (`selection.test.mjs`, `folder-paths.test.mjs`).
- **A dialog ignores a press in its first half second**, and the later clicks of a double click
  (`js/common/stray-press.js`). A suite that submits one mocks `performance.now` so that time passes. A script that
  drives a browser waits half a second after a dialog shows, or presses again.
- **Under a mocked `setTimeout`** (`t.mock.timers`) let what was held back go on with `setImmediate`: `turn()` waits for
  a timer that the mocked clock never reaches (`external-folders.test.mjs`).
