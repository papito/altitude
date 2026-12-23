package altitude.core.integration

import altitude.test.LoggedLine
import altitude.test.TestResources
import ch.qos.logback.classic.Level
import com.drew.imaging.ImageMetadataReader
import com.drew.lang.GeoLocation
import com.drew.metadata.Directory
import com.drew.metadata.exif.ExifDirectoryBase
import com.drew.metadata.exif.ExifIFD0Directory
import com.drew.metadata.exif.ExifSubIFDDirectory
import com.drew.metadata.exif.GpsDirectory
import java.io.ByteArrayInputStream
import java.net.URLConnection
import java.nio.file.Files
import java.util.UUID
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.models.*
import altitude.core.service.EditRenderService
import altitude.core.service.ExportService.EditedFile
import altitude.core.util.ImageUtil
import altitude.core.util.SearchQuery

@DoNotDiscover class ExportServiceTests(override val testApp: Altitude) extends IntegrationTestCore with ExternalDirectories {

  private def exports = testApp.service.exports

  private def idsOf(assets: Asset*): Set[String] = assets.map(_.persistedId).toSet

  private def inBrowse(folder: Folder, withTriaged: Boolean = false): SearchQuery =
    new SearchQuery(params = SearchQuery.repositoryView(withTriaged), folderIds = Set(folder.persistedId))

  private def rootFolder: Folder = testApp.service.folder.getById(testContext.repository.rootFolderId)

  test("The contents of a folder hold every folder below it, those of the root folder the whole Library") {

    /**
     * Setup:
     *
     * A top-level folder with an asset and a folder in it with two, one of them edited, and a second top-level folder and the
     * root folder with an asset each. An asset of the inner folder is in the Trash. Another Library has an asset.
     *
     * Assertions:
     *
     * The first folder's contents are its asset and the two below it, each with the folders on the way to it, the size and the
     * type of its original, and whether it is edited. The root folder's are all five, its own asset with no folder. They are in
     * the order of the folders and then of the file names, numbers by their value. The same assets picked by their IDs give the
     * same contents.
     *
     * Edge cases:
     *
     * Picked IDs of the asset in the Trash, of the other Library's and of none add nothing. An Exclusion is left out of a search,
     * and a search with a description is refused.
     */
    val travel = testApp.service.folder.add("Travel")
    val paris = testApp.service.folder.add("Paris", parentId = travel.id)
    val archive = testApp.service.folder.add("Archive")
    def added(name: String, in: Folder): Asset =
      testContext.insertAsset(testContext.makeAsset(filename = name, folder = Some(in), user = Some(admin)))

    val tenth = added("IMG_10.jpg", in = paris)
    val second = added("IMG_2.jpg", in = paris)
    val ofTravel = added("map.jpg", in = travel)
    val ofArchive = added("old.jpg", in = archive)
    val ofRoot = added("top.jpg", in = rootFolder)
    val recycled = added("IMG_3.jpg", in = paris)
    testApp.service.library.recycleAssets(idsOf(recycled))
    testApp.service.asset.updateById(second.persistedId, Map(FieldConst.Asset.EDIT_REV -> 1))

    val otherLibrary = addLibrary()
    val foreign = asAdmin(otherLibrary) {
      testContext.insertAsset(testContext.makeAsset(repository = Some(otherLibrary), user = Some(admin)))
    }
    switchContextRepo(testContext.repository)

    def exported(asset: Asset, path: String*): ExportedAsset = ExportedAsset(
      asset.persistedId,
      asset.fileName,
      path.toList,
      asset.assetType,
      asset.sizeBytes,
      isEdited = asset == second,
      isExternal = false,
      isUnreadable = false)
    val inTravel = List(exported(ofTravel, "Travel"), exported(second, "Travel", "Paris"), exported(tenth, "Travel", "Paris"))
    val all = exported(ofRoot) :: exported(ofArchive, "Archive") :: inTravel

    exports.contentsMatching(inBrowse(travel), None) shouldBe inTravel
    exports.contentsMatching(inBrowse(rootFolder), None) shouldBe all
    exports.contentsMatching(inBrowse(rootFolder).withExceptIds(idsOf(ofRoot)), None) shouldBe all.tail

    val picked = idsOf(tenth, second, ofTravel, ofArchive, ofRoot, recycled, foreign) + UUID.randomUUID.toString
    exports.contents(picked) shouldBe all
    exports.contents(Set.empty) shouldBe Nil

    intercept[IllegalOperationException](exports.contentsMatching(inBrowse(rootFolder), Some("a dog on a beach")))
  }

  test("An export takes the triaged assets that its view shows, and none for a Guest") {

    /**
     * Setup:
     *
     * A folder with a sorted and a triaged asset, and a triaged asset in no folder.
     *
     * Assertions:
     *
     * An export of Browse takes the sorted asset alone, and the triaged ones too while it shows them. One of Triage takes the
     * triaged ones alone. Narrowed to the folder, either takes only what is in it. All three can be picked by their IDs. For a
     * Guest none of these takes a triaged asset.
     *
     * Edge cases:
     *
     * A Guest who picks a triaged asset by its ID gets nothing.
     */
    val folder = testApp.service.folder.add("Travel")
    def added(in: Option[Folder], isTriaged: Boolean): Asset =
      testContext.insertAsset(testContext.makeAsset(folder = in, user = Some(admin), isTriaged = isTriaged))
    val sorted = added(in = Some(folder), isTriaged = false)
    val triaged = added(in = Some(folder), isTriaged = true)
    val unfiled = added(in = None, isTriaged = true)

    val triage = new SearchQuery(params = SearchQuery.TRIAGE_VIEW)
    def taken: List[Set[String]] = List(
      exports.contentsMatching(inBrowse(rootFolder), None),
      exports.contentsMatching(inBrowse(rootFolder, withTriaged = true), None),
      exports.contentsMatching(inBrowse(folder, withTriaged = true), None),
      exports.contentsMatching(triage, None),
      exports.contentsMatching(triage.withFolderIds(Set(folder.persistedId)), None),
      exports.contents(idsOf(sorted, triaged, unfiled)),
      exports.contents(idsOf(unfiled))
    ).map(_.map(_.assetId).toSet)

    taken shouldBe List(
      idsOf(sorted),
      idsOf(sorted, triaged, unfiled),
      idsOf(sorted, triaged),
      idsOf(triaged, unfiled),
      idsOf(triaged),
      idsOf(sorted, triaged, unfiled),
      idsOf(unfiled)
    )

    switchContextUser(testContext.persistUser(Some(testContext.makeUser().copy(accountType = AccountType.Guest))))
    val ofSorted = idsOf(sorted)
    taken shouldBe List(ofSorted, ofSorted, ofSorted, Set.empty, Set.empty, ofSorted, Set.empty)
  }

  test("An export tells which External assets cannot be read and leaves out the Recoverable ones") {

    /**
     * Setup:
     *
     * Two External folders, with eight assets and two, and an asset of the Library's own. A file of the first is deleted and its
     * asset removed. Then another is deleted, and the directory of the second is moved away, and one scan of each finds that.
     *
     * Assertions:
     *
     * The export holds every asset but the removed one, and says that those of the first External folder and the second are
     * External. Of these the one whose file is gone and the two whose directory is away cannot be read. Every other can.
     *
     * Edge cases:
     *
     * The removed asset, a Recoverable asset now, is left out where its ID is picked too.
     */
    val (dir, driveDir) = (directory(), directory("drive"))
    val archive = withImages(dir, numbered(1 to 8))
    val drive = withImages(driveDir, numbered(1 to 2), size = 60)
    val own = testContext.insertAsset(testContext.makeAsset(user = Some(admin)))
    val removed = assetAt(archive, "1.png")
    val gone = assetAt(archive, "2.png")
    val kept = numbered(3 to 8).map(assetAt(archive, _))
    val onDrive = numbered(1 to 2).map(assetAt(drive, _))

    Files.delete(dir.resolve("1.png"))
    scanTwice(archive)
    recoverable shouldBe idsOf(removed)
    Files.delete(dir.resolve("2.png"))
    Files.move(driveDir, driveDir.resolveSibling(s"${driveDir.getFileName}-unmounted"))
    List(archive, drive).foreach(scanAndSettle)

    val external = idsOf(gone +: (kept ++ onDrive)*)
    val byView = exports.contentsMatching(inBrowse(rootFolder), None)
    byView.map(_.assetId).toSet shouldBe external ++ idsOf(own)
    byView.filter(_.isExternal).map(_.assetId).toSet shouldBe external
    byView.filter(_.isUnreadable).map(_.assetId).toSet shouldBe idsOf(gone +: onDrive*)
    exports.contents(external ++ idsOf(own, removed)) shouldBe byView
  }

  /** Saves the Edit on top of `base`, with no render of it queued during the test */
  private def edit(asset: Asset, recipe: EditRecipe, base: Int = 0): Unit =
    testApp.service.editRender.debounce = 1.hour
    try testApp.service.assetEdit.save(asset.persistedId, base, recipe, admin): Unit
    finally testApp.service.editRender.debounce = EditRenderService.DEBOUNCE

  private val brighter = EditRecipe.Identity.copy(exposure = 0.4)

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
    directoryOf(data, classOf[ExifSubIFDDirectory]).map(
      exif => (exif.getInt(ExifDirectoryBase.TAG_EXIF_IMAGE_WIDTH), exif.getInt(ExifDirectoryBase.TAG_EXIF_IMAGE_HEIGHT)))

  test("An edited photo exports with its Edit at full size, as a JPEG from an opaque JPEG and as a PNG otherwise") {

    /**
     * Setup:
     *
     * Imported images, each saved with a higher Exposure: a JPEG wider than a Display image, a JPEG that its EXIF orientation
     * turns a quarter, the same one also straightened, which leaves its corners transparent, a PNG and a GIF. Two more JPEGs are
     * cropped: one with a camera, a date taken and a GPS position, and one with a thumbnail and a larger preview in its EXIF.
     *
     * Assertions:
     *
     * Each file has the edited size, is brighter than its original and is of the MIME type it is said to be. The first two are
     * JPEGs, already upright as stored. The others are PNGs, and only the one with transparent corners has an alpha plane. A new
     * extension is given only where the format is not the original's.
     *
     * Each has the camera, the date taken and the GPS position of its original, or none where that has none. Its metadata says
     * that it is upright and gives its own size.
     *
     * Edge cases:
     *
     * No JPEG has a smaller picture in it, which would show what was cropped out. An asset never edited, and one reverted to its
     * original, have no edited file.
     */
    val cropped = brighter.copy(crop = Some(EditCrop(0, 0, 0.9, 0.9)))
    val straightened = brighter.copy(straighten = 10, keepInside = false)
    val wide = new Mat(300, 4000, CvType.CV_8UC3, new Scalar(90, 120, 150))
    val wideJpeg = ImageUtil.encodeJpeg(wide, quality = 95)
    wide.release()
    def fixture(relPath: String): Array[Byte] = Files.readAllBytes(TestResources.importFile(relPath))

    val rows = List(
      ("a wide JPEG", wideJpeg, brighter, "image/jpeg", None, (4000, 300, 3)),
      ("a turned JPEG", fixture("images/exif/orientation-6.jpg"), brighter, "image/jpeg", None, (724, 640, 3)),
      ("a JPEG with a position", fixture("images/exif/gps-south-west.jpg"), cropped, "image/jpeg", None, (9, 7, 3)),
      ("a JPEG with previews", fixture("images/cactus.jpg"), cropped, "image/jpeg", None, (43, 54, 3)),
      ("a straightened JPEG", fixture("images/exif/orientation-6.jpg"), straightened, "image/png", Some("png"), (724, 640, 4)),
      ("a PNG", fixture("images/3.png"), brighter, "image/png", None, (128, 128, 3)),
      ("a GIF", fixture("images/2.gif"), brighter, "image/png", Some("png"), (64, 64, 3))
    )
    for ((name, original, recipe, mimeType, newExtension, layout) <- rows) withClue(s"$name: ") {
      val staged = testApp.service.staging.stage(original)
      val detected = testApp.service.metadataExtractor.detectAssetType(staged)
      val asset = testApp.service.library.addAsset(
        AssetWithData(testContext.makeAsset(user = Some(admin)).copy(assetType = detected), staged))
      exports.editedFile(asset.persistedId) shouldBe EditedFile.NotEdited

      edit(asset, recipe)
      exports.editedFile(asset.persistedId) match {
        case EditedFile.Rendered(data, givenMimeType, givenExtension) =>
          (givenMimeType, givenExtension) shouldBe (mimeType, newExtension)
          URLConnection.guessContentTypeFromStream(new ByteArrayInputStream(data)) shouldBe mimeType
          // Neither turns the image by its EXIF orientation
          val List(exported, before) = List(data, original).map(ImageUtil.decodeUnchanged)
          (exported.width, exported.height, exported.channels) shouldBe layout
          Core.mean(exported).`val`.take(3).sum should be > Core.mean(before).`val`.take(3).sum + 10
          if (layout._3 == 4) exported.get(0, 0)(3) shouldBe 0.0
          List(exported, before).foreach(_.release())

          takenOf(data) shouldBe takenOf(original)
          ImageUtil.exifOrientation(data) shouldBe 1
          exifSizeOf(data) shouldBe exifSizeOf(original).map(_ => (layout._1, layout._2))
          if mimeType == "image/jpeg" then data.sliding(3).count(_.sameElements(data.take(3))) shouldBe 1
        case other => fail(s"$other")
      }

      edit(asset, EditRecipe.Identity, base = 1)
      exports.editedFile(asset.persistedId) shouldBe EditedFile.NotEdited
    }
  }

  test("An Edit that cannot be applied says so, and an original that cannot be read is a failure") {

    /**
     * Setup:
     *
     * Edited assets: one of the Library's own whose stored original is overwritten with bytes that no decoder reads, and one of
     * an External folder.
     *
     * Assertions:
     *
     * The first asset's Edit cannot be rendered, and a WARN line has the decoder's failure. The External asset's can, until its
     * file is replaced with another picture that no scan has read yet.
     *
     * Edge cases:
     *
     * The Edit of an External asset whose original is a Video by now cannot be applied either. With either asset's file gone,
     * there is nothing to export in place of the edited photo, so the read fails.
     */
    val corrupt = testContext.persistAsset(user = Some(admin))
    val dir = directory()
    val external = assetAt(withImages(dir, numbered(1 to 3)), "1.png")
    List(corrupt, external).foreach(edit(_, brighter))
    def exported(asset: Asset): EditedFile = exports.editedFile(asset.persistedId)

    val stored = testApp.service.fileStore.assetFile(corrupt.persistedId)
    Files.write(stored, "not an image".getBytes): Unit
    val lines = LoggedLine.during(exported(corrupt) shouldBe EditedFile.Unrenderable)
    lines.filter(line => line.level == Level.WARN && line.message.contains(corrupt.persistedId)).map(_.cause.isDefined) shouldBe
      Seq(true)

    exported(external) shouldBe a[EditedFile.Rendered]
    testContext.setAssetType(external.persistedId, AssetType("video", "mp4", "video/mp4"))
    exported(external) shouldBe EditedFile.Unrenderable
    testContext.setAssetType(external.persistedId, external.assetType)
    image(dir, "1.png", size = 90)
    exported(external) shouldBe EditedFile.Unrenderable

    List(stored, dir.resolve("1.png")).foreach(Files.delete)
    List(corrupt, external).foreach(asset => intercept[IllegalOperationException](exported(asset)))
  }

  test("An export waits for its turn to render an Edit, and not for an asset without one") {

    /**
     * Setup:
     *
     * An edited asset and one with no Edit. The test takes every slot for renders, all of which are free at first.
     *
     * Assertions:
     *
     * The asset with no Edit is exported at once. The edited one waits, and is rendered as soon as one slot is given back. Every
     * slot is free in the end.
     *
     * Edge cases:
     *
     * An export interrupted while it waits fails, and gives back no slot, as it never had one.
     */
    val edited = testContext.persistAsset(user = Some(admin))
    edit(edited, brighter)
    val unedited = testContext.insertAsset(testContext.makeAsset(user = Some(admin)))

    val slots = exports.renderSlots
    val taken = slots.drainPermits()
    try {
      taken shouldBe testApp.editRenderParallelism
      def exporting(asset: Asset)(check: EditedFile => Any) =
        onAnotherThread(check(exports.editedFile(asset.persistedId)): Unit)

      val (ofUnedited, uneditedFailure) = exporting(unedited)(_ shouldBe EditedFile.NotEdited)
      joined(ofUnedited)
      uneditedFailure.get shouldBe None

      val (interrupted, interruption) = exporting(edited)(_ => ())
      eventually(slots.getQueueLength shouldBe 1)
      interrupted.interrupt()
      joined(interrupted)
      interruption.get.value shouldBe an[InterruptedException]
      slots.availablePermits shouldBe 0

      val (waiting, failure) = exporting(edited)(_ shouldBe a[EditedFile.Rendered])
      eventually(slots.getQueueLength shouldBe 1)
      slots.release()
      joined(waiting)
      failure.get shouldBe None
      slots.availablePermits shouldBe 1
    } finally slots.release(taken - slots.availablePermits)
  }
}
