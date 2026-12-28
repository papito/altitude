package altitude.core.integration

import java.time.LocalDateTime
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.jdk.CollectionConverters.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.jdbc.CustomFieldValueDao
import altitude.core.dao.postgres.PostgresOverrides
import altitude.core.dao.sqlite.SqliteOverrides
import altitude.core.models.Asset
import altitude.core.models.CustomFieldType
import altitude.core.models.FieldChange
import altitude.core.models.FieldChange.Action
import altitude.core.models.LibraryChange
import altitude.core.models.Settings
import altitude.core.service.FieldValueIndex
import altitude.core.transactions.TransactionManager
import altitude.core.util.BoundingBox
import altitude.core.util.GroupBy
import altitude.core.util.SearchGrouping
import altitude.core.util.SearchQuery
import altitude.core.util.SearchSort
import altitude.core.util.SortDirection
import altitude.core.util.TriageSubset
import altitude.core.util.Util

@DoNotDiscover class FieldValueIndexTests(override val testApp: Altitude) extends Stacks with CustomFields with WholeSearches {
  import FieldValueIndexTests.*

  /**
   * Three fields, and 16 pairs of assets in Browse and 16 in Triage: each pair has a different combination of two of the same
   * four sets of values. The two assets of a pair share a folder, Trips or Lisbon below it. In some pairs both assets, in some
   * only one and in some neither is in the album, has "beach" in its name, is on the map near Lisbon or has a Date Taken.
   */
  private class ValuedPairs(areStacked: Boolean) {
    private val trips = testApp.service.folder.add("Trips")
    private val lisbon = testApp.service.folder.add("Lisbon", parentId = trips.id)
    private val album = testApp.service.album.add("Best")

    val colour: String = testContext.addFieldWithPresets("Colour", CustomFieldType.Keyword, isMultiple = true, "Red", "Blue")
    private val country =
      testContext.addFieldWithPresets("Country", CustomFieldType.Keyword, isMultiple = false, "France", "Spain")
    private val printed = fields.add("Printed", CustomFieldType.Boolean).persistedId

    val valueIds: Map[String, List[String]] =
      List(colour, country).map(id => id -> testContext.getPresets(id).map(_.persistedId)).toMap +
        (printed -> List("true", "false"))
    val List(red, blue) = valueIds(colour): @unchecked
    private val france = valueIds(country).head

    private val valueSets = List(
      Map(printed -> Seq("false")),
      Map(colour -> Seq("Red")),
      Map(colour -> Seq("Red", "Blue"), country -> Seq("France")),
      Map(colour -> Seq("Blue"), country -> Seq("Spain"), printed -> Seq("true"))
    )

    private val excluded = Set.newBuilder[String]

    for (isTriaged <- List(false, true); (one, i) <- valueSets.zipWithIndex; (other, j) <- valueSets.zipWithIndex) {
      val folder = if ((i + j) % 2 == 0) trips else lisbon
      val pair = List(one, other).zipWithIndex.map {
        (ofAsset, place) =>
          val n = 8 * i + 2 * j + place
          val asset = testContext.insertAsset(
            testContext.makeAsset(
              filename = if (n % 5 < 2) "beach.jpg" else "lake.jpg",
              folder = Some(folder),
              isTriaged = isTriaged,
              originalCreatedAt = Option.when(n % 3 == 0)(LocalDateTime.of(2024, 6, 1, 12, 0))
            ))
          for ((fieldId, texts) <- ofAsset) values.add(ids(asset), fieldId, texts)
          if (n % 3 < 2) testApp.service.album.addAssets(album.persistedId, ids(asset)): Unit
          if (n % 7 < 4) testContext.setAssetCoordinates(asset.persistedId, 38.7, -9.1)
          asset
      }
      if (areStacked) stacked(pair*)
      if (i == 2 || j == 2) excluded += pair.head.persistedId
    }

    val browse: SearchQuery = new SearchQuery(params = BROWSE)
    private val triage = new SearchQuery(params = SearchQuery.TRIAGE_VIEW)
    private val nearLisbon = Some(BoundingBox(38, -10, 39, -9))
    private val noDateTaken = Some(TriageSubset.NoDateTaken)

    val searches: List[(String, SearchQuery)] = List(
      "no pick" -> browse,
      "two picks in one field" -> browse.copy(fieldValues = Map(colour -> Set(red, blue))),
      "picks in two fields" -> browse.copy(fieldValues = Map(colour -> Set(red), country -> Set(france))),
      "a pick in a boolean field" -> browse.copy(fieldValues = Map(printed -> Set("true"))),
      "a folder" -> browse.copy(folderIds = Set(trips.persistedId)),
      "a pick in a folder" -> browse.copy(folderIds = Set(lisbon.persistedId), fieldValues = Map(colour -> Set(red))),
      "an album" -> browse.copy(albumIds = Set(album.persistedId)),
      "a pick in an album" -> browse.copy(albumIds = Set(album.persistedId), fieldValues = Map(country -> Set(france))),
      "a text" -> browse.copy(text = Some("beach")),
      "a pick in the map area" -> browse.copy(bbox = nearLisbon, fieldValues = Map(country -> Set(france))),
      "a pick and a text in the map area" ->
        browse.copy(text = Some("beach"), bbox = nearLisbon, fieldValues = Map(colour -> Set(red))),
      "a pick beside Exclusions" -> browse.copy(exceptIds = excluded.result(), fieldValues = Map(colour -> Set(red))),
      "a pick that no longer exists" -> browse.copy(fieldValues = Map(colour -> Set(Util.randomStr(36)))),
      "triaged items shown" -> new SearchQuery(params = SearchQuery.repositoryView(withTriaged = true)),
      "a pick in Triage" -> triage.copy(fieldValues = Map(colour -> Set(blue))),
      "a Triage subset" -> triage.copy(subset = noDateTaken),
      "a pick in a Triage subset" -> triage.copy(subset = noDateTaken, fieldValues = Map(printed -> Set("false"))),
      "hidden assets shown" -> browse.copy(showsHidden = true)
    )
  }

  private def resultsOf(query: SearchQuery): Int = testApp.service.librarySearch.search(query.copy(rpp = 1)).total.get

  /** Checks the count of every value in the search against the results of that search with the value as its field's only pick */
  private def requireCountsAreResults(query: SearchQuery, valueIds: Map[String, List[String]]): Unit = {
    val counts = values.countByValue(query, valueIds.keySet)
    val results = valueIds.map {
      (fieldId, ofField) =>
        fieldId -> ofField.map(id => id -> resultsOf(query.copy(fieldValues = query.fieldValues + (fieldId -> Set(id))))).toMap
    }
    counts shouldBe results
    counts.values.flatMap(_.values).toSet.size should be > 1
  }

  /**
   * An index of the test's own. It calls `afterRead` with a field's ID once it has read the field's values, before the
   * transaction of the read ends.
   */
  private def indexWith(afterRead: String => Unit): FieldValueIndex =
    FieldValueIndex(
      testApp.txManager,
      testApp.dataSourceType match {
        case Const.DbEngineName.POSTGRES =>
          new CustomFieldValueDao(testApp.config) with PostgresOverrides with Watched(afterRead)
        case _ => new CustomFieldValueDao(testApp.config) with SqliteOverrides with Watched(afterRead)
      }
    )

  /** The counts of the field's values, by their IDs, over these assets */
  private def countsOf(index: FieldValueIndex, fieldId: String)(assets: Asset*): Map[String, Int] =
    index
      .load(Set(fieldId))
      .mask(primariesAreMatches = false)(add => assets.foreach(asset => add(asset.persistedId, None)))
      .count(fieldId)

  /** A new keyword field with the Preset "Red", and the Preset's ID */
  private def addColour(): (String, String) = {
    val colour = testContext.addFieldWithPresets("Colour", CustomFieldType.Keyword, isMultiple = false, "Red")
    (colour, testContext.getPresets(colour).head.persistedId)
  }

  private def giveRed(asset: Asset, colour: String): Unit = values.add(ids(asset), colour, Seq("Red")) shouldBe 1

  /** Runs `f` on another thread and waits for it, as for a request that is made while another one runs */
  private def meanwhile(f: => Unit): Unit = {
    val (thread, failure) = onAnotherThread(f)
    joined(thread)
    failure.get.foreach(throw _)
  }

  test("Each count is the number of results that a click on its value finds") {

    /**
     * Setup:
     *
     * Assets with different values in two keyword fields and a boolean field, in Browse and in Triage. The searches have no pick,
     * two picks in one field, picks in two fields, a pick in the boolean field, or one that no longer exists, and narrow a
     * folder, an album, a text, the map area, Triage or one of its subsets, or have Exclusions.
     *
     * Assertions:
     *
     * Each value's count is the total of the same search with that value as the only pick in its field.
     *
     * Edge cases:
     *
     * The sort, the grouping and the page of the search on show change no count.
     */
    val pairs = ValuedPairs(areStacked = false)
    for ((name, query) <- pairs.searches) withClue(s"$name: ")(requireCountsAreResults(query, pairs.valueIds))

    val sort = List(SearchSort(FieldConst.Asset.FILENAME, SortDirection.DESC))
    val firstPage = pairs.browse.copy(rpp = 2, searchSort = sort)
    val nextPage = firstPage.copy(cursor = testApp.service.librarySearch.search(firstPage).nextCursor)
    val grouped = firstPage.copy(grouping = Some(SearchGrouping(GroupBy.DateTaken)))
    val counts = values.countByValue(pairs.browse, pairs.valueIds.keySet)
    nextPage.cursor should not be empty
    for (query <- List(nextPage, grouped)) values.countByValue(query, pairs.valueIds.keySet) shouldBe counts
  }

  test("Each count is right where Stacks hide assets whose values differ from their primary's") {

    /**
     * Setup:
     *
     * The assets and the searches of the test above, with each pair a Stack. So a value is on the primary, on the hidden asset,
     * on both or on neither, and so are the album, the text and the place on the map that the searches ask for.
     *
     * Assertions:
     *
     * Each value's count is the total of the same search with that value as the only pick in its field.
     *
     * Edge cases:
     *
     * Browse without a pick shows the 16 primaries alone, yet Red counts the 4 Stacks in which only the hidden asset is Red,
     * beside the 8 whose primary is.
     */
    val pairs = ValuedPairs(areStacked = true)
    for ((name, query) <- pairs.searches) withClue(s"$name: ")(requireCountsAreResults(query, pairs.valueIds))

    resultsOf(pairs.browse) shouldBe 16
    values.countByValue(pairs.browse, Set(pairs.colour))(pairs.colour)(pairs.red) shouldBe 12
  }

  test("A count reads its matches once, whatever is picked, and picks add two reads to a page") {

    /**
     * Setup:
     *
     * The assets of the first test, whose fields have been counted once.
     *
     * Assertions:
     *
     * A count reads its matches alone, with no pick, with one and with five in three fields. A page with picks also reads the
     * fields and their Presets, once each.
     *
     * Edge cases:
     *
     * A pick in a field that does not exist leaves every count at 0.
     */
    val pairs = ValuedPairs(areStacked = false)
    def count(query: SearchQuery) = values.countByValue(query, pairs.valueIds.keySet)
    def readsOf(read: => Any): Int = {
      val before = RequestContext.readQueryCount.value
      read
      RequestContext.readQueryCount.value - before
    }
    count(pairs.browse)

    val onePick = Map(pairs.colour -> Set(pairs.red))
    val manyPicks = pairs.valueIds.view.mapValues(_.toSet).toMap
    for ((picks, readsOfPage) <- List(Map.empty[String, Set[String]] -> 1, onePick -> 3, manyPicks -> 3)) withClue(s"$picks: ") {
      val query = pairs.browse.copy(rpp = 5, fieldValues = picks)
      readsOf(count(query)) shouldBe 1
      readsOf(testApp.service.librarySearch.search(query)) shouldBe readsOfPage
    }

    count(pairs.browse.copy(fieldValues = Map(Util.randomStr(36) -> Set("true")))).values.flatMap(_.values).toSet shouldBe Set(0)
  }

  test("Recycling, sorting and purging change the counts even though no value changes") {

    /**
     * Setup:
     *
     * Two Red assets in Browse and one in Triage. Red is counted first, so that its values are loaded.
     *
     * Assertions:
     *
     * After each operation, Red counts the Red assets that Browse and Triage show by then.
     */
    val (colour, red) = addColour()
    val List(first, second) = List.fill(2)(insert()): @unchecked
    val triaged = insert(isTriaged = true)
    List(first, second, triaged).foreach(giveRed(_, colour))

    def counts: (Int, Int) = {
      val List(browse, triage) = List(BROWSE, SearchQuery.TRIAGE_VIEW).map {
        view => values.countByValue(new SearchQuery(params = view), Set(colour))(colour)(red)
      }: @unchecked
      (browse, triage)
    }
    counts shouldBe ((2, 1))

    testApp.service.triage.sortAssets(ids(triaged))
    counts shouldBe ((3, 0))

    testApp.service.library.recycleAssets(ids(first, second))
    counts shouldBe ((1, 0))

    testApp.service.purge.purgeSelectedAssets(ids(first)) shouldBe 1
    counts shouldBe ((1, 0))

    testApp.service.library.restoreRecycledAssets(ids(second))
    counts shouldBe ((2, 0))
  }

  test("The counts are right after every change of the values in a field") {

    /**
     * Setup:
     *
     * For each change, a keyword field with the Presets Red and Blue that takes one value. Of four assets, two are Red, one is
     * Blue, and one has no value. The field is counted before the change, so that its values are loaded.
     *
     * Assertions:
     *
     * After the change, each value counts the assets that have it now. A Preset that is gone has no count.
     *
     * Edge cases:
     *
     * The counts are right again after a change is undone, and after Presets are turned off and on.
     */
    val List(red, alsoRed, blue, bare) = List.fill(4)(insert()): @unchecked

    def countsByName(colour: String): Map[String, Int] = {
      val names =
        if (fields.getAll.exists(_.id.contains(colour)))
          testContext.getPresets(colour).map(preset => preset.persistedId -> preset.value.plain).toMap
        else Map.empty[String, String]
      values.countByValue(new SearchQuery(params = BROWSE), Set(colour))(colour).map {
        (valueId, count) => names.getOrElse(valueId, valueId) -> count
      }
    }

    var undoable = Option.empty[LibraryChange.EditFields]
    def giveRedToBare(colour: String) =
      undoable = values.change(ids(bare), Seq(FieldChange(colour, Action.Add, Seq("Red")))).undoable
    def usePresets(colour: String, isOn: Boolean) = testContext.saveField(colour)(_.copy(hasPresets = isOn))

    val asItWas = Map("Red" -> 2, "Blue" -> 1)
    val cases = List[(String, List[(String => Any, Map[String, Int])])](
      "a value given, then undone" -> List(
        (giveRedToBare(_), Map("Red" -> 3, "Blue" -> 1)),
        (_ => values.undoChange(undoable.get), asItWas)),
      "a value replaced" -> List((values.add(ids(red), _, Seq("Blue")), Map("Red" -> 1, "Blue" -> 2))),
      "a value removed" -> List((values.remove(ids(red), _, "Red"), Map("Red" -> 1, "Blue" -> 1))),
      "a Preset deleted" -> List((testContext.saveField(_)(deleting("Red", confirmed = 2)), Map("Blue" -> 1))),
      "Presets turned off, then on" -> List((usePresets(_, isOn = false), Map.empty), (usePresets(_, isOn = true), asItWas)),
      "the field deleted" -> List((fields.delete(_, confirmed = 3), Map.empty))
    )

    for ((name, changes) <- cases) withClue(s"$name: ") {
      val colour = testContext.addFieldWithPresets(name, CustomFieldType.Keyword, isMultiple = false, "Red", "Blue")
      values.add(ids(red, alsoRed), colour, Seq("Red"))
      values.add(ids(blue), colour, Seq("Blue"))
      countsByName(colour) shouldBe asItWas

      for ((change, expected) <- changes) {
        change(colour)
        countsByName(colour) shouldBe expected
      }
    }
  }

  test("A load is discarded if the field changes while it runs") {

    /**
     * Setup:
     *
     * A field in which one of two assets has a value. As the field is first read, another thread gives the value to the other
     * asset and commits, before the read ends.
     *
     * Assertions:
     *
     * The request that read the field counts what it read, and the next one counts both assets.
     */
    val (colour, red) = addColour()
    val List(first, second) = List.fill(2)(insert()): @unchecked
    giveRed(first, colour)

    var isChanged = false
    lazy val index: FieldValueIndex = indexWith {
      _ =>
        if (!isChanged) {
          isChanged = true
          meanwhile {
            testApp.txManager.withTransaction {
              giveRed(second, colour)
              index.invalidateAfterCommit(Set(colour))
            }
          }
        }
    }

    countsOf(index, colour)(first, second) shouldBe Map(red -> 1)
    countsOf(index, colour)(first, second) shouldBe Map(red -> 2)
  }

  test("A field is read once, and again only after a change of it commits") {

    /**
     * Setup:
     *
     * Two fields, loaded twice. Then an asset is given a value in one of them. Before that change commits, another request loads
     * the field.
     *
     * Assertions:
     *
     * The two loads read each field once. After the commit, a load reads the changed field alone, and counts the new value.
     *
     * Edge cases:
     *
     * The request before the commit counts the values as they were, and what it loaded is not used after the commit.
     */
    val reads = ConcurrentLinkedQueue[String]()
    val index = indexWith(reads.add(_): Unit)
    val (colour, red) = addColour()
    val printed = fields.add("Printed", CustomFieldType.Boolean).persistedId
    val List(first, second) = List.fill(2)(insert()): @unchecked
    giveRed(first, colour)

    for (_ <- 1 to 2) index.load(Set(colour, printed))
    reads.asScala.toList should contain theSameElementsAs List(colour, printed)

    testApp.txManager.withTransaction {
      giveRed(second, colour)
      index.invalidateAfterCommit(Set(colour))
      meanwhile(countsOf(index, colour)(first, second) shouldBe Map(red -> 1))
    }
    reads.clear()

    index.load(Set(colour, printed))
    countsOf(index, colour)(first, second) shouldBe Map(red -> 2)
    reads.asScala.toList shouldBe List(colour)
  }

  test("Requests that need a field at the same time share one read of it, and a failed read is not kept") {

    /**
     * Setup:
     *
     * One request reads a field and is held there until a second request for the same field waits. Then the read fails.
     *
     * Assertions:
     *
     * Both requests fail, after one read. The next request reads the field again and gets its counts.
     */
    val (colour, red) = addColour()
    val asset = insert()
    giveRed(asset, colour)

    val reads = ConcurrentLinkedQueue[String]()
    val reading, release = CountDownLatch(1)
    val index = indexWith {
      fieldId =>
        reads.add(fieldId)
        if (reads.size == 1) {
          reading.countDown()
          holdUntil(release)
          throw IllegalStateException("The read failed")
        }
    }

    val (reader, readerFailure) = onAnotherThread(index.load(Set(colour)): Unit)
    try {
      holdUntil(reading)
      val (waiter, waiterFailure) = onAnotherThread(index.load(Set(colour)): Unit)
      Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(20, Millis))) {
        waiter.getState shouldBe Thread.State.WAITING
      }
      release.countDown()
      List(reader, waiter).foreach(joined)
      List(readerFailure, waiterFailure).flatMap(_.get).map(_.getMessage) shouldBe List.fill(2)("The read failed")
    } finally release.countDown()
    reads.size shouldBe 1

    countsOf(index, colour)(asset) shouldBe Map(red -> 1)
  }

  test("The fields are listed without counts when counting takes too long or gets no turn") {

    /**
     * Setup:
     *
     * A field with a value on one asset. First, other requests are using all the turns to count. Then more counts fail than there
     * are turns. Last, on PostgreSQL alone, the read statement timeout is one second, and another connection holds the
     * `custom_field_value` table under an exclusive lock.
     *
     * Assertions:
     *
     * Without a turn, and at the time limit, the field and its value are listed without a count. Once the turns are free, after
     * the failures, and once the lock is gone, the value has its count.
     */
    val (colour, red) = addColour()
    giveRed(insert(), colour)
    val browse = new SearchQuery(params = BROWSE)
    def listed: List[(String, Option[Int])] =
      values.getOffered(Some(browse)).flatMap(_.values).map(value => value.id -> value.numOfAssets)

    val turns = values.countTurns
    val all = turns.drainPermits()
    try listed shouldBe List(red -> None)
    finally turns.release(all)

    testApp.txManager.asReadOnly {
      for (_ <- 0 to all) an[IllegalArgumentException] should be thrownBy values.countByValue(browse, Set(colour))
    }
    listed shouldBe List(red -> Some(1))

    // Only PostgreSQL cancels a read at its time limit
    if (testApp.dataSourceType == Const.DbEngineName.POSTGRES) {
      testApp.service.fieldValueIndex.invalidateAfterCommit(Set(colour))
      withSetting(Settings.DB_POSTGRES_READ_STATEMENT_TIMEOUT, "1") {
        testApp.txManager.withConnection(readOnly = false) {
          locking =>
            try {
              TransactionManager.execute(locking, "LOCK TABLE custom_field_value IN ACCESS EXCLUSIVE MODE")
              listed shouldBe List(red -> None)
            } finally locking.rollback()
        }
      }
      listed shouldBe List(red -> Some(1))
    }
  }

  test("A field is not loaded inside a transaction") {

    /**
     * Setup:
     *
     * A field, and an open transaction, which may see the values as they were before a change that has committed since.
     *
     * Assertions:
     *
     * The load is refused.
     */
    val (colour, _) = addColour()

    testApp.txManager.asReadOnly {
      an[IllegalArgumentException] should be thrownBy testApp.service.fieldValueIndex.load(Set(colour))
    }
  }

  test("Another Library gets no counts for a field, and its request does not disturb the counts in the field's own Library") {

    /**
     * Setup:
     *
     * A field with a value on one asset. A second Library asks for the field first.
     *
     * Assertions:
     *
     * The second Library gets no counts, and the first one gets the right count afterwards.
     */
    val (colour, red) = addColour()
    val asset = insert()
    giveRed(asset, colour)
    val index = testApp.service.fieldValueIndex
    val own = testContext.repository

    switchContextRepo(testContext.persistRepository())
    countsOf(index, colour)(asset) shouldBe empty

    switchContextRepo(own)
    countsOf(index, colour)(asset) shouldBe Map(red -> 1)
  }
}

object FieldValueIndexTests {

  /** Calls `afterRead` with a field's ID once the DAO has read the field's values */
  private trait Watched(afterRead: String => Unit) extends CustomFieldValueDao {
    override def foreachSearchable(fieldId: String)(f: (String, String) => Unit): Unit = {
      super.foreachSearchable(fieldId)(f)
      afterRead(fieldId)
    }
  }
}
