package altitude.core.integration

import java.nio.file.Files
import java.nio.file.Path
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude

/** Stacks of External assets, which follow their files and which nobody moves or recycles */
@DoNotDiscover class StackExternalTests(override val testApp: Altitude) extends Stacks with ExternalDirectories {

  private def move(dir: Path, from: String, to: String): Unit = {
    Files.createDirectories(dir.resolve(to).getParent)
    Files.move(dir.resolve(from), dir.resolve(to)): Unit
  }

  test("A Stack of External assets follows their files to another directory, or parts from those that go alone") {

    /**
     * Setup:
     *
     * An External folder with a Stack of four in one directory. First one hidden asset's file is moved elsewhere, then the
     * primary's, and then the directory with the two that are left is renamed.
     *
     * Assertions:
     *
     * The hidden asset that moves alone is on its own. When the primary moves alone, the next one is the primary of the rest, and
     * the two that move together stay a Stack.
     *
     * Edge cases:
     *
     * A move and a recycle by the user leave the Stack where it is, and name every asset of it as External.
     */
    val dir = directory()
    val archive = withImages(dir, List("Trip/1.png", "Trip/2.png", "Trip/3.png", "Trip/4.png", "stay/5.png", "stay/6.png"))
    val stack = (1 to 4).toList.map(n => assetAt(archive, s"Trip/$n.png"))
    stacked(stack*)

    val library = testApp.service.library
    library.recycleAssets(ids(stack.head)).external shouldBe ids(stack*)
    library.moveAssetsToFolder(ids(stack.head), testContext.repository.rootFolderId).external shouldBe ids(stack*)
    stackWith(stack.head) should have size 4

    val hidden = stack.find(_.persistedId == stackWith(stack.head)(1)).get
    val nameOf = stack.map(asset => asset.persistedId -> asset.fileName).toMap
    def moveAlone(asset: String): Unit = {
      move(dir, s"Trip/${nameOf(asset)}", s"Alone/${nameOf(asset)}")
      scanTwice(archive): Unit
      requireStacksHold()
    }

    moveAlone(hidden.persistedId)
    primaryOf(hidden) shouldBe None
    stackWith(stack.head) should have size 3

    val rest = stackWith(stack.head).tail
    moveAlone(stack.head.persistedId)
    stackWith(stack.find(_.persistedId == rest.head).get) shouldBe rest

    Files.move(dir.resolve("Trip"), dir.resolve("Travel"))
    scanTwice(archive)
    testApp.service.stack.stackOf(assets.getById(rest.head)).map(_.assetIds) shouldBe Some(rest)
  }

  test("Assets that a scan leaves in their folder leave a Stack whose primary it moves away") {

    /**
     * Setup:
     *
     * An External folder with a Stack of three in one directory. A scan follows all three files in one go: the primary's into
     * another directory, and the others as their directory is renamed in case alone.
     *
     * Assertions:
     *
     * The others are in their folder under their names, so nothing of their rows changes but the Stack: neither names the
     * primary, which is in another folder.
     */
    val archive = withImages(directory(), List("Trip/1.png", "Trip/2.png", "Trip/3.png"))
    val List(primary, second, third) = (1 to 3).toList.map(n => assetAt(archive, s"Trip/$n.png")): @unchecked
    stacked(primary, second, third)

    val paths = Map(primary -> "Alone/1.png", second -> "trip/2.png", third -> "trip/3.png")
    testApp.service.externalAsset.placeExternalAssets(
      archive,
      paths.map((asset, path) => asset.persistedId -> path),
      mirrored = Set(List("Alone"), List("trip")))

    now(primary).folderId should not be second.folderId
    List(second, third).map(asset => (now(asset).folderId, primaryOf(asset))) shouldBe List.fill(2)((second.folderId, None))
  }

  test("The primary's file goes and another takes its place, and comes back on its own") {

    /**
     * Setup:
     *
     * An External folder with a Stack of three and other files. The primary's file is deleted and put back, and then that of a
     * hidden asset.
     *
     * Assertions:
     *
     * With the primary a Recoverable asset, the next one is the primary of the rest, so that the other is not lost from sight.
     * The first comes back on its own. The hidden asset comes back into the Stack that it left.
     */
    val dir = directory()
    val archive = withImages(dir, List("a.png", "b.png", "c.png") ++ (4 to 9).map(n => s"stay/$n.png"))
    val List(a, b, c) = List("a.png", "b.png", "c.png").map(assetAt(archive, _)): @unchecked
    stacked(a, b, c)
    val rest = stackWith(a).tail
    def goAndReturn(name: String)(whileGone: => Unit): Unit = {
      val content = Files.readAllBytes(dir.resolve(name))
      Files.delete(dir.resolve(name))
      scanTwice(archive)
      requireStacksHold()
      whileGone
      written(dir, name, content)
      scanTwice(archive): Unit
      requireStacksHold()
    }

    goAndReturn("a.png")(stackWith(List(b, c).find(_.persistedId == rest.head).get) shouldBe rest)
    primaryOf(a) shouldBe None

    val (primary, hidden) = if (rest.head == b.persistedId) (b, c) else (c, b)
    goAndReturn(hidden.fileName)(stackWith(primary) shouldBe Nil)
    stackWith(primary) shouldBe rest
  }
}
