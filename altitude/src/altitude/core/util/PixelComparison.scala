package altitude.core.util

import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

object PixelComparison:

  private val LONGEST_SIDE: Int = 256
  private val BLOCK_SIDE: Int = 16

  def score(image: Mat, other: Mat): Option[Double] =
    val first = new Mat()
    val second = new Mat()
    val difference = new Mat()
    try
      shrink(image, first)
      shrink(other, second)
      if first.size() != second.size() then Imgproc.resize(second, second, first.size(), 0, 0, Imgproc.INTER_AREA)
      List(first, second).foreach(shrunk => Imgproc.GaussianBlur(shrunk, shrunk, new Size(3, 3), 0))
      Core.absdiff(first, second, difference)
      highestBlockMean(difference)
    finally List(first, second, difference).foreach(_.release())

  private def shrink(image: Mat, shrunk: Mat): Unit =
    val scale = LONGEST_SIDE.toDouble / Math.max(image.width(), image.height())
    def sideOf(pixels: Int) = Math.max(1.0, Math.rint(pixels * scale))
    val size = new Size(sideOf(image.width()), sideOf(image.height()))
    Imgproc.resize(image, shrunk, size, 0, 0, Imgproc.INTER_AREA)
    if shrunk.channels() == 1 then Imgproc.cvtColor(shrunk, shrunk, Imgproc.COLOR_GRAY2BGR)

  private def highestBlockMean(difference: Mat): Option[Double] =
    val blockMeans =
      for
        top <- 0 to difference.rows() - BLOCK_SIDE by BLOCK_SIDE
        left <- 0 to difference.cols() - BLOCK_SIDE by BLOCK_SIDE
      yield
        val block = difference.submat(new Rect(left, top, BLOCK_SIDE, BLOCK_SIDE))
        try Core.mean(block).`val`.sum / difference.channels()
        finally block.release()
    blockMeans.maxOption
