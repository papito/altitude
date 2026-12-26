# Faces: detection and recognition

How a face in an image or a Video becomes a Face of a Person, and how people, their counts and their covers stay right.
The screens are **People tab** (`docs/ui/explorer.md`) and **Detail panel** (`docs/ui/detail.md`); test recipes with
known vectors are in [testing-patterns.md](testing-patterns.md).

## Do

- **Settle the Person whenever a Face comes, goes or changes hands**, in the same transaction: their count, their
  cover, and their row when no Face is left (**People**). Go through the methods that do it: `addFace`, `removeFace`,
  `moveFace`, `merge`, `moveCoversOff`, `deleteAssetFaces`. No job repairs a count later. Read the Person before you
  delete a Face: the delete sets a cover on it to NULL, and nothing tells any more that they had one.
- **Lock the people before their Faces**, all at once and in ID order: `PersonService.lockLive` for people you know,
  `lockAssetPeople` for those on some assets, after the assets themselves (**Lock order**, `docs/concurrency.md`). Read
  the Faces and the people again once you hold the locks. Where the set to lock has changed by then, give the locks back
  and take all of them again (`TransactionManager.undoingIf`).
- **Keep one Face per Person per Video** on every path that gives a Person a Face (**Videos**). An image may hold two
  Faces of one Person.
- **Never let a match-only Face start a Person or be a candidate**, and never derive a tier from `quality` or tier
  stored Faces again (**Faces**).
- **Keep one rule for who can be matched**, in every search of near Faces and on both engines: enrolled Faces, in the
  context's Library, of people neither a bad match nor merged away. Hidden people stay in: hiding changes only what is
  shown. Filter in the SQL by a `PeopleFilter` (`dao/jdbc/FaceDao`), since a filter after the limit leaves too few
  candidates.
- **Detect outside a transaction.** Detection is slow, and a transaction would hold SQLite's one write connection.
- **Recognize one asset of a Library at a time, in upload order** (`RecognizeFacesFlow`), so a face can join the Person
  that an earlier photo of the same upload started.
- **Store new Faces inside `FaceRecognitionService.withImages`**, which writes their images before the transaction, and
  have whoever gives up after a failure call `discardDetected`. So a stored Face always has its image.
- **Delete the image of a deleted Face after the commit** (`txManager.afterCommit`), through `purgeLostFaceFiles`, so
  that it waits while the purge queue is held (**The hold**, `docs/library-operations.md`). Only a purge and the discard
  of an import, whose asset is out of every library operation for good, delete it before the row (`purgeFaceFiles`).
- **Give a new crop a new Face ID.** A Face's image is served as immutable, so its URL must never name another image.
- **Give a Person a new name only through `PersonService.validName`, under the name's lock** (`PersonDao.lockName`),
  taken before the people's locks. A rename and a move that creates a Person of the same name then take turns, rather
  than fail on `person_01`.
- **Read an asset's Faces with `getAllAssetFaces` wherever you settle or delete them.** `getAssetFaces` and
  `getFacesOfAssets` leave out those of hidden and bad-match people.

## Faces

A Face always belongs to a Person, so a detection that is nobody's is not stored.

- **Compare Face quality only between Faces of one Person**, beyond the two thresholds below: sharp faces differ by
  identity. It is neither the detector's score nor Face sharpness.
- Curation alone reads the eye openness (**Curation**, `docs/sequences.md`). `util/EyeOpenness` says when it is NULL.
- A `Face` read from the database has an empty `features`; `FaceDao.getFeatures` reads the vector.
- The checksum is that of the full-size crop, which is not kept, so it does not match the stored image.

Quality decides the tier, at import:

| Tier | Quality | May start a Person | Candidate for later faces | When it matches nobody |
|---|---|---|---|---|
| Enrolled | at least `face.quality.enroll_threshold`, and in a Video seen in enough frames | yes | yes | starts a Person |
| Match-only | at least `face.quality.keep_threshold` | no | no | is dropped |
| None | below that | no | no | is dropped before it is matched |

The tier is stored (`face.is_enrolled`), since a Video's frames cannot be told from the quality. So a changed threshold
applies only to the Faces that come after it.

There are two tiers because the embedding of a poor face (blurred, covered, in profile) has drifted. It fails to match
its owner, so it would start a new Unknown person, who would then attract later poor faces.

To calibrate the thresholds on your own files, start with `face.debug.enabled`, a config key, not a Setting. Each image
is then written to `debug/` with the boxes, qualities and ArcFace inputs of every face, the dropped ones included.

## Detection

- Boxes are in the pixels of the upright image, on which the Face highlights and the Edit's geometry rely.
  `ImageUtil.matFromBytes` applies the EXIF orientation, so an image decoded another way must be turned first.
- The threads share one ArcFace `Net` through a `NetPool`. Copy the output inside the borrow, as it is the net's own
  memory, and never borrow within a borrow: the pool deadlocks.
- A network added here, or a second ArcFace net, changes what an import costs: update the budget in
  `util/ImportParallelism`, from which the number of threads follows.

## Recognition

`FaceRecognitionService.recognizeAndStore` searches the candidates of every detection of an asset, lets them vote
(`assign`), locks the people who won, and stores the Faces.

- **All the locks come before the first Face.** A lock taken as each Face is stored would follow the order of the
  detections, and deadlock with a recycle, a correction, a merge or a purge.
- Those who lose a vote are not locked, so a correction of theirs does not wait for the import.
- `assign`, `vote`, `cluster` and `mergeClusters` are pure functions of the companion object, tested without a database.
  Keep them so.

The search (`FaceDao.nearest`) is hand-written for each engine, and each has traps that fail no compile:

- **PostgreSQL**: the inner `ORDER BY` and filter must spell the cast and the predicate of `face_03`, a partial HNSW
  index, or it is not used. The distance threshold stays outside: inside, a face that nobody is near keeps the scan
  going for rows that are not there.
- **SQLite**: do not switch to sqlite-vector's faster, quantized scan. It misses the rows added since the table was last
  quantized, such as the Face stored a moment ago. The scan has to be the outer side of the join, hence `CROSS JOIN`.

The wrappers to run them under: **Vector search wrappers** (`docs/database.md`).

## Videos

The detections of a Video's Sampled frames are clustered, and each cluster is one Face (`detectInVideo`).

- Its crop, box, Frame time and quality are those of its best detection, but its vector is the centroid of them all. So
  the stored vector cannot be computed again from the stored crop.
- A cluster seen in fewer than `video.faces.min_cluster_frames` frames is match-only, whatever its quality. So with the
  default of 2 nobody is enrolled from a clip that is no longer than the sample interval.
- **One Face per Person per Video.** A change of pose can split a person into two clusters. An import drops the later
  one, which has the lower quality. A move and a merge keep the better of two Faces on a Video (that of the Person who
  receives, on a tie), delete the other with its image, and move a cover that was on it to the one that stays.

## People

A Person is live unless merged away (`is_deleted`) or a bad match (`is_bad_match`, what Discard sets). Both keep their
row, but hold no name: another Person may take it. Who is seen where:

| Person | Recognition | People tab | Change's list | Search text, people filter | Detail panel | Curation's checks |
|---|---|---|---|---|---|---|
| Named, not hidden | matched | Matched | yes | yes | yes | yes |
| Unnamed, not hidden | matched | Matched or Unmatched, by count | yes | no | yes | yes |
| Hidden, named or not | matched | Hidden | yes, marked | no | yes, marked | no |
| Bad match | no | no | no | no | no | no |
| Merged away | no, and has no Faces | no | no | no | no | no |

- A Person who counts no asset is not on the People tab, but stays in Change's list.
- A template that draws a cover draws the `.no-cover` placeholder for a Person without one.
- An unnamed Person has a name as well, "Unknown 42", under the same unique index (`person_01`). So `validName` refuses
  that form. The rest of what a name is: **Names** (`docs/organizing.md`).

### The count of a Person

`person.num_of_faces` is, despite its name, the number of assets outside the Trash on which the Person has a Face, the
triaged ones included. Two Faces on one image count once, so test `FaceDao.hasFaceOfPerson` before you change it.

| What happens | The count |
|---|---|
| Their first Face on an asset is stored or given to them; their last one there is removed or given away | up by one; down by one |
| Assets are recycled, or leave the Trash by a restore or a move, or either is undone | down or up by the assets that really changed sides |
| An External asset is removed as a Recoverable asset, or comes back, by its file or with its External folder's Restore | down or up, as a recycle and a restore |
| An import is discarded, or a refresh replaces the Faces | down by one, before the refresh stores the new ones |
| People are merged | the destination's is counted anew by a search |
| An asset is purged, or moved or sorted while out of the Trash | unchanged |

- A recycle and a restore lock the people before they count. Read while a correction holds one of them, the count would
  take the asset from that Person twice.
- The search of a merge leaves out the assets still being imported, whose Faces were counted as they were stored. So a
  merge during an import can leave the count too low until the next one.
- The number on the People tab is what opening the Person finds (`ListedPerson.visibleCount`): the count, less their
  triaged assets while those are hidden. Only the number follows that switch: the buckets, the Hide and Discard buttons
  and the direction of a merge by drag go by the whole count.

### Covers and people with no Face

A cover is one of the Person's own Faces, never on an asset in the Trash nor on a Recoverable asset, so the People tab
shows no asset that is there. None is picked there, by hand or for them. When a cover goes, they take the best of the
rest (`FaceDao.getBestCoverCandidate`; `PersonDao.coverMoves` where assets go, for all of their people at once), or
none.

- **Off.** The covers move off an asset's Faces once its recycle, its removal as a Recoverable asset, or the Undo that
  puts it back into the Trash has committed. The move is a transaction of its own, as each of these wrote these people's
  counts (**A transaction writes a row once**, `docs/concurrency.md`). Each asset with a cover is locked first, and one
  that has come back by then keeps its covers. A failure or a crash between leaves the covers where they were, and the
  purge queue moves any that it finds.
- **Kept.** Each move is a row of `recoverable_cover`: the Person, the Face, and the cover they were given or none. Nothing
  else tells a cover that a user chose from one picked for them. The row goes by cascade with the Person or either Face,
  so with the asset's purge at the end of the Recovery window.
- **Back.** Once the asset's way out of the Trash, return or Restore has committed, again in a transaction of its own
  (`PersonService.restoreCovers`), a Person gets the cover back where they still have the one they were given, or none, and
  the Face is still theirs on an asset outside the Trash. The rows are taken in the transaction of the way back itself
  (`takeMovedCovers`), so a failure or a crash after it leaves the cover that the move gave.
- Then each Person with a Face on those assets but no cover takes their best Face, as when their Faces were all in the
  Trash.
- `person_02` allows a cover on one Person at a time, and `person_01` a name, merged-away people aside. So the Person who
  gives a Face is settled, or marked as merged away, before the one who receives takes the cover or the name.

Whether a Person left with no Face keeps their row depends on what took the last one:

| The last Face went by | Named | Unnamed |
|---|---|---|
| a purge, a refresh, or a discarded import | stays, for a Face to be given to them again | deleted |
| a correction | deleted | deleted |

Faces on assets in the Trash are rows too, a Recoverable asset's among them. So a Person whose other Faces were removed
stays, counting none, until those assets are purged.

### Merge suggestions

`PersonService.mergeSuggestions` finds the people who may be the same one when a Person's page opens, as recognition
never looks back at people who already exist. Only the answers are stored.

- It compares average faces, by the looser threshold `face.suggestion.cosine_distance_threshold`, since a user answers
  each suggestion. Comparing every Face of the one with every Face of the other finds about the same people, for far
  more work.
- Who is never suggested is `PeopleFilter.mergeableWith`. Two people in one still image never are, which rules out
  siblings photographed together. A Video may show one person as two, so it rules out nobody.
- Only the people of the 200 Faces nearest to the average face are compared, so one of them with very many Faces can
  crowd out a match.
- `person_distinct` holds each pair kept as different in one row, whichever of the two was asked about. A merge does not
  pass the source's answers on, as that would mean locking the other people of those pairs.

### The Faces of a refreshed asset

An External asset whose file was rewritten keeps its Faces, with every correction, where it is a still image with the
same picture (**A file that was rewritten**, `docs/external-folders.md`). Otherwise `FaceRecognitionService.replaceFaces`
puts new ones in their place, in the transaction of the refresh. It matches them before it deletes the former ones,
which vote: that alone keeps a person who is still in the picture, with their name. Nothing else of a correction is kept.

### The scan for missed faces

`asset.is_face_scanned` says that faces were looked for in the asset's file as it is now, whatever was found. With People
off (**Features**, `docs/runtime.md`) an import or a refresh looks for none and leaves it false. A refreshed asset keeps
its former Faces, hidden, even where its picture is another one.

`FaceScanService` finds those faces later, on the import's threads. It measures the Image quality again with them, so
that it is what an import with People on would have given.

- **The mark is the only memory of a scan**, set in the transaction that puts the Faces in place.
- An original that cannot be read stays unmarked for the next scan, as does an External one that reads as other bytes than
  the asset's. One whose content fails the detection is marked with a WARN, or every scan would try it again.
- Assets in the Trash are passed over, and found by a later scan once they are restored.

### Corrections

The Detail panel's People section corrects the selected Face. Each correction is one `PersonService` transaction:

| Correction | Method | Acts on |
|---|---|---|
| Remove | `removeFace` | the Face |
| Change, to a Person or a name | `moveFace` | the Face, whose vector goes along, so later imports match the new Person |
| Change, to a new name for the whole Person | `nameFacePerson` | the nameless Person |
| Change, to a named Person for the whole Person | `mergeFacePerson` | the nameless Person |

- A Face of a named Person always moves alone, so the panel never renames a named Person or merges them away. Two
  nameless people are never merged from it either.
- A correction locks the people, then reads the Face again (`lockedFace`): it must still be that Person's, on an asset
  outside the Trash. It locks no asset; one that has to must do so before the people.
- The two that act on the whole Person take the Person that the client showed (`personId`) and check it, rather than
  read it from the Face. The Face may have been given to somebody else since, whom the name or the merge must not reach.
- A merge takes Organize, as a merge on the People tab does. The other corrections take Edit metadata.

**How a correction is refused** tells the client what to do, so choose the exception by it:

| Answer | Means | The client |
|---|---|---|
| 400 (`ValidationException`, or the route's own for a name that another live Person holds), 403 (the Permission gate) | The request is wrong, or the account may not make it | shows the message and changes nothing |
| 404 (`NotFoundException`), 409 (`IllegalOperationException`) | The section shown is stale: the Face or a Person has gone or changed, or the asset is in the Trash | shows the message and reads the section again |
