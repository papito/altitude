# Sequences, Image quality and Curation

## Do

- Keep Scene embeddings, Histograms and new bulky columns out of `AssetRow`, which general reads load.
- Keep `ImageQuality.score` out of comparisons, rankings and the UI. It uses face or whole-frame sharpness and stores
  no record of which. Use `ImageQuality.sharpness` for whole-frame sharpness.

## Assignment

- Take `AssetDao.lockSequences` before reading candidates or membership for a write. Use `lockSequenceFrames` to lock
  the incoming frame, matches and possible merge members in one ID-ordered pass. Write only locked IDs. Keep
  `FOR NO KEY UPDATE` to avoid upgrading the incoming frame's lock from import completion.
  See [the lock order exception](concurrency.md#the-one-exception).
- Change `SequenceRule`, `sequenceCandidatesStatement` and `undatedSequenceCandidatesStatement` together. Keep the
  camera-time window for dated candidates and the row cap for undated ones. Require the same owner for Curate own and
  exact dimensions to exclude resized copies. Admit only camera timestamps precise to the second to `CameraClockSources`.
- Preserve membership on move, recycle, restore and change of dates so imports can match frames in the Trash. Clear
  `sequence_id` in the same write that takes a frame out of Triage. The schema requires empty membership only for
  External assets. Resolve clears a Pick's membership only if the outcome covers all live members visible to the
  account, including those held back from the Curation set.

## Measurement and models

- Check `AssetService.hasPictureOf` before changing image decode, the measurement box or the hash. A changed hash can
  make a metadata-only External file rewrite look like a new picture.
- Keep measurement constants in code because existing assets are rarely remeasured. Recalibrate after changing a
  constant or model input fit, before updating the input hashes pinned in `SceneEmbedderTests`. Keep DINOv2's custom
  center crop aligned with `export-models.py` in `renegade-otter/altitude-models`.
  See the [calibration notes](curation-batch-detection.md).
- Use one SigLIP 2 checkpoint for both towers, the token-embedding table, tokenizer, logit scale and bias. Set the same
  checkpoint in `scripts/siglip2-golden.py` and regenerate the fixtures with `uv run scripts/siglip2-golden.py`.
- Open the text tower on the first Describe search. `ImportParallelism` excludes its memory.
- Propagate `SceneEmbedderClosedException` to stop shutdown from leaving imported frames without embeddings.
- Set `ORT_DISABLE_TELEMETRY=1` in the environment before direct JVM launches, including IDE runs. See
  [ONNX Runtime's telemetry](../README-NATIVE.md#onnx-runtimes-telemetry).

## Curation

- Scope Sequence reads and counts with `AssetRules.curatedOwner`. Filter picked assets with
  `AssetRules.mayCurateAndRecycle`. Evaluate `CurationRule` on read with current Settings and persist only measurements.
- Use only Sequence mates for relative comparisons of whole-frame sharpness and luminance. Compare Faces of the same
  Person. Use the best reading per frame for Face quality and Eye openness. Compare Face sharpness at similar measured
  sizes using a relative threshold.
- Use an absolute cutoff for closed eyes. If no Pick can avoid an absolute problem, emit a `CurationNotice` in place
  of that check's Bundle. Keep dark luminance below bright luminance with a `CrossRule`, and use `minExclusive` where
  `>= 0` would flag every frame. Keep `BundleKind` ordered by seriousness.
- See the [Curation modal](ui/curation.md) for browser behavior.

**The Undo of an outcome.** Reopen uses only the sealed `Restoration`. Restore recycled frames only when their
`recycled_at` matches the seal. Write `recycled_at` and `is_recycled` together. Link the seal to its Library history
entry. Reopen forgets the history Undo. If the entry already records an Undo, return an empty result so retrying cannot
put Picks back into a Sequence.
