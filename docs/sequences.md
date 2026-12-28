# Sequences, Image quality and Curation

## Do

- **Take `AssetDao.lockSequences` before the first read** in whatever puts assets in a Sequence or decides by which
  frames a Sequence has. Then lock every row it writes in one pass in ID order, and decide on the rows as locked
  (**Locking**).
- **Change `SequenceRule` and its SQL copies together.** `sequenceCandidatesStatement` and
  `undatedSequenceCandidatesStatement` (`AssetDao`) filter first, and a frame they drop never reaches the rule.
- **Clear `sequence_id` in the statement that takes an asset out of triage.** Only a still image in triage has a
  Sequence.
- **Keep the embeddings and the Histogram out of general reads.** A hand-written statement takes its asset columns from
  `AssetRow.columnList`, and a new bulky column stays out of `AssetRow`.
- **Never compare, rank by or show the Image quality score.** It reads the sharpness of either the face boxes or the
  whole frame, and which is not stored. Compare `sharpness`, always the whole frame's.
- **The measurement constants, the Scene models' fits and the similarity thresholds are one calibration**
  ([calibration notes](curation-batch-detection.md)). Calibrate again after you change a constant or a fit. Constants
  stay in code, not Settings: stored values are mostly never measured again, so a change puts later imports on another
  scale. DINOv2's center square is deliberately not its checkpoint's, and `export-models.py` of
  `renegade-otter/altitude-models` checks the models on the same fits. If a SHA-256 pinned in `SceneEmbedderTests`
  fails, calibrate before you update it.
- **Take ONNX Runtime's environment from `OnnxEnvironment.get` and open a session with `OnnxSessions.open`**, never by
  the library's own calls, or telemetry goes to Microsoft and a stop under load can crash the JVM. After an ONNX Runtime
  upgrade, run its smoke test (**The smoke test**, `docs/packaging.md`).
- **Let `SceneEmbedderClosedException` through** wherever an image is embedded. Caught as a failed pass, it stores the
  image with no embedding for good.
- **Pass `AssetRules.curatedOwner` to each new read of Curation.**
- **Run a new Curation write in `withTransactionWithin(writeLimit)`** (**Write timeouts**, `docs/concurrency.md`) and
  cap its IDs (`requireSetSize`). Check Permissions as `resolve` does (**Rules past the decorators**,
  `docs/requests-and-access.md`). Recycle through `LibraryService.recycleFrames`, under the tree's turn, so that the
  stats count it and a restore undoes it. Add whatever else it changes to its sealed Undo (**The Undo of an outcome**).
- **Store nothing that `CurationRule` decides.** It runs on every read of a set, so a changed threshold applies from the
  next read.
- **In tests, assert orderings of a photo's metrics and embeddings**, not values (**Scene models in tests**,
  `docs/testing-patterns.md`).

## Measurement

- Every measurement can be NULL: a Video, an animated image, or an image or model that failed. Every reader handles it.
- Both Scene models give 768 floats, so no dimension check catches a mix-up. Compare `SceneEmbeddings.of(model)` only
  with the same model's.
- `AssetService.hasPictureOf` uses the hash to tell a retagged External file from a new picture (**A file that was
  rewritten**, `docs/external-folders.md`). After a change to the decode, the measurement box or the hash, a
  metadata-only rewrite reads as a new picture.

## Scene and Describe models

- `OnnxSceneEmbedder` (DINOv2 and SigLIP 2's image tower) opens at the start (**Startup**, `docs/runtime.md`).
  `OnnxDescribeEmbedder` (SigLIP 2's text tower) stays lazy, opening at the first description: `ImportParallelism`
  budgets no memory for it.
- **Scene embedding.** ONNX Runtime reads `ORT_DISABLE_TELEMETRY=1` as its library loads, and its API switch comes too
  late. Set it in whatever starts the JVM, a run from an IDE included. A start without it logs a WARN.
- A new embedder needs a read-write lock: a pass holds the read lock, `close` the write lock, and a closed embedder
  refuses. `Altitude.cleanup` can close it with passes still running, and a pass on a freed `OrtSession` kills the JVM.
- The text tower, its token-embedding table and its tokenizer file come from the image tower's checkpoint. Change them
  together, with `SceneModel.SIGLIP2_LOGIT_SCALE`, `SIGLIP2_LOGIT_BIAS` and the golden files, which
  `uv run scripts/siglip2-golden.py` writes (also after a change to its descriptions).
- `Siglip2Tokenizer` must give exactly the reference processor's token IDs. The export's piece scores fit the order of
  `Siglip2Tokenizer.Candidate`, so never change that order on one side alone.

## Matching frames into Sequences

A **Sequence** has no table: it is the `asset.sequence_id` that its members share, those in the trash included.

- **Keep the owner and size conditions of `SequenceRule`.** Many people share a camera model, a Sequence across owners
  would split what each sees under Curate own, and the embeddings can rate a resized copy highly.
- **A `CaptureDateSource` joins `CameraClockSources`** only if it is the camera's clock to the second. A date with no
  time, an export's modification time and a shifted date are not.
- **Bound every read of candidates**, as an import pays for it inside its completion: the gap for dated frames,
  `Const.Sequence.UNDATED_CANDIDATES` for undated ones. Read them through `collectBySqlQuery`, which holds the matches
  alone.

**Assignment.** `SequenceService.assign` runs in the completion transaction of an asset that stays in Triage. A
Library's completions run one at a time in upload order, so a burst's earlier frames are candidates by then. Only these
change membership:

| Writer | Effect |
|---|---|
| An assignment | Stamps the asset and its matches, and merges their Sequences |
| A sort out of triage | Clears it. A frame in the trash is not sorted and keeps it, unless Triage is turned off (`TriageService.endTriage`) |
| A resolve, Keep all and `stack` included | For each Sequence of its Picks: where the set holds every live frame of it that the account is shown, its Picks leave it. Otherwise they stay, to be compared later. Recycled frames keep theirs |
| A reopen, and the Undo of a sort | Puts back a frame that is in triage and in no Sequence, only where it would not be alone (`stampsOf`) |

A move, a recycle, a restore and a date shift keep membership. So a frame imported while one of its burst is in the
trash joins that one's Sequence. A Pick that left its Sequence stays a candidate.

**Locking.** An assignment, a resolve, a reopen and the Undo of a sort take turns in a Library (`lockSequences`). Row
locks cannot do that: a resolve's `FOR UPDATE` does not find a frame still completing, and each of the four picks its
rows by a read made before its locks. A recycle, move, sort, restore or purge takes no such turn, so each of the four
also locks all its rows in one pass (**Lock order**, `docs/concurrency.md`). A completion locks its own asset before the
turn, on purpose (**The one exception**, `docs/concurrency.md`).

## Curation

The browser's side is in [Curation modal](ui/curation.md).

- A time-lapse can chain into one Sequence of thousands. Its set is a window of the first
  `Const.Curation.MAX_SEQUENCE_FRAMES` live frames, while counts cover all live frames. A resolve decides by the whole
  membership, so on a window Keep all changes nothing and the Sequence stays in the queue.
- With Curate own alone, the queue, the sets and the counts hold the account's own frames.

**Compare only what is comparable.** A new test in `CurationRule` keeps to this:

- Compare whole-frame sharpness and luminance only within one Sequence, never across a selection: across scenes they
  mostly reflect what the picture shows.
- A test of one Person may span the set. Never compare Faces of two Persons. Compare Face sharpness only at a similar
  size as measured (`ImageMeasurement.fitScale`), never against an absolute limit, as it falls while the face fills more
  of the frame.
- Judge a frame by its best Face of a Person (who may be in it twice: twins, a bad merge), against that Person's best in
  the other frames.
- Eyes closed is an absolute limit on eye openness, never a distance under the Person's best. Their other readings count
  only within one Sequence: closed in every one, they make a `CurationNotice` instead.
- An absolute limit is for a frame that is bad whatever is beside it. If every frame is past it, the set gets a
  `CurationNotice` and no Bundle, as no Pick can fix it.
- A frame with no metrics is a Contender, never the suggested one.
- A new problem takes its place in `BundleKind` (in order of seriousness), with a `CurationReason` that says what is
  wrong, by how much and compared to what. `htmx/curation_set` words it, its numbers through `ReadingFormat`, so that
  two different ones never read alike.
- A threshold that flags a frame at its value (`>=`) takes no 0 (`minExclusive`), which would flag every frame where a
  reader expects the test to be off. Two limits that could together flag every frame get a `CrossRule`, as dark and
  bright do.

### Outcomes

- A resolve of a Sequence's set names it (`sequenceId`) and leaves alone the frames taken out of it meanwhile. A resolve
  of a selection recycles its frames wherever they are by now.
- A `recycle` leaves out IDs it cannot take (**What an operation leaves**, `docs/library-operations.md`). A resolve and
  a reopen instead answer 404 for an unknown or purged ID, and change nothing.

**The Undo of an outcome.** `resolve`, `stack` and `recycle` answer a `Restoration`, sealed by `UndoSigner` for the
Library and the account, for a day. The client posts it back opaque.

- A reopen acts on the seal alone, never on an ID in the body, so it puts back nothing that the outcome did not do.
- One recycle stamps all it takes with one `asset.recycled_at`, and a reopen restores only the frames that still carry
  it, so a replayed Undo undoes nothing of a later recycle. Whatever puts an asset in the trash or takes it out writes
  `recycled_at` and `is_recycled` in one statement, as `AssetDao.setRecycled` does.
