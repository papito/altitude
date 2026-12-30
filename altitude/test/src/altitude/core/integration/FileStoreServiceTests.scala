package altitude.core.integration

import altitude.test.TestContext
import java.nio.file.Files
import java.nio.file.Path
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.util.Random
import scala.util.Try
import scala.util.Using

import altitude.core.Altitude
import altitude.core.NotFoundException
import altitude.core.StorageException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.AssetType
import altitude.core.models.AssetWithData
import altitude.core.models.Face
import altitude.core.service.filestore.FileStoreService

/** What holds for every file store. The suite of each names its `store`. */
trait FileStoreCases extends IntegrationTestCore {
  protected def store: FileStoreService

  /** Runs the test with a store of the same kind that takes no original */
  protected def withFailingStore(test: FileStoreService => Unit): Unit

  /**
   * Runs the test with a store of the same kind and with the same files that cannot delete the asset's unedited Preview, nor an
   * image of the Face
   */
  protected def withFailingDeletes(assetId: String, faceId: String)(test: FileStoreService => Unit): Unit

  test("A stored original reads back whole and by range, and a missing one is not found") {

    /**
     * Setup:
     *
     * A staged file of 100,000 random bytes, added to the store as the original of an asset.
     *
     * Assertions:
     *
     * The original has the file's size. A stream of the whole of it, of its first bytes, of some in the middle and of its last
     * gives exactly those bytes. An asset the store has no original of is a `NotFoundException`.
     *
     * Edge cases:
     *
     * A stream of no bytes is empty.
     */
    val bytes = Random.nextBytes(100000)
    val asset = testContext.makeAsset().copy(id = Some(BaseDao.genId))
    store.addAsset(AssetWithData(asset, testApp.service.staging.stage(bytes)))

    Using.resource(store.openOriginal(asset)) {
      original =>
        original.size shouldBe bytes.length
        for ((start, length) <- List((0, bytes.length), (0, 10), (12345, 54321), (bytes.length - 10, 10), (5, 0)))
          withClue(s"$length bytes from $start: ") {
            Using.resource(original.stream(start, length))(_.readAllBytes()) shouldBe bytes.slice(start, start + length)
          }
    }
    intercept[NotFoundException](store.openOriginal(asset.copy(id = Some(BaseDao.genId))))
  }

  test("An original is stored under its asset's ID with the extension of its media type, whatever its file is called") {

    /**
     * Setup:
     *
     * An asset whose media type is JPEG and whose file is called "photo.png", with an original in the store. The asset is then
     * renamed, and at last purged.
     *
     * Assertions:
     *
     * The original's name is the asset's ID and ".jpg", before the rename and after it, and the renamed asset's original opens.
     * The purge leaves no original.
     */
    val jpeg = testContext.makeAsset(filename = "photo.png").copy(assetType = AssetType("image", "jpeg", "image/jpeg"))
    val asset = testContext.insertAsset(jpeg)
    val id = asset.persistedId
    store.addAsset(AssetWithData(asset, testApp.service.staging.stage(Array[Byte](1, 2, 3))))
    store.namesOf(id, "files") shouldBe List(s"$id.jpg")

    testApp.service.asset.rename(id, "beach.tiff"): Unit
    storedBytes(testApp.service.asset.getById(id)) shouldBe Seq[Byte](1, 2, 3)
    store.namesOf(id, "files") shouldBe List(s"$id.jpg")

    store.purgeAssetById(id)
    store.namesOf(id, "files") shouldBe empty
  }

  test("The file store accepts staged files and leaves files from other locations untouched") {

    /**
     * Setup:
     *
     * A staged file, a file in a subdirectory of staging, a file where the server's disk has the original of another asset, and a
     * file outside the data directory but on the same drive, since Windows has no relative paths between drives.
     *
     * Assertions:
     *
     * The store refuses the outside file (by its direct path or through staging), the other asset's original, and the file in the
     * staging subdirectory. Each file is unchanged, and nothing is stored. The staged file is added, and is gone from staging.
     *
     * Edge cases:
     *
     * Staging does not discard the refused files either: it deletes only staged files.
     */
    val staging = testApp.service.staging
    val staged = staging.stage(Array[Byte](1, 2, 3))
    val besideData = Path.of(testApp.dataPath).toAbsolutePath.getParent
    val outside = Files.write(Files.createTempDirectory(besideData, "altitude-outside").resolve("photo.png"), Array[Byte](4, 5))
    val kept = testContext.storedFile(testContext.makeAsset().copy(id = Some(BaseDao.genId)))
    Files.write(Files.createDirectories(kept.getParent).resolve(kept.getFileName), Array[Byte](7))
    val below = Files.write(Files.createDirectories(staging.dir.resolve("below")).resolve("photo.png"), Array[Byte](6))
    val throughStaging = staging.dir.resolve(staging.dir.toAbsolutePath.relativize(outside.toAbsolutePath))
    val asset = testContext.makeAsset().copy(id = Some(BaseDao.genId))

    try {
      for (path <- List(outside, throughStaging, kept, below)) withClue(s"$path: ") {
        val before = Files.readAllBytes(path).toSeq
        intercept[StorageException](store.addAsset(AssetWithData(asset, path)))
        staging.discard(path)
        Files.readAllBytes(path).toSeq shouldBe before
        intercept[NotFoundException](store.openOriginal(asset))
      }

      store.addAsset(AssetWithData(asset, staged))
      storedBytes(asset) shouldBe Seq[Byte](1, 2, 3)
      Files.exists(staged) shouldBe false
    } finally {
      FileUtils.deleteDirectory(outside.getParent.toFile)
      FileUtils.deleteDirectory(below.getParent.toFile)
    }
  }

  test("A staged file stays in staging until the store has it") {

    /**
     * Setup:
     *
     * A staged file, added to a store that takes no original, and then to one that does.
     *
     * Assertions:
     *
     * The first add fails with a `StorageException`: the staged file is as it was, and the store has no original of the asset.
     * The second add stores the same file, which is then gone from staging.
     */
    val asset = testContext.makeAsset().copy(id = Some(BaseDao.genId))
    val staged = testApp.service.staging.stage(Array[Byte](1, 2, 3))

    withFailingStore(failing => intercept[StorageException](failing.addAsset(AssetWithData(asset, staged))): Unit)
    Files.readAllBytes(staged).toSeq shouldBe Seq[Byte](1, 2, 3)
    intercept[NotFoundException](store.openOriginal(asset))

    store.addAsset(AssetWithData(asset, staged))
    storedBytes(asset) shouldBe Seq[Byte](1, 2, 3)
    Files.exists(staged) shouldBe false
  }

  test("Versions of an asset's images are kept apart, listed and purged together") {

    /**
     * Setup:
     *
     * An asset with an original, an unedited Preview and Camera picture, another pair named by a content key, the edited images
     * of two revisions, and another asset with a Preview.
     *
     * Assertions:
     *
     * Each version reads back as it was written, and is listed by its name in its directory. One written again has the new bytes.
     * One that is deleted is not found, and the others stay. The purge leaves nothing of the asset, and all of the other.
     *
     * Edge cases:
     *
     * An asset that the store has nothing of has no names, and can be purged.
     */
    val List(id, other) = List.fill(2)(BaseDao.genId): @unchecked
    val asset = testContext.makeAsset().copy(id = Some(id))
    val unedited = List(None, Some("0123456789abcdef")).flatMap(AssetImage.uneditedAt)
    val images = unedited ++ List(1, 12).flatMap(AssetImage.editedAt)
    def read(image: AssetImage): Seq[Byte] = store.getImage(id, image).data.toSeq
    def names: Set[String] = Set("preview", "camera", "display").flatMap(store.namesOf(id, _))
    names shouldBe empty
    store.purgeAssetById(id)

    val original = testApp.service.staging.stage(Array[Byte](1))
    store.addAsset(AssetWithData(asset, original))
    store.addImage(other, images.head, Array[Byte](9))
    for ((image, n) <- images.zipWithIndex) store.addImage(id, image, Array[Byte](n.toByte, 2, 3))
    images.map(read) shouldBe images.indices.map(n => Seq[Byte](n.toByte, 2, 3))
    store.namesOf(id, "preview").toSet shouldBe
      Set(s"$id.webp", s"$id-c0123456789abcdef.webp", s"$id-r1.webp", s"$id-r12.webp")
    store.namesOf(id, "camera").toSet shouldBe Set(s"$id.jpg", s"$id-c0123456789abcdef.jpg")
    store.namesOf(id, "display").toSet shouldBe Set(s"$id-r1.webp", s"$id-r12.webp")

    store.addImage(id, images.head, Array[Byte](7))
    read(images.head) shouldBe Seq[Byte](7)
    for (_ <- 1 to 2) store.deleteImage(id, images.last)
    intercept[NotFoundException](read(images.last))
    names should have size 6

    store.purgeAssetById(id)
    names shouldBe empty
    intercept[NotFoundException](store.openOriginal(asset))
    store.getImage(other, images.head).data shouldBe Array[Byte](9)
  }

  test("A delete that fails is reported, and deleting files that are already gone succeeds") {

    /**
     * Setup:
     *
     * An asset with a Preview and a Face with its image, in a store that cannot delete them, and then in one that can.
     *
     * Assertions:
     *
     * Each of the three deletes fails with a `StorageException` at first. Once the store can delete, each succeeds, and nothing
     * of the asset or the Face is left.
     *
     * Edge cases:
     *
     * Each delete succeeds a second time, when there is nothing left to delete.
     */
    val id = BaseDao.genId
    val preview = AssetImage.Preview(None)
    val (detected, image) = TestContext.detection(TestContext.unitVector(1))
    val face = detected.copy(id = Some(BaseDao.genId))
    store.addImage(id, preview, Array[Byte](1))
    store.addFaces(List((face, image)))
    val deletes = List[(String, FileStoreService => Unit)](
      "deleteImage" -> (_.deleteImage(id, preview)),
      "purgeAssetById" -> (_.purgeAssetById(id)),
      "purgeFaceById" -> (_.purgeFaceById(face.persistedId))
    )

    withFailingDeletes(id, face.persistedId) {
      failing => for ((name, delete) <- deletes) withClue(s"$name: ")(intercept[StorageException](delete(failing)))
    }

    for (_ <- 1 to 2; (_, delete) <- deletes) delete(store)
    store.namesOf(id, preview.kind) shouldBe empty
    intercept[NotFoundException](store.getDisplayFaceById(face.persistedId))
  }

  test("A write or a delete is refused while a transaction is open, and runs once it has committed") {

    /**
     * Setup:
     *
     * An asset with an original and a Preview, and a Face with its image. For another asset and Face, a staged file, a Preview
     * and an image to add.
     *
     * Assertions:
     *
     * In a write transaction and in a read transaction each write and each delete is an `IllegalStateException`, and the store
     * has what it had. A read is allowed.
     *
     * Edge cases:
     *
     * As an after-commit action, registered in a nested transaction of a write that ran again after a deadlock, each of them
     * runs, once.
     */
    val List(old, added) = List.fill(2)(testContext.makeAsset().copy(id = Some(BaseDao.genId))): @unchecked
    val (face, image) = TestContext.detection(TestContext.unitVector(1))
    val List(oldFace, addedFace) = List.fill(2)(face.copy(id = Some(BaseDao.genId))): @unchecked
    val preview = AssetImage.Preview(None)
    val staged = testApp.service.staging.stage(Array[Byte](4))
    store.addAsset(AssetWithData(old, testApp.service.staging.stage(Array[Byte](1))))
    store.addImage(old.persistedId, preview, Array[Byte](2))
    store.addFaces(List((oldFace, image)))
    def has(asset: Asset, face: Face): List[Boolean] =
      List(
        () => store.openOriginal(asset).close(),
        () => store.getImage(asset.persistedId, preview): Unit,
        () => store.getDisplayFaceById(face.persistedId): Unit
      ).map(read => Try(read()).isSuccess)

    val changes = List[(String, () => Unit)](
      "addAsset" -> (() => store.addAsset(AssetWithData(added, staged))),
      "addImage" -> (() => store.addImage(added.persistedId, preview, Array[Byte](5))),
      "addFaces" -> (() => store.addFaces(List((addedFace, image)))),
      "deleteImage" -> (() => store.deleteImage(old.persistedId, preview)),
      "purgeAssetById" -> (() => store.purgeAssetById(old.persistedId)),
      "purgeFaceById" -> (() => store.purgeFaceById(oldFace.persistedId))
    )
    for ((name, change) <- changes) withClue(s"$name: ") {
      intercept[IllegalStateException](testApp.txManager.withTransaction(change()))
      intercept[IllegalStateException](testApp.txManager.asReadOnly(change()))
    }
    (has(old, oldFace), has(added, addedFace)) shouldBe (List(true, true, true), List(false, false, false))
    testApp.txManager.withTransaction(has(old, oldFace)) shouldBe List(true, true, true)

    var runs = 0
    testApp.txManager.withTransactionRetryingDeadlocks("A test write", attempts = 2) {
      runs += 1
      testApp.txManager.withTransaction(changes.foreach((_, change) => testApp.txManager.afterCommit(change())))
      if (runs == 1) throw deadlock
    }
    (has(old, oldFace), has(added, addedFace)) shouldBe (List(false, false, false), List(true, true, true))
  }

  private def storedBytes(asset: Asset): Seq[Byte] =
    Using.resource(store.openOriginal(asset)) {
      original => Using.resource(original.stream(0, original.size))(_.readAllBytes()).toSeq
    }
}

@DoNotDiscover class FileStoreServiceTests(override val testApp: Altitude) extends IntegrationTestCore with FileStoreCases {
  override protected def store: FileStoreService = testApp.service.fileStore

  override protected def withFailingStore(test: FileStoreService => Unit): Unit = {
    breakFileStore(testContext.repository)
    try test(store)
    finally restoreFileStore(testContext.repository)
  }

  override protected def withFailingDeletes(assetId: String, faceId: String)(test: FileStoreService => Unit): Unit =
    testContext.whileUndeletable(testContext.storedImage(assetId, AssetImage.Preview(None)), testContext.storedFaceImage(faceId))(
      test(store))

  test("A purge deletes all that it can and names what it leaves") {

    /**
     * Setup:
     *
     * An asset with an original, a Preview that cannot be deleted and the edited images of a revision, and a Face whose image
     * cannot be deleted.
     *
     * Assertions:
     *
     * The purge of each fails with a `StorageException` that names the file, which is all that is left of either.
     *
     * Edge cases:
     *
     * Where the directory of the originals cannot be listed, the purge fails too, and the Preview is deleted.
     */
    val id = BaseDao.genId
    val asset = testContext.makeAsset().copy(id = Some(id))
    val (detected, image) = TestContext.detection(TestContext.unitVector(1))
    val face = detected.copy(id = Some(BaseDao.genId))
    store.addAsset(AssetWithData(asset, testApp.service.staging.stage(Array[Byte](1))))
    for (image <- AssetImage.Preview(None) :: AssetImage.editedAt(1)) store.addImage(id, image, Array[Byte](2))
    store.addFaces(List((face, image)))
    val preview = testContext.storedImage(id, AssetImage.Preview(None))
    val faceImage = testContext.storedFaceImage(face.persistedId)

    testContext.whileUndeletable(preview, faceImage) {
      intercept[StorageException](store.purgeAssetById(id)).msg should include(preview.getFileName.toString)
      intercept[StorageException](store.purgeFaceById(face.persistedId)).msg should include(faceImage.getFileName.toString)
    }
    intercept[NotFoundException](store.openOriginal(asset))
    testContext.storedImages(id) shouldBe Set("preview.webp")
    testContext.faceFiles shouldBe List(faceImage)

    val originals = testContext.storedFile(asset).getParent
    Files.delete(originals)
    Files.createFile(originals)
    intercept[StorageException](store.purgeAssetById(id))
    testContext.storedImages(id) shouldBe empty
  }
}
