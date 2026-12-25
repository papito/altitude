# Curation and Describe search research

The experiments below explain the defaults for Sequence matching and Describe search. Use the
[server guide](sequences.md#matching-frames-into-sequences) and the [modal guide](ui/curation.md) when changing
Curation. The [search guide](search.md#describe-search) owns Describe search behavior.

## Working thresholds (to calibrate on real files)

The first four rows give the Sequence defaults. The homography threshold is an untested starting point.

| Signal | Setting | Default |
|---|---|---|
| Capture gap | `sequence.max_gap_ms` | 60 s |
| pHash Hamming | `sequence.max_hash_distance` | 10 bits, only where an embedding is missing |
| DINOv2 cosine | `sequence.dinov2.min_similarity` | 0.80 |
| SigLIP 2 cosine | `sequence.siglip2.min_similarity` | 0.90 |
| Homography inliers | not built | 30% and up for a burst, 15% for a session |

The SigLIP 2 default is measured on **INRIA Holidays** (Jégou, Douze and Schmid, ECCV 2008): 1,491 personal holiday
photos in 500 groups, a group being the photos of one scene or object. Each image is embedded as an import embeds it
(`ImageUtil.matFromBytes`, `OnnxSceneEmbedder`), and every pair of the images is scored: 1,110,795 pairs, of which the
2,072 pairs of one group are the positives. A rule's precision, recall and F1 are of the pairs it calls alike against
those. The baseline is the rule with the model SigLIP 2 took the place of, the CLIP ViT-B/16 image tower at its
threshold of 0.90:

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

The default of 0.90 preserves recall and improves precision over the baseline. At 0.92, F1 peaks and recall drops
to 0.676. Holidays groups can include many viewpoints of a scene, so recall on this set may differ from recall on
bursts. The experiment scores all pairs, while dated Sequence candidates share an owner, camera model and capture
window. Restricting the experiment to the 11,408 pairs from nearby group
numbers gives precision, recall and F1 of 0.80 / 0.74 / 0.77 for the baseline and 0.83 / 0.75 / 0.79 for the default.
The experiment held the DINOv2 threshold fixed. Both thresholds still need calibration on real bursts.

The portrait and crop fixtures in `SceneEmbedderTests` show a difference between the two models. DINOv2 rates a
tight crop of a portrait closer to the original than another portrait. SigLIP 2 scores the other portrait 0.69 and
the crop 0.68. Both are below the Sequence threshold. The fixture asserts this ordering only for DINOv2.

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

What the figures say:

- **Lowered eyes are not told from shut ones.** The two score alike, by the lid gap and by MediaPipe's blink and
  look-down blendshapes too. So a frame of a Person looking down is flagged, and where the Sequence has another reading
  of that Person the reason names their most open eyes.
- **Laughing squints are the false alarms.** A third of them are under the default limit.
- **The lid gap matches the blink blendshape.** Each ranks a face with no visible iris above an open one 98 to 99% of
  the time. The blendshape net does not load in OpenCV 4.9, so the mesh alone is shipped. OpenVINO's
  `open-closed-eye-0001` classifier manages 86% and calls open eyes closed with full confidence.
- **The second mesh pass matters.** On the region of YuNet's box alone the lid gap finds 83% of shut eyes at 0.16.
- **A face YuNet misses has no reading.** It found none in 9 of 30 stock photos of closed eyes: people lying down,
  tilted heads and extreme close-ups.

The comparison within a Person was not measured, as the photos carried no identities. The scripts are not kept.

## A description's match probability

A description's embedding (`DescribeEmbedder`) and an image's SigLIP 2 Scene embedding give the probability, by the
model, that the two match: `sigmoid(cosine · t + b)` with the checkpoint's learned `t = 112.90` and `b = -16.77`
(`SceneModel.SIGLIP2_LOGIT_SCALE`, `SIGLIP2_LOGIT_BIAS`). A probability of 0.5 is a cosine of 0.149, and a hundredth
of cosine is a factor of about 3 in the odds. The Describe search ends its results at a minimum of this probability,
the Setting `search.describe.min_probability`, which it converts to a cosine (`SceneModel.siglip2Cosine`); this is the
measurement its default comes from. The rule: the probability that 90% of true image and description pairs reach,
rounded down to one significant figure.

Measured on **COCO 2017 val** (Lin et al., ECCV 2014): 5,000 everyday photos with 25,014 captions, five an image.
Each image is embedded as an import embeds it (`ImageUtil.matFromBytes`, `OnnxSceneEmbedder`) and each text as a
description is (`OnnxDescribeEmbedder`). A caption is a sentence ("A woman is sitting on a bench in a park."), where a
description is short ("woman in a park"), so each caption is cut to its noun phrase with spaCy's `en_core_web_sm`
parse: its head noun (the root when the caption is itself a noun phrase, else the subject of its verb) with its
determiners, numbers, adjectives, compounds, coordinated nouns and the prepositional phrases attached to it, and
without verbal clauses ("a man in a red shirt riding a wave" gives "a man in a red shirt"). That leaves 21,838
different pairs of an image and a phrase, 13,507 different phrases with a median of 4 words; the cut is automatic, and
a few phrases are a parser's mistake. A true pair is an image and a phrase of one of its captions; a mismatched pair is
a phrase and any image it was not cut from, 67.5 million of them.

90% of the true pairs reach a probability of 0.0000928 (a cosine of 0.066), so the rule gives **0.00009**:

| Probability | Cosine | True pairs kept | Mismatched pairs admitted | Photos found of 5,000, median (90th percentile) |
|---|---|---|---|---|
| 0.5 | 0.149 | 17.5% | 0.02% | 0 (3) |
| 0.1 | 0.129 | 35.9% | 0.10% | 2 (16) |
| 0.01 | 0.108 | 58.0% | 0.38% | 10 (53) |
| 0.001 | 0.087 | 75.5% | 1.01% | 36 (117) |
| 0.0003 | 0.077 | 83.4% | 1.67% | 62 (173) |
| 0.0001 | 0.067 | 89.6% | 2.67% | 92 (270) |
| 0.00009 (the rule's) | 0.066 | 90.2% | 2.80% | 95 (281) |
| 0.00001 | 0.047 | 97.7% | 7.12% | 195 (802) |
| 0.000001 | 0.026 | 99.6% | 17.09% | 436 (2,257) |

The same rule over other texts for the same images, since what a user writes lies between them:

| Texts | Different pairs | True pairs: median probability | 90% reach | Rounded down | Mismatched admitted there |
|---|---|---|---|---|---|
| The captions as written (median 10 words) | 25,007 | 0.53 | 0.0146 | 0.01 | 0.42% |
| Their noun phrases (median 4 words) | 21,838 | 0.024 | 0.0000928 | 0.00009 | 2.80% |
| The head noun's bare chunk, without the prepositional phrases (median 2 words: "a man") | 19,649 | 0.0042 | 0.0000327 | 0.00003 | 7.74% |

What the figures say. The probability is no likelihood a user can read at face value: the model's sigmoid was trained
against whole captions, and the shorter the text the lower a true pair scores, so a threshold that keeps nine in ten
true pairs of short phrases is four decimal places down. At 0.00009 a phrase finds a median of 95 of the 5,000 photos,
about one in fifty, so with a result limit of 1,000 it is the limit, not the probability, that ends most searches of
a library past some fifty thousand photos; the ranking is by cosine either way, and the best matches come first. The share
of mismatched pairs admitted is a ceiling on the false matches, not their count: a photo that no caption described as
"a man" can still show one. And COCO's photos are of everyday scenes with a few objects each, so a library of other
subjects can sit elsewhere on the scale.

As a check of the whole path, the nearest image of the 5,000 to a caption as written is its own for 53.1% of the
captions, and on the first 1,000 images the application's embeddings and the reference's (the checkpoint's processor
and PyTorch model) retrieve alike, 72.9% against 72.8%: the text embeddings are the same, and the image embeddings
are at a median cosine of 0.993 to the reference's, the difference being the resize. Lowercasing the text, which the
application does, is worth three points there: the reference with the captions as written retrieves 69.6%. The
scripts are not kept.

## A description's weaker matches

The match probability above ends a Describe search where nine in ten true matches are kept, which is far down the
ranking: a description of a COCO category finds a median of 172 of the 5,000 photos, of which about half show it. So
the results say where their tail begins: a result is a weaker match when its cosine to the description is under a
fraction of the best match's, the Setting `search.describe.weaker_match_ratio`, and the weaker matches follow the
others under a header. The line is a fraction of the best match and not a second probability because the cosines of
a description are on a scale of their own: the shorter the text, the lower a true pair scores (above), so a cosine
that ends the good matches of a sentence is over every match of two words. This is the measurement the default comes
from. The rule: the lowest fraction, to 0.05, at which nine in ten of the photos above the line show
what the description names. Nothing is hidden under the line, so a right photo under it costs a scroll, and a wrong
one above it is the line failing at what it is for.

Measured on **COCO 2017 val** again, its 5,000 photos embedded as an import embeds them (the preparation of
`OnnxSceneEmbedder` over the application's image tower, checked on two photos to give the embedding the application
stored, at a cosine of 1.0000). The descriptions are the names of COCO's 80 object categories ("dog", "traffic
light"), lowercased and embedded by the checkpoint's text tower, which `OnnxDescribeEmbedder` reproduces. A
description's results are the photos within the default match threshold (a cosine of 0.066), the nearest 1,000 at
most, and a photo is right when COCO annotates the category in it, at any size. Each figure is the mean over the 80
categories:

| Ratio | Photos above the line, median | Right, of those above | Right results kept above | Wrong results let above | Kept less let (Youden's J) |
|---|---|---|---|---|---|
| none (the whole results) | 172 | 52.9% | 100% | 100% | 0 |
| 0.50 | 142 | 60.5% | 94.1% | 71.0% | 0.231 |
| 0.60 | 94 | 76.8% | 79.1% | 28.4% | 0.507 |
| 0.65 | 79 | 83.9% | 69.8% | 15.2% | 0.546 |
| 0.70 | 62 | 88.2% | 60.1% | 8.3% | 0.518 |
| 0.75 (the rule's) | 46 | 91.5% | 50.1% | 4.4% | 0.458 |
| 0.80 | 34 | 94.4% | 40.0% | 2.1% | 0.379 |
| 0.90 | 10 | 97.7% | 17.4% | 0.3% | 0.171 |

With an article before the name ("a dog", "an apple") the figures move little: 92.4% right above the line at 0.75 and
89.8% at 0.70, and the best separation at 0.65 again.

What the figures say. At **0.75** nine in ten photos above the line are right and one wrong result in twenty-three is
let above it, at the price of half the right results standing under the header, where they are still shown, best
first. The line that separates right from wrong best, by the right results kept above less the wrong ones let above,
is lower, at 0.65: 84% right above it, 70% of the right results kept. An Admin who would rather have fewer right
photos under the header than fewer wrong ones above it lowers the Setting to that. A category's name is the plainest
description there is; for a caption as written, which says more than a short description does, the caption's own
photo is above the line at 0.75 for 91.3% of 5,000 captions, one an image, with a median of 8 photos above the line.
COCO annotates each category wherever it shows, however small, so a wrong photo here is one without the thing, and
the figures say nothing of a description that tells two alike subjects apart ("woman holding a baby" against a man
holding one), which the same cosine ranks close together. The scripts are not kept.

## Research options

- **Sequence matching.** Test camera burst tags, focal length or filename sequence as additional signals. Consider
  Person overlap for borderline pairs. Keypoint matching with geometric verification may help when crops or changes
  in framing disagree with the existing signals. Evaluate it on borderline pairs to bound the per-import cost.
- **Similar-image search.** SigLIP 2 already has a ranking path for Describe search. Test image queries against that
  ranking and measure whether a DINOv2 index improves results for reframed photos.
- **Image quality.** Compare Tenengrad sharpness, subject-region sharpness, noise and motion-blur estimates with the
  existing measurements. `MeasureImageFlow` has a decoded frame, so these experiments can reuse it. For model-based
  quality, compare BRISQUE or NIMA with a head trained on the stored SigLIP 2 embeddings.
- **Faces.** Video face clustering could inform experiments on whether several frames improve recognition of the same
  Person. For Eyes closed, a model that tells lowered eyes and laughing squints from shut ones would lift the
  limitations that **Eye openness** records.
- **Ranking.** Curation uses explainable Bundle tests for poor faces and missing people. A future score would need
  to preserve those signals so averaging across faces cannot hide a single poor face in a group shot.
