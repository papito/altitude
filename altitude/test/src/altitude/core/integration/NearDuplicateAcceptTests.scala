package altitude.core.integration

import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.CaptureDateSource
import altitude.core.models.CustomFieldType
import altitude.core.models.LibraryChange.HeldValue
import altitude.core.models.NearDuplicateChoice
import altitude.core.models.NearDuplicateMerge
import altitude.core.models.NearDuplicateMerge.State
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.PublicMetadata

/** Keeping one photo of each Duplicate set, with what the others have and it lacks, and moving the others to Trash */
@DoNotDiscover class NearDuplicateAcceptTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with NearDuplicatePhotos
  with CustomFields {

  private def albums = testApp.service.album
  private def locations = testApp.service.location
  private def folders = testApp.service.folder

  private def accept(choices: NearDuplicateChoice*): NearDuplicateMerge = {
    val merge = testApp.service.nearDuplicate.accept(choices.toList)
    testApp.service.stats.reconcile() shouldBe empty
    merge
  }

  /** A photo that matches each of the copies, with no match among the copies */
  private def matching(kept: Asset, copies: Asset*): Asset = {
    pair(kept, copies.map(_ -> 1.0)*)
    kept
  }

  private def folder(name: String, fromTriage: Boolean = false): String =
    folders.addOrAdopt(name, Some(RequestContext.getRepository.rootFolderId), fromTriage).row.persistedId

  private def location(name: String, fromTriage: Boolean = false): String =
    locations.addLocation(name, 1, 1, fromTriage = fromTriage).persistedId

  private def albumsOf(asset: Asset): Set[String] = albums.getAlbumsOfAsset(asset.persistedId).map(_.persistedId).toSet

  private def locationOf(asset: Asset): Option[String] = locations.getLocationOfAsset(asset.persistedId).map(_.persistedId)

  test("The kept photo gets what it lacks from the largest copy that has it, and keeps what it has") {

    /**
     * Setup:
     *
     * Two sets accepted at once. Each has a copy with the most pixels and nothing to give, two copies with fewer pixels of which
     * one is stored on its side and has the larger file, and a copy that is not moved to Trash. The two in the middle have
     * albums, a Location, a date, a position, values, and each another part of the camera details. The kept photo of the first
     * set has none of this, that of the second has its own of everything but the aperture.
     *
     * Assertions:
     *
     * The first kept photo gets the single ones of the larger file, and every album, value of a field with several values, and
     * camera detail of both. The second keeps its own and gets the albums, values and aperture that it lacks. The answer has the
     * state before and after, and exactly the memberships and values that were added. The copies are in the Trash.
     *
     * Edge cases:
     *
     * The copy that stays gives nothing. The text added is found by a search, and Date Updated changes.
     */
    val List(ofLarger, ofSmaller, ofStaying, own) = List("A", "B", "C", "D").map(albums.add(_).persistedId): @unchecked
    val List(beach, lake, home) = List("Beach", "Lake", "Home").map(location(_)): @unchecked
    val title = fields.add("Title", CustomFieldType.Text).persistedId
    val tags = testContext.addFieldWithPresets("Tags", CustomFieldType.Keyword, isMultiple = true, "one", "two", "three")
    def dated(asset: Asset, year: Int, source: CaptureDateSource): Asset =
      asset.copy(
        originalCreatedAt = Some(LocalDateTime.of(year, 5, 1, 12, 0)),
        originalCreatedAtSource = Some(source),
        latitude = Some(year / 100.0),
        longitude = Some(year / 50.0))
    def give(asset: Asset, albumIds: List[String], locationId: String, text: String, tagged: String*): Unit = {
      albumIds.foreach(albums.addAssets(_, ids(asset)))
      locations.setLocation(locationId, ids(asset))
      values.add(ids(asset), title, Seq(text))
      values.add(ids(asset), tags, tagged): Unit
    }
    def setOf(kept: Asset): (Asset, List[Asset], Asset) = {
      val largest = checkedPhoto(_.copy(width = 800, height = 600))
      val smaller = checkedPhoto(
        asset =>
          dated(asset, 2001, CaptureDateSource.FileName)
            .copy(sizeBytes = 1000, publicMetadata = PublicMetadata(deviceModel = Some("Small"), fNumber = Some("f/2"))))
      val larger = checkedPhoto(
        asset =>
          dated(asset, 2002, CaptureDateSource.ExifOriginal)
            .copy(width = 300, height = 400, sizeBytes = 2000, publicMetadata = PublicMetadata(deviceModel = Some("Large"))))
      val staying = checkedPhoto(_.copy(width = 900, height = 700))
      give(smaller, List(ofSmaller), lake, "smaller text", "one", "two")
      give(larger, List(ofLarger), beach, "larger text", "two")
      albums.addAssets(ofStaying, ids(staying))
      (matching(kept, largest, smaller, larger, staying), List(largest, smaller, larger), staying)
    }
    val (bare, toBare, _) = setOf(checkedPhoto())
    val (full, toFull, _) = setOf(
      checkedPhoto(
        asset => dated(asset, 1999, CaptureDateSource.Shifted).copy(publicMetadata = PublicMetadata(deviceModel = Some("Own")))))
    give(full, List(own, ofLarger), home, "own text", "three")
    age(bare, full)
    val (bareBefore, fullBefore) = (now(bare), now(full))

    val merge = accept(choice(bare, toBare*), choice(full, toFull*))

    val larger = toBare.last
    val bareAfter = bareBefore.copy(
      originalCreatedAt = larger.originalCreatedAt,
      originalCreatedAtSource = larger.originalCreatedAtSource,
      latitude = larger.latitude,
      longitude = larger.longitude,
      publicMetadata = PublicMetadata(deviceModel = Some("Large"), fNumber = Some("f/2"))
    )
    val fullAfter = fullBefore.copy(publicMetadata = PublicMetadata(deviceModel = Some("Own"), fNumber = Some("f/2")))
    (now(bare), now(full)) shouldBe (bareAfter, fullAfter)
    merge.states shouldBe Map(
      bare.persistedId -> (State.of(bareBefore), State.of(bareAfter)),
      full.persistedId -> (State.of(fullBefore), State.of(fullAfter)))

    (albumsOf(bare), albumsOf(full)) shouldBe (Set(ofLarger, ofSmaller), Set(own, ofLarger, ofSmaller))
    merge.albums shouldBe Map(ofLarger -> ids(bare), ofSmaller -> ids(bare, full))
    (locationOf(bare), locationOf(full)) shouldBe (Some(beach), Some(home))
    merge.locations shouldBe Map(beach -> ids(bare))

    valuesOf(bare).toMap shouldBe Map("Title" -> List("larger text"), "Tags" -> List("one", "two"))
    valuesOf(full).toMap shouldBe Map("Title" -> List("own text"), "Tags" -> List("one", "two", "three"))
    def texts(held: Set[HeldValue]): Set[String] = held.map(_.value.plain)
    merge.fields.map(change => (change.fieldId, texts(change.before), texts(change.after), change.assetIds)).toSet shouldBe Set(
      (title, Set.empty, Set("larger text"), ids(bare)),
      (tags, Set.empty, Set("one", "two"), ids(bare)),
      (tags, Set("three"), Set("one", "two", "three"), ids(full)))
    val stored = read(query("SELECT body FROM search_document WHERE asset_id = ?", bare.persistedId))
    stored.head("body").toString should include("larger")
    read(
      query("SELECT id FROM asset WHERE id IN (?, ?) AND updated_at < '2021-01-01'", bare.persistedId, full.persistedId)) shouldBe
      empty

    val trashed = toBare ++ toFull
    trashed.filterNot(now(_).isRecycled) shouldBe empty
    merge.recycle.assetIds shouldBe ids(trashed*)
    merge.recycle.recycledAt should not be empty
  }

  test("A sorted copy takes the kept photo out of Triage, and the kept photo goes into a folder only if it has none") {

    /**
     * Setup:
     *
     * Pairs and threes with a kept photo in Triage, with no folder or in a Triaged folder. Their copies are sorted or triaged, in
     * the root folder, in a folder, or in none. One kept photo is sorted. One kept photo is in a Triaged Location.
     *
     * Assertions:
     *
     * The kept photo leaves Triage and its Sequence if a copy was sorted. Its folder is its own, else that of the first sorted
     * copy, also the root folder, else that of the first copy with a folder. The Library stats stay right.
     *
     * Edge cases:
     *
     * The Triaged folder and the Triaged Location of a kept photo that leaves Triage enter Browse, and the answer names them. A
     * larger triaged copy with a folder comes after a smaller sorted one.
     */
    val root = RequestContext.getRepository.rootFolderId
    val trips = folder("Trips")
    val List(ownFolder, otherFolder) = List("New", "Other").map(folder(_, fromTriage = true)): @unchecked
    val corner = location("Corner", fromTriage = true)
    def sortedIn(folderId: String): Asset = checkedPhoto(_.copy(folderId = folderId, width = 100, height = 75))
    def triagedIn(folderId: String): Asset = triaged(_.copy(folderId = folderId))

    val cases = List(
      ("no folder, sorted copy in a folder", triaged(), List(sortedIn(trips)), trips, false),
      ("no folder, sorted copy in the root folder", triaged(), List(sortedIn(root)), root, false),
      ("no folder, triaged copy with a folder is larger", triaged(), List(triagedIn(otherFolder), sortedIn(trips)), trips, false),
      ("no folder, triaged copies", triaged(), List(triaged(), triagedIn(otherFolder)), otherFolder, true),
      ("no folder anywhere", triaged(), List(triaged()), "", true),
      ("own Triaged folder, sorted copy", triagedIn(ownFolder), List(sortedIn(trips)), ownFolder, false),
      ("sorted, triaged copy", sortedIn(trips), List(triagedIn(otherFolder)), trips, false)
    )
    cases.foreach((_, kept, copies, _, _) => matching(kept, copies*))
    locations.setLocation(corner, ids(cases.head._2))
    testContext.setAssetSequence(cases.map(_._2).filter(_.isTriaged), BaseDao.genId)

    val merge = accept(cases.map((_, kept, copies, _, _) => choice(kept, copies*))*)

    for ((name, kept, _, folderId, isTriaged) <- cases) withClue(s"$name: ") {
      val after = now(kept)
      (after.folderId, after.isTriaged, after.sequenceId.isDefined) shouldBe (folderId, isTriaged, isTriaged)
    }
    merge.foldersIntoBrowse shouldBe Set(ownFolder)
    merge.locationsIntoBrowse shouldBe Set(corner)
    folders.getById(ownFolder).isTriaged shouldBe false
    folders.getById(otherFolder).isTriaged shouldBe true
    locations.getLocationsByIds(Set(corner)).map(_.isTriaged) shouldBe List(false)
  }

  test("A choice that no longer fits what is shown is refused, and changes nothing") {

    /**
     * Setup:
     *
     * A pair that is fine, and a chain of three in which the two ends do not match each other. With the pair goes a choice that
     * cannot be taken: for an end of the chain the other end, a photo in both sets, the kept photo among its own copies, no copy
     * at all, a pair dismissed since, one that waits for a new check, and one whose copy went to the Trash.
     *
     * Assertions:
     *
     * Each call is refused, and no row of the Library differs afterwards.
     */
    val album = albums.add("Album").persistedId
    def pairOf(): (Asset, Asset) = {
      val (kept, copy) = (checkedPhoto(), checkedPhoto())
      matching(kept, copy)
      (kept, copy)
    }
    val (kept, copy) = pairOf()
    albums.addAssets(album, ids(copy))
    val (oneEnd, otherEnd) = (checkedPhoto(), checkedPhoto())
    val middle = matching(checkedPhoto(), oneEnd, otherEnd)
    val List(dismissed, waiting, trashed) = List.fill(3)(pairOf()): @unchecked
    testApp.service.nearDuplicate.dismiss(List(ids(dismissed._1, dismissed._2)))
    set(waiting._2, "needs_duplicate_check = TRUE")
    testApp.service.library.recycleAssets(ids(trashed._2))
    val refused = List(
      "an indirect match" -> choice(oneEnd, middle, otherEnd),
      "in both sets" -> choice(middle, copy),
      "kept and trashed" -> choice(middle, middle, oneEnd),
      "no copy" -> choice(middle),
      "dismissed" -> choice(dismissed._1, dismissed._2),
      "waiting" -> choice(waiting._1, waiting._2),
      "in the Trash" -> choice(trashed._1, trashed._2)
    )
    val before = testContext.rowsOf(RequestContext.getRepository)

    for ((why, other) <- refused) withClue(s"$why: ") {
      an[IllegalOperationException] should be thrownBy accept(choice(kept, copy), other)
      testContext.rowsOf(RequestContext.getRepository) shouldBe before
    }
  }

  test("One photo that the account may not move to Trash leaves every set as it was") {

    /**
     * Setup:
     *
     * Three pairs. The copy of the first is a triaged primary that hides two triaged photos of another account. The copy of the
     * second is a triaged photo of that account. The kept photo of the third is a triaged primary that hides one, and its copy is
     * sorted. The account holds Trash and Curate own, and no Permission to organize or to edit fields.
     *
     * Assertions:
     *
     * The first pair is refused with either of the others, and no row of the Library differs afterwards. Alone it is accepted,
     * with the album of its copy.
     *
     * Edge cases:
     *
     * The photos that the first copy hid only get another primary, which needs no Permission.
     */
    val album = albums.add("Album").persistedId
    val List(kept, other, sorted) = List.fill(3)(checkedPhoto()): @unchecked
    val List(copy, primary) = List.fill(2)(triaged()): @unchecked
    val List(foreign, hidden, beside, besideToo) = List.fill(4)(triaged()): @unchecked
    stacked(copy, beside, besideToo)
    stacked(primary, hidden)
    val owner = testContext.persistUser().persistedId
    List(foreign, hidden, beside, besideToo).foreach(set(_, "owner_user_id = ?", owner))
    albums.addAssets(album, ids(copy))
    matching(kept, copy)
    matching(other, foreign)
    matching(primary, sorted)
    val before = testContext.rowsOf(RequestContext.getRepository)

    RequestContext.permissions.withValue(Permissions.of(Permission.Recycle, Permission.CurateOwn)) {
      an[IllegalOperationException] should be thrownBy accept(choice(kept, copy), choice(other, foreign))
      testContext.rowsOf(RequestContext.getRepository) shouldBe before

      a[ForbiddenException] should be thrownBy accept(choice(kept, copy), choice(primary, sorted))
      testContext.rowsOf(RequestContext.getRepository) shouldBe before

      accept(choice(kept, copy)).recycle.assetIds shouldBe ids(copy)
    }
    albumsOf(kept) shouldBe Set(album)
    stackWith(beside) should contain theSameElementsAs List(beside, besideToo).map(_.persistedId)
  }

  test("A copy leaves its Stack alone, and a kept primary takes its Stack out of Triage with it") {

    /**
     * Setup:
     *
     * Two sets accepted at once whose photos share Stacks. The copy of the first is the primary of a Stack that hides the kept
     * photo of the second and two more. In Triage, the kept photo of the third set is the primary of a Stack, and its copy is
     * sorted into a folder. That of the fourth is hidden in a Stack, and its copy is sorted too.
     *
     * Assertions:
     *
     * Of the first Stack only the copy goes to the Trash, and the others stay together under one primary. The third kept photo
     * keeps its Stack, all in the folder of its copy. The fourth leaves its Stack, which stays in Triage.
     *
     * Edge cases:
     *
     * The second kept photo gets a date in the same call that takes its primary away. The answer has the former primaries.
     */
    val trips = folder("Trips")
    val (primary, hiddenKept, others) = (checkedPhoto(), checkedPhoto(), List.fill(2)(checkedPhoto()))
    stacked(primary :: hiddenKept :: others*)
    val firstKept = matching(checkedPhoto(), primary)
    val dated = checkedPhoto(_.copy(originalCreatedAt = Some(LocalDateTime.of(2001, 5, 1, 12, 0))))
    matching(hiddenKept, dated)

    def sortedCopy(): Asset = checkedPhoto(_.copy(folderId = trips))
    val (triagedPrimary, hidden) = (triaged(), triaged())
    stacked(triagedPrimary, hidden)
    val (shown, hiddenInTriage) = (triaged(), triaged())
    val beside = triaged()
    stacked(shown, hiddenInTriage, beside)
    val (third, fourth) = (sortedCopy(), sortedCopy())
    matching(triagedPrimary, third)
    matching(hiddenInTriage, fourth)

    val merge =
      accept(choice(firstKept, primary), choice(hiddenKept, dated), choice(triagedPrimary, third), choice(hiddenInTriage, fourth))

    merge.recycle.assetIds shouldBe ids(primary, dated, third, fourth)
    stackWith(hiddenKept) should contain theSameElementsAs (hiddenKept :: others).map(_.persistedId)
    now(hiddenKept).originalCreatedAt shouldBe dated.originalCreatedAt
    merge.states(hiddenKept.persistedId)._1.stackPrimaryId shouldBe primary.id

    stackWith(triagedPrimary) shouldBe List(triagedPrimary.persistedId, hidden.persistedId)
    List(triagedPrimary, hidden).map(now).map(asset => (asset.folderId, asset.isTriaged)).distinct shouldBe List((trips, false))
    stackWith(hiddenInTriage) shouldBe empty
    (now(hiddenInTriage).folderId, now(hiddenInTriage).isTriaged) shouldBe (trips, false)
    stackWith(shown) shouldBe List(shown.persistedId, beside.persistedId)
    now(shown).isTriaged shouldBe true
  }
}
