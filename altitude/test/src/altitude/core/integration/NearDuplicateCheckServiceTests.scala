package altitude.core.integration

import altitude.test.IntegrationTestUtil
import java.nio.file.Files
import org.opencv.imgproc.Imgproc
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import altitude.core.Altitude
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.Feature
import altitude.core.models.SeenVersion
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskState
import altitude.core.service.NearDuplicateCheckService
import altitude.core.util.ImageUtil

/** The check that finds the copies of each photo in the background, and stores them as pairs */
@DoNotDiscover class NearDuplicateCheckServiceTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with NearDuplicatePhotos
  with Eventually {

  implicit override val patienceConfig: PatienceConfig =
    PatienceConfig(timeout = Span(30, Seconds), interval = Span(50, Millis))

  private def checks = testApp.service.nearDuplicateCheck

  override def afterEach(): Unit = {
    checks.beforeStore = _ => ()
    super.afterEach()
  }

  private def check(): Unit = {
    checks.start(RequestContext.getRepository.persistedId)
    eventually(checks.isIdle shouldBe true)
  }

  private def pairs: Set[Set[String]] = stored.map(_._1)

  private def waiting: Set[String] = read(dao.getWaiting).toSet

  /** Makes only these photos wait for their check */
  private def letWait(photos: Asset*): Unit = {
    write(
      update("UPDATE asset SET needs_duplicate_check = FALSE WHERE repository_id = ?", RequestContext.getRepository.persistedId))
    photos.foreach(set(_, "needs_duplicate_check = TRUE"))
  }

  private lazy val picture: Array[Byte] = BurstFrames.frame(0, scale = 0.2)

  /** A photo `width` wide by the size that its row has, with the same small file as every other */
  private def photoWithFile(width: Int): Asset = {
    val asset = photo(_.copy(width = width, height = width * 3 / 4))
    val file = testContext.storedFile(asset)
    Files.createDirectories(file.getParent)
    Files.write(file, picture)
    asset
  }

  test("An import pairs a photo with its copy, also one turned by its EXIF orientation, and leaves no asset waiting") {

    /**
     * Setup:
     *
     * An image imported with the Scene models off, so it has no embedding. Then a photo stored on its side with an EXIF
     * orientation, its copy stored upright at half the size, and another picture, all imported with the models on.
     *
     * Assertions:
     *
     * With no check asked for, the photo and its copy become the only pair, with a score under the highest that is stored. No
     * asset waits.
     *
     * Edge cases:
     *
     * Another check of both in one run leaves the pair in place.
     */
    testContext.persistAsset(): Unit
    val (turned, copy) = withSceneModels {
      val original = IntegrationTestUtil.getImportAsset("images/exif/orientation-6.jpg")
      val turned = testContext.addImportAsset(original)
      val copy = testContext.addFile("copy.jpg", sizeOf(original.bytes, 0.5))
      testContext.addFile("other.jpg", BurstFrames.otherPicture): Unit
      (turned, copy)
    }
    (turned.width < turned.height, copy.width > copy.height) shouldBe (true, true)

    eventually((pairs, waiting) shouldBe (Set(ids(turned, copy)), Set.empty))

    val List((pair, score, isDismissed)) = stored.toList: @unchecked
    (pair, isDismissed) shouldBe (ids(turned, copy), false)
    score should be <= 20.0

    letWait(turned, copy)
    check()
    stored shouldBe Set((pair, score, false))
    waiting shouldBe empty
  }

  test("With Triage off, or the files Unreachable, nothing is checked and every asset still waits") {

    /**
     * Setup:
     *
     * For each reason, a Library with two copies of a photo. It has Triage off, or keeps its files on an Object store that the
     * server does not know.
     *
     * Assertions:
     *
     * A check stores no pair, and both photos still wait. Turning Triage on pairs them with no check asked for. So does the next
     * check once the files are Reachable.
     */
    def switchTriage(value: Option[String]): Unit = testApp.settings.saveOverrides(Map(Feature.Triage.setting -> value))
    def keepFiles(storeType: String, config: String): Unit =
      switchContextRepo(testContext.setStorage(RequestContext.getRepository, storeType, config))

    val cases = List[(String, () => Unit, () => Unit)](
      ("Triage off", () => switchTriage(Some("false")), () => switchTriage(None)),
      ("Unreachable", () => keepFiles("s3", """{"store": "gone"}"""), () => { keepFiles("fs", "{}"); check() })
    )
    cases.foreach {
      (reason, begin, end) =>
        withClue(s"$reason: ") {
          switchContextRepo(testContext.persistRepository())
          val copies = List(photoWithFile(400), photoWithFile(800))
          begin()
          check()
          (pairs, waiting) shouldBe (Set.empty, ids(copies*))

          end()
          eventually((pairs, waiting) shouldBe (Set(ids(copies*)), Set.empty))
        }
    }
  }

  test("A picture that cannot be read, or changes during the check, is not paired") {

    /**
     * Setup:
     *
     * Four copies of a photo. The first alone waits for its check. The file of another cannot be read, and the picture of a third
     * changes once it was compared with the first, before the pairs are stored.
     *
     * Then the first, the unreadable one and the fourth wait, and the picture of the first itself changes before its pairs are
     * stored.
     *
     * Assertions:
     *
     * The first is paired with the fourth alone, and waits no more.
     *
     * Then the change of the first leaves its pairs as they were. It and the unreadable one still wait, and the fourth, which is
     * checked after them, is paired with the pictures as they are now. That check is one Background task of class
     * `near_duplicate`, which ends as finished with all three done.
     */
    val List(first, unreadable, changed, fourth) = List(800, 700, 600, 500).map(photoWithFile): @unchecked
    testContext.makeUnreadable(testContext.storedFile(unreadable))
    def changing(asset: Asset): Unit =
      checks.beforeStore = id => if (id == first.persistedId) set(asset, "checksum = ?", s"new-$id".take(36) + asset.width)

    letWait(first)
    changing(changed)
    check()
    (pairs, waiting) shouldBe (Set(ids(first, fourth)), Set.empty)

    letWait(first, unreadable, fourth)
    changing(first)
    val reports = reportsOf(TaskPhase.FindingNearDuplicates)
    check()
    (pairs, waiting) shouldBe (Set(ids(first, fourth), ids(changed, fourth)), ids(first, unreadable))
    reports().map(_.id).distinct should have size 1
    val last = reports().last
    (last.taskClass, last.state, last.done, last.total) shouldBe (TaskClass.NearDuplicate, TaskState.Finished, 3, Some(3))
  }

  test("A photo with too many copies is paired with the largest ones, and those in the Trash come last") {

    /**
     * Setup:
     *
     * A photo, one more copy of it than it may have pairs, each larger than the one before, and the largest copy of all in the
     * Trash.
     *
     * Assertions:
     *
     * The photo is paired with every copy but the smallest and the one in the Trash.
     */
    val asset = photoWithFile(400)
    val copies = (1 to NearDuplicateCheckService.MAX_PAIRS + 1).map(n => photoWithFile(400 + 4 * n))
    val trashed = photoWithFile(2000)
    set(trashed, "is_recycled = TRUE")
    letWait(asset)

    check()

    pairs shouldBe copies.tail.map(ids(asset, _)).toSet
    waiting shouldBe empty
  }

  test("A new version replaces its old pairs but keeps a dismissed one, and the older version made latest brings them back") {

    /**
     * Setup:
     *
     * Three copies of one picture and two of another, all imported with the Scene models on. The pair of the first and the third
     * is dismissed. The first gets the other picture as a new version, and then its first version is made the latest again.
     *
     * Assertions:
     *
     * With no check asked for, the first is paired with the copies of the picture that it shows, and no longer with those of the
     * other. The dismissed pair stays dismissed throughout, and the pairs of the other photos stay.
     */
    withSceneModels {
      def imported(content: Array[Byte]): Asset = testContext.addFile("photo.jpg", content)
      val List(first, second, third) = List(1.0, 0.5, 0.4).map(scale => imported(BurstFrames.frame(0, scale))): @unchecked
      val others = List(sizeOf(BurstFrames.otherPicture, 0.5), sizeOf(BurstFrames.otherPicture, 0.4)).map(imported)
      val dismissed = ids(first, third)
      val unchanged = Set(ids(second, third), ids(others*))
      def becomes(ofFirst: Set[String]*): Unit =
        eventually((pairs, waiting) shouldBe (unchanged ++ ofFirst + dismissed, Set.empty))

      becomes(ids(first, second))
      write(dao.dismiss(dismissed)).size shouldBe 1

      testContext.addVersion(first, BurstFrames.otherPicture): Unit
      becomes(others.map(ids(first, _))*)

      val latest = testApp.service.asset.getById(first.persistedId)
      testApp.service.version.makeLatest(first.persistedId, SeenVersion.of(latest), version = 1): Unit
      becomes(ids(first, second))
      stored.collect { case (pair, _, true) => pair } shouldBe Set(dismissed)
    }
  }

  private def sizeOf(photo: Array[Byte], scale: Double): Array[Byte] = {
    val image = ImageUtil.matFromBytes(photo)
    try {
      Imgproc.resize(image, image, new org.opencv.core.Size(), scale, scale, Imgproc.INTER_AREA)
      ImageUtil.encodeJpeg(image, quality = 90)
    } finally image.release()
  }
}
