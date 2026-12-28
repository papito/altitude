package altitude.core.integration

import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.models.Asset
import altitude.core.models.Feature
import altitude.core.models.Folder
import altitude.core.util.SearchQuery

/** Stacks in a Library that has a Feature turned off. What Stacks do with every Feature on is in the other suites about them. */
@DoNotDiscover class StackFeatureTests(override val testApp: Altitude) extends Stacks with WholeSearches {

  private def insert(n: Int, folder: Option[Folder] = None, isTriaged: Boolean = false): List[Asset] =
    List.fill(n)(testContext.insertAsset(testContext.makeAsset(folder = folder, isTriaged = isTriaged)))

  test("Turning Triage off sorts every Stack whole, and says ahead how many assets that is") {

    /**
     * Setup:
     *
     * In Triage, a Stack of three in no folder, one of two in a folder and an asset in none. In the Trash, one more asset that
     * the first Stack hid, and the primary of a third Stack, whose other two assets are in Triage.
     *
     * Assertions:
     *
     * The number told before counts what the Stacks hide, and is what the Library's stats say was sorted. Every Stack is as it
     * was, in Browse, those in no folder in the root folder, and Browse shows one result for each and one for the other asset.
     *
     * Edge cases:
     *
     * The asset in the Trash is hidden by its primary again once it is restored, beside it in the root folder. The primary in the
     * Trash comes back on its own, as its Stack has another.
     */
    val folder = testApp.service.folder.add("Trip", fromTriage = true)
    val loose = insert(4, isTriaged = true)
    val inFolder = insert(2, Some(folder), isTriaged = true)
    val single = insert(1, isTriaged = true).head
    val handedOver = insert(3, isTriaged = true)
    List(loose, inFolder, handedOver).foreach(stacked(_*))
    val (hiddenInTrash, primaryInTrash) = (loose.last, handedOver.head)
    testApp.service.curation.recycle(ids(hiddenInTrash, primaryInTrash)): Unit
    val stacks = List(loose.head, inFolder.head, handedOver.last).map(stackWith)
    stacks.map(_.size) shouldBe List(3, 2, 2)

    testApp.service.triage.triagedCount() shouldBe 8
    testApp.settings.saveOverrides(Map(Feature.Triage.setting -> Some("false")))

    testApp.service.triage.triagedCount() shouldBe 0
    val stats = testApp.service.stats.getStats
    (stats.getTriageAssetCount, stats.getSortedAssetCount, stats.getRecycledAssetCount) shouldBe (0, 8, 2)
    List(loose.head, inFolder.head, handedOver.last).map(stackWith) shouldBe stacks
    (loose ++ handedOver).map(now(_).folderId).toSet shouldBe Set(testContext.repository.rootFolderId)
    testApp.service.search.matchingIds(new SearchQuery(params = BROWSE)) shouldBe stacks.map(_.head).toSet + single.persistedId

    testApp.service.library.restoreRecycledAssets(ids(hiddenInTrash, primaryInTrash)).restored should have size 2
    stackWith(loose.head).toSet shouldBe ids(loose*)
    primaryOf(primaryInTrash) shouldBe None
    stackWith(handedOver.last) shouldBe stacks.last
  }

  test("With Folders off, assets of one folder can be stacked, and the refusal of others asks for no move") {

    /**
     * Setup:
     *
     * A Library with Folders off, with two assets in a folder, two in the root folder and two in Triage in no folder.
     *
     * Assertions:
     *
     * Each two are stacked. Two of different folders are refused, and told that Folders is off, as a move to one folder cannot be
     * made.
     *
     * Edge cases:
     *
     * With Folders on again the Stacks are as they were, and the refusal asks for the move.
     */
    val pairs = List(insert(2, Some(testApp.service.folder.add("Trip"))), insert(2), insert(2, isTriaged = true))
    def refused(): String =
      intercept[IllegalOperationException](stacked(pairs(0).head, pairs(1).head)).getMessage

    withoutFeature(Feature.Folders) {
      refused() shouldBe Const.Msg.Err.STACK_OF_HIDDEN_FOLDERS
      pairs.foreach(stacked(_*))
      pairs.map(pair => stackWith(pair.last)) shouldBe pairs.map(_.map(_.persistedId))
    }

    pairs.map(pair => stackWith(pair.last)) shouldBe pairs.map(_.map(_.persistedId))
    refused() shouldBe Const.Msg.Err.STACK_OF_FOLDERS
  }

  test("With Locations off, Browse and the map still show a Stack as its primary") {

    /**
     * Setup:
     *
     * A Library with Locations off, with a Stack of three, whose primary and one hidden asset have a position of their own. The
     * other hidden asset has a Location alone.
     *
     * Assertions:
     *
     * Browse finds the primary alone, and an operation on the whole search is told of three assets. The map plots one asset.
     */
    val stack @ List(primary, plotted, pinned) = insert(3): @unchecked
    List(primary, plotted).foreach(asset => testContext.setAssetCoordinates(asset.persistedId, 38.7, -9.1))
    val harbor = testApp.service.location.addLocation("Harbor", 1, 2)
    testApp.service.location.setLocation(harbor.persistedId, ids(pinned)): Unit
    stacked(stack*)

    withoutFeature(Feature.Locations) {
      val browse = testApp.service.search.withResolvedScope(new SearchQuery(params = BROWSE))
      testApp.service.search.matchingIds(browse) shouldBe ids(primary)
      testApp.service.librarySearch.count(browse) shouldBe 3
      browse.canSplitStacks shouldBe false
      testApp.service.search.mapBounds(browse).map(_.count) shouldBe Some(1)
    }
  }
}
