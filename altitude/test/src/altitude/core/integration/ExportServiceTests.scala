package altitude.core.integration

import java.nio.file.Files
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.shouldBe

import altitude.core.Altitude
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.models.*
import altitude.core.util.SearchQuery

@DoNotDiscover class ExportServiceTests(override val testApp: Altitude) extends IntegrationTestCore with ExternalDirectories {

  private def exports = testApp.service.exports

  private def idsOf(assets: Asset*): Set[String] = assets.map(_.persistedId).toSet

  private def inBrowse(folder: Folder, withTriaged: Boolean = false): SearchQuery =
    new SearchQuery(params = SearchQuery.repositoryView(withTriaged), folderIds = Set(folder.persistedId))

  private def rootFolder: Folder = testApp.service.folder.getById(testContext.repository.rootFolderId)

  test("The contents of a folder hold every folder below it, those of the root folder the whole Library") {

    /**
     * Setup:
     *
     * A top-level folder with an asset and a folder in it with two, one of them edited, and a second top-level folder and the
     * root folder with an asset each. An asset of the inner folder is in the Trash. Another Library has an asset.
     *
     * Assertions:
     *
     * The first folder's contents are its asset and the two below it, each with the folders on the way to it, the size and the
     * type of its original, and whether it is edited. The root folder's are all five, its own asset with no folder. They are in
     * the order of the folders and then of the file names, numbers by their value. The same assets picked by their IDs give the
     * same contents.
     *
     * Edge cases:
     *
     * Picked IDs of the asset in the Trash, of the other Library's and of none add nothing. An Exclusion is left out of a search,
     * and a search with a description is refused.
     */
    val travel = testApp.service.folder.add("Travel")
    val paris = testApp.service.folder.add("Paris", parentId = travel.id)
    val archive = testApp.service.folder.add("Archive")
    def added(name: String, in: Folder): Asset =
      testContext.insertAsset(testContext.makeAsset(filename = name, folder = Some(in), user = Some(admin)))

    val tenth = added("IMG_10.jpg", in = paris)
    val second = added("IMG_2.jpg", in = paris)
    val ofTravel = added("map.jpg", in = travel)
    val ofArchive = added("old.jpg", in = archive)
    val ofRoot = added("top.jpg", in = rootFolder)
    val recycled = added("IMG_3.jpg", in = paris)
    testApp.service.library.recycleAssets(idsOf(recycled))
    testApp.service.asset.updateById(second.persistedId, Map(FieldConst.Asset.EDIT_REV -> 1))

    val otherLibrary = addLibrary()
    val foreign = asAdmin(otherLibrary) {
      testContext.insertAsset(testContext.makeAsset(repository = Some(otherLibrary), user = Some(admin)))
    }
    switchContextRepo(testContext.repository)

    def exported(asset: Asset, path: String*): ExportedAsset = ExportedAsset(
      asset.persistedId,
      asset.fileName,
      path.toList,
      asset.assetType,
      asset.sizeBytes,
      isEdited = asset == second,
      isExternal = false,
      isUnreadable = false)
    val inTravel = List(exported(ofTravel, "Travel"), exported(second, "Travel", "Paris"), exported(tenth, "Travel", "Paris"))
    val all = exported(ofRoot) :: exported(ofArchive, "Archive") :: inTravel

    exports.contentsMatching(inBrowse(travel), None) shouldBe inTravel
    exports.contentsMatching(inBrowse(rootFolder), None) shouldBe all
    exports.contentsMatching(inBrowse(rootFolder).withExceptIds(idsOf(ofRoot)), None) shouldBe all.tail

    val picked = idsOf(tenth, second, ofTravel, ofArchive, ofRoot, recycled, foreign) + UUID.randomUUID.toString
    exports.contents(picked) shouldBe all
    exports.contents(Set.empty) shouldBe Nil

    intercept[IllegalOperationException](exports.contentsMatching(inBrowse(rootFolder), Some("a dog on a beach")))
  }

  test("An export takes the triaged assets that its view shows, and none for a Guest") {

    /**
     * Setup:
     *
     * A folder with a sorted and a triaged asset, and a triaged asset in no folder.
     *
     * Assertions:
     *
     * An export of Browse takes the sorted asset alone, and the triaged ones too while it shows them. One of Triage takes the
     * triaged ones alone. Narrowed to the folder, either takes only what is in it. All three can be picked by their IDs. For a
     * Guest none of these takes a triaged asset.
     *
     * Edge cases:
     *
     * A Guest who picks a triaged asset by its ID gets nothing.
     */
    val folder = testApp.service.folder.add("Travel")
    def added(in: Option[Folder], isTriaged: Boolean): Asset =
      testContext.insertAsset(testContext.makeAsset(folder = in, user = Some(admin), isTriaged = isTriaged))
    val sorted = added(in = Some(folder), isTriaged = false)
    val triaged = added(in = Some(folder), isTriaged = true)
    val unfiled = added(in = None, isTriaged = true)

    val triage = new SearchQuery(params = SearchQuery.TRIAGE_VIEW)
    def taken: List[Set[String]] = List(
      exports.contentsMatching(inBrowse(rootFolder), None),
      exports.contentsMatching(inBrowse(rootFolder, withTriaged = true), None),
      exports.contentsMatching(inBrowse(folder, withTriaged = true), None),
      exports.contentsMatching(triage, None),
      exports.contentsMatching(triage.withFolderIds(Set(folder.persistedId)), None),
      exports.contents(idsOf(sorted, triaged, unfiled)),
      exports.contents(idsOf(unfiled))
    ).map(_.map(_.assetId).toSet)

    taken shouldBe List(
      idsOf(sorted),
      idsOf(sorted, triaged, unfiled),
      idsOf(sorted, triaged),
      idsOf(triaged, unfiled),
      idsOf(triaged),
      idsOf(sorted, triaged, unfiled),
      idsOf(unfiled)
    )

    switchContextUser(testContext.persistUser(Some(testContext.makeUser().copy(accountType = AccountType.Guest))))
    val ofSorted = idsOf(sorted)
    taken shouldBe List(ofSorted, ofSorted, ofSorted, Set.empty, Set.empty, ofSorted, Set.empty)
  }

  test("An export tells which External assets cannot be read and leaves out the Recoverable ones") {

    /**
     * Setup:
     *
     * Two External folders, with eight assets and two, and an asset of the Library's own. A file of the first is deleted and its
     * asset removed. Then another is deleted, and the directory of the second is moved away, and one scan of each finds that.
     *
     * Assertions:
     *
     * The export holds every asset but the removed one, and says that those of the first External folder and the second are
     * External. Of these the one whose file is gone and the two whose directory is away cannot be read. Every other can.
     *
     * Edge cases:
     *
     * The removed asset, a Recoverable asset now, is left out where its ID is picked too.
     */
    val (dir, driveDir) = (directory(), directory("drive"))
    val archive = withImages(dir, numbered(1 to 8))
    val drive = withImages(driveDir, numbered(1 to 2), size = 60)
    val own = testContext.insertAsset(testContext.makeAsset(user = Some(admin)))
    val removed = assetAt(archive, "1.png")
    val gone = assetAt(archive, "2.png")
    val kept = numbered(3 to 8).map(assetAt(archive, _))
    val onDrive = numbered(1 to 2).map(assetAt(drive, _))

    Files.delete(dir.resolve("1.png"))
    scanTwice(archive)
    recoverable shouldBe idsOf(removed)
    Files.delete(dir.resolve("2.png"))
    Files.move(driveDir, driveDir.resolveSibling(s"${driveDir.getFileName}-unmounted"))
    List(archive, drive).foreach(scanAndSettle)

    val external = idsOf(gone +: (kept ++ onDrive)*)
    val byView = exports.contentsMatching(inBrowse(rootFolder), None)
    byView.map(_.assetId).toSet shouldBe external ++ idsOf(own)
    byView.filter(_.isExternal).map(_.assetId).toSet shouldBe external
    byView.filter(_.isUnreadable).map(_.assetId).toSet shouldBe idsOf(gone +: onDrive*)
    exports.contents(external ++ idsOf(own, removed)) shouldBe byView
  }
}
