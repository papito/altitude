# Sequences, Image quality and Curation

How the import measures and embeds a still image, how the frames of one scene become a Sequence, and the server's side
of Curation. Read it before you change any of these, the Scene models or the Describe model, or a statement that reads
`sequence_id` or an embedding. The terms are the glossary's ([CONTEXT.md](../CONTEXT.md)).
The [calibration notes](curation-batch-detection.md) explain the model thresholds. The browser's side is in
[Curation modal](ui/curation.md).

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
  changes a constant or a fit calibrates again, and the stored values stay as they are: nothing measures an asset again
  but the refresh of an External asset whose file was rewritten. So the constants stay in code. As a Setting, one would
  silently put later imports on another scale.
- **Take ONNX Runtime's environment from `OnnxEnvironment.get` and open a session with `OnnxSessions.open`**, never by
  the library's own calls. Otherwise usage telemetry goes to Microsoft, and a stop under load can crash the JVM. After
  an ONNX Runtime upgrade run `make smoke-docker`, which stops the server in the middle of an import: no suite sees
  either.
- **Let `SceneEmbedderClosedException` and `SceneModelsException` through** wherever an image is embedded. They say that
  the server is stopping, and that the models do not open. Taken for a failed pass, either would store the image with no
  embedding for good.
- **In a new read of Curation, pass `AssetRules.curatedOwner` to the statement**, so that a set never holds a frame its
  outcome would be refused for.
- **Run a new Curation write in `withTransactionWithin(writeLimit)`** (**Write timeouts**, `docs/concurrency.md`), so
  that the modal hears how every write ended. Recycle through `LibraryService.recycleAssets`, so that the stats count
  it and a restore undoes it, and add to its sealed Undo whatever else the write changes (**The Undo of an outcome**).
- **Store nothing that `CurationRule` decides.** It runs on every read of a set, so a changed threshold applies from the
  next read.
- **In tests, assert orderings of metrics and embeddings**, never exact values.

## Sequences and Image quality

A **Sequence** has no table. It is the `asset.sequence_id` that its members share, so there is no row to lock, date or
delete, and it exists while some asset carries it, in the trash too.

What the import measures of a still image is on `asset` as well:

| What | Columns | Model |
|---|---|---|
| Image quality | `sharpness`, `luminance`, `clipped_highlights`, `crushed_shadows`, and the score, `image_quality` | `ImageQuality`, all five or none |
| Perceptual hash | `perceptual_hash` | `PerceptualHash` |
| Histogram | `histogram` | `Histogram` |
| Scene embeddings | `dinov2_embedding`, `siglip2_embedding` | `SceneEmbeddings`, a field per Scene model |

- All of them are NULL together for a Video, an animated image and an image that could not be measured. An embedding is
  also NULL alone, where its model could not embed the image. Every reader handles NULL.
- They are written in the statement that marks the asset complete (`AssetDao.markAsCompleted`), so a complete asset
  never waits for its metrics. A refresh writes them with the rest of the file's (`setOfFile`).
- Both Scene models give 768 floats, so no check of dimensions tells one's embedding from the other's. Only the field
  per model keeps them apart: compare `SceneEmbeddings.of(model)` with the same model's alone.

**Bulky columns.** Only the two Sequence candidates statements select the embeddings (`AssetDao.candidateColumns`), and
only `getHistograms` the Histogram. A Describe search ranks by SigLIP 2's in the database and selects none. SQLite walks
the overflow pages of every large value stored before the column it reads, so in `sqlite/all.sql` the order of columns
is a cost rule: the bulky ones come last, the most read first, and a new one goes in by how often it is read.

## Measurement

`AssetService.measureImage` (`MeasureImageFlow`) runs `ImageMeasurement.measure` and the Scene embedder over one decode
of the staged file, with no database access. Its place among the stages and what drops a file are in **Import Pipeline**
and **Failures** (`docs/import.md`). `ImageMeasurement` defines the metrics. What it does not show:

- **Two sizes.** The decoded image is upright, as OpenCV applies the EXIF orientation, and so are the Faces' boxes.
  `asset.width` and `height` are the stored size, from the file's header: where the orientation turns a photo a quarter,
  they are swapped against the decode.
- **What compares.** `sharpness` is always the whole frame's, so two frames of one scene compare on it whatever faces
  they hold. The score does not: it reads the sharpness inside the face boxes where they are large enough, else the
  whole frame's, and which of the two is not stored. An absolute threshold on Face sharpness means nothing, as it falls
  while the face fills more of the frame.
- **The hash has a second reader.** `AssetService.hasPictureOf` tells by the size and the hash whether a rewritten file
  of an External folder still has its asset's picture (**A file that was rewritten**, `docs/external-folders.md`). After
  a change to the decode, the measurement box or the hash, a file with new metadata alone would read as a new picture.

## Scene and Describe models

| | Scene models (`OnnxSceneEmbedder`) | Describe model (`OnnxDescribeEmbedder`) |
|---|---|---|
| Are | DINOv2, and SigLIP 2's image tower | SigLIP 2's text tower |
| Embed | Every still image, at its import | The description of a Describe search |
| Open | At the start, before the services, where some Library has Import on, else at the first image | At the first description, so an import, and a server never asked for one, pay nothing |
| A file that fails to load | Fails the start, or each image until it loads: an import without embeddings would fall back to the hash silently | Fails the description, and the next one tries again |
| Memory | Budgeted by `ImportParallelism.SCENE_MODELS_COST` | About 570 MB, which `ImportParallelism` does not budget |
| Close | At the stop, and once idle where no Library has Import on | The same |
| Once closed | `SceneEmbedderClosedException` | `IllegalStateException`, for a cached description too |

The files are in place before the start (**Model files**, `docs/runtime.md`). Which tests run the models: **Scene models
in tests** (`docs/testing-patterns.md`).

**Scene embedding.** Two things to know before a change:

- **Telemetry is off only where `ORT_DISABLE_TELEMETRY=1` is in the process's environment** before the native library
  loads, as the API's own switch comes too late. Whatever starts the JVM in a new way sets it, a run from an IDE
  included. A start without it logs a WARN.
- **The fits** (`SceneModel.fit`) are DINOv2's center square, a transform of this project's own, and SigLIP 2's whole
  image squashed, its checkpoint's. `export-models.py` of `renegade-otter/altitude-models` checks the models on the same
  ones. `SceneEmbedderTests` pins DINOv2's square by its SHA-256: where that fails, calibrate again before you write the
  new hash there.

**Lifecycle.** `OrtSession.close` frees a session at once, and a pass on a freed one kills the JVM. So each embedder
holds its sessions in an `OnDemand`, which closes nothing under a pass, and a new embedder does the same.

- `Altitude.cleanup` closes both embedders for good after the import's drain, which may have run out with passes still
  running. An image refused so is dropped, and its file fails as interrupted by a restart.
- `Altitude.closeIdleModels` closes the models that nobody has used for some minutes, on a server where no Library has
  Import on. The next image or description opens its model again, in about half a second. So a file taken before Import
  was turned off still gets its embeddings, and nothing has to know when the queue is empty.
- **Follow a close with `NativeMemory.trim`** where the process goes on. On Linux closing alone gives hardly any memory
  back, and opening again then takes as much anew.
- ONNX Runtime itself is loaded at every start, for 16 MB, so an unsuitable one fails it. ArcFace and the YuNet
  detectors stay until the stop once they are loaded, about 360 MB (`docs/faces.md`).

**Description embedding.** The text tower puts a description in the space of SigLIP 2's image embeddings, so the two
compare by `SceneEmbedding.similarity` (**Describe search**, `docs/search.md`). The text tower, its token-embedding
table and its tokenizer file are one export of the image tower's checkpoint. They change together, and with them:

- `SceneModel.SIGLIP2_LOGIT_SCALE` and `SIGLIP2_LOGIT_BIAS`, the checkpoint's own constants. The export fails on a
  checkpoint that holds others.
- The golden files in `test/resources/siglip2/`, by which `Siglip2TokenizerTests` and `DescribeEmbedderTests` hold the
  Scala side to the reference. `uv run scripts/siglip2-golden.py` writes them, after a change to its descriptions too.

**The tokenizer.** `Siglip2Tokenizer` is the project's own, so the text side needs no native library beside ONNX
Runtime. It has to give exactly the token IDs of the checkpoint's reference processor. The checkpoint holds an ordered
merge list and no scores: the export derives a score for each piece, and proves that the scores rebuild the list in the
order of `Siglip2Tokenizer.Candidate`. A change of that order on one side alone breaks the parity.

## Matching frames into Sequences

`SequenceRule` (pure) says which two frames are of one Sequence. A frame is a still image in triage with a hash, of one
of two kinds that never share a Sequence:

| | Dated | Undated |
|---|---|---|
| Is | Its capture time is from the camera's own clock, with a time of day (`CameraClockSources`) | It has no capture time |
| Matches a frame of | The same owner and size, on the same camera model or both naming none, at most `sequence.max_gap_ms` apart | The same owner and size, whatever camera either names |
| And looks like it | By either Scene model's threshold, or by the hash where no model embedded both | The same |
| Candidates | `sequenceCandidatesStatement`, through `asset_triage_date_taken` | `undatedSequenceCandidatesStatement`, the newest imports first, through `asset_triage_undated` |
| What bounds the read | The gap, ten minutes at most | `Const.Sequence.UNDATED_CANDIDATES` |

- **Any other image is neither kind, and joins no Sequence.** A new `CaptureDateSource` goes into `CameraClockSources`
  only where it represents the camera's clock to the second. That includes a time from a filename written by a camera
  app. A date with no time reads as midnight, so all images of one day would be 0 s apart, and an export gives a whole
  batch one modification time. A shifted date is not the camera's clock either, so a frame imported later is not
  matched to the asset by it.
- **Ownership and dimensions keep unrelated frames apart.** The camera model is shared by everyone using that model.
  Grouping across owners would also split what each owner could see under Curate own. Embeddings can rate a resized
  copy highly, so the size check uses stored dimensions. The hash is a fallback when no Scene model embedded both
  frames, since crops and changes in framing can produce quite different hashes.
- **Every read of candidates needs a bound**, since an import pays for it inside its completion, at about 6 KB a
  candidate. Read them through `collectBySqlQuery`, which holds the matches alone.
- Candidates are read in the trash too, as a recycled frame keeps its Sequence.

**Assignment.** `SequenceService.assign` runs in the completion transaction of an asset that stays in Triage, one asset
of a Library at a time, in upload order, so the earlier uploads of a burst are candidates by then:

1. Take the Sequence writers' turn.
2. Read the candidates with no row lock, and keep those that match under one snapshot of the Settings.
3. Read the matches again, locked, with every member of their Sequences where several merge. Only those still in triage
   go on, so an asset is never stamped alone.
4. Join the matches' Sequence, or a new one where they have none. Several merge, since a burst is transitive. With no
   match there is none, as a lone image is never a Sequence.

**Locking.** An assignment, a resolve and a reopen take turns in a Library (`lockSequences`): by an advisory lock on
PostgreSQL, by the one write connection on SQLite. Row locks cannot do it. A frame still completing is in no row that a
resolve's `FOR UPDATE` finds until it commits, and each writer picks the rows to lock by a read made before its locks,
which another writer's changes would make stale.

The turn orders these three alone. A recycle, a move, a sort, a restore and a purge do not take it, which is why each of
the three also locks all its rows in one pass (**Lock order**, `docs/concurrency.md`): an assignment by
`lockSequenceFrames`, a resolve by `lockLiveFrames`, a reopen by `lockWithPrimaries` once it has the tree's turn.

A completion, which makes an import's assignment, locks its own asset before the turn, on purpose (**The one exception**,
`docs/concurrency.md`).

**What changes membership.** Four writers do, and nothing else:

| Writer | Effect |
|---|---|
| An assignment | Stamps the asset and its matches, and merges Sequences |
| A sort out of triage | Clears it. A frame in the trash is not sorted, and keeps its Sequence |
| A resolve, Keep all and a Stack included | Decides for each Sequence of its Picks. Where the set holds every live frame of it that the account is shown, its Picks leave it. Otherwise they stay, to be compared later with the rest. The frames it recycles keep theirs |
| A reopen | Puts back a Pick that is still in triage and in no Sequence, and only into a Sequence where it would not be alone |

A move, a recycle, a restore and a date shift leave it. So a frame imported while another of its burst is in the trash
joins that one, and a restore brings the two together. A Pick that left its Sequence stays a candidate too.

Sequence and Curation Settings are Live. The next assignment uses the new Sequence thresholds with the embeddings
already stored on assets. Existing Sequences keep their assignments until an operation changes membership. The next
set read uses new Curation thresholds. To see how the SigLIP 2 threshold was chosen, see
[Working thresholds (to calibrate on real files)](curation-batch-detection.md#working-thresholds-to-calibrate-on-real-files).

## Curation

`CurationService` reads the queue and the sets from `asset.sequence_id`, each in one read transaction. A set can hold
part of a Sequence, as a selection does. Frames chain, so a time-lapse can be one Sequence of thousands, and a
Sequence's set is a window of its first `Const.Curation.MAX_SEQUENCE_FRAMES` live frames. A resolve decides by the whole
membership, so on a window Keep all changes nothing and the Sequence stays in the queue. A count of a Sequence is of all
its live frames, past the window.

**Compare only what is comparable.** What a new test in `CurationRule` has to keep to:

- Across scenes, sharpness and exposure mostly reflect what the picture shows. So compare whole-frame sharpness and
  luminance only among the frames of one Sequence, never across a selection.
- A test of one Person may span the set. Never compare Faces of two Persons, and compare Face sharpness only at a
  similar size as measured (`ImageMeasurement.fitScale`), so that frames of two resolutions compare by their framing.
- Take a Person's best from the other frames, and judge a frame by its best Face of that Person. A Person twice in one
  frame (twins, or two people merged into one) is nothing a Pick can tell apart.
- Poor faces also catches a Person absent from a frame when that Person appears in more than half the frames of its
  Sequence in the set. Requiring a strict majority keeps a two-frame Sequence with a different Person in each frame
  from flagging both frames as incomplete.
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

The four writes are `resolve` (Keep all is one with nothing to recycle), `stack` (a Keep all whose frames become a
Stack, **Stacks**, `docs/library-operations.md`), `recycle` (a Bundle's or a frame's) and `reopen`, the Undo of any. A
resolve of a selection recycles the frames it names wherever they are by now. One of a Sequence's set names that
Sequence (`sequenceId`) and leaves the frames that somebody took out of it meanwhile.

**Refusals.** On all of them a malformed body, a refused outcome and an Undo that is not valid are a JSON 400, and a
write that ran out of time is a 409.

- An unknown ID, or a frame purged since, is a 404 on a resolve and a reopen, and changes nothing. A `recycle` leaves
  out unknown, foreign and already recycled IDs, and answers 200. So go by the `recycled` of the answer, never by what
  was asked for.
- A resolve refuses a Pick that is not live once locked, as the set would be recycled with nothing kept.
- A set that cannot be one Stack, as of two folders, is refused whole, and its frames stay in their Sequence.
- A resolve, a `stack` and a `recycle` of more than `Const.Curation.MAX_SET_FRAMES` IDs are refused before anything is
  read. No set holds more, and the cap keeps a write's work small within its time limit.

**Permissions.** Every route takes Curate own or Curate all. A resolve and a reopen then check the triaged Picks
(`AssetRules.requireCurate`), and what they recycle or restore is checked as any recycle or restore is (**Accounts and
access**, `docs/requests-and-access.md`).

**The Undo of an outcome.** A resolve, a `stack` and a `recycle` answer a `Restoration` of what they did, sealed by
`UndoSigner` for the Library and the account, for a day. The client holds it opaque and posts it back.

- A reopen acts on the seal's content alone, never on an ID in the body, so it puts back nothing that the outcome did
  not do.
- Of a `stack` the seal has the primary that each frame named before. A reopen puts that back for the frames still in
  the Stack (`StackService.putBack`), and leaves a Stack with another primary by then as it is.
- One recycle stamps all it takes with one moment, `asset.recycled_at`, and a reopen restores only the frames that still
  carry it. So an Undo replayed after its frames were recycled again, by anyone, undoes nothing of the later recycle.
  For that, whatever puts an asset in the trash or takes it out writes the stamp with `is_recycled` in one statement
  (`setRecycled`, `setRemoved`, `moveTo`).
- A reopen restores as any restore does, so its frames go back in the albums and Locations they left, those still there,
  and take back the covers that their recycle moved off their Faces.
