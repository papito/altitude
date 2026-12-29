# Faces: detection and recognition

## Do

- **Keep recognition at one asset of a Library at a time, in upload order**, so that a face can join the Person that an
  earlier photo of the upload started.
- **Lock every vote's winner before storing the first Face** (`FaceRecognitionService.lockedOwners`). Locks taken Face
  by Face deadlock with corrections, merges and recycles. Do not lock the losers: their corrections would wait for the
  import.
- **Match new Faces before deleting those they replace** (`replaceFaces`). The former Faces' votes are all that carries
  a person and their name over.
- **Never let a match-only Face start a Person or be a candidate**: a poor face's vector drifts, so it would draw in
  other poor faces.
- **Never tier stored Faces again.** A changed threshold is for new Faces only, and the number of frames that a Video's
  Face was seen in is not stored.
- **Compare `quality` only between Faces of one Person**, beyond the two thresholds: sharp faces differ by identity.
- **Keep one Face per Person per Video** on every path that gives a Person a Face. No constraint enforces it, and a
  change of pose can split one person into two clusters. An image may hold two.
- **Give a new crop a new Face ID**: browsers cache a Face's image as immutable.
- **Update the costs in `util/ImportParallelism` with any new network** or second ArcFace net: they set the number of
  import threads.

## People

- `person.num_of_faces` counts assets outside the Trash, not Faces. No job repairs it. A merge counts anew but misses
  assets still being imported, so the count can stay too low until the next merge.
- A named Person left with no Face survives a purge, a refresh or a discarded import, so that a Face can be given to
  them again. A correction deletes them.
- Two people in one still image are never suggested for a merge (siblings). Sharing a Video rules out nobody, as it can
  show one person as two.
- A merge deliberately drops the source's `person_distinct` pairs: passing them on would lock the other people of those
  pairs.

### Covers and people with no Face

Covers move off, and come back, in a transaction of their own after the asset's has committed: that one has already
written the people's counts (**A transaction writes a row once**, `docs/concurrency.md`). If the move off fails, the
purge queue or, for a Recoverable asset, the daily job makes it later.

### The scan for missed faces

`asset.is_face_scanned` is the only record that faces are still to be looked for. With People off, an import or a
refresh that would detect again leaves it false, and a refreshed asset keeps its former Faces until the scan, even if
its picture changed.

### Corrections

- Check the client's `personId` against the Face, and never read it from the Face instead: the Face may have gone to
  somebody else, whom the name or merge must not reach.
- The status tells the client what to do. On 400 or 403 it only shows the message. On 404 or 409 it also reads the
  People section again, so use those when the section is stale.
