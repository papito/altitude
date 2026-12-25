package altitude.core.integration

import altitude.test.TestContext
import java.time.LocalDateTime
import java.util.UUID
import org.scalatest.Assertions.intercept
import org.scalatest.matchers.should.Matchers.shouldBe

import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.models.Asset
import altitude.core.models.Folder
import altitude.core.models.Person
import altitude.core.util.SearchQuery

/**
 * What the tests of the operations on a whole search share (the services' methods named `…Matching`, each over
 * `LibrarySearchService.onMatching`): a search with assets in it and around it, a run of an operation on it, and the proof of the
 * turn the operations take. Each test then covers only what its own operation does to the assets.
 */
trait WholeSearches { self: IntegrationTestCore =>

  /** Browse's view, without the triaged assets */
  protected val BROWSE: Map[String, Any] = SearchQuery.repositoryView(withTriaged = false)

  /** The Trash's view, as `SearchRequestParser` reads it */
  protected val TRASH: Map[String, Any] = Map(FieldConst.Asset.IS_RECYCLED -> true, FieldConst.Asset.IS_PURGED -> false)

  protected def inTheTrash(assetIds: Set[String]): Set[String] = assetIds.filter(testApp.service.asset.getById(_).isRecycled)

  /**
   * A search narrowed by a folder, a Person and Search text, or, in the Trash, which text search does not cover, by only the
   * first two. `matches` starts with two assets, one of them in a folder below the folder. `left` never matches the search: an
   * Exclusion, which meets every filter, and for each filter an asset that misses only that one.
   */
  protected class NarrowedSearch(inTrash: Boolean = false) {
    private val folder: Folder = testApp.service.folder.add(s"Trips ${UUID.randomUUID()}")
    private val subfolder: Folder = testApp.service.folder.add("Lisbon", parentId = folder.id)
    private val person: Person = testApp.service.person.addPerson(Person())

    var matches: Set[String] = Set(newAsset(), newAsset(in = subfolder)).map(_.persistedId)

    private val exclusion = newAsset()
    private val elsewhere = newAsset(in = testApp.service.folder.getById(testContext.repository.rootFolderId))
    private val withoutPerson = newAsset(withPerson = false)
    private val withoutText = Option.unless(inTrash)(newAsset(named = "lake.jpg"))
    val left: Set[String] = (List(exclusion, elsewhere, withoutPerson) ++ withoutText).map(_.persistedId).toSet

    val query: SearchQuery = new SearchQuery(
      params = if (inTrash) TRASH else BROWSE,
      text = Option.unless(inTrash)("beach"),
      folderIds = Set(folder.persistedId),
      personIds = Set(person.persistedId),
      exceptIds = Set(exclusion.persistedId)
    )

    private def newAsset(named: String = "beach.jpg", in: Folder = folder, withPerson: Boolean = true): Asset = {
      val asset = testContext.insertAsset(
        testContext
          .makeAsset(filename = named, folder = Some(in), originalCreatedAt = Some(LocalDateTime.of(2024, 7, 4, 8, 9, 10))))
      if (withPerson) testContext.addTestFace(person, asset, TestContext.unitVector(1)): Unit
      if (inTrash) testApp.service.library.recycleAssets(Set(asset.persistedId)): Unit
      asset
    }

    /** Puts one more asset in the search, whose content is live again outside it: it cannot leave the Trash */
    def addDuplicate(): String = {
      val recycled = newAsset()
      testContext.insertAsset(testContext.makeAsset().copy(checksum = recycled.checksum))
      matches += recycled.persistedId
      recycled.persistedId
    }

    /**
     * Runs the operation on the search and returns its result. For any operation it checks that it is refused if given a
     * description, writing no row, and that it changes nothing about the assets in `left`, including the Exclusion. Between the
     * count and the operation one more asset comes to match the search: `matches` holds it from then on, so a test that finds all
     * of `matches` taken shows the operation took what its search matched as it ran, not what was counted. A purge leaves it.
     */
    def run[T](operation: (SearchQuery, Option[String]) => T): T = {
      def rows = testContext.rowsOf(testContext.repository)
      val rowsBefore = rows
      intercept[IllegalOperationException](operation(query, Some("a dog on a beach"))).getMessage shouldBe
        Const.Msg.Err.WHOLE_SEARCH_DESCRIBED
      rows shouldBe rowsBefore

      testApp.service.librarySearch.count(query) shouldBe matches.size
      matches += newAsset().persistedId

      def leftAsItIs = (
        left.map(testApp.service.asset.getById),
        testApp.service.album.getMemberships(left),
        testApp.service.location.getMemberships(left))
      val leftBefore = leftAsItIs
      val answer = operation(query, None)
      leftAsItIs shouldBe leftBefore
      answer
    }
  }

  /**
   * On PostgreSQL, the turn that operations on a whole search take on the folder tree, before they read what their search matches
   * and before they lock a row. A delete of an empty folder holds the turn and no row of an asset, and each operation must wait
   * for it. Then come two writes that take no turn and must end at once. `recycled` is recycled by its ID: an operation that
   * waited with the asset's row locked would hold it up. And a new asset comes to Browse, which `arriving` may put where an
   * operation looks for it: an operation that had read its matches before its turn would leave it out. Once the delete commits,
   * each operation finds the first asset in the Trash and takes the second, which this returns.
   */
  protected def whileTheTreeIsHeld(recycled: Asset, arriving: Asset => Unit = _ => ())(operations: (() => Unit)*): Asset = {
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val empty = testApp.service.folder.add("empty")
    val recycle = ends(testApp.service.library.recycleAssets(Set(recycled.persistedId)): Unit)
    var arrived: Option[Asset] = None
    val arrive = ends {
      val asset = testContext.insertAsset()
      arriving(asset)
      arrived = Some(asset)
    }
    whileHolding(testApp.service.library.deleteFolderById(empty.persistedId))(operations ++ List(recycle, arrive)*)
    arrived.get
  }
}
