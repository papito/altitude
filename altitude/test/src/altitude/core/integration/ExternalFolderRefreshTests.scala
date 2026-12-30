package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.IntegrationTestUtil.pngWithTextChunk
import altitude.test.LoggedLine
import altitude.test.TestContext
import altitude.test.TestRawFiles
import altitude.test.TestResources
import altitude.test.TestVideos
import ch.qos.logback.classic.Level
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.time.LocalDateTime
import java.util.UUID
import org.apache.commons.io.FileUtils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt
import scala.util.Random
import scala.util.Try

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.ExternalFolderClosedException
import altitude.core.FieldConst
import altitude.core.FileChangedException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.AssetRefresh
import altitude.core.models.AssetWithData
import altitude.core.models.CaptureDateSource
import altitude.core.models.EditCrop
import altitude.core.models.EditRecipe
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.Face
import altitude.core.models.Feature
import altitude.core.models.ImportOrigin
import altitude.core.models.Permissions
import altitude.core.models.Person
import altitude.core.models.PurgeNowTarget
import altitude.core.models.Settings
import altitude.core.models.Stats
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskState
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.service.EditRenderService
import altitude.core.service.EditRenderService.Outcome
import altitude.core.service.PersonService.FaceTarget
import altitude.core.service.scan.ScanResult
import altitude.core.util.Sha256

/**
 * What happens to an External folder's assets when their files are rewritten in its directory: each stays the same asset, with
 * all that the Library holds of it, and what an import reads from a file is read again. Only the tests write to the directory.
 */
@DoNotDiscover class ExternalFolderRefreshTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories {

  private def people = testApp.service.person
  private def edits = testApp.service.assetEdit
  private def library = testApp.service.library
  private val darker = EditRecipe.Identity.copy(exposure = -1)
  private val leftHalf = EditRecipe.Identity.copy(crop = Some(EditCrop(0, 0, 0.5, 1)), cropFitted = false)

  private def fixture(relPath: String): Array[Byte] = Files.readAllBytes(TestResources.importFile(relPath))

  /** The portrait of one person as a PNG, at `scale` of its original size */
  private def portrait(name: String, scale: Double = 1): Array[Byte] = {
    val image = Imgcodecs.imread(TestResources.importFile(s"people/$name.jpg").toString, Imgcodecs.IMREAD_COLOR)
    val scaled = new Mat()
    Imgproc.resize(image, scaled, new Size(), scale, scale, Imgproc.INTER_AREA)
    val file = Files.createTempFile(tempRoot, name, ".png")
    try {
      Imgcodecs.imwrite(file.toString, scaled)
      Files.readAllBytes(file)
    } finally {
      Files.delete(file)
      image.release()
      scaled.release()
    }
  }

  private lazy val womanOnGrass = portrait("woman-on-grass", scale = 0.5)
  private lazy val smilingMan = portrait("smiling-man", scale = 0.5)

  /** The PNG with only its metadata changed */
  private def retagged(png: Array[Byte], value: String): Array[Byte] = pngWithTextChunk(png, "Comment", value)

  /** An External folder on a directory with the files and enough small images to make each file one among many, all indexed */
  private def archiveOf(files: (String, Array[Byte])*): (Path, ExternalFolder) = {
    val dir = directory()
    for ((path, bytes) <- files) written(dir, path, bytes)
    for (n <- 0 to files.size * 2) image(dir, s"others/$n.png", size = 40 + n)
    val archive = external(dir, name = s"Archive ${UUID.randomUUID}")
    scanTwice(archive) shouldBe ScanResult.Scanned(files.size * 3 + 1)
    (dir, archive)
  }

  /**
   * The scans that find the files rewritten and then refresh their assets, which make no Import and write nothing to the
   * directory
   */
  private def refreshed(dir: Path, archive: ExternalFolder): Unit = {
    val (before, onDisk) = (importsOf(archive).map(_.id), contentsOf(dir))
    scanTwice(archive) shouldBe ScanResult.Scanned(0)
    importsOf(archive).map(_.id) shouldBe before
    contentsOf(dir) shouldBe onDisk
  }

  private def fileAt(archive: ExternalFolder, relPath: String): ExternalFile =
    testContext.externalMemory(archive).find(_.relPath == relPath).getOrElse(fail(s"Nothing is remembered at $relPath"))

  /** An asset of the Library's own, imported from an image of `size` with the checksum that the image has, unlike a fixture's */
  private def ownAsset(size: Int): Asset = {
    val file = Files.createTempFile(tempRoot, "own", ".png")
    Files.write(file, IntegrationTestUtil.generateRandomImagBytesBgr(size))
    try testContext.addAsset(testApp.service.intake.fileToAsset("own.png", testApp.service.staging.stageCopy(file)))
    finally Files.delete(file)
  }

  /** What an asset's row holds from its file, as the import or the refresh wrote it: every column not of the asset itself */
  private def ofFile(asset: Asset): Map[String, Any] = {
    val ofAsset = Set(
      "id",
      "repository_id",
      "owner_user_id",
      "original_owner",
      "folder_id",
      "external_folder_id",
      "filename",
      "filename_sort",
      "edit_rev",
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

  private def faceOf(asset: Asset): Face = people.getAllAssetFaces(asset.persistedId) match {
    case List(face) => face
    case faces => fail(s"Not one Face: $faces")
  }

  private def personOf(face: Face): Person = people.getById(face.personId.get)
  private def exists(person: Person): Boolean = Try(people.getById(person.persistedId)).isSuccess
  private def preview(asset: Asset): String = Sha256.hex(assets.getPreview(asset.persistedId).data)

  /** The Preview of the content with this checksum, as `TestContext.storedImages` names it */
  private def previewOf(checksum: String): String = s"preview-c${Asset.fileKeyOf(checksum)}.webp"

  /** The Preview and the Camera picture of the content with this checksum, named the same way */
  private def imagesOf(checksum: String): Set[String] =
    Set(previewOf(checksum), s"camera-c${Asset.fileKeyOf(checksum)}.jpg")

  private def now(asset: Asset): Asset = assets.getById(asset.persistedId)

  private def editRow(asset: Asset): Map[String, Any] =
    testApp.txManager.asReadOnly(query("SELECT * FROM asset_edit WHERE asset_id = ?", asset.persistedId)).head

  private def rendered(asset: Asset): Unit =
    eventually {
      val state = edits.status(asset.persistedId)
      state.renderedVersion shouldBe Some(state.editVersion)
    }

  test("Refreshing after a metadata-only rewrite preserves the asset, Faces and Library metadata") {

    /**
     * Setup:
     *
     * An External folder with the portrait of a person, which has no capture date, and a picture taken in the north-east. The
     * portrait has work of every kind done on it; the person detected in it has a name, one Face was unassigned, and one was
     * given to another person. Both files are then rewritten with the same picture: the portrait with a capture date, and the
     * other with coordinates in the south-west.
     *
     * Assertions:
     *
     * The assets are refreshed by the scan after the one that finds the files changed, with no Import, and the External folder is
     * on no hold. Each has the checksum, the size, the capture date, the coordinates and the metadata of the file as it is now,
     * and that file is served as the original. The dimensions, the hash and the Preview are unchanged.
     *
     * All that is not read from the file is unchanged: the ID, the name, the folder, the owner, the albums, the Locations, the
     * words it is found by, the Edit, and every Face with its person, its cover and its files. The stats count the new bytes. The
     * edited images are rendered again, under a new revision.
     *
     * Edge cases:
     *
     * The refresh is logged once at INFO for all of them, and no file name is logged above DEBUG. Further scans find nothing to
     * do.
     */
    val undated = womanOnGrass
    val (dir, archive) =
      archiveOf("Trips/portrait.png" -> undated, "place.jpg" -> fixture("images/exif/gps-north-east.jpg"))
    val (before, place) = (assetAt(archive, "Trips/portrait.png"), assetAt(archive, "place.jpg"))
    val named = people.updateName(personOf(faceOf(before)), "Alice")
    val detected = faceOf(before)
    workOn(before)
    val List(mistaken, moved) = List.fill(2)(
      testContext
        .addTestFace(people.addPerson(Person()), before, TestContext.unitVector(Random.nextInt()), withFiles = true)): @unchecked
    people.moveFace(mistaken.persistedId, FaceTarget.Unknown)
    people.moveFace(moved.persistedId, FaceTarget.Named("Somebody else"))
    rendered(before)
    val (work, words) = (workOf(before.persistedId), searchWordsOf(before.persistedId))
    val facesBefore =
      people.getAssetFacesWithPeople(before.persistedId).map((face, person) => (face.persistedId, person.persistedId)).toSet
    val (edited, revision) = (editRow(before), now(before).editRev)
    val (shown, ofFileBefore, bytes) = (preview(before), ofFile(before), storedStats(Stats.SORTED_BYTES))
    before.originalCreatedAt shouldBe None

    val dated = pngWithTextChunk(undated, "Creation Time", "Thu, 4 Jul 2024 08:09:10 GMT")
    written(dir, "Trips/portrait.png", dated)
    written(dir, "place.jpg", fixture("images/exif/gps-south-west.jpg"))
    val lines = LoggedLine.during(refreshed(dir, archive)).filter(_.level.isGreaterOrEqual(Level.INFO))
    lines.count(_.message.contains("Refreshing 2 assets")) shouldBe 1
    lines.filter(_.message.contains("portrait.png")) shouldBe empty
    statusOf(archive) shouldBe ExternalFolderStatus.Available

    val after = now(before)
    (after.checksum, after.sizeBytes) shouldBe (Sha256.hex(dir.resolve("Trips/portrait.png")), dated.length.toLong)
    for (asset <- List(before, after))
      (asset.fileKey, asset.storedBytes) shouldBe (Asset.fileKeyOf(asset.checksum), asset.sizeBytes)
    after.originalCreatedAt shouldBe Some(LocalDateTime.of(2024, 7, 4, 8, 9, 10))
    after.originalCreatedAtSource.isDefined shouldBe true
    after.extractedMetadata.toJson.toString should include("2024")
    val changedColumns = ofFile(after).filter((column, value) => value != ofFileBefore(column)).keySet
    changedColumns shouldBe Set(
      "checksum",
      "file_key",
      "size_bytes",
      "stored_bytes",
      "original_created_at",
      "original_created_at_source",
      "extracted_metadata")
    (after.fileName, after.folderId, after.ownerUserId, after.originalOwner, after.createdAt, after.externalFolderId) shouldBe
      (before.fileName, before.folderId, before.ownerUserId, before.originalOwner, before.createdAt, before.externalFolderId)
    assets.readOriginal(after)(_.readAllBytes()).toSeq shouldBe dated.toSeq

    workOf(before.persistedId) shouldBe work
    work.values.foreach(_ should not be empty)
    searchWordsOf(before.persistedId) shouldBe words
    people
      .getAssetFacesWithPeople(before.persistedId)
      .map((face, person) => (face.persistedId, person.persistedId))
      .toSet shouldBe
      facesBefore
    facesBefore should contain(detected.persistedId -> named.persistedId)
    testContext.hasFaceImage(detected.persistedId) shouldBe true
    preview(after) shouldBe shown
    storedStats(Stats.SORTED_BYTES) shouldBe
      bytes + (dated.length - undated.length) + (Files.size(dir.resolve("place.jpg")) - place.sizeBytes)

    (now(place).latitude.get, now(place).longitude.get) match {
      case (latitude, longitude) => (place.latitude.get > 0, latitude < 0, longitude < 0) shouldBe (true, true, true)
    }
    (now(place).width, now(place).perceptualHash) shouldBe (place.width, place.perceptualHash)

    rendered(before)
    now(before).editRev should be > revision
    for (column <- List("recipe", "edit_version", "width", "height"))
      editRow(before)(column).toString shouldBe edited(column).toString

    for (path <- List("Trips/portrait.png", "place.jpg")) {
      val file = fileAt(archive, path)
      (file.state, file.attempts, file.newChecksum, file.isSamePicture) shouldBe (State.Indexed, 0, None, None)
      file.checksum shouldBe Some(Sha256.hex(dir.resolve(path)))
    }
    LoggedLine.during(refreshed(dir, archive)).filter(_.message.contains("efresh")) shouldBe empty
  }

  test("Refreshing a different picture rebuilds imported attributes and reassigns Faces") {

    /**
     * Setup:
     *
     * An External folder with the portrait of one person, alone in it, and two more pictures of theirs, and a second person, who
     * was marked by hand in one picture alone. The first file is rewritten with the portrait of somebody else.
     *
     * Mocks:
     *
     * The real Scene models run, so that the embeddings are among what is compared.
     *
     * Assertions:
     *
     * Every column that is read from a file is the same as in another Library that imports the same file: the checksum, the type,
     * the dimensions, the metadata, the Image quality, the hash, the Histogram and the embeddings. So is the Preview. The asset
     * has one Face, of somebody else. The person who was in it keeps the Faces on the other pictures, a cover among them, and
     * their count is one less; the image of the Face is gone.
     *
     * Edge cases:
     *
     * Rewritten with a picture without a person, the asset has no Face. A person shown only in this picture is deleted with the
     * Face if unnamed, and stays without a Face if named.
     */
    withSceneModels {
      val (dir, archive) = archiveOf(
        "portrait.png" -> womanOnGrass,
        "second.png" -> portrait("woman-on-grass", scale = 0.4),
        "third.png" -> portrait("woman-on-grass", scale = 0.45),
        "nameless.png" -> portrait("woman-in-park", scale = 0.4),
        "named.png" -> portrait("smiling-man", scale = 0.4)
      )
      val List(asset, nameless, named) = List("portrait.png", "nameless.png", "named.png").map(assetAt(archive, _)): @unchecked
      val alice = personOf(faceOf(asset))
      alice.numOfFaces shouldBe 3
      people.setFaceAsCover(alice.persistedId, faceOf(asset).persistedId)
      val (gone, bob) = (faceOf(asset), people.updateName(personOf(faceOf(named)), "Bob"))
      val carol = personOf(faceOf(nameless))

      written(dir, "portrait.png", portrait("woman-in-park", scale = 0.5))
      refreshed(dir, archive)

      val repository = testContext.repository
      val other = addLibrary()
      switchContextRepo(repository)
      val anew = asAdmin(other) {
        val copy =
          testContext.addAsset(
            testApp.service.intake.fileToAsset("a copy.png", testApp.service.staging.stageCopy(dir.resolve("portrait.png"))))
        (ofFile(copy), preview(copy))
      }
      val after = now(asset)
      // An asset of the Library's own names its images without a key
      for ((column, value) <- anew._1 if !Set("is_triaged", "file_key").contains(column))
        withClue(s"$column: ")(ofFile(after)(column) shouldBe value)
      preview(after) shouldBe anew._2
      ofFile(after).filter((column, _) => column.endsWith("_embedding")).values.foreach(_ should not be None)

      personOf(faceOf(asset)).persistedId shouldBe carol.persistedId
      val aliceNow = people.getById(alice.persistedId)
      aliceNow.numOfFaces shouldBe 2
      aliceNow.coverFaceId.exists(_ != gone.persistedId) shouldBe true
      Try(people.getFaceById(gone.persistedId)).isFailure shouldBe true
      testContext.hasFaceImage(gone.persistedId) shouldBe false
      testContext.hasFaceImage(faceOf(asset).persistedId) shouldBe true

      written(dir, "portrait.png", fixture("images/3.png"))
      written(dir, "nameless.png", fixture("images/cactus.jpg"))
      written(dir, "named.png", fixture("images/4.jpg"))
      refreshed(dir, archive)
      for (changed <- List(asset, nameless, named)) people.getAllAssetFaces(changed.persistedId) shouldBe empty
      exists(carol) shouldBe false
      val bobNow = people.getById(bob.persistedId)
      (bobNow.name, bobNow.numOfFaces, bobNow.coverFaceId) shouldBe (Some("Bob"), 0, None)
      now(nameless).assetType.mediaSubtype shouldBe "jpeg"
    }
  }

  test("With People off, a refresh keeps the former Faces and remembers whether the file as it is now was looked at") {

    /**
     * Setup:
     *
     * An External folder with two photos of a person, each with its Face. With People off, one is rewritten with another picture
     * and the other with new tags alone.
     *
     * Assertions:
     *
     * Both keep their Faces. The one with another picture has lost the mark that faces were looked for, and the one with the same
     * picture has it still.
     */
    val (dir, archive) = archiveOf("a.png" -> womanOnGrass, "b.png" -> retagged(smilingMan, "before"))
    val List(changed, tagged) = List("a.png", "b.png").map(assetAt(archive, _)): @unchecked
    val before = List(changed, tagged).map(faceOf(_).persistedId)
    List(changed, tagged).foreach(asset => testContext.isFaceScanned(asset.persistedId) shouldBe true)

    withoutFeature(Feature.People) {
      written(dir, "a.png", portrait("woman-in-park", scale = 0.5))
      written(dir, "b.png", retagged(smilingMan, "after"))
      refreshed(dir, archive)
      eventually(now(changed).checksum shouldBe Sha256.hex(portrait("woman-in-park", scale = 0.5)))
      eventually(now(tagged).checksum shouldBe Sha256.hex(retagged(smilingMan, "after")))

      List(changed, tagged).map(faceOf(_).persistedId) shouldBe before
      testContext.isFaceScanned(changed.persistedId) shouldBe false
      testContext.isFaceScanned(tagged.persistedId) shouldBe true
    }
  }

  test("A Person still present in a changed picture keeps their identity after Face detection") {

    /**
     * Setup:
     *
     * An External folder with the portrait of a named person who is in no other picture, and that of a second one, whose Face was
     * given by hand to somebody with no other Face. Both files are rewritten with the same portrait at another size.
     *
     * Assertions:
     *
     * Each asset has a new Face of the same person as before, who keeps their name and one asset, with the new Face as cover. The
     * images of the former Faces are gone.
     */
    val (dir, archive) = archiveOf("one.png" -> womanOnGrass, "two.png" -> smilingMan)
    val (one, two) = (assetAt(archive, "one.png"), assetAt(archive, "two.png"))
    people.updateName(personOf(faceOf(one)), "Alice")
    people.moveFace(faceOf(two).persistedId, FaceTarget.Named("Bob"))
    val before = List(one, two).map(asset => (faceOf(asset), personOf(faceOf(asset))))

    written(dir, "one.png", portrait("woman-on-grass", scale = 0.4))
    written(dir, "two.png", portrait("smiling-man", scale = 0.4))
    refreshed(dir, archive)

    for ((asset, (former, person)) <- List(one, two).zip(before)) withClue(s"${person.name}: ") {
      val face = faceOf(asset)
      face.persistedId should not be former.persistedId
      val after = people.getById(face.personId.get)
      (after.persistedId, after.name, after.numOfFaces, after.coverFaceId) shouldBe
        (person.persistedId, person.name, 1, face.id)
      (testContext.hasFaceImage(former.persistedId), testContext.hasFaceImage(face.persistedId)) shouldBe (false, true)
    }
  }

  /** A JPEG whose only metadata is its EXIF orientation */
  private def turned(jpeg: Array[Byte], orientation: Int): Array[Byte] = {
    // Little-endian TIFF with one directory of one entry: tag 0x0112, a SHORT, once
    val tiff = Array(0x49, 0x49, 0x2a, 0, 8, 0, 0, 0, 1, 0, 0x12, 0x01, 3, 0, 1, 0, 0, 0, orientation, 0, 0, 0, 0, 0, 0, 0)
    val segment = "Exif".getBytes ++ Array[Byte](0, 0) ++ tiff.map(_.toByte)
    val length = segment.length + 2
    jpeg.take(2) ++ Array(0xff, 0xe1, length >> 8, length & 0xff).map(_.toByte) ++ segment ++ jpeg.drop(2)
  }

  test("Changing orientation in metadata triggers a refresh with Faces at their new positions") {

    /**
     * Setup:
     *
     * An External folder with a portrait that is stored upside down. It is rewritten with the metadata that turns it upright, as
     * a viewer does, with no pixel changed.
     *
     * Assertions:
     *
     * The dimensions are the same, and the Preview is upright. The asset has the Face that a portrait stored upright has, at the
     * same place, and none of its former ones.
     */
    val image = Imgcodecs.imread(TestResources.importFile("people/woman-on-grass.jpg").toString, Imgcodecs.IMREAD_COLOR)
    val upsideDown = new Mat()
    Core.rotate(image, upsideDown, Core.ROTATE_180)
    val encoded = new MatOfByte()
    Imgcodecs.imencode(".jpg", upsideDown, encoded)
    val bytes = encoded.toArray
    List(image, upsideDown, encoded).foreach(_.release())

    val (dir, archive) = archiveOf("turned.jpg" -> bytes)
    val asset = assetAt(archive, "turned.jpg")
    val (before, shown) = (people.getAllAssetFaces(asset.persistedId).map(_.persistedId), preview(asset))
    written(dir, "turned.jpg", turned(bytes, orientation = 3))
    readOnly(archive)
    fileAt(archive, "turned.jpg").isSamePicture shouldBe Some(false)
    refreshed(dir, archive)

    val List((expected, _)) = testApp.service.faceDetection.extractFaces(fixture("people/woman-on-grass.jpg")): @unchecked
    val face = faceOf(asset)
    before should not contain face.persistedId
    math.abs(face.x1 - expected.x1) should be < 20
    math.abs(face.y1 - expected.y1) should be < 20
    (now(asset).width, now(asset).height) shouldBe (asset.width, asset.height)
    preview(asset) should not be shown
  }

  test("Refreshing a rewritten Video runs Face detection again") {

    /**
     * Setup:
     *
     * An External folder with a Video of one person, with a name, which is rewritten with the same frames and a date.
     *
     * Assertions:
     *
     * The asset has the capture date and the length of the file, and one new Face of the same person.
     */
    val scene = TestVideos.person("woman-in-park.jpg", 2)
    val (dir, archive) = archiveOf("clip.mp4" -> Files.readAllBytes(TestVideos.clip(Seq(scene))))
    val asset = assetAt(archive, "clip.mp4")
    val before = faceOf(asset)
    people.updateName(personOf(before), "Carol")

    val dated =
      TestVideos.clip(Seq(TestVideos.person("woman-in-park.jpg", 2)), metadata = Map("creation_time" -> "2023-06-09T12:34:56Z"))
    written(dir, "clip.mp4", Files.readAllBytes(dated))
    scanAndSettle(archive)
    refreshed(dir, archive)

    now(asset).originalCreatedAt shouldBe Some(LocalDateTime.of(2023, 6, 9, 12, 34, 56))
    now(asset).originalCreatedAtSource shouldBe Some(CaptureDateSource.ContainerCreationTime)
    now(asset).durationMs shouldBe asset.durationMs
    val after = faceOf(asset)
    after.persistedId should not be before.persistedId
    (personOf(after).name, after.personId) shouldBe (Some("Carol"), before.personId)
  }

  test("Refreshing keeps a shifted capture date unless the shift was undone") {

    /**
     * Setup:
     *
     * An External folder with three pictures that have a capture date. The dates of two are shifted by an hour, and one of these
     * shifts is undone. All three files are then rewritten with another date.
     *
     * Assertions:
     *
     * Every asset is refreshed, with the checksum of the file as it is now. The shifted one keeps its shifted date, still marked
     * as shifted, and the others have the date of the file.
     */
    def dated(size: Int, date: String): Array[Byte] =
      pngWithTextChunk(IntegrationTestUtil.generateRandomImagBytesBgr(size), "Creation Time", s"Thu, $date 08:09:10 GMT")
    val names = List("shifted.png", "undone.png", "other.png")
    val (dir, archive) = archiveOf(names.zipWithIndex.map((name, n) => name -> dated(60 + n, "4 Jul 2024"))*)
    val assets @ List(shifted, undone, _) = names.map(assetAt(archive, _)): @unchecked
    val List(_, shift) = List(shifted, undone).map(asset => library.shiftDates(Set(asset.persistedId), minutes = 60)): @unchecked
    library.undoShift(shift) shouldBe Set(undone.persistedId)

    names.zipWithIndex.foreach((name, n) => written(dir, name, dated(60 + n, "11 Jul 2024")))
    refreshed(dir, archive)

    assets.map(now(_).checksum) shouldBe names.map(name => Sha256.hex(dir.resolve(name)))
    assets.map(now(_).originalCreatedAt.get.toString) shouldBe
      List("2024-07-04T09:09:10", "2024-07-11T08:09:10", "2024-07-11T08:09:10")
    now(shifted).originalCreatedAtSource shouldBe Some(CaptureDateSource.Shifted)
  }

  test("Refreshing preserves the saved Edit and recalculates its size for the new image") {

    /**
     * Setup:
     *
     * An External folder with a picture of which an Edit keeps the left half. Its file is rewritten with a picture of another
     * size that its metadata rotates by 90 degrees, then with a Video, and then with a still picture again.
     *
     * Assertions:
     *
     * The Edit is the same each time. Its size is half of the picture as shown, and it is rendered again. While the file is a
     * Video the asset shows the original, as an Edit of it cannot be rendered, and is like any Video: it has a length and its
     * Preview, and cannot be edited.
     */
    val (dir, archive) = archiveOf("photo.jpg" -> fixture("images/1.jpg"))
    val asset = assetAt(archive, "photo.jpg")
    edits.save(asset.persistedId, 0, leftHalf, admin)
    rendered(asset)
    val revision = now(asset).editRev

    written(dir, "photo.jpg", fixture("images/exif/orientation-6.jpg"))
    refreshed(dir, archive)
    rendered(asset)
    val turned = edits.get(asset.persistedId)
    (turned.recipe, turned.editVersion) shouldBe (leftHalf, 1)
    turned.upright shouldBe Some((now(asset).height, now(asset).width))
    (turned.width, turned.height) shouldBe (Some(Math.round(now(asset).height / 2.0).toInt), Some(now(asset).width))
    now(asset).editRev should be > revision

    written(dir, "photo.jpg", Files.readAllBytes(TestVideos.oneFace))
    refreshed(dir, archive)
    rendered(asset)
    (now(asset).assetType.mediaType, now(asset).editRev, now(asset).durationMs.isDefined) shouldBe ("video", 0, true)
    now(asset).perceptualHash shouldBe None
    edits.get(asset.persistedId).recipe shouldBe leftHalf

    written(dir, "photo.jpg", fixture("images/2.jpg"))
    refreshed(dir, archive)
    rendered(asset)
    now(asset).editRev should be > turned.rev
    edits.get(asset.persistedId).width shouldBe Some(Math.round(now(asset).width / 2.0).toInt)
  }

  test("Refreshing a raw file replaces its Camera picture and recalculates the size of its Edit") {

    /**
     * Setup:
     *
     * An External folder with a raw file, shot in portrait. It is rewritten with another raw file, and the database refuses the
     * last write of the first refresh. The file is then rewritten with a JPEG, of which an Edit keeps the left half, and finally
     * put back as it was at first.
     *
     * Assertions:
     *
     * After the refused refresh the store has only the Preview and the Camera picture of the first raw file, and after the next
     * one only those of the second. The JPEG has a Preview and no Camera picture. The first raw file gets both images again, and
     * the size of the Edit is calculated from its Camera picture as shown upright.
     */
    val List(first, second) = List(1400, 1500).map(width => TestRawFiles.portrait(TestRawFiles.jpeg(width, 900))): @unchecked
    val (dir, archive) = archiveOf("photo.rw2" -> first)
    val asset = assetAt(archive, "photo.rw2")
    def images = testContext.storedImages(asset.persistedId)
    images shouldBe imagesOf(Sha256.hex(first))

    written(dir, "photo.rw2", second)
    readOnly(archive)
    val allow = refuse("UPDATE OF accepted_checksum", "external_file", fileAt(archive, "photo.rw2").persistedId)
    try scanAndSettle(archive)
    finally allow()
    memory(archive)("photo.rw2") shouldBe (State.Changed, 1)
    images shouldBe imagesOf(Sha256.hex(first))
    refreshed(dir, archive)
    images shouldBe imagesOf(Sha256.hex(second))

    val jpeg = fixture("images/1.jpg")
    written(dir, "photo.rw2", jpeg)
    refreshed(dir, archive)
    images shouldBe Set(previewOf(Sha256.hex(jpeg)))
    edits.save(asset.persistedId, 0, leftHalf, admin)
    rendered(asset)

    written(dir, "photo.rw2", first)
    refreshed(dir, archive)
    rendered(asset)
    images.filter(_.contains("-c")) shouldBe imagesOf(Sha256.hex(first))
    val edit = edits.get(asset.persistedId)
    (edit.width, edit.height) shouldBe (Some(450), Some(1400))
  }

  test("A file rewritten and put back during a backup keeps its Preview") {

    /**
     * Setup:
     *
     * An External folder with a picture. While the purge queue is held, as during a backup, the file is rewritten with another
     * picture, and then put back as it was. The assets are refreshed each time.
     *
     * Assertions:
     *
     * The first Preview stays after the first refresh, as the backup's copy of the database may name it. It is current again
     * after the second, and still there once the hold has ended.
     */
    val (first, second) = (fixture("images/3.png"), fixture("images/4.jpg"))
    val (dir, archive) = archiveOf("a.png" -> first)
    val asset = assetAt(archive, "a.png")
    val before = preview(asset)

    testApp.service.purgePipeline.holding {
      written(dir, "a.png", second)
      refreshed(dir, archive)
      now(asset).checksum should not be asset.checksum
      testContext.storedImages(asset.persistedId) should contain(previewOf(asset.checksum))

      written(dir, "a.png", first)
      refreshed(dir, archive)
      now(asset).checksum shouldBe asset.checksum
    }

    preview(asset) shouldBe before
  }

  test("An unsupported replacement leaves the asset intact and is reported until the file becomes supported") {

    /**
     * Setup:
     *
     * An External folder with four pictures. One file is truncated, one becomes a text, one has its metadata rewritten and can no
     * longer be read by the server, and the last stays as it is.
     *
     * Assertions:
     *
     * No asset or Preview is removed, refreshed or changed. The first two files are tried once, the third by three scans, each an
     * attempt, and none again until the file changes. Each is logged once at WARN when it is given up. The next scan's note names
     * them: the External folder is available.
     *
     * Edge cases:
     *
     * Once the files are as they were, or pictures again, the assets are like any other and the note is gone.
     */
    assume(posixPermissions)
    val names = List("cut.png", "text.png", "locked.png")
    val (dir, archive) = archiveOf(names.map(_ -> IntegrationTestUtil.generateRandomImagBytesBgr(60))*)
    val before = names.map(name => name -> assetAt(archive, name)).toMap
    val state = before.view.mapValues(asset => (ofFile(asset), preview(asset))).toMap
    val bytes = names.map(name => name -> Files.readAllBytes(dir.resolve(name))).toMap

    written(dir, "cut.png", bytes("cut.png").take(bytes("cut.png").length / 2))
    textFile(dir, "text.png")
    written(dir, "locked.png", retagged(bytes("locked.png"), "locked"))
    withPermissions("---------", dir.resolve("locked.png")) {
      val lines = LoggedLine.during(for (_ <- 1 to 6) scanAndSettle(archive))
      for ((name, attempts) <- List("cut.png" -> 1, "text.png" -> 1, "locked.png" -> C.MAX_ATTEMPTS)) withClue(s"$name: ") {
        lines.count(line => line.level == Level.WARN && line.message.contains(before(name).persistedId)) shouldBe attempts
        memory(archive)(name) shouldBe (State.Changed, C.MAX_ATTEMPTS)
        (ofFile(now(before(name))), preview(before(name))) shouldBe state(name)
        now(before(name)).isRecycled shouldBe false
      }
      statusOf(archive) shouldBe ExternalFolderStatus.Available
      stored(archive).scanNote shouldBe Some(C.ORIGINALS_GIVEN_UP.format(3, "cut.png"))
    }

    written(dir, "cut.png", bytes("cut.png"))
    written(dir, "text.png", retagged(bytes("text.png"), "once a text"))
    written(dir, "locked.png", retagged(bytes("locked.png"), "not locked"))
    refreshed(dir, archive)
    memory(archive).values.toSet shouldBe Set((State.Indexed, 0))
    now(before("cut.png")).checksum shouldBe before("cut.png").checksum
    for (name <- List("text.png", "locked.png")) now(before(name)).checksum shouldBe Sha256.hex(dir.resolve(name))
    scan(archive)
    stored(archive).scanNote shouldBe None
  }

  /**
   * The asset of the file at the path, which was rewritten and read by a scan, as the stages of a refresh hand it on: only its
   * completion is left. Its new Preview is stored
   */
  private def readyToComplete(archive: ExternalFolder, relPath: String): AssetWithData = {
    val (file, asset) = (fileAt(archive, relPath), assetAt(archive, relPath))
    val path = Path.of(archive.path).resolve(relPath)
    val source =
      new ImportOrigin.Source.External(
        archive.persistedId,
        archive.path,
        relPath,
        path,
        file.sizeBytes,
        Files.getLastModifiedTime(path))
    val described = testApp.service.intake.fileToAsset(asset.fileName, path)
    val (width, height, durationMs) = assets.getDimensionsAndDuration(described)
    val element = described.copy(
      asset = described.asset.keyedByContent.copy(id = asset.id, width = width, height = height, durationMs = durationMs),
      refresh = Some(AssetRefresh.OfExternalFile(source, keptFaces = None))
    )
    val measured = assets.measureImage(element.copy(detectedFaces = Some(testApp.service.faceRecognition.detect(element))))
    assets.addPreview(measured)
    measured
  }

  /** Hands on the transaction of the completion of a refresh ([[readyToComplete]]), for a test to run it in one of its own */
  private def completing(element: AssetWithData)(test: (() => Unit) => Unit): Unit = {
    val upright = Some(assets.uprightSize(element))
    testApp.service.faceRecognition.withImages(element.asset.persistedId, element.detectedFaces.get) {
      faces => test(() => testApp.service.externalAsset.recordRefresh(element, upright, Some(faces)): Unit)
    }
  }

  test("An interrupted refresh preserves the asset and allows a later scan to read the current file") {

    /**
     * Setup:
     *
     * An External folder with a portrait, which is rewritten with another one. The server stops once a scan has read the file, as
     * the new Preview is made, or as the refresh commits. Each time another instance then scans the directory.
     *
     * Assertions:
     *
     * Each time the asset, its Face and its Preview are as they were, though the store has the new Preview too. The file is then
     * put back as it was: the next scan finds nothing to refresh. Once it is rewritten again, the next scan refreshes the asset,
     * and the store has the new Preview alone.
     *
     * Edge cases:
     *
     * A refresh changes nothing if its file has meanwhile been found changed again, or its asset is marked for purging. An asset
     * refreshed back to the content it once had shows the Preview it had then.
     */
    val (dir, archive) = archiveOf("portrait.png" -> womanOnGrass)
    val asset = assetAt(archive, "portrait.png")
    def stateNow = (ofFile(now(asset)), people.getAllAssetFaces(asset.persistedId).map(_.persistedId), preview(asset))
    val before = stateNow
    val List(former, fresh) = List(womanOnGrass, smilingMan).map(content => previewOf(Sha256.hex(content))): @unchecked
    testContext.storedImages(asset.persistedId) shouldBe Set(former)

    written(dir, "portrait.png", smilingMan)
    readOnly(archive)
    val file = fileAt(archive, "portrait.png")
    (file.state, file.isSamePicture, file.newChecksum) shouldBe (State.Changed, Some(false), Some(Sha256.hex(smilingMan)))
    stateNow shouldBe before
    val element = readyToComplete(archive, "portrait.png")
    stateNow shouldBe before

    val faceFiles = testContext.faceFiles
    intercept[IllegalStateException](completing(element) {
      complete =>
        testApp.txManager.withTransaction {
          complete()
          throw new IllegalStateException("The commit fails")
        }
    })
    // As the stage does once it gives the refresh up
    testApp.service.faceRecognition.discardDetected(element)
    (stateNow, testContext.faceFiles) shouldBe (before, faceFiles)
    testContext.storedImages(asset.persistedId) shouldBe Set(former, fresh)

    written(dir, "portrait.png", womanOnGrass)
    refreshed(dir, archive)
    stateNow shouldBe before
    fileAt(archive, "portrait.png").state shouldBe State.Indexed

    written(dir, "portrait.png", smilingMan)
    readOnly(archive)
    val stale = readyToComplete(archive, "portrait.png")
    val unchanged = stateNow
    def mark(isRemoved: Boolean): Unit = testApp.txManager.withTransaction {
      update("UPDATE asset SET is_recycled = ?, is_purged = ? WHERE id = ?", isRemoved, isRemoved, asset.persistedId)
    }
    mark(isRemoved = true)
    intercept[FileChangedException](testApp.service.externalAsset.completeRefresh(stale))
    mark(isRemoved = false)
    Files.setLastModifiedTime(dir.resolve("portrait.png"), FileTime.fromMillis(1_600_000_000_000L))
    intercept[FileChangedException](testApp.service.externalAsset.completeRefresh(stale))
    scanAndSettle(archive)
    intercept[FileChangedException](testApp.service.externalAsset.completeRefresh(stale))
    stateNow shouldBe unchanged
    refreshed(dir, archive)
    stateNow._1("checksum") shouldBe Some(Sha256.hex(smilingMan))
    testContext.storedImages(asset.persistedId) shouldBe Set(fresh)

    written(dir, "portrait.png", womanOnGrass)
    refreshed(dir, archive)
    (now(asset).checksum, preview(asset)) shouldBe (asset.checksum, before._3)
    testContext.storedImages(asset.persistedId) shouldBe Set(former)
  }

  test("A failure on the last refresh write rolls back the entire refresh") {

    /**
     * Setup:
     *
     * An External folder with a portrait that is rewritten with another one. The database refuses the last write of the refresh,
     * that of the file's row.
     *
     * Assertions:
     *
     * The asset is as it was, with its Preview, its Face, the Face's image and its Person, and there is no other Person. The
     * store has the image of no other Face, and the Preview of no other content. Once the database takes the write, the next scan
     * refreshes the asset, and leaves only the new Preview and the new Face's image.
     */
    val (dir, archive) = archiveOf("portrait.png" -> womanOnGrass)
    val asset = assetAt(archive, "portrait.png")
    val (before, face) = ((ofFile(asset), preview(asset)), faceOf(asset))
    written(dir, "portrait.png", smilingMan)
    readOnly(archive)

    val allow = refuse("UPDATE OF accepted_checksum", "external_file", fileAt(archive, "portrait.png").persistedId)
    try {
      val refused = LoggedLine.during(scanAndSettle(archive))
      refused.count(_.message.contains("stays as it was for now")) shouldBe 1
      memory(archive)("portrait.png") shouldBe (State.Changed, 1)
    } finally allow()
    (ofFile(now(asset)), preview(asset)) shouldBe before
    (faceOf(asset).persistedId, people.getAll.map(_.id)) shouldBe (face.persistedId, List(face.personId))
    testContext.faceFiles shouldBe List(testContext.storedFaceImage(face.persistedId))
    testContext.storedImages(asset.persistedId) shouldBe Set(previewOf(asset.checksum))

    refreshed(dir, archive)
    now(asset).checksum shouldBe Sha256.hex(smilingMan)
    testContext.storedImages(asset.persistedId) shouldBe Set(previewOf(Sha256.hex(smilingMan)))
    eventually(testContext.faceFiles shouldBe List(testContext.storedFaceImage(faceOf(asset).persistedId)))
  }

  test("Discarding the images of a failed write keeps those that are current") {

    /**
     * Setup:
     *
     * An External asset that shows edited images of revision 1. The store also has the Preview and the Camera picture of its
     * content and of another content, and edited images of revision 2. A transaction that has the asset show those is held open
     * until a discard of all these images waits for it, as where a server that has lost the answer to a commit discards what it
     * wrote.
     *
     * Assertions:
     *
     * The Preview and the Camera picture of the asset's content and the images of revision 2 stay. The others are deleted.
     *
     * Edge cases:
     *
     * They stay while the asset is a Recoverable asset too. Images of an asset that the database does not have are all deleted.
     */
    val (_, archive) = archiveOf("picture.png" -> IntegrationTestUtil.generateRandomImagBytesBgr(60))
    val asset = assetAt(archive, "picture.png")
    val unedited = List(asset.fileKey, "0123456789abcdef").flatMap(AssetImage.uneditedAt)
    val images = unedited ++ List(1, 2).flatMap(AssetImage.editedAt)
    def addImages(id: String): Unit = images.foreach(testApp.service.fileStore.addImage(id, _, Array[Byte](1)))
    def show(rev: Int): Unit = assets.updateById(asset.persistedId, Map(FieldConst.Asset.EDIT_REV -> rev)): Unit
    val current = imagesOf(asset.checksum) ++ Set("preview-r2.webp", "display-r2.webp")
    addImages(asset.persistedId)
    show(1)

    contendOutside(show(2))(assets.discardImages(asset.persistedId, images))
    testContext.storedImages(asset.persistedId) shouldBe current

    testApp.service.externalAsset.removeExternalAssets(archive.persistedId)(Set(asset.persistedId))(_ => ()) shouldBe 1
    assets.discardImages(asset.persistedId, images)
    testContext.storedImages(asset.persistedId) shouldBe current

    val unknown = BaseDao.genId
    addImages(unknown)
    assets.discardImages(unknown, images)
    testContext.storedImages(unknown) shouldBe empty
  }

  test("A changed original stops retrying after three database refusals") {

    /**
     * Setup:
     *
     * An External folder with a picture that is rewritten with another one, which a scan has found changed. The database refuses
     * the write of the asset's row that a refresh makes, as it refuses a value that it cannot store.
     *
     * Assertions:
     *
     * Each of the next three scans tries the refresh and counts an attempt. The file is then given up: a further scan counts
     * nothing more, and its note names the file. The asset stays as it was.
     */
    val (dir, archive) = archiveOf("picture.png" -> IntegrationTestUtil.generateRandomImagBytesBgr(60))
    val asset = assetAt(archive, "picture.png")
    val before = ofFile(asset)
    written(dir, "picture.png", IntegrationTestUtil.generateRandomImagBytesBgr(70))
    scanAndSettle(archive)
    // Only a refresh writes the checksum of a live asset (`AssetDao.setOfFile`)
    val allow = refuse("UPDATE OF checksum", "asset", asset.persistedId)

    try {
      for (attempt <- 1 to C.MAX_ATTEMPTS) withClue(s"scan $attempt: ") {
        scanAndSettle(archive)
        memory(archive)("picture.png") shouldBe (State.Changed, attempt)
      }
      scanAndSettle(archive)
      memory(archive)("picture.png") shouldBe (State.Changed, C.MAX_ATTEMPTS)
      stored(archive).scanNote shouldBe Some(C.ORIGINAL_GIVEN_UP.format("picture.png"))
    } finally allow()
    ofFile(now(asset)) shouldBe before
  }

  test("An original replaced with a duplicate preserves its asset or follows its own content if available elsewhere") {

    /**
     * Setup:
     *
     * An External folder with six assets beside others, and an asset of the Library's own. Three files are overwritten with
     * copies: the first of the Library's own asset; the second of another file there, while an earlier scan found a copy of its
     * own first content; and the third of a file there that is itself rewritten at that moment. A fourth and a fifth swap their
     * contents.
     *
     * Assertions:
     *
     * The first asset stays as it was, with no hold, as only one asset can have a given content. The second has the copy as its
     * original and keeps its work. The third takes the content that the other one gave up. The fourth and the fifth have each
     * other's files and keep their work. The assets whose contents were copied are as they were.
     *
     * Edge cases:
     *
     * Once the Library's own asset is purged, its content is free, and the first asset is refreshed to it.
     */
    val contents = List.tabulate(6)(n => IntegrationTestUtil.generateRandomImagBytesBgr(70 + n))
    val names = List("a.png", "b.png", "c.png", "d.png", "e.png", "f.png")
    val (dir, archive) = archiveOf(names.zip(contents)*)
    val List(a, b, c, d, e, f) = names.map(assetAt(archive, _)): @unchecked
    List(b, c, d, e).foreach(workOn)
    val work = List(b, c, d, e).map(asset => workOf(asset.persistedId))
    val own = ownAsset(size = 100)
    written(dir, "copies/b.png", contents(1))
    scanTwice(archive)
    memory(archive)("copies/b.png")._1 shouldBe State.Duplicate

    written(dir, "a.png", assets.readOriginal(own)(_.readAllBytes()))
    written(dir, "b.png", Files.readAllBytes(dir.resolve("others/0.png")))
    written(dir, "c.png", contents(5))
    written(dir, "f.png", IntegrationTestUtil.generateRandomImagBytesBgr(90))
    written(dir, "d.png", contents(4))
    written(dir, "e.png", contents(3))
    for (_ <- 1 to 5) scanAndSettle(archive)

    statusOf(archive) shouldBe ExternalFolderStatus.Available
    (now(a).checksum, memory(archive)("a.png")._1) shouldBe (a.checksum, State.Changed)
    now(own).isRecycled shouldBe false
    val originals = originalsOf(archive)
    (originals(b.persistedId), originals(d.persistedId), originals(e.persistedId)) shouldBe
      ("copies/b.png", "e.png", "d.png")
    (now(b).checksum, now(d).checksum, now(e).checksum) shouldBe (b.checksum, d.checksum, e.checksum)
    List(b, c, d, e)
      .map(asset => workOf(asset.persistedId))
      .zip(work)
      .foreach((after, before) => after("albums") shouldBe before("albums"))
    List(b, d, e).map(asset => workOf(asset.persistedId)) shouldBe List(work(0), work(2), work(3))
    originals.keySet should contain(f.persistedId)
    val contentsNow = List(c, f).map(asset => now(asset).checksum).toSet
    contentsNow shouldBe Set("c.png", "f.png").map(name => Sha256.hex(dir.resolve(name)))

    library.recycleAssets(Set(own.persistedId)): Unit
    for (_ <- 1 to 2) scanAndSettle(archive)
    (now(a).checksum, originalsOf(archive)(a.persistedId)) shouldBe (own.checksum, "a.png")
  }

  test("When refreshed files have the same content, one asset gets the picture and renamed files keep their assets") {

    /**
     * Setup:
     *
     * An External folder with four pictures that have work done on them. One is rewritten with a new picture, and a copy of it is
     * put beside it under a name that sorts before it. Two are rewritten with the same new picture. And one is renamed, while
     * another picture takes its name.
     *
     * Assertions:
     *
     * The first asset has the new picture, and the copy is already in the Library. Of the two, the first asset has the new
     * picture and the other stays as it was, as its file is a copy. The asset of the renamed picture followed it, with its work,
     * and the picture that took its name is a new asset.
     *
     * Edge cases:
     *
     * Where the file is the same picture with other metadata, and its former version is beside it under a new name, as left by a
     * program that writes tags, the asset stays at its path.
     */
    val names = List("one.png", "two.png", "three.png", "renamed.png", "tagged.png")
    val contents = names.indices.map(n => IntegrationTestUtil.generateRandomImagBytesBgr(70 + n))
    val (dir, archive) = archiveOf(names.zip(contents)*)
    val List(one, two, three, renamed, tagged) = names.map(assetAt(archive, _)): @unchecked
    workOn(renamed)
    val work = workOf(renamed.persistedId)

    val List(n1, n2, n3) = List(80, 81, 82).map(IntegrationTestUtil.generateRandomImagBytesBgr(_)): @unchecked
    written(dir, "a copy of one.png", n1)
    written(dir, "one.png", n1)
    written(dir, "two.png", n2)
    written(dir, "three.png", n2)
    Files.move(dir.resolve("renamed.png"), dir.resolve("zz old.png"))
    written(dir, "renamed.png", n3)
    Files.move(dir.resolve("tagged.png"), dir.resolve("tagged.png_original"))
    written(dir, "tagged.png", retagged(contents(4), "tagged"))
    for (_ <- 1 to 6) scanAndSettle(archive)

    val originals = originalsOf(archive)
    originals(one.persistedId) shouldBe "one.png"
    now(one).checksum shouldBe Sha256.hex(n1)
    memory(archive)("a copy of one.png")._1 shouldBe State.Duplicate
    List(two, three).map(asset => originals(asset.persistedId)) shouldBe List("two.png", "three.png")
    List(two, three).map(now(_).checksum) should contain oneElementOf List(two, three).map(_.checksum)
    List(two, three).map(now(_).checksum) should contain(Sha256.hex(n2))
    originals(renamed.persistedId) shouldBe "zz old.png"
    (now(renamed).checksum, workOf(renamed.persistedId)) shouldBe (renamed.checksum, work)
    assetAt(archive, "renamed.png").checksum shouldBe Sha256.hex(n3)
    originals(tagged.persistedId) shouldBe "tagged.png"
    now(tagged).checksum shouldBe Sha256.hex(dir.resolve("tagged.png"))
  }

  test("A bulk metadata rewrite refreshes automatically, while replacing the pictures triggers a hold") {

    /**
     * Setup:
     *
     * An External folder of twelve images and a Video, with a removal limit of 5. All are rewritten with other metadata alone.
     * Then all are overwritten with other pictures of the same sizes, as if from another volume.
     *
     * Assertions:
     *
     * The first time the External folder is not on hold, and every asset is refreshed. The second time it is on a Removal hold of
     * all thirteen, and none is refreshed, however many scans there are: each asset is as it was, and the checksum it was made
     * from is remembered. One whose file has the same picture again is refreshed though the others are held.
     *
     * Once an Admin has accepted the files as they are, the assets are refreshed from them.
     */
    withSetting(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT, "5") {
      val dir = directory()
      val paths = (1 to 12).map(n => s"DCIM/$n.png")
      for ((path, n) <- paths.zipWithIndex) image(dir, path, size = 40 + n)
      written(dir, "DCIM/clip.mp4", Files.readAllBytes(TestVideos.clip(Seq(TestVideos.person("woman-in-park.jpg", 1)))))
      val archive = external(dir)
      scanTwice(archive) shouldBe ScanResult.Scanned(13)
      val all = originalsOf(archive)
      def contentsNow = all.keySet.map(id => all(id) -> assets.getById(id).checksum).toMap
      def onDisk = all.values.map(path => path -> Sha256.hex(dir.resolve(path))).toMap

      for (path <- paths) written(dir, path, retagged(Files.readAllBytes(dir.resolve(path)), s"tag of $path"))
      written(
        dir,
        "DCIM/clip.mp4",
        Files.readAllBytes(TestVideos.clip(Seq(TestVideos.person("woman-in-park.jpg", 1)), metadata = Map("comment" -> "a tag"))))
      val lines = LoggedLine.during(refreshed(dir, archive))
      lines.filter(_.message.contains("Removal hold")) shouldBe empty
      contentsNow shouldBe onDisk

      val before = contentsNow
      for ((path, n) <- paths.zipWithIndex) image(dir, path, size = 40 + n)
      written(dir, "DCIM/clip.mp4", Files.readAllBytes(TestVideos.clip(Seq(TestVideos.person("woman-on-grass.jpg", 1)))))
      for (_ <- 1 to 4) scanAndSettle(archive)
      statusOf(archive) shouldBe ExternalFolderStatus.OnHold
      contentsNow shouldBe before
      testContext.externalMemory(archive).flatMap(_.checksum).toSet shouldBe before.values.toSet
      val shown = externalFolders.removalHold(archive.persistedId).get
      (shown.assets, shown.otherFiles, shown.changed, shown.copies) shouldBe (0, 0, 13, 0)

      externalFolders.acceptChanges(archive.persistedId, shown.bound)
      scanAndSettle(archive)
      statusOf(archive) shouldBe ExternalFolderStatus.Available
      contentsNow shouldBe onDisk
      originalsOf(archive) shouldBe all
    }
  }

  test("Accepting changed files reports how many assets stay unchanged because their files are duplicates") {

    /**
     * Setup:
     *
     * An External folder of eight images with a removal limit of 4. Three are overwritten with other pictures, and two with
     * copies of assets of the Library's own.
     *
     * Assertions:
     *
     * The External folder is on a Removal hold of five that changed, two of them copies. Once an Admin has accepted them, the
     * three are refreshed, and the two stay as they were, as only one asset can have a given content. So do the Library's own
     * assets.
     */
    withSetting(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT, "4") {
      val dir = directory()
      for (n <- 1 to 8) image(dir, s"$n.png", size = 40 + n)
      val archive = external(dir)
      scanTwice(archive)
      val before = (1 to 5).map(n => assetAt(archive, s"$n.png"))
      val own = List(100, 101).map(ownAsset)
      for (n <- 1 to 3) image(dir, s"$n.png", size = 60 + n)
      for ((asset, n) <- own.zipWithIndex) written(dir, s"${n + 4}.png", assets.readOriginal(asset)(_.readAllBytes()))
      for (_ <- 1 to 3) scanAndSettle(archive)

      val shown = externalFolders.removalHold(archive.persistedId).get
      (shown.assets, shown.changed, shown.copies) shouldBe (0, 5, 2)
      before.foreach(asset => now(asset).checksum shouldBe asset.checksum)
      externalFolders.acceptChanges(archive.persistedId, shown.bound)
      scanTwice(archive)

      statusOf(archive) shouldBe ExternalFolderStatus.Available
      for ((asset, n) <- before.take(3).zipWithIndex)
        now(asset).checksum shouldBe Sha256.hex(dir.resolve(s"${n + 1}.png"))
      before.drop(3).map(now(_).checksum) shouldBe before.drop(3).map(_.checksum)
      own.foreach(asset => now(asset).isRecycled shouldBe false)
    }
  }

  test("An Edit renders only after the asset has been refreshed to match its current original") {

    /**
     * Setup:
     *
     * An External folder with a picture, whose file is rewritten with another one. An Edit of the asset is saved before a scan
     * finds that. The file is then put back as it was and scanned. Last, the file is rewritten again and the asset refreshed
     * while another Edit is rendered, between its reading of the original and its write. Only the renders that the test asks for
     * run.
     *
     * Assertions:
     *
     * The first render stores nothing, and leaves the Edit still to render. A scan that finds the original as it was has it
     * rendered. The render that the refresh overtook stores nothing either, and the next one is of the new picture: its edited
     * image has the new shape.
     */
    val renders = testApp.service.editRender
    val (dir, archive) = archiveOf("photo.png" -> portrait("woman-in-park", scale = 0.2))
    val asset = assetAt(archive, "photo.png")
    val path = dir.resolve("photo.png")
    val before = Files.readAllBytes(path)
    def isToRender = edits.status(asset.persistedId).renderedVersion.isEmpty
    def shape: (Int, Int) = {
      val image = IntegrationTestUtil.decodePreview(testContext.editedImage(asset.persistedId, Const.DataStore.DISPLAY))
      try (image.cols, image.rows)
      finally image.release()
    }

    renders.debounce = DurationInt(1).hour
    try {
      written(dir, "photo.png", IntegrationTestUtil.generateRandomImagBytesBgr(90))
      edits.save(asset.persistedId, 0, darker, admin)
      renders.render(asset.persistedId) shouldBe Outcome.Waiting
      (isToRender, now(asset).editRev) shouldBe (true, 0)

      written(dir, "photo.png", before)
      scanAndSettle(archive)
      renders.debounce = EditRenderService.DEBOUNCE
      scanAndSettle(archive)
      rendered(asset)
      (now(asset).checksum, now(asset).editRev, shape) shouldBe (asset.checksum, 1, (asset.width, asset.height))

      renders.debounce = DurationInt(1).hour
      edits.save(asset.persistedId, 1, darker.copy(contrast = 10), admin)
      renders.render(
        asset.persistedId,
        beforeWrite = () => {
          written(dir, "photo.png", IntegrationTestUtil.generateRandomImagBytesBgr(90))
          refreshed(dir, archive)
        }) shouldBe Outcome.Discarded
      (isToRender, now(asset).editRev) shouldBe (true, 1)
      renders.render(asset.persistedId) shouldBe Outcome.Rendered(2, 3)
      shape shouldBe (90, 90)
    } finally renders.debounce = EditRenderService.DEBOUNCE
  }

  test("An Edit of a raw file can be saved and rendered while the drive is away, but is never rendered from other content") {

    /**
     * Setup:
     *
     * An External folder with a raw file, shot in portrait. While the drive with the directory is away, an Edit that keeps the
     * left half is saved and rendered. With the drive back, another Edit is saved. As its render is about to read the Camera
     * picture, the file is rewritten and the asset refreshed. If that render reached its write, the test would first put the file
     * back, so that the asset would have its first content again. Only the renders that the test asks for run.
     *
     * Assertions:
     *
     * While the drive is away, the Edit is saved with the upright size and rendered. The render that finds the new Camera picture
     * waits and stores nothing. The next one is made from the new content and has its shape.
     */
    val renders = testApp.service.editRender
    val List(first, second) = List(1400, 1500).map(width => TestRawFiles.portrait(TestRawFiles.jpeg(width, 900))): @unchecked
    val (dir, archive) = archiveOf("photo.rw2" -> first)
    val asset = assetAt(archive, "photo.rw2")
    def replacedBy(content: Array[Byte]): Unit = {
      written(dir, "photo.rw2", content)
      refreshed(dir, archive)
    }
    def height: Int = {
      val image = IntegrationTestUtil.decodePreview(testContext.editedImage(asset.persistedId, Const.DataStore.DISPLAY))
      try image.rows
      finally image.release()
    }

    renders.debounce = DurationInt(1).hour
    try {
      val away = Files.move(dir, dir.resolveSibling(s"away-${UUID.randomUUID}"))
      try {
        edits.save(asset.persistedId, 0, leftHalf, admin).upright shouldBe Some((900, 1400))
        renders.render(asset.persistedId) shouldBe Outcome.Rendered(1, 1)
        height shouldBe 1400
      } finally Files.move(away, dir)

      edits.save(asset.persistedId, 1, leftHalf.copy(exposure = 1), admin)
      assets.beforeImageRead = _ => {
        assets.beforeImageRead = _ => ()
        replacedBy(second)
      }
      renders.render(asset.persistedId, beforeWrite = () => replacedBy(first)) shouldBe Outcome.Waiting
      (edits.status(asset.persistedId).renderedVersion, now(asset).editRev) shouldBe (None, 1)
      renders.render(asset.persistedId) should matchPattern { case Outcome.Rendered(2, _) => }
      height shouldBe 1500
    } finally {
      assets.beforeImageRead = _ => ()
      renders.debounce = EditRenderService.DEBOUNCE
    }
  }

  test("Rendering waits for an unavailable original while the asset retains the last rendered result") {

    /**
     * Setup:
     *
     * An External folder with a picture that has an Edit, rendered, and then another one, saved and not rendered when the server
     * stops. At the next start, which queues such Edits for rendering, the drive with the directory is away, or only the file is,
     * or the server may not read it. A scan later it is back as it was, and no file has changed.
     *
     * Assertions:
     *
     * Meanwhile the Edit is still to be rendered, and the asset keeps its edited images. The first scan that finds the original
     * has the Edit rendered, without another save.
     *
     * Edge cases:
     *
     * The scan in between requests no render where it has not found the file as it was. Where the file is there, the scan cannot
     * tell that the server may not read it, so it requests a render, and the Edit goes on waiting. That case needs POSIX
     * permissions and a server that is not root (`unreadableFiles`), and is left out elsewhere.
     */
    val renders = testApp.service.editRender
    val kinds = List("the drive is away", "the file is away") ++ Option.when(unreadableFiles)("the file may not be read")
    for (kind <- kinds) withClue(s"$kind: ") {
      // New content each time, as the Library has one asset for each
      val (dir, archive) = archiveOf("photo.png" -> retagged(portrait("woman-in-park", scale = 0.2), kind))
      val asset = assetAt(archive, "photo.png")
      val file = dir.resolve("photo.png")
      val (driveAway, fileAway) = (dir.resolveSibling(s"away-${UUID.randomUUID}"), directory().resolve("photo.png"))
      def setAway(isAway: Boolean): Unit = kind match {
        case "the drive is away" => if (isAway) Files.move(dir, driveAway): Unit else Files.move(driveAway, dir): Unit
        case "the file is away" => if (isAway) Files.move(file, fileAway): Unit else Files.move(fileAway, file): Unit
        case _ =>
          Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(if (isAway) "---------" else "rw-r--r--")): Unit
      }
      def shown = testContext.editedImage(asset.persistedId, Const.DataStore.PREVIEW).toSeq

      try {
        renders.debounce = DurationInt(50).millis
        edits.save(asset.persistedId, 0, darker, admin)
        rendered(asset)
        val before = shown
        renders.debounce = DurationInt(1).hour
        edits.save(asset.persistedId, 1, darker.copy(contrast = 10), admin)
        setAway(true)
        LoggedLine.capturing {
          lines =>
            def waits = lines().count(_.message == s"Edit of asset [${asset.persistedId}]: Waiting")
            renders.requeuePendingRenders()
            eventually(waits shouldBe 1)
            renders.debounce = DurationInt(50).millis
            scanAndSettle(archive)
            // Long enough for a render that the scan queues to have run
            Thread.sleep(500)
            waits shouldBe (if (kind == "the file may not be read") 2 else 1)
        }
        edits.status(asset.persistedId).renderedVersion shouldBe Some(1)
        (now(asset).editRev, shown) shouldBe (1, before)

        setAway(false)
        scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
        rendered(asset)
        now(asset).editRev shouldBe 2
        shown should not be before
      } finally renders.debounce = EditRenderService.DEBOUNCE
    }
  }

  test("A line break in a file name cannot start a new log line") {

    /**
     * Setup:
     *
     * An External folder with a directory and files whose names each have a line break followed by what looks like a log line.
     * The server can no longer read one of the files, which is rewritten, nor a new one. Then most files are gone, and an Admin
     * asks for their removal, where the unreadable one may be one of them.
     *
     * Assertions:
     *
     * No logged line has the line break. The failures are logged, with the names escaped. It needs a file the server may not
     * read: POSIX permissions and a server that is not root (`unreadableFiles`).
     */
    assume(unreadableFiles)
    val (dir, archive) = archiveOf("photo.png" -> portrait("woman-in-park", scale = 0.2))
    val forged = "a\n12:00:00 ERROR forged"
    val paths = (1 to 5).map(n => s"$forged/$n $forged.png")
    for ((path, n) <- paths.zipWithIndex) image(dir, path, size = 60 + n)
    scanTwice(archive) shouldBe ScanResult.Scanned(5)
    def mayNotRead(path: Path): Unit = Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("---------")): Unit

    val lines = LoggedLine.during {
      mayNotRead(image(dir, paths.head, size = 90))
      for (_ <- 1 to C.MAX_ATTEMPTS + 1) scanAndSettle(archive)
      // The same size as one that goes
      val twin = dir.resolve(s"$forged.png")
      Files.write(twin, Files.readAllBytes(dir.resolve(paths(1))))
      mayNotRead(twin)
      paths.drop(1).foreach(path => Files.delete(dir.resolve(path)))
      for (n <- 0 to 1) Files.delete(dir.resolve(s"others/$n.png"))
      for (_ <- 1 to 3) scanAndSettle(archive)
      statusOf(archive) shouldBe ExternalFolderStatus.OnHold
      val hold = externalFolders.removalHold(archive.persistedId).get
      externalFolders.removeGone(archive.persistedId, hold.bound).kept should be > 0
    }

    val named = lines.filter(_.message.contains("12:00:00 ERROR forged"))
    withClue(named.map(_.message).mkString("\n"))(named.filter(_.message.contains("\n")) shouldBe empty)
    for (said <- List("stays as it was for now", "stay on the Removal hold"))
      named.exists(_.message.contains(said)) shouldBe true
  }

  test("Scanning skips an asset whose refresh is already in progress") {

    /**
     * Setup:
     *
     * An External folder with a picture that is rewritten with another one and read by a scan. Its asset is put among those in
     * the refresh queue, and then taken out.
     *
     * Assertions:
     *
     * The scans meanwhile leave the asset as it is, and the one after that refreshes it.
     */
    val (dir, archive) = archiveOf("photo.png" -> IntegrationTestUtil.generateRandomImagBytesBgr(80))
    val asset = assetAt(archive, "photo.png")
    written(dir, "photo.png", IntegrationTestUtil.generateRandomImagBytesBgr(90))
    readOnly(archive)
    // Marked as in another External folder, so that this one counts as settled
    val source = readyToComplete(archive, "photo.png").external.get.copy(externalFolderId = "another")
    val inFlight = testContext.externalInFlight()
    inFlight.put(asset.persistedId, source)
    try {
      for (_ <- 1 to 2) scanAndSettle(archive)
      now(asset).checksum shouldBe asset.checksum
    } finally inFlight.remove(asset.persistedId)
    scanAndSettle(archive)
    now(asset).checksum shouldBe Sha256.hex(dir.resolve("photo.png"))
  }

  test("A refresh's Background task ends despite dropped or passed-over files") {

    /**
     * Setup:
     *
     * An External folder with three pictures, each rewritten and read by a scan: two have new metadata and one is truncated. The
     * asset of one of the two is marked as queued. A listener collects the reports of the Library's refreshing tasks, and the
     * External folder is scanned once more.
     *
     * Assertions:
     *
     * The three are reported as one task of class `external_folder`, labelled with the External folder's name, which ends as
     * finished with three of three assets done.
     *
     * Edge cases:
     *
     * Only the asset of the other file with new metadata is refreshed. The refresh queue drops the truncated file, and the asset
     * marked as queued never enters it: both count as done.
     */
    val names = List("tagged.png", "cut.png", "queued.png")
    val (dir, archive) = archiveOf(names.map(_ -> IntegrationTestUtil.generateRandomImagBytesBgr(60))*)
    val bytes = names.map(name => name -> Files.readAllBytes(dir.resolve(name))).toMap
    written(dir, "tagged.png", retagged(bytes("tagged.png"), "tagged"))
    written(dir, "cut.png", bytes("cut.png").take(bytes("cut.png").length / 2))
    written(dir, "queued.png", retagged(bytes("queued.png"), "queued"))
    readOnly(archive)
    // Marked as in another External folder, so that this one counts as settled
    val source = readyToComplete(archive, "queued.png").external.get.copy(externalFolderId = "another")
    val inFlight = testContext.externalInFlight()
    val reports = reportsOf(TaskPhase.Refreshing)

    val queued = assetAt(archive, "queued.png").persistedId
    inFlight.put(queued, source)
    try scanAndSettle(archive)
    finally inFlight.remove(queued)

    eventually(reports().lastOption.map(_.state) shouldBe Some(TaskState.Finished))
    val last = reports().last
    reports().map(report => (report.id, report.taskClass, report.label)).distinct shouldBe
      List((last.id, TaskClass.ExternalFolder, Some(testApp.service.folder.getById(archive.folderId).name)))
    (last.done, last.total) shouldBe (3, Some(3))
    names.map(memory(archive)) shouldBe List((State.Indexed, 0), (State.Changed, C.MAX_ATTEMPTS), (State.Changed, 0))
  }

  test("Pausing an External folder prevents refreshes from starting or committing") {

    /**
     * Setup:
     *
     * An External folder with a portrait that is rewritten with another one. It is paused as the refresh is about to complete,
     * and while the asset is in the refresh queue.
     *
     * Assertions:
     *
     * The asset is as it was each time and no attempt is counted, and the Preview that was made for it is gone from the store.
     * Once the External folder is resumed the next scan refreshes it.
     */
    val (dir, archive) = archiveOf("portrait.png" -> womanOnGrass)
    val asset = assetAt(archive, "portrait.png")
    written(dir, "portrait.png", smilingMan)
    readOnly(archive)
    val element = readyToComplete(archive, "portrait.png")

    externalFolders.pause(archive.persistedId)
    intercept[ExternalFolderClosedException](testApp.service.externalAsset.completeRefresh(element))
    testContext.storedImages(asset.persistedId) should have size 2
    val context = PipelineContext(RequestContext.getRepository, Some(admin), Permissions.all)
    Await.result(testApp.service.refreshPipeline.addToQueue((element, context)), 10.seconds)
    eventually(testContext.storedImages(asset.persistedId) shouldBe Set(previewOf(asset.checksum)))
    scan(archive) shouldBe a[ScanResult.Blocked]
    now(asset).checksum shouldBe asset.checksum
    externalFolders.resume(archive.persistedId)
    memory(archive)("portrait.png") shouldBe (State.Changed, 0)
    refreshed(dir, archive)
    now(asset).checksum shouldBe Sha256.hex(smilingMan)
  }

  test("Editing the path cancels a refresh from the old directory and uses the file at the new path") {

    /**
     * Setup:
     *
     * An External folder with a portrait that is rewritten with another one. Its path is edited to a copy of its directory that
     * has the portrait as it was, with a time of its own, as the refresh is about to complete.
     *
     * Assertions:
     *
     * The refresh is dropped, as the path was changed. The asset keeps its checksum, Preview and Face, also after the scans of
     * the new directory, which recognize its file as the unchanged original and prove the path.
     */
    val (dir, archive) = archiveOf("portrait.png" -> womanOnGrass)
    val asset = assetAt(archive, "portrait.png")
    val (face, former) = (faceOf(asset), preview(asset))
    val copy = directory("copy")
    FileUtils.copyDirectory(dir.toFile, copy.toFile)
    Files.setLastModifiedTime(copy.resolve("portrait.png"), FileTime.fromMillis(1_000_000_000_000L))
    written(dir, "portrait.png", smilingMan)
    readOnly(archive)
    val element = readyToComplete(archive, "portrait.png")
    editTo(archive, copy)

    intercept[ExternalFolderClosedException](
      testApp.service.externalAsset.completeRefresh(element)).getMessage shouldBe E.EXTERNAL_FOLDER_MOVED
    def isAsItWas(): Unit = (now(asset).checksum, preview(asset), faceOf(asset).id) shouldBe (asset.checksum, former, face.id)
    isAsItWas()
    scanTwice(archive)
    isAsItWas()
    memory(archive)("portrait.png") shouldBe (State.Indexed, 0)
    stored(archive).isPathUnproven shouldBe false
  }

  test("Deleting an External folder cancels an in-progress refresh and leaves no stored asset files") {

    /**
     * Setup:
     *
     * An External folder with a portrait that is rewritten with another one. As the asset is about to enter the refresh queue,
     * with the new Preview made, the External folder is removed. Then an Admin purges it now.
     *
     * Assertions:
     *
     * The refresh is dropped: the asset is a Recoverable asset with its former content. Once the purge is done there is no row of
     * the asset, and no file of it in the store, neither its Preview nor the one made by the refresh.
     */
    val (dir, archive) = archiveOf("portrait.png" -> womanOnGrass)
    val asset = assetAt(archive, "portrait.png")
    written(dir, "portrait.png", smilingMan)
    readOnly(archive)
    val element = readyToComplete(archive, "portrait.png")
    def inTheStore = testContext.storedImages(asset.persistedId)
    inTheStore should have size 2
    val all = originalsOf(archive).keySet

    externalFolders.remove(archive.persistedId) shouldBe all.size
    val context = PipelineContext(RequestContext.getRepository, Some(admin), Permissions.all)
    Await.result(testApp.service.refreshPipeline.addToQueue((element, context)), 10.seconds)
    allAssets.find(_.id == asset.id).map(_.checksum) shouldBe Some(asset.checksum)
    recoverable shouldBe all
    confirmedPurge(PurgeNowTarget.Deleted(archive.persistedId)) shouldBe all
    eventually {
      inTheStore shouldBe empty
      allAssets shouldBe empty
      testApp.txManager.asReadOnly(testApp.DAO.externalFolder.removed()) shouldBe empty
    }
  }

  test("Refresh serializes with Edit saves, Face corrections, recycling and External folder removal") {

    /**
     * Setup:
     *
     * On PostgreSQL, an External folder with a portrait of a person who has a name and is on an asset of the Library's own too.
     * The file is rewritten with a portrait of theirs at another size, and the refresh is ready to complete. Its transaction is
     * held open by one other operation or holds it up: the save of an Edit, a Face of the asset that is given to somebody else,
     * the recycle of the Library's own asset, or the removal of the External folder with its assets.
     *
     * Assertions:
     *
     * Both go through in either order, with no deadlock, or the refresh finds the asset gone and changes nothing.
     *
     *   - The Edit is of the new picture: its size is that of the Edit on it, and it is not rendered from the old one.
     *   - The asset has one Face. It is of the person it was given to where that came first. Where the refresh did, the Face that
     *     was to be given away is gone, and the correction says so.
     *   - The person is left with one asset, the External one.
     *   - Once the deleted External folder is purged now, no asset and no Face is left, nor any memory of the file.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    for (kind <- List("edit", "correction", "recycle", "removal"); isRefreshFirst <- List(true, false))
      withClue(s"$kind, refresh first: $isRefreshFirst: ") {
        // A new Library, where nobody has a Face from another round
        switchContextRepo(addLibrary())
        val (dir, archive) = archiveOf("portrait.png" -> womanOnGrass)
        val asset = assetAt(archive, "portrait.png")
        val former = faceOf(asset)
        val alice = people.updateName(personOf(former), s"Alice ${UUID.randomUUID}")
        val own = testContext.persistAsset(repository = Some(RequestContext.getRepository), user = Some(admin))
        testContext.addTestFace(people.getById(alice.persistedId), own, TestContext.unitVector(1)): Unit
        written(dir, "portrait.png", portrait("woman-on-grass", scale = 0.4))
        readOnly(archive)
        val element = readyToComplete(archive, "portrait.png")
        var (refreshDropped, correctionRefused) = (false, false)

        def refresh(complete: () => Unit): Unit =
          try complete()
          catch { case _: FileChangedException | _: ExternalFolderClosedException => refreshDropped = true }
        def other(): Unit = kind match {
          case "edit" => edits.save(asset.persistedId, 0, leftHalf, admin): Unit
          case "correction" =>
            try people.moveFace(former.persistedId, FaceTarget.Named("Gemma")): Unit
            catch { case _: NotFoundException => correctionRefused = true }
          case "recycle" => library.recycleAssets(Set(own.persistedId)).recycled shouldBe Set(own.persistedId)
          case _ => externalFolders.remove(archive.persistedId) should be > 0
        }
        // A refused correction ends its transaction, so as the second operation it runs in its own
        completing(element) {
          complete => if (isRefreshFirst) contend(refresh(complete), other()) else contend(other(), refresh(complete))
        }

        if (kind == "removal") {
          refreshDropped shouldBe !isRefreshFirst
          confirmedPurge(PurgeNowTarget.Deleted(archive.persistedId)) should contain(asset.persistedId)
          eventually(Try(now(asset)).isFailure shouldBe true)
          eventually(testContext.externalMemory(archive) shouldBe empty)
        } else {
          refreshDropped shouldBe false
          now(asset).checksum shouldBe element.asset.checksum
          val owner = personOf(faceOf(asset))
          kind match {
            case "edit" =>
              edits.get(asset.persistedId).width shouldBe Some(Math.round(element.asset.width / 2.0).toInt)
              editRow(asset)("height") shouldBe element.asset.height
              rendered(asset)
              now(asset).editRev should be > 0
            case "correction" =>
              correctionRefused shouldBe isRefreshFirst
              owner.name shouldBe Some(if (isRefreshFirst) alice.name.get else "Gemma")
            case _ => (owner.persistedId, people.getById(alice.persistedId).numOfFaces) shouldBe (alice.persistedId, 1)
          }
        }
      }
  }
}
