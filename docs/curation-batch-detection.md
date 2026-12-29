# Curation and Describe search calibration

What was measured to set these defaults. The scripts are not kept.

## Sequences

- `sequence.max_gap_ms`, `sequence.max_hash_distance` and `sequence.dinov2.min_similarity` have no recorded measurement.
- `sequence.siglip2.min_similarity` is 0.90, not the F1 peak at 0.92, to keep recall. INRIA Holidays, all pairs, with
  DINOv2 at 0.80:

  | SigLIP 2 | Precision | Recall |
  |---|---|---|
  | off | 0.819 | 0.536 |
  | 0.88 | 0.499 | 0.821 |
  | 0.90 | 0.610 | 0.752 |
  | 0.92 | 0.713 | 0.676 |
  | 0.94 | 0.792 | 0.599 |

- **Neither similarity threshold is calibrated on real bursts.** Holidays groups mix viewpoints of a scene.

## Eye openness

`curation.eyes_closed_limit` is 0.15. The figures are rough: 351 faces from private photos, labelled by hand with the
scores in view.

| Limit | Shut eyes found | Lowered eyes found | Open eyes flagged | Laughing squints flagged |
|---|---|---|---|---|
| 0.12 | 79% | 76% | 0.0% | 24% |
| 0.14 | 92% | 86% | 0.4% | 35% |
| 0.16 | 96% | 92% | 1.0% | 45% |
| 0.18 | 96% | 95% | 1.6% | 66% |

- **Keep the second mesh pass.** Without it, 0.16 finds 83% of shut eyes.
- **Already tried:** MediaPipe's blink blendshape is no better, and its net does not load in OpenCV 4.9. Neither it nor
  look-down tells lowered eyes from shut ones. OpenVINO's `open-closed-eye-0001` manages 86% and calls open eyes closed
  with full confidence.
- YuNet found no face in 9 of 30 photos of closed eyes (lying down, tilted, extreme close-up), so those get no reading.

## A description's match probability

`search.describe.min_probability` is 0.00009, which 90% of true pairs reach: COCO 2017 val, captions cut to their noun
phrases.

- **It is this low on purpose. The probability is not a likelihood**: the shorter the text, the lower a true pair
  scores. The same 90% rule gives 0.01 for whole captions and 0.00003 for bare nouns.
- It admits 2.8% of mismatched pairs, against 1.0% at 0.001, which keeps only 75.5% of true ones. In a Library of more
  than about 50 × `search.describe.max_results` photos, that limit ends most searches, not the threshold.
- **Keep lowercasing the text.** Without it, retrieval of a caption's own image falls from 73% to 70%.

## A description's weaker matches

`search.describe.weaker_match_ratio` is 0.75. COCO 2017 val, its 80 category names as descriptions:

| Ratio | Right, of those above the line | Right results kept above |
|---|---|---|
| 0.65 | 83.9% | 69.8% |
| 0.70 | 88.2% | 60.1% |
| 0.75 | 91.5% | 50.1% |
| 0.80 | 94.4% | 40.0% |

- **0.65 separates best, and is not the default on purpose**: a right photo under the line costs a scroll, while a wrong
  one above it defeats the line.
- **Keep it a fraction, not a second probability.** The cosine where a sentence's good matches end is above every match
  of a two-word description.
