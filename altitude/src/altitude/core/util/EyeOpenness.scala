package altitude.core.util

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * A Face's eye openness, from the landmarks of MediaPipe's Face Mesh V2: the gap between the eyelids over the eye's width, the
 * mean of both eyes. It tells an open eye from one whose iris the camera cannot see, shut or lowered alike; a laughing squint
 * lies between. Eyes differ by person, so it compares only between Faces of one Person.
 *
 * Everything here is pure. `FaceDetectionService` runs the mesh, twice: on a region around the detector's box, then on the region
 * of the landmarks the first pass gave, the way MediaPipe tracks a face. The lids are steady only on the second pass.
 *
 * `curation.eyes_closed_limit` is calibrated to these constants and to the crop: a change here means calibrating it again.
 */
object EyeOpenness:

  /** The side of the mesh's square input */
  val INPUT_SIZE = 256

  val LANDMARKS = 478

  /** A region's side is the face's long side times this, as in MediaPipe */
  private val REGION_SCALE = 1.5

  /** Under this the mesh sees no face in the region, and its landmarks mean nothing */
  val MIN_PRESENCE = 0.5

  /** In the image's own pixels: a narrower eye has too few for its lids to be told apart */
  private val MIN_EYE_WIDTH_PX = 8.0

  /** The wider eye's width over the narrower's: a face turned far enough hides an eye, whose lids the mesh then guesses */
  private val MAX_EYE_WIDTH_RATIO = 2.0

  /** A region wider than this many crop sides is shrunk before it is rotated, so that its pixels are averaged, not skipped */
  private val SHRINK_FIRST_RATIO = 2.0

  /** An eye's landmarks: its two corners, and two pairs of points facing each other on the upper and the lower lid */
  private case class Eye(outer: Int, inner: Int, lids: List[(Int, Int)])
  private val EYES = List(Eye(33, 133, List(160 -> 144, 158 -> 153)), Eye(263, 362, List(387 -> 373, 385 -> 380)))

  /** The outer corners of the two eyes, by which a face's rotation in the image plane is read */
  private val TURN = (33, 263)

  /** A square of the image, `size` a side, rotated by `angle` radians about its center */
  case class Region(centerX: Double, centerY: Double, size: Double, angle: Double)

  /** A region's pixels as the mesh's input, with the 2 x 3 transform from the image to it. The caller releases both. */
  case class Crop(image: Mat, fromImage: Mat):
    def release(): Unit =
      image.release()
      fromImage.release()

  /** The first region: around the detector's box, rotated to level its two eye points, the one on the image's left first */
  def regionOf(box: Rect, leftEye: Point, rightEye: Point): Region =
    Region(
      box.x + box.width / 2.0,
      box.y + box.height / 2.0,
      REGION_SCALE * Math.max(box.width, box.height),
      Math.atan2(rightEye.y - leftEye.y, rightEye.x - leftEye.x))

  /** The second region: around the landmarks the first gave, in the image's pixels */
  def regionOf(landmarks: IndexedSeq[Point]): Region =
    val (xs, ys) = (landmarks.map(_.x), landmarks.map(_.y))
    val (from, to) = (landmarks(TURN._1), landmarks(TURN._2))
    Region(
      (xs.min + xs.max) / 2,
      (ys.min + ys.max) / 2,
      REGION_SCALE * Math.max(xs.max - xs.min, ys.max - ys.min),
      Math.atan2(to.y - from.y, to.x - from.x))

  /** What lies past the image's edge is black, as in MediaPipe */
  def crop(image: Mat, region: Region): Crop =
    val scale = INPUT_SIZE / region.size
    val (cos, sin) = (Math.cos(-region.angle), Math.sin(-region.angle))
    val half = INPUT_SIZE / 2.0
    // p' = scale * R(-angle) * (p - center) + half
    val fromImage = new Mat(2, 3, CvType.CV_64F)
    fromImage.put(
      0,
      0,
      scale * cos,
      -scale * sin,
      half - scale * (cos * region.centerX - sin * region.centerY),
      scale * sin,
      scale * cos,
      half - scale * (sin * region.centerX + cos * region.centerY)
    )
    val out = new Mat()
    try
      if region.size > SHRINK_FIRST_RATIO * INPUT_SIZE then warpShrunk(image, region, fromImage, out)
      else warp(image, fromImage, out)
      Crop(out, fromImage)
    catch
      case e: Throwable =>
        out.release()
        fromImage.release()
        throw e

  private def warp(source: Mat, transform: Mat, out: Mat): Unit =
    Imgproc.warpAffine(
      source,
      out,
      transform,
      new Size(INPUT_SIZE, INPUT_SIZE),
      Imgproc.INTER_LINEAR,
      Core.BORDER_CONSTANT,
      new Scalar(0, 0, 0))

  /** A warp alone samples four source pixels for each of the crop's, which aliases a face thousands of pixels wide */
  private def warpShrunk(image: Mat, region: Region, fromImage: Mat, out: Mat): Unit =
    // The rotated square lies within 0.71 of its side (its half-diagonal) of its center
    val reach = 0.75 * region.size
    val left = Math.max(0, Math.floor(region.centerX - reach).toInt)
    val top = Math.max(0, Math.floor(region.centerY - reach).toInt)
    val right = Math.min(image.cols(), Math.ceil(region.centerX + reach).toInt)
    val bottom = Math.min(image.rows(), Math.ceil(region.centerY + reach).toInt)
    if right <= left || bottom <= top then warp(image, fromImage, out)
    else
      val shrink = SHRINK_FIRST_RATIO * INPUT_SIZE / region.size
      val patch = image.submat(new Rect(left, top, right - left, bottom - top))
      val shrunk = new Mat()
      val fromShrunk = new Mat(2, 3, CvType.CV_64F)
      try
        Imgproc.resize(patch, shrunk, new Size(), shrink, shrink, Imgproc.INTER_AREA)
        // A pixel q of the shrunk patch is the image's q / shrink + (left, top)
        val m = new Array[Double](6)
        fromImage.get(0, 0, m)
        fromShrunk.put(
          0,
          0,
          m(0) / shrink,
          m(1) / shrink,
          m(2) + m(0) * left + m(1) * top,
          m(3) / shrink,
          m(4) / shrink,
          m(5) + m(3) * left + m(4) * top)
        warp(shrunk, fromShrunk, out)
      finally
        patch.release()
        shrunk.release()
        fromShrunk.release()

  /** The mesh's landmarks, x, y and z for each in the crop's pixels, as points of the image */
  def toImage(crop: Crop, landmarks: Array[Float]): IndexedSeq[Point] =
    val inverse = new Mat()
    try
      Imgproc.invertAffineTransform(crop.fromImage, inverse)
      val m = new Array[Double](6)
      inverse.get(0, 0, m)
      (0 until LANDMARKS).map {
        i =>
          val (x, y) = (landmarks(3 * i).toDouble, landmarks(3 * i + 1).toDouble)
          new Point(m(0) * x + m(1) * y + m(2), m(3) * x + m(4) * y + m(5))
      }
    finally inverse.release()

  /** None where an eye is too narrow to say, or one is under half the other's width: a face turned away */
  def of(landmarks: IndexedSeq[Point]): Option[Double] =
    def distance(a: Int, b: Int): Double =
      Math.hypot(landmarks(a).x - landmarks(b).x, landmarks(a).y - landmarks(b).y)

    val widths = EYES.map(eye => distance(eye.outer, eye.inner))
    Option.when(widths.min >= MIN_EYE_WIDTH_PX && widths.max <= MAX_EYE_WIDTH_RATIO * widths.min) {
      val gaps = EYES.zip(widths).map((eye, width) => eye.lids.map(distance(_, _)).sum / (eye.lids.size * width))
      gaps.sum / gaps.size
    }
