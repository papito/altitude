package altitude.core.unit

import altitude.test.TestFocus
import altitude.test.TestResources
import org.bytedeco.javacpp.Loader
import org.bytedeco.opencv.opencv_java
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import org.scalatest.DoNotDiscover
import org.scalatest.OptionValues.*
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.ImageException
import altitude.core.models.Face
import altitude.core.models.Histogram
import altitude.core.models.ImageQuality
import altitude.core.models.PerceptualHash
import altitude.core.util.ImageMeasurement

/**
 * [[ImageMeasurement]]'s Image quality metrics, score and perceptual hash, as orderings on the `people/` photos: most `images/`
 * fixtures are too small to be sharp or soft
 */
@DoNotDiscover class ImageMeasurementTests extends AnyFunSuite with TestFocus {

  Loader.load(classOf[opencv_java])

  /** The default `sequence.max_hash_distance`: the bits two frames of one burst may differ in */
  private val NEAR = 10

  private def fixture(relPath: String): Mat =
    val image = Imgcodecs.imread(TestResources.importFile(relPath).toString, Imgcodecs.IMREAD_COLOR)
    if image.empty() then fail(s"Could not read $relPath")
    image

  private def blurred(image: Mat, sigma: Double): Mat =
    val out = new Mat()
    Imgproc.GaussianBlur(image, out, new Size(0, 0), sigma)
    out

  /** Runs `f` over a flat image of one gray level and releases it */
  private def withFlat[A](gray: Int, channels: Int = 3)(f: Mat => A): A =
    val image = new Mat(120, 160, CvType.CV_8UC(channels), new Scalar(gray, gray, gray, 255))
    try f(image)
    finally image.release()

  /** A Face whose box is the rectangle; nothing else of it matters to the measurement */
  private def faceAt(box: Rect): Face =
    Face(
      x1 = box.x,
      y1 = box.y,
      width = box.width,
      height = box.height,
      detectionScore = 0.9,
      checksum = "",
      features = Array.empty,
      quality = 20.0,
      isEnrolled = true)

  private def measure(image: Mat, boxes: Seq[Rect] = Nil): (ImageQuality, PerceptualHash) =
    val measurement = ImageMeasurement.measure(image, boxes.map(faceAt))
    (measurement.quality, measurement.hash)

  /** The sharpness measured for each box, in the order given */
  private def faceSharpness(image: Mat, boxes: Seq[Rect]): List[Option[Double]] =
    ImageMeasurement.measure(image, boxes.map(faceAt)).faces.map(_.sharpness)

  /**
   * Runs `f` over `people/woman-in-park.jpg` blurred everywhere but a sharp rectangle in the middle, with that rectangle, a box
   * over a blurred corner, and a 30 x 30 box in the sharp rectangle, under the least face area that counts
   */
  private def withPartlySharpPhoto[A](f: (Mat, Rect, Rect, Rect) => A): A =
    val image = fixture("people/woman-in-park.jpg")
    val composite = blurred(image, 3.0)
    val sharpRect = new Rect(image.cols() / 4, image.rows() / 4, image.cols() / 2, image.rows() / 2)
    val sharpSource = image.submat(sharpRect)
    val sharpTarget = composite.submat(sharpRect)
    sharpSource.copyTo(sharpTarget)
    sharpSource.release()
    sharpTarget.release()
    val blurredCorner = new Rect(0, 0, image.cols() / 5, image.rows() / 5)
    val tiny = new Rect(image.cols() / 2, image.rows() / 2, 30, 30)
    try f(composite, sharpRect, blurredCorner, tiny)
    finally List(image, composite).foreach(_.release())

  private def quality(image: Mat, boxes: Seq[Rect] = Nil): ImageQuality = measure(image, boxes)._1

  private def hash(image: Mat): PerceptualHash = measure(image)._2

  private def histogram(image: Mat): Histogram = ImageMeasurement.measure(image, Nil).histogram

  /** A Histogram's channels by name, in the order they are stored */
  private def channelsOf(histogram: Histogram): List[(String, IArray[Float])] =
    List("luminance" -> histogram.luminance, "red" -> histogram.red, "green" -> histogram.green, "blue" -> histogram.blue)

  /** Compares two Histograms channel by channel, bin for bin, within the tolerance */
  private def shouldBeNear(actual: Histogram, expected: Histogram, tolerance: Float): Unit =
    channelsOf(actual).zip(channelsOf(expected)).foreach {
      case ((name, actualBins), (_, expectedBins)) =>
        withClue(s"The $name channel: ") {
          actualBins.indices.foreach(bin => actualBins(bin) shouldBe expectedBins(bin) +- tolerance)
        }
    }

  test("A sharp photo measures sharper and scores higher than its blurred copies", Focused) {

    /**
     * Setup:
     *
     * `people/woman-in-park.jpg` and copies of it blurred with a Gaussian of sigma 1 and sigma 2, measured with no face boxes.
     *
     * Assertions:
     *
     * The sharpness and the score fall with each step of blur, the exposure metrics stay nearly the same, and every score is in
     * [0, 100].
     */
    val sharp = fixture("people/woman-in-park.jpg")
    val soft = blurred(sharp, 1.0)
    val softer = blurred(sharp, 2.0)
    val (sharpQuality, softQuality, softerQuality) = (quality(sharp), quality(soft), quality(softer))

    sharpQuality.sharpness should be > softQuality.sharpness
    softQuality.sharpness should be > softerQuality.sharpness
    sharpQuality.score should be > softQuality.score
    softQuality.score should be > softerQuality.score
    softQuality.luminance shouldBe sharpQuality.luminance +- 0.01
    softQuality.clippedHighlights shouldBe sharpQuality.clippedHighlights +- 0.01
    all(List(sharpQuality.score, softQuality.score, softerQuality.score)) should ((be >= 0).and(be <= 100))
    List(sharp, soft, softer).foreach(_.release())
  }

  test("A narrow image retains a one-pixel short edge and still produces measurements and a hash") {

    /**
     * Setup:
     *
     * Flat mid-gray strips of 3000x1 and 1x3000, past 2560:1, where fitting the long side into the measurement box would round
     * the short side to no pixel; and a 2000x2 strip, whose short side keeps one.
     *
     * Assertions:
     *
     * Each is measured, its short side kept at one pixel: an Image quality at mid luminance, a hash and a Histogram holding every
     * pixel, rather than a failed measurement that would leave the image with no hash and so out of any Sequence.
     */
    List((3000, 1), (1, 3000), (2000, 2)).foreach {
      (width, height) =>
        withClue(s"${width}x$height: ") {
          val image = new Mat(height, width, CvType.CV_8UC3, new Scalar(128, 128, 128))
          try
            val measurement = ImageMeasurement.measure(image, Nil)
            measurement.quality.luminance shouldBe (128.0 / 255) +- 0.01
            measurement.histogram.luminance.sum shouldBe 1.0f +- 1e-4f
          finally image.release()
        }
    }
  }

  test("A solid white image clips, a solid black image crushes, and a mid-gray image does neither") {

    /**
     * Setup:
     *
     * Three flat images: white (255), black (0) and mid-gray (128).
     *
     * Assertions:
     *
     * White is all clipped highlights at luminance 1, black all crushed shadows at 0, and gray neither at about a half. With no
     * edges, each has sharpness and score 0.
     */
    val white = withFlat(255)(quality(_))
    white.clippedHighlights shouldBe 1.0
    white.crushedShadows shouldBe 0.0
    white.luminance shouldBe 1.0 +- 1e-9

    val black = withFlat(0)(quality(_))
    black.clippedHighlights shouldBe 0.0
    black.crushedShadows shouldBe 1.0
    black.luminance shouldBe 0.0 +- 1e-9

    val gray = withFlat(128)(quality(_))
    gray.clippedHighlights shouldBe 0.0
    gray.crushedShadows shouldBe 0.0
    gray.luminance shouldBe 0.5 +- 0.01

    all(List(white, black, gray).map(_.sharpness)) shouldBe 0.0
    all(List(white, black, gray).map(_.score)) shouldBe 0
  }

  test("Grayscale, BGR, and BGRA versions measure alike and unsupported channel counts are rejected", Focused) {

    /**
     * Setup:
     *
     * `people/smiling-man.jpg` as decoded (BGR), converted to one gray channel (as `IMREAD_ANYCOLOR` decodes a grayscale file)
     * and to BGRA, and a two-channel image.
     *
     * Assertions:
     *
     * The three layouts give the same sharpness, luminance and hash within rounding; the two-channel image is an
     * `ImageException`.
     */
    val bgr = fixture("people/smiling-man.jpg")
    val gray = new Mat()
    val bgra = new Mat()
    Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY)
    Imgproc.cvtColor(bgr, bgra, Imgproc.COLOR_BGR2BGRA)

    val (fromBgr, hashBgr) = measure(bgr)
    val (fromGray, hashGray) = measure(gray)
    val (fromBgra, hashBgra) = measure(bgra)
    fromGray.sharpness shouldBe fromBgr.sharpness +- fromBgr.sharpness / 100
    fromBgra.sharpness shouldBe fromBgr.sharpness +- fromBgr.sharpness / 100
    fromGray.luminance shouldBe fromBgr.luminance +- 0.01
    fromBgra.luminance shouldBe fromBgr.luminance +- 0.01
    hashBgr.distance(hashGray) should be <= NEAR
    hashBgr.distance(hashBgra) should be <= NEAR

    withFlat(128, channels = 2)(image => an[ImageException] should be thrownBy measure(image))
    List(bgr, gray, bgra).foreach(_.release())
  }

  test("A solid color puts every pixel in one bin per Histogram channel") {

    /**
     * Setup:
     *
     * A flat BGR image of blue 10, green 128 and red 250 (gray 151), the same with an opaque alpha channel, and a flat white gray
     * image.
     *
     * Assertions:
     *
     * Each channel holds every pixel in the bin of its level, four levels a bin, and every other bin is empty. The alpha channel
     * changes nothing. Every channel of the white gray image has every pixel in the last bin.
     */
    def binsHolding(histogram: Histogram): List[(String, List[Int])] =
      channelsOf(histogram).map((name, bins) => name -> bins.indices.filter(bins(_) > 0).toList)

    val bgr = new Mat(120, 160, CvType.CV_8UC3, new Scalar(10, 128, 250))
    val bgra = new Mat(120, 160, CvType.CV_8UC4, new Scalar(10, 128, 250, 255))
    val fromBgr = histogram(bgr)
    binsHolding(fromBgr) shouldBe List("luminance" -> List(37), "red" -> List(62), "green" -> List(32), "blue" -> List(2))
    all(List(fromBgr.luminance(37), fromBgr.red(62), fromBgr.green(32), fromBgr.blue(2))) shouldBe 1.0f
    histogram(bgra) shouldBe fromBgr
    List(bgr, bgra).foreach(_.release())

    val white = withFlat(255, channels = 1)(histogram(_))
    binsHolding(white).map(_._2) shouldBe List.fill(4)(List(Histogram.BINS - 1))
  }

  test("The Histogram counts each pixel once per channel across image formats and resolutions", Focused) {

    /**
     * Setup:
     *
     * `people/smiling-man.jpg` as decoded (BGR), converted to one gray channel and to BGRA, and enlarged twice.
     *
     * Assertions:
     *
     * Each channel's bins sum to 1, and the color channels differ. The BGRA image has the BGR one's Histogram. The gray image's
     * color channels are its luminance, which is the BGR image's within a hundredth per bin. The enlarged copy's Histogram is the
     * photo's within a hundredth per bin, both counted over the image fitted to the measurement box.
     */
    val bgr = fixture("people/smiling-man.jpg")
    val gray = new Mat()
    val bgra = new Mat()
    val large = new Mat()
    Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY)
    Imgproc.cvtColor(bgr, bgra, Imgproc.COLOR_BGR2BGRA)
    Imgproc.resize(bgr, large, new Size(), 2.0, 2.0, Imgproc.INTER_CUBIC)

    val fromBgr = histogram(bgr)
    channelsOf(fromBgr).foreach((name, bins) => withClue(s"The $name channel: ")(bins.sum shouldBe 1.0f +- 1e-4f))
    fromBgr.red should not be fromBgr.blue

    shouldBeNear(histogram(bgra), fromBgr, tolerance = 1e-6f)

    val fromGray = histogram(gray)
    all(List(fromGray.red, fromGray.green, fromGray.blue)) shouldBe fromGray.luminance
    fromGray.luminance.indices.foreach(bin => fromGray.luminance(bin) shouldBe fromBgr.luminance(bin) +- 0.01f)

    shouldBeNear(histogram(large), fromBgr, tolerance = 0.01f)
    List(bgr, gray, bgra, large).foreach(_.release())
  }

  test("A well-exposed photo scores higher than overexposed or underexposed copies", Focused) {

    /**
     * Setup:
     *
     * `people/woman-on-grass.jpg`, and copies with 160 added to and taken from every channel, saturating to white and to black.
     *
     * Assertions:
     *
     * The blown-out copy has more clipped highlights, the crushed copy more crushed shadows, and both score below the original.
     */
    val image = fixture("people/woman-on-grass.jpg")
    val blown = new Mat()
    val crushed = new Mat()
    Core.add(image, new Scalar(160, 160, 160), blown)
    Core.subtract(image, new Scalar(160, 160, 160), crushed)

    val (original, blownQuality, crushedQuality) = (quality(image), quality(blown), quality(crushed))
    blownQuality.clippedHighlights should be > original.clippedHighlights
    crushedQuality.crushedShadows should be > original.crushedShadows
    blownQuality.score should be < original.score
    crushedQuality.score should be < original.score
    List(image, blown, crushed).foreach(_.release())
  }

  test("Image sharpness measures the entire frame regardless of its Faces", Focused) {

    /**
     * Setup:
     *
     * A photo sharp only in its middle (`withPartlySharpPhoto`), measured with no faces, with a face over the sharp rectangle,
     * with one over a blurred corner, and with one too small to count.
     *
     * Assertions:
     *
     * All four have one sharpness, so images compare on it whatever faces each has. The exposure metrics are the whole frame's
     * too.
     */
    withPartlySharpPhoto {
      (photo, sharpRect, blurredCorner, tiny) =>
        val whole = quality(photo)
        List(sharpRect, blurredCorner, tiny).map(box => quality(photo, Seq(box))).foreach {
          withFace =>
            withFace.sharpness shouldBe whole.sharpness
            withFace.luminance shouldBe whole.luminance
            withFace.clippedHighlights shouldBe whole.clippedHighlights
        }
    }
  }

  test("Faces large enough to measure determine Image quality", Focused) {

    /**
     * Setup:
     *
     * The same photo, scored with no faces, with a face over the sharp rectangle, with one over a blurred corner, and with one
     * too small to count.
     *
     * Assertions:
     *
     * The sharp face scores above the whole frame, which scores above the blurred face, so a sharp portrait on a soft background
     * is not dragged down. The tiny face scores exactly as the whole frame.
     */
    withPartlySharpPhoto {
      (photo, sharpRect, blurredCorner, tiny) =>
        val whole = quality(photo)
        quality(photo, Seq(sharpRect)).score should be > whole.score
        whole.score should be > quality(photo, Seq(blurredCorner)).score
        quality(photo, Seq(tiny)).score shouldBe whole.score
    }
  }

  test("Each Face large enough to measure has its own sharpness", Focused) {

    /**
     * Setup:
     *
     * The same photo, measured with a sharp face, a blurred face and a face too small to count, in that order, then in the
     * reverse order, and with no faces.
     *
     * Assertions:
     *
     * The sharp face measures above the blurred one, so a soft face in a group shot is not averaged away, and the tiny face has
     * none. The values follow the faces' order.
     */
    withPartlySharpPhoto {
      (photo, sharpRect, blurredCorner, tiny) =>
        val measured = faceSharpness(photo, Seq(sharpRect, blurredCorner, tiny))
        measured(0).value should be > measured(1).value
        measured(2) shouldBe None
        faceSharpness(photo, Seq(tiny, blurredCorner, sharpRect)) shouldBe measured.reverse
        faceSharpness(photo, Nil) shouldBe Nil
    }
  }

  test("A face's box is clamped to the image", Focused) {

    /**
     * Setup:
     *
     * A photo, measured with a box reaching past its bottom right corner and with the part of that box inside the image.
     *
     * Assertions:
     *
     * Both measure the same, and neither throws.
     */
    val image = fixture("people/woman-in-park.jpg")
    val inside = new Rect(image.cols() - 100, image.rows() - 100, 100, 100)
    val past = new Rect(image.cols() - 100, image.rows() - 100, 200, 200)
    faceSharpness(image, Seq(past)) shouldBe faceSharpness(image, Seq(inside))
    faceSharpness(image, Seq(inside)).head should not be None
    image.release()
  }

  test("Image quality matches the formula for its component measurements") {

    /**
     * Setup:
     *
     * The score function alone, with metrics chosen by hand.
     *
     * Assertions:
     *
     * At the half-point sharpness and a perfect exposure the score is 50, and a very sharp one is 99 or more. The exposure
     * penalty saturates, so a fully clipped image scores 0 whatever its sharpness; a luminance off the target costs the
     * difference; no edges score 0.
     */
    val K = ImageMeasurement.SHARPNESS_HALF_POINT
    ImageMeasurement.score(K, ImageMeasurement.TARGET_LUMINANCE, 0, 0) shouldBe 50
    ImageMeasurement.score(K * 1000, ImageMeasurement.TARGET_LUMINANCE, 0, 0) should be >= 99
    ImageMeasurement.score(K * 1000, 1.0, clippedHighlights = 1.0, crushedShadows = 0) shouldBe 0
    ImageMeasurement.score(K * 1000, ImageMeasurement.TARGET_LUMINANCE + 0.25, 0, 0) shouldBe (75 +- 1)
    ImageMeasurement.score(0, ImageMeasurement.TARGET_LUMINANCE, 0, 0) shouldBe 0
  }

  test("Perceptual hashes stay close after a shift and brightening and differ for another photo", Focused) {

    /**
     * Setup:
     *
     * `people/woman-in-park.jpg`; a copy shifted three pixels each way and brightened by 12 levels, as a burst's next frame would
     * differ; a half-size copy; and `people/smiling-man.jpg`.
     *
     * Assertions:
     *
     * The hash is deterministic. Both copies are within the default `sequence.max_hash_distance` of the original, the other photo
     * is farther, and the distance is symmetric.
     */
    val image = fixture("people/woman-in-park.jpg")
    val shifted = new Mat()
    val shift = Mat.eye(2, 3, CvType.CV_64F)
    shift.put(0, 2, 3.0)
    shift.put(1, 2, 3.0)
    Imgproc.warpAffine(image, shifted, shift, image.size(), Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
    Core.add(shifted, new Scalar(12, 12, 12), shifted)
    val half = new Mat()
    Imgproc.resize(image, half, new Size(), 0.5, 0.5, Imgproc.INTER_AREA)
    val other = fixture("people/smiling-man.jpg")

    val original = hash(image)
    hash(image) shouldBe original
    original.distance(hash(shifted)) should be <= NEAR
    original.distance(hash(half)) should be <= NEAR
    original.distance(hash(other)) should be > NEAR
    hash(other).distance(original) shouldBe original.distance(hash(other))
    List(image, shifted, shift, half, other).foreach(_.release())
  }

  test("Resized copies of a photo have comparable sharpness", Focused) {

    /**
     * Setup:
     *
     * `people/woman-in-park.jpg` (1400 x 932, already larger than the measurement box) and the same photo enlarged twice.
     *
     * Assertions:
     *
     * The two sharpness values are within a third of each other and the hashes within the burst distance, since both are measured
     * over the image fitted to the box.
     */
    val image = fixture("people/woman-in-park.jpg")
    val large = new Mat()
    Imgproc.resize(image, large, new Size(), 2.0, 2.0, Imgproc.INTER_CUBIC)

    val (fittedQuality, fittedHash) = measure(image)
    val (largeQuality, largeHash) = measure(large)
    largeQuality.sharpness shouldBe fittedQuality.sharpness +- fittedQuality.sharpness / 3
    fittedHash.distance(largeHash) should be <= NEAR
    image.release()
    large.release()
  }
}
