# Replacing the face recognition model

**No freely licensed model matches what Altitude has now.** A loss can be avoided by licensing InsightFace's model, or by
offering a choice of models. Altitude also isn't using its current model properly, and fixing that would improve accuracy
whichever way this goes.

## What was measured

On 2026-12-24, a simulated import of 13,233 public photos of 5,749 people, using Altitude's detector and matching rule.
Each setup is tuned so that about 0.3% of photos land on the wrong person.

| Setup | Duplicate people created | Side-view pairs judged correctly | License |
|---|---|---|---|
| Current model, used correctly | **about 145** | 99.3% | Non-commercial research |
| Altitude today | about 230 | 99.2% | Non-commercial research |
| AuraFace + SFace combined | about 530 | 97.5% | Apache 2.0, but SFace's training data is unexplained |
| AuraFace alone | about 890 | 95.6% | Apache 2.0, says its data allows commercial use |
| SFace alone | about 1,130 | 97.0% | Apache 2.0, same doubt |

The photos are the public [Labeled Faces in the Wild](https://ndownloader.figshare.com/files/5976018) set (a 180 MB
download). They are mostly front-facing public figures, so children and siblings are untested. AuraFace doesn't name its
training data either. An automatic second pass to merge duplicates helped, but didn't close the gap.

Other strong models are no easier: AdaFace needs a paid license for commercial use, and LVFace is research-only.

## Results on a personal photo folder

One import in file order of the 362 photos and 6 videos in `~/Desktop/images` on the development Mac, on 2026-12-24,
through a copy of Altitude's import rules. The folder has no names to check against, so the counts show how many people each setup
created, not how many are right.

| Setup | People created | Seen in 3 or more photos or videos | Seen in only one |
|---|---|---|---|
| InsightFace, fixed | 18 | 11 | 6 |
| Altitude today | 22 | 12 | 9 |
| AuraFace + SFace | 44 | 14 | 29 |
| AuraFace alone | 62 | 15 | 44 |

"Fixed" is the current model with the scaling and alignment corrected, at the match limit of 0.55.

## Options

1. **License InsightFace's model.** Nothing is lost, and it runs offline with no license server.
2. **Let the Admin choose at Setup.** Professionals get AuraFace or supply their own licensed model; everyone else gets
   the current one. Switching later means processing every face again.
3. **Ship AuraFace + SFace.** Everyone gets one model setup, with roughly twice today's duplicates and an open question
   about SFace.

## Are the fees known?

**No, they're negotiated.** InsightFace's licensing page gives no prices and says to contact them. Ask for:

- a price that covers everyone who installs Altitude, including forks
- whether it's one-time or yearly
- permission for personal use, since "non-commercial research" may not cover a home photo library

## The accuracy problem in Altitude

- **Scaling:** Altitude feeds the model pixel values from 0 to 1, but InsightFace's own code uses -1 to 1.
- **Alignment:** it can ignore some of the five face points when straightening a face. Using all five worked better.

Fixing both cut duplicates on the public photos from about 230 to 145. Keep the match limit at 0.55: raising it to 0.58
cut them further, to about 80, but on the personal photos it merged two different people in 10 of 400 import orders. At 0.55
that happened once in 400.

The face quality thresholds would need recalibrating, and existing faces reprocessing, so do this before the first
release.

## Recommendation

Fix the accuracy problem now, ask InsightFace for a quote, and plan for **option 2**. It works whatever they answer, and
hobbyists lose nothing.

## Sources

- [InsightFace licensing](https://www.insightface.ai/solutions/face-recognition-licensing)
- [InsightFace's input scaling](https://github.com/deepinsight/insightface/blob/master/python-package/insightface/model_zoo/arcface_onnx.py)
- [AuraFace](https://huggingface.co/fal/AuraFace-v1)
- [SFace training data question](https://github.com/opencv/opencv_zoo/issues/313)
- [AdaFace license](https://github.com/mk-minchul/AdaFace)
- [LVFace license](https://github.com/bytedance/LVFace)
