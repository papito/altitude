package altitude.core.integration

import altitude.test.TestContext
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.CustomFieldType
import altitude.core.models.NearDuplicateMerge
import altitude.core.models.Person
import altitude.core.models.Stats

/** Accepting a Duplicate set while another writer wants the same rows (**Lock order** in `docs/concurrency.md`) */
@DoNotDiscover class NearDuplicateLockTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with NearDuplicatePhotos
  with CustomFields {

  private def accept(kept: Asset, copy: Asset): NearDuplicateMerge =
    testApp.service.nearDuplicate.accept(List(choice(kept, copy)))

  private def recycle(assets: Asset*): Set[String] = testApp.service.library.recycleAssets(ids(assets*)).recycled

  private def lock(asset: Asset): Unit = testApp.DAO.asset.lockCompleted(ids(asset)): Unit

  /** A new Person on the photo, whose lock stops an accept that trashes the photo after all its locks above People */
  private def personOn(copy: Asset): Person = {
    val person = testApp.service.person.addPerson(Person())
    testContext.addTestFace(person, copy, TestContext.unitVector(1))
    person
  }

  private def lock(person: Person): Unit = testApp.DAO.person.lockAndGetLive(Set(person.persistedId)): Unit

  private def matched(): (Asset, Asset) = {
    val List(copy, kept) = List.fill(2)(checkedPhoto()).sortBy(_.persistedId): @unchecked
    pair(kept, copy -> 1)
    (kept, copy)
  }

  /** A copy in two albums and at a Triaged Location, with a photo that matches it and is in none */
  private def inGroups(kind: String): (Asset, Asset, InAlbumsAndLocation) = {
    val groups = new InAlbumsAndLocation(kind)
    val copy: Asset = testApp.service.asset.getById(groups.id)
    write(dao.clearWaiting(groups.id)) shouldBe 1
    write(update("UPDATE location SET is_triaged = TRUE WHERE repository_id = ?", RequestContext.getRepository.persistedId))
    val kept = checkedPhoto()
    pair(kept, copy -> 1)
    (kept, copy, groups)
  }

  private def groupsOf(asset: Asset): Set[String] =
    testApp.service.album.getMemberships(ids(asset)).keySet ++ testApp.service.location.getMemberships(ids(asset)).keySet

  private def shouldHaveRightStats(): Unit = testApp.service.stats.reconcile() shouldBe empty

  test("Accepting waits for an album or Location to be deleted, and the kept photo gets those that are left") {

    /**
     * Setup:
     *
     * On PostgreSQL, a copy in two albums and at a Location. One of the albums, or the Location, is deleted, and the accept waits
     * for the delete to commit.
     *
     * Assertions:
     *
     * The accept goes through, and the kept photo is in the albums and at the Location that are left.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    for (kind <- List("album", "Location")) withClue(s"$kind: ") {
      val (kept, copy, groups) = inGroups(kind)

      contend(groups.delete(), accept(kept, copy).recycle.assetIds shouldBe ids(copy))

      groupsOf(kept) shouldBe groups.left
    }
  }

  test("The delete of an album or Location waits for an accept that has yet to take People") {

    /**
     * Setup:
     *
     * On PostgreSQL, a copy in two albums and at a Triaged Location, with a Face. Another writer holds its Person, and the accept
     * waits for it. Then one of the albums, or the Location, is deleted.
     *
     * Assertions:
     *
     * The delete waits for the accept, and neither deadlocks. It then takes the kept photo out of what it deletes too.
     *
     * Edge cases:
     *
     * The Location enters Browse with the kept photo, so the accept writes the row that the delete already waits for.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    for (kind <- List("album", "Location")) withClue(s"$kind: ") {
      val (kept, copy, groups) = inGroups(kind)
      val person = personOn(copy)

      whileHolding(lock(person))(() => accept(kept, copy).locationsIntoBrowse should have size 1, () => groups.delete())

      groupsOf(kept) shouldBe groups.left
    }
  }

  test("An accept and a recycle of the same photos take turns, whichever comes first") {

    /**
     * Setup:
     *
     * On PostgreSQL, two pairs whose copy has the lower ID. Both photos of each are recycled while the pair is accepted. For the
     * first, the recycle waits for the copy before the accept does. For the second, the accept is under way.
     *
     * Assertions:
     *
     * After the recycle, the accept is refused. After the accept, the recycle takes the kept photo alone. The stats are right.
     *
     * Edge cases:
     *
     * An accept that wrote the kept photo before it locked the copy would deadlock with the recycle.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val (kept, copy) = matched()
    whileHolding(lock(copy))(
      () => recycle(kept, copy) shouldBe ids(kept, copy),
      () => an[IllegalOperationException] should be thrownBy accept(kept, copy))
    shouldHaveRightStats()

    val (laterKept, laterCopy) = matched()
    val person = personOn(laterCopy)
    whileHolding(lock(person))(
      () => accept(laterKept, laterCopy).recycle.assetIds shouldBe ids(laterCopy),
      () => recycle(laterKept, laterCopy) shouldBe ids(laterKept))
    shouldHaveRightStats()
  }

  test("An accept that sorts the kept photo takes the stats in the order of a recycle of other photos") {

    /**
     * Setup:
     *
     * On PostgreSQL, a kept photo in Triage with a sorted copy. Another sorted photo is recycled, which stops between the stats
     * of the Trash and those of the sorted assets. Then the pair is accepted.
     *
     * Assertions:
     *
     * Both go through, and the stats are right.
     *
     * Edge cases:
     *
     * The accept counts twice: the kept photo leaves Triage, then the copy goes to the Trash. Locked count by count, the stats of
     * the sorted assets would come before those of the Trash, and deadlock with the recycle.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val kept = checkedPhoto(_.copy(isTriaged = true, folderId = ""))
    val List(copy, other) = List.fill(2)(checkedPhoto()): @unchecked
    pair(kept, copy -> 1)

    whileHolding(testApp.DAO.stats.incrementStat(Stats.RECYCLED_BYTES, 0))(
      () => recycle(other) shouldBe ids(other),
      () => accept(kept, copy).recycle.assetIds shouldBe ids(copy))

    shouldHaveRightStats()
  }

  test("Accepting writes the kept photo's row once") {

    /**
     * Setup:
     *
     * On PostgreSQL, a kept photo that gets a date, a place and a field value from its copy. The accept waits for a Person of the
     * copy. Meanwhile a change of the photos' account locks the account, then waits for its assets.
     *
     * Assertions:
     *
     * Both go through.
     *
     * Edge cases:
     *
     * A second write of the row would check its keys again, wait for the account, and deadlock.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val title = fields.add("Title", CustomFieldType.Text).persistedId
    val kept = checkedPhoto(_.copy(isTriaged = true, folderId = ""))
    val copy = checkedPhoto(_.copy(latitude = Some(1.0), longitude = Some(2.0)))
    values.add(ids(copy), title, Seq("text"))
    pair(kept, copy -> 1)
    val person = personOn(copy)

    whileHolding(lock(person))(
      () => accept(kept, copy).fields.flatMap(_.assetIds) shouldBe List(kept.persistedId),
      () => {
        testApp.DAO.user.lockById(kept.ownerUserId)
        testApp.DAO.asset.lockOfAccount(kept.ownerUserId)
      }
    )
  }
}
