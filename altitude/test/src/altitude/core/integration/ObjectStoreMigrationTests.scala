package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import altitude.test.TestObjectStore
import altitude.test.TestVideos
import ch.qos.logback.classic.Level
import java.nio.file.Files
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*
import software.amazon.awssdk.core.sync.RequestBody

import altitude.core.Altitude
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.service.filestore.ObjectStore
import altitude.core.service.migration.MigrationService
import altitude.core.suites.TestDatabase
import altitude.core.util.Sha256

/** The step of schema version 10 that makes the Large Previews, for a Library on an Object store */
@DoNotDiscover class ObjectStoreMigrationTests(override val testApp: Altitude) extends IntegrationTestCore with OnObjectStore {

  // The upgrade covers every Library, and the files of the suites before are gone from the bucket
  override def beforeEach(): Unit = {
    TestDatabase.reset(testApp)
    super.beforeEach()
  }

  override def afterEach(): Unit =
    try super.afterEach()
    finally {
      val database = Altitude.sqliteFileOf(testApp.config).getParent
      Option(database.toFile.listFiles).toList.flatten.filter(_.getName.startsWith("altitude-v")).foreach(_.delete())
    }

  /** Takes the database and the store back to version 9: the Large Previews of the assets are deleted */
  private def downgrade(assets: Asset*): Unit = {
    for (asset <- assets) testApp.service.fileStore.deleteImage(asset.persistedId, AssetImage.LargePreview(""))
    testApp.txManager.withTransaction {
      update("UPDATE system SET version = 9")
      update("DELETE FROM migration_step")
    }
  }

  private def migrate(store: ObjectStore = objectStore): Unit =
    MigrationService(testApp.config, testApp.txManager).migrate(Map(TestObjectStore.NAME -> store))

  private def version: Int = testApp.service.system.readMetadata.version

  /** The checksum of each object of the test's Library, by name */
  private def contents: Map[String, String] = inBucket {
    client =>
      objects
        .map(name => name -> Sha256.hex(client.getObjectAsBytes(_.bucket(objectStore.bucket).key(name): Unit).asByteArray))
        .toMap
  }

  private def photo(): Asset = testContext.addFile("photo.png", IntegrationTestUtil.generateRandomImagBytesBgr(40))

  private def mark(content: String): Unit = inBucket {
    _.putObject(_.bucket(objectStore.bucket).key(markerOf(testContext.repository)): Unit, RequestBody.fromString(content)): Unit
  }

  test("An upgrade makes the Large Previews of a Library on an Object store as an import does") {

    /**
     * Setup:
     *
     * A photo and a Video in the Library, both without their Large Previews, in a database of version 9.
     *
     * Assertions:
     *
     * The upgrade gives the bucket the files that it had after the import, and leaves no downloaded original on This server.
     */
    val imported = List(photo(), testContext.addFile("clip.mp4", Files.readAllBytes(TestVideos.blackLeader)))
    val before = contents
    downgrade(imported*)
    objects should have size before.size - 2

    migrate()

    (version, contents) shouldBe (testApp.schemaVersion, before)
    testApp.service.staging.dir.toFile.list() shouldBe empty
  }

  test("An outage or a missing marker stops the upgrade before anything is stored") {

    /**
     * Setup:
     *
     * A photo without its Large Preview, in a database of version 9. The Object store does not answer, then the bucket has no
     * marker of the Library.
     *
     * Assertions:
     *
     * The upgrade fails each time, stays at version 9 and stores nothing. With the Library's own marker back, it succeeds.
     */
    val asset = photo()
    val before = contents
    downgrade(asset)
    val marker = inBucket {
      _.getObjectAsBytes(_.bucket(objectStore.bucket).key(markerOf(testContext.repository)): Unit).asUtf8String
    }
    def refused(store: ObjectStore = objectStore): Unit = {
      intercept[IllegalStateException](migrate(store))
      version shouldBe 9
      objects should have size before.size - 1
    }

    refused(TestObjectStore.closed)
    inBucket(_.deleteObject(_.bucket(objectStore.bucket).key(markerOf(testContext.repository)): Unit))
    refused()

    mark(marker)
    migrate()
    (version, contents) shouldBe (testApp.schemaVersion, before)
  }

  test("A Library whose files this server may not use is left out, and its bucket stays as it is") {

    /**
     * Setup:
     *
     * A photo in the Library on the Object store and one in a Library on This server, both without their Large Previews, in a
     * database of version 9. First the marker names another server. Then the server has no ID, as a Server restore leaves it.
     *
     * Assertions:
     *
     * The upgrade succeeds each time. The bucket stays as it was, its marker included, and one warning names that Library. The
     * photo on This server gets its Large Preview.
     */
    val library = testContext.repository
    downgrade(photo())
    val other = s"""{"id": "${library.persistedId}", "server_id": "another"}"""
    inBucket(_.putObject(_.bucket(objectStore.bucket).key(markerOf(library)): Unit, RequestBody.fromString(other)))
    val before = allOf(library.persistedId).toSet
    switchContextRepo(testContext.persistRepository())
    val local = photo()

    for (hasId <- List(true, false)) withClue(s"With a server ID: $hasId: ") {
      downgrade(local)
      if (!hasId) testApp.txManager.withTransaction(update("UPDATE system SET server_id = NULL"))

      val warnings = LoggedLine.during(migrate()).filter(_.level == Level.WARN)

      version shouldBe testApp.schemaVersion
      warnings.count(_.message.contains(library.persistedId)) shouldBe 1
      Files.exists(testContext.storedImage(local.persistedId, AssetImage.LargePreview(""))) shouldBe true
      allOf(library.persistedId).toSet shouldBe before
      inBucket(_.getObjectAsBytes(_.bucket(objectStore.bucket).key(markerOf(library)): Unit).asUtf8String) shouldBe other
    }
  }
}
