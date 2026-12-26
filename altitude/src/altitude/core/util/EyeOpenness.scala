package altitude.core.util

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

object EyeOpenness:

  val INPUT_SIZE = 256

  val LANDMARKS = 478

  private val REGION_SCALE = 1.5

  val MIN_PRESENCE = 0.5

  private val MIN_EYE_WIDTH_PX = 8.0

  private val MAX_EYE_WIDTH_RATIO = 2.0

  private val SHRINK_FIRST_RATIO = 2.0

  private case class Eye(outer: Int, inner: Int, lids: List[(Int, Int)])
  private val EYES = List(Eye(33, 133, List(160 -> 144, 158 -> 153)), Eye(263, 362, List(387 -> 373, 385 -> 380)))

  private val TURN = (33, 263)

  case class Region(centerX: Double, centerY: Double, size: Double, angle: Double)

  case class Crop(image: Mat, fromImage: Mat):
    def release(): Unit =
      image.release()
      fromImage.release()

  def regionOf(box: Rect, leftEye: Point, rightEye: Point): Region =
    Region(
      box.x + box.width / 2.0,
      box.y + box.height / 2.0,
      REGION_SCALE * Math.max(box.width, box.height),
      Math.atan2(rightEye.y - leftEye.y, rightEye.x - leftEye.x))

  def regionOf(landmarks: IndexedSeq[Point]): Region =
    val (xs, ys) = (landmarks.map(_.x), landmarks.map(_.y))
    val (from, to) = (landmarks(TURN._1), landmarks(TURN._2))
    Region(
      (xs.min + xs.max) / 2,
      (ys.min + ys.max) / 2,
      REGION_SCALE * Math.max(xs.max - xs.min, ys.max - ys.min),
      Math.atan2(to.y - from.y, to.x - from.x))

  def crop(image: Mat, region: Region): Crop =
    val scale = INPUT_SIZE / region.size
    val (cos, sin) = (Math.cos(-region.angle), Math.sin(-region.angle))
    val half = INPUT_SIZE / 2.0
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
      // `warpAffine` samples only four source pixels for each output pixel, so it aliases a much larger face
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

  private def warpShrunk(image: Mat, region: Region, fromImage: Mat, out: Mat): Unit =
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

  def of(landmarks: IndexedSeq[Point]): Option[Double] =
    def distance(a: Int, b: Int): Double =
      Math.hypot(landmarks(a).x - landmarks(b).x, landmarks(a).y - landmarks(b).y)

    val widths = EYES.map(eye => distance(eye.outer, eye.inner))
    Option.when(widths.min >= MIN_EYE_WIDTH_PX && widths.max <= MAX_EYE_WIDTH_RATIO * widths.min) {
      val gaps = EYES.zip(widths).map((eye, width) => eye.lids.map(distance(_, _)).sum / (eye.lids.size * width))
      gaps.sum / gaps.size
    }
