# Curation and Describe search research

The measurements behind the defaults for Sequence matching, Eyes closed and Describe search. Read the one behind a
default before you change it. The scripts are not kept. Behavior:
[sequences.md](sequences.md#matching-frames-into-sequences), [search.md](search.md#describe-search).

## Working thresholds (to calibrate on real files)

| Signal | Setting | Default | Basis |
|---|---|---|---|
| Capture gap | `sequence.max_gap_ms` | 60 s | no measurement recorded |
| pHash Hamming | `sequence.max_hash_distance` | 10 bits, only where the frames share no Scene model's embedding | no measurement recorded |
| DINOv2 cosine | `sequence.dinov2.min_similarity` | 0.80 | held fixed in the experiment below |
| SigLIP 2 cosine | `sequence.siglip2.min_similarity` | 0.90 | the experiment below |

Measured on **INRIA Holidays** (Jégou, Douze and Schmid, ECCV 2008): 1,491 personal holiday photos in 500 groups, a
group being the photos of one scene or object, each embedded as an import embeds it. All 1,110,795 pairs are scored; the
2,072 pairs of one group are the positives. The baseline uses the model that SigLIP 2 replaced, the CLIP ViT-B/16 image
tower, at 0.90.

| Rule | Precision | Recall | F1 |
|---|---|---|---|
| `dinov2 ≥ 0.80` alone | 0.819 | 0.536 | 0.648 |
| `dinov2 ≥ 0.80 OR clip ≥ 0.90` (the baseline) | 0.538 | 0.744 | 0.625 |
| `dinov2 ≥ 0.80 OR siglip2 ≥ 0.88` | 0.499 | 0.821 | 0.620 |
| `dinov2 ≥ 0.80 OR siglip2 ≥ 0.89` | 0.549 | 0.780 | 0.644 |
| `dinov2 ≥ 0.80 OR siglip2 ≥ 0.90` (the default) | 0.610 | 0.752 | 0.674 |
| `dinov2 ≥ 0.80 OR siglip2 ≥ 0.91` | 0.667 | 0.717 | 0.691 |
| `dinov2 ≥ 0.80 OR siglip2 ≥ 0.92` | 0.713 | 0.676 | 0.694 |
| `dinov2 ≥ 0.80 OR siglip2 ≥ 0.93` | 0.755 | 0.638 | 0.692 |
| `dinov2 ≥ 0.80 OR siglip2 ≥ 0.94` | 0.792 | 0.599 | 0.682 |

- The default is 0.90, not the F1 peak at 0.92: it keeps the baseline's recall at a better precision, while 0.92 drops
  recall to 0.676.
- On the 11,408 pairs of nearby group numbers alone, precision, recall and F1 are 0.80 / 0.74 / 0.77 for the baseline
  and 0.83 / 0.75 / 0.79 for the default.
- **Both thresholds still need calibration on real bursts.** A Holidays group can hold many viewpoints of a scene, and
  all pairs are scored, while dated candidates share an owner, a camera model and a capture window.
- On the portraits that `SceneEmbedderTests` used earlier, DINOv2 rated the middle third of one closer to it than
  another portrait, while SigLIP 2 scored the other portrait 0.69 and the crop 0.68. The test's current photos show no
  such difference between the models.

## Eye openness

`curation.eyes_closed_limit` defaults to 0.15. It was set on 1,304 faces that YuNet found in about 1,070 private family
photos. 351 of them were labelled by hand, from small crops with the scores in view: the 150 lowest by each candidate
measure and 120 at random. So the figures are rough.

| Eye openness under | Shut eyes found | Lowered eyes found | Open eyes flagged | Laughing squints flagged |
|---|---|---|---|---|
| 0.12 | 79% | 76% | 0.0% | 24% |
| 0.14 | 92% | 86% | 0.4% | 35% |
| 0.16 | 96% | 92% | 1.0% | 45% |
| 0.18 | 96% | 95% | 1.6% | 66% |

- **Lowered eyes are not told from shut ones**, by the lid gap or by MediaPipe's blink and look-down blendshapes.
- **Laughing squints are the false alarms.** A third of them are under the default limit.
- **Keep the second mesh pass.** On the region of YuNet's box alone the lid gap finds 83% of shut eyes at 0.16.
- **Alternatives tried.** The blink blendshape is no better: it and the lid gap each rank a face with no visible iris
  above an open one 98 to 99% of the time, and its net does not load in OpenCV 4.9. OpenVINO's `open-closed-eye-0001`
  classifier manages 86% and calls open eyes closed with full confidence.
- **A face YuNet misses has no reading.** It found none in 9 of 30 stock photos of closed eyes: people lying down,
  tilted heads and extreme close-ups.
- Not measured: the comparison within a Person, as the photos carried no identities.
- A score that ranks frames must not average across faces, or it hides a single poor face in a group shot.

## A description's match probability

`search.describe.min_probability` defaults to 0.00009: the probability that 90% of true image and description pairs
reach, rounded down to one significant figure. The model gives a pair the probability `sigmoid(cosine · t + b)`
(`SceneModel.SIGLIP2_LOGIT_SCALE`, `SIGLIP2_LOGIT_BIAS`).

Measured on **COCO 2017 val** (Lin et al., ECCV 2014): 5,000 everyday photos with 25,014 captions, images and texts
embedded as the application embeds them. A description is shorter than a caption, so each caption is cut to its noun
phrase by spaCy's `en_core_web_sm` parse, without verbal clauses ("a man in a red shirt riding a wave" gives "a man in a
red shirt"). A true pair is an image and a phrase of one of its captions (21,838 different ones). A mismatched pair is a
phrase and any image it was not cut from (67.5 million).

| Probability | Cosine | True pairs kept | Mismatched pairs admitted | Photos found of 5,000, median (90th percentile) |
|---|---|---|---|---|
| 0.5 | 0.149 | 17.5% | 0.02% | 0 (3) |
| 0.1 | 0.129 | 35.9% | 0.10% | 2 (16) |
| 0.01 | 0.108 | 58.0% | 0.38% | 10 (53) |
| 0.001 | 0.087 | 75.5% | 1.01% | 36 (117) |
| 0.0003 | 0.077 | 83.4% | 1.67% | 62 (173) |
| 0.0001 | 0.067 | 89.6% | 2.67% | 92 (270) |
| 0.00009 (the default) | 0.066 | 90.2% | 2.80% | 95 (281) |
| 0.00001 | 0.047 | 97.7% | 7.12% | 195 (802) |
| 0.000001 | 0.026 | 99.6% | 17.09% | 436 (2,257) |

The same rule over other texts for the same images, since what a user writes lies between them:

| Texts | Different pairs | True pairs: median probability | 90% reach | Rounded down | Mismatched admitted there |
|---|---|---|---|---|---|
| The captions as written (median 10 words) | 25,007 | 0.53 | 0.0146 | 0.01 | 0.42% |
| Their noun phrases (median 4 words) | 21,838 | 0.024 | 0.0000928 | 0.00009 | 2.80% |
| The head noun's bare chunk, without the prepositional phrases (median 2 words: "a man") | 19,649 | 0.0042 | 0.0000327 | 0.00003 | 7.74% |

- **The default is this low on purpose. Do not read the probability as a likelihood.** The model was trained against
  whole captions, and the shorter the text, the lower a true pair scores.
- A phrase finds about one photo in fifty, so in a Library of more than about 50 × `search.describe.max_results` photos,
  that limit, not the threshold, ends most searches.
- The share of mismatched pairs admitted is a ceiling on the false matches: a photo that no caption described as "a man"
  can still show one. A Library of other subjects than COCO's everyday scenes can sit elsewhere on the scale.
- **The application's path matches the reference.** On the first 1,000 images, its embeddings and those of the
  checkpoint's processor and PyTorch model retrieve a caption's own image alike, 72.9% against 72.8%. The image
  embeddings are at a median cosine of 0.993 to the reference's, the difference being the resize.
- **Keep lowercasing the text.** It is worth three points there: the reference with the captions as written retrieves
  69.6%.

## A description's weaker matches

`search.describe.weaker_match_ratio` defaults to 0.75: the lowest fraction of the best match's cosine, to 0.05, at which
nine in ten of the photos above the line show what the description names. Keep it a fraction, not a second probability:
a cosine at which the good matches of a sentence end is above every match of a two-word one.

Measured on COCO 2017 val again. The descriptions are the names of COCO's 80 object categories ("dog", "traffic light").
The results are the photos within the default match threshold, the nearest 1,000 at most (the default result limit
then), and a photo is right when COCO annotates the category in it, at any size. Each figure is the mean over the 80
categories:

| Ratio | Photos above the line, median | Right, of those above | Right results kept above | Wrong results let above | Kept less let (Youden's J) |
|---|---|---|---|---|---|
| none (the whole results) | 172 | 52.9% | 100% | 100% | 0 |
| 0.50 | 142 | 60.5% | 94.1% | 71.0% | 0.231 |
| 0.60 | 94 | 76.8% | 79.1% | 28.4% | 0.507 |
| 0.65 | 79 | 83.9% | 69.8% | 15.2% | 0.546 |
| 0.70 | 62 | 88.2% | 60.1% | 8.3% | 0.518 |
| 0.75 (the default) | 46 | 91.5% | 50.1% | 4.4% | 0.458 |
| 0.80 | 34 | 94.4% | 40.0% | 2.1% | 0.379 |
| 0.90 | 10 | 97.7% | 17.4% | 0.3% | 0.171 |

- **0.65 separates right from wrong best, and is not the default on purpose.** Nothing under the line is hidden, so a
  right photo there costs a scroll, while a wrong one above it defeats the line. The default leaves half the right
  results under it. An Admin who would rather have fewer right photos under the line than fewer wrong ones above it can
  set 0.65.
- With an article before the name ("a dog") the figures move little: 92.4% right above the line at 0.75, 89.8% at 0.70,
  and the best separation at 0.65 again.
- For a caption as written, its own photo is above the line at 0.75 for 91.3% of 5,000 captions, with a median of 8
  photos above the line.
- Not measured: descriptions that tell two alike subjects apart ("woman holding a baby" against a man holding one),
  which the cosine ranks close together.
