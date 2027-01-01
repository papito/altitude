package altitude.core.controller

import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.Asset

/** The two actions on Duplicate sets over HTTP. What they change is `NearDuplicateAcceptTests`' and `NearDuplicateDismissTests`'. */
@DoNotDiscover class DuplicateControllerTests extends ControllerTestCore {

  /** A set of photos of which the first matches each of the others */
  private def matching(size: Int): List[Asset] = {
    val photos = List.fill(size)(testContext.insertAsset())
    val dao = testApp.DAO.nearDuplicate
    testApp.txManager.withTransaction {
      photos.foreach(photo => dao.clearWaiting(photo.persistedId) shouldBe 1)
      dao.replacePairs(photos.head.persistedId, photos.tail.map(_.persistedId -> 1.0).toMap)
    }
    photos
  }

  private def ids(photos: Asset*): Set[String] = photos.map(_.persistedId).toSet

  private def shown: Set[Set[String]] = testApp.service.nearDuplicate.sets().sets.map(_.copies.map(_.assetId).toSet).toSet

  private def isRecycled(photo: Asset): Boolean = testApp.service.asset.getById(photo.persistedId).isRecycled

  private def ofSet(assetIds: Iterable[String]): ujson.Value = ujson.Obj("assetIds" -> assetIds)

  private def choice(keepId: String, trashIds: Iterable[String]): ujson.Value =
    ujson.Obj("keepId" -> keepId, "trashIds" -> trashIds)

  private def post(host: String, action: String, body: String): (Int, ujson.Value) = {
    val answer = postRows(s"$host/api/duplicate/r/${testContext.repository.persistedId}/$action", body)
    (answer.statusCode, ujson.read(answer.text()))
  }

  private def post(host: String, action: String, sets: Seq[ujson.Value]): (Int, ujson.Value) =
    post(host, action, ujson.write(ujson.Obj("sets" -> sets)))

  private def undo(host: String, answer: ujson.Value): Unit = {
    val body = ujson.write(ujson.Obj(Api.Field.Undo.UNDO -> answer(Api.Field.Undo.UNDO)))
    postRows(s"$host/api/undo/r/${testContext.repository.persistedId}", body).statusCode shouldBe 200
  }

  test("Dismissed sets do not come back until the Undo") {

    /**
     * Setup:
     *
     * Three Duplicate sets, of three, two and two photos.
     *
     * Assertions:
     *
     * Dismissing the first two at once answers how many sets and photos it marked, and leaves the third alone. The Undo that it
     * names brings both back.
     *
     * Edge cases:
     *
     * Dismissing them again marks nothing, and names no Undo.
     */
    testContext.persistRepository()
    login()
    val List(first, second, third) = List(3, 2, 2).map(size => ids(matching(size)*)): @unchecked
    val dismissed = Seq(ofSet(first), ofSet(second))

    withServer(App) {
      host =>
        val (status, answer) = post(host, "dismiss", dismissed)

        status shouldBe 200
        (answer("sets").num, answer("assets").num) shouldBe (2, 5)
        shown shouldBe Set(third)
        post(host, "dismiss", dismissed) shouldBe (200, ujson.Obj("sets" -> 0, "assets" -> 0))

        undo(host, answer)
        shown shouldBe Set(first, second, third)
    }
  }

  test("Accepted sets move their copies to Trash, and the same request again is a conflict") {

    /**
     * Setup:
     *
     * Two Duplicate sets, of three and two photos.
     *
     * Assertions:
     *
     * Accepting both at once, with one copy of the first left out, answers the number of sets and the IDs of the two copies that
     * are now in the Trash. The Undo that it names brings them back.
     *
     * Edge cases:
     *
     * The same request sent again, as from a page that is out of date, is a 409 and changes nothing.
     */
    testContext.persistRepository()
    login()
    val List(kept, trashed, left) = matching(3): @unchecked
    val List(otherKept, otherTrashed) = matching(2): @unchecked
    val choices = Seq(choice(kept.persistedId, ids(trashed)), choice(otherKept.persistedId, ids(otherTrashed)))

    withServer(App) {
      host =>
        val (status, answer) = post(host, "accept", choices)

        status shouldBe 200
        answer("sets").num shouldBe 2
        answer("recycled").arr.map(_.str).toSet shouldBe ids(trashed, otherTrashed)
        List(kept, trashed, left, otherKept, otherTrashed).map(isRecycled) shouldBe List(false, true, false, false, true)

        post(host, "accept", choices)._1 shouldBe 409
        List(kept, left, otherKept).exists(isRecycled) shouldBe false

        undo(host, answer)
        List(trashed, otherTrashed).exists(isRecycled) shouldBe false
    }
  }

  test("A request that names no proper sets, or too many, is refused and changes nothing") {

    /**
     * Setup:
     *
     * A Duplicate set of two photos.
     *
     * Assertions:
     *
     * Both actions answer a 400 to a body that is not JSON, has no list of sets, an empty one, one with something else than a
     * set, or one set more than the limit. So they do to a set with no asset, with an ID that is no UUID, and to one that leaves
     * nothing to compare: of one photo for a dismissal, or whose kept photo is also to be trashed for an accept. The set is still
     * shown.
     */
    testContext.persistRepository()
    login()
    val photos = matching(2)
    val List(keptId, copyId) = photos.map(_.persistedId): @unchecked
    val tooMany = Const.NearDuplicate.MAX_SETS + 1
    def randomId = UUID.randomUUID.toString
    def sets(values: ujson.Value*): String = ujson.write(ujson.Obj("sets" -> values))
    val dismissal = ofSet(Set(keptId, copyId))
    val accepted = choice(keptId, Set(copyId))

    val refused = List(
      "dismiss" -> sets(dismissal, ofSet(Nil)),
      "dismiss" -> sets(dismissal, ofSet(List(keptId, keptId))),
      "dismiss" -> sets(dismissal, ofSet(List(keptId, "photo"))),
      "dismiss" -> sets(dismissal, ujson.Obj()),
      "dismiss" -> sets(dismissal +: List.fill(tooMany - 1)(ofSet(List(randomId, randomId)))*),
      "accept" -> sets(accepted, choice(randomId, Nil)),
      "accept" -> sets(accepted, choice(keptId, List(keptId, copyId))),
      "accept" -> sets(accepted, choice("photo", List(randomId))),
      "accept" -> sets(accepted, ujson.Obj("trashIds" -> List(randomId))),
      "accept" -> sets(accepted +: List.fill(tooMany - 1)(choice(randomId, List(randomId)))*)
    ) ++ (for {
      action <- List("dismiss", "accept")
      body <- List("{", "{}", sets(), sets("photo"), """{"sets": "photo"}""")
    } yield action -> body)

    withServer(App) {
      host =>
        for ((action, body) <- refused)
          withClue(s"$action ${body.take(200)}: ")(post(host, action, body)._1 shouldBe 400)
        shown shouldBe Set(ids(photos*))
    }
  }
}
