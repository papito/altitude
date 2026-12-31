package altitude.core.unit

import org.bytedeco.javacpp.Loader
import org.bytedeco.opencv.opencv_java
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Scalar
import org.opencv.imgcodecs.Imgcodecs
import org.scalatest.DoNotDiscover
import org.scalatest.OptionValues.*
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.integration.BurstFrames
import altitude.core.util.ImageUtil
import altitude.core.util.PixelComparison

@DoNotDiscover class PixelComparisonTests extends AnyFunSuite {

  Loader.load(classOf[opencv_java])

  private val LIMIT = 4.0

  test("Resized and recompressed copies of a picture score within the limit") {

    /**
     * Setup:
     *
     * A photo, and copies of it at other sizes and JPEG qualities.
     *
     * Assertions:
     *
     * Each copy scores above 0, since its pixels did change, and at most 4. The order of the two does not matter for that.
     */
    val original = BurstFrames.frame(0)
    val copies = List((1.0, 50), (0.75, 70), (0.5, 80), (0.37, 95))
    copies.foreach {
      (scale, quality) =>
        val copy = BurstFrames.frame(0, scale, quality)
        withClue(s"scale $scale, quality $quality") {
          List(scoreOf(original, copy), scoreOf(copy, original)).foreach {
            score =>
              score.value should be > 0.0
              score.value should be <= LIMIT
          }
        }
    }
  }

  test("A small local change scores above the limit") {

    /**
     * Setup:
     *
     * A photo, and copies of it with one small square a little brighter: one at full size, one smaller and recompressed.
     *
     * Assertions:
     *
     * Both score above 4, although nearly all of the picture is the same: the score is that of the most different block.
     */
    val original = BurstFrames.frame(0)
    List(BurstFrames.frame(0, retouched = true), BurstFrames.frame(0, scale = 0.5, quality = 80, retouched = true)).foreach {
      retouched => scoreOf(original, retouched).value should be > LIMIT
    }
  }

  test("A grey picture matches its copy, whether the copy is stored in one channel or three") {

    /**
     * Setup:
     *
     * A photo turned grey and saved as a JPEG of one channel, and as one of three.
     *
     * Assertions:
     *
     * The two decode to different numbers of channels, and score at most 4 in either order. So does the first with itself.
     */
    val oneChannel = greyJpeg(Imgcodecs.IMREAD_GRAYSCALE)
    val threeChannels = greyJpeg(Imgcodecs.IMREAD_COLOR)
    List(oneChannel, threeChannels).map(bytes => withMat(ImageUtil.matFromBytes(bytes))(_.channels())) shouldBe List(1, 3)

    List((oneChannel, threeChannels), (threeChannels, oneChannel), (oneChannel, oneChannel)).foreach {
      (picture, copy) => scoreOf(picture, copy).value should be <= LIMIT
    }
  }

  test("A picture with no whole block has no score") {

    /**
     * Setup:
     *
     * Plain pictures, each compared with itself.
     *
     * Assertions:
     *
     * A strip that shrinks to fewer than 16 pixels on its short side has no score. One that keeps 16 has.
     *
     * Edge cases:
     *
     * A side is rounded, not cut, so 15.6 pixels make a block. A tiny picture that is no strip is scaled up, so it has a score.
     * The thinnest strip would shrink to no pixels at all.
     */
    val cases = List(
      ("wide, 15.6 rows", 2560, 156, Some(0.0)),
      ("wide, 15 rows", 2560, 150, None),
      ("tall, 15 columns", 150, 2560, None),
      ("thinnest", 2560, 1, None),
      ("tiny", 8, 8, Some(0.0))
    )
    cases.foreach {
      (name, width, height, expected) =>
        withClue(name) {
          withMat(new Mat(height, width, CvType.CV_8UC3, new Scalar(90, 120, 150))) {
            plain => PixelComparison.score(plain, plain) shouldBe expected
          }
        }
    }
  }

  private def scoreOf(picture: Array[Byte], other: Array[Byte]): Option[Double] =
    withMat(ImageUtil.matFromBytes(picture)) {
      first => withMat(ImageUtil.matFromBytes(other))(second => PixelComparison.score(first, second))
    }

  /** The photo in grey, as a JPEG with the channels that `flags` decode a grey JPEG to */
  private def greyJpeg(flags: Int): Array[Byte] = {
    val grey = withMat(decoded(BurstFrames.frame(0), Imgcodecs.IMREAD_GRAYSCALE))(ImageUtil.encodeJpeg(_, quality = 95))
    withMat(decoded(grey, flags))(ImageUtil.encodeJpeg(_, quality = 90))
  }

  private def decoded(bytes: Array[Byte], flags: Int): Mat =
    withMat(new MatOfByte(bytes*))(Imgcodecs.imdecode(_, flags))

  private def withMat[M <: Mat, A](mat: M)(f: M => A): A =
    try f(mat)
    finally mat.release()
}
