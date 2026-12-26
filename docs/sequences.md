# Sequences, Image quality and Curation

How the import measures and embeds a still image, how the frames of one scene become a Sequence, and the server's side
of Curation. The browser's side is in [Curation modal](ui/curation.md), and the measurements behind the thresholds are in
the [calibration notes](curation-batch-detection.md).

## Do

- **Take `AssetDao.lockSequences` before the first read** in whatever puts assets in a Sequence or decides by which
  frames a Sequence has. Then lock every row it writes in one pass in ID order, and decide on the rows as locked
  (**Locking**).
- **Change `SequenceRule` and its SQL copies together.** The rule decides, but `sequenceCandidatesStatement` and
  `undatedSequenceCandidatesStatement` (`AssetDao`) test copies of its conditions first, and a frame they drop never
  reaches it.
- **Clear `sequence_id` in the statement that takes an asset out of triage**, as the sort does. Only a still image in
  triage has a Sequence.
- **Keep the embeddings and the Histogram out of general reads.** A hand-written statement takes its asset columns from
  `AssetRow.columnList`, and a new bulky column stays out of `AssetRow` (**Bulky columns**).
- **Never compare two Image quality scores**, rank frames by them or show one (**Measurement**).
- **Treat the measurement constants, the Scene models' fits and the similarity thresholds as one calibration.** Whoever
  changes a constant or a fit calibrates again. The stored values stay as they are: only a refresh of a rewritten External
  asset measures one again, and the scan for missed faces its Image quality. So the constants stay in code. As a Setting,
  one would silently put later imports on another scale.
- **Take ONNX Runtime's environment from `OnnxEnvironment.get` and open a session with `OnnxSessions.open`**, never by
  the library's own calls. Otherwise usage telemetry goes to Microsoft, and a stop under load can crash the JVM. After
  an ONNX Runtime upgrade run `make smoke-docker`, which stops the server in the middle of an import: no suite sees
  either.
- **Let `SceneEmbedderClosedException` through** wherever an image is embedded. It says that the server is stopping.
  Taken for a failed pass, it would store the image with no embedding for good.
- **In a new read of Curation, pass `AssetRules.curatedOwner` to the statement**, so that a set never holds a frame its
  outcome would be refused for.
- **Run a new Curation write in `withTransactionWithin(writeLimit)`** (**Write timeouts**, `docs/concurrency.md`), so
  that the modal hears how every write ended. Recycle through `LibraryService.recycleFrames`, under the tree's turn, so
  that the stats count it and a restore undoes it, and add to its sealed Undo whatever else the write changes (**The Undo
  of an outcome**).
- **Store nothing that `CurationRule` decides.** It runs on every read of a set, so a changed threshold applies from the
  next read.
- **In tests, assert orderings of metrics and embeddings**, never exact values.

## Measurement

A **Sequence** has no table: it is the `asset.sequence_id` that its members share, and it exists while some asset carries
it, in the trash too. What the import measures of a still image (`ImageQuality`, `PerceptualHash`, `Histogram`,
`SceneEmbeddings`) is in columns of `asset` as well.

- All of them are NULL together for a Video, an animated image and an image that could not be measured. An embedding is
  also NULL alone, where its model could not embed the image. Every reader handles NULL.
- They are written in the statement that marks the asset complete (`AssetDao.markAsCompleted`), and a refresh writes them
  with the rest of the file's (`setOfFile`).
- Both Scene models give 768 floats, so no check of dimensions tells one's embedding from the other's. Compare
  `SceneEmbeddings.of(model)` with the same model's alone.
- **Two sizes.** The decoded image and the Faces' boxes are upright. `asset.width` and `height` are the stored size, from
  the file's header: where the EXIF orientation turns a photo a quarter, they are swapped against the decode.
- **What compares.** `sharpness` is always the whole frame's, so two frames of one scene compare on it whatever faces
  they hold. The score does not: it reads the sharpness inside the face boxes where they are large enough, else the
  whole frame's, and which of the two is not stored. An absolute threshold on Face sharpness means nothing, as it falls
  while the face fills more of the frame.
- **The hash has a second reader.** `AssetService.hasPictureOf` tells by the size and the hash whether a rewritten file
  of an External folder still has its asset's picture (**A file that was rewritten**, `docs/external-folders.md`). After
  a change to the decode, the measurement box or the hash, a file with new metadata alone would read as a new picture.

**Bulky columns.** Only the two Sequence candidates statements select the embeddings (`AssetDao.candidateColumns`), and
only `getHistograms` the Histogram. A Describe search ranks by SigLIP 2's in the database and selects none. SQLite walks
the overflow pages of every large value stored before the column it reads, so in `sqlite/all.sql` the order of columns
is a cost rule: the bulky ones come last, the most read first, and a new one goes in by how often it is read.

## Scene and Describe models

`OnnxSceneEmbedder` (DINOv2, and SigLIP 2's image tower) opens at the start, so that a model that fails to load fails the
start: an import without embeddings would fall back to the hash silently. `OnnxDescribeEmbedder` (SigLIP 2's text tower)
opens at the first description, so that a server never asked for one does not pay its 570 MB, which `ImportParallelism`
does not budget. Which tests run the models: **Scene models in tests** (`docs/testing-patterns.md`).

- **Scene embedding.** ONNX Runtime's telemetry is off only where `ORT_DISABLE_TELEMETRY=1` is in the process's
  environment before the native library loads, as the API's own switch comes too late. Whatever starts the JVM in a new
  way sets it, a run from an IDE included. A start without it logs a WARN.
- **The fits** (`SceneModel.fit`). DINOv2's center square is a transform of this project's own, not its checkpoint's.
  `export-models.py` of `renegade-otter/altitude-models` checks the models on the same fits. `SceneEmbedderTests` pins
  DINOv2's square by its SHA-256: where that fails, calibrate again before you write the new hash there.
- **Closing.** `OrtSession.close` frees a session at once, and a pass on a freed one kills the JVM. `Altitude.cleanup`
  closes the embedders after the import's drain, which may have run out with passes still running. So a new embedder has
  a read-write lock, as the two have: a pass holds the read lock, a close the write lock, and a closed embedder refuses.
- **One export.** The text tower, its token-embedding table and its tokenizer file come from the image tower's
  checkpoint, so that descriptions and images compare. They change together, and with them
  `SceneModel.SIGLIP2_LOGIT_SCALE` and `SIGLIP2_LOGIT_BIAS`, and the golden files in `test/resources/siglip2/`, which
  `uv run scripts/siglip2-golden.py` writes, after a change to its descriptions too.
- **The tokenizer.** `Siglip2Tokenizer` has to give exactly the token IDs of the checkpoint's reference processor. The
  export derives a score for each piece that fits the order of `Siglip2Tokenizer.Candidate`, so a change of that order on
  one side alone breaks the parity.

## Matching frames into Sequences

`SequenceRule` (pure) says which two frames are of one Sequence. A frame is a still image in triage with a hash, and of
one of two kinds that never share a Sequence: dated by the camera's own clock (`CameraClockSources`), or with no capture
time. Any other image joins none.

- **A new `CaptureDateSource` goes into `CameraClockSources`** only where it represents the camera's clock to the second,
  as a time in a filename written by a camera app does. A date with no time reads as midnight, so all images of one day
  would be 0 s apart, and an export gives a whole batch one modification time. A shifted date is not the camera's clock
  either, so a frame imported later is not matched to the asset by it.
- **Keep the owner and size conditions.** The camera model is shared by everyone who has one, and a Sequence across owners
  would split what each sees under Curate own. The embeddings can rate a resized copy highly.
- **Every read of candidates needs a bound**, since an import pays for it inside its completion, at about 6 KB a
  candidate: the gap for dated frames, `Const.Sequence.UNDATED_CANDIDATES` for undated ones. Read them through
  `collectBySqlQuery`, which holds the matches alone.
- Candidates are read in the trash too, as a recycled frame keeps its Sequence.

**Assignment.** `SequenceService.assign` runs in the completion transaction of an asset that stays in Triage, one asset of
a Library at a time, in upload order, so the earlier uploads of a burst are candidates by then. It reads the matches
again once they are locked, and only those still in triage go on, so an asset is never stamped alone. Matches in several
Sequences merge them, since a burst is transitive.

Only these change membership:

| Writer | Effect |
|---|---|
| An assignment | Stamps the asset and its matches, and merges Sequences |
| A sort out of triage | Clears it. A frame in the trash is not sorted and keeps its Sequence, unless Triage is turned off (`TriageService.endTriage`) |
| A resolve, Keep all and a Stack included | Decides for each Sequence of its Picks. Where the set holds every live frame of it that the account is shown, its Picks leave it. Otherwise they stay, to be compared later with the rest. The frames it recycles keep theirs |
| A reopen, and the Undo of a sort | Puts back a frame that is in triage and in no Sequence, and only into a Sequence where it would not be alone (`stampsOf`) |

A move, a recycle, a restore and a date shift leave it. So a frame imported while another of its burst is in the trash
joins that one, and a restore brings the two together. A Pick that left its Sequence stays a candidate too. A changed
Setting applies from the next assignment, and existing Sequences stay as they are.

**Locking.** An assignment, a resolve, a reopen and the Undo of a sort take turns in a Library (`lockSequences`). Row
locks cannot do it. A frame still completing is in no row that a resolve's `FOR UPDATE` finds until it commits, and each
writer picks the rows to lock by a read made before its locks, which another writer's changes would make stale.

The turn orders these four alone. A recycle, a move, a sort, a restore and a purge do not take it, which is why each of
the four also locks all its rows in one pass (**Lock order**, `docs/concurrency.md`): an assignment by
`lockSequenceFrames`, a resolve by `lockLiveFrames`, a reopen by `lockWithPrimaries`, and the Undo of a sort by
`lockLiveStacks`, the last three once they have the tree's turn. A completion, which makes an import's assignment, locks
its own asset before the turn, on purpose (**The one exception**, `docs/concurrency.md`).

## Curation

Frames chain, so a time-lapse can be one Sequence of thousands, and a Sequence's set is a window of its first
`Const.Curation.MAX_SEQUENCE_FRAMES` live frames. A resolve decides by the whole membership, so on a window Keep all
changes nothing and the Sequence stays in the queue. A count of a Sequence is of all its live frames, past the window.
With Curate own alone, the queue, the sets and the counts hold the account's own frames (`AssetRules.curatedOwner`).

**Compare only what is comparable.** What a new test in `CurationRule` has to keep to:

- Across scenes, sharpness and exposure mostly reflect what the picture shows. So compare whole-frame sharpness and
  luminance only among the frames of one Sequence, never across a selection.
- A test of one Person may span the set. Never compare Faces of two Persons, and compare Face sharpness only at a
  similar size as measured (`ImageMeasurement.fitScale`), so that frames of two resolutions compare by their framing.
- Take a Person's best from the other frames, and judge a frame by its best Face of that Person. A Person twice in one
  frame (twins, or two people merged into one) is nothing a Pick can tell apart.
- Eyes closed goes by an absolute limit on eye openness (**Faces**, `docs/faces.md`), never by how far a Person is under
  their best. Other readings of the Person count only within one Sequence: closed in every one, they make a
  `CurationNotice`. Lowered eyes read as shut ones, so a Person looking down is flagged too.
- An absolute limit is for a frame that is bad whatever is beside it. One that every frame is past is a `CurationNotice`
  on the set and no Bundle, as no Pick can fix it.
- A frame with no metrics is a Contender, and never the one that the rule suggests.
- A new problem takes its place in `BundleKind`, which is in order of seriousness, with a `CurationReason` that says
  what is wrong, by how much and compared to what. `htmx/curation_set` words it, its numbers through `ReadingFormat`, so
  that two different ones never read alike.
- A threshold that flags a frame at its value (`>=`) takes no 0 (`minExclusive`): it would flag every frame where a
  reader expects the test to be off. Two limits that could between them flag every frame get a `CrossRule`, as the dark
  and the bright one have.

### Outcomes

The four writes of `CurationService` are `resolve` (Keep all is one with nothing to recycle), `stack`, `recycle` and
`reopen`, the Undo of any. A resolve of a selection recycles the frames it names wherever they are by now. A resolve of
a Sequence's set names that Sequence (`sequenceId`) and leaves the frames that somebody took out of it meanwhile.

- A malformed body, a refused outcome and an Undo that is not valid are a JSON 400, and a write that ran out of time is a
  409.
- An unknown ID, or a frame purged since, is a 404 on a resolve and a reopen, and changes nothing. A `recycle` leaves
  out unknown, foreign and already recycled IDs, and answers 200. So go by the `recycled` of the answer, never by what
  was asked for.
- A resolve refuses a Pick that is not live once locked, as the set would be recycled with nothing kept.
- A set that cannot be one Stack, as of two folders, is refused whole, and its frames stay in their Sequence.
- More than `Const.Curation.MAX_SET_FRAMES` IDs are refused before anything is read, which keeps a write's work small
  within its time limit.
- Every route takes Curate own or Curate all. A resolve and a reopen then check the triaged Picks
  (`AssetRules.requireCurate`), and what they recycle or restore is checked as any recycle or restore is.

**The Undo of an outcome.** A resolve, a `stack` and a `recycle` answer a `Restoration` of what they did, sealed by
`UndoSigner` for the Library and the account, for a day. The client holds it opaque and posts it back.

- A reopen acts on the seal's content alone, never on an ID in the body, so it puts back nothing that the outcome did
  not do.
- Of a `stack` the seal has the primary that each frame named before. A reopen puts that back for the frames still in
  the Stack (`StackService.putBack`), and leaves a Stack with another primary by then as it is.
- One recycle stamps all it takes with one moment, `asset.recycled_at`, and a reopen restores only the frames that still
  carry it. So an Undo replayed after its frames were recycled again, by anyone, undoes nothing of the later recycle.
  For that, whatever puts an asset in the trash or takes it out writes the stamp with `is_recycled` in one statement, as
  `setRecycled`, `setRemoved`, `setReturned`, `setRestored`, `moveTo` and `putBack` do (`AssetDao`).
