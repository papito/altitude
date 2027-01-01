package altitude.core.integration

import altitude.test.TestContext
import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FeatureOffException
import altitude.core.RequestContext
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.CaptureDateSource
import altitude.core.models.CustomFieldType
import altitude.core.models.Feature
import altitude.core.models.LibraryChange
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Person
import altitude.core.models.PublicMetadata
import altitude.core.models.Undone

/** The Undo of accepting and of dismissing Duplicate sets */
@DoNotDiscover class NearDuplicateUndoTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with NearDuplicatePhotos
  with CustomFields {

  override def afterEach(): Unit = {
    deleteOverrides()
    super.afterEach()
  }

  private def service = testApp.service.nearDuplicate
  private def undos = testApp.service.undo
  private def library = testApp.service.library
  private def albums = testApp.service.album
  private def locations = testApp.service.location

  private def accept(sets: (Asset, Asset)*): LibraryChange = {
    for ((kept, copy) <- sets) pair(kept, copy -> 1)
    service.accept(sets.map((kept, copy) => choice(kept, copy)).toList).change
  }

  private def undo(change: LibraryChange): Undone = {
    val undone = undos.undo(remembered(change).get)
    testApp.service.stats.reconcile() shouldBe empty
    undone
  }

  private def folder(name: String, fromTriage: Boolean = false): String =
    testApp.service.folder.addOrAdopt(name, Some(RequestContext.getRepository.rootFolderId), fromTriage).row.persistedId

  private def location(name: String, fromTriage: Boolean = false): String =
    locations.addLocation(name, 1, 1, fromTriage = fromTriage).persistedId

  /** A sorted photo in the folder that has a date, a position and camera details */
  private def detailed(folderId: String): Asset =
    checkedPhoto(
      _.copy(
        folderId = folderId,
        originalCreatedAt = Some(LocalDateTime.of(2001, 5, 1, 12, 0)),
        originalCreatedAtSource = Some(CaptureDateSource.ExifOriginal),
        latitude = Some(1.5),
        longitude = Some(2.5),
        publicMetadata = PublicMetadata(deviceModel = Some("Camera"), fNumber = Some("f/2"))
      ))

  private def rows: Map[String, List[String]] =
    (testContext.rowsOf(RequestContext.getRepository) - "library_history").map {
      (table, rows) => table -> rows.map(_.replaceAll("\\b(created|updated)_at=[^,]*", "")).sorted
    }

  test("The Undo of an accept gives every photo its former place, Stack and Sequence, and takes out what the merge added") {

    /**
     * Setup:
     *
     * Three sets accepted at once, each with a triaged photo to keep and a sorted copy. The first kept photo has no folder, is in
     * a Sequence and is the primary of a Stack. Its copy has details, an album, a Location and a value, and a Stack hides it. The
     * second is in a Triaged folder and at a Triaged Location. The third is hidden in a Stack.
     *
     * Assertions:
     *
     * The Undo counts the six photos and the one that the first Stack hides, and leaves none. Every row of the Library is as it
     * was before the accept.
     */
    val trips = folder("Trips")
    val (first, hidden, burstMate) = (triaged(), triaged(), triaged())
    stacked(first, hidden)
    testContext.setAssetSequence(List(first, burstMate), BaseDao.genId)
    val (primaryOfCopy, firstCopy) = (checkedPhoto(_.copy(folderId = trips)), detailed(trips))
    stacked(primaryOfCopy, firstCopy)
    albums.addAssets(albums.add("Album").persistedId, ids(firstCopy))
    locations.setLocation(location("Beach"), ids(firstCopy))
    values.add(ids(firstCopy), fields.add("Title", CustomFieldType.Text).persistedId, Seq("text"))

    val second = triaged(_.copy(folderId = folder("Drafts", fromTriage = true)))
    locations.setLocation(location("Corner", fromTriage = true), ids(second))
    val third = triaged()
    stacked(triaged(), third)
    val List(secondCopy, thirdCopy) = List.fill(2)(checkedPhoto(_.copy(folderId = trips))): @unchecked
    for ((kept, copy) <- List(first -> firstCopy, second -> secondCopy, third -> thirdCopy)) pair(kept, copy -> 1)
    val before = rows

    val change = accept(first -> firstCopy, second -> secondCopy, third -> thirdCopy)
    List(first, hidden, second, third).filter(now(_).isTriaged) shouldBe empty

    undo(change) shouldBe Undone("acceptDuplicates", isUndone = true, back = 7, left = 0)
    val after = rows
    for (table <- before.keys) withClue(s"$table: ")(after(table) shouldBe before(table))
  }

  test("The Undo of an accept leaves each value that someone changed since, and takes back the others") {

    /**
     * Setup:
     *
     * For each value that a merge can add, a triaged photo that has none of them, kept over a sorted copy that has all. After the
     * accept, that one value of the kept photo is changed.
     *
     * Assertions:
     *
     * The changed value stays and every other one is as it was before the accept. The copy is back, and the kept photo is counted
     * as left.
     */
    val List(trips, other) = List("Trips", "Other").map(folder(_)): @unchecked
    val List(album, otherAlbum) = List("A", "B").map(albums.add(_).persistedId): @unchecked
    val List(beach, lake) = List("Beach", "Lake").map(location(_)): @unchecked
    val title = fields.add("Title", CustomFieldType.Text).persistedId
    def valuesIn(asset: Asset): Map[String, Any] = {
      val stored = now(asset)
      Map(
        "place" -> (stored.folderId, stored.isTriaged),
        "date" -> (stored.originalCreatedAt, stored.originalCreatedAtSource),
        "position" -> (stored.latitude, stored.longitude),
        "camera" -> stored.publicMetadata.deviceModel,
        "aperture" -> stored.publicMetadata.fNumber,
        "albums" -> albums.getMemberships(ids(asset)).keySet,
        "Location" -> locations.getMemberships(ids(asset)).keySet,
        "field" -> valuesOf(asset)
      )
    }
    def rewrite(asset: Asset)(change: Asset => Asset): Unit = write(testApp.DAO.asset.setMerged(List(change(now(asset)))))

    val changes = List[(String, Asset => Unit)](
      "place" -> (asset => library.moveAssetsToFolder(ids(asset), other): Unit),
      "date" -> (asset => library.shiftDates(ids(asset), minutes = 60): Unit),
      "position" -> (rewrite(_)(_.copy(latitude = Some(9.0)))),
      "camera" -> (rewrite(_)(asset => asset.copy(publicMetadata = asset.publicMetadata.copy(deviceModel = Some("Mine"))))),
      "albums" -> (asset => { albums.removeAssets(album, ids(asset)); albums.addAssets(otherAlbum, ids(asset)): Unit }),
      "Location" -> (asset => locations.setLocation(lake, ids(asset)): Unit),
      "field" -> (asset => values.add(ids(asset), title, Seq("mine")): Unit)
    )
    for ((what, since) <- changes) withClue(s"$what: ") {
      val (kept, copy) = (triaged(), detailed(trips))
      albums.addAssets(album, ids(copy))
      locations.setLocation(beach, ids(copy))
      values.add(ids(copy), title, Seq("text"))
      val before = valuesIn(kept)
      val change = accept(kept -> copy)
      since(kept)
      val changed = valuesIn(kept)(what)

      undo(change) shouldBe Undone("acceptDuplicates", isUndone = true, back = 1, left = 1)

      valuesIn(kept) shouldBe before.updated(what, changed)
      now(copy).isRecycled shouldBe false
    }
  }

  test("The Undo of an accept takes back what it can where a photo is gone, restored or has lost its place") {

    /**
     * Setup:
     *
     * Kept photos that get the album of their copy. After the accept, the copy is restored, purged, or imported again, or the
     * kept photo is put in the Trash or purged. Then a copy that is the primary of a Stack of three. Last, a kept photo in Triage
     * that took its Stack into the Triaged folder of its copy, with a photo of another account, which the account that undoes it
     * may no longer curate.
     *
     * Assertions:
     *
     * Each Undo takes back what the accept did to the other photo, and counts this one as left. The album is taken from a kept
     * photo that is still there.
     *
     * Edge cases:
     *
     * The copy that was a primary comes back outside its Stack, as from a Curation, and the Undo counts no photo as left. The
     * photo of the other account stays in the folder, outside the Stack, and is counted as left.
     */
    val album = albums.add("Album").persistedId
    def recycle(asset: Asset): Unit = library.recycleAssets(ids(asset)): Unit
    def purge(asset: Asset): Unit = testApp.service.purge.purgeSelectedAssets(ids(asset)): Unit
    val cases = List[(String, (Asset, Asset) => Unit)](
      "copy restored" -> ((_, copy) => library.restoreRecycledAssets(ids(copy)): Unit),
      "copy purged" -> ((_, copy) => purge(copy)),
      "copy imported again" ->
        ((_, copy) => testContext.insertAsset(testContext.makeAsset().copy(checksum = copy.checksum)): Unit),
      "kept photo in the Trash" -> ((kept, _) => recycle(kept)),
      "kept photo purged" -> ((kept, _) => { recycle(kept); purge(kept) })
    )
    for ((what, since) <- cases) withClue(s"$what: ") {
      val (kept, copy) = (checkedPhoto(), checkedPhoto())
      albums.addAssets(album, ids(copy))
      val change = accept(kept -> copy)
      since(kept, copy)

      undo(change) shouldBe Undone("acceptDuplicates", isUndone = true, back = 1, left = 1)

      if (what.startsWith("kept")) albums.getAssetIds(album) should contain(copy.persistedId)
      else albums.getAssetIds(album) should not contain kept.persistedId
    }

    val (kept, primary, others) = (checkedPhoto(), checkedPhoto(), List.fill(2)(checkedPhoto()))
    stacked(primary :: others*)
    undo(accept(kept -> primary)) shouldBe Undone("acceptDuplicates", isUndone = true, back = 1, left = 0)
    stackWith(primary) shouldBe empty
    stackWith(others.head) should contain theSameElementsAs others.map(_.persistedId)

    val drafts = folder("Drafts", fromTriage = true)
    val (keptPrimary, foreign, copyInFolder) = (triaged(), triaged(), triaged(_.copy(folderId = drafts)))
    stacked(keptPrimary, foreign)
    set(foreign, "owner_user_id = ?", testContext.persistUser().persistedId)
    val change = accept(keptPrimary -> copyInFolder)
    RequestContext.permissions.withValue(Permissions.of(Permission.Recycle, Permission.CurateOwn)) {
      undo(change) shouldBe Undone("acceptDuplicates", isUndone = true, back = 2, left = 1)
    }
    List(keptPrimary, foreign).map(now(_).folderId) shouldBe List("", drafts)
    stackWith(foreign) shouldBe empty
  }

  test("The Undo of a dismissal clears the pairs that it marked, and neither Undo works with Triage off") {

    /**
     * Setup:
     *
     * A set of three, one pair of which was dismissed before, and a set of two, dismissed in one call. Then one of the two gets
     * another version. A third set is accepted. Each Undo is first tried with Triage off.
     *
     * Assertions:
     *
     * With Triage off each Undo is refused and can be used later. The Undo of the dismissal clears the two pairs of the first
     * set, and says that it left the photos of the second. The pair dismissed before stays dismissed.
     */
    val List(one, two, three, edited, other, kept, copy) = List.fill(7)(checkedPhoto()): @unchecked
    pair(one, two -> 1, three -> 1)
    pair(two, one -> 1, three -> 1)
    pair(edited, other -> 1)
    service.dismiss(List(ids(one, three)))
    val dismissal = service.dismiss(List(ids(one, two, three), ids(edited, other)))
    set(edited, "version = version + 1")
    val List(undoOfDismissal, undoOfAccept) = List(dismissal, accept(kept -> copy)).map(remembered(_).get): @unchecked

    withoutFeature(Feature.Triage) {
      for (undo <- List(undoOfDismissal, undoOfAccept)) a[FeatureOffException] should be thrownBy undos.undo(undo)
    }

    undos.undo(undoOfDismissal) shouldBe Undone("dismissDuplicates", isUndone = true, back = 3, left = 2)
    stored.collect { case (assetIds, _, true) => assetIds } shouldBe Set(ids(one, three), ids(edited, other))
    undos.undo(undoOfAccept).back shouldBe 1
  }

  test("The Undo of an accept waits for a recycle at the same Location before it locks that") {

    /**
     * Setup:
     *
     * On PostgreSQL, a kept photo that took its Triaged Location out of Triage, with a copy that has a Face. Another writer holds
     * the Person of the Face. Another photo at that Location, with a Face of that Person, is recycled, which waits for the
     * Person. Then the accept is undone.
     *
     * Assertions:
     *
     * Both go through, and the stats are right.
     *
     * Edge cases:
     *
     * A recycle takes the stats, then People, then the Location. An Undo that locked the Location before all stats would hold it
     * while it waits for the recycle, and deadlock.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val corner = location("Corner", fromTriage = true)
    val (kept, copy, other) = (triaged(), checkedPhoto(), triaged())
    locations.setLocation(corner, ids(kept, other))
    val person = testApp.service.person.addPerson(Person())
    for (asset <- List(copy, other)) testContext.addTestFace(person, asset, TestContext.unitVector(1))
    val undoId = remembered(accept(kept -> copy)).get

    whileHolding(testApp.DAO.person.lockAndGetLive(Set(person.persistedId)): Unit)(
      () => library.recycleAssets(ids(other)).recycled shouldBe ids(other),
      () => undos.undo(undoId).back shouldBe 2)

    testApp.service.stats.reconcile() shouldBe empty
    (now(kept).isTriaged, now(copy).isRecycled, now(other).isRecycled) shouldBe (true, false, true)
  }
}
