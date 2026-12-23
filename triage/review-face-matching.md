# Face matching

Review of face recognition and People at commit `30cc7aad`: from a detected Face with its embedding to the People a user
sees. Face detection itself (models, preprocessing, pipeline scheduling) is a sibling review; only the contract at that
boundary is covered here.

## Executive summary

The feature is in good health. Its core, the bookkeeping that keeps each Person's count, cover and row right as Faces
come, go and change hands, is the strongest part: I drove it with a random walk of 12,000 operations (import,
recognition, refresh, move, remove, merge, rename, hide, discard, recycle, restore, purge, cover change) and checked five
stored invariants after every step. With merges held back while an import was in flight (FM-1), nothing broke, and no
operation threw anything but its documented refusals. The lock
discipline is documented, consistent in the code, and every hand-written statement I read is scoped to its Library. On
125 stock photos the real models formed 224 people from 227 faces, with no wrong merge.

What is wrong sits at the edges of that core:

- **One real counting defect** (FM-1): a merge while an import is in flight leaves the destination's count low for good,
  and can take a Person with photos off the People tab. `docs/faces.md` records it, but as a passing state; it is
  permanent, and a one-statement fix removes it (verified).
- **Discard is the weak operation** (FM-2, FM-3): the server applies it to anyone, it cannot be undone, the discarded
  Faces are out of reach of every screen, and it does not keep the discarded face away: the next import starts a new
  Unknown person for it.
- **The Change combobox loads every live Person on each opening** (FM-4): 7 MiB of HTML at 20,000 people, a number that
  group photos reach quickly, since almost every stranger is a Person of their own.
- The rest is low: routes that act on people who are no longer live, people nobody can remove, no stamp of the embedding
  model, and some dead code.

I could not run PostgreSQL, so the vector index and real lock contention are reviewed by reading alone.

## Architecture overview

**Data.** `face` holds one detection: box, crop checksum, a 512-float ArcFace vector, quality, the stored tier
(`is_enrolled`) and, on a Video, a Frame time. It always belongs to a `person`. A Person is live unless merged away
(`is_deleted`) or discarded (`is_bad_match`); both keep their row. `person.num_of_faces` is the number of assets outside
the Trash the Person has a Face on, and `cover_face_id` one of their own Faces outside the Trash. `person_distinct` holds
"not the same person" answers and `recoverable_cover` the covers moved off Faces of assets in the Trash.

**Matching** (`FaceRecognitionService`). For one asset, in one transaction: each detection's nearest enrolled Faces
within the distance threshold are searched (`FaceDao.nearest`: an exact `vector_full_scan` on SQLite, a half-precision
HNSW index with exact re-ranking on PostgreSQL), the candidates vote (`assign`, `vote`, pure functions), the winners are
locked in ID order under a savepoint and re-checked, then the Faces are stored. An enrolled detection that matches
nobody starts "Unknown N"; a match-only one is dropped. The import runs this one asset at a time.

**People** (`PersonService`, 965 lines). Corrections (`removeFace`, `moveFace`, `nameFacePerson`, `mergeFacePerson`),
`merge`, covers, the lists of the People tab and the Change combobox, merge suggestions (average faces of the people
behind the 200 nearest Faces). Every path that gives or takes a Face settles the Person in the same transaction through
a handful of methods (`addFace`, `settleAfterFaceLeft`, `mergeLocked`, `recycleFacesForAssets`, `moveCoversOff`).

**Library operations** (`LibraryService`) call into it: recycle and restore move counts and covers, a purge deletes Faces
by cascade and then the unnamed people left with none, a refresh replaces an asset's Faces.

**Routes.** `PeopleActionController` (list, rename, merge, cover, hide, show, discard, suggestions) and
`AssetActionController` (the four corrections). Gates: login for reads, Edit metadata for names and Faces, Organize for
merge, cover, hide, show, discard and suggestions.

**Where the complexity lies.**

1. The count and the cover are denormalized and kept by increments on about fifteen paths. This is the main risk by
   design, and the code handles it well.
2. Locking: people before their Faces, in ID order, with re-read and `undoingIf` where the set to lock changes. It matters
   on PostgreSQL only; SQLite has one writer.
3. Three liveness states (live, merged away, discarded) plus Hidden, each seen differently by recognition, lists, search
   and the Detail panel. Most of this review's findings come from here.
4. Two engines with different vector searches behind one `PeopleFilter`.

## Bugs and correctness concerns

### FM-1 A merge while an import is in flight leaves the count low for good

- **Severity:** High. **Confidence:** High. **Confirmed by test.** Already recorded in `docs/faces.md:199-200` and pinned by
  `altitude/test/src/altitude/core/integration/PersonServiceTests.scala:1496`, but the record understates it.
- **Where:** `altitude/src/altitude/core/service/PersonService.scala:224-229` (the recount), `:255` (its write);
  `altitude/src/altitude/core/dao/sql/search/SearchQueries.scala:69` (`is_pipeline_processed = true`).
- **Problem:** `mergeLocked` recounts the destination through a search, which leaves out assets still being imported.
  Their Faces were counted when stored (`addFace`), and the completion does not count them again. The guide says the
  count is low "until the next one" (merge). Nothing else repairs it, so for a Person who is never merged again it is
  permanent. Where that import is then discarded, the discard takes one more from a count that never held the asset.
- **Failure scenario:** during a long first import the user tidies the People tab and merges "Unknown 7" into "Anna"
  while photos of either are between `RecognizeFacesFlow` and `MarkAsCompleteFlow` (the Preview stage sits between, so
  some asset almost always is).
  - Probe A1: destination with 1 sorted asset, source with 2 triaged assets in flight. After the merge and the two
    completions: stored 1, real 3. With triaged items hidden the tab computes 1 − 2 and leaves the Person off, though
    they have a photo in Browse.
  - Probe A2: destination whose only Face is on an asset in flight, source with 1 sorted asset. After the merge and the
    import's discard: stored 0, real 1. The Person is on no pane of the People tab.
- **Impact:** wrong counts on the People tab, the merge modal and the suggestions panel; wrong bucket (Matched or
  Unmatched), wrong Hide and Discard buttons, wrong merge direction; a Person with photos missing from the tab. A count
  of 0 also makes `addFace` replace the cover with the next Face (`PersonService.scala:145`).
- **Recommended solution:** count from the Faces, as the increments do, not through the search:
  `SELECT COUNT(DISTINCT face.asset_id) FROM face, asset WHERE face.repository_id = ? AND face.person_id = ? AND asset.id = face.asset_id AND asset.is_recycled = FALSE`.
  I tried exactly this (a `FaceDao.countAssetsOutsideTrash`, one line changed in `mergeLocked`): A1 gives 3 = 3, A2
  gives 1 = 1; of the 29 existing SQLite tests whose names mention a merge, 28 pass and the one that pins the defect
  fails, as it should; and the random walk with 830 merges made while imports were in flight keeps every invariant. Then drop the caveat from `docs/faces.md` and
  `getListedInBuckets`' comment, and invert the pinning test.
- **Effort:** S.

Reproduction, appended to `PersonServiceTests` (it uses the suite's `assetWithFaces`, `markAsStillImporting`,
`makeFace`, `listedCounts`), run with `env -u JAVA_HOME make test-focused-sqlite`:

```scala
private def found(person: Person): Int =
  testApp.service.library.count(
    new SearchQuery(params = Map(FieldConst.Asset.IS_RECYCLED -> false), personIds = Set(person.persistedId)))

test("PROBE A1: a merge during an import leaves the count low after the import completes", Focused) {
  val dest: Person = testApp.service.person.addPerson(Person())
  assetWithFaces(dest, isTriaged = false)
  val source: Person = testApp.service.person.addPerson(Person())
  val importing = List(assetWithFaces(source, isTriaged = true), assetWithFaces(source, isTriaged = true))
  importing.foreach(markAsStillImporting)

  testApp.service.person.merge(dest = dest, source = source)
  importing.foreach { asset =>
    testApp.txManager.withTransaction {
      update("UPDATE asset SET is_pipeline_processed = TRUE WHERE id = ?", asset.persistedId)
    }
  }
  testApp.service.person.getById(dest.persistedId).numOfFaces shouldBe found(dest)
}

test("PROBE A2: a merge during an import, then its discard, takes a live asset from the count", Focused) {
  val dest: Person = testApp.service.person.addPerson(Person())
  val unfinished = testApp.service.library.persistAndIndex(testContext.makeAsset())
  testApp.service.person.addFace(makeFace(), unfinished, dest)
  val source: Person = testApp.service.person.addPerson(Person())
  assetWithFaces(source, isTriaged = false)

  testApp.service.person.merge(dest = dest, source = source)
  testApp.service.library.discardImport(unfinished)
  testApp.service.person.getById(dest.persistedId).numOfFaces shouldBe found(dest)
}
```

Observed:

```
PROBE A1: stored=1 real=3 listedHidden=Map() listedShown=Map(f054c60d-… -> 1)
- PROBE A1 … *** FAILED ***   1 was not equal to 3
PROBE A2: afterMerge=1 stored=0 real=1 listed=Map()
- PROBE A2 … *** FAILED ***   0 was not equal to 1
```

### FM-2 Discard is unguarded on the server, cannot be undone, and puts its Faces out of reach

- **Severity:** Medium. **Confidence:** High. **Confirmed by test.**
- **Where:** `altitude/src/altitude/core/routes/web/partial/PeopleActionController.scala:295-306`;
  `altitude/src/altitude/core/service/PersonService.scala:902-907` (`markAsBadMatch`), `:530-535`
  (`getAssetFacesForDetail` leaves bad matches out); `altitude/views/includes/results_title_inner.scala.html:83` (the
  only place the rule "fewer than 3 photos" exists).
- **Problem:** three things together.
  1. The rule that only a Person with fewer than three photos is discarded is a template condition. The route reads the
     Person with `getById` and sets the flag: no count check, no liveness check, no lock.
  2. Nothing sets the flag back: there is no route, and no screen shows a discarded Person's Faces. The Detail panel
     leaves them out, so they cannot be given to anyone, and a managed asset has no "detect again".
  3. The button's count is of assets outside the Trash, so a Person with 2 photos live and 48 in the Trash is offered
     Discard, and a restore then brings 48 photos back to a discarded Person (by reading, not run).
- **Failure scenario:** a tab shows "Unknown 9 · 2 photos · Discard". An import adds 300 photos to them, or another user
  names them "Anna". The user presses Discard in the stale tab: the server answers 200. Anna is gone from People, her
  name is free, her 302 photos show nobody in the Detail panel, and her next photo starts a new Unknown (FM-3). Only a
  hand-written SQL update brings her back.
- **Impact:** loss of user work (names, corrections) with no way back in the application. No file or row is lost.
- **Recommended solution:**
  - In `markAsBadMatch`: lock the Person (`lockLive`), read them again, refuse one who is no longer live (404) or has
    `MIN_FACES_THRESHOLD` photos or more (409), as the corrections refuse a stale view.
  - Give a way back. The cheapest: show a discarded Person's Faces in the Detail panel, marked "Discarded", with Change
    enabled. The server already moves a Face off a discarded Person correctly (probe M below: counts right, invariants
    kept). Or an Undo on the snackbar, as "Not the same person" has, with the name conflict handled.
- **Effort:** S for the guard, M for the way back.

Reproduction, appended to `PeopleActionControllerTests` (run with `env -u JAVA_HOME make test-focused-controllers`), and
to `FaceCorrectionTests` (SQLite):

```scala
test("PROBE D: Discard, Hide and results title on people the header offers no such button for", Focused) {
  testContext.persistRepository()
  val repoId = testContext.repository.persistedId
  login()
  withServer(App) { host =>
    val anna: Person = testApp.service.person.addPerson(Person(name = Some("Anna")))
    testContext.addTestFacesAndAssets(anna, assetCount = 5)
    val discard = peopleRoute(requests.delete, host, repoId, s"p/${anna.persistedId}")
    val after = testApp.service.person.getById(anna.persistedId)
    println(s"PROBE D1: ${discard.statusCode}, bad match: ${after.isBadMatch}, count ${after.numOfFaces}")

    val source: Person = testApp.service.person.addPerson(Person(name = Some("Gone")))
    val dest: Person = testApp.service.person.addPerson(Person(name = Some("Stays")))
    testContext.addTestFacesAndAssets(source)
    testContext.addTestFacesAndAssets(dest)
    testApp.service.person.merge(dest = dest, source = source)
    val hide = peopleRoute(requests.put, host, repoId, s"p/${source.persistedId}/hide")
    val discardGone = peopleRoute(requests.delete, host, repoId, s"p/${source.persistedId}")
    val title = peopleRoute(requests.get, host, repoId, s"p/${source.persistedId}/title")
    val results = requests.get(s"$host/htmx/search/r/$repoId", params = Map("personId" -> source.persistedId),
      headers = Map("Accept-Encoding" -> "identity"), cookies = testContext.cookies, check = false)
    println(s"PROBE D2: hide ${hide.statusCode}, discard ${discardGone.statusCode}, title ${title.statusCode}, " +
      s"results ${results.statusCode} names Gone: ${results.text().contains("Gone")}")
    discard.statusCode shouldBe 409
  }
}

test("PROBE M: a Face of a discarded person is in no panel, yet the move off them works", Focused) {
  val discarded = person()
  val asset = testContext.persistAsset()
  val first = face(discarded, asset)
  face(discarded, testContext.persistAsset())
  val anna = person(Some("Anna"))
  face(anna, testContext.persistAsset())
  testApp.service.person.markAsBadMatch(getPerson(discarded.persistedId))

  val shown = testApp.service.person.getAssetFacesForDetail(asset.persistedId)
  val moved = Try(testApp.service.person.moveFace(first.persistedId, FaceTarget.ExistingPerson(anna.persistedId)))
  println(s"PROBE M: panel shows ${shown.size}; move: ${moved.map(m => (m.target.numOfFaces, m.source.numOfFaces))}")
}
```

Observed:

```
PROBE D1: discard of a named person with 5 assets -> 200, bad match: true, count 5
PROBE M: panel shows 0 faces of the asset; discarded is assignable: false
PROBE M: move off the discarded person: Success(target count 2, source count 1)
PROBE M: violations after: List()
```

### FM-3 A discarded face comes back as a new Unknown person at the next import

- **Severity:** Medium. **Confidence:** High on the behavior (**confirmed by test**); the intent is a design question.
- **Where:** `altitude/src/altitude/core/dao/sqlite/FaceDao.scala:61`, `altitude/src/altitude/core/dao/postgres/FaceDao.scala:34`
  (bad matches are no candidates); `altitude/src/altitude/core/service/FaceRecognitionService.scala:108-110` (no
  candidate starts a Person); `altitude/views/htmx/discard_person_dialog.scala.html:17` (the promise).
- **Problem:** the dialog says Discard will "exclude them from future face matching". What is excluded is the Person as a
  candidate. So a later detection of the same face finds nobody and, being enrolled, starts "Unknown N+1", which then
  collects every later one until the user discards that too.
- **Failure scenario:** a poster, a statue or a stranger appears in the background of a room. The user discards "Unknown
  12". The next import of photos from that room creates "Unknown 31" with the same face. One Discard per return, for as
  long as photos of the place arrive.
- **Impact:** the tool for removing noise from People does not remove it. The discarded Faces' rows, vectors and files
  are kept until their assets are purged, for no use.
- **Recommended solution:** keep a discarded Person's enrolled Faces as candidates and drop a detection that the vote
  gives to one, as a match-only detection with no match is dropped. In code: leave `is_bad_match` out of recognition's
  `nearest` (keep it in the Suggested and merge-suggestion filters), and in `lockedOwners` treat a winner who is a bad
  match as "nobody's" instead of searching again. Otherwise reword the dialog to say what happens.
- **Effort:** M (the vote, both engines' statements, tests, the guide's table).

Reproduction, appended to `PersonServiceTests`:

```scala
test("PROBE B: a face like a discarded person's starts a new person", Focused) {
  val vector = TestContext.unitVector(1)
  val discarded: Person = testApp.service.person.addPerson(Person())
  testContext.addTestFace(discarded, testContext.persistAsset(), vector)
  testApp.service.person.markAsBadMatch(discarded)

  val first = testApp.service.faceRecognition.recognizeFace(TestContext.detectedFace(vector))
  first.map(_.persistedId) shouldBe None
}
```

Observed: `Some("4e719915-…") was not equal to None`; the new Person is "Unknown 6".

### FM-4 The Change combobox loads every live Person on each opening

- **Severity:** Medium. **Confidence:** High. **Confirmed by test** (measured). READINESS records the People tab as
  unbounded (`docs/READINESS.md:299`); this list is not recorded, and is the larger one in practice.
- **Where:** `altitude/src/altitude/core/dao/jdbc/PersonDao.scala:177-185` (`getAssignable`, no limit and no count
  test); `altitude/src/altitude/core/service/PersonService.scala:570-576`; `altitude/views/htmx/assignable_people.scala.html:26-36`;
  `altitude/static/js/alpine/components/face-combobox.js:273-290` (fetched on every `open()`), `:21` (50 shown).
- **Problem:** each press of Change fetches and parses the whole list, then shows 50. The list is every live Person, so
  it includes each Unmatched one, and those are most people: the 125 sample photos made 224 people, 222 of them seen
  once.
- **Failure scenario:** a Library of event photos with 20,000 people. Measured on SQLite: 119 ms to read, 84 ms to
  render, **7.1 MiB of HTML** per opening, before the browser parses 20,000 nodes and folds 20,000 name keys. A user
  correcting faces opens it for every Face.
- **Impact:** the main correction control gets slow exactly in the Libraries that need the most corrections.
- **Recommended solution:** send the Suggested group and the named people at once (named people are few), and find the
  unnamed ones by a typed query on the server (`name_key` prefix, limit 50). Whoever has no Face left could also leave
  the unnamed part of the list (FM-7).
- **Effort:** M.

Measurement, appended to `FaceCorrectionTests`:

```scala
test("PROBE Q: the Change list with many people", Focused) {
  val asset = testContext.insertAsset()
  testApp.txManager.withTransaction {
    (1 to 20000).foreach(i => testContext.addTestFace(person(), asset, TestContext.unitVector(i % 50)))
  }
  val started = System.nanoTime
  val assignable = testApp.service.person.assignablePeople(None)
  val read = System.nanoTime
  val html = htmx.html.assignable_people(people = assignable.others, suggested = assignable.suggested).body
  println(f"read ${(read - started) / 1e6}%.0f ms, render ${(System.nanoTime - read) / 1e6}%.0f ms, " +
    s"${html.getBytes("UTF-8").length / 1024} KiB")
}
```

Observed: `20000 people: read 119 ms, render 84 ms, 7263 KiB of HTML`. The People tab with every bucket on, the known
item: 237 ms and 34,353 KiB.

### FM-5 Nothing records which model made a stored embedding

- **Severity:** Medium if the model ever changes, none until then. **Confidence:** Medium. **Confirmed by reading.**
- **Where:** `altitude/resources/migrations/postgres/all.sql:475-501` and `sqlite/all.sql:482` (no model column, no
  system value); `altitude/src/altitude/core/util/ModelFiles.scala:261` (a file in place is checked by size alone).
- **Problem:** vectors of two embedding models are not comparable, and nothing tells them apart or refuses to compare
  them. READINESS already expects a change of model for the licence (`docs/READINESS.md:421`).
- **Failure scenario:** a release pins another ArcFace file. Every Library keeps its old vectors. New faces match no old
  Person, or match at random, and each starts a new Unknown; nothing warns.
- **Impact:** silent, Library-wide loss of matching after such an upgrade.
- **Recommended solution:** stamp the model's identity (its pinned SHA-256) in the system metadata when the first Face is
  stored, and refuse at startup, with a clear message, a database whose stamp differs from the pin. Re-embedding from the
  stored aligned crops is then a separate, larger job (a Video's vector is a centroid, so it cannot be recomputed from
  its crop, as `docs/faces.md` notes).
- **Effort:** S for the stamp and the refusal, L for re-embedding.

### FM-6 Hide, Show, Discard, the title and the results page act on people who are no longer live

- **Severity:** Low. **Confidence:** High. **Confirmed by test** (probe D above).
- **Where:** `altitude/src/altitude/core/routes/web/partial/PeopleActionController.scala:74-81` (title), `:282-319` (hide, discard, show);
  `altitude/src/altitude/core/routes/web/partial/SearchResultsController.scala:495-496` (`personOf` reads with
  `getById`); `altitude/src/altitude/core/service/PersonService.scala:832` (`setFaceAsCover` locks and throws the liveness away).
- **Problem:** the rename and merge routes read with `getLiveInRepository` and answer 404 for a Person merged away or
  discarded. These do not.
- **Failure scenario:** two tabs. One merges "Gone" into "Stays". The other, still on Gone's results, reloads: it gets
  Gone's title with name and cover over no photos, and Hide and Discard both answer 200 and write the dead row.
  Observed: `PROBE D2: merged-away: hide 200, discard 200, title 200, results 200 names Gone: true`. A cover can be set
  on a discarded Person (probe C: `Success`).
- **Impact:** a confusing dead page and writes that mean nothing. No live data is harmed.
- **Recommended solution:** use `getLiveInRepository` in the three writes and in `setFaceAsCover`. For the results page,
  answer the 404 the page already handles for a folder that is gone, or store whom a Person was merged into and send the
  search there.
- **Effort:** S.

### FM-7 People nobody can remove: named with no Face, and unnamed with every asset in the Trash

- **Severity:** Low. **Confidence:** High. **Confirmed by reading.**
- **Where:** `altitude/src/altitude/core/service/PersonService.scala:355` and `altitude/src/altitude/core/service/LibraryService.scala:1105-1113` (a purge keeps a named
  Person with no Face); `altitude/src/altitude/core/dao/jdbc/PersonDao.scala:110-140` (the People tab lists `num_of_faces > 0`),
  `:177-185` (Change lists all).
- **Problem:** a named Person whose last Face went with a purge keeps their row "for a Face to be given to them again".
  They are on no pane of the People tab and in no search option, so no screen can rename, merge or remove them; they
  stay in every Change list and hold their name. An unnamed Person whose assets are all in the Trash is listed in Change
  the same way, with no cover, until the purge.
- **Failure scenario:** a user names 200 people in a trial import, empties the Library and starts over. Change offers 200
  names with no photos for good, and a rename to one of them is refused with an offer to merge into someone the user
  cannot see.
- **Recommended solution:** list people with no Face outside the Trash in a pane of their own (or in Hidden), with a
  Delete; or delete a named Person with their last Face on a purge, as a correction already does.
- **Effort:** S to M.

### FM-8 Rename, Hide and Discard write without the Person's lock or a second look

- **Severity:** Low. **Confidence:** Medium. **Plausible, not verified** (needs two PostgreSQL connections).
- **Where:** `altitude/src/altitude/core/service/PersonService.scala:859-874` (`updateName`), `:895-907` (`setVisibility`,
  `markAsBadMatch`); `altitude/src/altitude/core/routes/web/partial/PeopleActionController.scala:134-135, 184`.
- **Problem:** the route reads the Person live, then `updateName` writes by ID in another transaction, under the name's
  lock alone. A merge that commits between the two makes the write land on the merged-away row. The corrections
  (`nameFacePerson`) lock and re-read; the People tab's rename does not.
- **Failure scenario:** user A renames "Unknown 5" to "Anna" while user B merges Unknown 5 into "Unknown 8". A is told
  the name was saved; the merged Person is still "Unknown 8".
- **Recommended solution:** one service method that locks the name, then the Person (`lockLive`), reads again and
  writes, shared by the route and `nameFacePerson`.
- **Effort:** S.

### FM-9 The contract with detection is assumed, not checked

- **Severity:** Low. **Confidence:** Medium. **Confirmed by reading.**
- **Where:** `altitude/src/altitude/core/service/FaceRecognitionService.scala:25-26` (`cosineDistance` is one less the
  dot product, right for unit vectors only); `altitude/src/altitude/core/service/PersonService.scala:129-153` (`addFace` checks
  neither length nor norm).
- **Problem:** matching compares an asset's own detections by dot product and stored Faces by the engine's cosine
  distance. The two agree only while every vector has unit length, which detection guarantees today and nothing checks.
  SQLite stores a vector as a BLOB of any length. The suite's own fixtures store unnormalized vectors
  (`altitude/test/src/altitude/core/integration/FaceCorrectionTests.scala:30`).
- **Recommended solution:** `require` 512 values and a norm within a small tolerance of 1 in `addFace`, and normalize the
  fixtures.
- **Effort:** S.

### FM-10 Dead and test-only members

- **Severity:** Low (maintainability). **Confidence:** High. **Confirmed by reading** (no caller under `altitude/src`).
- **Where:** `altitude/src/altitude/core/models/Person.scala:33-51` (`_faces`, `addFace`, `setFaces`, `clearFaces`,
  `getFaces`, `hasFaces`; `addPerson` reads the always-empty set, `altitude/src/altitude/core/service/PersonService.scala:157-161`);
  `altitude/src/altitude/core/models/Face.scala:22` (`personLabel`); in `PersonService.scala`, `getAll` (`:909`),
  `getInBuckets` (`:915`), `getPeopleForAsset` (`:332`), `getAssetFaces` (`:322`), `suggestedPeople` (`:548`) and
  `getFaceById` (`:103`); `PersonDao.getAll` (`altitude/src/altitude/core/dao/jdbc/PersonDao.scala:90-101`), which also lists discarded people.
- **Problem:** a mutable Face set inside a case class that equality ignores, and service methods that only tests call,
  some with rules that differ from production's (`getAll`).
- **Recommended solution:** delete them, and point the tests at the methods the routes use.
- **Effort:** S.

### Already known, not counted as findings

- A Guest is served any Face's crop: `docs/READINESS.md:122`. Path IDs are not checked as UUIDs: `:121`. The People tab
  is unbounded: `:299`. Face files can outlive their rows: `:244`. The face model's licence: `:421`.
- `triage/bugs.md`: cover faces not reachable by keyboard; no drop highlight on the person header; focus lost after a
  merge and after Show; the merge modal's "(1 faces)".
- `docs/faces.md`: merge suggestions average only the people of the 200 nearest Faces; a merge does not pass on "not the
  same person" answers; a removed Face is found again by a refresh.

## Improvement opportunities

- **Fix the merge count by counting Faces** (FM-1). It removes a documented caveat, a comment and a test that pins wrong
  behavior, and makes the count's definition one rule everywhere.
- **Make "live" one read.** The same three states are tested by `getById`, `getLiveInRepository`, `lockAndGetLive` and
  ad hoc `Query` flags. A `PersonService.requireLive(id)` used by every route that acts on a Person would have prevented
  FM-2's missing guard, FM-6 and FM-8.
- **Say in the merge modal that the destination is Hidden.** The rename dialog's offer does; a drop onto a hidden Person
  merges a visible, named Person into them without a word, and the name leaves the Matched list.
- **The cover picker offers the 24 best-scored Faces** (`altitude/src/altitude/core/routes/web/partial/PeopleActionController.scala:90`). A Person with hundreds of
  photos cannot choose any other. A "more" step would do.
- **Label numbers are global.** `person_label` is one sequence for every Library, so a Library's first Person may be
  "Unknown 4812". Cosmetic.

**Worth preserving**

- Settling the Person in the same transaction as the Face, through few methods, with no repair job. The random walk
  found no path that breaks it.
- `assign`, `vote`, `cluster`, `mergeClusters` and `mergeSuggestions` as pure functions with their own unit tests.
- The lock discipline: people before Faces, in ID order, read again once locked, `undoingIf` where the set changed, and
  the guide's table of what each writer takes.
- One rule for who can be matched, applied in SQL on both engines through `PeopleFilter`.
- The exact scan on SQLite. It is fast enough: 6 ms per search and 17 ms per merge-suggestions read at 20,000 Faces.
- How a correction is refused (400, 404, 409) telling the client what to do, and the two picks a merge takes in the
  Change combobox.
- `recoverable_cover`: covers leave the Trash's Faces and come back, without a cover ever resting on a recycled asset.
- Library scoping: every hand-written statement of `FaceDao` and `PersonDao` carries `repository_id`.

## Testing gaps

1. **No test checks the invariants across operations.** Each suite checks one operation. The random walk in the appendix
   is cheap (12,000 steps in 70 s on SQLite) and would have caught FM-1 the day it was written. Adopt it, seeded, with
   the merge guard removed once FM-1 is fixed.
2. **Hide, Show and Discard have no controller test of what they do**, only the 404 for a foreign ID
   (`altitude/test/src/altitude/core/controller/PeopleActionControllerTests.scala:1104`). Add: Discard of a Person with three photos or more, of one merged away,
   of one already discarded; Hide and Show of one merged away.
3. **Discard followed by recognition of the same face** (FM-3) is tested nowhere; the existing test
   (`altitude/test/src/altitude/core/integration/FaceRecognitionServiceTests.scala:112`) keeps a second, live Person at the same vector, so it never sees the new
   Unknown.
4. **The merge-during-import test pins the defect** (`altitude/test/src/altitude/core/integration/PersonServiceTests.scala:1496`). Replace it with A1 and A2.
5. **No two-thread PostgreSQL test for a rename, a Hide or a Discard against a merge** of the same Person (FM-8), though
   every other pair of writers has one.
6. **No test over real photos asserts that different people stay apart.** The suite's real images are a handful. A slow
   test over the sample images (125 photos, 92 s) asserting no Person spans two known identities would guard the
   thresholds and any model change.
7. **The plan's own check was not kept**: `plans/done/merge-suggestions.md` asks to time `mergeSuggestions` at 50,000
   Faces on both engines and to compare its answers with averaging everyone. No such test or figure is in the tree.
8. **The Change list's size** has no test or budget (FM-4).

## Recommended priorities

1. **FM-1**, the merge count: an hour's change, verified, and it removes the one way the stored numbers go wrong.
2. **FM-2**, the Discard guard on the server (S), then the way back for discarded Faces (M).
3. **FM-3**, decide what Discard means; either make it hold or reword the dialog.
4. **FM-4**, the Change list, before a Library of group photos meets it.
5. Adopt the random walk as a test (gap 1), then FM-6 and FM-8 together through one "live" read.
6. **FM-5**, the model stamp, before any release changes the face model.
7. FM-7, FM-9, FM-10 as cleanup.

## Remaining uncertainties

- **PostgreSQL was not run**, as instructed. Not verified there: the HNSW search (approximate, half precision, filtered
  inside the index scan), `avg(vector)` for merge suggestions, the timings, and every lock interleaving. The lock order
  was reviewed by reading against `docs/concurrency.md`, and I found no path that takes Faces before people or people
  out of ID order. The random walk is sequential, so it says nothing about races.
- **No browser was used.** The People tab's drag and drop, Split view, the Change combobox, the suggestions panel and
  focus handling were read, not exercised. Their JS tests were not run.
- **No scratch instance was started.** HTTP behavior was checked through the controller suite, which serves the real
  routes over a local port. Port 8102 was not used.
- **Recall was not assessed.** The sample photos are almost all of different people, so they show that strangers stay
  apart (224 people from 227 faces; the two Persons with two photos each are, by their crops, the same model in two
  photos), not how often one person is split in two.
- **Videos through the real models** were not run by me; the walk's Videos carry test Faces.
- **External folders**: removal, return and Restore reach the same count and cover methods, but I relied on their own
  suites and did not put them in the walk. Curation's recycle likewise.
- FM-3's fix has a cost I did not measure: a real face within the threshold of a discarded one would be dropped
  silently.

**State left behind.** Every experiment is reverted: `git status --short` prints nothing, on the review commit and on
the worktree's own branch, which is checked out again. No commit was made. The worktree's Mill daemon was shut down. No
application instance was started. Probe logs and the saved diff of the probes are in the review session's scratch
folder, `/private/tmp/claude-501/s/657177454947/scratchpad/agents/face-matching/`, which a reboot clears.

## Appendix: the random walk

Appended to `FaceCorrectionTests` (it uses the suite's `person`, `face`, `getPerson`, `VIDEO`), run with
`env -u JAVA_HOME make test-focused-sqlite`. The listing below is the harness that ran with its log strings and the
step statistics cut short, and was not compiled again in this form; the exact text that ran is
`/private/tmp/claude-501/s/657177454947/scratchpad/agents/face-matching/walk-harness.scala.txt`. Runs made:

| Run | Merges while an import is in flight | Code | Steps | Result |
|---|---|---|---|---|
| W1 | no imports at all | as committed | 12 seeds × 220 | no violation |
| W2 | skipped | as committed | 40 seeds × 300 | no violation |
| W2 | allowed (830 merges) | with FM-1's fix | 40 seeds × 300 | no violation |

The one adjustment to the invariants: a discarded Person is not required to have a cover (`restoreCovers` gives covers
back to live people only, which harms nothing, as no list shows a discarded Person).

Invariants, checked after every step:

- I1: `num_of_faces` equals the number of distinct assets outside the Trash the Person has a Face on (0 for one merged
  away).
- I2: a cover is the Person's own Face on an asset outside the Trash.
- I3: a live Person with a Face outside the Trash has a cover.
- I4: no unnamed Person, merged-away ones aside, is left with no Face.
- I5: a Person has at most one Face on a Video.

```scala
private def rows(sql: String, values: Any*): List[Map[String, AnyRef]] = testApp.txManager.asReadOnly(query(sql, values*))
private def str(row: Map[String, AnyRef], key: String): String = String.valueOf(row(key))
private def num(row: Map[String, AnyRef], key: String): Int = row(key).asInstanceOf[Number].intValue

private def violations(repoId: String): List[String] = {
  val counts = rows(
    """SELECT p.name, p.num_of_faces AS stored,
              (SELECT COUNT(DISTINCT f.asset_id) FROM face f JOIN asset a ON a.id = f.asset_id
                WHERE f.person_id = p.id AND a.is_recycled = FALSE) AS live
         FROM person p WHERE p.repository_id = ?""", repoId)
    .filter(r => num(r, "stored") != num(r, "live"))
    .map(r => s"I1 count: [${str(r, "name")}] stored ${num(r, "stored")} live ${num(r, "live")}")
  val coverWrong = rows(
    """SELECT p.name FROM person p JOIN face f ON f.id = p.cover_face_id JOIN asset a ON a.id = f.asset_id
        WHERE p.repository_id = ? AND p.is_deleted = FALSE AND (f.person_id <> p.id OR a.is_recycled = TRUE)""", repoId)
    .map(r => s"I2 cover not theirs or in the Trash: [${str(r, "name")}]")
  val coverMissing = rows(
    """SELECT p.name FROM person p
        WHERE p.repository_id = ? AND p.is_deleted = FALSE AND p.is_bad_match = FALSE AND p.cover_face_id IS NULL
          AND EXISTS (SELECT 1 FROM face f JOIN asset a ON a.id = f.asset_id
                       WHERE f.person_id = p.id AND a.is_recycled = FALSE)""", repoId)
    .map(r => s"I3 no cover with a Face outside the Trash: [${str(r, "name")}]")
  val faceless = rows(
    """SELECT p.name FROM person p WHERE p.repository_id = ? AND p.is_deleted = FALSE AND p.is_named = FALSE
          AND NOT EXISTS (SELECT 1 FROM face f WHERE f.person_id = p.id)""", repoId)
    .map(r => s"I4 unnamed with no Face: [${str(r, "name")}]")
  val twoOnVideo = rows(
    """SELECT f.person_id, f.asset_id FROM face f JOIN asset a ON a.id = f.asset_id
        WHERE f.repository_id = ? AND a.media_type = 'video' GROUP BY f.person_id, f.asset_id HAVING COUNT(*) > 1""", repoId)
    .map(r => s"I5 two Faces of [${str(r, "person_id")}] on video [${str(r, "asset_id")}]")
  counts ++ coverWrong ++ coverMissing ++ faceless ++ twoOnVideo
}

private def randomWalk(seed: Int, steps: Int, inFlight: Boolean): Option[String] = {
  val random = new Random(seed)
  val repoId = testContext.repository.persistedId
  val names = List("Ann", "Bob", "Cyd", "Dee")
  val log = scala.collection.mutable.ListBuffer.empty[String]
  def pick[T](xs: List[T]): Option[T] = if (xs.isEmpty) None else Some(xs(random.nextInt(xs.size)))
  def some[T](xs: List[T]): Set[T] = random.shuffle(xs).take(1 + random.nextInt(3)).toSet

  def live: List[String] =
    rows("SELECT id FROM person WHERE repository_id = ? AND is_deleted = FALSE AND is_bad_match = FALSE ORDER BY id", repoId)
      .map(str(_, "id"))
  def liveFaces: List[(String, String, String)] = rows(
    """SELECT f.id, f.person_id, f.asset_id FROM face f JOIN asset a ON a.id = f.asset_id JOIN person p ON p.id = f.person_id
        WHERE f.repository_id = ? AND a.is_recycled = FALSE AND a.is_pipeline_processed = TRUE AND p.is_bad_match = FALSE
        ORDER BY f.id""", repoId).map(r => (str(r, "id"), str(r, "person_id"), str(r, "asset_id")))
  def liveAssets: List[(String, String)] = rows(
    "SELECT id, media_type FROM asset WHERE repository_id = ? AND is_recycled = FALSE AND is_pipeline_processed = TRUE ORDER BY id",
    repoId).map(r => (str(r, "id"), str(r, "media_type")))
  def trashed: List[String] = rows(
    "SELECT id FROM asset WHERE repository_id = ? AND is_recycled = TRUE AND is_purged = FALSE ORDER BY id", repoId).map(str(_, "id"))
  def unfinished: List[String] =
    rows("SELECT id FROM asset WHERE repository_id = ? AND is_pipeline_processed = FALSE ORDER BY id", repoId).map(str(_, "id"))
  def hasFaceOn(personId: String, assetId: String): Boolean =
    rows("SELECT id FROM face WHERE person_id = ? AND asset_id = ?", personId, assetId).nonEmpty
  def assetOf(id: String): Asset = testApp.service.asset.getById(id)
  val people = testApp.service.person

  def addFaceTo(asset: Asset, isVideo: Boolean): String = {
    val known = if (random.nextInt(10) < 6) pick(live) else None
    known match {
      case Some(personId) if isVideo && hasFaceOn(personId, asset.persistedId) => "face: skipped, one per video"
      case _ =>
        val owner = known.map(getPerson).getOrElse(person())
        face(owner, asset, detectionScore = random.nextDouble(), quality = 10 + random.nextInt(15),
          frameTimeMs = Option.when(isVideo)(random.nextInt(9000).toLong))
        s"face of ${owner.name.get} on ${asset.persistedId.take(4)}"
    }
  }

  def step(): String = random.nextInt(100) match {
    case n if n < 28 =>
      if (random.nextBoolean() || liveAssets.isEmpty) {
        val asset = testContext.insertAsset()
        val isVideo = random.nextInt(10) < 3
        if (isVideo) testContext.setAssetType(asset.persistedId, VIDEO)
        addFaceTo(asset, isVideo)
      } else {
        val (assetId, mediaType) = pick(liveAssets).get
        addFaceTo(assetOf(assetId), mediaType == "video")
      }
    case n if n < 40 =>
      pick(liveFaces).fold("move: no face") { case (faceId, owner, _) =>
        val target =
          if (random.nextInt(10) < 7) pick(live.filterNot(_ == owner)).map(FaceTarget.ExistingPerson(_))
          else pick(names).map(FaceTarget.Named(_))
        target.fold("move: no target") { to => people.moveFace(faceId, to); s"move ${faceId.take(4)} to $to" }
      }
    case n if n < 48 =>
      pick(liveFaces).fold("remove: no face") { case (faceId, _, _) => people.removeFace(faceId); s"remove ${faceId.take(4)}" }
    case n if n < 56 =>
      val two = random.shuffle(live).take(2)
      // Until FM-1 is fixed: || (inFlight && unfinished.nonEmpty)
      if (two.size < 2) "merge: skipped"
      else {
        people.merge(dest = getPerson(two.head), source = getPerson(two(1)), takeSourceName = random.nextBoolean())
        s"merge ${two(1).take(4)} into ${two.head.take(4)}"
      }
    case n if n < 66 =>
      val ids = some(liveAssets.map(_._1))
      if (ids.isEmpty) "recycle: none" else { testApp.service.library.recycleAssets(ids); s"recycle ${ids.map(_.take(4))}" }
    case n if n < 76 =>
      val ids = some(trashed)
      if (ids.isEmpty) "restore: none" else { testApp.service.library.restoreRecycledAssets(ids); s"restore ${ids.map(_.take(4))}" }
    case n if n < 80 =>
      // The people steps of the purge queue: DeletePersonFilesFlow, then the delete
      pick(trashed).fold("purge: none") { id =>
        testApp.service.asset.updateById(id, Map(altitude.core.FieldConst.Asset.IS_PURGED -> true))
        people.moveCoversOff(Set(id))
        testApp.service.library.deletePurgedAsset(id)
        s"purge ${id.take(4)}"
      }
    case n if n < 84 =>
      pick(liveFaces).fold("cover: no face") { case (faceId, owner, _) => people.setFaceAsCover(owner, faceId); "cover" }
    case n if n < 88 =>
      pick(live).fold("rename: nobody") { id => people.updateName(getPerson(id), pick(names).get); "rename" }
    case n if n < 90 =>
      pick(live).fold("hide: nobody") { id => people.setVisibility(getPerson(id), random.nextBoolean()); "hidden" }
    case n if n < 91 =>
      pick(live).fold("discard: nobody") { id => people.markAsBadMatch(getPerson(id)); "discard" }
    case n if n < 94 =>
      pick(liveFaces).fold("nameFace: no face") { case (faceId, owner, _) =>
        people.nameFacePerson(faceId, owner, pick(names).get); "nameFace"
      }
    case n if n < 97 =>
      // Until FM-1 is fixed: skipped as the merge is
      (for ((faceId, owner, _) <- pick(liveFaces); dest <- pick(live.filterNot(_ == owner))) yield {
        people.mergeFacePerson(faceId, owner, dest); "mergeFace"
      }).getOrElse("mergeFace: none")
    case _ => "noop"
  }

  def detections(): altitude.core.models.DetectedFaces =
    altitude.core.models.DetectedFaces(
      List.fill(random.nextInt(3))(TestContext.detection(TestContext.unitVector(100 + random.nextInt(6)), random.nextInt(4) > 0)))

  // The import's own path: an unfinished asset recognized, then completed or discarded; and a refresh's replacement
  def importStep(): String = random.nextInt(4) match {
    case 0 =>
      val asset = testApp.service.library.persistAndIndex(testContext.makeAsset())
      testApp.service.faceRecognition.recognizeAndStore(asset, detections())
      s"in flight ${asset.persistedId.take(4)}"
    case 1 => pick(unfinished).fold("complete: none") { id => testApp.service.library.completeImport(assetOf(id)); "complete" }
    case 2 => pick(unfinished).fold("discardImport: none") { id => testApp.service.library.discardImport(assetOf(id)); "discardImport" }
    case _ =>
      pick(liveAssets.filter(_._2 != "video")).fold("refresh: none") { case (id, _) =>
        people.purgeFaceFiles(testApp.service.faceRecognition.replaceFaces(assetOf(id), detections()))
        s"refresh ${id.take(4)}"
      }
  }

  (1 to steps).iterator.map { i =>
    val done =
      try (if (inFlight && random.nextInt(100) < 20) importStep() else step())
      catch {
        case e @ (_: NotFoundException | _: ValidationException | _: IllegalOperationException | _: DuplicateException) =>
          s"refused (${e.getClass.getSimpleName})"
        case e: Exception => s"UNEXPECTED ${e.getClass.getName}: ${e.getMessage}"
      }
    log += s"$i: $done"
    val broken = violations(repoId) ++ Option.when(done.startsWith("UNEXPECTED"))(done)
    Option.when(broken.nonEmpty)(s"seed $seed step $i:\n  ${broken.mkString("\n  ")}\n  ${log.takeRight(14).mkString("\n  ")}")
  }.collectFirst { case Some(report) => report }
}

test("PROBE W2: random walk with imports in flight and refreshes", Focused) {
  val found = (1 to 40).iterator.map(seed => randomWalk(seed, steps = 300, inFlight = true)).collectFirst { case Some(r) => r }
  found.foreach(println)
  found shouldBe None
}
```

Step counts of the last run: face 2787, move 1071, recycle 931, restore 921, merge 830, remove 775, refresh 604, in
flight 604, discardImport 604, complete 571, purge 382, cover 333, discard 91, refused 974 (the documented refusals),
unexpected 0.
