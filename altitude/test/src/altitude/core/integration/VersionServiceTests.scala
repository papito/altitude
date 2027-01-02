package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.IntegrationTestUtil.pngWithTextChunk
import altitude.test.IntegrationTestUtil.webpWithExif
import altitude.test.TestContext
import altitude.test.TestRawFiles
import altitude.test.TestResources
import altitude.test.TestVideos
import com.drew.imaging.ImageMetadataReader
import com.drew.lang.GeoLocation
import com.drew.metadata.Directory
import com.drew.metadata.exif.ExifDirectoryBase
import com.drew.metadata.exif.ExifDirectoryBase.TAG_BITS_PER_SAMPLE
import com.drew.metadata.exif.ExifDirectoryBase.TAG_COMPRESSION
import com.drew.metadata.exif.ExifDirectoryBase.TAG_IMAGE_HEIGHT
import com.drew.metadata.exif.ExifDirectoryBase.TAG_IMAGE_WIDTH
import com.drew.metadata.exif.ExifDirectoryBase.TAG_PHOTOMETRIC_INTERPRETATION
import com.drew.metadata.exif.ExifDirectoryBase.TAG_ROWS_PER_STRIP
import com.drew.metadata.exif.ExifDirectoryBase.TAG_SAMPLES_PER_PIXEL
import com.drew.metadata.exif.ExifDirectoryBase.TAG_STRIP_BYTE_COUNTS
import com.drew.metadata.exif.ExifDirectoryBase.TAG_STRIP_OFFSETS
import com.drew.metadata.exif.ExifIFD0Directory
import com.drew.metadata.exif.ExifSubIFDDirectory
import com.drew.metadata.exif.GpsDirectory
import java.io.ByteArrayInputStream
import java.net.URLConnection
import java.nio.file.Files
import java.nio.file.Path
import java.sql.SQLException
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.imgcodecs.Imgcodecs
import org.scalatest.DoNotDiscover
import org.scalatest.LoneElement.convertToCollectionLoneElementWrapper
import org.scalatest.matchers.should.Matchers.*

import scala.jdk.CollectionConverters._
import scala.util.Try
import scala.util.Using

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.Const.Msg.Err
import altitude.core.ContentOfAnotherAssetException
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.VersionRefusedException
import altitude.core.VersionUnderWayException
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.CaptureDateSource
import altitude.core.models.EditCrop
import altitude.core.models.EditRecipe
import altitude.core.models.Face
import altitude.core.models.HistoryAction
import altitude.core.models.LibraryChange
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.NearDuplicateChoice
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Person
import altitude.core.models.PublicMetadata
import altitude.core.models.SeenVersion
import altitude.core.models.Stats
import altitude.core.models.Undone
import altitude.core.models.VersionSource
import altitude.core.service.PersonService.FaceTarget
import altitude.core.util.EditRenderer
import altitude.core.util.ImageUtil
import altitude.core.util.RawFile
import altitude.core.util.Sha256

/** How the latest version of an asset changes: by a new file on top, an older version made latest again, and a delete */
@DoNotDiscover class VersionServiceTests(override val testApp: Altitude) extends ExternalDirectories {

  private val brighter = EditRecipe.Identity.copy(exposure = 0.4)

  private def versions = testApp.service.version
  private def people = testApp.service.person
  private def library = testApp.service.library

  override def afterEach(): Unit = {
    versions.beforeCompletion = _ => ()
    super.afterEach()
  }

  private def png(size: Int): Array[Byte] = IntegrationTestUtil.generateRandomImagBytesBgr(size)
  private def portrait(name: String): Array[Byte] = Files.readAllBytes(TestVideos.still(name))
  private def sha256(content: Array[Byte]): String = Sha256.hex(ByteArrayInputStream(content))

  /** A raw file with a Date Taken and coordinates */
  private val rawWithDetails: Array[Byte] =
    TestRawFiles.tiff(TestRawFiles.DETAILS, List(TestRawFiles.jpeg(1400, 900)), TestRawFiles.RW2_HEADER)

  /** An upright, uncompressed TIFF with a Date Taken and coordinates */
  private def tiffWithDetails(width: Int, height: Int): Array[Byte] = {
    val pixels = Array.fill(width * height * 3)(120.toByte)
    def tiff(pixelsAt: Int) = {
      val image = Seq(
        TAG_IMAGE_WIDTH -> width,
        TAG_IMAGE_HEIGHT -> height,
        TAG_BITS_PER_SAMPLE -> 8,
        TAG_COMPRESSION -> 1,
        TAG_PHOTOMETRIC_INTERPRETATION -> 2,
        TAG_STRIP_OFFSETS -> pixelsAt,
        TAG_SAMPLES_PER_PIXEL -> 3,
        TAG_ROWS_PER_STRIP -> height,
        TAG_STRIP_BYTE_COUNTS -> pixels.length
      )
      val details = TestRawFiles.DETAILS.entries.filterNot(_._1 == ExifDirectoryBase.TAG_ORIENTATION)
      TestRawFiles.tiff(TestRawFiles.Directory((image ++ details).sortBy(_._1)*))
    }
    tiff(tiff(0).length) ++ pixels
  }

  private def now(asset: Asset): Asset = testContext.storedAsset(asset.persistedId).get
  private def makeLatest(asset: Asset, version: Int): Asset =
    versions.makeLatest(asset.persistedId, SeenVersion.of(now(asset)), version)
  private def deleteLatest(asset: Asset): Asset = versions.deleteLatest(asset.persistedId, SeenVersion.of(now(asset)))

  private def filesOf(asset: Asset): Set[String] = testContext.storedFiles(asset.persistedId)
  private def contentOf(asset: Asset): Array[Byte] = assets.readOriginal(now(asset))(_.readAllBytes())
  private def facesOf(asset: Asset): List[Face] = people.getAllAssetFaces(asset.persistedId)

  /** What `filesOf` has of a version with this content: its original, its Previews and, for a raw file, its Camera picture */
  private def filesOf(content: Array[Byte], extension: String): Set[String] = {
    val key = s"-c${Asset.fileKeyOf(sha256(content))}"
    TestContext.previewNames(key) + s"files$key.$extension" ++ Option.when(extension == "rw2")(s"camera$key.jpg")
  }

  private def directoryOf[D <: Directory](data: Array[Byte], kind: Class[D]): Option[D] =
    Option(ImageMetadataReader.readMetadata(new ByteArrayInputStream(data)).getFirstDirectoryOfType(kind))

  /** The camera, the date taken and the position in an image's EXIF */
  private def takenOf(data: Array[Byte]): (Option[String], Option[String], Option[GeoLocation]) = (
    directoryOf(data, classOf[ExifIFD0Directory]).flatMap(exif => Option(exif.getString(ExifDirectoryBase.TAG_MODEL))),
    directoryOf(data, classOf[ExifSubIFDDirectory]).flatMap(
      exif => Option(exif.getString(ExifDirectoryBase.TAG_DATETIME_ORIGINAL))),
    directoryOf(data, classOf[GpsDirectory]).flatMap(gps => Option(gps.getGeoLocation))
  )

  private def exifSizeOf(data: Array[Byte]): Option[(Int, Int)] =
    directoryOf(data, classOf[ExifSubIFDDirectory])
      .filter(_.containsTag(ExifDirectoryBase.TAG_EXIF_IMAGE_WIDTH))
      .map(exif => (exif.getInt(ExifDirectoryBase.TAG_EXIF_IMAGE_WIDTH), exif.getInt(ExifDirectoryBase.TAG_EXIF_IMAGE_HEIGHT)))

  /** The numbers of the asset's versions, each with how it was made and the version that it was restored from */
  private def historyOf(asset: Asset): List[(Int, VersionSource, Option[Int])] =
    testContext.storedVersions(asset.persistedId).map(one => (one.version, one.source, one.restoredFrom))

  /** What an asset's row holds of its latest file alone, as an import or a change of its version wrote it */
  private def ofFile(asset: Asset): Map[String, Any] = {
    val ofAsset = Set(
      "id",
      "repository_id",
      "folder_id",
      "version",
      "file_key",
      "stored_bytes",
      "original_created_at",
      "original_created_at_source",
      "latitude",
      "longitude",
      "created_at",
      "updated_at"
    )
    testApp.txManager
      .asReadOnly(query("SELECT * FROM asset WHERE id = ?", asset.persistedId))
      .head
      .filterNot((column, _) => ofAsset.contains(column))
      .map {
        case (column, bytes: Array[Byte]) => column -> bytes.toSeq
        // Without the name and the time of the file as it was read
        case ("extracted_metadata", value) =>
          "extracted_metadata" -> ujson.Obj.from(ujson.read(value.toString).obj.filterNot(_._1 == "File"))
        case (column, value) => column -> Option(value).map(_.toString)
      }
  }

  /** Every row of the Library, and every file with its content */
  private def stateOfLibrary: (Map[String, List[String]], Map[String, String]) = {
    val store = Path.of(testApp.dataPath, Const.DataStore.REPOSITORIES, testContext.repository.persistedId)
    val files = Using.resource(Files.walk(store)) {
      _.iterator.asScala.filter(Files.isRegularFile(_)).map(file => store.relativize(file).toString -> Sha256.hex(file)).toMap
    }
    (testContext.rowsOf(testContext.repository), files)
  }

  /** Runs `change`, which must be refused and leave every row and file of the Library as it was; what refused it */
  private def refused(change: => Any): VersionRefusedException = {
    val before = stateOfLibrary
    val refusal = intercept[VersionRefusedException](change)
    stateOfLibrary shouldBe before
    refusal
  }

  /** The asset that a refused change names as having the content already */
  private def holderIn(refusal: Throwable): String = refusal match {
    case taken: ContentOfAnotherAssetException => taken.assetId
    case other => fail(other)
  }

  /**
   * Runs `change` on a thread of its own until it is about to complete, with all its files stored. Then runs `first` in a
   * transaction of its own, which it holds open until the completion waits for it. What `change` came to.
   */
  private def completedAfter(first: => Unit)(change: => Asset): Try[Asset] = {
    val (isReady, goesOn) = (CountDownLatch(1), CountDownLatch(1))
    val ended = AtomicReference[Option[Try[Asset]]](None)
    versions.beforeCompletion = _ => {
      isReady.countDown()
      holdUntil(goesOn)
    }
    val (thread, _) = onAnotherThread(ended.set(Some(Try(change))))
    try {
      withClue(s"${ended.get}: ")(isReady.await(30, TimeUnit.SECONDS) shouldBe true)
      contendOutside(first) {
        goesOn.countDown()
        joined(thread)
      }
    } finally {
      goesOn.countDown()
      thread.join(THREAD_WAIT_SECONDS * 1000L)
    }
    ended.get.get
  }

  /** The camera details that [[mergedPhoto]] gets */
  private val mergedCamera = TestRawFiles.SHOWN_DETAILS.copy(dateTimeOriginal = None)

  /** An imported image with no camera details, kept over a near-duplicate of this size that has all five, and the accept */
  private def mergedPhoto(size: Int): (Asset, LibraryChange) = {
    val asset = testContext.addFile("photo.png", png(size))
    val copy = testContext.addFile("copy.tif", tiffWithDetails(size, size))
    testApp.txManager.withTransaction {
      List(asset, copy).foreach(one => testApp.DAO.nearDuplicate.clearWaiting(one.persistedId))
      testApp.DAO.nearDuplicate.replacePairs(asset.persistedId, Map(copy.persistedId -> 1.0))
    }
    val merge = testApp.service.nearDuplicate.accept(List(NearDuplicateChoice(asset.persistedId, Set(copy.persistedId))))
    now(asset).publicMetadata shouldBe mergedCamera
    (asset, merge.change)
  }

  /** An image whose EXIF names a camera and nothing else */
  private def imageOfOtherCamera: Array[Byte] = {
    val image = new Mat(80, 120, CvType.CV_8UC3, new Scalar(90, 120, 150))
    val exif = TestRawFiles.tiff(TestRawFiles.Directory(ExifDirectoryBase.TAG_MODEL -> "Other"))
    try webpWithExif(ImageUtil.encodeWebp(image, quality = 90), 120, 80, exif)
    finally image.release()
  }

  test("An edit becomes the latest version: the asset's facts, files, stats and history") {

    /**
     * Setup:
     *
     * An imported JPEG with a Date Taken, stored 640 × 724 and turned a quarter by its EXIF orientation. An Edit turns it by a
     * quarter more, keeps the left half and makes it brighter. A second Edit straightens the result and leaves its corners
     * uncovered.
     *
     * Assertions:
     *
     * Version 2 is a JPEG of the size of the crop that looks as the Edit does on the original, and is not turned again. The asset
     * keeps its name and its Date Taken. Version 3 starts from version 2 and is a PNG, as a JPEG can't hold the transparent
     * corners, and the name has its extension. All versions are listed with their files, and the stats count one asset with the
     * bytes of all three.
     */
    val content = Files.readAllBytes(TestResources.importFile("images/exif/orientation-6.jpg"))
    val asset = testContext.addFile("photo.jpg", content)
    val taken = LocalDateTime.of(2020, 1, 2, 3, 4, 5)
    testContext.setAssetDates(asset.persistedId, Some(taken), OffsetDateTime.now)
    asset.uprightSize shouldBe (724, 640)

    val halved = brighter.copy(rotate = 90, crop = Some(EditCrop(0, 0, 0.5, 1)))
    val second = testContext.addEdit(asset, halved)

    second shouldBe assets.getById(asset.persistedId)
    (second.version, second.fileName, second.assetType) shouldBe (2, "photo.jpg", asset.assetType)
    (second.width, second.height, second.uprightSize) shouldBe (320, 724, (320, 724))
    second.originalCreatedAt shouldBe Some(taken)
    val edited = contentOf(asset)
    val (expected, shown) = (EditRenderer.render(content, halved), ImageUtil.matFromBytes(edited))
    ImageUtil.dropOpaqueAlpha(expected)
    Core.norm(expected, shown, Core.NORM_L1) / (320 * 724 * 3) should be < 2.0
    List(expected, shown).foreach(_.release())

    val third = testContext.addEdit(asset, EditRecipe.Identity.copy(straighten = 10, keepInside = false))

    (third.version, third.fileName, third.width, third.height) shouldBe (3, "photo.png", 320, 724)
    val straightened = contentOf(asset)
    val corners = ImageUtil.decodeUnchanged(straightened)
    corners.get(0, 0)(3) shouldBe 0.0
    corners.release()

    historyOf(asset) shouldBe
      List((1, VersionSource.Import, None), (2, VersionSource.Edit, None), (3, VersionSource.Edit, None))
    testContext.storedVersions(asset.persistedId).last.createdByAccountId shouldBe RequestContext.getAccount.id
    filesOf(asset) shouldBe (TestContext.previewNames() + "files.jpg") ++ filesOf(edited, "jpg") ++ filesOf(straightened, "png")
    third.storedBytes shouldBe List(content, edited, straightened).map(_.length).sum
    (storedStats(Stats.TRIAGE_ASSETS), storedStats(Stats.TRIAGE_BYTES)) shouldBe (1L, third.storedBytes)
  }

  test("An Edit is stored at full size as a JPEG for an opaque JPEG and as a PNG otherwise, with the details of its original") {

    /**
     * Setup:
     *
     * Imported images, each saved with a higher Exposure: a wide JPEG, a JPEG that its EXIF orientation turns a quarter, the same
     * one also straightened, which leaves its corners transparent, a PNG and a GIF. A WebP and a TIFF have a camera with its
     * exposure, and the WebP is turned a quarter too. Two more JPEGs are cropped: one with a camera, a date taken and a GPS
     * position, and one with a thumbnail and a larger preview in its EXIF.
     *
     * Assertions:
     *
     * Each new version has the edited size, is brighter than its original, and has the type and the file name of its format. The
     * first two are JPEGs, already upright as stored. The others are PNGs, and only the one with transparent corners has an alpha
     * plane.
     *
     * Each has the camera, the date taken and the GPS position of its original, or none where that has none, and its asset shows
     * the same camera details as before. Its metadata says that it is upright and gives its own size.
     *
     * Edge cases:
     *
     * No JPEG has a smaller picture in it, which would show what was cropped out.
     */
    val cropped = brighter.copy(crop = Some(EditCrop(0, 0, 0.9, 0.9)))
    val straightened = brighter.copy(straighten = 10, keepInside = false)
    val wide = new Mat(300, 4000, CvType.CV_8UC3, new Scalar(90, 120, 150))
    val wideJpeg = ImageUtil.encodeJpeg(wide, quality = 95)
    wide.release()
    val small = new Mat(80, 120, CvType.CV_8UC3, new Scalar(90, 120, 150))
    val webp = webpWithExif(ImageUtil.encodeWebp(small, quality = 90), 120, 80, TestRawFiles.tiff(TestRawFiles.DETAILS))
    small.release()
    def fixture(relPath: String): Array[Byte] = Files.readAllBytes(TestResources.importFile(relPath))

    val rows = List(
      ("wide.jpg", wideJpeg, brighter, "wide.jpg", (4000, 300, 3)),
      ("turned.jpg", fixture("images/exif/orientation-6.jpg"), brighter, "turned.jpg", (724, 640, 3)),
      ("positioned.jpg", fixture("images/exif/gps-south-west.jpg"), cropped, "positioned.jpg", (9, 7, 3)),
      ("previews.jpg", fixture("images/cactus.jpg"), cropped, "previews.jpg", (43, 54, 3)),
      ("straightened.jpg", fixture("images/exif/orientation-6.jpg"), straightened, "straightened.png", (724, 640, 4)),
      ("a.png", fixture("images/3.png"), brighter, "a.png", (128, 128, 3)),
      ("a.gif", fixture("images/2.gif"), brighter, "a.png", (64, 64, 3)),
      ("a.webp", webp, brighter, "a.png", (80, 120, 3)),
      ("a.tif", tiffWithDetails(120, 80), brighter, "a.png", (120, 80, 3))
    )
    for ((fileName, original, recipe, expectedName, layout) <- rows) withClue(s"$fileName: ") {
      val imported = testContext.addFile(fileName, original)
      val latest = testContext.addEdit(imported, recipe)
      val data = contentOf(latest)
      val mimeType = if expectedName.endsWith("jpg") then "image/jpeg" else "image/png"
      (latest.version, latest.fileName, latest.assetType.mime) shouldBe (2, expectedName, mimeType)
      URLConnection.guessContentTypeFromStream(new ByteArrayInputStream(data)) shouldBe mimeType
      // Neither turns the image by its EXIF orientation
      val List(edited, before) = List(data, original).map(ImageUtil.decodeUnchanged)
      (edited.width, edited.height, edited.channels) shouldBe layout
      Core.mean(edited).`val`.take(3).sum should be > Core.mean(before).`val`.take(3).sum + 10
      if (layout._3 == 4) edited.get(0, 0)(3) shouldBe 0.0
      List(edited, before).foreach(_.release())

      takenOf(data) shouldBe takenOf(original)
      latest.publicMetadata shouldBe imported.publicMetadata
      ImageUtil.exifOrientation(data) shouldBe 1
      exifSizeOf(data) shouldBe exifSizeOf(original).map(_ => (layout._1, layout._2))
      if mimeType == "image/jpeg" then data.sliding(3).count(_.sameElements(data.take(3))) shouldBe 1
      library.recycleAssets(Set(latest.persistedId))
    }
  }

  test("An edit of a raw original starts from its Camera picture") {

    /**
     * Setup:
     *
     * A raw file with a camera and its exposure, whose Camera picture is stored 1400 × 900 and turned a quarter. An Edit keeps
     * the left half.
     *
     * Assertions:
     *
     * Version 2 is an upright JPEG of half the Camera picture, with the same camera details, and the name has its extension. The
     * files of the raw original stay.
     *
     * Edge cases:
     *
     * The stored Camera picture has nothing but the orientation in its EXIF.
     */
    val asset = testContext.addFile("photo.rw2", rawWithDetails)
    val withoutDetails = RawFile.cameraPicture(TestRawFiles.portrait(TestRawFiles.jpeg(1400, 900)))
    testApp.service.fileStore.addImage(asset.persistedId, AssetImage.Camera(""), withoutDetails)
    val before = filesOf(asset)

    val latest = testContext.addEdit(asset, EditRecipe.Identity.copy(crop = Some(EditCrop(0, 0, 0.5, 1))))

    (latest.version, latest.fileName, latest.isRaw) shouldBe (2, "photo.jpg", false)
    (latest.width, latest.height, latest.uprightSize) shouldBe (450, 1400, (450, 1400))
    latest.publicMetadata shouldBe TestRawFiles.SHOWN_DETAILS
    filesOf(asset) shouldBe before ++ filesOf(contentOf(asset), "jpg")
  }

  test("An upload becomes the latest version, and the asset keeps its Date Taken and coordinates") {

    /**
     * Setup:
     *
     * A photo with a Date Taken and coordinates, sorted into a folder and put into an album. A raw file with another date and
     * other coordinates is uploaded with a comment. The same raw file is imported into another Library.
     *
     * Assertions:
     *
     * The asset has everything of the raw file that an import reads, as the asset of the other Library has it, and its name with
     * the raw file's extension. It keeps its Date Taken, coordinates, folder and album. Both versions are listed, with the
     * comment, and all their files are there. The stats count one asset with the bytes of both files. What a search reads of its
     * name has the new extension.
     */
    val asset = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/exif/gps-north-east.jpg"))
    val taken = LocalDateTime.of(2020, 1, 2, 3, 4, 5)
    testContext.setAssetDates(asset.persistedId, Some(taken), OffsetDateTime.now)
    val folder = testApp.service.folder.add("Trips")
    sortIntoFolder(Set(asset.persistedId), folder.persistedId)
    val album = testApp.service.album.add("Best").persistedId
    testApp.service.album.addAssets(album, Set(asset.persistedId))
    val raw = rawWithDetails

    val latest = testContext.addVersion(asset, raw, comment = Some("Developed anew"))

    latest shouldBe assets.getById(asset.persistedId)
    (latest.version, latest.fileName, latest.isRaw) shouldBe (2, "gps-north-east.rw2", true)
    (latest.originalCreatedAt, latest.originalCreatedAtSource) shouldBe (Some(taken), Some(CaptureDateSource.ExifOriginal))
    (latest.latitude, latest.longitude) shouldBe (asset.latitude, asset.longitude)
    latest.latitude should not be empty
    (latest.folderId, latest.isTriaged) shouldBe (folder.persistedId, false)
    testApp.service.album.getMemberships(Set(asset.persistedId)).keySet shouldBe Set(album)

    historyOf(asset) shouldBe List((1, VersionSource.Import, None), (2, VersionSource.Upload, None))
    val version = testContext.storedVersions(asset.persistedId).last
    (version.comment, version.createdByAccountId) shouldBe (Some("Developed anew"), RequestContext.getAccount.id)
    (version.checksum, version.sizeBytes, version.width, version.height) shouldBe (sha256(raw), raw.length, 1400, 900)
    filesOf(asset) shouldBe (TestContext.previewNames() + "files.jpg") ++ filesOf(raw, "rw2")
    contentOf(asset) shouldBe raw
    latest.storedBytes shouldBe asset.sizeBytes + raw.length
    storedStats shouldBe Map(
      Stats.SORTED_ASSETS -> 1L,
      Stats.SORTED_BYTES -> latest.storedBytes,
      Stats.TRIAGE_ASSETS -> 0L,
      Stats.TRIAGE_BYTES -> 0L,
      Stats.RECYCLED_ASSETS -> 0L,
      Stats.RECYCLED_BYTES -> 0L
    )
    (searchWordsOf(asset.persistedId) should contain).allOf("rw", "2")

    val first = testContext.repository
    val other = testContext.persistRepository()
    switchContextRepo(other)
    val imported = testContext.addFile("gps-north-east.rw2", raw)
    testApp.service.triage.sortAssets(Set(imported.persistedId))
    val expected = ofFile(imported)
    switchContextRepo(first)
    ofFile(asset) shouldBe expected
  }

  test("An upload fills in a missing Date Taken and missing coordinates") {

    /**
     * Setup:
     *
     * An imported image with neither. A raw file that has both is uploaded, and that version is then deleted.
     *
     * Assertions:
     *
     * The asset has the date and the coordinates of the raw file, and keeps them after the delete, as its own.
     */
    val asset = testContext.addFile("photo.png", png(40))
    (asset.originalCreatedAt, asset.latitude) shouldBe (None, None)
    def dateAndPlace: (Option[LocalDateTime], Option[CaptureDateSource], Option[Double], Option[Double]) = {
      val current = now(asset)
      (current.originalCreatedAt.map(_.withNano(0)), current.originalCreatedAtSource, current.latitude, current.longitude)
    }
    val filledIn =
      (Some(LocalDateTime.of(2017, 5, 7, 14, 31)), Some(CaptureDateSource.ExifOriginal), Some(-34.5), Some(-58.5))

    testContext.addVersion(asset, rawWithDetails)
    dateAndPlace shouldBe filledIn

    deleteLatest(asset)
    dateAndPlace shouldBe filledIn
  }

  test("A version whose file names no camera detail keeps those of the asset, and any other has only its own") {

    /**
     * Setup:
     *
     * An image without camera details that got all five from a near-duplicate. It is edited, a file without details is uploaded,
     * version 1 is made latest again, and that version is deleted. Then a file that names only a camera is uploaded.
     *
     * Assertions:
     *
     * The five details stay until the last upload, which leaves the name of its camera alone.
     */
    val (asset, _) = mergedPhoto(40)
    val changes = List[(String, () => Asset)](
      "edit" -> (() => testContext.addEdit(asset, brighter)),
      "upload" -> (() => testContext.addVersion(asset, png(44))),
      "made latest" -> (() => makeLatest(asset, version = 1)),
      "delete" -> (() => deleteLatest(asset))
    )
    for ((what, change) <- changes) withClue(s"$what: ")(change().publicMetadata shouldBe mergedCamera)

    testContext.addVersion(asset, imageOfOtherCamera).publicMetadata shouldBe PublicMetadata(deviceModel = Some("Other"))
  }

  test("The Undo of an accept takes the merged camera details back after a version that kept them, and no others") {

    /**
     * Setup:
     *
     * Two images that got their camera details from a near-duplicate. The first then gets a version whose file has none, the
     * second one that names another camera. Each accept is undone.
     *
     * Assertions:
     *
     * The first has no camera details again, and counts as back with its near-duplicate. The second keeps the other camera alone,
     * and counts as left.
     */
    val cases = List(
      (40, png(44), PublicMetadata(), 0),
      (48, imageOfOtherCamera, PublicMetadata(deviceModel = Some("Other")), 1)
    )
    for ((size, content, expected, left) <- cases) withClue(s"$size: ") {
      val (asset, change) = mergedPhoto(size)
      testContext.addVersion(asset, content)
      val entry =
        testApp.txManager.withTransaction(testApp.DAO.libraryHistory.add(LibraryHistoryEntry(action = HistoryAction.AssetsMoved)))

      val undone = testApp.service.undo.undo(testApp.service.undo.remember(change, entry.id).get)

      undone shouldBe Undone("acceptDuplicates", isUndone = true, back = 2 - left, left = left)
      now(asset).publicMetadata shouldBe expected
    }
  }

  test("A version made latest again shares its file with the older one") {

    /**
     * Setup:
     *
     * A raw file with a finished JPEG on top. Version 1 is made latest again, and then version 2.
     *
     * Assertions:
     *
     * Each time the asset is as it was with that version, name included, and has one version more, which names the version that
     * it came from. No file is added, and the stored bytes stay.
     */
    val (raw, finished) = (TestRawFiles.nef(1400), TestRawFiles.jpeg(1300, 900))
    val imported = testContext.addFile("photo.nef", raw)
    val asImported = ofFile(imported)
    val second = testContext.addVersion(imported, finished)
    val asSecond = ofFile(imported)
    val files = filesOf(imported)

    val third = makeLatest(imported, version = 1)
    (third.version, third.fileKey, third.fileName) shouldBe (3, "", "photo.nef")
    (ofFile(imported), contentOf(imported).toSeq) shouldBe (asImported, raw.toSeq)

    val fourth = makeLatest(imported, version = 2)
    (fourth.version, fourth.fileKey, fourth.fileName) shouldBe (4, second.fileKey, "photo.jpg")
    (ofFile(imported), contentOf(imported).toSeq) shouldBe (asSecond, finished.toSeq)

    historyOf(imported).drop(2) shouldBe List((3, VersionSource.Restored, Some(1)), (4, VersionSource.Restored, Some(2)))
    filesOf(imported) shouldBe files
    fourth.storedBytes shouldBe raw.length + finished.length
    storedStats(Stats.TRIAGE_BYTES) shouldBe raw.length + finished.length
  }

  test("A finished JPEG on a raw original, then deleted: the Camera picture is shown again") {

    /**
     * Setup:
     *
     * An imported raw file, on which a finished JPEG is uploaded. That version is then deleted.
     *
     * Assertions:
     *
     * The JPEG is shown while it is there. After the delete the asset is as it was after its import, and shows the Camera
     * picture. The JPEG's files are gone, and those of the import are there.
     */
    val (raw, finished) = (TestRawFiles.nef(1400), TestRawFiles.jpeg(1300, 900))
    val asset = testContext.addFile("photo.nef", raw)
    val (before, files) = (ofFile(asset), filesOf(asset))
    testContext.addVersion(asset, finished)
    assets.readShown(now(asset))(_.readAllBytes()) shouldBe finished

    val shown = deleteLatest(asset)

    (shown.version, shown.fileName, shown.storedBytes) shouldBe (1, "photo.nef", raw.length)
    assets.readShown(shown)(_.readAllBytes()) shouldBe RawFile.cameraPicture(raw)
    ofFile(asset) shouldBe before
    filesOf(asset) shouldBe files
  }

  test("An upload on a Video") {

    /**
     * Setup:
     *
     * A Video of a person, on which a shorter black one is uploaded.
     *
     * Assertions:
     *
     * The asset has the length, the size and the Preview of the new file, and no Face. The files of both are there.
     */
    val video = Files.readAllBytes(TestVideos.dated)
    val asset = testContext.addFile("clip.mp4", Files.readAllBytes(TestVideos.oneFace))
    val preview = assets.getPreview(asset.persistedId).data
    facesOf(asset) should have size 1

    val latest = testContext.addVersion(asset, video)

    (latest.version, latest.fileName, latest.sizeBytes) shouldBe (2, "clip.mp4", video.length)
    latest.durationMs.get should be < asset.durationMs.get
    assets.getPreview(asset.persistedId).data should not be preview
    facesOf(asset) shouldBe empty
    filesOf(asset) shouldBe (TestContext.previewNames() + "files.mp4") ++ filesOf(video, "mp4")
  }

  test("A new file gives the file name its extension, and an older version brings its own name back") {

    /**
     * Setup:
     *
     * JPEGs of several names, each with a PNG uploaded on top. That is deleted and uploaded again, and then version 1 is made the
     * latest. Two more JPEGs are renamed, one before its PNG and one after it, and take the same steps.
     *
     * Assertions:
     *
     * With the PNG on top, an extension of the file before is replaced in its letter case. After the delete, and as the latest
     * again, version 1 has exactly the name that it was imported with, or was given before the PNG. A name given to the PNG
     * stays, with the extension of a JPEG.
     *
     * Edge cases:
     *
     * What follows the last dot stays where it is no extension of the file before, and the new extension comes after it. A name
     * that has an extension of the new file already stays as it is.
     */
    def named(imported: String, content: Array[Byte], first: Option[String] = None, second: Option[String] = None) = {
      val asset = testContext.addFile(imported, content)
      def withPng(size: Int) = {
        val added = testContext.addVersion(asset, png(size))
        second.fold(added)(assets.rename(asset.persistedId, _)).fileName
      }
      first.foreach(assets.rename(asset.persistedId, _))
      (withPng(40), deleteLatest(asset).fileName, withPng(44), makeLatest(asset, version = 1).fileName)
    }
    val names = List(
      (("IMG.JPG", None, None), "IMG.PNG", "IMG.JPG"),
      (("photo.jpeg", None, None), "photo.png", "photo.jpeg"),
      (("Trip 12.05", None, None), "Trip 12.05.png", "Trip 12.05"),
      (("scan.png", None, None), "scan.png", "scan.png"),
      (("untitled", None, None), "untitled.png", "untitled"),
      (("photo.jpeg", Some("beach.jpeg"), None), "beach.png", "beach.jpeg"),
      (("photo.jpeg", None, Some("dunes.png")), "dunes.png", "dunes.jpg")
    )
    for ((((imported, first, second), withPng, back), n) <- names.zipWithIndex) withClue(s"$imported, $first, $second: ") {
      named(imported, TestRawFiles.jpeg(100 + n, 90), first, second) shouldBe (withPng, back, withPng, back)
    }
  }

  test("Deletes lead back to version 1, and a shared file goes only with its last version") {

    /**
     * Setup:
     *
     * An image with two later versions, of which the first is made latest again as the fourth. Then the latest version is deleted
     * three times.
     *
     * Assertions:
     *
     * Each delete leads to the version before it. The file that the second and the fourth version share is still there after the
     * first delete, and gone after the last, which leaves the files of the import alone. The stats count what is left.
     */
    val List(first, second, third) = List(40, 44, 48).map(png(_)): @unchecked
    val asset = testContext.addFile("photo.png", first)
    val ofFirst = filesOf(asset)
    testContext.addVersion(asset, second)
    testContext.addVersion(asset, third)
    makeLatest(asset, version = 2)

    for (
      (content, files, bytes) <- List(
        (third, ofFirst ++ filesOf(second, "png") ++ filesOf(third, "png"), first.length + second.length + third.length),
        (second, ofFirst ++ filesOf(second, "png"), first.length + second.length),
        (first, ofFirst, first.length)
      )
    ) {
      val shown = deleteLatest(asset)
      contentOf(asset) shouldBe content
      filesOf(asset) shouldBe files
      (shown.storedBytes, storedStats(Stats.TRIAGE_BYTES)) shouldBe (bytes, bytes)
    }
    historyOf(asset) shouldBe List((1, VersionSource.Import, None))
  }

  test("Version 1 can't be deleted") {

    /**
     * Setup:
     *
     * An imported image with one version.
     *
     * Assertions:
     *
     * The delete is refused, and nothing changes.
     */
    val asset = testContext.addFile("photo.png", png(40))

    refused(deleteLatest(asset)).msg shouldBe Err.VERSION_ONE_STAYS
  }

  test("Refused: an External asset") {

    /**
     * Setup:
     *
     * An image in an External folder.
     *
     * Assertions:
     *
     * An upload is refused, and nothing changes, in the directory either.
     */
    val dir = directory()
    val asset = assetAt(withImages(dir, numbered(1 to 1)), "1.png")
    val onDisk = contentsOf(dir)

    refused(testContext.addVersion(asset, png(60))).msg shouldBe Err.VERSION_EXTERNAL
    contentsOf(dir) shouldBe onDisk
  }

  test("Refused: an asset in the Trash") {

    /**
     * Setup:
     *
     * An image with two versions, in the Trash.
     *
     * Assertions:
     *
     * An upload, a version made latest again and a delete are refused, and nothing changes.
     */
    val asset = testContext.addFile("photo.png", png(40))
    testContext.addVersion(asset, png(44))
    library.recycleAssets(Set(asset.persistedId))

    for (change <- List(() => testContext.addVersion(asset, png(48)), () => makeLatest(asset, 1), () => deleteLatest(asset)))
      refused(change()).msg shouldBe Err.VERSION_RECYCLED
  }

  test("Refused: a file of another kind") {

    /**
     * Setup:
     *
     * An image, an animated image and a Video. Each gets a file of another kind.
     *
     * Assertions:
     *
     * Each upload is refused, and nothing changes. So is a file that is no media at all.
     */
    val video = Files.readAllBytes(TestVideos.dated)
    val animated = Files.readAllBytes(TestResources.importFile("images/animated.gif"))
    val still = testContext.addFile("photo.png", png(40))
    val moving = testContext.addFile("photo.gif", animated)
    val clip = testContext.addFile("clip.mp4", video)

    for ((asset, content) <- List(still -> Files.readAllBytes(TestVideos.oneFace), moving -> png(44), clip -> png(48)))
      refused(testContext.addVersion(asset, content)).msg shouldBe Err.VERSION_OTHER_KIND
    refused(testContext.addVersion(still, "A text".getBytes))
  }

  test("Refused: an Edit of what is no still image, or can't be read or rendered") {

    /**
     * Setup:
     *
     * An animated image, a Video, a raw file whose Camera picture is gone, and an image whose stored original holds a text.
     *
     * Assertions:
     *
     * An Edit of each is refused with its reason, and nothing changes. Every slot for renders is free again.
     */
    val moving = testContext.addFile("photo.gif", Files.readAllBytes(TestResources.importFile("images/animated.gif")))
    val clip = testContext.addFile("clip.mp4", Files.readAllBytes(TestVideos.dated))
    val raw = testContext.addFile("photo.nef", TestRawFiles.nef(1400))
    testApp.service.fileStore.deleteImage(raw.persistedId, AssetImage.Camera(""))
    val broken = testContext.addFile("photo.png", png(40))
    Files.write(testContext.storedFile(broken), "A text".getBytes): Unit

    for (
      (asset, why) <- List(
        moving -> Err.EDIT_NOT_STILL,
        clip -> Err.EDIT_NOT_STILL,
        raw -> Err.ORIGINAL_MISSING,
        broken -> Err.EDIT_UNRENDERABLE)
    ) withClue(s"${asset.fileName}: ") {
      val before = stateOfLibrary
      intercept[IllegalOperationException](testContext.addEdit(asset, brighter)).getMessage shouldBe why
      stateOfLibrary shouldBe before
    }
    testApp.service.editFile.renderSlots.availablePermits shouldBe testApp.renderParallelism
  }

  test("Refused: the content of another asset") {

    /**
     * Setup:
     *
     * An image, and another asset with two versions. The image gets the file of each of them.
     *
     * Assertions:
     *
     * Each upload is refused and names the other asset, and nothing changes.
     */
    val (older, newer) = (png(44), png(48))
    val asset = testContext.addFile("photo.png", png(40))
    val other = testContext.addFile("other.png", older)
    testContext.addVersion(other, newer)

    for (content <- List(older, newer))
      holderIn(refused(testContext.addVersion(asset, content))) shouldBe other.persistedId
  }

  test("Refused: the content already on top") {

    /**
     * Setup:
     *
     * An image whose second version is uploaded again, made latest again, and made latest from an older version with its content.
     *
     * Assertions:
     *
     * Each is refused, and nothing changes.
     */
    val (first, second) = (png(40), png(44))
    val asset = testContext.addFile("photo.png", first)
    testContext.addVersion(asset, second)

    refused(testContext.addVersion(asset, second)).msg shouldBe Err.VERSION_IS_LATEST
    refused(makeLatest(asset, version = 2)).msg shouldBe Err.VERSION_IS_LATEST
    makeLatest(asset, version = 1)
    refused(makeLatest(asset, version = 1)).msg shouldBe Err.VERSION_IS_LATEST
  }

  test("An Edit whose result is the file already on top leaves the version as it is") {

    /**
     * Setup:
     *
     * A black JPEG, flipped by an Edit and then flipped once more.
     *
     * Assertions:
     *
     * The first Edit makes version 2, as the file is encoded again. The second gives the same file, and nothing changes.
     */
    val asset = testContext.addFile("photo.jpg", TestRawFiles.jpeg(60, 40))
    val flip = EditRecipe.Identity.copy(flipH = true)
    val edited = testContext.addEdit(asset, flip)
    edited.version shouldBe 2
    val before = stateOfLibrary

    SeenVersion.of(testContext.addEdit(asset, flip)) shouldBe SeenVersion.of(edited)
    stateOfLibrary shouldBe before
  }

  test("Refused: an account without Edit images") {

    /**
     * Setup:
     *
     * An image with a second version, and an account with every other Permission.
     *
     * Assertions:
     *
     * An upload, a version made latest again and a delete are refused, and nothing changes.
     */
    val asset = testContext.addFile("photo.png", png(40))
    testContext.addVersion(asset, png(44))
    val others = Permissions.of(Permission.values.filterNot(_ == Permission.EditImages)*)

    val before = stateOfLibrary
    for (change <- List(() => testContext.addVersion(asset, png(48)), () => makeLatest(asset, 1), () => deleteLatest(asset)))
      intercept[ForbiddenException](RequestContext.permissions.withValue(others)(change()))
    stateOfLibrary shouldBe before
  }

  test("Faces and people stay where the picture is the same") {

    /**
     * Setup:
     *
     * A portrait whose Face was given to a named person by hand. The same picture with other metadata is uploaded, and that
     * version is then deleted.
     *
     * Assertions:
     *
     * Each time the asset keeps its Face, the very same, with the person, and the person their cover. The Image quality is that
     * of the import.
     */
    val picture = portrait("woman-on-grass.jpg")
    val asset = testContext.addFile("portrait.png", picture)
    people.moveFace(facesOf(asset).head.persistedId, FaceTarget.Named("Alice")): Unit
    val face = facesOf(asset).head
    val person = people.getById(face.personId.get)

    for (
      change <- List(
        () => testContext.addVersion(asset, pngWithTextChunk(picture, "Comment", "Retagged")),
        () => deleteLatest(asset))
    ) {
      change().imageQuality shouldBe asset.imageQuality
      facesOf(asset) shouldBe List(face)
      people.getById(person.persistedId) shouldBe person
      testContext.hasFaceImage(face.persistedId) shouldBe true
    }
  }

  test("A Face cropped away leaves the asset, and is found again after the delete") {

    /**
     * Setup:
     *
     * Two photos of one person, who has a name, and whose cover is the Face of the first. The first gets a version cropped to
     * where the person is not, which is then deleted.
     *
     * Assertions:
     *
     * The cropped version has no Face, and the image of the former one is gone from the store. The person has the Face of the
     * other photo alone, as the cover too. After the delete the asset has a new Face of the same person.
     */
    val picture = portrait("keanu1.jpg")
    val asset = testContext.addFile("first.png", picture)
    val other = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("people/keanu2.jpg"))
    val face = facesOf(asset).head
    people.updateName(people.getById(face.personId.get), "Neo")
    people.setFaceAsCover(face.personId.get, face.persistedId)
    facesOf(other).map(_.personId) shouldBe List(face.personId)
    def person: Person = people.getById(face.personId.get)
    val whole = Imgcodecs.imdecode(new MatOfByte(picture*), Imgcodecs.IMREAD_COLOR)
    val corner = new MatOfByte()
    Imgcodecs.imencode(".png", whole.submat(new Rect(0, 0, 60, 60)), corner)

    testContext.addVersion(asset, corner.toArray)
    facesOf(asset) shouldBe empty
    testContext.hasFaceImage(face.persistedId) shouldBe false
    (person.numOfFaces, person.coverFaceId) shouldBe (1, facesOf(other).head.id)

    deleteLatest(asset)
    val found = facesOf(asset).loneElement
    found.persistedId should not be face.persistedId
    (found.personId, person.numOfFaces, person.name) shouldBe (face.personId, 2, Some("Neo"))
  }

  test("A failure in the last step leaves the asset, its files and its stats as they were") {

    /**
     * Setup:
     *
     * A portrait with an image of no person on top. The database refuses the last write of an upload of another portrait, and
     * then that of a delete.
     *
     * Assertions:
     *
     * Both fail, and leave every row and file of the Library as it was. Once the database refuses nothing, both succeed.
     */
    val asset = testContext.addFile("portrait.png", portrait("woman-on-grass.jpg"))
    testContext.addVersion(asset, png(44))
    val before = stateOfLibrary

    for (
      (event, change) <- List[(String, () => Asset)](
        "INSERT" -> (() => testContext.addVersion(asset, portrait("smiling-man.jpg"))),
        "DELETE" -> (() => deleteLatest(asset)))
    ) {
      val allow = refuse(event, "asset_version", asset.persistedId, key = "asset_id")
      try intercept[SQLException](change())
      finally allow()
      stateOfLibrary shouldBe before
    }

    testContext.addVersion(asset, portrait("smiling-man.jpg")).version shouldBe 3
    deleteLatest(asset).version shouldBe 2
  }

  test("A version is refused where a recycle takes the asset first") {

    /**
     * Setup:
     *
     * An image. As an upload is about to complete, a recycle has the asset, and commits once the upload waits for it.
     *
     * Assertions:
     *
     * The upload is refused. The asset is in the Trash with its one version, and only its files are there.
     */
    val asset = testContext.addFile("photo.png", png(40))
    val files = filesOf(asset)

    val ended = completedAfter(library.recycleAssets(Set(asset.persistedId)): Unit)(testContext.addVersion(asset, png(44)))

    ended.failed.get.getMessage shouldBe Err.VERSION_RECYCLED
    (now(asset).isRecycled, now(asset).version, historyOf(asset).size) shouldBe (true, 1, 1)
    filesOf(asset) shouldBe files
    storedStats(Stats.RECYCLED_BYTES) shouldBe asset.sizeBytes
  }

  test("A version is refused where a purge takes the asset first") {

    /**
     * Setup:
     *
     * An image. As an upload is about to complete, the asset is recycled and marked for purging, which commits once the upload
     * waits for it.
     *
     * Assertions:
     *
     * The upload is refused. The asset is purged, and none of its files is left, the uploaded one neither.
     */
    val asset = testContext.addFile("photo.png", png(40))
    def purge(): Unit = {
      library.recycleAssets(Set(asset.persistedId))
      testApp.service.purge.purgeSelectedAssets(Set(asset.persistedId)): Unit
    }

    completedAfter(purge())(testContext.addVersion(asset, png(44))).failed.get shouldBe a[VersionRefusedException]

    eventually(testContext.storedAsset(asset.persistedId) shouldBe None)
    filesOf(asset) shouldBe empty
    storedStats.values.toSet shouldBe Set(0L)
  }

  test("A version is refused where an import takes its content first") {

    /**
     * Setup:
     *
     * An image. As an upload is about to complete, an import has stored an asset with the same content, and commits once the
     * upload waits for it.
     *
     * Assertions:
     *
     * The upload is refused and names the imported asset. The image keeps its one version and its files.
     */
    val content = png(44)
    val asset = testContext.addFile("photo.png", png(40))
    val files = filesOf(asset)
    val imported =
      testContext.makeAsset(user = Some(admin)).copy(id = Some(UUID.randomUUID.toString), checksum = sha256(content))

    val ended =
      completedAfter(testApp.service.intake.persistAndIndex(imported): Unit)(testContext.addVersion(asset, content))

    holderIn(ended.failed.get) shouldBe imported.persistedId
    (now(asset).checksum, historyOf(asset).size) shouldBe (asset.checksum, 1)
    filesOf(asset) shouldBe files
  }

  test("A version is refused where a restore brings its content back first") {

    /**
     * Setup:
     *
     * An image, and an asset in the Trash with two versions. As an upload of the older one's file to the image is about to
     * complete, the asset is restored, which commits once the upload waits for it.
     *
     * Assertions:
     *
     * The upload is refused and names the restored asset.
     */
    val content = png(44)
    val asset = testContext.addFile("photo.png", png(40))
    val recycled = testContext.addFile("other.png", content)
    testContext.addVersion(recycled, png(48))
    library.recycleAssets(Set(recycled.persistedId))

    val ended =
      completedAfter(library.restoreRecycledAssets(Set(recycled.persistedId)): Unit)(testContext.addVersion(asset, content))

    holderIn(ended.failed.get) shouldBe recycled.persistedId
    now(asset).checksum shouldBe asset.checksum
  }

  test("A second change of an asset is refused at once while one is under way") {

    /**
     * Setup:
     *
     * An image. While an upload is about to complete, another one starts, and another asset gets a version.
     *
     * Assertions:
     *
     * The second upload to the image is refused before the first has ended, and leaves no file. The other asset's version and the
     * first upload succeed.
     */
    val (first, second) = (png(44), png(48))
    val (asset, other) = (testContext.addFile("photo.png", png(40)), testContext.addFile("other.png", png(41)))
    val files = filesOf(asset)
    val meanwhile = AtomicReference[Option[(Try[Asset], Try[Asset])]](None)
    val inContext = underThisContext((Try(testContext.addVersion(asset, second)), Try(testContext.addVersion(other, png(52)))))
    versions.beforeCompletion = id =>
      if (id == asset.persistedId) {
        val thread = new Thread(() => meanwhile.set(Some(inContext())))
        thread.start()
        joined(thread)
      }

    testContext.addVersion(asset, first).version shouldBe 2

    val (refusal, ofOther) = meanwhile.get.get
    refusal.failed.get shouldBe a[VersionUnderWayException]
    ofOther.get.version shouldBe 2
    contentOf(asset) shouldBe first
    filesOf(asset) shouldBe files ++ filesOf(first, "png")
  }

  test("A comment is set on any version and leaves the asset as it was") {

    /**
     * Setup:
     *
     * An image with two versions, the second with a comment, and an image in an External folder.
     *
     * Assertions:
     *
     * The first version gets a comment, and the second loses its own. The asset's row stays as it was, with its Date Updated.
     *
     * Edge cases:
     *
     * A comment on the External asset is refused, and one on an asset in the Trash too.
     */
    val asset = testContext.addFile("photo.png", png(40))
    val second = testContext.addVersion(asset, png(44), Some("Brighter"))
    def row: Map[String, AnyRef] =
      testApp.txManager.asReadOnly(query("SELECT version, updated_at FROM asset WHERE id = ?", asset.persistedId)).head
    val before = row

    versions.setComment(asset.persistedId, SeenVersion.of(asset), Some("Straight off the camera"))
    versions.setComment(asset.persistedId, SeenVersion.of(second), None)

    testContext.storedVersions(asset.persistedId).map(_.comment) shouldBe List(Some("Straight off the camera"), None)
    row shouldBe before

    val external = assetAt(withImages(directory(), numbered(1 to 1)), "1.png")
    refused(versions.setComment(external.persistedId, SeenVersion.of(external), Some("Late"))).msg shouldBe Err.VERSION_EXTERNAL
    library.recycleAssets(Set(asset.persistedId))
    refused(versions.setComment(asset.persistedId, SeenVersion.of(asset), Some("Late"))).msg shouldBe Err.VERSION_RECYCLED
  }

  test("A deleted version's files stay during a backup, and for good where their content comes back") {

    /**
     * Setup:
     *
     * Two images with a second version each. While the purge queue is held, as during a backup, both versions are deleted, and
     * the file of one is uploaded again. Later that version is deleted again while its original cannot be deleted.
     *
     * Assertions:
     *
     * The deletes do not wait. All files are there until the hold ends. Then those of the version that is gone are deleted, and
     * those of the one that came back are not.
     *
     * Edge cases:
     *
     * The original that could not be deleted is still there after the delete, and gone after the cleanup of the next start.
     */
    val content = png(44)
    val (gone, back) = (testContext.addFile("gone.png", png(40)), testContext.addFile("back.png", png(41)))
    testContext.addVersion(gone, png(48))
    val latest = testContext.addVersion(back, content)
    val (ofGone, ofBack) = (filesOf(gone), filesOf(back))

    testApp.service.purgePipeline.holding {
      for (asset <- List(gone, back)) deleteLatest(asset).version shouldBe 1
      testContext.addVersion(back, content).version shouldBe 2
      (filesOf(gone), filesOf(back)) shouldBe (ofGone, ofBack)
    }
    filesOf(gone) shouldBe (TestContext.previewNames() + "files.png")
    filesOf(back) shouldBe ofBack
    contentOf(back) shouldBe content

    val original = testContext.storedFile(latest)
    testContext.whileUndeletable(original)(deleteLatest(back).version shouldBe 1)
    Files.exists(original) shouldBe true
    versions.deleteUnusedFiles()
    filesOf(back) shouldBe (TestContext.previewNames() + "files.png")
  }

  test("The cleanup after an upgrade deletes the images of the former Edits and nothing else") {

    /**
     * Setup:
     *
     * A raw file with a second version, and an External asset. Both have the images that a saved Edit had before schema version
     * 8, and the mark that its Migration gives such an asset. An asset without the mark has such an image too. Then the cleanup
     * of the next start.
     *
     * Assertions:
     *
     * Of the first two assets the former images are gone, and every file of a version and the External asset's Preview are there.
     *
     * Edge cases:
     *
     * A Preview that a refresh of the External asset under way has stored already stays. So does the image of the unmarked asset.
     */
    val stored = testContext.addFile("photo.rw2", rawWithDetails)
    val content = png(48)
    testContext.addVersion(stored, content)
    val external = assetAt(withImages(directory(), numbered(1 to 1)), "1.png")
    val unmarked = testContext.addFile("photo.png", png(40))
    testApp.service.fileStore.addImage(external.persistedId, AssetImage.Preview("0123456789abcdef"), png(1))
    val before = List(stored, external).map(asset => testContext.storedImages(asset.persistedId))
    for {
      asset <- List(stored, external, unmarked)
      kind <- List(Const.DataStore.PREVIEW, "display")
    } {
      val file =
        Path.of(testApp.dataPath, Const.DataStore.REPOSITORIES, testContext.storedName(kind, asset.persistedId, "-r3.webp"))
      Files.createDirectories(file.getParent)
      Files.write(file, png(1))
    }
    for (asset <- List(stored, external))
      testApp.txManager.withTransaction(testApp.DAO.asset.setNeedsCleanup(asset.persistedId, true)): Unit

    versions.deleteUnusedFiles()

    List(stored, external).map(asset => testContext.storedImages(asset.persistedId)) shouldBe before
    contentOf(stored) shouldBe content
    testContext.storedImages(unmarked.persistedId) should contain("display-r3.webp")
    testApp.txManager.asReadOnly(testApp.DAO.asset.getNeedingCleanup) shouldBe empty
  }
}
