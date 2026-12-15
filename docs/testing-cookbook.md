# Testing cookbook

Recipes for common checks and fixtures. How the tests are organized and run is in
[README-TESTING.md](../README-TESTING.md); the rules for a test are in [altitude/AGENTS.md](../altitude/AGENTS.md),
under **Tests** and **Test Structure**.

Unless a recipe says otherwise, the helpers belong to `IntegrationTestCore`, so an integration test has them. The
fixtures are `TestContext`'s (`testContext` in a test), and the shared utilities `IntegrationTestUtil`'s, in
`altitude/test/src/altitude/test/`.

## Assertions

### Check that an exception is thrown

```scala
intercept[NotFoundException] {
  // your code here
}
```

### Check that a collection is sorted

This checks that the items are sorted by date, newest first:

```scala
val dates = myCollection.map(_.createdAt.get)
dates shouldBe dates.sortWith(_.isAfter(_))
```

On a failure, ScalaTest prints both lists, so the item out of place shows.

### Say which item failed

An assertion in a loop, or one on a long text, gets a clue, which the failure prints before its own message:

```scala
for (path <- List(s"r/$repoId", s"pipeline/r/$repoId", s"settings/r/$repoId")) {
  withClue(s"[$path]: ") {
    requests.get(s"$host/$path", cookies = testContext.cookies, check = false).statusCode shouldBe 200
  }
}
```

```scala
withClue(plan) {
  plan should include("asset_geo")
}
```

### Check that a Library was left alone

`testContext.rowsOf(library)` reads every row of every table that belongs to a Library, as text. Two equal reads mean
nothing of the Library changed in between, which is how a test proves an action on one Library did not touch another:

```scala
val before = testContext.rowsOf(other)
testApp.service.library.recycleAssets(Set(asset.persistedId))
testContext.rowsOf(other) shouldBe before
```

## The database

### Making arbitrary DB queries

`query(sql, values*)` returns the raw JDBC rows, a map of column to value each. It runs on the current transaction's
connection, so it goes inside one:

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

### Code that differs between the databases

The integration tests run on both engines, so where the engines differ, the test asks which one it is on:

```scala
testApp.dataSourceType match {
  case Const.DbEngineName.POSTGRES => // ...
  case _ => // SQLite
}
```

A date written by hand goes through `getSqlDateTime`, which gives each engine's storage form (SQLite stores text):

```scala
testApp.txManager.withTransaction {
  update("UPDATE asset SET created_at = ? WHERE id = ?", getSqlDateTime(timestamp), asset.persistedId)
}
```

A test that only means something on one engine says so with `assume`, which marks it canceled on the other, not
passed:

```scala
assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
```

### Which index a query reads

A suite that mixes in `SearchPlans` (`extends IntegrationTestCore with SearchPlans`) reads the engine's plan:
`planOf(statement)` for a search statement, `lookupPlanOf(sql, values)` for a hand-written one. Over a test's handful of
rows every index costs the same, so the planner's choice means nothing until there are a library's worth of rows.
`atScale(seed)(read)` adds them, analyzes the tables, runs `read` and rolls it all back:

```scala
val plan = atScale(seedCopies(template.persistedId, copies = 5000, folders = 500))(planOf(statement))

withClue(plan) {
  (plan should not).include(if (isPostgres) "Seq Scan on asset" else "SCAN asset")
}
```

A test that seeds at scale is tagged `Slow`.

### The statements a piece of code runs

`StatementCall.during(f)` (`altitude/test/src/altitude/test/`) answers every call `f` makes of the statements of the
transaction it runs in, each with its method and its SQL; `isRun` tells the calls that run one. With it a test shows that
the statements of an operation do not grow with its assets (`LibraryServiceRestoreTests`) or that it does not read a
table (`LibraryServiceRecycleTests`):

```scala
testApp.txManager.withTransaction {
  StatementCall.during(testApp.service.library.restoreRecycledAssets(assetIds)).count(_.isRun)
}
```

`RequestContext.readQueryCount` counts the reads alone.

## Fixtures

### Creating assets

`persistAsset` imports a random image through the whole pipeline: a file, a Preview, face detection, Image quality and
a hash.

```scala
val assets = List.fill(5)(testContext.persistAsset())
```

When the test reads none of that, `insertAsset` is much faster: it persists and indexes an asset with no file, Preview,
faces, Image quality or hash.

```scala
val assets = List.fill(500)(testContext.insertAsset())
```

### Creating assets with custom data

`persistAsset` takes a `repository`, `user`, `folder`, `metadata`, `isTriaged` and `isRecycled`. `makeAsset` builds
an asset without saving it, for `insertAsset` or a service call, and also takes a `filename` and a capture date
(`originalCreatedAt`, with its `originalCreatedAtSource`).

```scala
val triaged = testContext.persistAsset(isTriaged = true)
val inFolder = testContext.persistAsset(folder = Some(folder))
val named = testContext.insertAsset(testContext.makeAsset(filename = "beach.jpg"))
```

A fixture is sorted from the start unless `isTriaged` is set. To sort a triaged one in the test,
`testApp.service.library.sortAssets(ids)` leaves each asset in its folder and puts one in no folder in the root folder;
`sortIntoFolder(ids, folderId)` (`IntegrationTestCore`) first moves the assets into a folder of the test's choosing, out of
the trash too:

```scala
sortIntoFolder(Set(triaged.persistedId), folder.persistedId)
```

### Setting what an import would have found

An asset made by `insertAsset` has none of what the pipeline measures, and one made by `persistAsset` has whatever its
random image gave. A test that depends on a value sets it:

| Helper | What it sets |
|---|---|
| `setAssetDates(assetId, taken, imported)` | The capture time and the import time, in each engine's storage form |
| `setAssetCoordinates(assetId, latitude, longitude)` | The location, as an import of a geotagged file would |
| `setAssetType(assetId, assetType)` | The media type, so an image fixture can stand for a video |
| `setAssetImageQuality(assetId, quality)` | The Image quality metrics, or `None` for unmeasured |
| `setAssetHistogram(assetId, histogram)` | The Histogram, or `None` |
| `setAssetSequence(assets, sequenceId)` | A Sequence for assets still in triage, after every fixture is persisted |

```scala
val asset = testContext.insertAsset()
testContext.setAssetCoordinates(asset.persistedId, 48.8566, 2.3522)
testContext.setAssetImageQuality(asset.persistedId, Some(ImageQuality(sharpness = 120.0, luminance = 0.5,
  clippedHighlights = 0.0, crushedShadows = 0.0, score = 80)))
```

### Creating assets with people and faces

```scala
val people = List.fill(2)(testApp.service.person.addPerson(Person()))
testContext.addTestFacesAndAssets(people, assetCount = totalAssets)
```

This imports `totalAssets` assets and gives each a face of every person. The people must be persisted first.

> [!WARNING]
> The "faces" are not real faces: their boxes, embeddings and images are random, but valid, data.

A recognition test that needs control over how alike two faces are gives them known embeddings.
`TestContext.unitVector(seed)` is a reproducible face embedding, about a cosine distance of 1 from another seed's, and
`TestContext.between(a, b, parts)` mixes two, nearer `a` the more `parts`:

```scala
val face = testContext.addTestFace(person, asset, TestContext.unitVector(1), sharpness = Some(123.5))
```

A Face not yet stored, as detection hands it to recognition, is `TestContext.detection(features)` (the Face with random
crops; `TestContext.detectedFace(features)` the Face alone):

```scala
testApp.service.faceRecognition.recognizeAndStore(asset, DetectedFaces(List(TestContext.detection(TestContext.unitVector(1)))))
```

### A search to run an operation on

A suite of an operation on a whole search (`LibraryService.onMatching`) mixes in `WholeSearches`. A `NarrowedSearch` has
assets that match a folder, a Person and, in Browse, Search text, and beside them its Exclusion and an asset that misses
each filter. `run` checks what holds for any operation (a description refused, the assets in `left` unchanged) and adds
one more match after the count, so the test asserts only what its own does, that asset taken too or, by a purge, left:

```scala
val search = new NarrowedSearch()
search.run(testApp.service.library.recycleMatching) shouldBe 3
```

### Scene embeddings at a chosen similarity

`TestContext.atCosine(embedding, cosine, seed)` is a Scene embedding at exactly `cosine` to another. With it, a search
or Sequence test places an asset just inside or just outside a threshold, with no model run:

```scala
val near = testContext.insertAsset(
  testContext.makeAsset().copy(sceneEmbeddings = SceneEmbeddings(siglip2 = Some(TestContext.atCosine(base, 0.4, seed = 1)))))
```

### Real images and synthesized ones

The files under `altitude/test/resources/import/` are imported as they are: `images/` (`images/exif/` holds the GPS and
orientation cases), `people/` (real faces) and `audio/`.

```scala
val importAsset = IntegrationTestUtil.getImportAsset("images/exif/gps-north-east.jpg")
val asset = testApp.service.library.addAsset(testApp.service.library.convImportAsset2dataAsset(importAsset))
```

A path to a resource comes from `TestResources.importFile(relPath)`, never from the resource URL's `getPath`, which is
wrong on Windows.

Media made at test time, so no binary lives in git:

* `IntegrationTestUtil.generateRandomImagBytesBgr(dimensions)`: a random PNG.
* `TestVideos`: MP4 clips of stills held for a span each, `TestVideos.clip(Seq(TestVideos.person("affleck.jpg", 3), TestVideos.black(2)))`,
  and named ones (`oneFace`, `twoPeopleInSequence`, `blackLeader`, `dated`, `portrait`, `undecodable`), each encoded
  once a JVM.
* `BurstFrames`, a trait for an `IntegrationTestCore` suite: `BurstFrames.frame(n)` is one image shifted and brightened
  a little more each frame, so the checksums differ and the hashes are near; `importFrame(bytes)` imports one with a
  camera and a capture time.

### Directories on the server

A suite whose subject is a directory that the server scans mixes in `ServerDirectories`. `directory()` makes a fresh, empty
one under a temporary directory that goes with the suite. Every test acts as an Admin, `admin`, and the Watch folders and
External folders it added are deleted after it:

```scala
val dir = directory()
val archive = testApp.service.externalFolder.add(ExternalFolderSpec("Archive", dir.toString))
```

`image(dir, "2026/beach.png")` writes a random image into it, `textFile` a file no import supports, and `written` any bytes.
`contentsOf(dir)` is everything in it with sizes, modified times and bytes, to compare before and after; `aged(dir)` sets it all
back an hour first, so that any write shows.

A scan reads a file only once it has rested. So a test that imports a directory's files scans twice, and lets the files rest
in between:

```scala
Await.result(testApp.service.externalFolder.scan(archive.persistedId), 60.seconds)
eventually(testContext.isExternalFolderWorking(archive.persistedId) shouldBe false)
testContext.letExternalFilesRest()
```

For a Watch folder these are `isWatchFolderWorking` and `letWatchedFilesRest`.

`letExternalFilesRest` has time pass for all that the scans of External folders have stamped, two minutes unless told
otherwise. So a file that one scan misses is gone to the next, and `letExternalFilesRest(Duration.ofDays(1))` ends what an
External folder waits for a day. The suites over `ExternalDirectories` have `scanAndSettle` and `scanTwice` for it.

A test can mount no volume on every system. `testContext.noteVolume(archive, "usb")` has the files in "usb" be on one, as the
scans note it, and the directory then moved away stands for the volume that goes. On macOS `ExternalFolderRemovalTests`
mounts disk images besides.

A file that a test rewrites is read by one scan and its asset refreshed by the same one, so there is nothing in between to
look at. `ExternalDirectories.readOnly(archive)` scans with a service that stops before it offers the first refresh, so that
what the file has is known and the asset is as it was. Give a file that is rewritten with another picture some neighbours: where
it is the only one of its directory, most of the files have changed, and the External folder goes on a Removal hold.

The rows of an External folder that is removed go once its last asset is purged. To look at it in between, have the database keep
one: `refuse("DELETE", "asset", assetId)`, then let it go and call `library.requeuePurgePending()`, as a start does.
`ExternalDirectories.editTo(archive, otherDir)` edits its path and nothing else.

`TestContext.importExternal(archive, "2026/beach.png")` imports the files named alone, with no scan, and answers what the
pipeline made of each. `offeredExternal` stops short of the pipeline, for a test that changes something between a file's
description and its import, and `runImport` then runs the elements:

```scala
val (opened, elements) = testContext.offeredExternal(archive, "2026/beach.png")
Files.delete(dir.resolve("2026/beach.png"))
testContext.runImport(elements).head.isRight shouldBe true
```

`refusal(write)` answers the errors a refused add or edit names, by field, and `asAdmin(repository)(work)` runs the work
as that Admin on another thread.

No test can make a directory hang, so `hangingAt(directory, release, limit)(asked)` makes the `RealPaths` of a file system
in which that one does, until the test counts `release` down. A service built over it stands in for the app's:

```scala
val hanging = hangingAt(dir, release, limit = 100.millis)(())
val service = new WatchFolderService(testApp) { override protected def realPaths: RealPaths = hanging }
```

No test waits for the system to tell of a change either, but `TreeWatchTests`, which is about that, and one over HTTP.
`ExternalDirectories.scheduling(service, watch = Some(root => new StandInWatch(root)))` starts a service whose rounds the test
drives and whose directories it watches in the system's place. `StandInWatch` (`altitude/test/src/altitude/test/`) tells of a
change (`changed()`), fails (`fail(...)`) or ends as the test says, or hangs as it is closed. It can have the system refuse a
directory (`refuses(...)`), and not see into some (`hides(...)`). A scan that a change asks for waits for its turn by the service's
`now()`, and what a scan costs is told by it too. The test overrides it with a time that only the test lets pass, so each wait can
be asserted to the second (`ExternalFolderWatchTests`).

The scans of a service of the test's own run on the threads that it says (`threads`), so a test may give them fewer than the app
has, and see what those do between two files:

```scala
val service = new ExternalFolderService(testApp) { override protected def threads: ExecutionContext = pool }
```

`askedFirst(directory)(once)` runs something as that directory is first asked where it is, between a scan's read of its row
and what it writes of it.

Nor can it mount one directory at two places. Where the two paths are to be told to be one, macOS gives each directory a
second real path, which `secondPathOf(dir)` answers, and cancels the test on any other system. Where nothing is to tell it,
as of a share mounted twice, a second directory with hard links to the same files stands for the second mount: the server
sees no more in common there. Copies with the same sizes, and another name or modified time, stand for one by another
protocol (`WatchFolderDeletionTests`, `mirrored` and `copied`). Two images of one size in pixels have one size in bytes, so
give a file that is not to look like another one another size.

The directories of the External folders are listed before a file is deleted, and a listing serves the files that had been
there for 90 seconds when it began. `testContext.letWatchedFilesRest()` remembers every file not read or deleted yet as first
found exactly that long ago, so after it a directory is listed anew, and a listing of before is no evidence. `scanAndSettle`
calls it after each scan. A file is deleted on a thread of its own, which `settle` waits for.

`Listings(stall, looking)` calls `looking` with each entry it comes to, so a test that waits there makes a directory hang, and
one that writes there comes between a listing and what is made of it:

```scala
val service = new WatchFolderService(testApp) {
  override protected val listings: Listings =
    new Listings(stall = 500.millis, looking = entry => if (entry == hung) release.await(60, TimeUnit.SECONDS): Unit)
}
```

## Accounts and Permissions

### A second account or Library

An integration test starts with one account and one Library, the context's (a controller test makes its own). More are made with `persistUser`
(`persistAdmin()` for an Admin) and `persistRepository`; a Library grants nobody until `grant` does. The services act as the context account in the
context Library, so a test switches them to act as another:

```scala
val other = testContext.persistUser()
val otherLibrary = testContext.persistRepository()
testContext.grant(other, otherLibrary, Permissions.of(Permission.Import))

switchContextUser(other)
switchContextRepo(otherLibrary)
```

### Narrowing Permissions

A test thread holds every Permission, as an Admin's request does. A test of a rule that reads them narrows them around
the call:

```scala
RequestContext.permissions.withValue(Permissions.of(Permission.Recycle)) {
  testApp.service.library.recycleAssets(Set(asset.persistedId))
}
```

## Controller tests

A controller test extends `ControllerTestCore`. It builds its fixtures through the suite's own instance, logs in, and
makes its requests to a real server that `withServer(App)` starts:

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

* `login()` logs in the context account; `loginAs(accountType, permissions)` logs in a new account of that type and
  answers its Library's ID.
* A request expected to fail passes `check = false`, or `requests` throws on a status of 400 and up. A redirect is
  checked with `maxRedirects = 0`.
* An HTML answer is checked with `response.text() should include(...)`; an htmx header with
  `response.headers.get("hx-redirect")`.
* `addExternalFolder(name)` adds an External folder to the Library, on an empty directory made for it, whatever account the
  test acts as: its owner is an Admin. A folder below its top one is
  `folder.ensurePath(added.folderId, Seq("2026"), added.id)`, as a scan makes it.
* `addExternalAssets(added, count)` puts random images in that directory and answers the External assets they become.
* `FolderControllerTests` is a short example to copy.

## Settings

An integration test changes a Setting for its own run alone. `withSetting` saves the value, runs the block and saves the
default back, so the next suite sees the seeds:

```scala
withSetting(Settings.FACE_RECOGNITION_HNSW_EF_SEARCH, "150") {
  // ...
}
```

A unit test, with no database, builds the Settings it hands the code with `TestSettings`, the seeds with its own values
over them:

```scala
val settings = TestSettings(Map(Settings.MAP_GEOCODER_ENABLED -> "true", Settings.MAP_GEOCODER_URL -> stub.url))
```

## Time

### Wait for something to happen

Work on another thread (an import, a render, a Watch folder scan) is waited for with ScalaTest's `Eventually`, which
retries the block until it passes or the time is up:

```scala
Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(100, Millis))) {
  importedCount() shouldBe batchSize
}
```

### Check that something does not happen

Nothing signals that a thing did not happen, so a test that proves it waits a fixed time, long enough for it to have
happened, and says why in a comment:

```scala
// Long enough for the queue to have refused the offers it has no room for, if it refuses any
Thread.sleep(500)
offers.flatMap(_.value).filter(_.isFailure) shouldBe empty
```

A `Thread.sleep` is never a wait for something that will happen: that is `Eventually`.

### The JVM's time zone and locale

Code that reads the JVM's default zone or locale is tested under another with a helper that sets it back afterwards:
`IntegrationTestUtil.withJvmTimeZone("Asia/Tokyo") { ... }` and `withDefaultLocale(Locale.GERMANY) { ... }`.

## Concurrency

### Two writers at once

`contend(first, second)` runs each on a thread of its own, in its own transaction, and holds `first`'s transaction open
until `second` is waiting on it: on a row lock on Postgres, on the one write connection on SQLite. The test then checks
what both left:

```scala
val ensured = new ConcurrentLinkedQueue[String]()
def ensure(): Unit = ensured.add(folders.ensurePath(parent.persistedId, Seq("Wedding")).persistedId): Unit

contend(first = ensure(), second = ensure())

ensured.toArray.distinct.length shouldBe 1
```

`onAnotherThread(f)` starts one thread, which acts as the test's account in its Library, with its Permissions and
grants as they are when it starts, but runs outside its transaction. A thread inherits no request context
(`RequestContext`'s values are `ThreadVariable`s), so a test that starts a thread itself binds what the work reads, or
wraps it in `underThisContext(f)`. It answers the thread and what `f` threw, to rethrow after the join:

```scala
val (thread, failure) = onAnotherThread(testApp.service.library.recycleAssets(Set(asset.persistedId)))
joined(thread)
failure.get.foreach(throw _)
```

`joined(thread)` waits at most `THREAD_WAIT_SECONDS` and fails the test when the thread still runs: the test database's
`lock_timeout` is 0, so a thread stuck on a lock would otherwise hang the bundle. A holder of a transaction of its own
waits for its release with `holdUntil(release)`, which fails the holder when the release never comes, rather than let it
commit on its own and the test pass without the interleaving it names.

SQLite has one write connection, so writers never truly overlap there. A concurrency test is proven to fail on Postgres
first (`make test-focused-psql`).

### Lock-order tests

A deadlock needs three writers or a writer stopped mid-statement, which `contend` cannot set up. These helpers are
PostgreSQL's (each test `assume`s it); its suite is the one whose service locks (**Lock order** in `altitude/AGENTS.md`).

- `whileHolding(first)(writers*)` runs `first` in a transaction it holds open, then starts each writer in turn on a thread
  and in a transaction of its own, the next once the one before waits on a lock (seen by its backend PID). A writer that
  ends without waiting fails the test, so the interleaving is the one the Scaladoc names. Wrap a writer that the fix lets
  through in `ends(…)`: it must end, waiting on nothing, before the holder lets go, where without the fix it would wait. The
  first writer always waits. Then the holder commits, every writer is joined (bounded) and the first failure rethrown:

  ```scala
  whileHolding(query("SELECT id FROM person WHERE id = ? FOR UPDATE", t.persistedId): Unit)(
    () => testApp.service.library.deletePurgedAsset(asset.persistedId),
    ends(testApp.service.person.merge(dest = d, source = s): Unit)
  )
  ```

- `pausingInserts(table)` adds a trigger (until its cleanup runs) that stops an insert into `table` before the row whose
  `asset_id` the inserting transaction names in `SET LOCAL test.pause_on`, until it gets a shared hold of
  `INSERT_PAUSE_KEY`. A holder of that key (`whileHolding(query(s"SELECT pg_advisory_xact_lock($INSERT_PAUSE_KEY)"): Unit)`)
  then stops two multi-row inserts each between its rows (`AlbumServiceTests`, `LocationServiceTests`).
- `assetsOutOfIdOrder()` imports assets until two are in the table's physical order against both their ID order and their
  checksum order, so a sequential scan reaches them in the opposite order of any index the planner may read them by. Each
  writer then forces its read with `SET LOCAL enable_<scan> = off`.
- To put two rows that are there already in an order of the table's, write the one that is to be first, then the other until
  it comes after it, all in one transaction (`closedOutOfIdOrder` in `ImportServiceTests`). A write takes a free place
  before the first row if there is one, and no place left in a transaction is free again before it ends, so they run out.
  With a transaction for each write two rows can change places in the wrong order for good, and the test fails now and then.
- `backendsWaitingOn(holderPid)` counts the backends waiting on a lock the holder's backend holds, for work on threads the
  test does not start (a Watch folder scan, a pipeline stage): never every waiting backend of the database, which another
  test's leftovers can include. A holder records its PID with `backendPid()`.
- `workWhileHolding(first)(work)(meanwhile*)` is `whileHolding` for work whose transactions run on threads of their own, as
  a scan's do: it holds `first`, starts `work` (a `Future`) and waits until that waits on the holder (`backendsWaitingOn`),
  then starts each of `meanwhile` in a transaction of its own as `whileHolding` starts a writer. It answers what `work` came
  to and what each of `meanwhile` threw (`ExternalFolderScanTests`, `ExternalFolderMoveTests`; `WatchFolderServiceTests`
  wraps it as `scanWhileHolding`).
- A row a transaction writes twice share-locks every row its keys name at the second write (**Lock order**): to show such a
  deadlock, hold a row that the transaction waits for between its two writes, and have a writer of one of those named rows
  (an account write, a removal) wait behind it.
- `whileTheTreeIsHeld(recycled, arriving)(operations*)` (`WholeSearches`) holds the tree's turn while operations on a
  whole search start. Meanwhile it recycles one asset by its ID and adds another to Browse, which `arriving` may put in
  an album or a Location, and answers that one: each operation must wait for the turn, hold no row as it waits, and take
  the asset that arrived, which shows that it read its matches after the turn.

To prove a lock-order test, revert the fix and run it on PostgreSQL: it must fail, with a deadlock or a writer that waited
where it must not. A test that still passes with the fix reverted proves nothing; rework its interleaving.

## Making things fail

### A database write that fails

`refuse(event, table, rowId)` has the database reject one row's `DELETE` or `UPDATE OF <column>`, or the `INSERT` of a row
by its `asset_id` (a membership), as a failing statement would, and answers the cleanup that lifts it:

```scala
val allowDeleting = refuse("DELETE", "import", expired.persistedId)
try {
  intercept[SQLException](testApp.service.imports.prune())
} finally allowDeleting()
```

On PostgreSQL it takes a SQLState and can refuse the first statement alone, so a transaction run again gets through:
`refuse("UPDATE", "asset", id, sqlState = Some("40P01"), once = true)` fails an asset's first update as a deadlock's
victim (`SequenceServiceTests`, a completion run again). A leftover trigger of a killed run is replaced by the next call.

### A file store that fails

`breakFileStore(repository)` replaces the Library's `files` directory with a plain file, so storing any asset there
fails; `restoreFileStore(repository)` puts it back.

### An outside service

The tests make no outside calls, and they rarely mock: Mockito is in three unit suites alone. An HTTP service is
replaced by a local stub. `NominatimStub` is the geocoder's: it answers what the test sets and remembers the request.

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
`ChildJvm.run(mainClass, arguments, environment)` answers its exit code and its output, and kills it at a timeout:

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

`AppStartTests` gives each such start a data folder of its own, so a start that does not fail writes nowhere shared.

`ChildJvm.start` returns the running JVM, for a test that acts on it while it runs.

## Logs

The tests log nothing of the application's, so a test that checks a log line captures it. `LoggedLine.during` runs a
block and answers the lines written meanwhile, on any thread, with each one's thread, request ID, user and level:

```scala
val lines = LoggedLine.during(importStatusHandshake(host, guestCookies, guestPath) shouldBe Left(403))
val refusal = lines.filter(_.message.contains("Refused an import status handshake of Guest"))
refusal should have size 1
refusal.head.user shouldBe Some(guest.persistedId)
```

`onRequestThread` tells a line the server's request thread wrote from one of a pipeline, an actor or the test
(`ImportControllerTests`).

`LoggedLine.capturing { lines => ... }` reads the lines as they come, for a test that waits on one.

Both capture DEBUG and above, from every logger under `altitude.core`, those `logback-test.xml` pins to a level of their
own included (the transaction manager's, the actors'), which each capture raises and sets back. `LoggedLine.tracedDuring`
captures the TRACE lines too, for a test of what `ALTITUDE_LOG_LEVEL=TRACE` would write (`UserServiceTests`: no password
hash in a failed insert's lines, the transaction manager's included). Filter by `level` for the WARN lines alone
(`WatchFolderServiceTests`), never by a logger set up by hand.

## JS tests

The browser's modules that need no DOM are tested under Node's built-in runner, in `scripts/test-js/<name>.test.mjs`,
with no dependency installed. `make test-js` runs them. A module that reads a few elements is tested on stand-ins for
them, and one that imports Alpine loads behind the globals its bundle touches as it loads, with Alpine's own stores and
effects at work. `standInForBrowser({ page, http })` (`stand-ins.mjs`) puts those globals in place, called before the
first `import()` of a module of the page: `page` is what the suite's modules find in the document, `http` what the server
answers the axios client (`http/client.js`). In `selection.test.mjs` those requests wait, so a test changes something
while one is out and then answers it. `document` and its body are `EventTarget`s, so the listeners run on them, with an
app whose functions note their calls and a `globalThis.htmx` that notes each request (`batch-op.test.mjs`). Where the
lifecycle of a request is what is tested, `htmx.ajax` holds each request until the test answers it, telling of it by
htmx's own events, with stand-ins for the modal hosts' and the grid's elements (`batch-op-dialog.test.mjs`). A dialog
sends nothing for a press in its first half second, nor for the later clicks of a double click (`js/common/stray-press.js`),
so that suite's clock moves on a second at each look (`performance.now`), and a script that drives a browser waits half a
second after a dialog shows, or presses again. Where a module builds its elements, as the folder tree does,
`StandInElement` (`stand-ins.mjs`) keeps their children and attributes, and the suite's document finds them by ID
(`folder-menu.test.mjs`). `folder-paths.test.mjs` holds back every read of the folder tree, so a test answers them in the
order it is about. A test that mocks `setTimeout` (`t.mock.timers`) lets what it holds back go on with `setImmediate`, as
`turn()` waits for a timer that its clock never reaches (`external-folders.test.mjs`).
`global.js` runs on a `document` that keeps its `keydown` listeners, which a test calls with a key
(`select-all.test.mjs`).

`standInForBrowser` puts a `localStorage` and a `sessionStorage` in place that hold nothing and drop what is written. A
suite of what the page remembers sets one of the two others of `stand-ins.mjs` as `globalThis.localStorage`:
`keepingStorage()` in its `beforeEach`, a new one that keeps what is written to it, so nothing is left for the next test,
and `refusingStorage()` in a test, whose every read and write throws, as a browser that keeps nothing for the page has it.
Set that one as late as the test allows: every module that reads the storage gets it from there on (`selection.test.mjs`,
`batch-op-dialog.test.mjs`).

A suite of a module that needs no more of the browser than its storage calls `standInForStorage()` before the module's
`import()`. It puts both storages in place and answers what each keeps as a `Map`, which the suite sets and reads in a
test and clears in its `beforeEach` (`search-params.test.mjs`, `triage-filter.test.mjs`, `search-in.test.mjs`).

A module reads a storage only behind a stand-in. Node has a `localStorage` and a `sessionStorage` of its own from
version 25 on and none before, and its own keeps what one test wrote for the next, so a suite that left one to Node
would pass on one version and throw a `ReferenceError` on another. `make test-js` and the jars workflow run Node with
`--no-experimental-webstorage`, which turns them off: a module that reads a storage no suite put in place throws on
every version. The workflow's Node is the `node-version` of `jars.yml`.

```js
import { test } from "node:test"
import assert from "node:assert/strict"

import { binTop } from "../../altitude/static/js/common/histogram.js"

test("A bin reaches the box's top at the tallest byte and its baseline at 0", () => {
    assert.equal(binTop(255), 0)
    assert.equal(binTop(0), 16)
})
```
