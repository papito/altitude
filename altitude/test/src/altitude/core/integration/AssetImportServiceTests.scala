package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.TestVideos
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.sql.SQLException
import java.time.LocalDateTime
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.jdk.CollectionConverters.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.ImporterUnavailableException
import altitude.core.StorageException
import altitude.core.UnsupportedMediaTypeException
import altitude.core.models.AccountSnapshot
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.AssetType
import altitude.core.models.AssetWithData
import altitude.core.models.CaptureDateSource
import altitude.core.models.Histogram
import altitude.core.models.SceneEmbedding
import altitude.core.models.SceneEmbeddings
import altitude.core.models.SceneModel
import altitude.core.util.ImageMeasurement
import altitude.core.util.ImageUtil
import altitude.core.util.SearchQuery

@DoNotDiscover class AssetImportServiceTests(override val testApp: Altitude) extends IntegrationTestCore with BurstFrames {
  import BurstFrames.*

  /** A synthetic unit vector of a Scene model's dimensions, whose values only float32 or wider stores exactly */
  private def unitVector(model: SceneModel, seed: Int): SceneEmbedding = {
    val raw = Array.tabulate(model.dimensions)(i => math.sin(seed + i.toDouble).toFloat)
    val norm = math.sqrt(raw.map(v => v.toDouble * v).sum).toFloat
    SceneEmbedding(IArray.unsafeFromArray(raw.map(_ / norm)))
  }

  /** The two embedding columns from a raw select, comparable by value (SQLite's BLOB bytes, PostgreSQL's vector text) */
  private def rawEmbeddingColumns(assetId: String): (Option[Any], Option[Any]) = {
    val row = testApp.txManager.asReadOnly {
      query("SELECT dinov2_embedding, siglip2_embedding FROM asset WHERE id = ?", assetId).head
    }
    def comparable(value: AnyRef): Option[Any] = Option(value).map {
      case bytes: Array[Byte] => bytes.toSeq
      case other => other.toString
    }
    (comparable(row("dinov2_embedding")), comparable(row("siglip2_embedding")))
  }

  test("Importing a duplicate is rejected and removes the staged copy") {

    /**
     * Setup:
     *
     * The same JPEG (images/2.jpg) imported twice.
     *
     * Assertions:
     *
     * The second import is rejected as a duplicate, and its staged copy is discarded instead of being left in staging.
     */
    val importAsset = IntegrationTestUtil.getImportAsset("images/2.jpg")
    testContext.addImportAsset(importAsset)

    intercept[DuplicateException] {
      testContext.addImportAsset(importAsset)
    }

    stagedFiles shouldBe empty
  }

  test("An import stages a copy of the file, then renames it into the store under the asset's ID") {

    /**
     * Setup:
     *
     * One JPEG (images/2.jpg) imported from its fixture path.
     *
     * Assertions:
     *
     * The source file is left where it was, staging ends up empty, and the file stored under the asset's ID is a byte-for-byte
     * copy of the source, of the size recorded on the asset.
     */
    val importAsset = IntegrationTestUtil.getImportAsset("images/2.jpg")
    val imported: Asset = testContext.addImportAsset(importAsset)

    Files.exists(importAsset.path) should be(true)
    stagedFiles shouldBe empty

    val stored = testContext.storedFile(imported)
    Files.size(stored) should equal(imported.sizeBytes)
    Files.readAllBytes(stored) should equal(importAsset.bytes)
  }

  test("Importing a Video stores its duration, display dimensions and Preview") {

    /**
     * Setup:
     *
     * A synthesized two-second MP4 (TestVideos.portrait): a 640x480 landscape encoding whose container says to display it as
     * portrait, the way a phone held upright records.
     *
     * Assertions:
     *
     * The clip imports as a video with its duration, its display size, a preview and a stored file of the recorded size, and
     * leaves nothing staged.
     *
     * Edge cases:
     *
     * The display rotation swaps the stored width and height relative to the encoded frame.
     */
    val imported = testContext.addImportAsset(IntegrationTestUtil.fileToImportAsset(TestVideos.portrait.toFile))
    imported.assetType.mediaType shouldBe "video"
    imported.assetType.mime should startWith("video/")

    val asset: Asset = testApp.service.asset.getById(imported.persistedId)
    asset.durationMs.value shouldBe 2000L +- 100
    asset.width shouldBe TestVideos.HEIGHT
    asset.height shouldBe TestVideos.WIDTH

    testApp.service.asset.getPreview(asset.persistedId).data.length should be > 0
    Files.size(testContext.storedFile(asset)) shouldBe asset.sizeBytes
    stagedFiles shouldBe empty
  }

  test("A Video's Date Taken uses its container's creation time as a UTC wall-clock value") {

    /**
     * Setup:
     *
     * A synthesized clip (TestVideos.dated) whose container records its creation time as the UTC instant 2023-06-09 12:34:56.
     *
     * Assertions:
     *
     * The capture time is that instant as a zoneless wall-clock time, sourced from the container creation time, on the imported
     * asset and when read back.
     */
    val imported = testContext.addImportAsset(IntegrationTestUtil.fileToImportAsset(TestVideos.dated.toFile))
    imported.originalCreatedAt shouldBe Some(LocalDateTime.of(2023, 6, 9, 12, 34, 56))
    imported.originalCreatedAtSource shouldBe Some(CaptureDateSource.ContainerCreationTime)
    testApp.service.asset.getById(imported.persistedId).originalCreatedAt shouldBe imported.originalCreatedAt
  }

  test("An unsupported audio file leaves nothing in staging") {

    /**
     * Setup:
     *
     * An MP3 file (audio/all.mp3) offered for import.
     *
     * Assertions:
     *
     * The import fails as an unsupported media type, and its staged copy is discarded.
     */
    intercept[UnsupportedMediaTypeException] {
      testContext.addImportAsset(IntegrationTestUtil.getImportAsset("audio/all.mp3"))
    }
    stagedFiles shouldBe empty
  }

  test("Clearing staging removes all staged files") {

    /**
     * Setup:
     *
     * Three bytes staged directly, without an import.
     *
     * Assertions:
     *
     * Staging holds the one file until it is cleared, and nothing after.
     */
    testApp.service.staging.stage(Array[Byte](1, 2, 3))
    stagedFiles should have size 1

    testApp.service.staging.clear()
    stagedFiles shouldBe empty
  }

  private def stagedFiles: List[Path] =
    val dir = testApp.service.staging.dir
    if Files.exists(dir) then Files.list(dir).toList.asScala.toList else Nil

  test("Importing an image stores its extracted metadata") {

    /**
     * Setup:
     *
     * A single JPEG carrying full camera EXIF (people/keanu1.jpg), run through the whole import pipeline.
     *
     * Assertions:
     *
     * The JPEG is detected as an image and keeps its type, checksum (the file's lowercase-hex SHA-256, as `sha256sum` prints it)
     * and size when read back. The extracted metadata has the JPEG directory, and every camera field of the public metadata is
     * filled in.
     */
    val importAsset = IntegrationTestUtil.getImportAsset("people/keanu1.jpg")
    val fileSha256 = IntegrationTestUtil.jdkSha256Hex(Files.readAllBytes(importAsset.path))

    val importedAsset: Asset = testContext.addImportAsset(importAsset)

    importedAsset.assetType.mediaType shouldBe "image"
    importedAsset.checksum shouldBe fileSha256

    val asset = testApp.service.asset.getById(importedAsset.persistedId): Asset
    asset.assetType should equal(importedAsset.assetType)
    asset.checksum shouldBe fileSha256
    asset.sizeBytes should not be 0

    asset.extractedMetadata.getFieldValues("JPEG").get("Image Height") should not be empty

    asset.publicMetadata.deviceModel should not be empty
    asset.publicMetadata.fNumber should not be empty
    asset.publicMetadata.focalLength should not be empty
    asset.publicMetadata.iso should not be empty
    asset.publicMetadata.exposureTime should not be empty
    asset.publicMetadata.dateTimeOriginal should not be empty
  }

  test("Importing a photo or a Video makes its Preview in both sizes") {

    /**
     * Setup:
     *
     * One small square JPEG (images/1.jpg), and a Video that is black at first and then shows a person, each imported.
     *
     * Assertions:
     *
     * Both sizes are WebP and fill their square boxes. The photo's have three channels: a square image leaves nothing of the box
     * transparent, so there is no alpha plane. The Video's have four, as its frames are wider than tall. Scaled down, the Large
     * Preview is the picture of the Preview, so both are of the same frame.
     */
    val photo = IntegrationTestUtil.getImportAsset("images/1.jpg")
    val video = IntegrationTestUtil.fileToImportAsset(TestVideos.blackLeader.toFile)
    for ((file, channels) <- List(photo -> 3, video -> 4)) withClue(s"${file.fileName}: ") {
      val id = testContext.addImportAsset(file).persistedId
      val sizes = List(
        AssetImage.Preview("") -> Const.AssetView.PREVIEW_BOX_PIXELS,
        AssetImage.LargePreview("") -> Const.AssetView.LARGE_PREVIEW_BOX_PIXELS)
      val List(small, large) = sizes.map {
        (kind, box) =>
          val preview = testApp.service.fileStore.getImage(id, kind)
          new String(preview.data.take(4), StandardCharsets.US_ASCII) shouldBe "RIFF"
          new String(preview.data.slice(8, 12), StandardCharsets.US_ASCII) shouldBe "WEBP"
          val image = IntegrationTestUtil.decodePreview(preview.data)
          (image.cols, image.rows, image.channels) shouldBe (box, box, channels)
          image
      }: @unchecked

      val scaled = new Mat()
      Imgproc.resize(large, scaled, small.size, 0, 0, Imgproc.INTER_AREA)
      Core.norm(small, scaled, Core.NORM_L1) / (small.total * channels) should be < 5.0
    }
  }

  test("A portrait image's Preview is centered with transparent padding") {

    /**
     * Setup:
     *
     * A 640 by 724 JPEG (images/2.jpg) imported; scaled to fit the 200-pixel box it is 177 wide, leaving 23 columns of border.
     *
     * Assertions:
     *
     * The preview has an alpha channel. The image fills the box's height and is centered horizontally with the odd column of the
     * border after it: columns 0 to 10 and 188 to 199 are transparent, columns 11 to 187 opaque.
     */
    val imported = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/2.jpg"))
    val image = IntegrationTestUtil.decodePreview(testApp.service.asset.getPreview(imported.persistedId).data)
    val box = Const.AssetView.PREVIEW_BOX_PIXELS
    (image.cols, image.rows, image.channels) shouldBe (box, box, 4)

    def alpha(row: Int, col: Int): Double = image.get(row, col)(3)
    (alpha(100, 0), alpha(100, 10), alpha(100, 11)) shouldBe (0.0, 0.0, 255.0)
    (alpha(100, 187), alpha(100, 188), alpha(100, 199)) shouldBe (255.0, 0.0, 0.0)
    (alpha(0, 100), alpha(199, 100)) shouldBe (255.0, 255.0)
  }

  test("An imported asset is owned by the importing account and keeps its importer record") {

    /**
     * Setup:
     *
     * A User, the context account, who imports one JPEG (images/1.jpg) into the common setup's Library.
     *
     * Assertions:
     *
     * The asset, as imported and as read back by a general read and by a search, is owned by the User and carries the User's
     * importer record: the account's ID, name, username and email.
     *
     * Edge cases:
     *
     * A hand-written update of the asset's owner to an ID that names no account is refused by the database, and the asset stays
     * the User's.
     */
    val importer = testContext.persistUser()
    switchContextUser(importer)
    val expected = AccountSnapshot(importer.persistedId, importer.name, importer.username, importer.email)

    val imported = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/1.jpg"))
    val read = testApp.service.asset.getById(imported.persistedId): Asset
    val searched = testApp.service.librarySearch
      .search(new SearchQuery(params = SearchQuery.TRIAGE_VIEW, rpp = 100))
      .records
      .find(_.id == imported.id)
      .get

    for (asset <- List(imported, read, searched)) {
      asset.ownerUserId shouldBe importer.persistedId
      asset.originalOwner shouldBe expected
    }

    an[SQLException] should be thrownBy testApp.txManager.withTransaction {
      update(
        "UPDATE asset SET owner_user_id = ? WHERE id = ? AND repository_id = ?",
        java.util.UUID.randomUUID.toString,
        imported.persistedId,
        testContext.repository.persistedId
      )
    }
    (testApp.service.asset.getById(imported.persistedId): Asset).ownerUserId shouldBe importer.persistedId
  }

  test("Import records use the account details at insert time and reject deleted or deactivated accounts") {

    /**
     * Setup:
     *
     * Three Users who each stage a JPEG, as an upload does before the pipeline takes it. Then, by hand-written SQL, the first is
     * renamed, the second deactivated and the third deleted, and each staged file is imported.
     *
     * Assertions:
     *
     * The first file's importer record has the account as stored now, with its new name. The second and third fail with
     * `ImporterUnavailableException` (deactivated, gone) and leave no asset.
     */
    val List(renamed, deactivated, deleted) = List.fill(3)(testContext.persistUser())
    def staged(account: altitude.core.models.User, file: String): AssetWithData = {
      switchContextUser(account)
      testContext.convImportAsset2dataAsset(IntegrationTestUtil.getImportAsset(file))
    }
    val stagedFiles = List(renamed -> "images/1.jpg", deactivated -> "images/2.jpg", deleted -> "images/4.jpg").map {
      (account, file) => account -> staged(account, file)
    }

    testApp.txManager.withTransaction {
      update("UPDATE account SET name = ? WHERE id = ?", "Renamed Importer", renamed.persistedId)
      update("UPDATE account SET is_active = ? WHERE id = ?", Boolean.box(false), deactivated.persistedId)
      update("DELETE FROM account WHERE id = ?", deleted.persistedId)
    }

    def importAs(account: altitude.core.models.User): Asset = {
      switchContextUser(account)
      testContext.addAsset(stagedFiles.find(_._1 == account).get._2)
    }
    val imported = importAs(renamed)
    imported.ownerUserId shouldBe renamed.persistedId
    imported.originalOwner shouldBe AccountSnapshot(renamed.persistedId, "Renamed Importer", renamed.username, renamed.email)

    intercept[ImporterUnavailableException](importAs(deactivated)).getMessage shouldBe Const.Msg.Err.IMPORTER_DEACTIVATED
    intercept[ImporterUnavailableException](importAs(deleted)).getMessage shouldBe Const.Msg.Err.IMPORTER_GONE
    testApp.txManager.asReadOnly {
      query("SELECT id FROM asset WHERE owner_user_id = ? OR owner_user_id = ?", deactivated.persistedId, deleted.persistedId)
    } shouldBe empty
  }

  test("Importing a still image stores its Image quality and perceptual hash, while Videos have neither") {

    /**
     * Setup:
     *
     * A photo with a face (people/woman-in-park.jpg) and a synthesized two-second MP4 (TestVideos.portrait), each run through the
     * whole import.
     *
     * Assertions:
     *
     * The photo reads back complete with the five metrics in range and the hash the import returned. The Video, which the
     * measurement stage passes through untouched, has neither. `ImportPipelineServiceTests` covers an animated GIF.
     */
    val photo = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("people/woman-in-park.jpg"))
    val stored: Asset = testApp.service.asset.getById(photo.persistedId)
    stored.isPipelineProcessed shouldBe true
    val quality = stored.imageQuality.value
    quality.score should ((be >= 0).and(be <= 100))
    quality.sharpness should be > 0.0
    quality.luminance should ((be > 0.0).and(be < 1.0))
    quality.clippedHighlights should ((be >= 0.0).and(be <= 1.0))
    quality.crushedShadows should ((be >= 0.0).and(be <= 1.0))
    // A dark photo: its crushed shadows outweigh its clipped highlights, which a swap of the two columns would reverse
    quality.crushedShadows should be > quality.clippedHighlights
    stored.perceptualHash.value shouldBe photo.perceptualHash.value

    val video = testContext.addImportAsset(IntegrationTestUtil.fileToImportAsset(TestVideos.portrait.toFile))
    val storedVideo: Asset = testApp.service.asset.getById(video.persistedId)
    storedVideo.imageQuality shouldBe None
    storedVideo.perceptualHash shouldBe None
  }

  test("Only a dedicated Histogram query reads the stored Histogram, and Videos have none") {

    /**
     * Setup:
     *
     * A photo (people/woman-on-grass.jpg) and a synthesized two-second MP4 (TestVideos.portrait), each run through the whole
     * import, and the photo's stored file decoded and measured again.
     *
     * Assertions:
     *
     * The Histogram query returns only the photo's, float32-exact to the one measured from its file. A read by ID and the
     * hand-written locking read of a library operation carry no Histogram, a bulky column no general read selects.
     *
     * Edge cases:
     *
     * With no IDs, nothing is read.
     */
    val photo = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("people/woman-on-grass.jpg"))
    val video = testContext.addImportAsset(IntegrationTestUtil.fileToImportAsset(TestVideos.portrait.toFile))

    val decoded = ImageUtil.matFromBytes(Files.readAllBytes(testContext.storedFile(photo)))
    val measured: Histogram =
      try ImageMeasurement.measure(decoded, Nil).histogram
      finally decoded.release()

    val histograms = testApp.txManager.asReadOnly {
      testApp.DAO.asset.getHistograms(Set(photo.persistedId, video.persistedId))
    }
    histograms shouldBe Map(photo.persistedId -> measured)

    testApp.service.asset.getById(photo.persistedId).histogram shouldBe None
    val locked = testApp.txManager.withTransaction(testApp.DAO.asset.getAssetsToMove(Set(photo.persistedId), isRecycled = None))
    locked.map(_.histogram) shouldBe List(None)

    testApp.txManager.asReadOnly(testApp.DAO.asset.getHistograms(Set.empty)) shouldBe empty
  }

  test("Completing a still image import stores a Scene embedding for each model") {

    /**
     * Setup:
     *
     * Two frames of the synthesized burst a second apart (BurstFrames), each run through the whole import with the real Scene
     * models on.
     *
     * Assertions:
     *
     * The first frame comes out of the import with a unit-norm embedding of each Scene model, of the model's dimensions. The
     * second frame's Sequence candidates, the one read that selects the embeddings, include the first with both exactly as the
     * import returned them.
     */
    withSceneModels {
      val first = importFrame(frame(0))
      val second = importFrame(frame(1), taken = Some(takenAt(1)))

      SceneModel.values.foreach {
        model =>
          val embedding = first.sceneEmbeddings.of(model).value
          embedding.values.length shouldBe model.dimensions
          embedding.similarity(embedding) shouldBe 1.0 +- 1e-4
      }

      val candidates = testApp.txManager.withTransaction(testApp.DAO.asset.getSequenceCandidates(second, gapMs = 3000)(_ => true))
      val candidate = candidates.kept.find(_.id == first.id).value
      candidate.sceneEmbeddings shouldBe first.sceneEmbeddings
    }
  }

  test("A still image's Scene embeddings round-trip at float32 precision after import") {

    /**
     * Setup:
     *
     * Two frames of the synthesized burst a second apart (BurstFrames). The first is completed again through `markAsCompleted`
     * with a synthetic unit vector for each Scene model, so the read-back is checked against known numbers.
     *
     * Assertions:
     *
     * The second frame's Sequence candidates include the first, with both vectors exactly as written and its metrics and hash
     * intact.
     */
    val first = importFrame(frame(0))
    val second = importFrame(frame(1), taken = Some(takenAt(1)))
    val dinov2 = unitVector(SceneModel.Dinov2, seed = 1)
    val siglip2 = unitVector(SceneModel.Siglip2, seed = 2)

    val stored: Asset = testApp.service.asset.getById(first.persistedId)
    testApp.service.asset.markAsCompleted(
      stored.copy(sceneEmbeddings = SceneEmbeddings(dinov2 = Some(dinov2), siglip2 = Some(siglip2))))

    val candidates = testApp.txManager.withTransaction(testApp.DAO.asset.getSequenceCandidates(second, gapMs = 3000)(_ => true))
    val candidate = candidates.kept.find(_.id == first.id).value
    candidate.sceneEmbeddings shouldBe SceneEmbeddings(dinov2 = Some(dinov2), siglip2 = Some(siglip2))
    candidate.imageQuality shouldBe stored.imageQuality
    candidate.perceptualHash shouldBe stored.perceptualHash
  }

  test("General asset reads omit Scene embeddings, and writes reject embeddings of the wrong size") {

    /**
     * Setup:
     *
     * A frame of the synthesized burst, completed again with a synthetic unit vector of each Scene model.
     *
     * Assertions:
     *
     * The columns hold the vectors, but a read by ID and the hand-written locking read of a library operation carry neither: the
     * embeddings are bulky columns no general read selects. Completing it again with a SigLIP 2 vector one value short is refused
     * on both engines, and the stored vectors stand.
     */
    val frameAsset = importFrame(frame(0))
    val stored: Asset = testApp.service.asset.getById(frameAsset.persistedId)
    testApp.service.asset.markAsCompleted(
      stored.copy(
        sceneEmbeddings = SceneEmbeddings(
          dinov2 = Some(unitVector(SceneModel.Dinov2, seed = 3)),
          siglip2 = Some(unitVector(SceneModel.Siglip2, seed = 4)))))

    val (dinov2Column, siglip2Column) = rawEmbeddingColumns(frameAsset.persistedId)
    dinov2Column should not be None
    siglip2Column should not be None

    testApp.service.asset.getById(frameAsset.persistedId).sceneEmbeddings shouldBe SceneEmbeddings()
    val locked =
      testApp.txManager.withTransaction(testApp.DAO.asset.getAssetsToMove(Set(frameAsset.persistedId), isRecycled = None))
    locked.map(_.sceneEmbeddings) shouldBe List(SceneEmbeddings())

    // The two models' dimensions are equal, so a vector of the other model's size would be accepted: this one matches neither
    val short = SceneEmbedding(unitVector(SceneModel.Siglip2, seed = 5).values.init)
    intercept[IllegalArgumentException] {
      testApp.service.asset.markAsCompleted(stored.copy(sceneEmbeddings = SceneEmbeddings(siglip2 = Some(short))))
    }
    rawEmbeddingColumns(frameAsset.persistedId) shouldBe (dinov2Column, siglip2Column)
  }

  test("A Video completes with no Scene embeddings") {

    /**
     * Setup:
     *
     * A synthesized two-second MP4 (TestVideos.portrait) run through the whole import with the real Scene models on.
     *
     * Assertions:
     *
     * Both embedding columns of its row are NULL, and the Video reads back with neither: no Scene model embeds a Video.
     */
    withSceneModels {
      val video = testContext.addImportAsset(IntegrationTestUtil.fileToImportAsset(TestVideos.portrait.toFile))
      testApp.service.asset.getById(video.persistedId).isPipelineProcessed shouldBe true

      rawEmbeddingColumns(video.persistedId) shouldBe (None, None)
      testApp.service.asset.getById(video.persistedId).sceneEmbeddings shouldBe SceneEmbeddings()
    }
  }

  test("Face sharpness is measured per Face, and image sharpness covers the whole frame") {

    /**
     * Setup:
     *
     * A portrait imported through the pipeline, its stored file decoded and measured again with no faces and with its stored
     * Faces, and a Video imported the same way.
     *
     * Assertions:
     *
     * The measurement ran before recognition stored the Faces, so each Face of the photo has its sharpness. The asset's sharpness
     * is the one measured with no faces, while its score is the one measured with them. The Faces of the Video have none.
     */
    val photo = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("people/woman-on-grass.jpg"))
    val stored: Asset = testApp.service.asset.getById(photo.persistedId)
    val faces = testApp.service.person.getAssetFaces(photo.persistedId)
    faces should not be empty
    all(faces.map(_.sharpness)) should not be None

    val decoded = ImageUtil.matFromBytes(Files.readAllBytes(testContext.storedFile(photo)))
    try
      stored.imageQuality.value.sharpness shouldBe ImageMeasurement.measure(decoded, Nil).quality.sharpness
      stored.imageQuality.value.score shouldBe ImageMeasurement.measure(decoded, faces).quality.score
    finally decoded.release()

    val video = testContext.addImportAsset(IntegrationTestUtil.fileToImportAsset(TestVideos.oneFace.toFile))
    val videoFaces = testApp.service.person.getAssetFaces(video.persistedId)
    videoFaces should not be empty
    all(videoFaces.map(_.sharpness)) shouldBe None
    all(videoFaces.map(_.eyeOpenness)) shouldBe None
  }

  test("Measurement fails when it cannot read the image file") {

    /**
     * Setup:
     *
     * A JPEG asset whose file is gone before it is measured.
     *
     * Assertions:
     *
     * The measurement throws, so the asset is not left permanently unmeasured.
     */
    val staged = testApp.service.staging.stage("an image".getBytes)
    val unreadable =
      AssetWithData(testContext.makeAsset().copy(assetType = AssetType("image", "jpeg", "image/jpeg")), staged)
    testApp.service.staging.discard(staged)

    an[IOException] should be thrownBy testApp.service.asset.measureImage(unreadable)
  }

  test("Comparing a file with an asset's picture fails when the store cannot read the asset's Preview") {

    /**
     * Setup:
     *
     * An imported Video, whose picture is told by its Preview, and the file it was made from. The stored Preview is then there
     * and cannot be read.
     *
     * Assertions:
     *
     * The file has the asset's picture. Once the Preview cannot be read, the comparison fails with a `StorageException`, rather
     * than answering that the file has another picture.
     */
    val clip = IntegrationTestUtil.fileToImportAsset(TestVideos.portrait.toFile)
    val video = testApp.service.asset.getById(testContext.addImportAsset(clip).persistedId)
    val file = AssetWithData(video, clip.path)
    testApp.service.asset.hasPictureOf(video, file) shouldBe true

    testContext.makeUnreadable(testContext.storedImage(video.persistedId, AssetImage.Preview("")))
    intercept[StorageException](testApp.service.asset.hasPictureOf(video, file))
  }

  test("An image that cannot be decoded is imported without measurements") {

    /**
     * Setup:
     *
     * Bytes no image decoder accepts, staged under a JPEG asset and handed to the measurement.
     *
     * Assertions:
     *
     * The measurement does not throw: the asset comes back as it was, with no Image quality and no hash.
     */
    val undecodable = AssetWithData(
      testContext.makeAsset().copy(assetType = AssetType("image", "jpeg", "image/jpeg")),
      testApp.service.staging.stage("not an image".getBytes))

    val measured = testApp.service.asset.measureImage(undecodable)
    measured shouldBe undecodable
    measured.asset.imageQuality shouldBe None
    measured.asset.perceptualHash shouldBe None
  }
}
