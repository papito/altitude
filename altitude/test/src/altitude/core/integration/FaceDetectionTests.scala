package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.TestVideos
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.jdk.CollectionConverters.*

import altitude.core.Altitude
import altitude.core.service.FaceDetectionService
import altitude.core.util.ImageUtil.matFromBytes

@DoNotDiscover class FaceDetectionTests(override val testApp: Altitude) extends IntegrationTestCore {

  test("The detector finds one Face in the first fixture image") {

    /**
     * Setup:
     *
     * The `people/woman-at-desk.jpg` photo (1400x934) as bytes, detected directly rather than imported.
     *
     * Assertions:
     *
     * Detection keeps exactly one face.
     */
    detectedIn("people/woman-at-desk.jpg") should be(1)
  }

  test("The detector finds a Face in a small image cropped close to it") {

    /**
     * Setup:
     *
     * `people/small-face1.jpg` (75x90) and `people/small-face2.jpg` (79x111), each little more than the face, detected directly
     * rather than imported.
     *
     * Assertions:
     *
     * Detection keeps exactly one face in each.
     *
     * Edge cases:
     *
     * Each whole image is barely larger than the 50 px minimum face box.
     */
    for (file <- List("people/small-face1.jpg", "people/small-face2.jpg")) withClue(s"[$file] ") {
      detectedIn(file) should be(1)
    }
  }

  test("The detector finds a Face in a large portrait") {

    /**
     * Setup:
     *
     * The portraits `people/woman-in-park.jpg` (1400x932), `people/woman-on-grass.jpg` (932x1400) and `people/smiling-man.jpg`
     * (1400x932), detected directly rather than imported.
     *
     * Assertions:
     *
     * Detection keeps exactly one face in each.
     *
     * Edge cases:
     *
     * Each image is larger than the 1280 px detection box, so detection runs on a downscaled copy.
     */
    for (file <- List("people/woman-in-park.jpg", "people/woman-on-grass.jpg", "people/smiling-man.jpg")) withClue(s"[$file] ") {
      detectedIn(file) should be(1)
    }
  }

  test("The alignment is the closest fit to all five landmarks of a face") {

    /**
     * Setup:
     *
     * The landmarks of a face turned to the side: the template's, scaled, rotated and moved, with the nose off its place.
     *
     * Assertions:
     *
     * No nearby transform brings the landmarks closer to the template in total: a small change of the scale, the rotation or the
     * shift, in either direction, takes them farther from it.
     */
    val template = FaceDetectionService.ARCFACE_REF_LANDMARKS_112
    val landmarks = template.zipWithIndex.map {
      (point, i) =>
        val noseShift = if i == 2 then 12.0 else 0.0
        new Point(900 + 4 * point.x - point.y + 5 * noseShift, 700 + point.x + 4 * point.y)
    }

    val transform = FaceDetectionService.estimateSimilarityTransform(landmarks, template)
    val found = List(transform.get(0, 0)(0), transform.get(1, 0)(0), transform.get(0, 2)(0), transform.get(1, 2)(0))

    // The transform's four values are its scale and rotation (a, b) and its shift
    def distanceToTemplate(values: List[Double]): Double =
      val List(a, b, shiftX, shiftY) = values: @unchecked
      landmarks
        .zip(template)
        .map {
          (from, to) =>
            Math.pow(a * from.x - b * from.y + shiftX - to.x, 2) + Math.pow(b * from.x + a * from.y + shiftY - to.y, 2)
        }
        .sum

    for (value <- found.indices; change <- List(-1, 1)) {
      val step = if value < 2 then 0.0001 else 0.1
      withClue(s"[value $value, $change] ") {
        distanceToTemplate(found.updated(value, found(value) + change * step)) should be > distanceToTemplate(found)
      }
    }
  }

  test("An aligned face is embedded as InsightFace's own code embeds it") {

    /**
     * Setup:
     *
     * A synthetic 112x112 image with a different gradient in each channel. The model embeds any image, with or without a face.
     *
     * Assertions:
     *
     * The norm and the first values match those from InsightFace's `ArcFaceONNX` for the same pixels. With another scaling or
     * channel order they would differ.
     */
    val image = new Mat(112, 112, CvType.CV_8UC3)
    for (y <- 0 until 112; x <- 0 until 112) image.put(y, x, 2.0 * x, 2.0 * y, (x + y).toDouble)

    val embedding = testApp.service.faceDetection.getArcFaceEmbedding(image)

    embedding.norm should be(15.42f +- 0.05f)
    embedding.features.take(4).zip(List(-0.0329f, -0.0630f, -0.0131f, -0.0115f)).foreach {
      (value, reference) => value should be(reference +- 0.001f)
    }
  }

  test("A blurred copy of a portrait has a lower embedding norm than the sharp one") {

    /**
     * Setup:
     *
     * `woman-in-park.jpg` letterboxed into a 640x480 clip frame, once sharp and once blurred at FRAME_BLUR. Not the full-size
     * photo, since a blur small against the face disappears in the 112 px alignment.
     *
     * Assertions:
     *
     * The raw ArcFace embedding norm, the measure behind Face quality, is lower for the blurred copy.
     */
    embeddingNorm(TestVideos.personFrame("woman-in-park.jpg")) should be > embeddingNorm(
      TestVideos.personFrame("woman-in-park.jpg", TestVideos.FRAME_BLUR))
  }

  test("A sharp portrait is enrolled") {

    /**
     * Setup:
     *
     * The full-size `people/woman-in-park.jpg` portrait, detected directly rather than imported.
     *
     * Assertions:
     *
     * Its face is enrolled, its quality at or above the enroll threshold.
     */
    val face =
      testApp.service.faceDetection.extractFaces(IntegrationTestUtil.getImportAsset("people/woman-in-park.jpg").bytes).head._1
    face.quality should be >= testApp.settings.library.faceQualityEnrollThreshold
    face.isEnrolled should be(true)
  }

  test("A blurred face is kept as match-only") {

    /**
     * Setup:
     *
     * `woman-in-park.jpg` letterboxed into a clip-sized frame and blurred at FRAME_BLUR, written as a PNG.
     *
     * Assertions:
     *
     * YuNet finds the face, and detection keeps it as match-only, its quality between the keep and enroll thresholds.
     */
    val bytes = Files.readAllBytes(TestVideos.frameStill("woman-in-park.jpg", TestVideos.FRAME_BLUR))
    testApp.service.faceDetection.detectFacesWithYunet(matFromBytes(bytes)).size should be(1)

    val faces = testApp.service.faceDetection.extractFaces(bytes)
    faces.size should be(1)
    faces.head._1.isEnrolled should be(false)
  }

  test("A heavily blurred Face is detected and discarded") {

    /**
     * Setup:
     *
     * `woman-at-desk.jpg` at its own size, blurred at HEAVY_BLUR and written as a PNG.
     *
     * Assertions:
     *
     * YuNet finds the face, yet detection keeps nothing: the face falls below the keep threshold.
     */
    val bytes = Files.readAllBytes(TestVideos.still("woman-at-desk.jpg", TestVideos.HEAVY_BLUR))
    // Detected, so an empty result below is the quality floor at work rather than YuNet giving up
    testApp.service.faceDetection.detectFacesWithYunet(matFromBytes(bytes)).size should be(1)

    testApp.service.faceDetection.extractFaces(bytes) shouldBe empty
  }

  test("Closed eyes are under the seeded Eyes closed limit and open eyes over it") {

    /**
     * Setup:
     *
     * `people/closed-eyes.jpg`, a portrait of a woman with her eyes shut, and three portraits of people whose eyes are open,
     * `people/keanu1.jpg`, `people/woman-in-park.jpg` and `people/woman-on-grass.jpg`, each detected directly.
     *
     * Assertions:
     *
     * Each Face has an eye openness. The shut eyes' openness is under the seeded Eyes closed limit, and that of each open pair is
     * over it.
     */
    val limit = testApp.settings.library.curationEyesClosedLimit
    eyeOpennessIn("people/closed-eyes.jpg") should be < limit
    for (file <- List("people/keanu1.jpg", "people/woman-in-park.jpg", "people/woman-on-grass.jpg")) withClue(s"[$file] ") {
      eyeOpennessIn(file) should be > limit
    }
  }

  test("An imported photo's Face is stored with its eye openness") {

    /**
     * Setup:
     *
     * `people/closed-eyes.jpg`, imported.
     *
     * Assertions:
     *
     * The photo's stored Face has the eye openness that detection gives the photo.
     */
    val importAsset = IntegrationTestUtil.getImportAsset("people/closed-eyes.jpg")
    val asset = testContext.addImportAsset(importAsset)

    val stored = testApp.service.person.getAllAssetFaces(asset.persistedId)
    stored should have size 1
    stored.head.eyeOpenness.get shouldBe eyeOpennessIn("people/closed-eyes.jpg") +- 1e-9
  }

  test("Embeddings computed concurrently match the ones computed one at a time", SkipCi) {

    /**
     * Setup:
     *
     * Two aligned faces embedded one at a time for the expected vectors, then alternately by 8 threads, more than the ArcFace
     * pool has nets, 20 embeddings a thread.
     *
     * Assertions:
     *
     * The two faces' vectors differ, and every concurrent embedding matches its own face's vector within float noise.
     *
     * Edge cases:
     *
     * A net's output shares its data with the net, so copying it after the net is back in the pool would race the next borrower
     * and give a face a wrong vector. The race is intermittent, so one passing run does not prove its absence.
     */
    val faces = List("people/woman-in-park.jpg", "people/smiling-man.jpg").map {
      path => alignedFace(matFromBytes(IntegrationTestUtil.getImportAsset(path).bytes))
    }
    val expected = faces.map(testApp.service.faceDetection.getArcFaceEmbedding(_).features)
    maxDifference(expected.head, expected.last) should be > 0.01f

    val threads = 8
    val executor = Executors.newFixedThreadPool(threads)
    val embedded =
      try {
        val tasks = (0 until threads).map {
          thread =>
            (() =>
              (0 until 20).map {
                i =>
                  val face = (thread + i) % faces.size
                  (face, testApp.service.faceDetection.getArcFaceEmbedding(faces(face)).features)
              }): Callable[IndexedSeq[(Int, Array[Float])]]
        }
        executor.invokeAll(tasks.asJava).asScala.toList.flatMap(_.get())
      } finally executor.shutdown()

    embedded.size should be(threads * 20)
    embedded.foreach { case (face, features) => maxDifference(features, expected(face)) should be < 1e-5f }
  }

  /** How many faces detection keeps in the test resource at `relPath`, read as bytes and detected directly */
  private def detectedIn(relPath: String): Int =
    val importAsset = IntegrationTestUtil.getImportAsset(relPath)
    testApp.service.faceDetection.extractFaces(importAsset.bytes, Some(importAsset.fileName)).length

  /** The eye openness of the one face in the test resource at `relPath`, read as bytes and detected directly */
  private def eyeOpennessIn(relPath: String): Double =
    val importAsset = IntegrationTestUtil.getImportAsset(relPath)
    val faces = testApp.service.faceDetection.extractFaces(importAsset.bytes, Some(importAsset.fileName))
    faces should have size 1
    faces.head._1.eyeOpenness.get

  /** The first face YuNet finds in the image, aligned for ArcFace */
  private def alignedFace(image: Mat): Mat =
    val detection = testApp.service.faceDetection.detectFacesWithYunet(image).head
    testApp.service.faceDetection.alignCropFaceFromDetection(image, detection)

  /** The norm of the raw ArcFace embedding of the first face YuNet finds in the image */
  private def embeddingNorm(image: Mat): Float =
    testApp.service.faceDetection.getArcFaceEmbedding(alignedFace(image)).norm

  /** The largest difference between two vectors over their components */
  private def maxDifference(a: Array[Float], b: Array[Float]): Float =
    a.zip(b).map((x, y) => Math.abs(x - y)).max
}
