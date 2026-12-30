package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.InterceptedHttp
import altitude.test.TestContext
import altitude.test.TestObjectStore
import altitude.test.TestRawFiles
import java.net.ConnectException
import java.nio.file.Files
import java.nio.file.Path
import java.sql.SQLException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.SdkHttpMethod

import scala.concurrent.Await
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*
import scala.util.Using

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.ObjectStoreException
import altitude.core.ObjectStoreException.Reason
import altitude.core.RequestContext
import altitude.core.ValidationException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.AssetType
import altitude.core.models.AssetWithData
import altitude.core.models.EditRecipe
import altitude.core.models.Person
import altitude.core.models.Repository
import altitude.core.models.SeenVersion
import altitude.core.models.Storage
import altitude.core.pipeline.DropCause
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineTypes.TAssetOrInvalid
import altitude.core.service.EditRenderService.Outcome
import altitude.core.service.PersonService.FaceTarget
import altitude.core.util.Query
import altitude.core.util.RawFile

/** A Library on an Object store, beside one on the server's disk */
@DoNotDiscover class ObjectStoreLibraryTests(override val testApp: Altitude) extends OnObjectStore {

  /** Every file in the data directory, but for those of the database */
  private def filesOnDisk: List[Path] =
    Using.resource(Files.walk(Path.of(testApp.dataPath))) {
      _.iterator.asScala
        .filter(file => Files.isRegularFile(file) && !testApp.sqliteDir.exists(file.toAbsolutePath.startsWith))
        .toList
    }

  test("A Library created on an Object store leaves its marker there, and one that was not created leaves nothing") {

    /**
     * Setup:
     *
     * A Library created on the Object store, into which a photo with a Face is imported, and another of the same name. Then the
     * Object store goes out, and one more is created.
     *
     * Assertions:
     *
     * The bucket has the marker of the first Library and nothing else of it before the import, and all of the photo's files after
     * it. The second is refused for its name, the third at the Storage. The bucket has nothing of the second.
     */
    val library = addOnObjectStore()
    allOf(library.persistedId) shouldBe List(markerOf(library))

    switchContextRepo(library)
    val imported = Await.result(startImport(photo()), 60.seconds).left.toOption.get
    objectsOf(library).toSet shouldBe filesOf(imported)

    def create(name: String): Repository =
      testApp.service.repository.addRepository(name, Storage.OnObjectStore(TestObjectStore.NAME))
    val asked = fileStores.requests.size
    intercept[DuplicateException](create(library.name))
    val tried = fileStores.requests.drop(asked).map(_.encodedPath.split('/')).collect { case Array(_, _, id, _) => id }.toSet
    tried should have size 1
    allOf(tried.head) shouldBe empty

    val refused = fileStores.whileOut(intercept[ValidationException](create(TestContext.nextRepositoryName())))
    refused.errors.keySet shouldBe Set(Api.Field.STORAGE)
  }

  test("A deleted Library leaves nothing on its Object store, and one that is out keeps its Library") {

    /**
     * Setup:
     *
     * A photo with a Face imported into a Library on an Object store, beside another Library there with a photo. An Admin deletes
     * the first while the Object store is out, and again once it is back.
     *
     * Assertions:
     *
     * The first delete is refused, and the Library is still listed. After the second the bucket has nothing of the Library, its
     * marker included, and all that it had of the other.
     */
    val (library, other) = (addOnObjectStore(), addOnObjectStore())
    def listed: Boolean = testApp.service.repository.getAll.exists(_.persistedId == library.persistedId)
    for (kept <- List(other, library)) {
      switchContextRepo(kept)
      Await.result(startImport(photo()), 60.seconds).isLeft shouldBe true
    }
    val ofOther = allOf(other.persistedId)
    val admin = testContext.persistAdmin()
    def delete(): Unit = testApp.service.repository.delete(library.name, admin.persistedId)

    fileStores.whileOut {
      intercept[ObjectStoreException](testApp.service.fileStore.namesOf(BaseDao.genId, "files"))
      soon(isUnreachable(library) shouldBe true)
      intercept[ObjectStoreException](delete())
    }
    listed shouldBe true

    fileStores.comeBack(library)
    delete()
    listed shouldBe false
    soon(allOf(library.persistedId) shouldBe empty)
    allOf(other.persistedId) shouldBe ofOther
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
     * After the renders the Object store has the original, the Preview, the edited images of the second revision and the image of
     * the Face, and the server's disk has no file. The original reads back as it was imported. After the purge the Object store
     * has nothing of the Library.
     */
    val photo = IntegrationTestUtil.getImportAsset("people/woman-on-grass.jpg")
    val asset = testContext.addImportAsset(photo)
    val id = asset.persistedId
    val recipe = EditRecipe.Identity.copy(exposure = 0.4)
    for ((next, version) <- List(recipe, recipe.copy(temperature = 15)).zipWithIndex) {
      testApp.service.assetEdit.save(id, version, next, testContext.user)
      testApp.service.editRender.render(id) shouldBe Outcome.Rendered(version + 1, version + 1)
    }

    val edited = List("preview", "display").map(testContext.storedName(_, id, "-r2.webp"))
    objects.toSet shouldBe filesOf(asset) ++ edited
    filesOnDisk shouldBe empty
    testContext.originalChecksum(asset) shouldBe Some(asset.checksum)

    testApp.service.library.recycleAssets(Set(id))
    testApp.service.purge.purgeSelectedAssets(Set(id)) shouldBe 1
    soon(testContext.storedAsset(id) shouldBe None)
    objects shouldBe empty
  }

  test("The files of an asset's versions are on the Object store under their keys, and then gone") {

    /**
     * Setup:
     *
     * A photo with a Face, imported into a Library on an Object store, on which a raw file with nobody in it is uploaded. The
     * asset is moved to the Trash and purged.
     *
     * Assertions:
     *
     * The Object store has the files of the import under their plain names, but for the image of the Face, and the original, the
     * Preview and the Camera picture of the raw file under its key. The asset reads those of the raw file. After the purge
     * nothing of the Library is left.
     */
    val imported = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("people/woman-on-grass.jpg"))
    val id = imported.persistedId
    val raw = TestRawFiles.nef(1400)
    val ofImport = filesOf(imported).filterNot(_.contains("/faces/"))
    val latest = testContext.addVersion(imported, raw)

    objects.toSet shouldBe ofImport ++ Set(
      testContext.storedOriginal(latest),
      testContext.storedName("preview", id, s"${testContext.keyed(latest)}.webp"),
      testContext.storedName("camera", id, s"${testContext.keyed(latest)}.jpg")
    )
    testContext.originalChecksum(latest) shouldBe Some(latest.checksum)
    testApp.service.asset.readShown(latest)(_.readAllBytes()) shouldBe RawFile.cameraPicture(raw)

    testApp.service.library.recycleAssets(Set(id))
    testApp.service.purge.purgeSelectedAssets(Set(id)) shouldBe 1
    soon(testContext.storedAsset(id) shouldBe None)
    objects shouldBe empty
  }

  test("Add, share and delete a version's file") {

    /**
     * Setup:
     *
     * A photo in a Library on an Object store. A raw file is uploaded as its second version, the photo is made latest again, and
     * then the raw file. The two latest versions are deleted, and then the raw file's own. The Object store goes out as its files
     * are about to be deleted.
     *
     * Assertions:
     *
     * The Object store gets the raw file once, with its images. Making a version latest again adds nothing, and neither do the
     * first two deletes take anything away, as a version still has each file. The last delete succeeds too, and leaves the raw
     * file's three files for as long as the Object store is out. Then they are deleted, and only those of the photo are left.
     */
    val imported = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/1.jpg"))
    val id = imported.persistedId
    val versions = testApp.service.version
    def seen = SeenVersion.of(testApp.service.asset.getById(id))
    val ofPhoto = objects.toSet
    val raw = TestRawFiles.nef(1400)

    val latest = testContext.addVersion(imported, raw)
    val ofBoth = objects.toSet
    (ofBoth -- ofPhoto) should have size 3
    testContext.originalChecksum(latest) shouldBe Some(latest.checksum)

    for (version <- 1 to 2) versions.makeLatest(id, seen, version).checksum shouldBe List(imported, latest)(version - 1).checksum
    for (_ <- 1 to 2) versions.deleteLatest(id, seen)
    objects.toSet shouldBe ofBoth
    filesOnDisk shouldBe empty

    val isOut = new AtomicBoolean()
    fileStores.answering {
      request =>
        if (request.method == SdkHttpMethod.DELETE) isOut.set(true)
        if (isOut.get) throw new ConnectException("Cut off by the test") else None
    } {
      versions.deleteLatest(id, seen).checksum shouldBe imported.checksum
      soon(isUnreachable() shouldBe true)
    }
    objects.toSet shouldBe ofBoth
    fileStores.comeBack(testContext.repository)
    soon(objects.toSet shouldBe ofPhoto)
  }

  test("A backup does not hold up the deletes of a Library on an Object store, whose files no Backup has") {

    /**
     * Setup:
     *
     * A photo with a Face in a Library on an Object store, and a Video with a Face of each of two people. While the purge queue
     * is held, as during a backup, the Video's worse Face is lost to the better one by a move, and both assets are then purged.
     *
     * Assertions:
     *
     * The image of the lost Face is gone at once, and all files of both assets while the queue is still held.
     */
    val asset = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("people/woman-on-grass.jpg"))
    val video = testContext.insertAsset()
    testContext.setAssetType(video.persistedId, AssetType("video", "mp4", "video/mp4"))
    val keeper = testApp.service.person.addPerson(Person())
    testContext.addTestFace(keeper, video, TestContext.unitVector(1), quality = 25.0, withFiles = true)
    val lost = testContext.addTestFace(
      testApp.service.person.addPerson(Person()),
      video,
      TestContext.unitVector(2),
      quality = 15.0,
      withFiles = true)
    val both = Set(asset, video).map(_.persistedId)

    testApp.service.purgePipeline.holding {
      testApp.service.person.moveFace(lost.persistedId, FaceTarget.ExistingPerson(keeper.persistedId))
      objects.filter(_.contains(lost.persistedId)) shouldBe empty

      testApp.service.library.recycleAssets(both)
      testApp.service.purge.purgeSelectedAssets(both) shouldBe 2
      soon(objects shouldBe empty)
    }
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
    val (id, preview) = (BaseDao.genId, AssetImage.Preview(""))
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

  test("An import in an outage of over a minute fails with a storage error, leaves nothing, and can be repeated") {

    /**
     * Setup:
     *
     * A photo with a Face, whose import has stored the image of the Face when the Object store goes out. A minute passes.
     *
     * Assertions:
     *
     * The import waits while the minute lasts, and then fails with the Storage error, as no fault of the file's. The Library has
     * no asset of the content and the staged file is gone. Once the Object store is back, the photo is imported again.
     *
     * Edge cases:
     *
     * The image of the Face could not be deleted while the Object store was out. It is deleted once that is back, with the row of
     * the asset, with nobody asking for it.
     */
    val first = photo()
    val dropped = fileStores.whileOutFrom("/preview/") {
      endOutage =>
        val importing = startImport(first)
        soon(isUnreachable() shouldBe true)
        importing.isCompleted shouldBe false
        fileStores.letPass(1.minute)(soon {
          fileStores.checkAgain()
          importing.isCompleted shouldBe true
        })
        val dropped = importing.value.get.get match {
          case Right(invalid) => invalid
          case Left(asset) => fail(s"Imported in an outage: $asset")
        }
        (dropped.cause.reason, dropped.cause.kind) shouldBe (DropCause.STORAGE, DropCause.Kind.NoFaultOfFile)
        testApp.service.asset.getByChecksum(first.asset.checksum) shouldBe None
        objects should not be empty

        endOutage()
        fileStores.comeBack(testContext.repository)
        soon(testContext.storedAsset(dropped.payload.persistedId) shouldBe None)
        dropped
    }
    objects shouldBe empty
    filesOnDisk shouldBe empty
    testApp.service.person.getAssetFacesWithPeople(dropped.payload.persistedId) shouldBe empty

    val imported = Await.result(startImport(photo()), 60.seconds).left.toOption.get
    imported.isPipelineProcessed shouldBe true
    objects.toSet shouldBe filesOf(imported)
  }

  test("An import goes on after a short outage, whichever of its files was being stored") {

    /**
     * Setup:
     *
     * The same photo with a Face, imported into a Library for each kind of file that an import stores: the image of the Face, the
     * Preview and the original. The Object store goes out as the first of that kind is uploaded, and is back within the minute.
     *
     * Assertions:
     *
     * The import waits, and goes on once the Object store is back. The photo is imported, and the Object store has each of its
     * files once: nothing is left of an upload that was tried again.
     */
    for (part <- List("/faces/", "/preview/", "/files/")) withClue(s"$part: ") {
      val library = addOnObjectStore()
      switchContextRepo(library)
      val imported = fileStores.whileOutFrom(part) {
        endOutage =>
          val importing = startImport(photo())
          soon(isUnreachable(library) shouldBe true)
          importing.isCompleted shouldBe false
          endOutage()
          fileStores.comeBack(library)
          Await.result(importing, 30.seconds).left.toOption.get
      }
      objectsOf(library).toSet shouldBe filesOf(imported)
    }
  }

  test("An upload that an Object store refuses is tried again only where that may pass by itself") {

    /**
     * Setup:
     *
     * An Object store that answers, and refuses the Preview of an import: in one Library because it has too many requests, which
     * has passed by the next try, and in another because of the keys.
     *
     * Assertions:
     *
     * The first import succeeds. The second fails with the Storage error after the one request, though the Library is Reachable.
     */
    for ((status, code, mayPass) <- List((503, "SlowDown", true), (403, "AccessDenied", false))) withClue(s"$code: ") {
      val library = addOnObjectStore()
      switchContextRepo(library)
      val refused = new AtomicInteger(0)
      val result = fileStores.answering {
        request =>
          val isPreview = request.method == SdkHttpMethod.PUT && request.encodedPath.contains("/preview/")
          // The client itself makes three attempts at a request
          Option.when(isPreview && !(mayPass && refused.get == 3)) {
            refused.incrementAndGet()
            InterceptedHttp.refusal(status, code)
          }
      }(Await.result(startImport(photo()), 30.seconds))

      result.isLeft shouldBe mayPass
      result.toOption.foreach(_.cause.reason shouldBe DropCause.STORAGE)
      refused.get shouldBe (if (mayPass) 3 else 1)
      isUnreachable(library) shouldBe false
    }
  }

  test("The image of a Face is deleted only once its import has given up") {

    /**
     * Setup:
     *
     * An Object store that answers, and refuses the image of the Face of an import: in one Library because it has too many
     * requests, which has passed by the second try, and in another because of the keys.
     *
     * Assertions:
     *
     * The first import succeeds, and the image was not deleted between its tries: the delete could have been carried out after
     * the second one. The second import fails, deletes the image and leaves nothing in the bucket.
     */
    for ((status, code, mayPass) <- List((503, "SlowDown", true), (403, "AccessDenied", false))) withClue(s"$code: ") {
      val library = addOnObjectStore()
      switchContextRepo(library)
      val refused = new AtomicInteger(0)
      val asked = fileStores.requests.size
      val result = fileStores.answering {
        request =>
          val isRefused = request.method == SdkHttpMethod.PUT && request.encodedPath.contains("/faces/") &&
            !(mayPass && refused.get == 3)
          Option.when(isRefused) {
            refused.incrementAndGet()
            InterceptedHttp.refusal(status, code)
          }
      }(Await.result(startImport(photo()), 30.seconds))

      result.isLeft shouldBe mayPass
      fileStores.requests
        .drop(asked)
        .exists(request => request.method == SdkHttpMethod.DELETE && request.encodedPath.contains("/faces/")) shouldBe !mayPass
      objectsOf(library).toSet shouldBe result.fold(filesOf, _ => Set.empty)
    }
  }

  test("The files of an import whose upload failed are looked for once more by a later purge") {

    /**
     * Setup:
     *
     * An import whose original the Object store refuses. After its files were deleted the original arrives after all, as an
     * upload does whose answer took too long.
     *
     * Assertions:
     *
     * The Library has no asset of the content at once. The daily job then deletes the original and the asset's row.
     */
    val file = photo()
    val dropped = fileStores
      .answering {
        request =>
          Option.when(request.method == SdkHttpMethod.PUT && request.encodedPath.contains("/files/")) {
            InterceptedHttp.refusal(403, "AccessDenied")
          }
      }(Await.result(startImport(file), 30.seconds))
      .toOption
      .get
    val assetId = dropped.payload.persistedId
    testApp.service.asset.getByChecksum(file.asset.checksum) shouldBe None
    objects shouldBe empty

    val late = testContext.storedOriginal(dropped.payload)
    inBucket(_.putObject(_.bucket(objectStore.bucket).key(late): Unit, RequestBody.fromString("late")))
    objects shouldBe List(late)

    testApp.service.purge.requeuePurgePending()
    soon(testContext.storedAsset(assetId) shouldBe None)
    objects shouldBe empty
  }

  test("A Library keeps its marker where its commit may have gone through") {

    /**
     * Setup:
     *
     * A Library is created on the Object store, and the server loses the answer to the commit. The commit itself ends only after
     * the creation has failed.
     *
     * Assertions:
     *
     * The Library is there, and so is its marker, without which it would never be Reachable.
     */
    val stored = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    var created: Option[Repository] = None
    var committing: Option[(Thread, AtomicReference[Option[Throwable]])] = None
    val repositories = testApp.service.repository

    intercept[SQLException] {
      repositories.preparing(TestContext.nextRepositoryName(), Storage.OnObjectStore(TestObjectStore.NAME)) {
        library =>
          created = Some(library)
          committing = Some(onAnotherThread(testApp.txManager.withTransaction {
            repositories.addPrepared(library)
            stored.countDown()
            holdUntil(release)
          }))
          holdUntil(stored)
          throw new SQLException("The answer to the commit is lost")
      }
    }
    release.countDown()
    val (thread, failure) = committing.get
    joined(thread)
    failure.get.foreach(throw _)

    val library = created.get
    try {
      repositories.getAll.flatMap(_.id) should contain(library.persistedId)
      allOf(library.persistedId) shouldBe List(markerOf(library))
    } finally fileStores.discard(library)
  }

  test("While the imports of one Library wait for its Object store, those of another go on") {

    /**
     * Setup:
     *
     * More photos than the stages of an import hold at once are queued for a Library whose Object store goes out with the first
     * Preview. Then a photo is queued for a Library on the server's disk.
     *
     * Assertions:
     *
     * That one is imported while all of the others still wait. Once the Object store is back, all of them are imported.
     */
    val library = testContext.repository
    val onDisk = testContext.persistRepository()
    switchContextRepo(library)
    val count = 2 * testApp.parallelism + 3 * testApp.importParallelism
    def queue(into: Repository): Unit = {
      val image = testContext.makeAssetWithData(Some(testContext.makeAsset(repository = Some(into))))
      testApp.service.importPipeline.addToQueue((image, PipelineContext(into, Some(testContext.user)))): Unit
    }
    def imported(of: Repository): Int = RequestContext.repository.withValue(Some(of)) {
      testApp.service.asset.query(new Query(Map(FieldConst.Asset.IS_PIPELINE_PROCESSED -> true))).total
    }

    fileStores.whileOutFrom("/preview/") {
      endOutage =>
        for (_ <- 1 to count) queue(library)
        soon(isUnreachable(library) shouldBe true)
        queue(onDisk)
        soon(imported(onDisk) shouldBe 1)
        imported(library) shouldBe 0
        isUnreachable(library) shouldBe true

        endOutage()
        fileStores.comeBack(library)
        soon(imported(library) shouldBe count)
    }
  }

  /** A staged copy of a photo with one Face */
  private def photo(): AssetWithData =
    testContext.convImportAsset2dataAsset(IntegrationTestUtil.getImportAsset("people/woman-on-grass.jpg"))

  /** Imports the file into the context Library, on another thread */
  private def startImport(dataAsset: AssetWithData): Future[TAssetOrInvalid] = {
    val element = (dataAsset, PipelineContext(RequestContext.getRepository, Some(testContext.user)))
    Future(testContext.runImport(List(element)).head)
  }

  /** What the Object store has of an asset of the context Library that was imported and not edited */
  private def filesOf(asset: Asset): Set[String] = {
    val faces = testApp.service.person.getAllAssetFaces(asset.persistedId)
    faces should have size 1
    Set(
      testContext.storedName("faces", faces.head.persistedId, "-display.png"),
      testContext.storedOriginal(asset),
      testContext.storedName("preview", asset.persistedId, ".webp")
    )
  }
}
