# Curation: a sounder judgement of image quality

From a read-only review of `ImageMeasurement` and `CurationRule` (2026-12-25). The review's own figures came from a
Python copy of the measurement run on the `people/` fixtures (1400 px wide, OpenCV 5.1), so each is marked "simulated"
and is measured again in task A.1 before anything is decided by it.

## Original goals

- A frame is not flagged for what is not its fault: a darker frame as Blurry, a correctly exposed snow frame as Too
  bright, a Person who stepped closer as soft.
- A frame that is worse is not missed: blur visible at 100%, a subject out of focus in front of a sharp background, a face
  too poor to be kept.
- The rule's one suggestion, the only Contender, is never the worse frame.

Out of scope: Eyes closed (its own branch, `closed-eyes-detection`), Sequence matching, a whole-image quality model.

## Status

Not started.

## Confirmed decisions

| Decision | Choice |
|---|---|
| What happens with the review | It becomes this plan, to run as its own task (the user's answer in the Inbox, 2026-12-25). |

Defaults taken, to change on request:

- The rule-only fixes (group B) come first, since they need no new measurement and no new import.
- The new measurements (group C) land in one schema change, as stored values are never measured again and there are
  no libraries to keep.
- The 0 to 100 Image quality score is deleted in group C: nothing reads it.
- A face quality model (group D) is only evaluated, not adopted, by this plan.

## Current behavior

Each row is a weakness the review found. "Verified" means the code was read against the claim; the figures are the
review's simulations.

| # | Weakness | Where | Verified |
|---|---|---|---|
| 1 | Sharpness is the variance of the Laplacian, which grows with contrast squared, and the rule compares it raw. Simulated, one stop under gives 0.57 of the sharpness and 1.5 stops 0.43, under the 0.5 ratio. Blurry outranks Too dark, so a missed flash reads as blur | `ImageMeasurement.qualityOf`, `CurationRule.blurry` | formula yes, figures no |
| 2 | `luminanceGap` flags the frame farther from 0.45, so in a snow burst the right frames (0.70) are Too bright and the underexposed one (0.58) is the only Contender | `CurationRule.luminanceGap` | yes |
| 3 | A 24 MP frame is shrunk 4.7 times before the Laplacian. Simulated, a Gaussian blur of 2 px at full size leaves a ratio of 0.62, so it passes | `ImageMeasurement.MEASUREMENT_BOX_SIZE` | figures no |
| 4 | With no comparable Person the whole frame is compared, so a frame that missed the subject and has a sharp background can win | `CurationRule.blurry` | yes |
| 5 | Faces compare on sharpness at up to twice the area. Simulated, that size difference alone gives 0.51 to 0.79 | `CurationRule.SIMILAR_SIZE_FACTOR` | factor yes |
| 6 | A face under the keep threshold is not stored. It shows only as a missing Person, which needs a strict majority of a Sequence, so in a pair of frames it flags nothing | `FaceDetectionService.extractFaces`, `CurationRule.poorFaces` | yes |
| 7 | The 5% clipped and crushed limits lie inside the ordinary range (fixture portraits measure 2.9 to 4.6% crushed), and the notice needs every frame past the limit, so one frame just inside turns nineteen into a Bundle | `all.sql`, `CurationRule.noticeOf` | rule yes |
| 8 | A reference (the sharpest, the nearest to the target) comes from any frame of a chained Sequence, whose ends can differ in zoom and light | `CurationRule.assess` | yes, effect inferred |
| 9 | Noise reads as sharpness. Simulated, a 6 px blur at 24 MP has a ratio of 0.12 clean and 0.60 with heavy noise | `ImageMeasurement` | figures no |
| 10 | Clipping is counted on gray, so a blown red channel on skin is missed | `ImageMeasurement.qualityOf` | yes |
| 11 | The calibration figures in `ImageMeasurement`'s comments predate the `people/` fixtures of 2026-12-24 | `SHARPNESS_HALF_POINT` | yes |

## Design

**Rule only.** No stored value changes, so each applies from the next read of a set.

- Whole-frame sharpness is compared as `sharpness / luminance²` (1).
- Relative exposure flags the frame that is the odd one out against the Sequence's median, names the side by its sign,
  and is skipped between frames of equal exposure time, aperture and ISO (2). A Sequence of two needs the clipped or
  crushed difference to name a side.
- `SIMILAR_SIZE_FACTOR` drops to what task A.1 measures as safe, about 1.3 (5).
- In a Sequence, a frame whose Persons are a strict subset of a mate's has Poor faces (6). Where two frames each hold a different
  Person, neither is flagged.
- An absolute exposure notice shows when most frames of the Sequence are past the limit, and only a frame clearly worse
  than the median is bundled (7).
- A reference comes from the mates within `sequence.max_hash_distance` of the frame's perceptual hash (8).
- The only-Contender suggestion is not offered where the only evidence is whole-frame sharpness (4).

**Measured anew.** One change to both `all.sql` files, and to what an import and a refresh measure.

- An 8 x 8 grid of sharpness at the image's own resolution, normalized by local contrast, less a noise estimate (1, 3,
  4, 9). The rule compares the same place across near-identical frames; frames sharp in different places get a notice.
- Face sharpness from the original pixels on a crop of fixed size, and the face box's luminance (5). The 50 x 50 floor
  goes.
- Clipping from the top bin of each channel of the stored Histogram (10).
- `image_quality`, `SHARPNESS_HALF_POINT`, the exposure weights and the face-union sharpness are removed, with the
  glossary's Image quality score and the rule never to compare two scores.

## Tasks

Server tasks are red-green-refactor with integration tests; `CurationRule` keeps its unit suite.

### A. Evidence

1. A script kept in `scripts/`, run on real camera bursts: the measurement as Altitude makes it, with each figure of
   **Current behavior** measured again. A weakness the figures do not bear out leaves the plan.

### B. Rule only

1. Tests in `CurationRuleTests` for each rule of **Design**, one at a time, then the rule.
2. `docs/sequences.md` (**Curation**), the Settings' help texts, `docs/ui/user-facing-messages.md` for a new reason
   or notice.

### C. Measured anew

1. Tests in `ImageMeasurementTests` as orderings, then the tile grid, the face crop and the face luminance.
2. Both `all.sql` files, `AssetRow`, `FaceRow`, the DAOs, `setOfFile` for a refresh.
3. The rule on the new values, and the removal of the score.
4. A new calibration of every threshold the measurement feeds, recorded in `docs/curation-batch-detection.md`.

### D. A face quality model, evaluated only

1. eDifFIQA(T) (7 MB, OpenCV Zoo, on the 112 px aligned crop) against today's Face quality on the bursts of A.1,
   through `face.debug.enabled`. Its licence is read first. The outcome is a note in
   `docs/curation-batch-detection.md`, not a change.

## Verification

- `make test-unit`, `make test-sqlite`, `make test-psql` and `make test-controllers` green after each group, then
  `make lint`.
- On the bursts of A.1, before and after each group: how many frames each Bundle holds, and for the frames that moved,
  whether a person looking at them agrees.
