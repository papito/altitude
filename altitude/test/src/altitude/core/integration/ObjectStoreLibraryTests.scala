package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.TestObjectStore
import java.nio.file.Files
import java.nio.file.Path
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.jdk.CollectionConverters.*
import scala.util.Using

import altitude.core.Altitude
import altitude.core.ObjectStoreException
import altitude.core.ObjectStoreException.Reason
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AssetImage
import altitude.core.models.EditRecipe
import altitude.core.service.EditRenderService.Outcome

/** A Library on an Object store, beside one on the server's disk */
@DoNotDiscover class ObjectStoreLibraryTests(override val testApp: Altitude) extends OnObjectStore {

  /** Every file in the data directory, but for those of the database */
  private def filesOnDisk: List[Path] =
    Using.resource(Files.walk(Path.of(testApp.dataPath))) {
      _.iterator.asScala
        .filter(file => Files.isRegularFile(file) && !testApp.sqliteDir.exists(file.toAbsolutePath.startsWith))
        .toList
    }

  test("The files of an imported, edited and purged asset are on the Object store alone, and then gone") {

    /**
     * Setup:
     *
     * A photo with a Face, imported into a Library on an Object store, edited and rendered twice, and then moved to the Trash and
     * purged.
     *
     * Assertions:
     *
     * After the renders the Object store has the original, the Preview, the edited images of the second revision and the four
     * images of the Face, and the server's disk has no file. The original reads back as it was imported. After the purge the
     * Object store has nothing of the Library.
     */
    val photo = IntegrationTestUtil.getImportAsset("people/bullock.jpg")
    val asset = testApp.service.library.addImportAsset(photo)
    val id = asset.persistedId
    val recipe = EditRecipe.Identity.copy(exposure = 0.4)
    for ((next, version) <- List(recipe, recipe.copy(temperature = 15)).zipWithIndex) {
      testApp.service.assetEdit.save(id, version, next, testContext.user)
      testApp.service.editRender.render(id) shouldBe Outcome.Rendered(version + 1, version + 1)
    }

    val List(face) = testApp.service.person.getAllAssetFaces(id): @unchecked
    objects.toSet shouldBe Set(
      testContext.storedName("files", id),
      testContext.storedName("preview", id, ".webp"),
      testContext.storedName("preview", id, "-r2.webp"),
      testContext.storedName("display", id, "-r2.webp")
    ) ++
      List("display", "detected", "aligned", "aligned-gs").map(
        image => testContext.storedName("faces", face.persistedId, s"-$image.png"))
    filesOnDisk shouldBe empty
    testContext.originalChecksum(asset) shouldBe Some(asset.checksum)

    testApp.service.library.recycleAssets(Set(id))
    testApp.service.library.purgeSelectedAssets(Set(id)) shouldBe 1
    Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(50, Millis))) {
      testContext.storedAsset(id) shouldBe None
    }
    objects shouldBe empty
  }

  test("A Library whose Storage names no Object store of the config fails, and never uses the server's disk") {

    /**
     * Setup:
     *
     * A Library with another one on the server's disk. The Storage of the first names an Object store that the config does not
     * have, none at all, or is malformed: a name that is no text, no object, no JSON, or an unknown type with a good name.
     *
     * Assertions:
     *
     * Each write and read of a file is an `ObjectStoreException` with the reason, and nothing is stored on the disk. The other
     * Library stores and reads a file, and both Libraries can be listed.
     *
     * Edge cases:
     *
     * With its Storage set right, the Library works again.
     */
    val library = testContext.repository
    val other = testContext.persistRepository()
    val (id, preview) = (BaseDao.genId, AssetImage.Preview(None))
    val good = s"""{"store": "${TestObjectStore.NAME}"}"""
    def add(byte: Byte): Unit = testApp.service.fileStore.addImage(id, preview, Array(byte))
    def stored: Seq[Byte] = testApp.service.fileStore.getImage(id, preview).data.toSeq

    val storages = List(
      "s3" -> """{"store": "gone"}""",
      "s3" -> "{}",
      "s3" -> """{"store": 5}""",
      "s3" -> "[]",
      "s3" -> "not JSON",
      "ftp" -> good)
    for ((storeType, config) <- storages) withClue(s"$storeType $config: ") {
      switchContextRepo(testContext.setStorage(library, storeType, config))
      intercept[ObjectStoreException](add(1)).reason shouldBe Reason.NotConfigured
      intercept[ObjectStoreException](stored).reason shouldBe Reason.NotConfigured
      filesOnDisk shouldBe empty
      (testApp.service.repository.getAll.flatMap(_.id) should contain).allOf(library.persistedId, other.persistedId)
    }

    switchContextRepo(other)
    add(2)
    stored shouldBe Seq[Byte](2)
    filesOnDisk should have size 1

    switchContextRepo(testContext.setStorage(library, "s3", good))
    add(3)
    stored shouldBe Seq[Byte](3)
    filesOnDisk should have size 1
  }
}
