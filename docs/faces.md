# Faces: detection and recognition

How a face in an image or a Video becomes a Face of a Person, and how people, their counts and their covers stay right
afterwards. Read it before you change `FaceDetectionService`, `FaceRecognitionService`, `PersonService` or their DAOs,
or any path that stores, moves or deletes a Face or its asset. The terms are the glossary's
([CONTEXT.md](../CONTEXT.md)). The screens are **People tab** (`docs/ui/explorer.md`) and **Detail panel**
(`docs/ui/detail.md`); test recipes with known vectors are in [testing-patterns.md](testing-patterns.md).

## Do

- **Settle the Person whenever a Face comes, goes or changes hands**, in the same transaction: their count, their
  cover, and their row when no Face is left (**People**). Go through the methods that do it: `addFace`, `removeFace`,
  `moveFace`, `merge`, `moveCoversOff`, `deleteAssetFaces`. No job repairs a count later, and a cover whose Face is
  deleted becomes NULL by its key without another being picked.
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
  shown. Filter in the SQL, since a filter after the limit leaves too few candidates: the Suggested people of the Change
  combobox leave out the Face's own Person there, whose many Faces would take every place, and the merge suggestions
  everybody who is never suggested. Each search passes such a rule of its own as a `PeopleFilter` (`dao/jdbc/FaceDao`),
  which both engines' statements take.
- **Detect outside a transaction.** Detection is slow, and a transaction would hold SQLite's one write connection.
- **Recognize one asset of a Library at a time, in upload order** (`RecognizeFacesFlow`), so a face can join the Person
  that an earlier photo of the same upload started.
- **Store new Faces inside `FaceRecognitionService.withImages`**, which writes their images before the transaction, and
  have whoever gives up after a failure call `discardDetected` (**Storage**). Delete the image of a deleted Face after
  the commit (`txManager.afterCommit`): through `purgeLostFaceFiles` if its asset stays, so that it waits while the
  purge queue is held (**The hold**, `docs/library-operations.md`), else through `purgeFaceFiles`. So a stored Face
  always has its image.
- **Give a new crop a new Face ID.** A Face's image is served as immutable, so its URL must never name another image.
- **Give a Person a new name only through `PersonService.validName`, under the name's lock** (`PersonDao.lockName`),
  taken before the people's locks (**The name of a Person**).
- **Read the Settings in the service**, from one snapshot per asset, and pass them to the DAO. No DAO reads a Setting.

## Faces

A Face is one detection: its box, its crop, its ArcFace embedding (512 floats, L2-normalized, compared by cosine
distance) and its quality. It always belongs to a Person, so a detection that is nobody's is not stored.

Its Face quality (`face.quality`) is the norm that the raw embedding had before it was normalized, so it costs nothing
extra. It drops with occlusion and heavy blur, but not with slight blur or low resolution, and sharp faces differ by
identity. So beyond the two thresholds below, compare it only between Faces of one Person. It is not the detector's
score, nor the Face sharpness that curation compares (**Sequences and Image quality**, `docs/sequences.md`).

A Face in a still image also has its eye openness (`face.eye_openness`): the gap between the eyelids over the eye's
width, the mean of both eyes, from the landmarks of MediaPipe's Face Mesh V2 (`util/EyeOpenness`). It reads lowered eyes
as it reads shut ones, and a laughing squint lies between those and open eyes. It is NULL for a Face in a Video, for
eyes too small to read, and for a face turned so far that one eye is under half the other's width. Curation reads it
(**Curation**, `docs/sequences.md`); nothing else does.

Quality decides the tier, at import:

| Tier | Quality | May start a Person | Candidate for later faces | When it matches nobody |
|---|---|---|---|---|
| Enrolled | at least `face.quality.enroll_threshold`, and in a Video seen in enough frames (**Videos**) | yes | yes | starts a Person |
| Match-only | at least `face.quality.keep_threshold` | no | no | is dropped |
| None | below that | no | no | is dropped before it is matched |

The tier is stored (`face.is_enrolled`), since a Video's frames cannot be told from the quality. So a changed threshold
applies to the Faces that come after it, and the stored ones keep their tier.

The `face.*` and `video.faces.*` keys are Live Settings; what each does, and what the thresholds were calibrated on, is
in their help texts (`models/Settings.scala`). Only `face.debug.enabled` is a config key, read at startup. With it on,
each processed image is written to `debug/` with its boxes, qualities and scores, beside the exact input of the net for
every face, the dropped ones included. That is the tool for calibrating the two quality thresholds on your own files.

### Why two tiers

A poor face (blurred, covered, in profile) has an embedding that has drifted. It fails to match its owner, so it would
start a new Unknown person, who would then attract later poor faces. As a match-only Face it can only join a Person it
still matches.

Quality and distance go together with this model: a face that blur takes under the enroll threshold is usually past the
distance threshold from a sharp photo of the same person too. So what the tiers mainly do is keep poor faces from
starting people. A match-only Face joins its Person mostly in Videos, where too few frames made it match-only.

## Where it runs

The [import stages](import.md#the-stages) measure Face sharpness between detection and recognition so the crop,
embedding and sharpness can be saved together. Recognition runs in upload order in `withFaceVector`, so a Face
can join a Person created by the previous asset. A refresh uses detection at the same stage and saves Faces in
the completion transaction. See [The Faces of a refreshed asset](#the-faces-of-a-refreshed-asset).

## Detection

`FaceDetectionService.extractFaces` finds the faces with YuNet, warps each by its five landmarks onto the 112 px
template that ArcFace was trained on, and embeds it with ArcFace. In a still image it then reads each face's eye openness
with the face mesh.

- Boxes are in the pixels of the upright image: `ImageUtil.matFromBytes` applies the EXIF orientation, and a Video's
  frames are turned as a player turns them. The Face highlights and the Edit's geometry rely on it, so an image decoded
  another way must be turned first.
- YuNet runs on the image shrunk to `face.detection.bounding_box_size`, and its boxes are scaled back.
  `face.detection.min_face_size` is in the pixels of the original.
- A YuNet detector holds the state of its call, so each thread has its own. The ArcFace `Net` costs too much memory for
  that, so the threads share one through a `NetPool`. Borrow it for one forward pass, copy the output inside the borrow
  (the output is the net's own memory), and never borrow within a borrow: the pool deadlocks.
- The face mesh runs twice on each face of a still image: on a square around YuNet's box, then on the square of the
  landmarks the first pass gave, the way MediaPipe tracks a face. The eyelids are steady only on the second pass. Each
  thread has its own mesh `Net`. A pass that fails is logged at WARN and leaves the Face with no eye openness.
- A network added here, or a second ArcFace net, changes what an import costs: update the budget in
  `util/ImportParallelism`, from which the number of threads follows.

## Recognition

`FaceRecognitionService.recognizeAndStore` handles one asset. It writes the image of every detection, and then in one
transaction:

1. It searches the candidates of every detection: the `face.recognition.match_count` nearest within
   `face.recognition.cosine_distance_threshold`.
2. The candidates vote, detection by detection (`assign`, `vote`): most votes win, and a tie goes to the nearest Face.
   The asset's own enrolled detections that have an owner by then vote too, so the second face of a person in one image
   joins the first.
3. It locks the stored people that the vote gives a Face to, and no others, under a savepoint. One who is no longer live
   was merged away, discarded or deleted while the search ran. Then it gives the locks back, searches again for the
   detections that had matched them, votes again, and locks the whole new set.
4. It stores the Faces in the order of the detections. A Person whom the vote starts is created with their first Face,
   as "Unknown N".

All the locks come before the first Face because a lock taken as each Face is stored would follow the order of the
detections, and deadlock with a recycle, a correction, a merge or a purge. Those who lose a vote are not locked, so a
correction of theirs does not wait for the import.

`assign`, `vote`, `cluster` and `mergeClusters` are pure functions of the companion object, tested without a database.
Keep them so.

The search (`FaceDao`) is hand-written for each engine, and each has a trap:

| | PostgreSQL | SQLite |
|---|---|---|
| Reads | `face_03`, a partial HNSW index of the enrolled Faces at half precision | `vector_full_scan`, over every Library's Faces, filtered afterwards |
| Finds | nearly the nearest, so it takes more than it needs and sorts them by their exact distance | exactly the nearest |
| Trap | The inner `ORDER BY` and filter must spell the index's cast and predicate, or the index is not used. The distance threshold stays outside: inside, a face that nobody is near has the scan go on for rows that are not there | sqlite-vector's faster, quantized scan misses the rows added since the table was last quantized, such as the Face stored a moment ago. Do not switch to it. The scan has to be the outer side of the join, which `CROSS JOIN` sees to (**SQLite** in [search.md](search.md)) |

Run either under `withFaceVector`, or `withFaceVectorReadOnly` when nothing is stored. The merge suggestions, which read
more Faces than the few of a match, run under `withVectorSearch` (**Vector search wrappers**, `docs/database.md`).

## Videos

`detect` searches every Sampled frame of a Video (**Video**, `docs/import.md`) and makes the detections into Faces:

1. `cluster`: from the best quality down, a detection joins the first cluster whose best member is within the distance
   threshold, or starts one. So the sharpest detection is what the others are compared with.
2. `mergeClusters`: a cluster joins an earlier one when their centroids are within the threshold. A turning head drifts
   away from a single leader, and the centroids of its halves are closer.
3. Each cluster is one Face. Its crop, box, Frame time and quality are those of its best detection, but its vector is
   the centroid of them all, which is steadier. So the stored vector cannot be computed again from the stored crop.
4. A cluster seen in fewer than `video.faces.min_cluster_frames` frames is match-only, whatever its quality, so a
   passer-by starts no Person. A clip no longer than the sample interval has one frame, so with the default of 2 nobody
   in it is enrolled.

**One Face per Person per Video.** A change of pose can split a person into two clusters. An import drops the later one,
which has the lower quality. After the import the rule holds as well: a move and a merge keep the better of two Faces on
a Video (that of the Person who receives, on a tie), delete the other with its image, and move a cover that was on it to
the one that stays.

## Storage

- A `Face` read from the database has an empty `features`: the DAO leaves the vector out. `FaceDao.getFeatures` reads
  it.
- A crop's checksum is unique within its asset (`face_01`), not within the Library: two assets can hold the same frame
  byte for byte, as a Video and its trimmed copy do. The same crop twice in one asset fails its import, as a
  `SamePersonDetectedTwiceException`.
- The file store has one image of a Face, its display crop, under the Face's ID (`FileStoreService.addFaces`). Neither
  the full-size crop, whose checksum the Face has, nor the aligned one that ArcFace reads is kept. An Object store takes
  the images of an asset's Faces several at once, as recognition holds up every later asset. Only a purge and the
  discard of an import delete them before the row: the asset is out of every library operation by then, for good.
- Each face has its Face ID as it is detected. So `withImages` can write its image before anything is stored, a
  transaction that runs again after a deadlock finds it, and an upload that is tried again writes it under the same
  name. Once the Faces are stored, `withImages` deletes the images of the detections that are nobody's. After a failure
  it leaves them all for the next try, and the stage deletes them once it gives up (`discardDetected`). Each first reads
  which of the Faces the asset has, waiting for a commit still under way, and keeps the images of those. A crash in
  between leaves images that no row names, and nothing finds them. So does a delete that fails, but the ERROR line names
  them. No image is served without its Face's row (`ContentViewController`).
- Read an asset's Faces with `getAllAssetFaces` wherever you settle or delete them. `getAssetFaces` and
  `getFacesOfAssets` leave out those of hidden and bad-match people.
- The references of a Face are keys over the Library and the ID, so a Face never joins an asset or a person of another
  one. A cover's key is over the ID alone, so `setFaceAsCover` checks the rest (**Schema guards**, `docs/database.md`).

## People

A Person is live unless merged away (`is_deleted`) or a bad match (`is_bad_match`, what Discard sets). Both keep their
row. Who is seen where:

| Person | Recognition | People tab | Change's list | Search text, people filter | Detail panel | Curation's checks |
|---|---|---|---|---|---|---|
| Named, not hidden | matched | Matched | yes | yes | yes | yes |
| Unnamed, not hidden | matched | Matched or Unmatched, by count | yes | no | yes | yes |
| Hidden, named or not | matched | Hidden | yes, marked | no | yes, marked | no |
| Bad match | no | no | no | no | no | no |
| Merged away | no, and has no Faces | no | no | no | no | no |

The people of `Unknown people`, the Triage to-do, are the unnamed ones who are live and not hidden. A Person who counts
no asset is not on the People tab, but stays in Change's list. A template that draws a cover draws the `.no-cover`
placeholder (`fa-user`) for a Person without one.

### The count of a Person

`person.num_of_faces` is, despite its name, the number of assets outside the Trash on which the Person has a Face, the
triaged ones included. Two Faces on one image count once, so test `FaceDao.hasFaceOfPerson` before you change it.

| What happens | The count |
|---|---|
| Their first Face on an asset is stored, or given to them | up by one |
| Their last Face on an asset is removed, or given away | down by one |
| Assets are recycled, or leave the Trash by a restore or a move, or a recycle or a move is undone | down or up by the assets that really changed sides |
| An External asset is removed as a Recoverable asset, or comes back, by its file or with its External folder's Restore | down or up, as a recycle and a restore |
| An import is discarded, or a refresh replaces the Faces | down by one, before the refresh stores the new ones |
| People are merged | the destination's is counted anew by a search |
| An asset is purged, or moved or sorted while out of the Trash | unchanged |

- A recycle and a restore lock the people before they count. Read while a correction holds one of them, the count would
  take the asset from that Person twice.
- The search of a merge leaves out the assets still being imported, whose Faces were counted as they were stored. So a
  merge during an import can leave the count too low until the next one.
- The number on the People tab is what opening the Person finds (`ListedPerson.visibleCount`, read in one snapshot):
  the count, less their triaged assets while those are hidden. Whoever has none left is not listed, and a list that this
  empties says so (`ListedPeople.leftOffByTriage`). Only the number follows the switch: the buckets, the Hide and
  Discard buttons and the direction of a merge by drag go by the whole count.

### Covers and people with no Face

A cover is one of the Person's own Faces, never on an asset in the Trash, so the People tab shows no asset that is
there. None is picked there, by hand or for them. When it goes, they take the best of the rest
(`FaceDao.getBestCoverCandidate`; `PersonDao.coverMoves` where assets go, for all of their people at once), or none.

- The covers move off an asset's Faces once its recycle, its removal as a Recoverable asset, or the Undo that puts it back
  into the Trash has committed, in a transaction of its own, as each of these wrote these people's counts (**A transaction
  writes a row once**, `docs/concurrency.md`). Each move is kept in `recoverable_cover`. They come back once the asset's
  way out of the Trash, return or Restore has committed, again in a transaction of its own, where the Person still has the
  cover they were given, or none (`LiveAssets.rejoin`, **The covers** in `docs/external-recovery.md`). Then each Person
  with a Face on those assets and no cover takes their best Face, as one whose Faces were all in the Trash has none
  (`PersonService.restoreCovers`). A failure or a crash between leaves the covers where they were, and the purge queue
  moves any that it finds.

- Read the Person before you delete a Face: the delete sets their cover to NULL, and nothing tells any more that it was
  this one (`removeFace`).
- `person_02` allows a cover on one Person at a time, and `person_01` a name, merged-away people aside. So the Person who
  gives a Face is settled, or marked as merged away, before the one who receives takes the cover or the name.

Whether a Person left with no Face keeps their row depends on what took the last one:

| The last Face went by | Named | Unnamed |
|---|---|---|
| a purge, a refresh, or a discarded import | stays, for a Face to be given to them again | deleted |
| a correction | deleted | deleted |

Faces on assets in the Trash are rows too, a Recoverable asset's among them. So a Person whose other Faces were removed
stays, counting none, until those assets are purged.

### The name of a Person

How a name is stored, folded and compared is under **Names** (`docs/organizing.md`). What is special here:

- An unnamed Person has a name as well, "Unknown 42", whose key is under the same unique index (`person_01`). So that
  form is reserved, in any case, spacing and compatibility form, and `validName` refuses it.
- The name's lock comes first, so that a rename and a move that creates a Person of the same name take turns. The second
  then finds the first's Person rather than fails on `person_01`.
- A merged-away or bad-match Person holds no name: another may take it.

### Merging two people

`PersonService.merge(dest, source)` moves every Face to the destination, on assets in the Trash and Recoverable assets
too, and the destination's ID and Hidden state stay. It decides by the stored rows, not by the models it is given. The
destination takes the source's name if the source is named, and either the destination has none or the caller asks
for it, as the Merge people modal does when the user keeps the source's name; it takes the source's cover only if it
has none. Either person no longer live is not found, and nothing changes: a stale view may still offer them, and a
merge of a source already gone would move nothing yet answer as a success.

### Merge suggestions

Recognition never looks back at people who already exist: a person whose early Faces were too far apart stays two people,
even once later Faces fill the gap. `PersonService.mergeSuggestions` finds up to five when a Person's page opens,
closest first. Only the answers are stored.

- **Average faces are compared**, each the mean of a Person's enrolled Faces at unit length. Comparing every Face of the
  one with every Face of the other finds about the same people, for far more work.
- **How near** is the Setting `face.suggestion.cosine_distance_threshold`. It is looser than recognition's, since a user
  answers each suggestion.
- **Never suggested**: a named Person to a named one; a hidden or discarded Person, or one with no photo outside the
  Trash; two people in one still image, which rules out siblings photographed together (a Video may show one person as
  two); two people kept as different. A hidden or discarded Person has no suggestions of their own.
- **Not everyone is averaged**: of those who may be suggested, only the people of the 200 Faces nearest to the Person's
  average face. So one of them with very many Faces can crowd out a match.

`person_distinct` holds each pair kept as different ("Not the same person") in one row, whichever of the two was asked
about. A merge does not pass the source's answers on, as that would mean locking the other people of those pairs. They
may be asked about again.

### The Faces of a refreshed asset

An External asset whose file was rewritten keeps its Faces, with every correction, where it is a still image with the
same picture (**A file that was rewritten**, `docs/external-folders.md`). Otherwise, and for a Video always,
`FaceRecognitionService.replaceFaces` puts new ones in their place, in the transaction of the refresh. The images of the
new are written before it, and those of the former deleted after its commit.

- The new detections are matched while the former Faces are still there to vote, the enrolled ones among them. So a
  person who is still in the picture keeps a Face, under the name they were given, and a Face that was given to somebody
  by hand votes for them.
- Nothing else of a correction is kept. A Face that a user removed is found again, as by a new import.
- The people of the former Faces and those of the new ones are locked at once. Where a correction has changed a former
  Face since, every detection is searched again.

### The scan for missed faces

`asset.is_face_scanned` says that faces were looked for in the asset's file as it is now, whatever was found. With People
off (**Features**, `docs/runtime.md`) an import or a refresh looks for none and leaves it false. A refreshed asset keeps
its former Faces, hidden, even where its picture is another one.

`FaceScanService` finds those faces later, one scan of a Library at a time. It starts as People is turned on, at the
start, daily, as the Library's files can be reached again, and as an import completes that began while People was off. It
detects on the import's threads and puts each asset's Faces in place with `replaceFaces`, in the transaction that sets
the mark. The Image quality is measured again with them, so it is what an import with People on would have given. A
server with Import off looks for none (**Import off**, `docs/runtime.md`).

- **The mark is the only memory of a scan.** One that stops, as People is turned off again, leaves the rest to the next.
- An original that cannot be read stays unmarked for the next scan, as does an External one that reads as other bytes than
  the asset's. One whose content fails the detection is marked with a WARN, or every scan would try it again.
- Assets in the Trash are passed over, and found by a later scan once they are restored.

### Corrections

The Detail panel's People section corrects the selected Face. Each correction is one `PersonService` transaction:

| Correction | Method | Acts on | Deletes the image of |
|---|---|---|---|
| Remove | `removeFace` | the Face | that Face |
| Change, to a Person or a name | `moveFace` | the Face, whose vector goes along, so later imports match the new Person | the worse Face, where both had one on a Video |
| Change, to a new name for the whole Person | `nameFacePerson` | the nameless Person, through `updateName` | none |
| Change, to a named Person for the whole Person | `mergeFacePerson` | the nameless Person, through `merge` | the worse Faces, on the Videos both were in |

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
| 400 (`ValidationException`; on a name that another live Person holds, the route's own) | The request is wrong: a malformed body, a reserved name, the Face's own Person, a nameless destination | shows the message and changes nothing |
| 403 (the Permission gate) | The account lacks the Permission that the correction takes | shows the message and changes nothing |
| 404 (`NotFoundException`), 409 (`IllegalOperationException`) | The section shown is stale: the Face has gone or moved, a Person was merged away or discarded meanwhile, the Person has a name by now, the asset is in the Trash | shows the message and reads the section again |
