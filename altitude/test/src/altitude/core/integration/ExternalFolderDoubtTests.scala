package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.jdk.CollectionConverters.*
import scala.util.Try

import altitude.core.Altitude
import altitude.core.IllegalOperationException
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.HoldReason
import altitude.core.models.KeptFile
import altitude.core.models.RemovedGone
import altitude.core.models.Settings
import altitude.core.service.ExternalFolderService
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.util.Sha256

/**
 * What keeps an asset of an External folder where a scan may be led to believe that its file is gone or another: its file was
 * changed before it was read under its new name, another volume is at its path, the files go a few at a time, or they are where
 * the server may not look. Each is a way in which assets were lost.
 */
@DoNotDiscover class ExternalFolderDoubtTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories {

  private def png(size: Int): Array[Byte] = IntegrationTestUtil.generateRandomImagBytesBgr(size)

  /** The same picture with other metadata, as a program that writes tags leaves the file */
  private def tag(file: Path): Unit =
    Files.write(file, IntegrationTestUtil.pngWithTextChunk(Files.readAllBytes(file), "Comment", s"tag of $file")): Unit

  private def ownAsset(bytes: Array[Byte]): Asset = {
    val file = Files.write(Files.createTempFile(tempRoot, "own", ".png"), bytes)
    val library = testApp.service.library
    library.addAsset(library.fileToAsset("own.png", testApp.service.staging.stageCopy(file)))
  }

  private def isLive(asset: Asset): Boolean = liveAssets.contains(asset.persistedId)

  private def now(asset: Asset): Asset = assets.getById(asset.persistedId)

  private def assetsAt(archive: ExternalFolder, paths: Seq[String]): List[Asset] = paths.map(assetAt(archive, _)).toList

  test("A directory that is renamed, and whose files a program tags before the next scan, keeps every asset") {

    /**
     * Setup:
     *
     * An External folder with 12 assets, four of them in "2020", one of which has all that the Library holds of an asset. "2020"
     * is renamed, and one scan looks. Then each of its files is rewritten with other metadata. The next scan comes ten minutes
     * after the first.
     *
     * Assertions:
     *
     * The first scan has read the files at once, as each has the size and the modified time of one that is gone, so the assets
     * are at their new paths before the files are tagged. No asset is removed, and no file is imported. In the end each is
     * refreshed from its file, with all its work.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 8) ++ numbered(1 to 4, in = "2020/"))
    val trip = assetsAt(archive, numbered(1 to 4, in = "2020/"))
    workOn(trip.head)
    val work = workOf(trip.head.persistedId)

    Files.move(dir.resolve("2020"), dir.resolve("2020 Rome"))
    scan(archive)
    settle(archive)
    originalsOf(archive).filter((id, _) => trip.exists(_.persistedId == id)).values.toSet shouldBe
      numbered(1 to 4, in = "2020 Rome/").toSet
    testContext.letExternalFilesRest(Duration.ofMinutes(10))
    numbered(1 to 4, in = "2020 Rome/").foreach(path => tag(dir.resolve(path)))
    for (_ <- 1 to 4) {
      scanAndSettle(archive)
      trip.filterNot(isLive) shouldBe Nil
    }

    importsOf(archive) should have size 1
    statusOf(archive) shouldBe ExternalFolderStatus.Available
    for ((asset, path) <- trip.zip(numbered(1 to 4, in = "2020 Rome/"))) {
      originalsOf(archive)(asset.persistedId) shouldBe path
      now(asset).checksum shouldBe Sha256.hex(dir.resolve(path))
    }
    workOf(trip.head.persistedId) - "edit" shouldBe work - "edit"
  }

  test("A file that is moved, and that one scan then misses at its new path, or finds as another, keeps its asset") {

    /**
     * Setup:
     *
     * An External folder with ten assets. Three files are moved: one by a rename, one by a copy with a time of its own and a
     * deletion, and one over the file of another asset. One scan looks. Then the first is out of the directory while the next
     * scan looks, and the other two are tagged.
     *
     * Assertions:
     *
     * Each of the three assets is there after every scan, and has its file in the end.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 10))
    val List(renamed, copied, over) = assetsAt(archive, numbered(1 to 3)): @unchecked

    Files.move(dir.resolve("1.png"), dir.resolve("one.png"))
    Files.write(dir.resolve("two.png"), Files.readAllBytes(dir.resolve("2.png")))
    Files.delete(dir.resolve("2.png"))
    Files.move(dir.resolve("3.png"), dir.resolve("4.png"), StandardCopyOption.REPLACE_EXISTING)
    scanAndSettle(archive)

    val aside = directory("aside").resolve("one.png")
    Files.move(dir.resolve("one.png"), aside)
    List("two.png", "4.png").foreach(path => tag(dir.resolve(path)))
    scanAndSettle(archive)
    List(renamed, copied, over).map(isLive) shouldBe List(true, true, true)

    val missedAt = testContext.externalMemory(archive).find(_.relPath == "one.png").flatMap(_.goneAt).get
    Files.move(aside, dir.resolve("one.png"))
    for (n <- 1 to 3) {
      scanAndSettle(archive)
      List(renamed, copied, over).map(isLive) shouldBe List(true, true, true)
      // It says nothing of what was found while it was away
      if (n == 1) testContext.externalMemory(archive).find(_.relPath == "one.png").get.foundAt.get.isAfter(missedAt) shouldBe true
    }
    List(renamed, copied, over).map(asset => originalsOf(archive)(asset.persistedId)) shouldBe List("one.png", "two.png", "4.png")
  }

  test("A file that went, and that may have been another one until a moment ago, is looked for anew") {

    /**
     * Setup:
     *
     * An External folder with ten assets, and a copy of the file of one, which an earlier scan read. The file is deleted, and one
     * scan looks. Then the copy goes too, so that no file has the content from then on. Beside it, the file of another asset is
     * moved to a path at which the server may not read it, and is gone from there by the next scan.
     *
     * Assertions:
     *
     * The second scan removes neither asset, though it is the second that misses the first paths: the content may have been there
     * until then. The third, which misses it again, removes both.
     *
     * Edge cases:
     *
     * An asset whose file was deleted beside them, and which nothing there was like, is removed by the second scan.
     *
     * In another External folder all files are of one size. Where the path at which the server may not read the file has that of
     * another asset by the next scan, which reads it at once as that one moved, the first asset is looked for anew too.
     */
    assume(posixPermissions)
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 10))
    Files.copy(dir.resolve("1.png"), dir.resolve("copy.png"))
    scanTwice(archive)
    val List(copied, hidden, deleted) = assetsAt(archive, numbered(1 to 3)): @unchecked

    Files.delete(dir.resolve("1.png"))
    Files.delete(dir.resolve("3.png"))
    Files.setPosixFilePermissions(dir.resolve("2.png"), PosixFilePermissions.fromString("---------"))
    assume(!Files.isReadable(dir.resolve("2.png")))
    Files.move(dir.resolve("2.png"), dir.resolve("two.png"))
    scanAndSettle(archive)

    Files.delete(dir.resolve("copy.png"))
    Files.delete(dir.resolve("two.png"))
    scanAndSettle(archive)
    List(copied, hidden, deleted).map(isLive) shouldBe List(true, true, false)
    scanAndSettle(archive)
    List(copied, hidden).map(isLive) shouldBe List(false, false)

    val other = directory("other")
    // Each of a time of its own, by which a scan tells them
    for ((path, n) <- numbered(1 to 10).zipWithIndex)
      Files.setLastModifiedTime(written(other, path, png(40).padTo(9000, 0.toByte)), FileTime.fromMillis(1000L * n))
    val second = external(other, "Of one size")
    scanTwice(second)
    val List(overwritten, moved) = assetsAt(second, numbered(1 to 2)): @unchecked
    Files.setPosixFilePermissions(other.resolve("1.png"), PosixFilePermissions.fromString("---------"))
    Files.move(other.resolve("1.png"), other.resolve("one.png"))
    scanAndSettle(second)
    Files.move(other.resolve("2.png"), other.resolve("one.png"), StandardCopyOption.REPLACE_EXISTING)
    scanAndSettle(second)
    originalsOf(second)(moved.persistedId) shouldBe "one.png"
    isLive(overwritten) shouldBe true
    scanAndSettle(second)
    List(overwritten, moved).map(isLive) shouldBe List(false, true)
  }

  test("A file that was in a closed directory until a moment ago, or went there as another took its name, keeps its asset") {

    /**
     * Setup:
     *
     * An External folder with ten assets. The files of two are moved into a new directory that the server may not list, and that
     * of a third is moved over the path of the second. Later the directory may be listed, and the first file in it is tagged
     * before a scan looks.
     *
     * Assertions:
     *
     * While the directory is closed the three assets stay, the third with its file at the path of the second. The scan that finds
     * the directory open gives the second its file there. It does not remove the first, whose content may have been there until
     * then. The next one, which misses it again, does.
     */
    assume(posixPermissions)
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 10))
    val three = assetsAt(archive, numbered(1 to 3))
    val closed = Files.createDirectory(dir.resolve("private"))
    for (path <- numbered(1 to 2)) Files.move(dir.resolve(path), closed.resolve(path))
    Files.move(dir.resolve("3.png"), dir.resolve("2.png"))

    withPermissions("---------", closed) {
      for (_ <- 1 to 3) {
        scanAndSettle(archive)
        three.map(isLive) shouldBe List(true, true, true)
      }
      originalsOf(archive)(three(2).persistedId) shouldBe "2.png"
    }
    tag(closed.resolve("1.png"))
    scanAndSettle(archive)
    three.map(isLive) shouldBe List(true, true, true)
    originalsOf(archive)(three(1).persistedId) shouldBe "private/2.png"
    scanAndSettle(archive)
    three.map(isLive) shouldBe List(false, true, true)
  }

  test("A clock that is set back costs no asset whose file is in a closed directory") {

    /**
     * Setup:
     *
     * An External folder with ten assets, added the day before. The files of two are moved into a new directory that the server
     * may not list, which a scan finds. Then the clock is set back by an hour, and a third file is moved there.
     *
     * Assertions:
     *
     * The three assets are there for as long as the directory is closed and no day has passed. Once it is open each has its file
     * there.
     */
    assume(posixPermissions)
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 10))
    val three = assetsAt(archive, numbered(1 to 3))
    testContext.letExternalFilesRest(Duration.ofDays(1))
    val closed = Files.createDirectory(dir.resolve("private"))
    for (path <- numbered(1 to 2)) Files.move(dir.resolve(path), closed.resolve(path))

    withPermissions("-wx------", closed) {
      scanAndSettle(archive)
      testContext.letExternalFilesRest(Duration.ofHours(-1))
      Files.move(dir.resolve("3.png"), closed.resolve("3.png"))
      for (_ <- 1 to 4) {
        scanAndSettle(archive)
        three.map(isLive) shouldBe List(true, true, true)
        testContext.letExternalFilesRest(Duration.ofHours(1))
      }
      statusOf(archive) shouldBe ExternalFolderStatus.Available
    }
    scanAndSettle(archive)
    three.map(asset => originalsOf(archive)(asset.persistedId)) shouldBe numbered(1 to 3, in = "private/")
  }

  test("An asset whose content is in the file of another that could not be read has it once the server may read that") {

    /**
     * Setup:
     *
     * An External folder with ten assets. The file of the first is copied over that of the second, which the server may not read
     * then, so that one is given up. Then the first file is deleted. Later the server may read the second.
     *
     * Assertions:
     *
     * Neither asset is removed while the file cannot be read. The scan that can read it, though nothing of it changed, gives it
     * to the first asset, whose content it has. The content of the second is nowhere, so that one is removed.
     */
    assume(posixPermissions)
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 10))
    val two = assetsAt(archive, numbered(1 to 2))
    Files.copy(dir.resolve("1.png"), dir.resolve("2.png"), StandardCopyOption.REPLACE_EXISTING)

    withPermissions("---------", dir.resolve("2.png")) {
      for (_ <- 1 to 4) scanAndSettle(archive)
      Files.delete(dir.resolve("1.png"))
      for (_ <- 1 to 3) {
        scanAndSettle(archive)
        two.map(isLive) shouldBe List(true, true)
      }
    }
    scanAndSettle(archive)
    originalsOf(archive)(two(0).persistedId) shouldBe "2.png"
    scanTwice(archive)
    two.map(isLive) shouldBe List(true, false)
  }

  test("An asset whose content is in a closed directory by the file of another keeps it, though its own file goes later") {

    /**
     * Setup:
     *
     * An External folder with ten assets. The file of the first is copied over that of the second, which is then moved into a new
     * directory that the server may not list. Once the scans have missed it there, the first file is deleted. Later the directory
     * may be listed.
     *
     * Assertions:
     *
     * Neither asset is removed while the directory is closed: the second may be there, and so may the content of the first. Once
     * it is open the first has the file in it, whose content that is. The content of the second is nowhere, so it is removed.
     */
    assume(posixPermissions)
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 10))
    val two = assetsAt(archive, numbered(1 to 2))
    Files.copy(dir.resolve("1.png"), dir.resolve("2.png"), StandardCopyOption.REPLACE_EXISTING)
    scanTwice(archive)
    val closed = Files.createDirectory(dir.resolve("private"))
    Files.move(dir.resolve("2.png"), closed.resolve("2.png"))

    withPermissions("---------", closed) {
      scanTwice(archive)
      Files.delete(dir.resolve("1.png"))
      for (_ <- 1 to 3) {
        scanAndSettle(archive)
        two.map(isLive) shouldBe List(true, true)
      }
    }
    scanTwice(archive)
    originalsOf(archive)(two(0).persistedId) shouldBe "private/2.png"
    two.map(isLive) shouldBe List(true, false)
  }

  test("What an Admin accepts of a Removal hold is what they were shown, whatever changed since and whatever the clock said") {

    /**
     * Setup:
     *
     * An External folder with ten assets. Six files are overwritten with other pictures, and it is on a Removal hold. One more
     * scan finds the other four changed too, and has not read them. An Admin is shown the hold again, and accepts it. Then the
     * ten are overwritten once more.
     *
     * Assertions:
     *
     * The Admin was shown six both times. The six are refreshed, and of the four nothing was accepted. The ten that changed once
     * more are on a hold anew, and none of them is refreshed.
     *
     * Edge cases:
     *
     * After an edit of the path to a directory that has other files for three assets, two of which no scan has read yet, the
     * Admin's word on the one does not prove the path.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 10))
    val all = assetsAt(archive, numbered(1 to 10))
    for (n <- 1 to 6) written(dir, s"$n.png", png(100 + n))
    for (_ <- 1 to 2) scanAndSettle(archive)
    externalFolders.removalHold(archive.persistedId).get.changed shouldBe 6
    for (n <- 7 to 10) written(dir, s"$n.png", png(100 + n))
    scanAndSettle(archive)
    val shown = externalFolders.removalHold(archive.persistedId).get
    shown.changed shouldBe 6
    externalFolders.acceptChanges(archive.persistedId, shown.bound)
    testContext.externalMemory(archive).filter(_.isTold).map(_.relPath).toSet shouldBe numbered(1 to 6).toSet
    for (_ <- 1 to 3) scanAndSettle(archive)
    all.take(6).zipWithIndex.foreach((asset, n) => now(asset).checksum shouldBe Sha256.hex(dir.resolve(s"${n + 1}.png")))

    val before = all.map(asset => now(asset).checksum)
    for (n <- 1 to 10) written(dir, s"$n.png", png(130 + n))
    for (_ <- 1 to 4) scanAndSettle(archive)
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold
    all.map(asset => now(asset).checksum) shouldBe before

    val (first, second) = (directory("first"), directory("second"))
    val edited = withImages(first, numbered(1 to 12))
    for (path <- numbered(1 to 12)) Files.copy(first.resolve(path), second.resolve(path), StandardCopyOption.COPY_ATTRIBUTES)
    written(second, "1.png", png(90))
    editTo(edited, second)
    scanTwice(edited)
    for (n <- 2 to 3) written(second, s"$n.png", png(90 + n))
    scanAndSettle(edited)
    externalFolders.acceptChanges(edited.persistedId, externalFolders.removalHold(edited.persistedId).get.bound)
    stored(edited).isPathUnproven shouldBe true
    for (_ <- 1 to 2) scanAndSettle(edited)
    (statusOf(edited), stored(edited).isPathUnproven) shouldBe (ExternalFolderStatus.OnHold, true)
  }

  test("Files that are overwritten with one picture keep their assets, and an Admin is told how many stay as they were") {

    /**
     * Setup:
     *
     * An External folder with ten assets, each with work done on it, whose files are all overwritten with one picture, as a sync
     * that went wrong does. Another one with ten, two of whose files are overwritten with copies of an asset of the Library's
     * own.
     *
     * Assertions:
     *
     * The first is on a Removal hold of ten, nine of which stay as they were: a content has one asset. Once an Admin has accepted
     * it, one asset is refreshed, and the nine are there with all their work, however many scans come. The hold is over, and the
     * scan's note says that their files are copies. The two of the second stay unasked.
     *
     * Edge cases:
     *
     * A copy that came to stay is no reason to ask an Admin of the changes that come later, and a new file of that content is one
     * that is already in the Library. Once the copy's file is a picture of its own the asset is refreshed. With the file deleted
     * it is removed as any.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 10))
    val all = assetsAt(archive, numbered(1 to 10))
    all.foreach(workOn)
    val work = all.map(asset => asset.persistedId -> workOf(asset.persistedId)).toMap
    val placeholder = png(120)
    numbered(1 to 10).foreach(written(dir, _, placeholder))
    for (_ <- 1 to 2) scanAndSettle(archive)
    val shown = externalFolders.removalHold(archive.persistedId).get
    (shown.assets, shown.changed, shown.copies) shouldBe (0, 10, 9)
    externalFolders.acceptChanges(archive.persistedId, shown.bound)
    for (_ <- 1 to 4) scanAndSettle(archive)

    all.filterNot(isLive) shouldBe Nil
    statusOf(archive) shouldBe ExternalFolderStatus.Available
    val (refreshed, kept) = all.partition(asset => now(asset).checksum != asset.checksum)
    (refreshed.size, kept.size) shouldBe (1, 9)
    kept.foreach(asset => workOf(asset.persistedId) shouldBe work(asset.persistedId))
    stored(archive).scanNote.get should include("9 assets")

    val other = directory()
    val second = withImages(other, numbered(1 to 10), size = 60)
    val List(one, two) = assetsAt(second, numbered(1 to 2)): @unchecked
    val own = ownAsset(png(140))
    for (path <- numbered(1 to 2)) written(other, path, assets.readOriginal(own)(_.readAllBytes()))
    for (_ <- 1 to 4) scanAndSettle(second)
    (statusOf(second), isLive(one), isLive(two)) shouldBe (ExternalFolderStatus.Available, true, true)

    for (n <- 3 to 6) written(other, s"$n.png", png(150 + n))
    val rewritten = assetsAt(second, numbered(3 to 6))
    def areRefreshed(some: List[Asset], numbers: Seq[Int]): Unit = {
      for (_ <- 1 to 3) scanAndSettle(second)
      statusOf(second) shouldBe ExternalFolderStatus.Available
      some.map(now(_).checksum) shouldBe numbers.map(n => Sha256.hex(other.resolve(s"$n.png")))
    }
    written(other, "more.png", Files.readAllBytes(other.resolve("2.png")))
    areRefreshed(rewritten, 3 to 6)
    memory(second)("more.png")._1 shouldBe State.Duplicate
    written(other, "1.png", png(170))
    Files.delete(other.resolve("2.png"))
    areRefreshed(List(one), List(1))
    isLive(two) shouldBe false
  }

  test("A volume in the directory that another takes the place of keeps its assets as they were, however few they are") {

    /**
     * Setup:
     *
     * An External folder with 20 assets and three more in "card", where a volume is mounted: the scans noted it so, which the
     * test writes for them. Without the volume, other pictures are at the paths of the three, and one is the copy of an asset of
     * the Library's own. Then the volume is back.
     *
     * Assertions:
     *
     * The three are few, and are held: no asset is removed or refreshed, however many scans come and whatever else is found
     * there. Once the volume is back they are as they were, with all their work, and the hold is over.
     */
    val dir = directory()
    val card = numbered(1 to 3, in = "card/")
    val archive = withImages(dir, numbered(1 to 20) ++ card)
    val three = assetsAt(archive, card)
    three.foreach(workOn)
    val work = three.map(asset => workOf(asset.persistedId))
    testContext.noteVolume(archive, "card")

    val away = directory("away").resolve("card")
    Files.move(dir.resolve("card"), away)
    for ((path, n) <- card.zipWithIndex) written(dir, path, png(90 + n))
    written(dir, "card/1.png", assets.readOriginal(ownAsset(png(100)))(_.readAllBytes()))
    written(dir, "card/new.png", png(110))
    for (_ <- 1 to 4) scanAndSettle(archive)
    tag(dir.resolve("card/2.png"))
    for (_ <- 1 to 3) scanAndSettle(archive)
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold
    three.map(now(_).checksum) shouldBe three.map(_.checksum)

    org.apache.commons.io.FileUtils.deleteDirectory(dir.resolve("card").toFile)
    Files.move(away, dir.resolve("card"))
    for (_ <- 1 to 3) scanAndSettle(archive)
    statusOf(archive) shouldBe ExternalFolderStatus.Available
    three.map(now(_).checksum) shouldBe three.map(_.checksum)
    three.map(asset => workOf(asset.persistedId)) shouldBe work
    three.map(asset => originalsOf(archive)(asset.persistedId)) shouldBe card
  }

  test("An asset of a volume that another took the place of stays as it was, whatever is moved out of that one or into it") {

    /**
     * Setup:
     *
     * An External folder with 20 assets and three more in "card", where a volume is mounted: the scans noted it so, which the
     * test writes for them. Without the volume, other pictures are at the paths of the three. The scans read them. Then one is
     * moved out of "card", and the file of one of the 20 is moved over another.
     *
     * Assertions:
     *
     * The three are held. The first is not refreshed though its picture seems to be on the directory's own volume now, and the
     * second is not removed though its place is the one that the moved file came from. Once the volume is back all three are as
     * they were.
     */
    val dir = directory()
    val card = numbered(1 to 3, in = "card/")
    val archive = withImages(dir, numbered(1 to 20) ++ card)
    val three = assetsAt(archive, card)
    testContext.noteVolume(archive, "card")

    val away = directory("away").resolve("card")
    Files.move(dir.resolve("card"), away)
    for ((path, n) <- card.zipWithIndex) written(dir, path, png(90 + n))
    for (_ <- 1 to 2) scanAndSettle(archive)
    Files.move(dir.resolve("card/1.png"), dir.resolve("out.png"))
    Files.move(dir.resolve("20.png"), dir.resolve("card/2.png"), StandardCopyOption.REPLACE_EXISTING)
    for (_ <- 1 to 4) scanAndSettle(archive)
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold
    three.map(isLive) shouldBe List(true, true, true)
    three.map(now(_).checksum) shouldBe three.map(_.checksum)

    org.apache.commons.io.FileUtils.deleteDirectory(dir.resolve("card").toFile)
    Files.move(away, dir.resolve("card"))
    for (_ <- 1 to 3) scanAndSettle(archive)
    three.map(now(_).checksum) shouldBe three.map(_.checksum)
    three.map(asset => originalsOf(archive)(asset.persistedId)) shouldBe card
  }

  test("A real volume that is swapped for another with the same file names keeps its assets as they were") {

    /**
     * Setup:
     *
     * Two disk images, which macOS lets any account make and mount; elsewhere the test is cancelled. Each has three pictures
     * under the names that a camera gives them, and one under a name of its own. The first is mounted at "card" in the directory
     * of an External folder with 20 files of its own. The second is mounted in its place, and then the first again. This is done
     * where the pictures of the second are in the Library already, and where they are not. It is cancelled too where the system
     * does not answer.
     *
     * Assertions:
     *
     * The External folder is on a Removal hold while the second is there, and no asset is removed or refreshed. With the first
     * back each of its four is as it was, with all its work.
     *
     * Edge cases:
     *
     * The picture that the second alone has was imported while that was there. It is held from then on, as the files of the first
     * were not there along with it.
     */
    assume(System.getProperty("os.name").startsWith("Mac"))
    for (isImported <- List(true, false)) withClue(s"imported: $isImported: ") {
      val images = directory("images")
      val dir = directory("shown")
      val at = Files.createDirectory(dir.resolve("card"))
      def mount(name: String): Unit =
        run("hdiutil", "attach", "-nobrowse", "-mountpoint", at.toString, images.resolve(s"$name.dmg").toString)
      def unmount(): Unit = run("hdiutil", "detach", "-force", at.toString)
      for (name <- List("one", "two"))
        run("hdiutil", "create", "-size", "8m", "-fs", "HFS+", "-volname", name, images.resolve(s"$name.dmg").toString)
      mount("two")
      val others = (1 to 3).map(n => png(80 + n))
      for ((bytes, n) <- others.zipWithIndex) written(at, s"DCIM/IMG_000${n + 1}.png", bytes)
      image(at, "DCIM/two.png", size = 90)
      unmount()
      if (isImported) others.foreach(ownAsset)
      mount("one")
      try {
        val card = (1 to 3).map(n => s"card/DCIM/IMG_000$n.png") :+ "card/DCIM/one.png"
        val archive = withImages(dir, numbered(1 to 20) ++ card)
        val four = assetsAt(archive, card)
        four.foreach(workOn)
        val work = four.map(asset => workOf(asset.persistedId))

        unmount()
        mount("two")
        for (_ <- 1 to 4) scanAndSettle(archive)
        statusOf(archive) shouldBe ExternalFolderStatus.OnHold
        four.map(now(_).checksum) shouldBe four.map(_.checksum)
        val ofSecond = assetAt(archive, "card/DCIM/two.png")

        unmount()
        mount("one")
        for (_ <- 1 to 3) scanAndSettle(archive)
        four.map(asset => originalsOf(archive)(asset.persistedId)) shouldBe card
        four.map(asset => workOf(asset.persistedId)) shouldBe work
        (statusOf(archive), isLive(ofSecond)) shouldBe (ExternalFolderStatus.OnHold, true)
        externalFolders.removalHold(archive.persistedId).get.firstGone shouldBe List("card/DCIM/two.png")
      } finally Try(unmount()): Unit
    }
  }

  test("A real volume that is mounted over the files of the directory itself holds them, and the Admin is told of it") {

    /**
     * Setup:
     *
     * Two disk images, which macOS lets any account make and mount; elsewhere the test is cancelled. One is empty but for what
     * the system puts there, and one has a picture under the name that a file has in "card", a directory of an External folder
     * with 20 files beside it. Each is mounted over "card". It is cancelled too where the system does not answer.
     *
     * Assertions:
     *
     * Either way the asset of the file stays and is on hold, and the reason is the volume that is mounted there now. A server
     * that has not scanned since its start gives no reason.
     *
     * Edge cases:
     *
     * Once the volume is gone the asset has its file, and there is no hold.
     */
    assume(System.getProperty("os.name").startsWith("Mac"))
    val (images, dir) = (directory("images"), directory("shown"))
    val archive = withImages(dir, numbered(1 to 20) :+ "card/1.png")
    val asset = assetAt(archive, "card/1.png")
    val at = dir.resolve("card")
    for (name <- List("empty", "other")) withClue(s"$name: ") {
      val isOther = name == "other"
      run("hdiutil", "create", "-size", "8m", "-fs", "HFS+", "-volname", name, images.resolve(s"$name.dmg").toString)
      run("hdiutil", "attach", "-nobrowse", "-mountpoint", at.toString, images.resolve(s"$name.dmg").toString)
      try {
        if (isOther) image(dir, "card/1.png", size = 90)
        for (_ <- 1 to 3) scanAndSettle(archive)
        val detail = externalFolders.holdInDetail(archive.persistedId).get
        (detail.hold.assets, detail.hold.changed, detail.reasons) shouldBe
          (if (isOther) 0 else 1, if (isOther) 1 else 0, List(HoldReason.VolumeOver("card")))
        new ExternalFolderService(testApp).holdInDetail(archive.persistedId).get.reasons shouldBe List(HoldReason.Unknown)
        now(asset).checksum shouldBe asset.checksum
      } finally run("hdiutil", "detach", "-force", at.toString)
      for (_ <- 1 to 2) scanAndSettle(archive)
      (statusOf(archive), originalsOf(archive)(asset.persistedId)) shouldBe (ExternalFolderStatus.Available, "card/1.png")
    }
  }

  /** Runs a command of the system's, which may hang where others use its disk images at once: the test is cancelled then */
  private def run(command: String*): Unit = {
    val output = directory("output").resolve("output.txt")
    val process = new ProcessBuilder(command*).redirectErrorStream(true).redirectOutput(output.toFile).start()
    if (!process.waitFor(1, TimeUnit.MINUTES)) {
      (process.descendants().toList.asScala.toList :+ process.toHandle).foreach(_.destroyForcibly())
      cancel(s"No answer from ${command.mkString(" ")}")
    }
    withClue(Files.readString(output))(process.exitValue shouldBe 0)
  }

  test("A directory that is moved to another disk a few files at a time is held once a day's removals are many") {

    /**
     * Setup:
     *
     * An External folder with 60 assets and a removal limit of 20. Its files are moved to another disk, four between two scans.
     * Then one with 12, under the limit of 50, whose files go two at a time.
     *
     * Assertions:
     *
     * Of the first, no more than 19 assets are removed before it is on a Removal hold, and none after that: the 20th is asked of.
     * Of the second no more than 6, half of those there were. With the path edited to the other disk once all the files are
     * there, the assets that were held have their files.
     *
     * Edge cases:
     *
     * A day after its last removal, one file that is deleted from an External folder is removed unasked again. What an Admin
     * removed counts for nothing: of 20 files they let go of 15, and one of the five that are left is removed unasked then.
     */
    // How many that the scans removed count with those on hold, by the rule that has put them there
    def removedLatelyBy(externalFolder: ExternalFolder): List[Int] =
      externalFolders.holdInDetail(externalFolder.persistedId).get.reasons.map {
        case HoldReason.AtLimit(removedLately) => removedLately
        case HoldReason.MostFiles(removedLately) => removedLately
        case other => fail(s"The hold is for $other")
      }
    def trickle(count: Int, atOnce: Int, limit: Int): (ExternalFolder, Path, Int) =
      withSetting(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT, limit.toString) {
        val (dir, disk) = (directory(), directory("disk"))
        val archive = withImages(dir, numbered(1 to count))
        for (files <- (1 to count).grouped(atOnce)) {
          if (files.last == count) textFile(dir, "left.txt")
          files.foreach(n => Files.move(dir.resolve(s"$n.png"), disk.resolve(s"$n.png")))
          scanAndSettle(archive)
        }
        for (_ <- 1 to 2) scanAndSettle(archive)
        statusOf(archive) shouldBe ExternalFolderStatus.OnHold
        val left = originalsOf(archive).size
        removedLatelyBy(archive) shouldBe List(count - left)
        (archive, disk, left)
      }

    val (archive, disk, left) = trickle(count = 60, atOnce = 4, limit = 20)
    left should be >= 41
    val held = originalsOf(archive)
    editTo(archive, disk)
    for (_ <- 1 to 3) scanAndSettle(archive)
    held.toSet.subsetOf(originalsOf(archive).toSet) shouldBe true
    statusOf(archive) shouldBe ExternalFolderStatus.Available

    trickle(count = 12, atOnce = 2, limit = 50)._3 should be >= 6

    val dir = directory()
    val third = withImages(dir, numbered(1 to 4))
    for (n <- 1 to 2) {
      Files.delete(dir.resolve(s"$n.png"))
      scanTwice(third)
      originalsOf(third) should have size (4 - n)
      testContext.letExternalFilesRest(Duration.ofHours(25))
    }
    statusOf(third) shouldBe ExternalFolderStatus.Available

    val asked = directory()
    val fourth = withImages(asked, numbered(1 to 20))
    for (path <- numbered(1 to 15)) Files.delete(asked.resolve(path))
    scanTwice(fourth)
    val hold = externalFolders.removalHold(fourth.persistedId).get
    (hold.assets, removedLatelyBy(fourth)) shouldBe (15, List(0))
    externalFolders.removeGone(fourth.persistedId, hold.bound).removed shouldBe 15
    Files.delete(asked.resolve("16.png"))
    scanTwice(fourth)
    (statusOf(fourth), originalsOf(fourth).size) shouldBe (ExternalFolderStatus.Available, 4)
  }

  test("Files that are moved into a directory that the server may not list keep their assets") {

    /**
     * Setup:
     *
     * An External folder with 12 assets, three of them in "trip", and a directory "lost+found" that the server never could list.
     * "trip" is moved into a new directory, "private", which the server may not list. Beside that, one file is deleted the day
     * before.
     *
     * Assertions:
     *
     * The three assets stay through the scans, and after a day the External folder is on a Removal hold. Once "private" can be
     * listed each has its file there. The one that was deleted is removed, as "lost+found" was closed before it went.
     *
     * Edge cases:
     *
     * So it is with a directory that was renamed as it was closed, and with files moved into one that was closed before, as
     * something came into it since.
     */
    assume(posixPermissions)
    val dir = directory()
    val system = Files.createDirectory(dir.resolve("lost+found"))
    withPermissions("---------", system) {
      val trip = numbered(1 to 3, in = "trip/")
      val archive = withImages(dir, numbered(1 to 9) ++ trip)
      val three = assetsAt(archive, trip)
      three.foreach(workOn)
      val deleted = assetAt(archive, "1.png")
      Files.delete(dir.resolve("1.png"))
      scanTwice(archive)
      isLive(deleted) shouldBe false

      def closed(directory: String)(scans: => Unit): Unit = {
        withPermissions("-wx------", dir.resolve(directory)) {
          scans
          three.filterNot(isLive) shouldBe Nil
          statusOf(archive) shouldBe ExternalFolderStatus.Available
        }
        for (_ <- 1 to 2) scanAndSettle(archive)
      }

      Files.createDirectory(dir.resolve("private"))
      Files.move(dir.resolve("trip"), dir.resolve("private/trip"))
      closed("private")(for (_ <- 1 to 4) scanAndSettle(archive))
      three.map(asset => originalsOf(archive)(asset.persistedId)) shouldBe numbered(1 to 3, in = "private/trip/")

      Files.move(dir.resolve("private"), dir.resolve("hidden"))
      closed("hidden")(for (_ <- 1 to 3) scanAndSettle(archive))
      three.map(asset => originalsOf(archive)(asset.persistedId)) shouldBe numbered(1 to 3, in = "hidden/trip/")

      Files.move(dir.resolve("hidden/trip"), dir.resolve("trip"))
      for (_ <- 1 to 2) scanAndSettle(archive)
      closed("hidden") {
        for (_ <- 1 to 2) scanAndSettle(archive)
        Files.move(dir.resolve("trip"), dir.resolve("hidden/trip"))
        for (_ <- 1 to 3) scanAndSettle(archive)
      }
      three.map(asset => originalsOf(archive)(asset.persistedId)) shouldBe numbered(1 to 3, in = "hidden/trip/")

      withPermissions("---------", dir.resolve("hidden")) {
        Files.delete(dir.resolve("2.png"))
        for (_ <- 1 to 2) scanAndSettle(archive)
        testContext.letExternalFilesRest(Duration.ofDays(1))
        scanAndSettle(archive)
        statusOf(archive) shouldBe ExternalFolderStatus.OnHold
      }
    }
  }

  test("An Admin's removal takes no asset whose file is back under a name that was there before, and says which files stay") {

    /**
     * Setup:
     *
     * An External folder with ten assets, six of whose files are gone and held since two days. A program then writes four of them
     * over the files of the other four assets. No scan has looked when an Admin asks for the removal that they were shown.
     *
     * Assertions:
     *
     * The two assets whose files are nowhere are removed. The four stay, as a file that may be theirs was not read yet, and the
     * next scans give each its file. The other four assets, whose files were overwritten, have lost their content, and stay until
     * the scans have judged that.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 10))
    val all = assetsAt(archive, numbered(1 to 10))
    val away = directory("away")
    for (path <- numbered(1 to 6)) Files.move(dir.resolve(path), away.resolve(path))
    for (_ <- 1 to 3) scanAndSettle(archive)
    testContext.letExternalFilesRest(Duration.ofDays(2))
    val hold = externalFolders.removalHold(archive.persistedId).get
    hold.assets shouldBe 6
    for (n <- 1 to 4)
      Files.move(away.resolve(s"$n.png"), dir.resolve(s"${n + 6}.png"), StandardCopyOption.REPLACE_EXISTING)

    externalFolders.removeGone(archive.persistedId, hold.bound) shouldBe RemovedGone(
      removed = 2,
      kept = 4,
      firstKept = (1 to 4).toList.map(n => KeptFile(s"$n.png", C.KEPT_UNREAD.format(s"${n + 6}.png"))))
    all.map(isLive) shouldBe List.fill(4)(true) ++ List.fill(2)(false) ++ List.fill(4)(true)
    for (_ <- 1 to 2) scanAndSettle(archive)
    for ((asset, n) <- all.take(4).zipWithIndex) {
      originalsOf(archive)(asset.persistedId) shouldBe s"${n + 7}.png"
      assets.originalOf(asset).map(Sha256.hex) shouldBe Some(asset.checksum)
    }
  }

  test("An Admin's removal finds an asset whose content is back in a copy that was gone with its file") {

    /**
     * Setup:
     *
     * An External folder with ten assets and a copy of the file of one. The files of six assets, that one among them, and the
     * copy are gone and held. The copy comes back, and no scan has looked when an Admin asks for the removal that they were
     * shown.
     *
     * Assertions:
     *
     * Nothing is removed, as it is not as it was shown any more: the asset has the copy for its original. The other five are
     * removed once the Admin has seen that.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 10))
    Files.copy(dir.resolve("1.png"), dir.resolve("copy.png"))
    scanTwice(archive)
    val asset = assetAt(archive, "1.png")
    val away = directory("away")
    for (path <- numbered(1 to 6) :+ "copy.png") Files.move(dir.resolve(path), away.resolve(path))
    scanTwice(archive)
    val shown = externalFolders.removalHold(archive.persistedId).get
    (shown.assets, shown.otherFiles) shouldBe (6, 1)

    Files.move(away.resolve("copy.png"), dir.resolve("copy.png"))
    intercept[IllegalOperationException](externalFolders.removeGone(archive.persistedId, shown.bound)).msg shouldBe
      E.EXTERNAL_HOLD_CHANGED
    originalsOf(archive)(asset.persistedId) shouldBe "copy.png"
    val now_ = externalFolders.removalHold(archive.persistedId).get
    (now_.assets, now_.otherFiles) shouldBe (5, 0)
    externalFolders.removeGone(archive.persistedId, now_.bound).removed shouldBe 5
    isLive(asset) shouldBe true
  }

  test("An Admin's removal takes what is gone, where one more file is held of which it cannot be told") {

    /**
     * Setup:
     *
     * An External folder with ten assets, seven of whose files are gone and held: six in "2020", in whose place a link to where
     * they went is put then, and one beside it. Then one whose six held files were in a directory that has an empty file at the
     * path of one of them.
     *
     * Assertions:
     *
     * The one that is surely gone is removed, and the six behind the link stay on hold. Of the second, five are removed and the
     * one with an empty file at its path stays on hold, until that is deleted and an Admin asks once more.
     */
    def held(how: String): (Path, ExternalFolder, Path) = {
      val dir = directory()
      val archive = withImages(dir, numbered(1 to 4) ++ numbered(1 to 6, in = "2020/"))
      val away = directory("disk").resolve("2020")
      Files.move(dir.resolve("2020"), away)
      if (how == "link") Files.delete(dir.resolve("1.png"))
      for (_ <- 1 to 3) scanAndSettle(archive)
      (dir, archive, away)
    }
    def remove(archive: ExternalFolder): RemovedGone =
      externalFolders.removeGone(archive.persistedId, externalFolders.removalHold(archive.persistedId).get.bound)

    val (dir, archive, away) = held("link")
    val one = assetAt(archive, "1.png")
    Files.createSymbolicLink(dir.resolve("2020"), away)
    scanAndSettle(archive)
    val kept = remove(archive)
    (kept.removed, kept.kept, kept.firstKept.head) shouldBe (1, 6, KeptFile("2020/1.png", C.KEPT_UNTOLD))
    isLive(one) shouldBe false
    originalsOf(archive).values.toSet shouldBe (numbered(2 to 4) ++ numbered(1 to 6, in = "2020/")).toSet
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold

    val (other, second, _) = held("empty")
    Files.createDirectory(other.resolve("2020"))
    val empty = Files.createFile(other.resolve("2020/1.png"))
    scanAndSettle(second)
    remove(second) shouldBe RemovedGone(removed = 5, kept = 1, firstKept = List(KeptFile("2020/1.png", C.KEPT_UNTOLD)))
    originalsOf(second).values.toSet shouldBe (numbered(1 to 4) :+ "2020/1.png").toSet
    statusOf(second) shouldBe ExternalFolderStatus.OnHold
    Files.delete(empty)
    remove(second) shouldBe RemovedGone(removed = 1, kept = 0, firstKept = Nil)
    (originalsOf(second).size, statusOf(second)) shouldBe (4, ExternalFolderStatus.Available)
  }

  test("A scan's note says which originals are behind a link or empty now, and their assets stay") {

    /**
     * Setup:
     *
     * An External folder with ten assets, four of them in "2020", which is moved to another disk with a link left in its place.
     * Then the link is taken away and the directory is back, but for one file that is empty.
     *
     * Assertions:
     *
     * The assets stay however long it lasts, with no hold, and the note names the first of the four. It is logged once. Then it
     * names the empty one, and once that is whole there is no note.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 6) ++ numbered(1 to 4, in = "2020/"))
    val before = originalsOf(archive)
    val away = directory("disk").resolve("2020")
    Files.move(dir.resolve("2020"), away)
    Files.createSymbolicLink(dir.resolve("2020"), away)
    val lines = LoggedLine.during {
      for (_ <- 1 to 3) scanAndSettle(archive)
      testContext.letExternalFilesRest(Duration.ofDays(30))
      scanAndSettle(archive)
    }
    (statusOf(archive), originalsOf(archive)) shouldBe (ExternalFolderStatus.Available, before)
    stored(archive).scanNote.get should (include("4 assets").and(include("2020/1.png")))
    lines.count(_.message.contains("is not scanned whole")) shouldBe 1

    Files.delete(dir.resolve("2020"))
    Files.move(away, dir.resolve("2020"))
    val content = Files.readAllBytes(dir.resolve("2020/3.png"))
    Files.write(dir.resolve("2020/3.png"), Array.emptyByteArray)
    for (_ <- 1 to 3) scanAndSettle(archive)
    stored(archive).scanNote.get should include("2020/3.png")
    originalsOf(archive) shouldBe before
    Files.write(dir.resolve("2020/3.png"), content)
    for (_ <- 1 to 3) scanAndSettle(archive)
    (stored(archive).scanNote, originalsOf(archive)) shouldBe (None, before)
  }

  test("Originals that cannot be read any more hold up no refresh of another, and leave a new path to be proven") {

    /**
     * Setup:
     *
     * An External folder with three assets. Two files are rewritten, and the server may not read them, so they are given up. Then
     * the third is rewritten with another picture. Another External folder has ten assets, the file of one of which is no picture
     * any more and is given up for that. Its directory is moved, and the path edited. Then one file is tagged.
     *
     * Assertions:
     *
     * The third asset is refreshed, though two of three originals are others than they were. The path of the second is proven,
     * and its tagged asset refreshed. Neither is on a hold.
     *
     * Edge cases:
     *
     * While no file is gone, a scan does not read again what was given up.
     */
    assume(posixPermissions)
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 3))
    withPermissions("---------", numbered(1 to 2).map(image(dir, _, size = 90))*) {
      for (_ <- 1 to 4) scanAndSettle(archive)
      val third = assetAt(archive, "3.png")
      written(dir, "3.png", png(100))
      for (_ <- 1 to 3) scanAndSettle(archive)
      now(third).checksum shouldBe Sha256.hex(dir.resolve("3.png"))
      statusOf(archive) shouldBe ExternalFolderStatus.Available

      var read = List.empty[String]
      val reading = new ExternalFolderService(testApp) {
        override def describe(externalFolder: ExternalFolder, file: Found): AssetWithData = {
          read ::= file.relPath
          super.describe(externalFolder, file)
        }
      }
      scan(archive, service = reading)
      read shouldBe Nil
    }

    val from = directory("from")
    val second = withImages(from, numbered(1 to 10))
    textFile(from, "1.png")
    for (_ <- 1 to 4) scanAndSettle(second)
    val to = directory("to").resolve("moved")
    Files.move(from, to)
    editTo(second, to)
    for (_ <- 1 to 3) scanAndSettle(second)
    (statusOf(second), stored(second).isPathUnproven) shouldBe (ExternalFolderStatus.Available, false)
    val tagged = assetAt(second, "2.png")
    tag(to.resolve("2.png"))
    for (_ <- 1 to 3) scanAndSettle(second)
    now(tagged).checksum shouldBe Sha256.hex(to.resolve("2.png"))
    statusOf(second) shouldBe ExternalFolderStatus.Available
  }
}
