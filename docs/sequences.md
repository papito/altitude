# Sequences, Image quality and Curation

## Do

- **Take `AssetDao.lockSequences` before the first read** in whatever puts assets in a Sequence or decides by which
  frames a Sequence has, then lock every row it writes in one pass. Row locks are not enough: `FOR UPDATE` does not find
  a frame still completing.
- **Change `SequenceRule` and its SQL copies together** (`sequenceCandidatesStatement`,
  `undatedSequenceCandidatesStatement`). A frame that the SQL drops never reaches the rule.
- **Clear `sequence_id` in the statement that takes an asset out of triage.** No constraint enforces it.
- **Keep embeddings, the Histogram and any new bulky column out of `AssetRow`**, which every general read loads.
- **Never compare, rank by or show the Image quality score.** It reads the sharpness of either the face boxes or the
  whole frame, and which is not stored. Compare `sharpness`, always the whole frame's.
- **Calibrate again after a change to a measurement constant or a Scene model's fit**
  ([calibration notes](curation-batch-detection.md)), also before updating a SHA-256 pinned in `SceneEmbedderTests`.
  Keep the constants in code, not Settings: stored values are mostly never measured again, so a change puts later
  imports on another scale.
- **Let `SceneEmbedderClosedException` through** wherever an image is embedded. Caught as a failed pass, it stores the
  image with no embedding for good.
- **Pass `AssetRules.curatedOwner` to each new read of Curation**, or an account with Curate own sees others' frames.
- **Store nothing that `CurationRule` decides**, so that a changed threshold applies from the next read.

## Measurement and models

- A change to the decode, the measurement box or the hash makes a metadata-only rewrite of an External file read as a
  new picture (`AssetService.hasPictureOf`).
- Both Scene models give 768 floats, so no dimension check catches a mix-up.
- DINOv2's center square is deliberately not its checkpoint's. `export-models.py` of `renegade-otter/altitude-models`
  checks the models on the same fits: change both.
- SigLIP 2's image tower, text tower, token-embedding table, tokenizer file, `SIGLIP2_LOGIT_SCALE` and
  `SIGLIP2_LOGIT_BIAS` come from one checkpoint. Change them together, then run `uv run scripts/siglip2-golden.py`.
- `ImportParallelism` budgets no memory for the text tower, so it opens at the first description, not at the start.
- **Scene embedding.** Without `ORT_DISABLE_TELEMETRY=1` in the environment before the JVM starts, ONNX Runtime sends
  telemetry to Microsoft. Its API switch comes too late. This includes a run from an IDE.

## Matching frames into Sequences

- **Keep the owner and size conditions of `SequenceRule`.** A Sequence across owners would split what each sees under
  Curate own, and the embeddings can rate a resized copy highly.
- **A `CaptureDateSource` joins `CameraClockSources`** only if it is the camera's clock to the second. A date with no
  time, an export's modification time and a shifted date are not.
- **Bound every read of candidates**: an import pays for it inside its completion.
- **Assignment.** A move, a recycle, a restore and a date shift keep membership on purpose, so a new frame can join the
  Sequence of one in the trash. Only a sort out of triage, or a resolve that covers every live frame the account is
  shown, clears it.

## Curation

The browser's side is in [Curation modal](ui/curation.md). A new test in `CurationRule` keeps to this:

- Compare whole-frame sharpness and luminance only within one Sequence: across scenes they mostly reflect what the
  picture shows.
- Compare Faces only of one Person, by the best Face in each frame, as a frame can hold a Person twice (twins, a bad
  merge). Compare Face sharpness only at a similar measured size, never against an absolute limit: it falls while the
  face fills more of the frame.
- Eyes closed is an absolute limit, never a distance under the Person's best.
- If every frame is past an absolute limit, give a `CurationNotice` and no Bundle, as no Pick can fix it. Two limits
  that could together flag every frame need a `CrossRule`.
- `BundleKind` is in order of seriousness.
- A threshold compared with `>=` needs `minExclusive`: 0 would flag every frame, where a reader expects it to turn the
  test off.

**The Undo of an outcome.** A reopen acts on the sealed `Restoration` alone, never on an ID in the body. It restores
only frames that still carry the outcome's `asset.recycled_at`, so a replayed Undo leaves a later recycle alone.
Whatever puts an asset in the trash or takes it out must write `recycled_at` and `is_recycled` in one statement.

The browser holds this Undo, and `UndoService` remembers the same outcome under its entry in the Library history. The
seal names that entry, so using either Undo ends the other: a reopen has `UndoService` forget the outcome, and itself
does nothing once the history has an Undo of the entry. It answers that no frame came back rather than refuse, so that
Curation can repeat a reopen whose answer was lost. The stamp alone does not protect the Picks: curated again, they
would go back into their Sequence.
