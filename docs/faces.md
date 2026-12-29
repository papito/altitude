# Faces: detection and recognition

## Do

- **Settle the Person in the transaction that adds, moves or removes a Face**: count, cover, and the row when no Face is
  left (**People**). Use `PersonService`'s `addFace`, `moveFace`, `merge`, `moveCoversOff` and `deleteAssetFaces`;
  no job repairs a count later. After `deleteAssetFaces`, delete the emptied rows yourself
  (`deleteUnnamedPeopleWithoutFaces`). Read the Person before you delete a Face: the delete sets their cover to NULL,
  and nothing then says they had one.
- **Lock the people before their Faces**, with `PersonService.lockLive`, or `lockAssetPeople` after the assets are
  locked (**Lock order**, `docs/concurrency.md`). Read the Faces and people again under the locks (**Adding a lock**,
  `docs/concurrency.md`).
- **Keep one Face per Person per Video** on every path that gives a Person a Face (**Videos**). An image may hold two.
- **In recognition, a match-only Face never starts a Person and is never a candidate** (**Faces**): a poor face's vector
  drifts, so it would start an Unknown person who draws in other poor faces. Never derive a tier from `quality`, or tier
  stored Faces again.
- **Every search of near Faces takes the same people**, on both engines: enrolled Faces of the context's Library, of
  people neither a bad match nor merged away. Hidden people stay in, except in merge suggestions. Filter in the SQL by a
  `PeopleFilter` (`dao/jdbc/FaceDao`): a filter after the limit leaves too few candidates.
- **Detect outside a transaction**, which would hold SQLite's one write connection through a slow step.
- **Recognize one asset of a Library at a time, in upload order** (`RecognizeFacesFlow`), so a face can join the Person
  that an earlier photo of the upload started.
- **Store new Faces inside `FaceRecognitionService.withImages`**, which writes their images first, and call
  `discardDetected` if you give up after a failure. A stored Face then always has its image.
- **Delete a Face's image after the commit**: `txManager.afterCommit` of `purgeLostFaceFiles`, which also waits out
  **The hold** (`docs/library-operations.md`). Only a purge and an import's discard delete it before the row
  (`purgeFaceFiles`).
- **Give a new crop a new Face ID**: a Face's image is served as immutable.
- **Set a Person's name only through `PersonService`**: `validName`, under `PersonDao.lockName`, taken before any people
  lock. A rename and a move that creates the same name then take turns, rather than fail on `person_01`.
- **Settle or delete an asset's Faces from `getAllAssetFaces`**: `getAssetFaces` and `getFacesOfAssets` leave out hidden
  and bad-match people.

## Faces

A Face always belongs to a Person: a detection that is nobody's is dropped. Its tier is set at import and stored
(`face.is_enrolled`), so a changed threshold applies only to new Faces:

- **Enrolled**: quality at least `face.quality.enroll_threshold` and, in a Video, seen in
  `video.faces.min_cluster_frames` frames. It may start a Person and is a candidate for later faces.
- **Match-only**: otherwise, quality at least `face.quality.keep_threshold`. It can only join a Person.
- A face below that is dropped before matching.

Also:

- `quality` is the length of the ArcFace vector, not the detector's score or Face sharpness. Beyond the two thresholds,
  compare it only between Faces of one Person: sharp faces differ by identity.
- Curation alone reads eye openness (**Curation**, `docs/sequences.md`). A Video's Face has none, nor has one whose eyes
  the face mesh cannot read.
- A `Face` read from the database has empty `features`: use `FaceDao.getFeatures`.
- `face.checksum` is of the full-size crop, which is not kept, so it does not match the stored image.

## Detection

- Boxes are in the pixels of the upright image, as the Face highlights and the Edit's geometry expect.
  `ImageUtil.matFromBytes` applies the EXIF orientation: turn an image decoded any other way first.
- The threads share one ArcFace net through a `NetPool`: a borrow within a borrow deadlocks.
- A new network, or a second ArcFace net, changes what an import costs: update the budget in `util/ImportParallelism`,
  which sets the number of import threads.

## Recognition

- **Lock all the winners before storing the first Face** (`FaceRecognitionService.lockedOwners`). Locks taken Face by
  Face follow detection order and deadlock with a recycle, correction, merge or purge. Do not lock a vote's losers, or
  their corrections wait for the import.
- Keep `assign`, `vote`, `cluster` and `mergeClusters` pure functions of the companion object, tested without a
  database. Test vectors: **People and faces** (`docs/testing-patterns.md`).
- A mistake in the per-engine search (`FaceDao.nearest`) fails no compile: read its comments first. On PostgreSQL the
  inner filter must also keep `is_enrolled`, the predicate of the partial index `face_03`. Run searches under **Vector
  search wrappers** (`docs/database.md`).
- A refresh that detects again (**A file that was rewritten**, `docs/external-folders.md`) goes through `replaceFaces`,
  which matches the new Faces while the former ones can still vote. Only that keeps a person, with their name; nothing
  else of a correction survives.

## Videos

Each cluster of the detections in a Video's Sampled frames is one Face (`detectInVideo`).

- Its crop, box, Frame time and quality are its best detection's, but its vector is the centroid of them all: it cannot
  be computed again from the crop.
- With `video.faces.min_cluster_frames` at its default of 2, a clip no longer than the sample interval enrolls nobody.
- A change of pose can split a person into two clusters. An import drops the one of lower quality. A move or a merge
  keeps the better Face (the receiver's on a tie), deletes the other with its image, and moves the receiver's cover off
  the loser to the survivor.

## People

A Person is live unless merged away (`is_deleted`) or a bad match (`is_bad_match`, set by Discard). Both keep their row
but free their name.

- Hidden people are matched, and listed (marked) on the People tab, in Change's list and in the Detail panel. Search
  text, the people filter and Curation's checks leave them out.
- Unnamed people are also left out of search text and the people filter.
- Bad-match and merged-away people are never matched or listed.
- A template that draws a Person's cover draws the `.no-cover` placeholder where there is none.
- An unnamed Person is named "Unknown 42", under the same unique index (`person_01`), so `validName` refuses that form.
  Other name rules: **Names** (`docs/organizing.md`).

### The count of a Person

`person.num_of_faces` is, despite its name, the number of assets outside the Trash on which the Person has a Face,
triaged ones included. Two Faces on one image count once: check `FaceDao.hasFaceOfPerson` before you change it.

- Assets entering or leaving the Trash (Recoverable ones too) move it through `recycleFacesForAssets` and
  `restoreFacesForAssets`, for the assets that really changed sides. These lock the people first, or a concurrent
  correction could take an asset off twice. A purge, and a move or sort of a live asset, change nothing.
- A merge counts the destination anew by a search, which leaves out assets still being imported. So a merge during an
  import can leave the count too low until the next merge.
- The People tab's number (`ListedPerson.visibleCount`) is what opening the Person finds: the count, less triaged assets
  while those are hidden. At 0 the Person leaves the tab but stays in Change's list. Buckets, the Hide and Discard
  buttons and the direction of a merge by drag go by the whole count.

### Covers and people with no Face

A cover is one of the Person's own Faces, never on an asset in the Trash (Recoverable assets included). None is picked
there, by hand or automatically. When a cover goes, they take the best of the rest (`FaceDao.getBestCoverCandidate`;
`PersonDao.coverMoves` for many assets at once), or none.

- **Off.** Once a recycle, a removal as a Recoverable asset, or an Undo back into the Trash has committed, covers move
  off those assets' Faces in a transaction of its own (**A transaction writes a row once**, `docs/concurrency.md`). It
  locks each asset first, and one that has come back by then keeps its covers. A cover that a failure or crash leaves
  there moves when the purge queue takes the asset, or, for a Recoverable asset, in the daily job (`ExternalPurges`).
- **Kept.** Each move is a row of `recoverable_cover` (Person, Face, the cover given or none), the only record that the
  cover was theirs. It goes by cascade with the Person or either Face.
- **Back.** Once the asset's way out of the Trash has committed, `PersonService.restoreCovers` gives the cover back, in
  a transaction of its own, to a Person who still has the given cover or none, if the Face is still theirs and outside
  the Trash. Each other Person on those assets with no cover takes their best Face. The rows are taken in the
  transaction of the way back (`takeMovedCovers`), so a failure after it keeps the cover that the move gave.
- `person_01` (name) and `person_02` (cover) are unique among people not merged away: settle the Person who gives a
  Face, or mark them merged away, before the receiver takes the cover or the name.
- A Person left with no Face is deleted. A named one survives a purge, a refresh or a discarded import, so that a Face
  can be given to them again, but not a correction. Faces in the Trash are rows too, so a Person can stay and count none
  until a purge.

### Merge suggestions

Recognition never looks back at existing people, so `PersonService.mergeSuggestions` compares their average Faces when a
Person's page opens. Only the user's answers are stored.

- `PeopleFilter.mergeableWith` says who is never suggested. Two people in one still image never are (siblings). Sharing
  a Video rules out nobody, as it can show one person as two.
- Only the people of the 200 Faces nearest the average are compared, so a person with very many Faces can crowd out a
  match.
- A merge does not pass the source's `person_distinct` pairs on: that would lock the other people of those pairs.

### The scan for missed faces

`asset.is_face_scanned` says that faces were looked for in the asset's current file, whatever was found. With People off
(**Features**, `docs/runtime.md`), an import, or a refresh that would detect again, leaves it false. A refreshed asset
keeps its former Faces, hidden, even if its picture changed. `FaceScanService` finds those faces later, and measures
the Image quality again, since it reads the Face boxes.

- **The mark is the only memory of a scan**: set it in the transaction that puts the Faces in place.
- Leave an asset unmarked, for the next scan, when its original cannot be read, or is External with other bytes than the
  asset's. Mark one whose content fails detection, with a WARN, or every scan retries it.

### Corrections

Each correction from the Detail panel is one `PersonService` transaction:

- `moveFace` gives this Face to a Person, a name, or a new Unknown person (Remove face match). Its vector goes along, so
  later imports match the new Person.
- `nameFacePerson` and `mergeFacePerson` act on the whole nameless Person. Both refuse a named one, and a merge a
  nameless destination. A merge needs Organize; the other corrections need Edit metadata.
- Those two take `personId` from the client and check it. Never read it from the Face, which may have gone to somebody
  else, whom the name or merge must not reach.
- A correction locks the people, then reads the Face again (`lockedFace`): it must still be that Person's, on an asset
  outside the Trash. It locks no asset; one that has to must do so before the people.

**How a correction is refused** tells the client what to do, so choose the exception by it:

- 400 (`ValidationException`, or the route's own for a taken name) and 403 (Permission gate): the client shows the
  message and changes nothing.
- 404 (`NotFoundException`) and 409 (`IllegalOperationException`), for a stale section (the Face or a Person is gone or
  changed, or the asset is in the Trash): the client shows the message and reads the section again.
