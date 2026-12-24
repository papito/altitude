package altitude.core.integration

import altitude.test.Archives.unpacked
import altitude.test.LoggedLine
import ch.qos.logback.classic.Level
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.sql.SQLException
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.collection.mutable
import scala.util.Random
import scala.util.Using

import altitude.core.Altitude
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.ExportedAsset
import altitude.core.models.Folder
import altitude.core.routes.ArchiveFormat
import altitude.core.routes.ExportStreaming
import altitude.core.service.ExportService.EditedFile
import altitude.core.util.ExportLayout
import altitude.core.util.ExportNames.NOT_EXPORTED

@DoNotDiscover class ExportStreamingTests(override val testApp: Altitude) extends IntegrationTestCore with EditedAssets {

  /** Bytes with no run of zeros, which could pass for the end of a tar */
  private def content(size: Int): Array[Byte] = Array.fill(size)((1 + Random.nextInt(255)).toByte)

  private def fileOf(asset: Asset): Path = testApp.service.fileStore.assetFile(asset.persistedId)

  private def added(name: String, original: Array[Byte], in: Option[Folder] = None): Asset =
    val asset = testContext.insertAsset(testContext.makeAsset(filename = name, folder = in))
    Files.createDirectories(fileOf(asset).getParent)
    Files.write(fileOf(asset), original)
    asset

  private def contentsOf(assets: Asset*): List[ExportedAsset] =
    val contents = testApp.service.exports.contents(assets.map(_.persistedId).toSet)
    assets.toList.map(asset => contents.find(_.assetId == asset.persistedId).value)

  /** An export as a tree. It keeps the originals that it opened and counts how often it closed the client's connection. */
  private class Export(contents: List[ExportedAsset], format: ArchiveFormat):
    val originals = mutable.ListBuffer.empty[FileChannel]
    var disconnects = 0

    def open(assetId: String, original: Option[FileChannel]): Option[FileChannel] = original

    private val streaming =
      new ExportStreaming(testApp, contents, ExportLayout.Tree, format, () => disconnects += 1):
        override protected def openOriginal(assetId: String): Option[FileChannel] =
          val original = open(assetId, super.openOriginal(assetId))
          originals ++= original
          original

    /** Writes the archive as a request does: once its context is cleared */
    def writeTo(out: OutputStream): Unit =
      RequestContext.repository.withValue(None)(RequestContext.account.withValue(None)(streaming.writeBytesTo(out)))

    def written: Array[Byte] =
      val out = ByteArrayOutputStream()
      writeTo(out)
      out.toByteArray

  /** A client that takes `accepted` bytes, and before each later write runs `onLater`, which may throw */
  private class Client(accepted: Int)(onLater: => Unit) extends OutputStream:
    val received = ByteArrayOutputStream()

    override def write(b: Int): Unit = write(Array(b.toByte), 0, 1)

    override def write(bytes: Array[Byte], offset: Int, length: Int): Unit =
      if received.size + length > accepted then onLater
      received.write(bytes, offset, length)

  /** Whether the archive has the end that its format puts after the last file */
  private def isWhole(format: ArchiveFormat, archive: Array[Byte]): Boolean = format match
    case ArchiveFormat.Zip => archive.containsSlice("PK\u0005\u0006".getBytes)
    case ArchiveFormat.Tar => archive.length >= 1024 && archive.takeRight(1024).forall(_ == 0)

  private def noted(files: List[(String, Seq[Byte])]): String = String(files.toMap.apply(NOT_EXPORTED).toArray, "UTF-8")

  test("An archive of a tree unpacks to the Library's folders, with the originals byte for byte and edited photos as edited") {

    /**
     * Setup:
     *
     * An asset of the root folder, one in a top-level folder and three in a folder below it: one with a name of more than 100
     * characters that are not ASCII, one with an empty original, and an edited photo.
     *
     * Assertions:
     *
     * A zip and a tar each hold every file at its path, in the order of the contents, and nothing else. The edited photo is its
     * rendered file and any other is its original. The archive has its format's end, every original is closed, and the client's
     * connection is left open.
     *
     * Edge cases:
     *
     * The archive is written after the request's context is cleared.
     */
    val travel = testApp.service.folder.add("Travel")
    val paris = testApp.service.folder.add("Été à Paris", parentId = travel.id)
    val longName = "é" * 120 + ".jpg"
    val (ofRoot, ofTravel, ofParis) = (content(1000), content(200_000), content(70_000))
    val edited = testContext.persistAsset(folder = Some(paris))
    edit(edited, brighter)
    val EditedFile.Rendered(rendered, _, _) = testApp.service.exports.editedFile(edited.persistedId): @unchecked
    val contents = contentsOf(
      added("top.jpg", ofRoot),
      added("map.mp4", ofTravel, in = Some(travel)),
      added(longName, ofParis, in = Some(paris)),
      added("empty.jpg", Array.empty, in = Some(paris)),
      edited
    )

    for (format <- ArchiveFormat.values) withClue(s"$format: ") {
      val exporting = Export(contents, format)
      val archive = exporting.written
      val files = unpacked(format, archive)
      files.map(_._1) shouldBe List(
        "root/top.jpg",
        "Travel/map.mp4",
        s"Travel/Été à Paris/$longName",
        "Travel/Été à Paris/empty.jpg",
        s"Travel/Été à Paris/${edited.fileName}")
      files.map(_._2).zip(List(ofRoot, ofTravel, ofParis, Array.empty[Byte], rendered)).foreach {
        (exported, expected) => exported == expected.toSeq shouldBe true
      }
      isWhole(format, archive) shouldBe true
      exporting.originals.map(_.isOpen).toList shouldBe List.fill(4)(false)
      exporting.disconnects shouldBe 0
    }
  }

  test("What cannot be exported is left out and named, as is a photo exported without its Edit") {

    /**
     * Setup:
     *
     * The contents of five assets, read before the originals of two are deleted, one of them edited and one with a line break in
     * its name, and before a third is purged. The fourth is an edited photo whose original no decoder reads any more. The last is
     * as it was.
     *
     * Assertions:
     *
     * The archive holds the last two, both as their originals, and then the list. That names the three that are missing under one
     * heading and the photo without its Edit under another. The good one is not named.
     *
     * Edge cases:
     *
     * The line break is escaped, so that it starts no line. A skipped asset leaves its name in the archive to the next asset of
     * that name. With nothing to say there is no list.
     */
    val folder = testApp.service.folder.add("Travel")
    val editedAndGone = testContext.persistAsset(folder = Some(folder))
    val corrupt = testContext.persistAsset(folder = Some(folder))
    List(editedAndGone, corrupt).foreach(edit(_, brighter))
    val gone = added("a\nb.jpg", content(10))
    val purged = added("same.jpg", content(10), in = Some(folder))
    val good = added("same.jpg", content(1000), in = Some(folder))
    val contents = contentsOf(editedAndGone, gone, purged, corrupt, good)

    List(editedAndGone, gone).foreach(asset => Files.delete(fileOf(asset)))
    Files.write(fileOf(corrupt), content(500))
    testApp.txManager.withTransaction(testApp.DAO.asset.deleteById(purged.persistedId))

    for (format <- ArchiveFormat.values) withClue(s"$format: ") {
      val files = unpacked(format, Export(contents, format).written)
      files.map(_._1) shouldBe List(s"Travel/${corrupt.fileName}", "Travel/same.jpg", NOT_EXPORTED)
      files.take(2).map(_._2) shouldBe List(corrupt, good).map(asset => Files.readAllBytes(fileOf(asset)).toSeq)

      val lines = noted(files).linesIterator.toList
      def lineOf(name: String): Int = lines.indexWhere(_.startsWith(name))
      val missing = List(s"Travel/${editedAndGone.fileName}", "a\\u000ab.jpg", "Travel/same.jpg").map(lineOf)
      missing shouldBe (missing.head until missing.head + 3).toList
      lineOf(s"Travel/${corrupt.fileName}") should be > missing.last + 1
      lines.count(_.contains("same.jpg")) shouldBe 1

      unpacked(format, Export(contentsOf(good), format).written).map(_._1) shouldBe List("Travel/same.jpg")
    }
  }

  test("A file that changes while it is copied does not end the export") {

    /**
     * Setup:
     *
     * Three assets. As the second is copied its original is cut to half its length, or grows.
     *
     * Assertions:
     *
     * The other files are whole. The one that was cut has what there was to read, followed in a tar by zeros up to the size
     * stated ahead of it, and is named in the list. The one that grew has the bytes it had when it was opened, and there is no
     * list.
     */
    // Large enough to change while most of it is still to be read, whatever the archive's writer holds back
    val (first, original, last) = (content(1000), content(1_000_000), content(1000))
    val changing = added("2.mp4", original)
    val contents = contentsOf(added("1.jpg", first), changing, added("3.jpg", last))
    val half = original.take(500_000)

    def cut(file: FileChannel): Unit = file.truncate(half.length): Unit
    def grow(file: FileChannel): Unit = file.write(ByteBuffer.wrap(content(5000)), original.length): Unit

    for {
      format <- ArchiveFormat.values
      (change, expected, isListed) <- List(
        (cut, if format == ArchiveFormat.Tar then half ++ Array.fill[Byte](500_000)(0) else half, true),
        (grow, original, false))
    } withClue(s"$format, listed $isListed: ") {
      Files.write(fileOf(changing), original)
      val client = Client(accepted = 5000) {
        Using.resource(FileChannel.open(fileOf(changing), StandardOpenOption.WRITE))(change)
      }
      Export(contents, format).writeTo(client)

      val files = unpacked(format, client.received.toByteArray)
      files.take(3).map(_._1) shouldBe List("root/1.jpg", "root/2.mp4", "root/3.jpg")
      files.take(3).map(_._2).zip(List(first, expected, last)).foreach((got, whole) => got == whole.toSeq shouldBe true)
      files.drop(3).map(_._1) shouldBe List(NOT_EXPORTED).filter(_ => isListed)
      if isListed then
        val list = noted(files)
        list should include("2.mp4")
        (list should not).include("1.jpg")
    }
  }

  test("A client that goes away ends the export quietly, and any other failure breaks the connection") {

    /**
     * Setup:
     *
     * An export of three assets whose client goes away at the first byte, or within the second file. In other exports the paths
     * of the files cannot be made, the database fails at the second asset, the thread is interrupted while the last file is
     * copied, or writing ends in a fatal error.
     *
     * Assertions:
     *
     * A client that is gone ends the export with no exception, with a DEBUG line, and before the last asset is opened. Every
     * other failure is thrown and logged at ERROR. Either way the connection is closed once, the archive lacks its format's end,
     * and no original stays open.
     */
    val contents = contentsOf(added("1.jpg", content(1000)), added("2.mp4", content(200_000)), added("3.jpg", content(1000)))
    val inLast = 202_000

    for (format <- ArchiveFormat.values) {
      def failing(exporting: Export, client: Client)(write: => Any): Seq[Level] =
        val lines = LoggedLine.during(write)
        exporting.disconnects shouldBe 1
        isWhole(format, client.received.toByteArray) shouldBe false
        exporting.originals.filter(_.isOpen) shouldBe empty
        lines.filter(_.logger.contains("ExportStreaming")).map(_.level)

      for (accepted <- List(0, 100_000)) withClue(s"$format, gone after $accepted bytes: ") {
        val exporting = Export(contents, format)
        val client = Client(accepted)(throw IOException("Broken pipe"))
        failing(exporting, client)(exporting.writeTo(client)) should (contain(Level.DEBUG).and(not) contain Level.ERROR)
        exporting.originals.size should (be > 0).and(be < 3)
      }

      val noDatabase = new Export(contents, format):
        override def open(assetId: String, original: Option[FileChannel]): Option[FileChannel] =
          if assetId == contents(1).assetId then
            original.foreach(_.close())
            throw SQLException("The connection is closed")
          else original
      val failures = List(
        (classOf[NullPointerException], Export(contents.map(_.copy(folderPath = null)), format), Client(Int.MaxValue)(())),
        (classOf[SQLException], noDatabase, Client(Int.MaxValue)(())),
        (classOf[InterruptedException], Export(contents, format), Client(inLast)(Thread.currentThread.interrupt())),
        (classOf[OutOfMemoryError], Export(contents, format), Client(100_000)(throw OutOfMemoryError("of the test")))
      )
      for ((expected, exporting, client) <- failures) withClue(s"$format, ${expected.getSimpleName}: ") {
        try
          failing(exporting, client)(intercept[Throwable](exporting.writeTo(client)).getClass shouldBe expected) should
            contain(Level.ERROR)
          exporting.originals.isEmpty shouldBe (expected == classOf[NullPointerException])
        finally Thread.interrupted(): Unit
      }
    }
  }
}
