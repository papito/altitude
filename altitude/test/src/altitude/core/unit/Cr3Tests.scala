package altitude.core.unit

import altitude.test.TestFocus
import altitude.test.TestRawFiles
import altitude.test.TestRawFiles.canonBoxes
import altitude.test.TestRawFiles.fromFile
import java.nio.ByteBuffer
import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt

import altitude.core.models.ExtractedMetadata
import altitude.core.models.GeoPoint
import altitude.core.service.MetadataExtractionService
import altitude.core.util.CaptureDateInputs
import altitude.core.util.CaptureDateResolver
import altitude.core.util.GeoLocationResolver
import altitude.core.util.ImageUtil
import altitude.core.util.RawFile

@DoNotDiscover class Cr3Tests extends AnyFunSuite with TestFocus {

  private def metadataOf(content: Array[Byte]): ExtractedMetadata = fromFile(content)(new MetadataExtractionService().extract(_))

  private def captureDateOf(metadata: ExtractedMetadata): Option[LocalDateTime] =
    CaptureDateResolver.resolve(CaptureDateInputs(metadata, "a.cr3"), LocalDateTime.now).map(_.at)

  test("A CR3's capture date, camera, coordinates and orientation are read") {

    /**
     * Setup:
     *
     * A CR3 whose metadata has a quarter turn, a capture date, a camera and a place in the south-west, with a JPEG inside that
     * has no metadata of its own.
     *
     * Assertions:
     *
     * An import reads the date, the camera, the place and the orientation, and the Camera picture carries the same values.
     */
    val content = TestRawFiles.cr3(canonBoxes(TestRawFiles.DETAILS), TestRawFiles.jpeg(1600, 1200))
    val picture = RawFile.cameraPicture(content)

    for ((name, metadata) <- List("CR3" -> metadataOf(content), "Camera picture" -> metadataOf(picture)))
      withClue(s"$name: ") {
        metadata.getFieldValues("Exif IFD0") should contain.allOf(
          "Make" -> "NIKON CORPORATION",
          "Model" -> "NIKON Df",
          "Orientation" -> "Right side, top (Rotate 90 CW)")
        captureDateOf(metadata) shouldBe Some(LocalDateTime.of(2017, 5, 7, 14, 31, 0, 500_000_000))
        GeoLocationResolver.resolve(metadata) shouldBe Some(GeoPoint(-34.5, -58.5))
      }
    ImageUtil.exifOrientation(picture) shouldBe 6
  }

  test("A damaged CR3 yields the metadata that can be read and does not hang") {

    /**
     * Setup:
     *
     * CR3 files that each have a box for the camera and a box for the capture date. Each file is damaged in one place: between
     * the two boxes, inside the camera's box, or inside the date's box, where the file is cut off.
     *
     * Assertions:
     *
     * Reading each file ends within seconds. Nothing is read after a box with an impossible size, but what came before it is
     * kept. A box whose content makes no sense is skipped.
     *
     * Edge cases:
     *
     * A hundred thousand empty boxes in a row are skipped.
     */
    def header(size: Int) = ByteBuffer.allocate(8).putInt(size).put("free".getBytes).array
    val Seq(camera, date, _) = canonBoxes(TestRawFiles.DETAILS): @unchecked

    for (
      (name, content, hasCamera, hasDate) <- List(
        ("size of 0", TestRawFiles.cr3(Seq(camera, header(0), date)), true, false),
        ("size past the end", TestRawFiles.cr3(Seq(camera, header(Int.MaxValue), date)), true, false),
        ("cut off", TestRawFiles.cr3(Seq(camera, date)).dropRight(date.length), true, false),
        ("nonsense", TestRawFiles.cr3(Seq(TestRawFiles.box("CMT1", Array.fill(500)(0x49)), date)), false, true),
        ("empty boxes", TestRawFiles.cr3(camera +: Seq.fill(100_000)(header(8)) :+ date), true, true)
      )
    )
      withClue(s"$name: ") {
        val metadata = Await.result(Future(metadataOf(content)), 10.seconds)
        metadata.getFieldValues("Exif IFD0").contains("Make") shouldBe hasCamera
        captureDateOf(metadata).isDefined shouldBe hasDate
      }
  }
}
