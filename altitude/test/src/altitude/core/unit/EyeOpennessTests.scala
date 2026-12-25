package altitude.core.unit

import altitude.test.TestFocus
import org.bytedeco.javacpp.Loader
import org.bytedeco.opencv.opencv_java
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.util.EyeOpenness

/** [[EyeOpenness]]'s reading of a face's landmarks, its regions and its crops, on hand-placed landmarks: no mesh runs here */
@DoNotDiscover class EyeOpennessTests extends AnyFunSuite with TestFocus {

  Loader.load(classOf[opencv_java])

  /**
   * The mesh's landmarks with every point at the origin except those of the two eyes: each eye `width` wide from its outer
   * corner, its lids `gap` apart
   */
  private def landmarks(leftWidth: Double, leftGap: Double, rightWidth: Double, rightGap: Double): IndexedSeq[Point] =
    val points = Array.fill(EyeOpenness.LANDMARKS)(new Point(0, 0))
    def eye(outer: Int, inner: Int, upper: List[Int], lower: List[Int], x: Double, width: Double, gap: Double): Unit =
      points(outer) = new Point(x, 100)
      points(inner) = new Point(x + width, 100)
      upper.foreach(points(_) = new Point(x + width / 2, 100 - gap / 2))
      lower.foreach(points(_) = new Point(x + width / 2, 100 + gap / 2))
    eye(33, 133, List(160, 158), List(144, 153), x = 100, leftWidth, leftGap)
    eye(263, 362, List(387, 385), List(373, 380), x = 300, rightWidth, rightGap)
    points.toIndexedSeq

  test("Eye openness grows as the eyelids part and averages the two eyes") {

    /**
     * Setup:
     *
     * Landmarks of two eyes 40 px wide: both shut, both half open, both wide open, and one wide open beside one shut.
     *
     * Assertions:
     *
     * The openness rises from shut to half open to wide open, and the face with one eye open lies between shut and wide open.
     *
     * Edge cases:
     *
     * Eyes twice as wide with lids twice as far apart have the same openness, so it does not depend on the size of the face.
     */
    val shut = EyeOpenness.of(landmarks(40, 1, 40, 1)).get
    val half = EyeOpenness.of(landmarks(40, 6, 40, 6)).get
    val wide = EyeOpenness.of(landmarks(40, 14, 40, 14)).get
    val wink = EyeOpenness.of(landmarks(40, 14, 40, 1)).get

    shut should be < half
    half should be < wide
    wink should ((be > shut).and(be < wide))
    EyeOpenness.of(landmarks(80, 28, 80, 28)).get shouldBe wide +- 1e-9
  }

  test("Eye openness is not read from eyes that are too small or from a face turned away") {

    /**
     * Setup:
     *
     * Landmarks of two open eyes 40 px wide; of two eyes 6 px wide; and of one eye 40 px wide beside one 12 px wide, as a face
     * turned far to the side shows them.
     *
     * Assertions:
     *
     * Only the first has an eye openness.
     *
     * Edge cases:
     *
     * An eye a little narrower than the other, as a slightly turned face shows it, is still read.
     */
    EyeOpenness.of(landmarks(40, 12, 40, 12)) shouldBe defined
    EyeOpenness.of(landmarks(6, 2, 6, 2)) shouldBe empty
    EyeOpenness.of(landmarks(40, 12, 12, 4)) shouldBe empty
    EyeOpenness.of(landmarks(40, 12, 30, 9)) shouldBe defined
  }

  test("A face's regions are squares around it, rotated with its eye line") {

    /**
     * Setup:
     *
     * A detector's box 100 x 200 with level eye points, and the same box with the right eye lower than the left. Landmarks that
     * span 80 x 60 with level eyes.
     *
     * Assertions:
     *
     * The box's region is centered on it and 1.5 times its long side. It is upright for level eyes and rotated clockwise where
     * the right eye is lower. The landmarks' region is centered on their span, 1.5 times its long side, and upright.
     */
    val box = new Rect(50, 100, 100, 200)
    val level = EyeOpenness.regionOf(box, new Point(80, 150), new Point(120, 150))
    (level.centerX, level.centerY, level.size, level.angle) shouldBe (100.0, 200.0, 300.0, 0.0)
    EyeOpenness.regionOf(box, new Point(80, 150), new Point(120, 170)).angle should be > 0.0

    val points = Array.fill(EyeOpenness.LANDMARKS)(new Point(200, 130))
    points(33) = new Point(160, 100)
    points(263) = new Point(240, 100)
    points(152) = new Point(200, 160)
    val around = EyeOpenness.regionOf(points.toIndexedSeq)
    (around.centerX, around.centerY, around.size, around.angle) shouldBe (200.0, 130.0, 120.0, 0.0)
  }

  test("A crop shows its region, and a landmark in it comes back as a point of the image") {

    /**
     * Setup:
     *
     * A black image 3000 x 2000 with one white dot of 12 px radius, and two regions rotated by 30 degrees that hold the dot off
     * their centers: one of 400 px, and one of 1,600 px.
     *
     * Assertions:
     *
     * Each crop has the mesh's input size and shows the dot. The crop's brightest pixel, taken as a landmark, comes back within
     * the dot's radius and two crop pixels of the dot in the image.
     *
     * Edge cases:
     *
     * The larger region is past twice the input size, so it is shrunk before it is rotated.
     */
    val image = Mat.zeros(2000, 3000, CvType.CV_8UC3)
    val dot = new Point(1300, 900)
    val radius = 12
    Imgproc.circle(image, dot, radius, new Scalar(255, 255, 255), Imgproc.FILLED)
    try
      for (size <- List(400.0, 1600.0)) withClue(s"[region of $size px] ") {
        val crop = EyeOpenness.crop(image, EyeOpenness.Region(1200, 1000, size, Math.toRadians(30)))
        val gray = new Mat()
        try
          (crop.image.cols(), crop.image.rows()) shouldBe (EyeOpenness.INPUT_SIZE, EyeOpenness.INPUT_SIZE)
          Imgproc.cvtColor(crop.image, gray, Imgproc.COLOR_BGR2GRAY)
          val brightest = Core.minMaxLoc(gray)
          brightest.maxVal should be > 100.0

          val landmarks = new Array[Float](3 * EyeOpenness.LANDMARKS)
          landmarks(0) = brightest.maxLoc.x.toFloat
          landmarks(1) = brightest.maxLoc.y.toFloat
          val back = EyeOpenness.toImage(crop, landmarks).head
          Math.hypot(back.x - dot.x, back.y - dot.y) should be < radius + 2 * size / EyeOpenness.INPUT_SIZE
        finally
          gray.release()
          crop.release()
      }
    finally image.release()
  }
}
