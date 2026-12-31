package altitude.core.integration

import altitude.test.IntegrationTestUtil
import java.nio.file.Files
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfInt
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc

import altitude.core.models.Asset
import altitude.core.models.ExtractedMetadata

/**
 * A burst synthesized at test time: `images/2.jpg` shifted a few pixels and brightened a little, so the checksums differ and the
 * hashes are near. The camera's model and clock are seeded as upstream metadata, which extraction keeps since the file has none.
 */
trait BurstFrames { self: IntegrationTestCore =>
  import BurstFrames.*

  /** A frame imported with its camera model and capture time seeded as upstream metadata, so no EXIF writer is needed */
  protected def importFrame(
      bytes: Array[Byte],
      taken: Option[String] = Some(TAKEN),
      subSecond: Option[String] = None,
      model: Option[String] = Some(MODEL),
      fileName: String = "burst.jpg"): Asset = {
    val staged = testApp.service.staging.stage(bytes)
    val dataAsset = testApp.service.intake.fileToAsset(fileName, staged)
    val metadata = ExtractedMetadata()
    model.foreach(metadata.addValue("Exif IFD0", "Model", _))
    taken.foreach(metadata.addValue("Exif SubIFD", "Date/Time Original", _))
    subSecond.foreach(metadata.addValue("Exif SubIFD", "Sub-Sec Time Original", _))
    testContext.addAsset(dataAsset.copy(asset = dataAsset.asset.copy(extractedMetadata = metadata)))
  }

  /** A frame imported with no metadata under `fileName`, so only its name dates it */
  protected def importNamed(bytes: Array[Byte], fileName: String): Asset =
    importFrame(bytes, taken = None, model = None, fileName = fileName)

  /** An undated frame, imported with no metadata under a name with no time (WhatsApp mobile's `IMG-20240601-WA000n.jpg`) */
  protected def importUndated(bytes: Array[Byte], n: Int): Asset =
    importNamed(bytes, f"IMG-20240601-WA$n%04d.jpg")
}

object BurstFrames {
  val MODEL = "Canon EOS R5"
  val TAKEN = "2024:06:01 12:00:00"

  /** The seeded capture time `seconds` after `TAKEN`, in EXIF's spelling; past a minute, the minutes are spelled too */
  def takenAt(seconds: Int): String = f"2024:06:01 12:${seconds / 60}%02d:${seconds % 60}%02d"

  private lazy val base: Array[Byte] = Files.readAllBytes(IntegrationTestUtil.getImportAsset("images/2.jpg").path)

  private val DEFAULT_QUALITY = 95

  /**
   * Frame `n`: the file itself for 0, else shifted `n` pixels each way and `6n` levels brighter; at `scale` of its size, saved at
   * the JPEG `quality`. `retouched` brightens one small square by 16 levels, which leaves the rest of the picture as it was.
   */
  def frame(n: Int, scale: Double = 1.0, quality: Int = DEFAULT_QUALITY, retouched: Boolean = false): Array[Byte] =
    if (n == 0 && scale == 1.0 && quality == DEFAULT_QUALITY && !retouched) base
    else
      withDecoded(base) {
        image =>
          val shifted = new Mat()
          val shift = Mat.eye(2, 3, CvType.CV_64F)
          shift.put(0, 2, n.toDouble)
          shift.put(1, 2, n.toDouble)
          try {
            Imgproc.warpAffine(image, shifted, shift, image.size(), Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
            Core.add(shifted, new Scalar(6.0 * n, 6.0 * n, 6.0 * n), shifted)
            if (retouched) retouch(shifted)
            if (scale != 1.0) Imgproc.resize(shifted, shifted, new Size(), scale, scale, Imgproc.INTER_AREA)
            encode(shifted, quality)
          } finally List(shifted, shift).foreach(_.release())
      }

  /** A different picture (`people/woman-at-desk.jpg`) at the frames' size, so only the hash tells it from a frame */
  lazy val otherPicture: Array[Byte] =
    withDecoded(base) {
      frameImage =>
        withDecoded(Files.readAllBytes(IntegrationTestUtil.getImportAsset("people/woman-at-desk.jpg").path)) {
          other =>
            val resized = new Mat()
            try {
              Imgproc.resize(other, resized, frameImage.size(), 0, 0, Imgproc.INTER_AREA)
              encode(resized)
            } finally resized.release()
        }
    }

  private def retouch(image: Mat): Unit = {
    val side = image.width() / 8
    val square = image.submat(new Rect(image.width() / 4, image.height() / 4, side, side))
    try Core.add(square, new Scalar(16, 16, 16), square)
    finally square.release()
  }

  private def withDecoded[A](bytes: Array[Byte])(f: Mat => A): A = {
    val image = Imgcodecs.imdecode(new MatOfByte(bytes*), Imgcodecs.IMREAD_COLOR)
    try f(image)
    finally image.release()
  }

  private def encode(image: Mat, quality: Int = DEFAULT_QUALITY): Array[Byte] = {
    val buffer = new MatOfByte()
    val params = new MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, quality)
    try {
      Imgcodecs.imencode(".jpg", image, buffer, params)
      buffer.toArray
    } finally List(buffer, params).foreach(_.release())
  }
}
