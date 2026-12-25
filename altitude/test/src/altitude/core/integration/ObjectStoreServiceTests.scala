package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.InterceptedHttp
import altitude.test.InterceptedHttp.refusal
import altitude.test.TestContext
import altitude.test.TestObjectStore
import java.io.IOException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.HttpExecuteResponse
import software.amazon.awssdk.http.SdkHttpMethod
import software.amazon.awssdk.http.SdkHttpRequest
import software.amazon.awssdk.http.SdkHttpResponse
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload
import software.amazon.awssdk.services.s3.model.CompletedPart
import software.amazon.awssdk.services.s3.model.S3Exception

import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.util.Random
import scala.util.Using

import altitude.core.Altitude
import altitude.core.NotFoundException
import altitude.core.ObjectStoreException
import altitude.core.ObjectStoreException.Reason
import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.AssetWithData
import altitude.core.service.filestore.FileStoreService
import altitude.core.service.filestore.ObjectStore
import altitude.core.service.filestore.ObjectStoreService
import altitude.core.service.filestore.StorageGate

@DoNotDiscover class ObjectStoreServiceTests(override val testApp: Altitude) extends OnObjectStore with FileStoreCases {
  // The least that AWS takes for a part that is not the last
  private val PART_BYTES = 5 * 1024 * 1024

  override protected def store: FileStoreService = testApp.service.fileStore

  override protected def withFailingStore(test: FileStoreService => Unit): Unit =
    withStore(withoutBucket)((failing, _) => test(failing))

  override protected def withFailingDeletes(assetId: String, faceId: String)(test: FileStoreService => Unit): Unit =
    withStore(answer = request => Option.when(request.method == SdkHttpMethod.DELETE)(refusal(403, "AccessDenied"))) {
      (failing, _) => test(failing)
    }

  private type Answer = SdkHttpRequest => Option[HttpExecuteResponse]

  private def withoutBucket: ObjectStore = TestObjectStore.like(objectStore, bucket = Some(s"${objectStore.bucket}-missing"))

  /** Runs `test` with a store over the tests' Object store, or another, and the HTTP client between the two */
  private def withStore[A](objectStore: ObjectStore = objectStore, answer: Answer = _ => None, connections: Int = 10)(
      test: (ObjectStoreService, InterceptedHttp) => A): A = {
    val http = InterceptedHttp(ObjectStoreService.http(connections))(answer)
    Using.resource(ObjectStoreService(testApp, objectStore, http, Open, partBytes = PART_BYTES))(test(_, http))
  }

  /** Lets every request through, so that a test sees what the Object store makes of it */
  private object Open extends StorageGate {
    override def requireReachable(libraryId: String): Unit = ()
    override def requestFailed(libraryId: String, reason: Reason): Unit = ()
    override def stored(libraryId: String): Unit = ()
  }

  private def newAsset(fileName: String = TestContext.randomFileName): Asset =
    testContext.makeAsset(filename = fileName).copy(id = Some(BaseDao.genId))

  private def staged(bytes: Array[Byte]): Path = testApp.service.staging.stage(bytes)

  private def nameOf(asset: Asset): String = testContext.storedName("files", asset.persistedId)

  /** The number of the part that the request uploads, if it uploads one */
  private def partOf(request: SdkHttpRequest): Option[String] =
    request.firstMatchingRawQueryParameter("partNumber").toScala.filter(_ => request.method == SdkHttpMethod.PUT)

  test("A large original goes up in parts and arrives intact, with its file name and type") {

    /**
     * Setup:
     *
     * An original of a little more than one part, one of a few bytes, and one with a name of 255 letters that are three bytes
     * each. The names are not English.
     *
     * Assertions:
     *
     * The large one goes up in two parts and the others whole, each part with the checksum of its bytes. Each reads back as it
     * was, also across the border of the parts, and its staged file is gone. The Object store has its media type, and its file
     * name as metadata.
     *
     * Edge cases:
     *
     * Of the name that is too long for metadata, there is the beginning. The Object store refuses an upload whose bytes are not
     * those of its checksum, and stores nothing of it.
     */
    val large = Random.nextBytes(PART_BYTES + 100000)
    val originals = List(
      (newAsset("Été à la plage – 日本.jpg"), large, 2),
      (newAsset("Привет 🙂 100%.png"), Array[Byte](1, 2, 3), 0),
      (newAsset("写" * 251 + ".jpg"), Array[Byte](4), 0))

    for ((asset, bytes, parts) <- originals) withClue(s"${asset.fileName}: ") {
      withStore() {
        (store, http) =>
          val file = staged(bytes)
          store.addAsset(AssetWithData(asset, file))
          Files.exists(file) shouldBe false

          http.requests.flatMap(partOf) should have size parts
          val uploads = http.requests.filter(_.method == SdkHttpMethod.PUT)
          uploads should have size math.max(parts, 1)
          all(uploads.map(_.firstMatchingHeader("Content-MD5").isPresent)) shouldBe true

          Using.resource(store.openOriginal(asset.persistedId)) {
            original =>
              original.size shouldBe bytes.length
              val border = math.max(0, math.min(PART_BYTES, bytes.length) - 10)
              for ((start, length) <- List((0, bytes.length), (border, bytes.length - border)))
                Using.resource(original.stream(start, length))(_.readAllBytes()).sameElements(bytes.drop(start)) shouldBe true
          }
      }
      val head = inBucket(_.headObject(_.bucket(objectStore.bucket).key(nameOf(asset)): Unit))
      head.contentType shouldBe asset.assetType.mime
      val fileName = head.metadata.asScala("file-name")
      fileName.length should be < 2000
      val decoded = URLDecoder.decode(fileName, UTF_8)
      if (asset.fileName.startsWith("写")) {
        asset.fileName should startWith(decoded)
        decoded.length should be > 200
      } else decoded shouldBe asset.fileName
    }

    val damaged = nameOf(newAsset())
    val refused = intercept[S3Exception](inBucket {
      _.putObject(
        _.bucket(objectStore.bucket).key(damaged).contentMD5("XUFAKrxLKna5cZ2REBfFkg=="): Unit,
        RequestBody.fromString("not hello"))
    })
    refused.awsErrorDetails.errorCode shouldBe "BadDigest"
    objects should not contain damaged
  }

  test("An upload in parts that fails leaves no part behind and keeps the staged file") {

    /**
     * Setup:
     *
     * An original of two parts. The Object store refuses the second, refuses to put the two together, or the thread is
     * interrupted as it sends the second.
     *
     * Assertions:
     *
     * Each time the original fails with a `StorageException`. The Object store has neither the original nor an upload under way,
     * and the staged file is there.
     *
     * Edge cases:
     *
     * The thread is still interrupted afterwards, and only then. The failure does not say that the Object store is out of reach.
     */
    val asset = newAsset()
    val file = staged(Random.nextBytes(PART_BYTES + 10))
    val failures = List[(String, Answer)](
      "refused part" -> (request => Option.when(partOf(request).contains("2"))(refusal(403, "AccessDenied"))),
      "refused completion" -> (request => Option.when(isCompletion(request))(refusal(400, "InvalidPart"))),
      "interrupted" -> {
        request =>
          if (partOf(request).contains("2")) Thread.currentThread().interrupt()
          None
      }
    )
    for ((name, answer) <- failures) withClue(s"$name: ") {
      withStore(answer = answer) {
        (store, _) =>
          val failure = intercept[ObjectStoreException](store.addAsset(AssetWithData(asset, file)))
          Thread.interrupted() shouldBe (name == "interrupted")
          failure.reason should not be Reason.Unreachable
      }
      objects shouldBe empty
      inBucket(_.listMultipartUploads(_.bucket(objectStore.bucket).prefix(nameOf(asset)): Unit)).uploads.asScala shouldBe empty
      Files.size(file) shouldBe PART_BYTES + 10
    }
  }

  test("An original whose parts were put together is stored, though the answer was lost") {

    /**
     * Setup:
     *
     * Two originals of two parts. The Object store puts the parts together, and the connection is lost before it answers. The
     * client then asks again: the connection is lost each time, or the Object store no longer knows the upload.
     *
     * Assertions:
     *
     * Each original is stored, reads back whole, and its staged file is gone. Its parts went up once and nothing was aborted.
     */
    val answers = List[(String, () => HttpExecuteResponse)](
      "no answer" -> (() => throw new IOException("Cut off by the test")),
      "unknown upload" -> (() => refusal(404, "NoSuchUpload")))
    for ((name, answer) <- answers) withClue(s"$name: ") {
      val asset = newAsset()
      val bytes = Random.nextBytes(PART_BYTES + 10)
      val file = staged(bytes)
      val isStored = new AtomicBoolean(false)
      withStore(answer = request =>
        Option.when(isCompletion(request)) {
          if (isStored.compareAndSet(false, true)) complete(asset, request.firstMatchingRawQueryParameter("uploadId").get)
          answer()
        }) {
        (store, http) =>
          store.addAsset(AssetWithData(asset, file))
          http.requests.flatMap(partOf) should have size 2
          http.requests.map(_.method) should not contain SdkHttpMethod.DELETE
      }
      Files.exists(file) shouldBe false
      Using.resource(store.openOriginal(asset.persistedId)) {
        original => Using.resource(original.stream(0, original.size))(_.readAllBytes()).sameElements(bytes) shouldBe true
      }
    }
  }

  private def isCompletion(request: SdkHttpRequest): Boolean =
    request.method == SdkHttpMethod.POST && request.firstMatchingRawQueryParameter("uploadId").isPresent

  /** Has the Object store put the parts of the asset's original together */
  private def complete(asset: Asset, uploadId: String): Unit = inBucket {
    client =>
      val (bucket, name) = (objectStore.bucket, nameOf(asset))
      val parts = client
        .listParts(_.bucket(bucket).key(name).uploadId(uploadId): Unit)
        .parts
        .asScala
        .map(part => CompletedPart.builder().partNumber(part.partNumber).eTag(part.eTag).build())
      val upload = CompletedMultipartUpload.builder().parts(parts.asJava).build()
      client.completeMultipartUpload(_.bucket(bucket).key(name).uploadId(uploadId).multipartUpload(upload): Unit)
  }

  test("A failure tells what is wrong with the Object store, and is never taken for a missing file") {

    /**
     * Setup:
     *
     * An asset with an original and a Preview, and stores that cannot reach them: with a wrong secret key, a bucket that is not
     * there, an address where nothing listens, and an Object store that asks for fewer requests or is out of order.
     *
     * Assertions:
     *
     * Opening the original, reading the Preview, listing, writing and deleting each fail with an `ObjectStoreException` with the
     * reason. It names the Object store, the bucket and the object, and neither key. The dead address fails within seconds.
     *
     * Edge cases:
     *
     * One request too many is sent again, and then succeeds. An answer that does not say how large the original is fails too.
     */
    val asset = newAsset()
    val (id, preview) = (asset.persistedId, AssetImage.Preview(None))
    store.addAsset(AssetWithData(asset, staged(Array[Byte](1, 2))))
    store.addImage(id, preview, Array[Byte](3))
    val calls = List[(String, FileStoreService => Any)](
      "openOriginal" -> (_.openOriginal(id)),
      "getImage" -> (_.getImage(id, preview)),
      "namesOf" -> (_.namesOf(id, preview.kind)),
      "addImage" -> (_.addImage(id, preview, Array[Byte](4))),
      "deleteImage" -> (_.deleteImage(id, preview))
    )

    val wrong = List[(Reason, ObjectStore, Answer)](
      (Reason.Refused, TestObjectStore.like(objectStore, secretKey = Some("a wrong secret")), _ => None),
      (Reason.BucketMissing, withoutBucket, _ => None),
      (Reason.Unreachable, TestObjectStore.like(objectStore, endpoint = Some("http://127.0.0.1:1")), _ => None),
      (Reason.Throttled, objectStore, _ => Some(refusal(503, "SlowDown"))),
      (Reason.Unreachable, objectStore, _ => Some(refusal(500, "InternalError")))
    )
    for ((reason, objectStore, answer) <- wrong)
      withStore(objectStore, answer) {
        (store, _) =>
          for ((name, call) <- calls) withClue(s"$name, $reason: ") {
            val start = System.nanoTime
            val failure = intercept[ObjectStoreException](call(store))
            failure.reason shouldBe reason
            failure.msg should (include(objectStore.name).and(include(objectStore.bucket)).and(include(id)))
            failure.msg should (not.include(objectStore.accessKey).and(not).include(objectStore.secretKey))
            TimeUnit.NANOSECONDS.toSeconds(System.nanoTime - start) should be < 15L
          }
      }

    val asked = new AtomicInteger(0)
    withStore(answer = _ => Option.when(asked.incrementAndGet() == 1)(refusal(503, "SlowDown"))) {
      (store, _) => store.getImage(id, preview).data shouldBe Array[Byte](3)
    }
    asked.get shouldBe 2

    val unsized = HttpExecuteResponse.builder().response(SdkHttpResponse.builder().statusCode(200).build()).build()
    withStore(answer = _ => Some(unsized))((store, _) => intercept[ObjectStoreException](store.openOriginal(id)))
  }

  test("Settings meant for other software that uses Amazon's client do not redirect requests") {

    /**
     * Setup:
     *
     * What Amazon's client can take its address from, one at a time: system properties for another address, for dual-stack and
     * for FIPS endpoints, each of which it reads together with an environment variable, and a profile file with another address.
     * A store at AWS, for which the test answers, and one on the tests' Object store.
     *
     * Assertions:
     *
     * Each request of the first goes to its bucket at AWS in the region of the config. The second writes and reads an image.
     */
    val aws = ObjectStore("aws", None, "eu-central-1", "my-photos", "an access key", "a secret key", isPathStyle = false)
    val (id, preview) = (BaseDao.genId, AssetImage.Preview(None))
    val elsewhere = "http://elsewhere.example.com"
    val profile = Files.writeString(Files.createTempFile("aws-config", null), s"[default]\nendpoint_url = $elsewhere")
    val settings = List(
      "aws.endpointUrl" -> elsewhere,
      "aws.endpointUrlS3" -> elsewhere,
      "aws.useDualstackEndpoint" -> "true",
      "aws.useFipsEndpoint" -> "true",
      "aws.configFile" -> profile.toString
    )

    try
      for (setting <- settings) withClue(s"$setting: ") {
        IntegrationTestUtil.withSystemProperties(setting) {
          withStore(aws, _ => Some(refusal(404, "NoSuchKey"))) {
            (store, http) =>
              intercept[NotFoundException](store.getImage(id, preview))
              http.requests.map(request => (request.protocol, request.host)) shouldBe
                List(("https", "my-photos.s3.eu-central-1.amazonaws.com"))
          }
          withStore() {
            (store, _) =>
              store.addImage(id, preview, Array[Byte](1))
              store.getImage(id, preview).data shouldBe Array[Byte](1)
          }
        }
      }
    finally Files.delete(profile)
  }

  test("A stream that is closed early frees its connection, and one that the Object store ends too soon fails") {

    /**
     * Setup:
     *
     * An original of a megabyte in a store that has a single connection. Then an Object store that sends fewer bytes than it
     * says, and one that sends the whole of an original of which a part was asked for.
     *
     * Assertions:
     *
     * A stream is closed after a few bytes, twice, and the original can still be read to its end. A read of too few bytes, and
     * one of others than were asked for, is a `StorageException`.
     *
     * Edge cases:
     *
     * A stream of no bytes asks nothing of the Object store.
     */
    val asset = newAsset()
    val bytes = Random.nextBytes(1024 * 1024)
    withStore(connections = 1) {
      (store, http) =>
        store.addAsset(AssetWithData(asset, staged(bytes)))
        Using.resource(store.openOriginal(asset.persistedId)) {
          original =>
            for (_ <- 1 to 2)
              Using.resource(original.stream(5, bytes.length - 5))(_.readNBytes(10)) shouldBe bytes.slice(5, 15)
            Using.resource(original.stream(0, bytes.length))(_.readAllBytes()).sameElements(bytes) shouldBe true

            val before = http.requests.size
            Using.resource(original.stream(7, 0))(_.read()) shouldBe -1
            http.requests should have size before
        }
    }

    val answers = List(
      "too few" -> InterceptedHttp.response(206, Array[Byte](1, 2, 3), length = Some(10)),
      "too many" -> InterceptedHttp.response(200, new Array[Byte](bytes.length)))
    for ((name, answer) <- answers) withClue(s"$name: ") {
      withStore(answer = request => Option.when(request.method == SdkHttpMethod.GET)(answer)) {
        (store, _) =>
          val original = store.openOriginal(asset.persistedId)
          intercept[StorageException](Using.resource(original.stream(0, 10))(_.readAllBytes()))
      }
    }
  }

  test("Face images go up several at once, and none is still on its way once one has failed") {

    /**
     * Setup:
     *
     * Forty Faces, each with an image, in an Object store that answers a first write only once a second is under way. Then in one
     * that refuses the tenth write while the first is still on its way.
     *
     * Assertions:
     *
     * At first all forty images are stored, never more than the bound at once. The refusal fails the write with a
     * `StorageException`. No request is under way by then and none follows. The calling thread's Library is still bound.
     */
    val faces = List.fill(40) {
      val (face, image) = TestContext.detection(TestContext.unitVector(1))
      (face.copy(id = Some(BaseDao.genId)), image)
    }
    val together = new CountDownLatch(2)
    val most = new AtomicInteger(0)
    lazy val http: InterceptedHttp = InterceptedHttp(ObjectStoreService.http(connections = 20)) {
      _ =>
        most.accumulateAndGet(http.underWay.get, math.max(_, _))
        together.countDown()
        together.await(5, TimeUnit.SECONDS) shouldBe true
        None
    }
    Using.resource(ObjectStoreService(testApp, objectStore, http, Open))(_.addFaces(faces))
    objects should have size 40
    most.get should ((be > 1).and(be <= ObjectStoreService.FACE_IMAGE_WRITERS))

    val all = new CountDownLatch(40)
    withStore(answer = _ => {
      val number = 41 - all.synchronized { val left = all.getCount; all.countDown(); left }
      if (number == 1) all.await(500, TimeUnit.MILLISECONDS): Unit
      Option.when(number == 10)(refusal(403, "AccessDenied"))
    }) {
      (store, http) =>
        intercept[StorageException](store.addFaces(faces))
        http.underWay.get shouldBe 0
        val sent = http.requests.size
        sent should be < 40
        // Nothing signals that no request follows: longer than one takes
        Thread.sleep(200)
        http.requests should have size sent
    }
    RequestContext.getRepository.id shouldBe testContext.repository.id
  }
}
