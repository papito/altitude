# Face detection

Review of commit `30cc7aad`. Scope: from a file entering the import or refresh pipeline to Face rows and files existing
for it, and what the UI and routes show of them. Matching (people, votes, merges) is a sibling review; only the hand-off
to it is covered here.

## 1. Executive summary

The feature is carefully built where it touches the database and the pipeline: detection runs outside transactions,
Faces and their files are stored and rolled back together, every delete path settles covers and counts, routes are
gated, and face boxes are in one coordinate space from the detector to the browser. I found no data-loss or security
defect in the detection path.

The weak part is the image processing itself, which is tested on a few color portraits only:

- **No single-channel image can be imported at all** (FD-1, High). A grayscale JPEG, PNG or TIFF of 50 px or more makes
  the detector throw, and the whole asset is dropped as "Unknown error". Confirmed by a pipeline test and on a running
  instance with a JPEG that macOS `sips` wrote. A one-line conversion fixes it (tried, then reverted).
- **A picture that holds the same face crop twice is refused** as "Same person detected twice" (FD-2, Medium).
- **The embedding's preprocessing departs from the model's reference pipeline in two places** (FD-3, Medium): the
  alignment is fitted by RANSAC, which uses all five landmarks for only 7 of 253 sample faces and just two of them for
  30%, and the pixels are scaled to [0, 1] where the model expects [-1, 1]. Profile faces get visibly wrong crops.
- **Three of the four files stored per Face are never read**, and they are 99.9% of the bytes: 99 MB for the 50 Faces
  of a sample import, of which 60 KB is served (FD-4, Medium). A Video encodes all four for every detection in every
  Sampled frame and keeps them in the heap until clustering ends (FD-5, Medium).
- Smaller: detectors orphaned by idle import threads (FD-6), a box clamp that is wrong past the left and top edges
  (FD-7), a WebP crop served as `image/png` (FD-8), Settings read per frame in a Video (FD-9).

Nothing can re-run detection on stored assets, so every fix to the detector or the embedding applies to new imports
only. That is the main structural gap (section 4).

## 2. Architecture overview

**Flow.** `DetectFacesFlow` (`pipeline/flows/DetectFacesFlow.scala:25`) runs on the import dispatcher, up to
`importParallelism` assets at once, and calls `FaceRecognitionService.detect`
(`service/FaceRecognitionService.scala:137`): a still image goes to `FaceDetectionService.extractFaces`, a Video to
`detectInVideo`, an animated image is skipped. `MeasureImageFlow` adds each Face's sharpness, and `RecognizeFacesFlow`
(one asset at a time) matches and stores. The refresh queue of External assets reuses the first two stages and stores in
`LibraryService.completeRefresh` through `replaceFaces`. Nothing else triggers detection: not an Edit (boxes are mapped
through the Edit's geometry in the browser), not a recycle or restore (Faces stay), not a Settings change.

**`extractFaces`** (`service/FaceDetectionService.scala:260-332`), per image or frame:

1. Decode upright (`ImageUtil.matFromBytes`, EXIF orientation applied by OpenCV).
2. YuNet on a copy shrunk to `face.detection.bounding_box_size` (1280), boxes and landmarks scaled back, boxes under
   `face.detection.min_face_size` dropped (`:201-257`). One detector per thread (`ThreadLocal`, `:195`).
3. Per detection: similarity warp by five landmarks onto the 112 px ArcFace template (`:335-352`), ArcFace embedding
   from a shared net (`NetPool`, `:355-383`), L2 norm as the Face quality, tier from `face.quality.*`.
4. Per detection: four encoded images (raw crop PNG, 80 px display WebP, aligned PNG, aligned gray PNG) and the crop's
   SHA-256 (`:289-305`). Detections under the keep threshold are dropped last.

**Videos** (`FaceRecognitionService.scala:208-241`): `extractFaces` on up to 120 Sampled frames, then leader clustering
and a centroid merge. A cluster becomes one Face with its best detection's crop and the centroid as vector.

**Storage.** `face` row (box, score, vector, checksum, quality, tier, frame time, sharpness) through
`PersonService.addFace`, four files through `FileSystemStoreService.addFace`, both inside `withFaceFiles`, which deletes
the files on rollback. `face_01` makes the crop checksum unique per asset.

**Exposure.** The Detail panel's People section carries each box as `data-face-box`
(`views/htmx/detail_panel_people.scala.html`); `face-highlights.js` draws them as fractions of the upright size. The
display crop is served by `ContentViewController` (`routes/web/ContentViewController.scala:100-103`).

**Where the complexity lies.** Native memory (detectors, nets, decoded images) that the JVM's collector does not see;
three decodes of each image; the coupling between a model's training-time preprocessing and thresholds calibrated on
whatever the code does today; and failure semantics, where any exception in detection drops the asset while a failed
measurement does not.

## 3. Bugs and correctness concerns

### FD-1. Single-channel images cannot be imported

- **Severity:** High. **Confidence:** Confirmed by test and by running the app.
- **Files:** `altitude/src/altitude/core/util/ImageUtil.scala:31`,
  `altitude/src/altitude/core/service/FaceDetectionService.scala:227-231` and `:260-263`,
  `altitude/src/altitude/core/pipeline/PipelineUtils.scala:143-148` and `:105`,
  `altitude/src/altitude/core/service/WatchFolderService.scala:880`.
- **Problem:** `matFromBytes` decodes with `IMREAD_ANYCOLOR`, so a grayscale file yields a 1-channel `Mat`.
  `ImageMeasurement` handles that on purpose (`toGray`, `histogramOf`), but `detectFacesWithYunet` passes it to YuNet,
  whose first convolution needs 3 channels and throws a `CvException`. The stage guard turns it into a drop that no
  cause names, so the reason is "Unknown error" and the log has an ERROR with a stack trace. Images under
  `min_face_size` on their short side escape, as detection returns before the net runs.
- **Scenario:** a black-and-white film scan saved as grayscale JPEG, a bilevel TIFF of a document, a 16-bit gray PNG.
  On the scratch instance, `sips -m "Generic Gray Gamma 2.2 Profile.icc" affleck.jpg` gave a 1-component JPEG whose
  upload ended `failed | Unknown error`, beside three color files that imported.
- **Impact:** the file never becomes an asset. An upload shows an unexplained failure (run). By reading, not run: a
  Watch folder counts a failed attempt on each of three scans and then leaves the file; an External folder gives the
  file up after as many, so it has no asset; an External asset rewritten as grayscale is never refreshed.
- **Fix:** make the detection input 3-channel. Tried and reverted, after
  `matFromBytes` in `extractFaces(data, …)`:
  `if imageMat.channels() == 1 then Imgproc.cvtColor(imageMat, imageMat, Imgproc.COLOR_GRAY2BGR)`. With it the test
  below passes. Better placed in `extractFaces(imageMat, …)` on a copy, so a caller's `Mat` is not changed.
  Alternative: decode for detection with `IMREAD_COLOR`.
- **Effort:** S.
- **Reproduction** (in `ImportPipelineServiceTests`, tagged `Focused`, `env -u JAVA_HOME make test-focused-sqlite`):

```scala
  test("A grayscale photo is imported with its Face", Focused) {

    /**
     * Setup:
     *
     * `people/affleck.jpg` saved again as a single-channel JPEG, as a black-and-white scan is, and staged as an upload.
     *
     * Assertions:
     *
     * The photo is imported and has one Face.
     */
    val color = altitude.core.util.ImageUtil.matFromBytes(IntegrationTestUtil.getImportAsset("people/affleck.jpg").bytes)
    val gray = new org.opencv.core.Mat()
    org.opencv.imgproc.Imgproc.cvtColor(color, gray, org.opencv.imgproc.Imgproc.COLOR_BGR2GRAY)
    val jpeg = new org.opencv.core.MatOfByte()
    org.opencv.imgcodecs.Imgcodecs.imencode(".jpg", gray, jpeg)
    val upload = testApp.service.library.fileToAsset("gray.jpg", testApp.service.staging.stage(jpeg.toArray))

    val asset = imported(runPipeline((upload, PipelineContext(testContext.repository, Some(testContext.user)))))

    testApp.service.person.getAllAssetFaces(asset.persistedId) should have size 1
  }
```

  Observed:

```
- A grayscale photo is imported with its Face *** FAILED ***
  Expected one imported asset: Vector((Right(InvalidAsset(Asset: [...] [gray.jpg] ... Type: [image:jpeg],
  Some(CvException [org.opencv.core.CvException: cv::Exception: OpenCV(4.9.0) .../dnn/src/layers/convolution_layer.cpp:396:
  error: (-2:Unspecified error) Number of input channels should be multiple of 3 but got 1 in function 'getMemoryShapes'
```

  A probe through the same pipeline also dropped a gray JPEG and PNG with no face (400x300) and a bilevel TIFF, each
  with reason "Unknown error", and imported a 48x60 gray JPEG. On the running instance: `import_file` row
  `gray-portrait.jpg | failed | Unknown error`, log line `ERROR … PipelineUtils$ - Face detection failed for
  gray-portrait.jpg`.

### FD-2. A picture with the same face crop twice fails its import

- **Severity:** Medium. **Confidence:** Confirmed by test.
- **Files:** `altitude/resources/migrations/sqlite/all.sql:518`, `altitude/resources/migrations/postgres/all.sql:512`,
  `altitude/src/altitude/core/service/FaceDetectionService.scala:304`,
  `altitude/src/altitude/core/service/PersonService.scala:137-143`,
  `altitude/src/altitude/core/pipeline/flows/RecognizeFacesFlow.scala:31-35`, `docs/faces.md:155`.
- **Problem:** `face_01` is unique over (asset, crop checksum). Two detections whose crops are byte for byte the same
  violate it on the second insert, and the flow reports the asset as dropped with "Same person detected twice.". The
  checksum has no other reader (searched), so the index's only effect is this refusal. `docs/faces.md` records the
  behavior as intended; I found no reason for it.
- **Scenario:** a sheet of passport photos, a photo-booth strip, a collage or meme that repeats one picture. In a PNG
  any repeat at the same offset within the detector's grid qualifies; in a JPEG, tiles aligned to the 16 px blocks do
  (a 2x2 sheet gave three identical checksums out of four). Images wider than 1280 px are probably less exposed, as the
  shrink moves each box by a pixel (not tested).
- **Impact:** a legitimate file is refused, with a message that reads as a fact about people rather than a reason.
- **Fix:** keep one of the identical detections (`distinctBy(_.face.checksum)` where `extractFaces` returns), or drop
  the uniqueness and the checksum with it (see FD-4, which removes the crop the checksum is of). Then
  `SamePersonDetectedTwiceException` and its four mentions go.
- **Effort:** S.
- **Reproduction** (same suite and command):

```scala
  test("A sheet that repeats one portrait is imported", Focused) {

    /**
     * Setup:
     *
     * A 704x448 PNG that holds the same 320x448 portrait twice, side by side, as a sheet of passport photos does, staged as an
     * upload.
     *
     * Assertions:
     *
     * The sheet is imported.
     */
    import org.opencv.core.{CvType, Mat, MatOfByte, Rect, Scalar, Size}
    val color = altitude.core.util.ImageUtil.matFromBytes(IntegrationTestUtil.getImportAsset("people/affleck.jpg").bytes)
    val portrait = new Mat()
    org.opencv.imgproc.Imgproc.resize(color, portrait, new Size(320, 448))
    val sheet = new Mat(448, 704, CvType.CV_8UC3, new Scalar(255, 255, 255))
    portrait.copyTo(sheet.submat(new Rect(0, 0, 320, 448)))
    portrait.copyTo(sheet.submat(new Rect(384, 0, 320, 448)))
    val png = new MatOfByte()
    org.opencv.imgcodecs.Imgcodecs.imencode(".png", sheet, png)
    val upload = testApp.service.library.fileToAsset("sheet.png", testApp.service.staging.stage(png.toArray))

    val asset = imported(runPipeline((upload, PipelineContext(testContext.repository, Some(testContext.user)))))

    testApp.service.asset.getById(asset.persistedId).isPipelineProcessed shouldBe true
  }
```

  Observed: `*** FAILED *** Expected one imported asset: … Some(altitude.core.SamePersonDetectedTwiceException: Face
  already exists for person 440a16b7-… in asset 3b2afd42-…)`.

### FD-3. The embedding's input differs from what the model was trained on

- **Severity:** Medium. **Confidence:** the two deviations are confirmed by reading, against InsightFace's reference
  code; their size is measured on the sample images; the effect on matching real libraries is plausible, not measured
  (no labelled set).
- **Files:** `altitude/src/altitude/core/service/FaceDetectionService.scala:85-100` (the estimator, `:92`) and
  `:356-363` (the blob).
- **Problem 1, alignment.** `Calib3d.estimateAffinePartial2D` defaults to RANSAC with a 3 px threshold in the 112 px
  template. Real faces miss the frontal template by more than that, so RANSAC fits the transform to a subset of the
  five landmarks. InsightFace's `norm_crop`, which `w600k_r50` was trained with, uses a least-squares similarity over
  all five (`skimage` `SimilarityTransform.estimate`). Over the 253 faces YuNet finds in the sample `people/` and
  `groups-of-people/` images:

  | Landmarks RANSAC used | Faces | Mean cosine distance between this embedding and the least-squares one | Over 0.2 |
  |---|---|---|---|
  | 5 | 7 | 0.000 | 0 |
  | 4 | 50 | 0.050 | 0 |
  | 3 | 119 | 0.078 | 2 |
  | 2 | 77 | 0.231 | 28 |

  The worst twelve (distance 0.49 to 0.96, against a match threshold of 0.55) are all profile faces fitted from two
  landmarks: the stored crop is zoomed in, tilted and cut off, where the least-squares crop shows the whole face
  upright (sheet:
  `/private/tmp/claude-501/s/657177454947/scratchpad/agents/face-detection/align/worst-ransac-left-ls-right.png`).
  At the default thresholds the tier changes for 17 of the 253: 14 move up with least squares (12 match-only to
  enrolled, 2 dropped to kept) and 3 move down. On ten same-person pairs of the test fixtures, which are near frontal,
  the distances do not move (mean change -0.004).
- **Problem 2, normalization.** The blob is `pixel / 255`, mean 0. InsightFace feeds `(pixel - 127.5) / 127.5` unless
  the graph begins with `Sub` and `Mul` nodes; this one begins `Conv_0, PRelu_1, BatchNormalization_2` (printed from
  the loaded net). The net is robust to it: of ten same-person pairs of the fixtures, six come 0.02 to 0.03 closer with
  the reference scaling and four move by under 0.01; different-person distances over 1,485 sample pairs are unchanged
  (minimum 0.76 and 0.78); norms rise by about 0.5.
- **Scenario:** a person photographed in profile gets a crop of cheek and nose. Its embedding either falls under the
  quality floor and the Face vanishes, or it is stored and matches neither the person's frontal Faces nor a second
  profile, and starts an "Unknown" person.
- **Impact:** missed and split people on non-frontal faces; quality thresholds calibrated on distorted crops.
- **Fix:** replace the estimator with the closed-form least-squares similarity (about ten lines, no OpenCV call), and
  feed `(pixel - 127.5) / 127.5`. Both change every embedding, so do them together, re-check
  `face.quality.*` and `face.recognition.cosine_distance_threshold` on a labelled set, and re-embed stored Faces (there
  is no path for that today, see section 4).
- **Effort:** S for the code, M with the evaluation and the thresholds.
- **How it was measured:** probes in `FaceDetectionTests` (reverted) that aligned each detection both ways, embedded
  both through `getArcFaceEmbedding`, and a second net with the reference scaling. Reference:
  `python-package/insightface/utils/face_align.py` and `model_zoo/arcface_onnx.py` of `deepinsight/insightface`.

### FD-4. Three of a Face's four files are never read

- **Severity:** Medium (storage and import time). **Confidence:** Confirmed by reading and by running the app.
- **Files:** `altitude/src/altitude/core/service/FaceDetectionService.scala:281-293`,
  `altitude/src/altitude/core/service/filestore/FileSystemStoreService.scala:62-73` and `:190-197`.
- **Problem:** `addFace` writes `-detected.png` (the raw crop, lossless), `-aligned.png`, `-aligned-gs.png` and
  `-display.png`. Only `getDisplayFaceById` has a caller outside tests (the content route). The other three getters
  are reached by tests alone. Each detection pays for a PNG encode of the full-resolution crop, a decode of that same
  PNG to make the thumbnail (`makeImageThumbnail(crop, …)` takes bytes, `ImageUtil.scala:113`, and also parses them for
  EXIF), a histogram equalization and two more PNG encodes.
- **Measured:** crop PNG 746 KB for a 571x731 face, 2.4 MB for 1144x1473, 4.45 MB for 1716x2206; display image 1.3 KB.
  On the scratch instance, 50 Faces, most of them from 24-megapixel portraits, take 99 MB under `faces/`, of which
  60 KB is ever served.
- **Impact:** about 2 MB of dead data per Face in a library of camera originals, in the Data directory, in backups, and
  in the Recovery window's cost that READINESS already lists; slower detection; and FD-5.
- **Fix:** store the display image alone, made from the crop `Mat` (`makeImageThumbnail(image: Mat, 1, …)`). Write the
  aligned crop only under `face.debug.enabled`, which already dumps it. With FD-2's uniqueness gone the checksum and
  the crop's PNG encode go too.
- **Effort:** S to M (four file kinds appear in tests and fixtures).

### FD-5. A Video encodes and holds four images for every detection in every Sampled frame

- **Severity:** Medium. **Confidence:** Confirmed by reading; sizes measured; the heap peak is computed, not observed.
- **Files:** `altitude/src/altitude/core/service/FaceRecognitionService.scala:211-220` and `:232-241`.
- **Problem:** `detectInVideo` collects `(Face, FaceImages)` for every detection of up to 120 frames, then clusters,
  then keeps one detection's images per cluster. All others were encoded for nothing and sit in the heap until the
  clustering ends.
- **Scenario:** a two-minute 4K selfie clip. One face of about 1100x1400 px is 2.4 MB of PNG per frame (FD-4's
  measurement), so 120 frames hold about 290 MB for one person in one Video, twice that for two people.
  `importParallelism` Videos are detected at once.
- **Impact:** on a small host (2 GB heap, 4 import threads) a folder of such clips can exhaust the heap. An
  `OutOfMemoryError` is not `NonFatal`, so the guard does not turn it into a drop
  (`PipelineUtils.scala:143`); what the dispatcher does with it I did not verify. Also about 60 to 130 ms of encoding
  per detection per frame.
- **Fix:** have the frame pass return the Face and its landmarks only, cluster, then decode the best frame of each
  cluster again and build its images. With FD-4 done the cost shrinks to one small WebP per detection, which may be
  enough by itself.
- **Effort:** M (S after FD-4).

### FD-6. Each idle minute strands the import threads' YuNet detectors

- **Severity:** Low. **Confidence:** mechanism confirmed by test; size confirmed by running the app.
- **Files:** `altitude/src/altitude/core/service/FaceDetectionService.scala:195-196`,
  `altitude/src/altitude/core/Altitude.scala:347-351`, `altitude/src/altitude/core/util/ImportParallelism.scala:18`.
- **Problem:** the import dispatcher is a Pekko `thread-pool-executor`, whose threads time out after 60 s idle
  (`allow-core-timeout` is on by default). Each new thread builds a new detector through the `ThreadLocal`. A dead
  thread's detector holds its native memory until an old-generation collection finalizes it.
- **Measured:** after 70 s idle the dispatcher's first thread was dead and a new one served. The detectors of eight
  threads, on a 1280 px input, stayed in memory through the threads' death and young collections, and a forced full GC
  then freed about 500 MB (514 and 489 MB in two rounds). On the scratch instance, six bursts of eight portraits, a
  minute apart, left the idle RSS at 2.3 to 3.8 GB, against 2.05 GB after a forced GC, with a committed heap of 172 MB.
  It did not grow without bound: the imports' large arrays made G1 run old collections. With small files that may
  happen less often (not tested).
- **Impact:** up to a second generation of detectors (about 70 to 100 MB a thread) alive while the server idles,
  within `THREAD_COST`'s margin on this machine, but no part of the budget that `ImportParallelism` documents.
- **Fix:** hold the detectors in a `NetPool[FaceDetectorYN]` of `importParallelism`, as the ArcFace net is. The bound
  is then explicit and independent of the dispatcher. Or set `thread-pool-executor.allow-core-timeout = off` in the
  overlay, one line.
- **Effort:** S.

### FD-7. A box past the left or top edge keeps its full width or height

- **Severity:** Low. **Confidence:** Confirmed by test.
- **Files:** `altitude/src/altitude/core/service/FaceDetectionService.scala:103-114`.
- **Problem:** `faceDetectToRect` moves a negative `x` or `y` to 0 but does not shorten the box by the overhang, so
  the box ends further right or down than the detection. The right and bottom edges are clamped correctly.
- **Scenario:** a detection at x = -50, width 200 becomes x = 0, width 200: 50 px wider than the face.
- **Impact:** the highlight, the stored crop and the sharpness box include a strip beside the face. YuNet rarely
  reports far outside the image, so the error is small in practice.
- **Fix:** `w = min(origX + origW, imageWidth) - x`, likewise for `h`.
- **Effort:** S.
- **Reproduction** (in `FaceDetectionTests`):

```scala
  test("A face box that extends past the left or top edge is clipped to the part inside the image", Focused) {

    /**
     * Setup:
     *
     * A detection row whose box starts 50 px left of and 30 px above a 1000x800 image and is 200x300 px, so its right edge is at
     * x = 150 and its bottom edge at y = 270.
     *
     * Assertions:
     *
     * The clamped box starts at the image's corner and ends where the detection ends: 150x270 px.
     */
    val row = new Mat(1, 15, org.opencv.core.CvType.CV_32F, new org.opencv.core.Scalar(0))
    row.put(0, 0, Array(-50f, -30f, 200f, 300f))

    val rect = altitude.core.service.FaceDetectionService.faceDetectToRect(row, 1000, 800)

    (rect.x, rect.y, rect.width, rect.height) shouldBe (0, 0, 150, 270)
  }
```

  Observed: `(0, 0, 200, 300) was not equal to (0, 0, 150, 270)`.

### FD-8. The display crop is WebP, stored as `.png` and served as `image/png`

- **Severity:** Low. **Confidence:** Confirmed by running the app.
- **Files:** `altitude/src/altitude/core/service/FaceDetectionService.scala:293`,
  `altitude/src/altitude/core/models/MimedFaceData.scala:9`,
  `altitude/src/altitude/core/service/filestore/FileSystemStoreService.scala:167-170`.
- **Problem:** `makeImageThumbnail` ends in `encodePreview`, which writes WebP. `GET /content/r/<repo>/face/<id>`
  answered `Content-Type: image/png` with `X-Content-Type-Options: nosniff`, body `RIFF....WEBP`.
- **Impact:** browsers decode an image by its signature, so the crop still displays. A strict client, a proxy or a
  future export may refuse it.
- **Fix:** `image/webp` and a `.webp` name.
- **Effort:** S.

### FD-9. A Video's frames each read their own Settings

- **Severity:** Low. **Confidence:** Confirmed by reading.
- **Files:** `altitude/src/altitude/core/service/FaceDetectionService.scala:269`,
  `altitude/src/altitude/core/service/FaceRecognitionService.scala:216` and `:224`, `docs/runtime.md:163`,
  `docs/faces.md:38`.
- **Problem:** the guides promise one snapshot per Video. Each frame's `extractFaces` takes its own, and the Video's
  snapshot is read after the frames.
- **Scenario:** an Admin saves a new keep threshold while a long Video is sampled: its frames are judged by two values.
- **Fix:** pass the `LibrarySettings` into `extractFaces` from `detectInVideo`.
- **Effort:** S.

### Already recorded elsewhere

- Pixel bombs, three decodes per image, decoders in-process with no timeout: `docs/READINESS.md`, Malicious files.
- A Guest is served any Face's crop: `docs/READINESS.md`, Permissions.
- Face images not written by temp file and rename; orphaned files never reconciled: `docs/READINESS.md`, Data safety.
- HEIC, AVIF, WebP likely fail before detection: `docs/READINESS.md`.
- The ArcFace model's non-commercial licence: `docs/READINESS.md`.

## 4. Improvement opportunities

- **A way to detect again.** No job or route re-runs detection on stored assets. So a fix such as FD-1 or FD-3, a
  changed detection Setting, or a model update reaches new imports only; a face dropped as match-only that matched
  nobody is gone for good, and a user cannot add one by hand. A per-asset "detect again" built on `replaceFaces`, which
  already does this for a refresh, would cover all of these. READINESS mentions such a job only for backups. Effort: M.
- **Decide what a detection failure means.** A failed measurement imports the asset unmeasured
  (`AssetService.scala:207`); a failed detection drops the user's file. FD-1 is one consequence. A `require` on an
  empty transform (`FaceDetectionService.scala:94`) or any OpenCV error on one detection is another. Either drop only
  the failing detection, or, once assets can be detected again, import the asset without Faces and say so. Effort: S.
- **Name the failure.** A `CvException` from the decoder (an empty buffer, for one) and an FFmpeg grabber exception
  during frame sampling are "Unknown error" and a retried attempt, where an `ImageException` or `VideoException` would
  be "Cannot decode" and final. Effort: S.
- **Small waste in `detectFacesWithYunet`:** `image.clone()` where no shrink is needed
  (`FaceDetectionService.scala:225`); `srcMat` and `detectionResults` are not released when `detect` throws.
- **Log levels:** "Face region too small" and "Image dimensions too small" are WARN
  (`FaceDetectionService.scala:210`, `:249`) for ordinary input; DEBUG fits. Neither appeared in 52 sample imports.

**Worth preserving**

- Detection outside any transaction, and one asset recognized at a time in upload order.
- `NetPool` with the output copied inside the borrow, and its tests.
- `withFaceFiles`: files deleted on rollback, so a stored Face always has its files.
- One coordinate space for boxes. Checked: EXIF orientations 2, 5 and 6 in JPEG and an `eXIf` chunk in PNG give
  upright boxes, and OpenCV and metadata-extractor agree on each.
- The stored tier (`is_enrolled`) and the Video rules (frames of support, one Face per Person).
- Settings read in the service and passed down; the Settings' validation and cross rules.
- Route gates: `visibleOnly` on the Detail panel, Edit metadata on corrections, a login or signature on content.
- The pinned model files and their shared, locked directory.

## 5. Testing gaps

`FaceDetectionTests` has eight tests, all on color JPEG or PNG portraits with one face.

- A single-channel JPEG, PNG and TIFF through the pipeline (FD-1). No fixture is grayscale; the sample images'
  "monochrome" portraits are 3-component.
- An image with the same crop twice (FD-2). `SamePersonDetectedTwiceException` is produced by no test from an image.
- A face in an image with an EXIF orientation: box coordinates against the upright size. `orientation-6.jpg` has no
  face.
- A profile face: its aligned crop shows the whole face (FD-3). A regression test for the transform on fixed landmarks
  needs no model.
- `faceDetectToRect` at each edge (FD-7); it is a pure function with no unit test.
- A face cut by the image border, a group photo, an image larger than the detection box with small faces.
- A Video: the number of encoded images, or heap held, per Sampled frame (FD-5); a rotated Video's boxes.
- The content route's `Content-Type` against the bytes it serves (FD-8).
- A detection that throws for one face of several: what the asset becomes.
- The dispatcher after an idle minute: detectors do not multiply (FD-6).

## 6. Recommended priorities

1. **FD-1** now: one line and one test, and it unblocks a whole class of files.
2. **FD-2**: stop refusing repeated crops.
3. **FD-4, then FD-5**: store the display image only. It removes most of the per-Face storage, the Video heap risk and
   the checksum.
4. **FD-3** with a labelled evaluation set, together with a "detect again" path, since the fix changes every vector
   and the stored Faces need it too. Do it before real libraries exist: with no users yet, no migration is owed.
5. **FD-6, FD-7, FD-8, FD-9** and the failure semantics, as small follow-ups.

## 7. Remaining uncertainties

- **Matching accuracy of FD-3.** I measured embedding drift, tier changes and crops, not recall on a labelled set of
  non-frontal faces. The fixtures' same-person pairs are near frontal and show no change.
- **FD-6 under small files** and on Linux (glibc keeps freed memory differently). I ran macOS arm64 only.
- **FD-5's heap peak** is arithmetic from measured crop sizes. I imported no 4K Video, and did not check what an
  `OutOfMemoryError` on an import thread does to the queue.
- **Frame time against the player's clock** for a stream whose start time is not zero: the highlight tolerance is
  100 ms. Not tested.
- **Truncated or damaged Videos** during frame sampling: which exception surfaces. Not tested.
- **Browser:** highlights, the Edit's `mapBox` and the Video seek were read, not run. Not verified in a browser.
- **PostgreSQL** was not run, as instructed. Nothing above depends on the engine.
- **Face debug mode** (`face.debug.enabled`) was read only.

**What was executed.** Focused SQLite runs of probe and repro tests in `FaceDetectionTests` and
`ImportPipelineServiceTests` (seven runs). One experimental fix in `FaceDetectionService` (FD-1). A scratch instance on
port 8101 (SQLite, data in the scratch folder): Setup, 52 uploads through the import routes, the content and Detail
panel routes by `curl`, memory read with `ps` and `jcmd`. Two pages of InsightFace's source were fetched for FD-3.

**Clean-up.** Every edit is reverted and `git status --short` prints nothing on the original branch
`worktree-agent-ab3570966cc5a616b`, which is checked out again. The scratch instance (PID 4904) is stopped and the
worktree's Mill daemon shut down. One hung test JVM of my own run (a probe that waited on a latch) was killed by its
PID. Left in place, outside the repo: logs, probe output and the scratch instance's 100 MB data directory under
`/private/tmp/claude-501/s/657177454947/scratchpad/agents/face-detection/`.
