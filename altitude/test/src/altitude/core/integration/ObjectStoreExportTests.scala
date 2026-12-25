package altitude.core.integration

import altitude.test.Archives.unpacked
import altitude.test.InterceptedHttp
import altitude.test.LoggedLine
import ch.qos.logback.classic.Level
import java.io.ByteArrayOutputStream
import java.net.ConnectException
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*
import software.amazon.awssdk.http.HttpExecuteResponse
import software.amazon.awssdk.http.SdkHttpMethod
import software.amazon.awssdk.http.SdkHttpRequest

import altitude.core.Altitude
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.routes.ArchiveFormat
import altitude.core.routes.RangeStreaming
import altitude.core.service.ExportService.EditedFile
import altitude.core.service.filestore.OpenOriginal
import altitude.core.util.ExportNames.NOT_EXPORTED

/** Exports of a Library on an Object store */
@DoNotDiscover class ObjectStoreExportTests(override val testApp: Altitude) extends OnObjectStore with ExportedArchives {

  // Once an Object store is back, the app reads the originals that still need a face scan or a render. The assets below need
  // neither, as such a read could notice a test's next outage before the export does.

  private def added(name: String, original: Array[Byte]): Asset =
    val asset = testContext.insertAsset(testContext.makeAsset(filename = name).copy(isFaceScanned = Some(true)))
    testApp.service.fileStore.addAsset(AssetWithData(asset, testApp.service.staging.stage(original)))
    asset

  /** An imported photo with an Edit */
  private def edited(): Asset =
    val photo = testContext.persistAsset()
    edit(photo, brighter)
    testApp.service.editRender.render(photo.persistedId)
    photo

  private def readsOriginalOf(asset: Asset)(request: SdkHttpRequest): Boolean =
    request.method == SdkHttpMethod.GET && request.encodedPath.endsWith(testContext.storedName("files", asset.persistedId))

  test(
    "Archives and single downloads contain the original bytes, and each original is read with one request when its turn comes") {

    /**
     * Setup:
     *
     * Two assets, one of them with an original of 3 MB, an asset with an empty original and an edited photo.
     *
     * Assertions:
     *
     * A zip and a tar have each original byte for byte, and the edited photo as edited, with nothing noted. A download of the
     * large original alone has its bytes too.
     *
     * Each original is asked for once with its size and once with its bytes, and is closed before the next is opened.
     */
    val (large, small) = (content(3_000_000), content(1000))
    val video = added("1.mp4", large)
    val photo = edited()
    val EditedFile.Rendered(rendered, _, _) = testApp.service.exports.editedFile(photo.persistedId): @unchecked
    val contents = contentsOf(video, added("2.jpg", small), added("3.jpg", Array.empty), photo)

    for (format <- ArchiveFormat.values) withClue(s"$format: ") {
      val exporting: Export = new Export(contents, format):
        override def open(assetId: String, original: OpenOriginal): OpenOriginal =
          originals.count(_.isOpen) shouldBe 0
          original
      val before = fileStores.requests.size
      val files = unpacked(format, exporting.written)
      files.map(_._1) shouldBe List("root/1.mp4", "root/2.jpg", "root/3.jpg", s"root/${photo.fileName}")
      files.map(_._2).zip(List(large, small, Array.empty[Byte], rendered)).foreach {
        (exported, expected) => exported == expected.toSeq shouldBe true
      }
      exporting.originals.count(_.isOpen) shouldBe 0
      // Of the empty one there is nothing to read
      fileStores.requests.drop(before).groupBy(_.method).view.mapValues(_.size).toMap shouldBe
        Map(SdkHttpMethod.HEAD -> 4, SdkHttpMethod.GET -> 3)
    }

    val download = ByteArrayOutputStream()
    val original = testApp.service.asset.requireOriginal(video)
    RangeStreaming.respond(original, video.assetType.mime, "1.mp4", rangeHeader = None, asAttachment = true).data.write(download)
    download.toByteArray.sameElements(large) shouldBe true
  }

  test("An outage in the middle of an archive ends it and closes the connection, so the archive never looks complete") {

    /**
     * Setup:
     *
     * An archive of two assets and an edited photo. The Object store goes out as one of the originals is read: the second, the
     * one of the edited photo, which is the last, or the first in the middle of it.
     *
     * Assertions:
     *
     * The client's connection is closed once, the archive lacks its format's end and has no list, and no original stays open. No
     * original is asked for after the Library was found Unreachable. One line, a WARN, tells of it, and none names a file.
     *
     * Edge cases:
     *
     * The original that breaks off in the middle says nothing of the Object store yet, so it has the two lines of an incomplete
     * file, and the next original ends the archive.
     */
    val first = added("1.mp4", content(200_000))
    val second = added("2.jpg", content(1000))
    val photo = edited()
    val contents = contentsOf(first, second, photo)

    def cutOff(): Nothing = throw new ConnectException("Cut off by the test")
    val cases = List[(String, Asset, () => HttpExecuteResponse, Int)](
      ("the second", second, () => cutOff(), 1),
      ("the edited one", photo, () => cutOff(), 1),
      // Near its end, as the zeros that a tar has for the rest could pass for the end of the archive
      ("in the middle", first, () => InterceptedHttp.breakingOff(content(199_500), 200_000), 3)
    )
    for {
      format <- ArchiveFormat.values
      (name, failing, answer, lineCount) <- cases
    } withClue(s"$format, $name: ") {
      val exporting = Export(contents, format)
      var isOut = false
      val (archive, lines) = fileStores.answering {
        request =>
          if (isOut) cutOff()
          Option.when(readsOriginalOf(failing)(request)) {
            isOut = true
            answer()
          }
      } {
        var written = Array.emptyByteArray
        val lines = LoggedLine.during { written = exporting.written }
        (written, lines)
      }

      exporting.disconnects shouldBe 1
      isWhole(format, archive) shouldBe false
      archive.containsSlice(NOT_EXPORTED.getBytes) shouldBe false
      exporting.originals.count(_.isOpen) shouldBe 0
      isUnreachable() shouldBe true
      val told = lines.filter(line => line.logger.contains("Export") && line.level.isGreaterOrEqual(Level.WARN))
      told.map(line => (line.level, line.cause)) shouldBe Seq.fill(lineCount)((Level.WARN, None))
      told.last.message should (include(testContext.repository.persistedId).and(not).include(failing.persistedId))
      fileStores.comeBack(testContext.repository)
    }
  }

  test("An original that a Reachable Library's Object store fails to send is listed in the archive, and the rest is exported") {

    /**
     * Setup:
     *
     * Five assets in a Library that stays Reachable. The Object store asks for fewer requests as the second original and that of
     * the edited third are read, and breaks off in the middle of the fourth.
     *
     * Assertions:
     *
     * The archive is whole and has the first and the last, and the fourth as far as it came. Its list names the second and the
     * edited one as not exported, and the fourth as incomplete. No photo is said to be exported without its Edit, and the
     * connection stays open.
     */
    val (first, last, breaking) = (content(1000), content(2000), content(200_000))
    val (refused, photo, broken) = (added("2.jpg", content(1000)), edited(), added("4.mp4", breaking))
    val contents = contentsOf(added("1.jpg", first), refused, photo, broken, added("5.jpg", last))
    val arriving = 100_000

    for (format <- ArchiveFormat.values) withClue(s"$format: ") {
      val exporting = Export(contents, format)
      val files = fileStores.answering {
        request =>
          if (List(refused, photo).exists(readsOriginalOf(_)(request))) Some(InterceptedHttp.refusal(503, "SlowDown"))
          else
            Option.when(readsOriginalOf(broken)(request))(InterceptedHttp.breakingOff(breaking.take(arriving), breaking.length))
      }(unpacked(format, exporting.written))

      files.map(_._1) shouldBe List("root/1.jpg", "root/4.mp4", "root/5.jpg", NOT_EXPORTED)
      files.head._2 == first.toSeq shouldBe true
      files(1)._2.startsWith(breaking.take(arriving / 2)) shouldBe true
      files(2)._2 == last.toSeq shouldBe true
      exporting.disconnects shouldBe 0
      exporting.originals.count(_.isOpen) shouldBe 0

      val list = noted(files)
      val (notExported, incomplete) = list.splitAt(list.indexOf("INCOMPLETE"))
      notExported should (include("2.jpg").and(include(photo.fileName)))
      incomplete should include("4.mp4")
      list shouldNot include("WITHOUT EDITS")
    }
    isUnreachable() shouldBe false
  }
}
