package altitude.core.integration

import altitude.test.InterceptedHttp
import altitude.test.LoggedLine
import altitude.test.TestContext
import ch.qos.logback.classic.Level
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.HttpExecuteResponse

import altitude.core.Altitude
import altitude.core.FieldConst
import altitude.core.ObjectStoreException
import altitude.core.ObjectStoreException.Reason
import altitude.core.RequestContext
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AssetImage
import altitude.core.models.AssetWithData
import altitude.core.models.HistoryAction
import altitude.core.models.Repository
import altitude.core.service.filestore.StorageState

/** Libraries on an Object store that cannot be used, beside others that can. What they do is seen in the bucket itself. */
@DoNotDiscover class ObjectStoreStateTests(override val testApp: Altitude) extends OnObjectStore with NearDuplicatePhotos {
  private val PREVIEW = AssetImage.Preview("")

  private def in[A](library: Repository)(f: => A): A = RequestContext.repository.withValue(Some(library))(f)

  /** Another Library on the Object store, with its marker if it `isMarked` */
  private def another(isMarked: Boolean = true): Repository =
    testContext.keepOnObjectStore(testContext.persistRepository(), isMarked)

  /** Has the Library write a Preview and read it back */
  private def works(library: Repository): Unit = in(library) {
    val id = BaseDao.genId
    testApp.service.fileStore.addImage(id, PREVIEW, Array[Byte](1, 2))
    testApp.service.fileStore.getImage(id, PREVIEW).data shouldBe Array[Byte](1, 2)
  }

  /** The IDs of the accounts in the entries of the Library's history, each of which has to be of a takeover */
  private def takeoversOf(library: Repository): List[Option[String]] = in(library) {
    val entries = testContext.historyEntries
    entries.map(_.action).toSet -- Set(HistoryAction.FilesTakenOver) shouldBe empty
    entries.map(_.actor.map(_.id))
  }

  private def putInBucket(name: String, content: String): Unit =
    inBucket(_.putObject(_.bucket(objectStore.bucket).key(name): Unit, RequestBody.fromString(content))): Unit

  /** A marker of the Library that names the server with this ID, or no server */
  private def markerNaming(library: Repository, serverId: Option[String]): String =
    ujson.write(ujson.Obj.from(("id" -> ujson.Str(library.persistedId)) :: serverId.map("server_id" -> ujson.Str(_)).toList))

  /** The reasons that each kind of use of the Library's files fails with, where `id` has a Preview in the bucket */
  private def refusals(library: Repository, id: String): Set[Reason] = in(library) {
    val asset = testContext.makeAsset(repository = Some(library)).copy(id = Some(BaseDao.genId))
    val staged = testApp.service.staging.stage(Array[Byte](7))
    val (face, image) = TestContext.detection(TestContext.unitVector(1))
    def store = testApp.service.fileStore
    val uses = List[() => Any](
      () => store.getImage(id, PREVIEW),
      () => store.openOriginal(asset),
      () => store.namesOf(id, PREVIEW.kind),
      () => store.addAsset(AssetWithData(asset, staged)),
      () => store.addImage(id, AssetImage.Preview("1"), Array[Byte](3)),
      () => store.addFaces(List((face.copy(id = Some(BaseDao.genId)), image))),
      () => store.deleteImage(id, PREVIEW)
    )
    val reasons = uses.map(use => intercept[ObjectStoreException](use()).reason).toSet
    Files.exists(staged) shouldBe true
    testApp.service.staging.discard(staged)
    reasons
  }

  test("A Library without its marker does not use the bucket, and other Libraries still work") {

    /**
     * Setup:
     *
     * Libraries on the Object store whose marker is missing, names another Library, is empty or is no JSON. The bucket has a
     * Preview under a name of each, as another bucket could. Beside them are a Library with its marker and one on the server's
     * disk.
     *
     * Assertions:
     *
     * Every read, write and delete fails with the reason, also an original's, whose staged file stays, and Face images'. The
     * bucket then has what it had. The other two Libraries store and read files.
     *
     * Edge cases:
     *
     * Once the marker is there, the next check finds it, and the Library reads its Preview.
     */
    val marked = testContext.repository
    val onDisk = testContext.persistRepository()
    val markers = List(None, Some(s"""{"id": "${BaseDao.genId}"}"""), Some(""), Some("no JSON"))
    for (marker <- markers) withClue(s"$marker: ") {
      val library = another(isMarked = false)
      marker.foreach(putInBucket(markerOf(library), _))
      val id = BaseDao.genId
      val preview = in(library)(testContext.storedName(PREVIEW.kind, id, PREVIEW.suffix))
      putInBucket(preview, "a photo")

      refusals(library, id) shouldBe Set(Reason.MarkerMissing)
      objectsOf(library) shouldBe List(preview)
      List(marked, onDisk).foreach(works)

      putInBucket(markerOf(library), markerNaming(library, Some(testApp.service.system.serverId)))
      fileStores.comeBack(library)
      in(library)(testApp.service.fileStore.getImage(id, PREVIEW)).data shouldBe "a photo".getBytes
    }
  }

  test("The files of a Library that another server uses are left alone until this server takes them over") {

    /**
     * Setup:
     *
     * Two Libraries on the Object store with a Preview each. The marker of one names another server, and that of the other none.
     *
     * Assertions:
     *
     * Every read, write and delete fails with the reason, and the bucket keeps what it had. Once this server takes a Library
     * over, the Library is Reachable at once, and stores and reads files. The takeover is in that Library's history, and names
     * the account that asked for it.
     *
     * Edge cases:
     *
     * A Library whose marker is missing or names another Library cannot be taken over, and its bucket gets no marker. A Library
     * on This server has nothing to take over. None of these, nor a second takeover, is in a history.
     */
    val own = testContext.repository
    for (serverId <- List(Some(BaseDao.genId), None)) withClue(s"$serverId: ") {
      val library = another(isMarked = false)
      putInBucket(markerOf(library), markerNaming(library, serverId))
      val id = BaseDao.genId
      val preview = in(library)(testContext.storedName(PREVIEW.kind, id, PREVIEW.suffix))
      putInBucket(preview, "a photo")

      refusals(library, id) shouldBe Set(Reason.OtherServer)
      objectsOf(library) shouldBe List(preview)

      fileStores.takeOver(library)
      fileStores.stateOf(library) shouldBe StorageState.Reachable
      in(library)(testApp.service.fileStore.getImage(id, PREVIEW)).data shouldBe "a photo".getBytes
      works(library)

      fileStores.takeOver(library)
      takeoversOf(library) shouldBe List(Some(testContext.user.persistedId))
    }

    for (marker <- List(None, Some(markerNaming(own, None)))) withClue(s"$marker: ") {
      val library = another(isMarked = false)
      marker.foreach(putInBucket(markerOf(library), _))
      intercept[ObjectStoreException](fileStores.takeOver(library)).reason shouldBe Reason.MarkerMissing
      allOf(library.persistedId) should have size marker.size
      takeoversOf(library) shouldBe empty
    }
    val onThisServer = testContext.persistRepository()
    fileStores.takeOver(onThisServer)
    takeoversOf(onThisServer) shouldBe empty
  }

  test("An Object store that is out fails in time, holds up no other Library, and is used again once it is back") {

    /**
     * Setup:
     *
     * A Library on the Object store with two assets in the Trash, and one on the server's disk with another. Then nothing can
     * connect to the Object store.
     *
     * Assertions:
     *
     * The first read fails with the reason, and the Library becomes Unreachable. From then on every read, write and delete fails
     * without a request. A purge of both Libraries deletes the asset of the one on the disk alone, whose files can be stored and
     * read. Once the Object store is back, the next check finds it, and the other two assets are purged without being asked for.
     *
     * Edge cases:
     *
     * One WARN line says that the Library is Unreachable, and one INFO line that it is Reachable again.
     */
    val library = testContext.repository
    val onDisk = testContext.persistRepository()
    switchContextRepo(library)
    val assets = List.fill(2)(testContext.persistAsset(repository = Some(library)))
    val other = in(onDisk)(testContext.persistAsset(repository = Some(onDisk)))
    val id = assets.head.persistedId
    def left = assets.flatMap(asset => testContext.storedAsset(asset.persistedId))

    val lines = LoggedLine.capturing {
      lines =>
        fileStores.whileOut {
          intercept[ObjectStoreException](testApp.service.fileStore.getImage(id, PREVIEW)).reason shouldBe Reason.Unreachable
          soon(fileStores.stateOf(library) should matchPattern { case StorageState.Unreachable(Reason.Unreachable, _) => })

          val sent = fileStores.requests.size
          refusals(library, id) shouldBe Set(Reason.Unreachable)

          purge(library, assets.map(_.persistedId).toSet)
          purge(onDisk, Set(other.persistedId))
          soon(in(onDisk)(testContext.storedAsset(other.persistedId)) shouldBe None)
          works(onDisk)
          // Each has left the queue, or the one that follows the outage would pass it over
          soon(lines().count(line => line.level == Level.WARN && line.logger.contains("PurgeStage")) shouldBe assets.size)
          left should have size assets.size
          fileStores.requests should have size sent
        }
        fileStores.comeBack(library)
        soon(left shouldBe empty)
        lines()
    }
    objectsOf(library) shouldBe empty
    works(library)

    val changes = lines.filter(line => line.logger.endsWith(".Reachability") && line.level != Level.DEBUG)
    changes.map(_.level) shouldBe List(Level.WARN, Level.INFO)
    all(changes.map(_.message)) should include(library.persistedId)
  }

  /** Moves the assets to the Trash and purges them, as a person does */
  private def purge(library: Repository, ids: Set[String]): Unit = in(library) {
    testApp.service.library.recycleAssets(ids)
    testApp.service.purge.purgeSelectedAssets(ids) shouldBe ids.size
  }

  test("A start does not wait for an Object store, but a read made before the check ends does") {

    /**
     * Setup:
     *
     * An Object store that does not answer. A Library on it with an asset that is marked for purging, and one whose Storage names
     * an Object store that the config does not have. No Library was used since the start.
     *
     * Assertions:
     *
     * The start of the checks and the queueing of the purges return meanwhile. A read waits, and succeeds as the Object store
     * answers. The asset is purged then. The start warns of the other Library, which is Unreachable.
     */
    val library = another()
    val lost = testContext.setStorage(testContext.persistRepository(), "s3", """{"store": "gone"}""")
    val id = BaseDao.genId
    putInBucket(in(library)(testContext.storedName(PREVIEW.kind, id, PREVIEW.suffix)), "a photo")
    val asset = in(library)(testContext.insertAsset(testContext.makeAsset(repository = Some(library))))
    in(library) {
      testApp.service.library.recycleAssets(Set(asset.persistedId))
      testApp.service.asset.updateById(asset.persistedId, Map(FieldConst.Asset.IS_PURGED -> true))
    }

    val (asked, answers) = (new CountDownLatch(1), new CountDownLatch(1))
    val lines = LoggedLine.during {
      fileStores.answering {
        _ =>
          asked.countDown()
          answers.await(10, TimeUnit.SECONDS): Unit
          None
      } {
        fileStores.start()
        testApp.service.purge.requeuePurgePending()
        asked.await(10, TimeUnit.SECONDS) shouldBe true
        fileStores.stateOf(library) shouldBe StorageState.NotChecked

        switchContextRepo(library)
        val (reading, failure) = onAnotherThread {
          testApp.service.fileStore.getImage(id, PREVIEW).data shouldBe "a photo".getBytes: Unit
        }
        soon(reading.getState shouldBe Thread.State.TIMED_WAITING)
        answers.countDown()
        joined(reading)
        failure.get.foreach(throw _)
      }
      soon(testContext.storedAsset(asset.persistedId) shouldBe None)
    }

    fileStores.stateOf(lost) should matchPattern { case StorageState.Unreachable(Reason.NotConfigured, _) => }
    lines.count(line => line.level == Level.WARN && line.message.contains(lost.persistedId)) shouldBe 1
  }

  test("A photo waits for another duplicate check only where its copy may be readable later") {

    /**
     * Setup:
     *
     * A photo paired with its copy waits for another check, in which the Object store does not give the file of the copy. It asks
     * for fewer requests, is out of order, breaks off in the middle, refuses this file alone, or does not have it.
     *
     * Assertions:
     *
     * The Library stays Reachable. After a failure that may pass, the photo keeps its pair and still waits. Without a file, or
     * with one that is refused, it has no pair and waits no more.
     *
     * Edge cases:
     *
     * Once the Object store gives the file, the next check of the photo pairs them again.
     */
    val picture = BurstFrames.frame(0, scale = 0.2)
    val List(asset, copy) = List.fill(2) {
      val asset = photo()
      testApp.service.fileStore.addAsset(AssetWithData(asset, testApp.service.staging.stage(picture)))
      asset
    }: @unchecked
    def check(): Unit = {
      set(asset, "needs_duplicate_check = TRUE")
      testApp.service.nearDuplicateCheck.start(testContext.repository.persistedId)
      soon(testApp.service.nearDuplicateCheck.isIdle shouldBe true)
    }
    def found = (stored.map(_._1), read(dao.getWaiting).toSet)
    val paired = Set(ids(asset, copy))
    val original = testContext.storedOriginal(copy)

    val cases = List[(String, () => HttpExecuteResponse, Boolean)](
      ("throttled", () => InterceptedHttp.refusal(503, "SlowDown"), true),
      ("out of order", () => InterceptedHttp.refusal(500, "InternalError"), true),
      ("breaking off", () => InterceptedHttp.breakingOff(picture.take(1000), picture.length), true),
      ("refused", () => InterceptedHttp.refusal(403, "AccessDenied"), false),
      ("missing", () => InterceptedHttp.refusal(404, "NoSuchKey"), false)
    )
    for ((name, answer, mayPass) <- cases) withClue(s"$name: ") {
      check()
      found shouldBe (paired, Set.empty)

      fileStores.answering(request => Option.when(request.encodedPath.endsWith(original))(answer()))(check())
      found shouldBe (if (mayPass) (paired, ids(asset)) else (Set.empty, Set.empty))
      isUnreachable() shouldBe false
    }

    check()
    found shouldBe (paired, Set.empty)
  }
}
