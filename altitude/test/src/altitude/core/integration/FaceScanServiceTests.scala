package altitude.core.integration

import altitude.test.IntegrationTestUtil
import java.nio.file.Files
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.Face
import altitude.core.models.Feature
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskState
import altitude.core.service.PersonService.FaceTarget

/** What becomes of the assets in which nobody has looked for faces, as they were imported while their Library had People off */
@DoNotDiscover class FaceScanServiceTests(override val testApp: Altitude) extends IntegrationTestCore with Eventually {

  implicit override val patienceConfig: PatienceConfig =
    PatienceConfig(timeout = Span(30, Seconds), interval = Span(50, Millis))

  private def people = testApp.service.person
  private def scans = testApp.service.faceScan

  override def afterEach(): Unit = {
    scans.beforeStore = _ => ()
    super.afterEach()
  }

  private def imported(photo: String): Asset =
    testContext.addImportAsset(IntegrationTestUtil.getImportAsset(s"people/$photo"))

  private def facesOf(asset: Asset): List[Face] = people.getAllAssetFaces(asset.persistedId)
  private def isScanned(asset: Asset): Boolean = testContext.isFaceScanned(asset.persistedId)
  private def turnPeopleOff(): Unit = testApp.settings.saveOverrides(Map(Feature.People.setting -> Some("false")))
  private def turnPeopleOn(): Unit = testApp.settings.saveOverrides(Map(Feature.People.setting -> None))
  private def scansEnded(): Unit = eventually(scans.isIdle shouldBe true)

  test("Turning People on finds the faces that were missed, once, and leaves the Faces found before alone") {

    /**
     * Setup:
     *
     * A photo of a person imported with People on, whose Face is given to a named person. With People off, another photo of that
     * person, a photo of somebody else and an image with nobody in it. The photo of somebody else is imported into a second
     * Library with People on too. People is then turned on.
     *
     * Assertions:
     *
     * The other photo's Face is the named person's. The photo of somebody else has a Face, with the sharpness and the Image
     * quality that the import with People on gave it. Each asset has the mark that faces were looked for. The first photo keeps
     * the Face that it had.
     *
     * Edge cases:
     *
     * Looked for again, no Face is replaced. An import that looked for no faces and completes only once People is on has its
     * Faces found too.
     */
    val library = testContext.repository
    val corrected = imported("keanu1.jpg")
    people.moveFace(facesOf(corrected).head.persistedId, FaceTarget.Named("Neo")): Unit
    val face = facesOf(corrected).head

    turnPeopleOff()
    val missed = List(imported("keanu2.jpg"), imported("smiling-man.jpg"), testContext.persistAsset())
    val straggler = testApp.service.intake.persistAndIndex(testContext.makeAsset())
    turnPeopleOn()

    eventually(missed.map(isScanned) shouldBe List(true, true, true))
    val List(sameMan, other, nobody) = missed.map(facesOf): @unchecked
    sameMan.map(_.personId) shouldBe List(face.personId)
    other should have size 1
    nobody shouldBe empty
    facesOf(corrected) shouldBe List(face)

    switchContextRepo(testContext.persistRepository())
    val usual = imported("smiling-man.jpg")
    val usualSharpness = facesOf(usual).map(_.sharpness)
    switchContextRepo(library)
    other.map(_.sharpness) shouldBe usualSharpness
    testApp.service.asset.getById(missed(1).persistedId).imageQuality shouldBe usual.imageQuality

    val found = missed.flatMap(facesOf).map(_.persistedId)
    scansEnded()
    scans.start(library.persistedId)
    scansEnded()
    missed.flatMap(facesOf).map(_.persistedId) shouldBe found

    testApp.service.fileStore.addAsset(
      testContext
        .convImportAsset2dataAsset(IntegrationTestUtil.getImportAsset("people/woman-at-desk.jpg"))
        .copy(asset = straggler))
    testApp.service.intake.completeImport(straggler.copy(isFaceScanned = Some(false))): Unit
    eventually(isScanned(straggler) shouldBe true)
    facesOf(straggler) should have size 1
  }

  test("Turned off in the middle, the scan stops, and People turned on again goes on with the rest") {

    /**
     * Setup:
     *
     * Three photos imported with People off. People is turned on, and off again as the first photo's Faces are stored.
     *
     * Assertions:
     *
     * That photo alone has its Face and the mark. Once People is on again the other two have theirs, and the first keeps its
     * Face.
     */
    turnPeopleOff()
    val photos = List("keanu1.jpg", "smiling-man.jpg", "woman-at-desk.jpg").map(imported)

    scans.beforeStore = _ => RequestContext.account.withValue(Some(testContext.user))(turnPeopleOff())
    turnPeopleOn()
    eventually(isScanned(photos.head) shouldBe true)
    scansEnded()
    photos.map(isScanned) shouldBe List(true, false, false)
    photos.map(facesOf(_).size) shouldBe List(1, 0, 0)
    val first = facesOf(photos.head)

    scans.beforeStore = _ => ()
    turnPeopleOn()
    eventually(photos.map(isScanned) shouldBe List(true, true, true))
    photos.map(facesOf(_).size) shouldBe List(1, 1, 1)
    facesOf(photos.head) shouldBe first
  }

  test("An original that cannot be read waits for the next scan, and one that cannot be decoded does not") {

    /**
     * Setup:
     *
     * Four photos imported with People off. The original of one then cannot be read, that of another holds no image, the scan
     * runs out of memory over the third, and People is turned on.
     *
     * Assertions:
     *
     * The fourth photo has its Face, so the scan goes on past each of the others. The one with no image has the mark and no Face,
     * so no scan reads it again. The unreadable one and the third have neither, and have both once the original is back, there is
     * memory again and the daily tasks have run.
     */
    turnPeopleOff()
    val List(unreadable, broken, failing, sound) =
      List("keanu1.jpg", "smiling-man.jpg", "woman-in-park.jpg", "woman-at-desk.jpg").map(imported): @unchecked
    // An `Error`, which a `Future` would not end with
    scans.beforeStore = id => if (id == failing.persistedId) throw new OutOfMemoryError("Of the test")
    val original = testContext.storedFile(unreadable.persistedId)
    val bytes = Files.readAllBytes(original)
    testContext.makeUnreadable(original)
    Files.write(testContext.storedFile(broken.persistedId), Array.fill[Byte](100)(1)): Unit

    turnPeopleOn()
    eventually(isScanned(sound) shouldBe true)
    scansEnded()
    List(unreadable, broken, failing).map(isScanned) shouldBe List(false, true, false)
    List(unreadable, broken, failing, sound).map(facesOf(_).size) shouldBe List(0, 0, 0, 1)

    Files.delete(original)
    Files.write(original, bytes)
    scans.beforeStore = _ => ()
    testApp.runDailyTasks()
    eventually(List(unreadable, failing).map(isScanned) shouldBe List(true, true))
    List(unreadable, failing).map(facesOf(_).size) shouldBe List(1, 1)
  }

  test("The scan passes over an asset recycled meanwhile, and its Background task ends at its total") {

    /**
     * Setup:
     *
     * Two photos imported with People off, and a third that is in the Trash. People is turned on, and the second photo is
     * recycled once its faces were found and before they are stored.
     *
     * Assertions:
     *
     * The first photo has its Face. The recycled ones have no Face and no mark, and there is one Person. The scan is one
     * Background task of class `people`, which counts the two photos that were to be looked at and ends as finished with both
     * done.
     *
     * Edge cases:
     *
     * Restored, the recycled photos have their Faces found by the next scan.
     */
    turnPeopleOff()
    val List(first, second, inTrash) =
      List("keanu1.jpg", "smiling-man.jpg", "woman-at-desk.jpg").map(imported): @unchecked
    testApp.service.library.recycleAssets(Set(inTrash.persistedId)): Unit
    val reports = reportsOf(TaskPhase.FindingFaces)

    val recycleSecond = underThisContext(testApp.service.library.recycleAssets(Set(second.persistedId)))
    scans.beforeStore = id => if (id == second.persistedId) recycleSecond(): Unit
    turnPeopleOn()
    eventually(reports().lastOption.map(_.state) shouldBe Some(TaskState.Finished))

    val last = reports().last
    reports().map(report => (report.id, report.taskClass)).distinct shouldBe List((last.id, TaskClass.People))
    (last.done, last.total) shouldBe (2, Some(2))
    List(first, second, inTrash).map(isScanned) shouldBe List(true, false, false)
    List(first, second, inTrash).map(facesOf(_).size) shouldBe List(1, 0, 0)
    people.getAll should have size 1

    testApp.service.library.restoreRecycledAssets(Set(second.persistedId, inTrash.persistedId)): Unit
    scans.beforeStore = _ => ()
    scansEnded()
    scans.startAll()
    eventually(List(second, inTrash).map(isScanned) shouldBe List(true, true))
    List(second, inTrash).map(facesOf(_).size) shouldBe List(1, 1)
  }

  test("The scan's write and a Face correction of the same asset wait for each other") {

    /**
     * Setup:
     *
     * On PostgreSQL, an asset with a Face of a named person, in whose file as it is now nobody has looked for faces, as after a
     * refresh with People off. The scan has found the face, and its write is held open by a correction that gives the former Face
     * to somebody else, or holds it up.
     *
     * Assertions:
     *
     * Both go through in either order with no deadlock, and the asset is left with one Face. It is of the person it was given to
     * where that came first, and of the first person where the scan did, as the Face to correct is gone then.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    for (isScanFirst <- List(true, false)) withClue(s"scan first: $isScanFirst: ") {
      switchContextRepo(testContext.persistRepository())
      val asset = imported("keanu1.jpg")
      val former = facesOf(asset).head
      people.updateName(people.getById(former.personId.get), "Neo"): Unit
      testApp.txManager.withTransaction(update("UPDATE asset SET is_face_scanned = FALSE WHERE id = ?", asset.persistedId))
      val found = scans.findFaces(asset, testContext.storedFile(asset.persistedId))
      var isCorrected = false

      def correct(): Unit =
        try
          people.moveFace(former.persistedId, FaceTarget.Named("Trinity")): Unit
          isCorrected = true
        catch { case _: NotFoundException => () }

      testApp.service.faceRecognition.withImages(asset.persistedId, found.detectedFaces.get) {
        faces =>
          def store(): Unit = scans.store(found.asset, faces) shouldBe true
          if (isScanFirst) contend(store(), correct()) else contend(correct(), store())
      }
      isCorrected shouldBe !isScanFirst
      facesOf(asset).map(face => people.getById(face.personId.get).name.get) shouldBe
        List(if (isScanFirst) "Neo" else "Trinity")
    }
  }
}
