package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import altitude.test.TestRawFiles
import altitude.test.TestRawFiles.COLOR_FILTER_ARRAY
import altitude.test.TestRawFiles.Directory
import altitude.test.TestRawFiles.Longs
import altitude.test.TestVideos
import ch.qos.logback.classic.Level
import com.drew.metadata.exif.ExifDirectoryBase.TAG_IMAGE_HEIGHT
import com.drew.metadata.exif.ExifDirectoryBase.TAG_IMAGE_WIDTH
import com.drew.metadata.exif.ExifDirectoryBase.TAG_MAKE
import com.drew.metadata.exif.ExifDirectoryBase.TAG_ORIENTATION
import com.drew.metadata.exif.ExifDirectoryBase.TAG_PHOTOMETRIC_INTERPRETATION
import com.drew.metadata.exif.ExifDirectoryBase.TAG_SUB_IFD_OFFSET
import com.drew.metadata.exif.PanasonicRawIFD0Directory.TagSensorBottomBorder
import com.drew.metadata.exif.PanasonicRawIFD0Directory.TagSensorLeftBorder
import com.drew.metadata.exif.PanasonicRawIFD0Directory.TagSensorRightBorder
import com.drew.metadata.exif.PanasonicRawIFD0Directory.TagSensorTopBorder
import com.drew.metadata.exif.makernotes.CanonMakernoteDirectory.TAG_SENSOR_INFO_ARRAY
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.IndexColorModel
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.metadata.IIOMetadataNode
import org.apache.pekko.NotUsed
import org.apache.pekko.stream.ActorAttributes
import org.apache.pekko.stream.Materializer.matFromSystem
import org.apache.pekko.stream.Supervision
import org.apache.pekko.stream.scaladsl.Flow
import org.apache.pekko.stream.scaladsl.Sink
import org.apache.pekko.stream.scaladsl.Source
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc
import org.scalatest.DoNotDiscover
import org.scalatest.LoneElement.*
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*
import scala.util.Try

import altitude.core.Altitude
import altitude.core.Api
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.ImageException
import altitude.core.ImportDestinationException
import altitude.core.NoCameraPictureException
import altitude.core.NotFoundException
import altitude.core.QueueRefusedException
import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.UnsupportedMediaTypeException
import altitude.core.VideoException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.AssetType
import altitude.core.models.AssetVersion
import altitude.core.models.AssetWithData
import altitude.core.models.ExtractedMetadata
import altitude.core.models.Feature
import altitude.core.models.Folder
import altitude.core.models.Import
import altitude.core.models.ImportFile
import altitude.core.models.ImportOrigin
import altitude.core.models.ImportOutcome
import altitude.core.models.ImportSource
import altitude.core.models.Person
import altitude.core.models.RawFormat
import altitude.core.models.Repository
import altitude.core.models.Stats
import altitude.core.models.VersionSource
import altitude.core.pipeline.PipelineTypes.InvalidAsset
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineTypes.TAssetOrInvalidWithContext
import altitude.core.pipeline.PipelineTypes.TDataAssetOrInvalidWithContext
import altitude.core.pipeline.PipelineUtils
import altitude.core.pipeline.QueuedPipeline
import altitude.core.pipeline.flows.FileStoreFlow
import altitude.core.pipeline.sinks.AssetSeqOutputSink
import altitude.core.pipeline.sinks.VoidAssetSink
import altitude.core.service.ImportPipelineService
import altitude.core.util.ImageUtil
import altitude.core.util.Query
import altitude.core.util.RawFile

@DoNotDiscover class ImportPipelineServiceTests(override val testApp: Altitude) extends IntegrationTestCore {

  private def eventually[T](f: => T): T =
    Eventually.eventually(Eventually.timeout(Span(60, Seconds)), Eventually.interval(Span(200, Millis)))(f)

  /** How many assets of the repository have finished importing */
  private def importedCount(repositoryId: String = testContext.repository.persistedId): Int = testApp.txManager.asReadOnly {
    query("SELECT count(*) AS n FROM asset WHERE repository_id = ? AND is_pipeline_processed = ?", repositoryId, true)
      .head("n")
      .toString
      .toInt
  }

  /** Runs the assets through the import pipeline, each in its own context, and hands back every result */
  private def runPipeline(assets: (AssetWithData, PipelineContext)*): Seq[TAssetOrInvalidWithContext] =
    Await.result(testApp.service.importPipeline.run(Source(assets.toList), AssetSeqOutputSink()), Duration.Inf)

  /** Bytes no image reader takes, staged under a JPEG asset, as an upload with a misleading type would arrive */
  private def notAnImage(): AssetWithData =
    AssetWithData(
      testContext.makeAsset().copy(assetType = AssetType("image", "jpeg", "image/jpeg")),
      testApp.service.staging.stage("not an image".getBytes))

  /**
   * A queue over a flow that fails its stream on the element "bad" (its stage stops, where the import's stages resume) and
   * records every other element
   */
  private def failingQueue(
      restartOnFailure: Boolean,
      passed: ConcurrentLinkedQueue[String],
      whenFailed: () => Unit = () => ()): QueuedPipeline[String] =
    val flow = Flow[String]
      .map {
        element =>
          if element == "bad" then throw RuntimeException("Failed by the test")
          passed.add(element)
          element
      }
      .withAttributes(ActorAttributes.supervisionStrategy(Supervision.stoppingDecider))

    QueuedPipeline[String](
      "test",
      flow,
      describe = identity,
      bufferSize = 2,
      shutdownTimeout = () => 30.seconds,
      restartOnFailure = restartOnFailure,
      whenFailed = whenFailed)(using testApp.actorSystem)

  /**
   * A queue with a buffer of two over a flow that holds every element until the gate opens, and then records it. `entered` is
   * told of each element as the flow takes it, one at a time.
   */
  private def gatedQueue(
      gate: Promise[Unit],
      passed: ConcurrentLinkedQueue[String],
      drainLimit: FiniteDuration = 30.seconds,
      entered: String => Unit = _ => ()): QueuedPipeline[String] =
    val flow = Flow[String].mapAsync(1) {
      element =>
        entered(element)
        gate.future.map {
          _ =>
            passed.add(element)
            element
        }(scala.concurrent.ExecutionContext.global)
    }
    QueuedPipeline[String](
      "test",
      flow,
      describe = identity,
      bufferSize = 2,
      shutdownTimeout = () => drainLimit,
      restartOnFailure = false)(using testApp.actorSystem)

  /** The pipeline's result for the asset of a file name, imported or dropped */
  private def resultFor(results: Seq[TAssetOrInvalidWithContext], fileName: String): TAssetOrInvalidWithContext =
    results.find(_._1.fold(_.fileName, _.payload.fileName) == fileName).get

  /** How many rows of the table belong to the test's repository */
  private def rowCount(table: String): Int = testApp.txManager.asReadOnly {
    query(s"SELECT count(*) AS n FROM $table WHERE repository_id = ?", testContext.repository.persistedId)
      .head("n")
      .toString
      .toInt
  }

  /** Has what is marked for purging purged, as the daily job does, until the test's repository has that many asset rows */
  private def purgeAllBut(assets: Int): Unit = {
    testApp.service.purge.requeuePurgePending()
    eventually(rowCount("asset") shouldBe assets)
  }

  /** A staged copy of an import fixture, its checksum the file's own, in the test's context */
  private def staged(relPath: String): (AssetWithData, PipelineContext) =
    (
      testContext.convImportAsset2dataAsset(IntegrationTestUtil.getImportAsset(relPath)),
      PipelineContext(testContext.repository, Some(testContext.user)))

  /** The asset a single run imported, or the test fails with the cause it was dropped for */
  private def imported(results: Seq[TAssetOrInvalidWithContext]): Asset = results match {
    case Seq((Left(asset), _)) => asset
    case other => fail(s"Expected one imported asset: $other")
  }

  /** The asset a single run dropped */
  private def dropped(results: Seq[TAssetOrInvalidWithContext]): InvalidAsset = results match {
    case Seq((Right(invalid), _)) => invalid
    case other => fail(s"Expected one dropped asset: $other")
  }

  test("Shutdown waits for the assets the queue has accepted") {

    /**
     * Setup:
     *
     * A new `ImportPipelineService` with six staged random images accepted into its queue, then shut down.
     *
     * Assertions:
     *
     * By the time shutdown returns, all six are pipeline-processed.
     */
    val batchSize = 6
    val pipeline = ImportPipelineService(testApp)
    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))

    val offers = (1 to batchSize).map(_ => pipeline.addToQueue((testContext.makeAssetWithData(), pipelineContext)))
    Await.result(Future.sequence(offers)(implicitly, scala.concurrent.ExecutionContext.global), 30.seconds)

    pipeline.shutdown()
    importedCount() shouldBe batchSize
  }

  test("A stopped import queue rejects new offers and deletes the staged upload") {

    /**
     * Setup:
     *
     * A new import queue, shut down, then offered a staged random image.
     *
     * Assertions:
     *
     * The offer fails with `QueueRefusedException`, and the staged file is gone.
     */
    val pipeline = ImportPipelineService(testApp)
    pipeline.shutdown()

    val upload = testContext.makeAssetWithData()
    intercept[QueueRefusedException] {
      Await.result(pipeline.addToQueue((upload, PipelineContext(testContext.repository, Some(testContext.user)))), 30.seconds)
    }
    Files.exists(upload.path) shouldBe false
  }

  test("With restart enabled, a failed import stream restarts and processes later offers") {

    /**
     * Setup:
     *
     * A queue with restart on, offered an element that fails its stream, then a good one, offered again until it comes out (an
     * offer during the restart's backoff is refused, and one the failing stream took is lost).
     *
     * Assertions:
     *
     * The good element comes out of the flow, from the restarted stream.
     */
    val passed = ConcurrentLinkedQueue[String]()
    val pipeline = failingQueue(restartOnFailure = true, passed)

    Await.result(pipeline.offer("bad"), 10.seconds)
    eventually {
      Try(Await.result(pipeline.offer("good"), 10.seconds))
      passed.asScala should contain("good")
    }
    pipeline.shutdown()
  }

  test("With restart disabled, a failed import stream stays down and rejects later offers") {

    /**
     * Setup:
     *
     * A queue with restart off, offered an element that fails its stream, then a good one, offered again until refused.
     *
     * Assertions:
     *
     * The good element's offer fails with `QueueRefusedException`, and nothing came out of the flow.
     */
    val passed = ConcurrentLinkedQueue[String]()
    val pipeline = failingQueue(restartOnFailure = false, passed)

    Await.result(pipeline.offer("bad"), 10.seconds)
    eventually {
      intercept[QueueRefusedException](Await.result(pipeline.offer("good"), 10.seconds))
    }
    passed shouldBe empty
    pipeline.shutdown()
  }

  test("Shutdown returns immediately during the restart delay") {

    /**
     * Setup:
     *
     * A queue with restart on and a 30-second drain limit, offered an element that fails its stream, then good ones until one is
     * refused, so the stream is waiting out its backoff; then shut down.
     *
     * Assertions:
     *
     * Shutdown returns well within the drain limit.
     */
    val pipeline = failingQueue(restartOnFailure = true, ConcurrentLinkedQueue[String]())

    Await.result(pipeline.offer("bad"), 10.seconds)
    eventually {
      intercept[QueueRefusedException](Await.result(pipeline.offer("good"), 10.seconds))
    }

    val started = System.nanoTime()
    pipeline.shutdown()
    (System.nanoTime() - started).nanos should be < 5.seconds
  }

  test("Concurrent offers beyond queue capacity wait and are all processed") {

    /**
     * Setup:
     *
     * A queue with a buffer of two over a flow that holds every element until a gate opens. A hundred elements offered before the
     * gate opens, far more than the queue holds.
     *
     * Assertions:
     *
     * While the gate is shut no offer has failed and some are still waiting. Once it opens, every offer succeeds and every
     * element comes out in the order offered.
     *
     * Edge cases:
     *
     * Once shut down, the queue refuses the next offer with `QueueRefusedException` rather than leaving it waiting.
     */
    val gate = Promise[Unit]()
    val passed = ConcurrentLinkedQueue[String]()
    val pipeline = gatedQueue(gate, passed)

    val elements = (1 to 100).map(n => s"element $n")
    val offers = elements.map(pipeline.offer)

    // Long enough for the queue to have refused the offers it has no room for, if it refuses any
    Thread.sleep(500)
    offers.flatMap(_.value).filter(_.isFailure) shouldBe empty
    offers.count(!_.isCompleted) should be > 0

    gate.success(())
    Await.result(Future.sequence(offers)(implicitly, scala.concurrent.ExecutionContext.global), 30.seconds)
    eventually {
      passed.asScala.toList shouldBe elements.toList
    }

    pipeline.shutdown()
    intercept[QueueRefusedException](Await.result(pipeline.offer("late"), 10.seconds))
  }

  test("Later offers cannot overtake earlier ones waiting for room in the queue") {

    /**
     * Setup:
     *
     * A queue with a buffer of two over a flow that holds every element until a gate opens, given more elements than it holds
     * while the gate is shut. Then three elements offered together, the first of which waits for room, and one offered alone
     * after that call.
     *
     * Assertions:
     *
     * Once the gate opens, every element comes out in the order of the calls: the three together before the one after them.
     */
    val gate = Promise[Unit]()
    val passed = ConcurrentLinkedQueue[String]()
    val pipeline = gatedQueue(gate, passed)
    val filling = (1 to 10).map(n => s"filling $n")
    filling.foreach(pipeline.offer)

    val together = List("together 1", "together 2", "together 3")
    pipeline.offerAll(together, left = "the test fails"): Unit
    val after = pipeline.offer("after")

    gate.success(())
    Await.result(after, 30.seconds)
    eventually(passed.asScala.toList shouldBe filling ++ together :+ "after")
    pipeline.shutdown()
  }

  test("offerAll answers 0 when every element is queued, and the number offered once the queue is closed") {

    /**
     * Setup:
     *
     * A queue that is offered three elements together and then shut down, which drains it. Two more are then offered together.
     *
     * Assertions:
     *
     * The first call answers 0, and its three elements have come out of the flow. The second answers 2.
     */
    val passed = ConcurrentLinkedQueue[String]()
    val pipeline = failingQueue(restartOnFailure = false, passed)
    val queued = List("a", "b", "c")

    Await.result(pipeline.offerAll(queued, left = "the test fails"), 10.seconds) shouldBe 0
    pipeline.shutdown()
    passed.asScala.toList shouldBe queued

    Await.result(pipeline.offerAll(List("d", "e"), left = "the test counts them"), 10.seconds) shouldBe 2
  }

  test("offerAll answers how many elements are left when the queue closes midway") {

    /**
     * Setup:
     *
     * A queue with no time to drain, over a flow that holds every element until a gate opens. It is offered a hundred elements
     * together, far more than it holds. Once the flow has the first, the queue is shut down, and then the gate opens.
     *
     * Assertions:
     *
     * The call answers a number above 0 and below 100. All but that many of the hundred come out of the flow, in the order
     * offered, so the ones not taken are the last.
     */
    val gate = Promise[Unit]()
    val passed = ConcurrentLinkedQueue[String]()
    val entered = ConcurrentLinkedQueue[String]()
    val pipeline = gatedQueue(gate, passed, drainLimit = Duration.Zero, entered = entered.add(_): Unit)
    val elements = (1 to 100).map(n => s"element $n").toList

    val answer = pipeline.offerAll(elements, left = "the test counts them")
    eventually(entered.asScala should contain(elements.head))
    pipeline.shutdown()
    gate.success(())

    val unqueued = Await.result(answer, 30.seconds)
    unqueued should ((be > 0).and(be < elements.size))
    eventually(passed.asScala.toList shouldBe elements.dropRight(unqueued))
  }

  test("whenFailed runs once when the stream fails, and what it throws does not replace the failure") {

    /**
     * Setup:
     *
     * A queue with restart off, whose `whenFailed` counts its calls and then throws. It is offered an element that fails its
     * stream, then a good one until that is refused, and is then shut down.
     *
     * Assertions:
     *
     * `whenFailed` has run once by the time the queue is shut down.
     *
     * Edge cases:
     *
     * An ERROR line carries the failure of the stream as its cause, so what `whenFailed` threw has not taken its place.
     */
    val calls = AtomicInteger()
    val pipeline = failingQueue(
      restartOnFailure = false,
      ConcurrentLinkedQueue[String](),
      whenFailed = () =>
        calls.incrementAndGet()
        throw RuntimeException("Thrown by whenFailed"))

    LoggedLine.capturing {
      lines =>
        Await.result(pipeline.offer("bad"), 10.seconds)
        eventually {
          lines().filter(_.level == Level.ERROR).flatMap(_.cause).map(_.getMessage) should contain("Failed by the test")
        }
    }
    eventually {
      intercept[QueueRefusedException](Await.result(pipeline.offer("good"), 10.seconds))
    }
    pipeline.shutdown()
    calls.get shouldBe 1
  }

  test("With restart enabled, whenFailed runs once for each stream that fails") {

    /**
     * Setup:
     *
     * A queue with restart on, whose `whenFailed` counts its calls. It is offered an element that fails its stream, then a good
     * one until it comes out of the restarted stream, then another that fails that stream too.
     *
     * Assertions:
     *
     * `whenFailed` has run once when the good element comes out, twice after the second failure, and still twice after the queue
     * is shut down.
     */
    val calls = AtomicInteger()
    val passed = ConcurrentLinkedQueue[String]()
    val pipeline = failingQueue(restartOnFailure = true, passed, whenFailed = () => calls.incrementAndGet(): Unit)

    Await.result(pipeline.offer("bad"), 10.seconds)
    eventually {
      Try(Await.result(pipeline.offer("good"), 10.seconds))
      passed.asScala should contain("good")
    }
    calls.get shouldBe 1

    Await.result(pipeline.offer("bad"), 10.seconds)
    eventually(calls.get shouldBe 2)
    pipeline.shutdown()
    calls.get shouldBe 2
  }

  test("whenFailed does not run when the queue is shut down or stopped") {

    /**
     * Setup:
     *
     * Four queues, each with a `whenFailed` that counts its calls, two with restart on and two with it off. Each is offered an
     * element, which comes out of the flow. Then one of each pair is shut down and the other stopped.
     *
     * Assertions:
     *
     * No `whenFailed` has run by the time its queue has ended.
     */
    val ends = List[(String, QueuedPipeline[String] => Unit)]("shutdown" -> (_.shutdown()), "stop" -> (_.stop()))
    for
      restartOnFailure <- List(false, true)
      (named, end) <- ends
    do
      val calls = AtomicInteger()
      val passed = ConcurrentLinkedQueue[String]()
      val pipeline = failingQueue(restartOnFailure, passed, whenFailed = () => calls.incrementAndGet(): Unit)

      Await.result(pipeline.offer("good"), 10.seconds)
      eventually(passed.asScala should contain("good"))
      end(pipeline)
      withClue(s"After $named, with restart ${if restartOnFailure then "on" else "off"}: ")(calls.get shouldBe 0)
  }

  test("The stage runs on the import dispatcher in the asset's Library context") {

    /**
     * Setup:
     *
     * A `PipelineUtils.stage` recording its thread and context repository, run over an asset of a second repository while the
     * test's context is the first.
     *
     * Assertions:
     *
     * The work ran on a thread of the import dispatcher, with the second repository as the context repository.
     */
    val otherRepository = testContext.persistRepository()
    val dataAsset = testContext.makeAssetWithData(Some(testContext.makeAsset(repository = Some(otherRepository))))

    var thread = ""
    var repositoryId = ""
    val recording = PipelineUtils.stage("Recording", parallelism = 1) {
      dataAsset =>
        thread = Thread.currentThread.getName
        repositoryId = RequestContext.getRepository.persistedId
        Left(dataAsset)
    }(using testApp.importDispatcher)

    val element: TDataAssetOrInvalidWithContext = (Left(dataAsset), PipelineContext(otherRepository, Some(testContext.user)))
    Await.result(
      Source.single(element).via(recording).runWith(Sink.seq)(using matFromSystem(using testApp.actorSystem)),
      30.seconds)

    thread should include("import-dispatcher")
    repositoryId shouldBe otherRepository.persistedId
  }

  test("As many originals are stored at once as there are import threads, and the assets keep their order") {

    /**
     * Setup:
     *
     * As many staged images as the import dispatcher has threads, sent through the file store's stage. None is stored before the
     * stage has begun with all of them.
     *
     * Assertions:
     *
     * Every image is stored, its staged file is gone, and the assets leave the stage in the order they entered it.
     */
    val allBegun = CyclicBarrier(testApp.importParallelism)
    class Meeting(photo: AssetWithData) extends AssetWithData(photo.asset.copy(id = Some(BaseDao.genId)), photo.path) {
      override def ownFile: Option[Path] = {
        allBegun.await(30, TimeUnit.SECONDS): Unit
        super.ownFile
      }
    }
    val photos = List.fill(testApp.importParallelism)(Meeting(testContext.makeAssetWithData()))
    val elements: List[TDataAssetOrInvalidWithContext] =
      photos.map(photo => (Left(photo), PipelineContext(testContext.repository, Some(testContext.user))))

    val passed = Await.result(
      Source(elements).via(FileStoreFlow(testApp)).runWith(Sink.seq)(using matFromSystem(using testApp.actorSystem)),
      60.seconds)

    passed.flatMap(_._1.left.toOption).map(_.asset.persistedId) shouldBe photos.map(_.asset.persistedId)
    for (photo <- photos) {
      Files.exists(testContext.storedFile(photo.asset)) shouldBe true
      Files.exists(photo.path) shouldBe false
    }
  }

  test("The stage drops an undecodable image and imports the following asset") {

    /**
     * Setup:
     *
     * Bytes no image reader takes, staged as a JPEG, followed by a staged random image, in one stream.
     *
     * Assertions:
     *
     * The first is dropped with `ImageException` and its staged file deleted; the photo behind it is imported.
     */
    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))
    val undecodable = notAnImage()
    val photo = testContext.makeAssetWithData()

    val pipelineRes = runPipeline((undecodable, pipelineContext), (photo, pipelineContext))
    pipelineRes should have size 2

    pipelineRes.head match {
      case (Right(invalid), _) => invalid.cause.failure shouldBe a[ImageException]
      case _ => fail("Expected the undecodable image to be dropped")
    }
    Files.exists(undecodable.path) shouldBe false

    pipelineRes(1) match {
      case (Left(asset), _) => testApp.service.asset.getById(asset.persistedId).isPipelineProcessed shouldBe true
      case (Right(invalid), _) => fail(s"Expected the photo to be imported: ${invalid.cause}")
    }
  }

  test("The queue drops an undecodable image and imports the following asset") {

    /**
     * Setup:
     *
     * Bytes no image reader takes, staged as a JPEG, offered to the import queue, then a staged random image.
     *
     * Assertions:
     *
     * The queue outlives the undecodable image, whose staged file is deleted, and imports the photo.
     */
    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))
    val undecodable = notAnImage()

    Await.result(testApp.service.importPipeline.addToQueue((undecodable, pipelineContext)), 30.seconds)
    Await.result(testApp.service.importPipeline.addToQueue((testContext.makeAssetWithData(), pipelineContext)), 30.seconds)

    eventually {
      importedCount() shouldBe 1
      Files.exists(undecodable.path) shouldBe false
    }
  }

  test("An asset storage failure drops that asset and lets later imports proceed") {

    /**
     * Setup:
     *
     * A second repository whose file store is broken, and one stream with an image for it and one for the test's own repository.
     *
     * Assertions:
     *
     * The first is dropped with `StorageException` and its staged file deleted; the second is imported.
     */
    val repository = testContext.repository
    val brokenRepository = testContext.persistRepository()
    breakFileStore(brokenRepository)
    // Adding a repository makes it the context one; the photo is read back from the test's own
    switchContextRepo(repository)

    val unstorable = testContext.makeAssetWithData(Some(testContext.makeAsset(repository = Some(brokenRepository))))
    val photo = testContext.makeAssetWithData(Some(testContext.makeAsset(repository = Some(repository))))

    val pipelineRes = runPipeline(
      (unstorable, PipelineContext(brokenRepository, Some(testContext.user))),
      (photo, PipelineContext(repository, Some(testContext.user))))
    pipelineRes should have size 2

    // Each repository has its own substream, so the results come in either order
    resultFor(pipelineRes, unstorable.asset.fileName) match {
      case (Right(invalid), _) => invalid.cause.failure shouldBe a[StorageException]
      case _ => fail("Expected the asset of the broken repository to be dropped")
    }
    Files.exists(unstorable.path) shouldBe false

    resultFor(pipelineRes, photo.asset.fileName) match {
      case (Left(asset), _) => testApp.service.asset.getById(asset.persistedId).isPipelineProcessed shouldBe true
      case (Right(invalid), _) => fail(s"Expected the photo to be imported: ${invalid.cause}")
    }
  }

  test("The pipeline continues after a duplicate asset error") {

    /**
     * Setup:
     *
     * Ten staged random images, the first sent twice in a row.
     *
     * Assertions:
     *
     * The run completes with ten imports and the repeated element rejected as a duplicate.
     */
    val batchSize = 10
    val dataAssets = (1 to batchSize).map(_ => testContext.makeAssetWithData())

    val dataAssetsWithDuplicate = dataAssets.head +: dataAssets

    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))
    val source = Source.fromIterator(() => dataAssetsWithDuplicate.iterator).map((_, pipelineContext))

    val pipelineResFuture: Future[Seq[TAssetOrInvalidWithContext]] =
      testApp.service.importPipeline.run(source, AssetSeqOutputSink())

    val pipelineRes = Await.result(pipelineResFuture, Duration.Inf)
    pipelineRes should have size batchSize + 1

    val validAssetsCount = pipelineRes.count {
      case (Left(asset), _) => testApp.service.asset.getById(asset.persistedId).isPipelineProcessed
      case (Right(_), _) => false
    }
    validAssetsCount shouldBe batchSize

    val invalidAssetsCount = pipelineRes.count {
      case (Right(_), _) => true
      case _ => false
    }
    invalidAssetsCount shouldBe 1

    pipelineRes(1) match {
      case (Right(invalid), _) => invalid.cause.failure shouldBe a[DuplicateException]
      case _ => fail("Expected the second element to be rejected as a duplicate")
    }
  }

  test("The pipeline skips a Video with no decodable frame and continues importing") {

    /**
     * Setup:
     *
     * A clip that probes as a two-second video but whose frames do not decode, followed by a staged random image.
     *
     * Assertions:
     *
     * The clip is dropped with `VideoException`, leaving no staged file, row, stored file or preview. The photo is imported.
     */
    val clip =
      testContext.convImportAsset2dataAsset(IntegrationTestUtil.fileToImportAsset(TestVideos.undecodable.toFile))
    val photo = testContext.makeAssetWithData()

    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))
    val source: Source[(AssetWithData, PipelineContext), NotUsed] = Source(List(clip, photo)).map((_, pipelineContext))

    val pipelineResFuture: Future[Seq[TAssetOrInvalidWithContext]] =
      testApp.service.importPipeline.run(source, AssetSeqOutputSink())

    val pipelineRes = Await.result(pipelineResFuture, Duration.Inf)
    pipelineRes should have size 2

    val droppedClip = pipelineRes.head match {
      case (Right(invalid), _) =>
        invalid.cause.failure shouldBe a[VideoException]
        invalid.payload
      case _ => fail("Expected the clip to be dropped")
    }
    Files.exists(clip.path) shouldBe false

    // The clip was persisted before its preview failed; its discard takes the row
    testApp.service.asset.queryAll(new Query(Map(FieldConst.ID -> droppedClip.persistedId))).total shouldBe 0
    Files.exists(testContext.storedFile(droppedClip)) shouldBe false
    testContext.storedImages(droppedClip.persistedId) shouldBe empty

    pipelineRes(1) match {
      case (Left(asset), _) => testApp.service.asset.getById(asset.persistedId).isPipelineProcessed shouldBe true
      case _ => fail("Expected the photo to be imported")
    }
  }

  test("With People off, an import looks for no faces and remembers that nobody looked") {

    /**
     * Setup:
     *
     * A photo of a person and a random image with nobody in it, imported with People on, then another photo of the person and
     * another random image with it off.
     *
     * Assertions:
     *
     * The first photo has its Face, its Person and the mark that faces were looked for. The two imported with People off are in
     * the Library with no Face and no mark, and there is no other Person.
     *
     * Edge cases:
     *
     * An image with nobody in it has the mark too once faces are looked for in it.
     */
    val before = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("people/keanu1.jpg"))
    testApp.service.person.getAllAssetFaces(before.persistedId) should have size 1
    testContext.isFaceScanned(before.persistedId) shouldBe true
    testContext.isFaceScanned(testContext.persistAsset().persistedId) shouldBe true

    withoutFeature(Feature.People) {
      val missed =
        List(testContext.addImportAsset(IntegrationTestUtil.getImportAsset("people/keanu2.jpg")), testContext.persistAsset())
      for (asset <- missed) {
        testApp.service.person.getAllAssetFaces(asset.persistedId) shouldBe empty
        testContext.isFaceScanned(asset.persistedId) shouldBe false
      }
      testApp.service.person.getAll should have size 1
    }
  }

  test("The pipeline stores a photo's coordinates") {

    /**
     * Setup:
     *
     * A JPEG geotagged at 33.857 N, 151.2152 E, imported.
     *
     * Assertions:
     *
     * The asset stores the coordinates as decimal degrees, and its extracted metadata keeps the raw GPS directory.
     */
    val dataAsset =
      testContext.convImportAsset2dataAsset(IntegrationTestUtil.getImportAsset("images/exif/gps-north-east.jpg"))
    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))
    val source: Source[(AssetWithData, PipelineContext), NotUsed] = Source.single(dataAsset, pipelineContext)

    val pipelineRes = Await.result(testApp.service.importPipeline.run(source, AssetSeqOutputSink()), Duration.Inf)
    pipelineRes should have size 1

    val persisted = pipelineRes.head match {
      case (Left(asset), _) => testApp.service.asset.getById(asset.persistedId)
      case (Right(invalid), _) => fail(s"Import failed: ${invalid.cause}")
    }
    persisted.latitude.get should be(33.857 +- 1e-4)
    persisted.longitude.get should be(151.2152 +- 1e-4)
    persisted.extractedMetadata.getFieldValues("GPS").get("GPS Latitude Ref") shouldBe Some("N")
  }

  test("A dropped import leaves no asset row, Face, file or newly created Person") {

    /**
     * Setup:
     *
     * A store that takes no original, then two imports: a portrait, whose Face starts a Person, and a raw file. Their images are
     * stored before the file store stage fails.
     *
     * Assertions:
     *
     * Each asset is dropped with `StorageException`, leaving no Preview, no Camera picture, no face file and no staged file. No
     * asset of the content is found. Once the store can say that it has no original, there is no asset, version, face, person or
     * search document row either.
     */
    breakFileStore(testContext.repository)
    val portrait = staged("people/woman-in-park.jpg")
    val raw = testApp.service.staging.stage(TestRawFiles.nef(1400))

    for (upload <- List(portrait, (testApp.service.intake.fileToAsset("photo.nef", raw), portrait._2))) {
      val result = dropped(runPipeline(upload))
      result.cause.failure shouldBe a[StorageException]

      testApp.service.asset.getByChecksum(upload._1.asset.checksum) shouldBe None
      testContext.storedImages(result.payload.persistedId) shouldBe empty
      testContext.faceFiles shouldBe empty
      Files.exists(upload._1.path) shouldBe false
    }

    restoreFileStore(testContext.repository)
    purgeAllBut(assets = 0)
    rowCount("asset_version") shouldBe 0
    rowCount("face") shouldBe 0
    rowCount("person") shouldBe 0
    rowCount("search_document") shouldBe 0
  }

  test("A dropped import removes the Face it added to an existing Person, including a Hidden person") {

    /**
     * Setup:
     *
     * An import that starts a Person, who is then hidden (hidden people stay matchable). Then a broken file store and a second
     * photo of the same person, which adds a Face before the file store stage fails.
     *
     * Assertions:
     *
     * The second import is dropped with `StorageException`. The Person counts one Face, still their cover, whose image is the
     * only Face image left. It is their only Face once the store can say that it has no original of the second.
     */
    val first = imported(runPipeline(staged("people/keanu1.jpg")))
    val (face, person) = testApp.service.person.getAssetFacesWithPeople(first.persistedId).head
    testApp.service.person.setVisibility(person, isHidden = true)

    breakFileStore(testContext.repository)
    dropped(runPipeline(staged("people/keanu2.jpg"))).cause.failure shouldBe a[StorageException]

    val after: Person = testApp.service.person.getPersonById(person.persistedId)
    after.numOfFaces shouldBe 1
    after.coverFaceId shouldBe Some(face.persistedId)
    testContext.faceFiles shouldBe List(testContext.storedFaceImage(face.persistedId))

    restoreFileStore(testContext.repository)
    purgeAllBut(assets = 1)
    rowCount("face") shouldBe 1
    testApp.service.person.getPersonById(person.persistedId).numOfFaces shouldBe 1
  }

  test("Reuploading a failed file succeeds after its failure clears") {

    /**
     * Setup:
     *
     * One image staged twice from the same bytes: the first copy imported while the file store is broken, the second after it is
     * restored.
     *
     * Assertions:
     *
     * The first copy is dropped with `StorageException`; the second is imported, not rejected as a duplicate.
     */
    val bytes = IntegrationTestUtil.generateRandomImagBytesBgr(dimensions = 150)
    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))
    def upload(): (AssetWithData, PipelineContext) =
      (testApp.service.intake.fileToAsset("upload.png", testApp.service.staging.stage(bytes)), pipelineContext)

    breakFileStore(testContext.repository)
    dropped(runPipeline(upload())).cause.failure shouldBe a[StorageException]

    restoreFileStore(testContext.repository)
    val asset = imported(runPipeline(upload()))
    testApp.service.asset.getById(asset.persistedId).isPipelineProcessed shouldBe true
  }

  test("A dropped duplicate leaves the existing asset untouched") {

    /**
     * Setup:
     *
     * A portrait imported, with its file, preview and a Face of a new Person; then the same file imported again.
     *
     * Assertions:
     *
     * The second import is dropped with `DuplicateException`, and the first asset keeps everything, its Person one Face.
     */
    val original = imported(runPipeline(staged("people/woman-in-park.jpg")))
    val (face, person) = testApp.service.person.getAssetFacesWithPeople(original.persistedId).head
    val filesOfOriginal = testContext.faceFiles

    dropped(runPipeline(staged("people/woman-in-park.jpg"))).cause.failure shouldBe a[DuplicateException]

    testApp.service.asset.getById(original.persistedId).isPipelineProcessed shouldBe true
    Files.exists(testContext.storedFile(original)) shouldBe true
    testApp.service.asset.getPreview(original.persistedId).data should not be empty
    testApp.service.person.getAssetFacesWithPeople(original.persistedId).map(_._1.persistedId) shouldBe List(face.persistedId)
    testApp.service.person.getPersonById(person.persistedId).numOfFaces shouldBe 1
    testContext.faceFiles should contain theSameElementsAs filesOfOriginal
  }

  test("Concurrently importing more photos of one Person than there are import threads still creates only one Person", SkipCi) {

    /**
     * Setup:
     *
     * Two more distinct photos of one face than the import dispatcher has threads, imported in one stream, so their faces are
     * detected at once.
     *
     * Assertions:
     *
     * Every photo is imported and the repository has one Person with a Face from each: the faces were matched one at a time.
     */
    val count = testApp.importParallelism + 2
    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))

    val photos = (0 until count).map {
      i =>
        val png = new ByteArrayOutputStream()
        ImageIO.write(portraitFrame(extraWidth = i), "png", png)
        (testApp.service.intake.fileToAsset(s"portrait-$i.png", testApp.service.staging.stage(png.toByteArray)), pipelineContext)
    }

    val pipelineRes = runPipeline(photos*)
    pipelineRes.collect { case (Right(invalid), _) => invalid.cause } shouldBe empty

    rowCount("person") shouldBe 1
    val person = testApp.service.person.getAll.head
    person.numOfFaces shouldBe count
  }

  test("Image import uses dimensions from the file header") {

    /**
     * Setup:
     *
     * A JPEG and a PNG imported.
     *
     * Assertions:
     *
     * Each is stored with the width and height `ImageIO` decodes.
     */
    List("images/1.jpg", "images/3.png").foreach {
      relPath =>
        val (dataAsset, pipelineContext) = staged(relPath)
        val decoded = ImageIO.read(dataAsset.path.toFile)

        val asset = testApp.service.asset.getById(imported(runPipeline((dataAsset, pipelineContext))).persistedId)
        (asset.width, asset.height) shouldBe (decoded.getWidth, decoded.getHeight)
    }
  }

  test("An image with a readable header but undecodable data is dropped as undecodable") {

    /**
     * Setup:
     *
     * A random PNG whose image data is replaced by bytes that do not inflate, its header and chunk checksums intact.
     *
     * Assertions:
     *
     * It is dropped with `ImageException`.
     */
    val corrupt = pngWithUndecodableData(IntegrationTestUtil.generateRandomImagBytesBgr(dimensions = 150))
    val upload = testApp.service.intake.fileToAsset("corrupt.png", testApp.service.staging.stage(corrupt))

    dropped(runPipeline((upload, PipelineContext(testContext.repository, Some(testContext.user))))).cause.failure shouldBe a[
      ImageException]
  }

  test("A grayscale photo is imported with its Face") {

    /**
     * Setup:
     *
     * A photo of one person, saved as a single-channel PNG and uploaded.
     *
     * Assertions:
     *
     * It is imported and has one Face.
     */
    val image = ImageUtil.matFromBytes(IntegrationTestUtil.getImportAsset("people/keanu1.jpg").bytes)
    Imgproc.cvtColor(image, image, Imgproc.COLOR_BGR2GRAY)
    val upload = testApp.service.intake.fileToAsset("gray.png", testApp.service.staging.stage(ImageUtil.encodePng(image)))
    image.release()

    val asset = imported(runPipeline((upload, PipelineContext(testContext.repository, Some(testContext.user)))))
    testApp.service.person.getAllAssetFaces(asset.persistedId) should have size 1
  }

  /** The PNG with the payload of its first IDAT chunk overwritten by bytes zlib refuses, and that chunk's CRC recomputed */
  private def pngWithUndecodableData(png: Array[Byte]): Array[Byte] =
    val bytes = png.clone()
    val idat = bytes.indexOfSlice("IDAT".getBytes(StandardCharsets.US_ASCII))
    val length = ByteBuffer.wrap(bytes, idat - 4, 4).getInt
    java.util.Arrays.fill(bytes, idat + 4, idat + 4 + length, 0xff.toByte)

    val crc = new CRC32()
    crc.update(bytes, idat, 4 + length)
    ByteBuffer.wrap(bytes, idat + 4 + length, 4).putInt(crc.getValue.toInt)
    bytes

  test("Importing a still GIF stores its dimensions and Preview and leaves duration absent") {

    /**
     * Setup:
     *
     * A 64-pixel still GIF, a format the bundled OpenCV has no codec for, imported.
     *
     * Assertions:
     *
     * It is imported at 64 by 64 with no duration, and its preview fills the square box with three channels: a square image
     * leaves nothing transparent, so the WebP has no alpha plane.
     */
    val asset = testApp.service.asset.getById(imported(runPipeline(staged("images/2.gif"))).persistedId)
    (asset.width, asset.height) shouldBe (64, 64)
    asset.durationMs shouldBe None

    val preview = IntegrationTestUtil.decodePreview(testApp.service.asset.getPreview(asset.persistedId).data)
    val box = Const.AssetView.PREVIEW_BOX_PIXELS
    (preview.cols, preview.rows, preview.channels) shouldBe (box, box, 3)
  }

  test("Importing an animated GIF stores its duration and Preview and skips Face detection") {

    /**
     * Setup:
     *
     * A portrait saved as a still GIF and imported, which starts a Person. Then an animated GIF of three frames of the same face,
     * delayed 0, 20 and 30 hundredths of a second, imported.
     *
     * Assertions:
     *
     * The still GIF has a Face, an Image quality and a perceptual hash. The animated GIF has a duration of 600 ms (a frame
     * without a delay plays for 100 ms, as browsers show it) and a preview, but no Face, Image quality or hash; the Person keeps
     * one Face.
     */
    val pipelineContext = PipelineContext(testContext.repository, Some(testContext.user))
    def gif(name: String, frames: Seq[BufferedImage], delaysCs: Seq[Int]): (AssetWithData, PipelineContext) =
      (testApp.service.intake.fileToAsset(name, testApp.service.staging.stage(gifBytes(frames, delaysCs))), pipelineContext)

    val still = imported(runPipeline(gif("still.gif", Seq(portraitFrame()), Seq(0))))
    testApp.service.person.getAssetFacesWithPeople(still.persistedId) should have size 1
    val storedStill: Asset = testApp.service.asset.getById(still.persistedId)
    storedStill.imageQuality should not be None
    storedStill.perceptualHash should not be None

    val animated = testApp.service.asset.getById(
      imported(
        runPipeline(gif("animated.gif", Seq(portraitFrame(), portraitFrame(1), portraitFrame(2)), Seq(0, 20, 30)))).persistedId)
    animated.durationMs shouldBe Some(600L)
    animated.imageQuality shouldBe None
    animated.perceptualHash shouldBe None
    testApp.service.asset.getPreview(animated.persistedId).data should not be empty
    testApp.service.person.getAssetFacesWithPeople(animated.persistedId) shouldBe empty
    testApp.service.person.getAll.map(_.numOfFaces) shouldBe List(1)
  }

  test("A GIF's Preview preserves its transparency") {

    /**
     * Setup:
     *
     * A 100-pixel square GIF whose left half is opaque red and whose right half is the palette's transparent color, imported.
     *
     * Assertions:
     *
     * Its 200-pixel preview is opaque red on the left, within lossy tolerance, and exactly transparent on the right.
     */
    val palette = new IndexColorModel(8, 2, Array[Byte](0xff.toByte, 0), Array[Byte](0, 0), Array[Byte](0, 0), 1)
    val image = new BufferedImage(100, 100, BufferedImage.TYPE_BYTE_INDEXED, palette)
    for x <- 0 until 100; y <- 0 until 100 do image.getRaster.setSample(x, y, 0, if x < 50 then 0 else 1)
    val gif = new ByteArrayOutputStream()
    ImageIO.write(image, "gif", gif)

    val upload = testApp.service.intake.fileToAsset("half.gif", testApp.service.staging.stage(gif.toByteArray))
    val asset = imported(runPipeline((upload, PipelineContext(testContext.repository, Some(testContext.user)))))

    val preview = IntegrationTestUtil.decodePreview(testApp.service.asset.getPreview(asset.persistedId).data)
    // A pixel's samples are its blue, green, red and alpha
    val left = preview.get(100, 50)
    left(3) shouldBe 255.0
    left(0) shouldBe 0.0 +- 8
    left(1) shouldBe 0.0 +- 8
    left(2) shouldBe 255.0 +- 8
    preview.get(100, 150)(3) shouldBe 0.0
  }

  /** A 120 by 80 lossy WebP, opaque red on the left and blue of the given alpha on the right */
  private def webpBytes(rightAlpha: Int): Array[Byte] =
    val image = new Mat(80, 120, CvType.CV_8UC4, new Scalar(0, 0, 255, 255))
    image.colRange(60, 120).setTo(new Scalar(255, 0, 0, rightAlpha))
    ImageUtil.dropOpaqueAlpha(image)
    ImageUtil.encodeWebp(image, quality = 90)

  test("Importing a still WebP, with or without transparency, stores its dimensions and Preview") {

    /**
     * Setup:
     *
     * Two 120 by 80 lossy WebP files imported: one opaque, and one whose right half is transparent.
     *
     * Assertions:
     *
     * Each is stored at 120 by 80 with no duration. Its Preview is opaque on the left and keeps the file's transparency on the
     * right.
     */
    for rightAlpha <- List(255, 0) do
      val upload =
        testApp.service.intake.fileToAsset(s"alpha-$rightAlpha.webp", testApp.service.staging.stage(webpBytes(rightAlpha)))
      val asset = testApp.service.asset.getById(
        imported(runPipeline((upload, PipelineContext(testContext.repository, Some(testContext.user))))).persistedId)
      (asset.width, asset.height, asset.durationMs) shouldBe (120, 80, None)

      val preview = IntegrationTestUtil.decodePreview(testApp.service.asset.getPreview(asset.persistedId).data)
      (preview.get(100, 50)(3), preview.get(100, 150)(3)) shouldBe (255.0, rightAlpha.toDouble)
  }

  test("A WebP truncated within its header is dropped as undecodable") {

    /**
     * Setup:
     *
     * The first 20 bytes of a WebP, which show its type but not its dimensions.
     *
     * Assertions:
     *
     * It is dropped with `ImageException`.
     */
    val upload =
      testApp.service.intake.fileToAsset("truncated.webp", testApp.service.staging.stage(webpBytes(rightAlpha = 255).take(20)))

    dropped(runPipeline((upload, PipelineContext(testContext.repository, Some(testContext.user))))).cause.failure shouldBe a[
      ImageException]
  }

  test("An import gives its asset a version 1 that describes the imported file") {

    /**
     * Setup:
     *
     * A JPEG, a raw file and a Video, imported.
     *
     * Assertions:
     *
     * Each asset has one version: number 1, made by the import and the importing account, without a file key or a comment. Its
     * checksum, type, size and dimensions are those the asset has once its import is complete.
     */
    val raw = TestRawFiles.nef(1400)
    val video = Files.readAllBytes(TestVideos.clip(Seq(TestVideos.person("woman-in-park.jpg", 1))))
    val uploads = List(
      staged("images/1.jpg")._1,
      testApp.service.intake.fileToAsset("photo.nef", testApp.service.staging.stage(raw)),
      testApp.service.intake.fileToAsset("clip.mp4", testApp.service.staging.stage(video))
    )

    for (upload <- uploads) withClue(s"${upload.asset.fileName}: ") {
      val result = runPipeline((upload, PipelineContext(testContext.repository, Some(testContext.user))))
      val asset = testApp.service.asset.getById(imported(result).persistedId)

      testContext.storedVersions(asset.persistedId).map(_.copy(createdAt = None)) shouldBe List(
        AssetVersion(
          assetId = asset.persistedId,
          version = 1,
          fileKey = "",
          checksum = asset.checksum,
          assetType = asset.assetType,
          fileName = asset.fileName,
          sizeBytes = asset.sizeBytes,
          width = asset.width,
          height = asset.height,
          source = VersionSource.Import,
          createdByAccountId = testContext.user.id
        ))
    }
  }

  test("Importing a raw file stores it unchanged with its Camera picture, and finds the Faces in that picture") {

    /**
     * Setup:
     *
     * An imported Nikon raw file that contains a thumbnail and a larger photo of a man.
     *
     * Assertions:
     *
     * The original is stored byte for byte, and the asset is still known to be raw. The larger photo is stored as the asset's
     * Camera picture, a JPEG. The asset has the dimensions of that photo, a Preview and the man's Face.
     *
     * Edge cases:
     *
     * A raw file that contains only the thumbnail is dropped with `NoCameraPictureException`, and so is a CR3 that is cut off
     * inside its photo.
     */
    def run(content: Array[Byte]) =
      val upload = testApp.service.intake.fileToAsset("photo.nef", testApp.service.staging.stage(content))
      runPipeline((upload, PipelineContext(testContext.repository, Some(testContext.user))))

    val thumbnail = TestRawFiles.jpeg(160, 120)
    val content = TestRawFiles.raw(RawFormat.Nef, thumbnail, IntegrationTestUtil.getImportAsset("people/smiling-man.jpg").bytes)
    val asset = testApp.service.asset.getById(imported(run(content)).persistedId)

    testApp.service.asset.readOriginal(asset)(_.readAllBytes()) shouldBe content
    asset.isRaw shouldBe true
    val cameraPicture = testApp.service.fileStore.getImage(asset.persistedId, AssetImage.Camera(""))
    cameraPicture.mimeType shouldBe "image/jpeg"
    cameraPicture.data shouldBe RawFile.cameraPicture(content)
    (asset.width, asset.height, asset.durationMs) shouldBe (1400, 932, None)
    IntegrationTestUtil.decodePreview(testApp.service.asset.getPreview(asset.persistedId).data).empty shouldBe false
    testApp.service.person.getAllAssetFaces(asset.persistedId) should have size 1

    val cutOff = TestRawFiles.raw(RawFormat.Cr3, TestRawFiles.jpeg(1400, 900)).dropRight(100)
    for (unusable <- List(TestRawFiles.raw(RawFormat.Nef, thumbnail), cutOff))
      dropped(run(unusable)).cause.failure shouldBe a[NoCameraPictureException]
  }

  test("Importing a raw file records the size of its raw image if the file provides it") {

    /**
     * Setup:
     *
     * Six raw files, five of which provide the size of their raw image, each as its format does: a Nikon file shot in portrait
     * and a Sony file with a default crop, beside the sensor data; a Panasonic file and a CR3, as borders on the sensor; and a
     * Fujifilm file, in a directory of its own. The sixth, another Nikon file, provides none.
     *
     * Assertions:
     *
     * Each of the five assets has that size, without the unused edges of the sensor where the file tells them apart, and turned
     * upright. The sixth file is imported without one.
     */
    val fujiDirectory = ByteBuffer.allocate(28).putInt(2)
    for ((tag, height, width) <- List((0x100, 4182, 6384), (0x111, 4160, 6240)))
      fujiDirectory.putShort(tag.toShort).putShort(4).putShort(height.toShort).putShort(width.toShort)
    val fujiHeader = ByteBuffer.allocate(148).put("FUJIFILMCCD-RAW 0201".getBytes).putInt(92, 148)

    val canonSensor =
      TestRawFiles.tiff(Directory(TAG_SENSOR_INFO_ARRAY -> Longs(34, 6288, 4056, 1, 1, 276, 48, 6275, 4047)))

    val picture = Seq(TestRawFiles.jpeg(1400, 900))
    val files = List(
      ("portrait.nef", Some((4032, 6032))) -> TestRawFiles.tiff(
        Directory(
          TAG_MAKE -> "NIKON CORPORATION",
          TAG_ORIENTATION -> 6,
          TAG_SUB_IFD_OFFSET -> List(
            Directory(TAG_IMAGE_WIDTH -> 6032, TAG_IMAGE_HEIGHT -> 4032, TAG_PHOTOMETRIC_INTERPRETATION -> COLOR_FILTER_ARRAY))
        ),
        picture
      ),
      ("cropped.arw", Some((6000, 4000))) -> TestRawFiles.tiff(
        Directory(
          TAG_MAKE -> "SONY",
          TAG_SUB_IFD_OFFSET -> List(
            Directory(
              TAG_IMAGE_WIDTH -> 6048,
              TAG_IMAGE_HEIGHT -> 4024,
              TAG_PHOTOMETRIC_INTERPRETATION -> COLOR_FILTER_ARRAY,
              0xc620 -> Longs(6000, 4000)))
        ),
        picture
      ),
      ("borders.rw2", Some((5184, 3888))) -> TestRawFiles.tiff(
        Directory(
          TagSensorTopBorder -> 8,
          TagSensorLeftBorder -> 12,
          TagSensorBottomBorder -> 3896,
          TagSensorRightBorder -> 5196),
        picture,
        TestRawFiles.RW2_HEADER),
      ("canon.cr3", Some((6000, 4000))) -> TestRawFiles.cr3(Seq(TestRawFiles.box("CMT3", canonSensor)), picture*),
      ("fuji.raf", Some((6240, 4160))) -> (fujiHeader.array ++ fujiDirectory.array ++ picture.head),
      ("no-size.nef", None) -> TestRawFiles.raw(RawFormat.Nef, picture.head)
    )

    for (((name, size), content) <- files) withClue(s"$name: ") {
      val asset = testContext.addFile(name, content)
      testApp.service.asset.getById(asset.persistedId).uprightRawSize shouldBe size
    }
  }

  /** The element as a pending file of the Import, which it carries as its origin */
  private def asFileOf(anImport: Import, dataAsset: AssetWithData): (AssetWithData, ImportFile) =
    val file = testApp.service.imports.addFile(anImport.persistedId, dataAsset.asset.fileName, dataAsset.asset.sizeBytes)
    (dataAsset.copy(origin = Some(ImportOrigin(file.persistedId))), file)

  private def storedFile(file: ImportFile): ImportFile =
    testContext.importFiles(file.importId).find(_.id == file.id).get

  /** A staged random image under an asset with the checksum of `existing`, as a second copy of its file would arrive */
  private def copyOf(existing: Asset): AssetWithData =
    testContext.makeAssetWithData(Some(testContext.makeAsset().copy(checksum = existing.checksum)))

  test("Import file outcomes reflect pipeline results and the Import's counters agree with the Library") {

    /**
     * Setup:
     *
     * An asset in Triage. An upload's Import, closed as its last file is sent, of four files run through the import pipeline: a
     * new image, a copy of the asset in Triage, a made-up media type, and undecodable bytes under a JPEG name.
     *
     * Assertions:
     *
     * The first is imported and the rest dropped, and each Import file is settled to match: imported and pointing at its asset, a
     * duplicate pointing at the asset in Triage, unsupported, failed, each with its reason. The Import counts one of each
     * outcome, none pending, and is closed. The Library holds two completed assets.
     */
    val existing = testContext.persistAsset(isTriaged = true)
    val context = PipelineContext(testContext.repository, Some(testContext.user))
    val imports = testApp.service.imports
    val opened = imports.open(ImportSource.Upload)

    val (photo, photoFile) = asFileOf(opened, testContext.makeAssetWithData())
    val (copy, copyFile) = asFileOf(opened, copyOf(existing))
    val (document, documentFile) =
      asFileOf(
        opened,
        testContext.makeAssetWithData(Some(testContext.makeAsset().copy(assetType = AssetType("bad", "type", "mime")))))
    val (broken, brokenFile) = asFileOf(opened, notAnImage())
    imports.close(opened.persistedId)
    imports.getById(opened.persistedId).closedAt shouldBe None

    val results = runPipeline(List(photo, copy, document, broken).map((_, context))*)

    val importedAsset = resultFor(results, photo.asset.fileName)._1.left.getOrElse(fail("Expected the new image to import"))
    results.count(_._1.isRight) shouldBe 3

    def settled(file: ImportFile) =
      val read = storedFile(file)
      (read.outcome, read.reason, read.assetId)

    settled(photoFile) shouldBe (ImportOutcome.Imported, None, importedAsset.id)
    testApp.service.asset.getById(importedAsset.persistedId).isPipelineProcessed shouldBe true
    settled(copyFile) shouldBe (ImportOutcome.Duplicate, Some("Triage"), existing.id)
    settled(documentFile) shouldBe (ImportOutcome.Unsupported, Some("Unsupported media type"), None)
    settled(brokenFile) shouldBe (ImportOutcome.Failed, Some("Cannot decode image"), None)

    val closed = imports.getById(opened.persistedId)
    (closed.pending, closed.imported, closed.duplicate, closed.unsupported, closed.failed) shouldBe (0, 1, 1, 1, 1)
    closed.closedAt should not be empty
    importedCount() shouldBe 2
  }

  test("A duplicate Import file identifies the existing asset's location in the Library") {

    /**
     * Setup:
     *
     * Assets in Triage, in Travel/2024 and in the root folder, and an Import of a copy of each.
     *
     * Assertions:
     *
     * Each copy's Import file is a duplicate pointing at the original, with where it is as the reason: "Triage", "Travel/2024"
     * and "Top level". The Import counts three duplicates.
     */
    val travel = testApp.service.folder.add("Travel")
    val year = testApp.service.folder.add("2024", travel.id)
    val inTriage = testContext.persistAsset(isTriaged = true)
    val inFolder = testContext.persistAsset(folder = Some(year))
    val inRoot = testContext.persistAsset()

    val context = PipelineContext(testContext.repository, Some(testContext.user))
    val opened = testApp.service.imports.open(ImportSource.Upload)
    val copies = List(inTriage, inFolder, inRoot).map(existing => asFileOf(opened, copyOf(existing)))

    val results = runPipeline(copies.map((copy, _) => (copy, context))*)

    results.map(_._1.fold(_ => None, drop => Some(drop.cause.failure.getClass))) shouldBe
      List.fill(3)(Some(classOf[DuplicateException]))
    copies.map((_, file) => storedFile(file)).map(file => (file.outcome, file.reason, file.assetId)) shouldBe List(
      (ImportOutcome.Duplicate, Some("Triage"), inTriage.id),
      (ImportOutcome.Duplicate, Some("Travel/2024"), inFolder.id),
      (ImportOutcome.Duplicate, Some("Top level"), inRoot.id)
    )
    testApp.service.imports.getById(opened.persistedId).duplicate shouldBe 3
  }

  test("A stage failure after an asset is persisted records a failed Import file and removes the asset") {

    /**
     * Setup:
     *
     * A broken file store, and an Import of one image.
     *
     * Assertions:
     *
     * The file is dropped with a storage error, its Import file is failed with that reason and no asset, and the Import counts it
     * failed. The asset is not found, and its row goes once the store works.
     */
    val repository = testContext.repository
    val opened = testApp.service.imports.open(ImportSource.Upload)
    val (photo, file) = asFileOf(opened, testContext.makeAssetWithData())
    breakFileStore(repository)

    val result =
      try dropped(runPipeline((photo, PipelineContext(repository, Some(testContext.user)))))
      finally restoreFileStore(repository)

    result.cause.failure shouldBe a[StorageException]
    val settled = storedFile(file)
    (settled.outcome, settled.reason, settled.assetId) shouldBe (ImportOutcome.Failed, Some("Storage error"), None)
    testApp.service.imports.getById(opened.persistedId).failed shouldBe 1
    intercept[NotFoundException](testApp.service.asset.getById(result.payload.persistedId))
    purgeAllBut(assets = 0)
  }

  test("A file cannot be imported if its outcome cannot be recorded") {

    /**
     * Setup:
     *
     * An image run through the import pipeline with an origin that names no Import file.
     *
     * Assertions:
     *
     * The completion, which settles the Import file in the asset's completing transaction, fails as a whole: the file is dropped
     * as not found and no asset is left, nor the original that was stored before.
     */
    val orphan = testContext.makeAssetWithData().copy(origin = Some(ImportOrigin("no-such-import-file")))

    val result = dropped(runPipeline((orphan, PipelineContext(testContext.repository, Some(testContext.user)))))

    result.cause.failure shouldBe a[NotFoundException]
    rowCount("asset") shouldBe 0
    Files.exists(testContext.storedFile(result.payload)) shouldBe false
  }

  /** A staged random image as an upload stages it, a file of the Import at `relPath`, its origin carrying the path's folders */
  private def asFileAt(anImport: Import, relPath: String, checksum: Option[String] = None): (AssetWithData, ImportFile) = {
    val names = relPath.split("/").toList
    val asset = testContext.makeAsset(filename = names.last, isTriaged = true)
    val dataAsset = testContext.makeAssetWithData(Some(checksum.fold(asset)(sum => asset.copy(checksum = sum))))
    val file = testApp.service.imports.addFile(anImport.persistedId, relPath, dataAsset.asset.sizeBytes)
    (dataAsset.copy(origin = Some(ImportOrigin(file.persistedId, names.init))), file)
  }

  private def assetOf(file: ImportFile): Asset = testApp.service.asset.getById(storedFile(file).assetId.get)

  /** Where an asset is: the names of its folder's path, the top-level folder first */
  private def placeOf(asset: Asset): List[String] = testApp.service.folder.getPath(asset.folderId).map(_.name)

  /** The names of the repository's folders, live or recycled, the root left out */
  private def folderNames: Set[String] =
    testApp.service.folder.getAll.filterNot(folder => folder.persistedId == folder.parentId).map(_.name).toSet

  private def stat(dimension: String): Long = testApp.service.stats.getStats.getStatValue(dimension)

  test("Preserving an upload's folder tree reuses or restores existing folders and creates missing folders for imported assets") {

    /**
     * Setup:
     *
     * Clients holding Ceremony, with an asset in it, and Party, deleted. An Import into Clients of seven files: images at the
     * top, in Ceremony, in Party and in Portraits/Group; under Copies a copy of the Ceremony image, under Old a copy of the asset
     * in Ceremony, and under Docs a made-up media type.
     *
     * Assertions:
     *
     * The four images are imported sorted (not triaged, in no Sequence), each in its path's folder under Clients: Ceremony
     * reused, Party restored, Portraits/Group created. The Library counts them sorted.
     *
     * Edge cases:
     *
     * The copies are duplicates and the made-up type unsupported, and none of their folders is created. Each duplicate names
     * where its original is, this Import's own file included.
     */
    val folders = testApp.service.folder
    val clients = folders.add("Clients")
    val ceremony = folders.add("Ceremony", clients.id)
    val party = folders.add("Party", clients.id)
    val existing = testContext.persistAsset(folder = Some(ceremony))
    testApp.service.library.deleteFolderById(party.persistedId)

    val opened = testApp.service.imports.open(ImportSource.Upload, name = Some("Wedding"), destFolderId = clients.id)
    val (top, topFile) = asFileAt(opened, "top.jpg")
    val (vows, vowsFile) = asFileAt(opened, "Ceremony/vows.jpg")
    val (dance, danceFile) = asFileAt(opened, "Party/dance.jpg")
    val (group, groupFile) = asFileAt(opened, "Portraits/Group/group.jpg")
    val (vowsCopy, vowsCopyFile) = asFileAt(opened, "Copies/vows-copy.jpg", checksum = Some(vows.asset.checksum))
    val (old, oldFile) = asFileAt(opened, "Old/existing.jpg", checksum = Some(existing.checksum))
    val (document, documentFile) = {
      val (staged, file) = asFileAt(opened, "Docs/readme.pdf")
      (staged.copy(asset = staged.asset.copy(assetType = AssetType("bad", "type", "mime"))), file)
    }
    testApp.service.imports.close(opened.persistedId)
    val sortedBefore = stat(Stats.SORTED_ASSETS)

    val context = PipelineContext(testContext.repository, Some(testContext.user))
    runPipeline(List(top, vows, dance, group, vowsCopy, old, document).map((_, context))*)

    val landed = List(topFile, vowsFile, danceFile, groupFile).map(assetOf)
    landed.map(placeOf) shouldBe List(
      List("Clients"),
      List("Clients", "Ceremony"),
      List("Clients", "Party"),
      List("Clients", "Portraits", "Group"))
    landed.map(asset => (asset.isTriaged, asset.sequenceId, asset.isPipelineProcessed)) shouldBe List.fill(4)((false, None, true))
    assetOf(vowsFile).folderId shouldBe ceremony.persistedId
    assetOf(danceFile).folderId shouldBe party.persistedId
    folders.getById(party.persistedId).isRecycled shouldBe false
    stat(Stats.SORTED_ASSETS) shouldBe sortedBefore + 4
    stat(Stats.TRIAGE_ASSETS) shouldBe 0

    folderNames shouldBe Set("Clients", "Ceremony", "Party", "Portraits", "Group")
    List(vowsCopyFile, oldFile, documentFile)
      .map(storedFile)
      .map(file => (file.outcome, file.reason, file.assetId)) shouldBe List(
      (ImportOutcome.Duplicate, Some("Clients/Ceremony"), assetOf(vowsFile).id),
      (ImportOutcome.Duplicate, Some("Clients/Ceremony"), existing.id),
      (ImportOutcome.Unsupported, Some("Unsupported media type"), None)
    )
    val closed = testApp.service.imports.getById(opened.persistedId)
    (closed.pending, closed.imported, closed.duplicate, closed.unsupported, closed.failed) shouldBe (0, 4, 2, 1, 0)
    closed.closedAt should not be empty
  }

  /** Burst frame `n` staged as an upload stages it, its camera model and time seeded as `BurstFrames.importFrame` seeds them */
  private def stagedFrame(n: Int): AssetWithData = {
    val staged = testApp.service.intake.fileToAsset(s"burst-$n.jpg", testApp.service.staging.stage(BurstFrames.frame(n)))
    val metadata = ExtractedMetadata()
    metadata.addValue("Exif IFD0", "Model", BurstFrames.MODEL)
    metadata.addValue("Exif SubIFD", "Date/Time Original", BurstFrames.takenAt(n))
    staged.copy(asset = staged.asset.copy(extractedMetadata = metadata))
  }

  test("An upload that skips Triage imports directly into its chosen folder without creating Sequences") {

    /**
     * Setup:
     *
     * An Import into the folder Sorted of two frames of one burst; then an Import with no destination of the next two frames.
     *
     * Assertions:
     *
     * The first two land in Sorted itself, not triaged and in no Sequence, and count as sorted. No folder is created.
     *
     * Edge cases:
     *
     * The next two, uploaded to Triage, share a Sequence that the first two do not join: it is the destination that kept them
     * out. The Library then counts two sorted and two in Triage.
     */
    val sorted = testApp.service.folder.add("Sorted")
    val context = PipelineContext(testContext.repository, Some(testContext.user))

    val skipping = testApp.service.imports.open(ImportSource.Upload, destFolderId = sorted.id)
    val skipped = List(0, 1).map(n => asFileOf(skipping, stagedFrame(n)))
    runPipeline(skipped.map((frame, _) => (frame, context))*)

    val inSorted = skipped.map((_, file) => assetOf(file))
    inSorted.map(asset => (asset.folderId, asset.isTriaged, asset.sequenceId)) shouldBe List.fill(2)(
      (sorted.persistedId, false, None))
    stat(Stats.SORTED_ASSETS) shouldBe 2
    stat(Stats.SORTED_BYTES) shouldBe inSorted.map(_.sizeBytes).sum
    stat(Stats.TRIAGE_ASSETS) shouldBe 0
    folderNames shouldBe Set("Sorted")

    val triaging = testApp.service.imports.open(ImportSource.Upload)
    val triaged = List(2, 3).map(n => asFileOf(triaging, stagedFrame(n)))
    runPipeline(triaged.map((frame, _) => (frame, context))*)

    val inTriage = triaged.map((_, file) => assetOf(file))
    inTriage.map(asset => (asset.folderId, asset.isTriaged)) shouldBe List.fill(2)(("", true))
    inTriage.head.sequenceId should not be None
    inTriage.map(_.sequenceId).distinct.size shouldBe 1
    skipped.map((_, file) => assetOf(file).sequenceId) shouldBe List(None, None)
    (stat(Stats.SORTED_ASSETS), stat(Stats.TRIAGE_ASSETS)) shouldBe (2, 2)
    testApp.service.imports.getById(skipping.persistedId).imported shouldBe 2
  }

  test("Importing straight into Browse promotes the destination and its Triaged ancestors") {

    /**
     * Setup:
     *
     * Added in Triage: Trips holding 2024, and under 2024 the folders Beach, Notes and Docs. An Import into 2024 of three files:
     * an image at the top, an image under Beach, and under Docs a made-up media type.
     *
     * Assertions:
     *
     * The two images land sorted, in 2024 and in Beach, and 2024, Beach and Trips above them are no longer triaged, so no sorted
     * asset is in a Triaged folder or below one.
     *
     * Edge cases:
     *
     * Notes, which no file names, stays triaged, and so does Docs, whose only file is unsupported: a folder enters Browse with an
     * asset sorted into it or below it, not with a file that names it.
     */
    val folders = testApp.service.folder
    val trips = folders.add("Trips", fromTriage = true)
    val year = folders.add("2024", trips.id, fromTriage = true)
    val beach = folders.add("Beach", year.id, fromTriage = true)
    folders.add("Notes", year.id, fromTriage = true)
    folders.add("Docs", year.id, fromTriage = true)

    val opened = testApp.service.imports.open(ImportSource.Upload, destFolderId = year.id)
    val (top, topFile) = asFileAt(opened, "top.jpg")
    val (sea, seaFile) = asFileAt(opened, "Beach/sea.jpg")
    val (document, documentFile) = {
      val (staged, file) = asFileAt(opened, "Docs/readme.pdf")
      (staged.copy(asset = staged.asset.copy(assetType = AssetType("bad", "type", "mime"))), file)
    }

    val context = PipelineContext(testContext.repository, Some(testContext.user))
    runPipeline(List(top, sea, document).map((_, context))*)

    List(topFile, seaFile).map(assetOf).map(asset => (asset.folderId, asset.isTriaged)) shouldBe List(
      (year.persistedId, false),
      (beach.persistedId, false))
    storedFile(documentFile).outcome shouldBe ImportOutcome.Unsupported
    folders.getAll.filter(_.isTriaged).map(_.name).toSet shouldBe Set("Notes", "Docs")
  }

  test("Recycling an upload's destination causes the remaining files to fail") {

    /**
     * Setup:
     *
     * An Import into Clients: its first file, under Ceremony, is imported; then Clients is deleted; then its second file, under
     * Party, is run.
     *
     * Assertions:
     *
     * The first file lands in Clients/Ceremony. The second is dropped and its Import file failed with no asset, saying the
     * destination is in the Trash. The Import counts one imported and one failed.
     *
     * Edge cases:
     *
     * Nothing of the second file is left, no folder Party either, and Clients stays recycled.
     */
    val folders = testApp.service.folder
    val clients = folders.add("Clients")
    val context = PipelineContext(testContext.repository, Some(testContext.user))
    val opened = testApp.service.imports.open(ImportSource.Upload, destFolderId = clients.id)
    val (first, firstFile) = asFileAt(opened, "Ceremony/vows.jpg")
    val (second, secondFile) = asFileAt(opened, "Party/dance.jpg")

    runPipeline((first, context))
    placeOf(assetOf(firstFile)) shouldBe List("Clients", "Ceremony")

    testApp.service.library.deleteFolderById(clients.persistedId)
    val result = dropped(runPipeline((second, context)))

    result.cause.failure shouldBe an[ImportDestinationException]
    val failed = storedFile(secondFile)
    (failed.outcome, failed.reason, failed.assetId) shouldBe (
      ImportOutcome.Failed,
      Some(Const.Msg.Err.DESTINATION_IN_TRASH),
      None)
    val counted = testApp.service.imports.getById(opened.persistedId)
    (counted.imported, counted.failed) shouldBe (1, 1)

    rowCount("asset") shouldBe 1
    folderNames shouldBe Set("Clients", "Ceremony")
    folders.getById(clients.persistedId).isRecycled shouldBe true
  }

  test("An invalid folder name fails the file with the validation reason and leaves its path uncreated") {

    /**
     * Setup:
     *
     * An Import into Clients of one image under Good and, below it, a folder name too long.
     *
     * Assertions:
     *
     * The file is dropped and its Import file failed with the folder rule's reason. No asset is left and no folder of the path
     * exists, not even Good: the completion creates the folders and the asset together or not at all.
     */
    val clients = testApp.service.folder.add("Clients")
    val opened = testApp.service.imports.open(ImportSource.Upload, destFolderId = clients.id)
    val tooLong = "x" * (Api.Constraints.MAX_FOLDER_NAME_LENGTH + 1)
    val (photo, file) = asFileAt(opened, s"Good/$tooLong/a.jpg")

    val result = dropped(runPipeline((photo, PipelineContext(testContext.repository, Some(testContext.user)))))

    result.cause.failure shouldBe an[ImportDestinationException]
    val failed = storedFile(file)
    failed.outcome shouldBe ImportOutcome.Failed
    failed.reason shouldBe Some(
      Const.Msg.Err.DESTINATION_FOLDER_NAME.format(Const.Msg.Err.VALUE_TOO_LONG.format(Api.Constraints.MAX_FOLDER_NAME_LENGTH)))
    rowCount("asset") shouldBe 0
    folderNames shouldBe Set("Clients")
  }

  test("Importing under a folder name with control characters replaces those characters in the resulting name") {

    /**
     * Setup:
     *
     * An Import into Clients of an image under a folder named with a soft hyphen and of another under one named with a tab, as
     * directories on disk may be named.
     *
     * Assertions:
     *
     * Both import, each into a folder of its name with the control character replaced by U+FFFD, as an Import's shown name is
     * stored: the folder rule, which refuses such a name from a dialog, never fails a file for its directory's name.
     */
    val clients = testApp.service.folder.add("Clients")
    val context = PipelineContext(testContext.repository, Some(testContext.user))
    val opened = testApp.service.imports.open(ImportSource.Upload, destFolderId = clients.id)
    val (hyphened, hyphenedFile) = asFileAt(opened, "Cere\u00ADmony/vows.jpg")
    val (tabbed, tabbedFile) = asFileAt(opened, "Tab\tbed/dance.jpg")

    runPipeline((hyphened, context), (tabbed, context))

    placeOf(assetOf(hyphenedFile)) shouldBe List("Clients", "Cere\uFFFDmony")
    placeOf(assetOf(tabbedFile)) shouldBe List("Clients", "Tab\uFFFDbed")
  }

  test("A taken folder name records an Import file failure with the name conflict") {

    /**
     * Setup:
     *
     * An Import into the root folder of one image under a folder named as the root is. The root, its own parent, holds that name
     * among its children but is never its own child, so there is no folder to reuse and none can be added.
     *
     * Assertions:
     *
     * The file is dropped and its Import file failed, saying the folder's name is taken. It is not a duplicate, as only a file
     * whose content the Library already has is one. No asset is left.
     */
    val opened =
      testApp.service.imports.open(ImportSource.Upload, destFolderId = Some(testContext.repository.rootFolderId))
    val (photo, file) = asFileAt(opened, s"${FieldConst.Folder.Name.ROOT}/a.jpg")

    val result = dropped(runPipeline((photo, PipelineContext(testContext.repository, Some(testContext.user)))))

    result.cause.failure shouldBe an[ImportDestinationException]
    val failed = storedFile(file)
    (failed.outcome, failed.reason, failed.assetId) shouldBe (
      ImportOutcome.Failed,
      Some(Const.Msg.Err.DESTINATION_FOLDER_NAME.format(Const.Msg.Err.FOLDER_NAME_TAKEN)),
      None)
    val counted = testApp.service.imports.getById(opened.persistedId)
    (counted.failed, counted.duplicate) shouldBe (1, 0)
    rowCount("asset") shouldBe 0
  }

  test("Import completion can commit while deleting the Admin who inherited the asset from its deleted importer") {

    /**
     * Setup:
     *
     * On PostgreSQL, a User's unfinished import into a folder, then the User deleted by an Admin, to whom their assets pass. A
     * third transaction holds the folder tree's turn while the file's completion waits for it; then a second Admin deletes the
     * first, which waits; then the turn is released (`whileHolding`).
     *
     * Assertions:
     *
     * Both commit: the asset is completed into the folder, and is the second Admin's.
     *
     * Edge cases:
     *
     * The completion first share-locks the asset's owner at that moment, the first Admin, then writes the asset, and writes it
     * again to place it in the folder: so the delete waits for the completion, and does not hold that Admin while it waits for
     * the asset (**Lock order**).
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val users = testApp.service.user
    val (first, second) = (testContext.persistAdmin(), testContext.persistAdmin())
    val importer = testContext.persistUser()
    val trips = testApp.service.folder.add("Trips")
    val opened = testApp.service.imports.open(ImportSource.Upload, destFolderId = trips.id)
    val file = testApp.service.imports.addFile(opened.persistedId, "Wedding/photo.jpg", sizeBytes = 10)
    val asset = testApp.service.intake.persistAndIndex(testContext.makeAsset(user = Some(importer), isTriaged = true))
    users.delete(first.persistedId, importer.persistedId): Unit

    whileHolding(testApp.service.folder.lockTree())(
      () => testApp.service.intake.completeImport(asset, Some(ImportOrigin(file.persistedId, Seq("Wedding")))): Unit,
      () => users.delete(second.persistedId, first.persistedId): Unit
    )

    val completed = testApp.service.asset.getById(asset.persistedId)
    (completed.isPipelineProcessed, completed.ownerUserId) shouldBe (true, second.persistedId)
    testApp.service.folder.getPath(completed.folderId).map(_.name).takeRight(2) shouldBe List("Trips", "Wedding")
  }

  test("Completing an import into a folder and deleting that folder serialize and leave no live asset in the deleted folder") {

    /**
     * Setup:
     *
     * Clients and Archive, each the destination of an Import with one unfinished file under Wedding. A completion into Clients is
     * held open until a delete of Clients waits on the folder tree's lock; then a delete of Archive is held open until a
     * completion into it waits.
     *
     * Assertions:
     *
     * The delete of Clients saw what the completion committed: Clients, the new Wedding and the asset are in the Trash. The
     * completion into Archive found its destination in the Trash and failed: its asset is unfinished and in no folder, and no
     * folder was created under Archive.
     *
     * Edge cases:
     *
     * Without the turn-taking, on PostgreSQL the asset and Wedding would be left live under a folder in the Trash.
     */
    val folders = testApp.service.folder
    val library = testApp.service.library

    def unfinishedFileInto(destination: Folder): (Asset, ImportOrigin) = {
      val opened = testApp.service.imports.open(ImportSource.Upload, destFolderId = destination.id)
      val file = testApp.service.imports.addFile(opened.persistedId, "Wedding/photo.jpg", sizeBytes = 10)
      (
        testApp.service.intake.persistAndIndex(testContext.makeAsset(isTriaged = true)),
        ImportOrigin(file.persistedId, Seq("Wedding")))
    }

    val clients = folders.add("Clients")
    val (sorted, sortedOrigin) = unfinishedFileInto(clients)
    contend(
      first = testApp.service.intake.completeImport(sorted, Some(sortedOrigin)): Unit,
      second = library.deleteFolderById(clients.persistedId))

    // Those in the Trash too
    def under(parent: Folder): List[Folder] = folders.getAll.filter(_.parentId == parent.persistedId)

    val wedding = under(clients).loneElement
    (wedding.name, wedding.isRecycled, folders.getById(clients.persistedId).isRecycled) shouldBe ("Wedding", true, true)
    val recycled = testApp.service.asset.getById(sorted.persistedId)
    (recycled.isPipelineProcessed, recycled.isRecycled, recycled.folderId) shouldBe (true, true, wedding.persistedId)

    val archive = folders.add("Archive")
    val (late, lateOrigin) = unfinishedFileInto(archive)
    val lost = intercept[ImportDestinationException] {
      contend(
        first = library.deleteFolderById(archive.persistedId),
        second = testApp.service.intake.completeImport(late, Some(lateOrigin)): Unit)
    }

    lost.getMessage shouldBe Const.Msg.Err.DESTINATION_IN_TRASH
    val unsorted = testApp.service.asset.getById(late.persistedId)
    (unsorted.isPipelineProcessed, unsorted.isRecycled, unsorted.folderId) shouldBe (false, false, "")
    under(archive) shouldBe empty
  }

  test("A second copy of a failed Import file also fails because the first copy is absent from the Library") {

    /**
     * Setup:
     *
     * An Import into Clients of two files with the same content, one after the other: the first under a folder name too long, the
     * second under Good.
     *
     * Assertions:
     *
     * The first fails on its folder, and the second is dropped as its duplicate, but its Import file is failed with no asset,
     * saying its copy is not in the Library. The Import counts two failed and no duplicate, and no asset or folder is left.
     */
    val clients = testApp.service.folder.add("Clients")
    val opened = testApp.service.imports.open(ImportSource.Upload, destFolderId = clients.id)
    val tooLong = "x" * (Api.Constraints.MAX_FOLDER_NAME_LENGTH + 1)
    val (first, firstFile) = asFileAt(opened, s"$tooLong/photo.jpg")
    val (second, secondFile) = asFileAt(opened, "Good/photo.jpg", checksum = Some(first.asset.checksum))
    val context = PipelineContext(testContext.repository, Some(testContext.user))

    val results = runPipeline((first, context), (second, context))

    results.flatMap(_._1.toOption).map(_.cause.failure.getClass.getSimpleName) shouldBe
      List("ImportDestinationException", "DuplicateException")
    storedFile(firstFile).outcome shouldBe ImportOutcome.Failed
    val settled = storedFile(secondFile)
    (settled.outcome, settled.reason, settled.assetId) shouldBe (
      ImportOutcome.Failed,
      Some(Const.Msg.Err.COPY_NOT_IN_LIBRARY),
      None)
    val counted = testApp.service.imports.getById(opened.persistedId)
    (counted.failed, counted.duplicate) shouldBe (2, 0)
    rowCount("asset") shouldBe 0
    folderNames shouldBe Set("Clients")
  }

  /** `people/woman-in-park.jpg` scaled to 640 by 426 on a white canvas `extraWidth` pixels wider, so frames of one face differ */
  private def portraitFrame(extraWidth: Int = 0): BufferedImage =
    val portrait = ImageIO.read(IntegrationTestUtil.getImportAsset("people/woman-in-park.jpg").path.toFile)
    val canvas = new BufferedImage(640 + extraWidth, 426, BufferedImage.TYPE_3BYTE_BGR)
    val drawing = canvas.createGraphics()
    drawing.setColor(Color.WHITE)
    drawing.fillRect(0, 0, canvas.getWidth, canvas.getHeight)
    drawing.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    drawing.drawImage(portrait, 0, 0, 640, 426, null)
    drawing.dispose()
    canvas

  /** A GIF of the frames, each shown for its delay in hundredths of a second; one frame makes a still GIF */
  private def gifBytes(frames: Seq[BufferedImage], delaysCs: Seq[Int]): Array[Byte] =
    val writer = ImageIO.getImageWritersByFormatName("gif").next()
    val out = new ByteArrayOutputStream()
    val stream = ImageIO.createImageOutputStream(out)
    writer.setOutput(stream)
    writer.prepareWriteSequence(null)

    frames.zip(delaysCs).foreach {
      case (frame, delayCs) =>
        val metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(frame), null)
        val format = metadata.getNativeMetadataFormatName
        val root = metadata.getAsTree(format).asInstanceOf[IIOMetadataNode]
        val control = new IIOMetadataNode("GraphicControlExtension")
        control.setAttribute("disposalMethod", "none")
        control.setAttribute("userInputFlag", "FALSE")
        control.setAttribute("transparentColorFlag", "FALSE")
        control.setAttribute("delayTime", delayCs.toString)
        control.setAttribute("transparentColorIndex", "0")
        root.appendChild(control)
        metadata.setFromTree(format, root)
        writer.writeToSequence(new IIOImage(frame, null, metadata), null)
    }

    writer.endWriteSequence()
    stream.close()
    writer.dispose()
    out.toByteArray
}
