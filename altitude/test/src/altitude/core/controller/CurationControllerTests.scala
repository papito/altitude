package altitude.core.controller

import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.App
import altitude.core.Const
import altitude.core.models.Asset
import altitude.core.models.Restoration

/** The JSON API of Curation: the queue's count, and a Curation set's outcome and its Undo */
@DoNotDiscover class CurationControllerTests extends ControllerTestCore {
  private def triaged(): Asset = testContext.persistAsset(isTriaged = true)

  private def ids(assets: List[Asset]): List[String] = assets.map(_.persistedId)

  private def stored(asset: Asset): Asset = testApp.service.asset.getById(asset.persistedId)

  private def post(host: String, repoId: String, action: String, payload: ujson.Value) =
    requests.post(
      s"$host/api/curation/r/$repoId/$action",
      headers = Map("Content-Type" -> "application/json"),
      data = payload.toString,
      cookies = testContext.cookies,
      check = false
    )

  private def outcome(keep: List[Asset], recycle: List[Asset]): ujson.Obj =
    ujson.Obj("keepIds" -> ids(keep), "recycleIds" -> ids(recycle))

  private def undoOf(answer: ujson.Value): ujson.Obj = ujson.Obj("undo" -> answer("undo").str)

  /** An Undo that no outcome answered, sealed for the logged-in account by the server's own instance, which holds the key */
  private def sealedUndo(repoId: String, restoration: Restoration): ujson.Obj =
    ujson.Obj(
      "undo" -> App.altitude.service.undoSigner
        .seal(restoration, repoId, testContext.user.persistedId, Instant.now.plusSeconds(60)))

  private def getJson(host: String, repoId: String, endpoint: String): ujson.Value = {
    val response = requests.get(s"$host/api/curation/r/$repoId/$endpoint", cookies = testContext.cookies, check = false)
    response.statusCode shouldBe 200
    response.headers("content-type").head should include("application/json")
    ujson.read(response.text())
  }

  /** The Sequence IDs the queue fragment's rows carry, in order */
  private def queueOf(host: String, repoId: String): List[String] = {
    val response = requests.get(s"$host/htmx/curation/r/$repoId/queue", cookies = testContext.cookies, check = false)
    response.statusCode shouldBe 200
    """data-rail-sequence-id="([^"]+)"""".r.findAllMatchIn(response.text()).map(_.group(1)).toList
  }

  private def countOf(host: String, repoId: String): Int =
    getJson(host, repoId, "count")("count").num.toInt

  test("The queue lists Sequence IDs in order and reports their count") {

    /**
     * Setup:
     *
     * A Sequence captured an hour after another and imported before it, a Sequence of one frame, and a frame of no Sequence.
     *
     * Assertions:
     *
     * The queue's rows name the Sequence captured first, then the other, and the count, the object's one field, is two.
     *
     * Edge cases:
     *
     * Recycling a frame takes its Sequence out of both at once, and a repository with no Sequence answers an empty queue and a
     * zero.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        queueOf(host, repoId) shouldBe empty
        countOf(host, repoId) shouldBe 0

        def sequence(taken: LocalDateTime, frames: Int = 2): (String, List[Asset]) = {
          val sequenceId = UUID.randomUUID().toString
          val assets = List.fill(frames)(triaged())
          assets.foreach(asset => testContext.setAssetDates(asset.persistedId, Some(taken), OffsetDateTime.now()))
          testContext.setAssetSequence(assets, sequenceId)
          (sequenceId, assets)
        }

        val noon = LocalDateTime.of(2024, 6, 1, 12, 0)
        val (later, laterFrames) = sequence(noon.plusHours(1))
        val (earlier, _) = sequence(noon)
        sequence(noon, frames = 1)
        triaged()

        queueOf(host, repoId) shouldBe List(earlier, later)
        getJson(host, repoId, "count").obj.keySet.toSet shouldBe Set("count")
        countOf(host, repoId) shouldBe 2

        testApp.service.library.recycleAssets(Set(laterFrames.head.persistedId))
        queueOf(host, repoId) shouldBe List(earlier)
        countOf(host, repoId) shouldBe 1
    }
  }

  test("Resolve reports cleared Sequences and includes Undo data so Reopen can reverse it") {

    /**
     * Setup:
     *
     * A Sequence of three frames, in the queue.
     *
     * Assertions:
     *
     * Resolving the Sequence's set, named by `sequenceId` as the modal sends it, with the first frame kept recycles the others,
     * takes the kept frame out of the Sequence, answers with that frame and its Sequence, with the two it recycled and with its
     * Undo, and empties the queue. Posting the Undo to reopen restores the two, answers as the restore endpoint does, and puts
     * the frame back, so the Sequence is queued again.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val sequenceId = UUID.randomUUID().toString
        val frames = List.fill(3)(triaged())
        testContext.setAssetSequence(frames, sequenceId)
        val (keep, recycle) = (frames.take(1), frames.drop(1))
        queueOf(host, repoId) shouldBe List(sequenceId)

        val ofSequence = outcome(keep, recycle)
        ofSequence("sequenceId") = sequenceId
        val resolved = post(host, repoId, "resolve", ofSequence)
        resolved.statusCode shouldBe 200
        resolved.headers("content-type").head should include("application/json")
        val answer = ujson.read(resolved.text())
        answer.obj.keySet.toSet shouldBe Set("sequenceOf", "recycled", "undo")
        answer("recycled").arr.map(_.str).toSet shouldBe ids(recycle).toSet
        answer("sequenceOf").obj.toMap.view.mapValues(_.str).toMap shouldBe Map(keep.head.persistedId -> sequenceId)

        stored(keep.head).sequenceId shouldBe None
        stored(keep.head).isRecycled shouldBe false
        recycle.map(stored(_).isRecycled) shouldBe List(true, true)
        queueOf(host, repoId) shouldBe empty
        countOf(host, repoId) shouldBe 0

        val reopened = post(host, repoId, "reopen", undoOf(answer))
        reopened.statusCode shouldBe 200
        reopened.headers("content-type").head should include("application/json")
        val restored = ujson.read(reopened.text())
        restored("restored").arr.map(_.str).toSet shouldBe ids(recycle).toSet
        restored("duplicates").arr shouldBe empty

        stored(keep.head).sequenceId shouldBe Some(sequenceId)
        recycle.map(stored(_).isRecycled) shouldBe List(false, false)
        queueOf(host, repoId) shouldBe List(sequenceId)
        countOf(host, repoId) shouldBe 1
    }
  }

  test("A Curation outcome can also be undone by its entry in the Library history") {

    /**
     * Setup:
     *
     * A Sequence of two frames resolved with one kept, and two frames recycled through Curation.
     *
     * Assertions:
     *
     * Posting the ID of each outcome's entry to the Undo route answers that both frames are back, or for a resolve that the kept
     * one is, too. Posting the outcome's own Undo to reopen then restores nothing.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val frames = List.fill(2)(triaged())
        testContext.setAssetSequence(frames, UUID.randomUUID().toString)

        for (
          (action, body) <- List(
            "resolve" -> outcome(frames.take(1), frames.drop(1)),
            "recycle" -> ujson.Obj("assetIds" -> ids(List.fill(2)(triaged()))))
        ) withClue(s"$action: ") {
          def entryIds: Set[String] =
            testContext.historyEntries.map(_.persistedId).toSet
          val before = entryIds
          val answer = ujson.read(post(host, repoId, action, body).text())
          val List(entryId) = (entryIds -- before).toList: @unchecked

          val undone = requests.post(
            s"$host/api/undo/r/$repoId",
            headers = Map("Content-Type" -> "application/json"),
            data = ujson.Obj("undo" -> entryId).toString,
            cookies = testContext.cookies,
            check = false
          )
          (undone.statusCode, ujson.read(undone.text())) shouldBe
            (200, ujson.Obj("kind" -> "curate", "isUndone" -> true, "back" -> 2, "left" -> 0))

          val reopened = post(host, repoId, "reopen", undoOf(answer))
          (reopened.statusCode, ujson.read(reopened.text())("restored").arr.size) shouldBe (200, 0)
        }
    }
  }

  test("Resolve with every frame kept reports no cleared Sequences when applied to only part of a Sequence") {

    /**
     * Setup:
     *
     * A Sequence of three frames, two of them resolved with nothing recycled, as a selection, whose `sequenceId` the modal sends
     * as null.
     *
     * Assertions:
     *
     * The answer holds no Sequence and no frame recycled, the frames keep theirs, and the Sequence stays in the queue.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val sequenceId = UUID.randomUUID().toString
        val frames = List.fill(3)(triaged())
        testContext.setAssetSequence(frames, sequenceId)

        val selection = outcome(frames.take(2), Nil)
        selection("sequenceId") = ujson.Null
        val response = post(host, repoId, "resolve", selection)
        response.statusCode shouldBe 200
        val answer = ujson.read(response.text())
        answer("sequenceOf").obj shouldBe empty
        answer("recycled").arr shouldBe empty
        frames.map(stored(_).sequenceId) shouldBe List.fill(3)(Some(sequenceId))
        queueOf(host, repoId) shouldBe List(sequenceId)
    }
  }

  test("Reopen reports a duplicate as the restore endpoint does") {

    /**
     * Setup:
     *
     * A set resolved with one frame kept and two recycled, then a second copy of one recycled frame's file imported.
     *
     * Assertions:
     *
     * Reopen answers the frame it restored and, separately, the one it left in the trash because its content is live again.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val keep = triaged()
        val restorable = triaged()
        val dataAsset = testContext.makeAssetWithData(Some(testContext.makeAsset(isTriaged = true)))
        val secondCopy = dataAsset.copy(path = testApp.service.staging.stageCopy(dataAsset.path))
        val duplicate: Asset = testContext.addAsset(dataAsset)
        val recycle = List(restorable, duplicate)

        val resolved = post(host, repoId, "resolve", outcome(List(keep), recycle))
        resolved.statusCode shouldBe 200
        testContext.addAsset(secondCopy)

        val response = post(host, repoId, "reopen", undoOf(ujson.read(resolved.text())))
        response.statusCode shouldBe 200
        val json = ujson.read(response.text())
        json("restored").arr.map(_.str).toList shouldBe List(restorable.persistedId)
        json("duplicates").arr.map(_.str).toList shouldBe List(duplicate.persistedId)
    }
  }

  test("Recycle reports the recycled frames and returns Undo data that restores their album memberships") {

    /**
     * Setup:
     *
     * Two triaged frames, one in an album, and a third frame already in the trash.
     *
     * Assertions:
     *
     * Recycling the three through Curation's recycle answers the two it recycled and an Undo, and takes the album's frame out of
     * it. Posting the Undo to reopen restores the two and puts that frame back in the album.
     *
     * Edge cases:
     *
     * The frame already in the trash is neither answered as recycled nor restored.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val List(inAlbum, loose, inTrash) = List.fill(3)(triaged()): @unchecked
        testApp.service.library.recycleAssets(Set(inTrash.persistedId))
        val album = testApp.service.album.add("Keepers").persistedId
        testApp.service.album.addAssets(album, Set(inAlbum.persistedId))

        val recycled = post(host, repoId, "recycle", ujson.Obj("assetIds" -> ids(List(inAlbum, loose, inTrash))))
        recycled.statusCode shouldBe 200
        val answer = ujson.read(recycled.text())
        answer("recycled").arr.map(_.str).toSet shouldBe ids(List(inAlbum, loose)).toSet
        testApp.service.album.getAssetIds(album) shouldBe empty

        val reopened = post(host, repoId, "reopen", undoOf(answer))
        reopened.statusCode shouldBe 200
        ujson.read(reopened.text())("restored").arr.map(_.str).toSet shouldBe ids(List(inAlbum, loose)).toSet
        testApp.service.album.getAssetIds(album) shouldBe Set(inAlbum.persistedId)
        stored(inTrash).isRecycled shouldBe true
    }
  }

  test("An invalid outcome returns a JSON 400 and changes nothing") {

    /**
     * Setup:
     *
     * A Sequence of three frames, the last of them recycled.
     *
     * Assertions:
     *
     * Each of these is a 400 with the reason in `error`, and the frames stay as they were: no Pick, a Pick that is also to be
     * recycled, a recycled frame as a resolve's Pick, and a reopen by an Undo no outcome answered: one rewritten to restore the
     * recycled frame, text that is not an Undo, and an Undo sealed for another Library.
     *
     * Edge cases:
     *
     * A missing list, a list of non-strings, and a missing or non-string Undo are 400s too, before anything is read. So are a
     * resolve and a recycle naming more frames than a set holds (`MAX_SET_FRAMES`), the Picks and the frames to recycle together,
     * however many of the IDs are unknown, so that a huge body never makes a statement bind a parameter per ID.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val sequenceId = UUID.randomUUID().toString
        val frames = List.fill(3)(triaged())
        testContext.setAssetSequence(frames, sequenceId)
        val List(first, second, recycled) = frames: @unchecked
        testApp.service.library.recycleAssets(Set(recycled.persistedId))

        val restoration = Restoration(Set(recycled.persistedId), Map.empty)
        val sealedHere = sealedUndo(repoId, restoration)("undo").str
        val rewritten = sealedUndo(repoId, restoration.copy(sequenceOf = Map(second.persistedId -> sequenceId)))("undo").str
        val forged = rewritten.takeWhile(_ != '.') + sealedHere.dropWhile(_ != '.')

        def shouldBeRefused(action: String, payload: ujson.Value): Unit =
          withClue(s"$action $payload: ") {
            val response = post(host, repoId, action, payload)
            response.statusCode shouldBe 400
            response.headers("content-type").head should include("application/json")
            ujson.read(response.text())("error").str should not be empty
          }

        shouldBeRefused("resolve", outcome(Nil, List(first)))
        shouldBeRefused("resolve", outcome(List(first), List(first, second)))
        shouldBeRefused("resolve", outcome(List(recycled), List(first)))
        shouldBeRefused("reopen", ujson.Obj("undo" -> forged))
        shouldBeRefused("reopen", ujson.Obj("undo" -> "not an Undo"))
        shouldBeRefused("reopen", sealedUndo(UUID.randomUUID().toString, restoration))

        shouldBeRefused("resolve", ujson.Obj("keepIds" -> ids(List(first))))
        shouldBeRefused("resolve", ujson.Obj("keepIds" -> ujson.Arr(1), "recycleIds" -> ujson.Arr()))
        shouldBeRefused("reopen", outcome(List(first), List(recycled)))
        shouldBeRefused("reopen", ujson.Obj("undo" -> 1))
        shouldBeRefused("recycle", ujson.Obj("assetIds" -> ujson.Arr(1)))

        val pastTheCap = List.fill(Const.Curation.MAX_SET_FRAMES)(UUID.randomUUID().toString)
        shouldBeRefused("resolve", ujson.Obj("keepIds" -> ids(List(first)), "recycleIds" -> pastTheCap))
        shouldBeRefused("recycle", ujson.Obj("assetIds" -> (first.persistedId :: pastTheCap)))

        List(first, second).map(stored(_).isRecycled) shouldBe List(false, false)
        stored(recycled).isRecycled shouldBe true
        frames.map(stored(_).sequenceId) shouldBe List.fill(3)(Some(sequenceId))
    }
  }

  test("An invalid UUID or a non-object JSON body returns a JSON 400 and changes nothing") {

    /**
     * Setup:
     *
     * A Sequence of two frames.
     *
     * Assertions:
     *
     * Resolve and recycle each answer a JSON 400 with the reason in `error`, and the frames stay as they were, for a non-UUID
     * among the Picks, the frames to recycle or the Sequence a resolve names; so do they and reopen for a body that is not a JSON
     * object. The non-UUIDs include 40 characters, which overflow `CHAR(36)` on PostgreSQL and which SQLite would store.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val sequenceId = UUID.randomUUID().toString
        val List(keep, recycle) = List.fill(2)(triaged()): @unchecked
        testContext.setAssetSequence(List(keep, recycle), sequenceId)
        val (pick, other) = (keep.persistedId, recycle.persistedId)
        val overflowing = "x" * 40

        def shouldBeRefused(response: requests.Response): Unit = {
          response.statusCode shouldBe 400
          response.headers("content-type").head should include("application/json")
          ujson.read(response.text())("error").str should not be empty
        }

        def body(keepIds: String, recycleIds: String): ujson.Obj =
          ujson.Obj("keepIds" -> List(keepIds), "recycleIds" -> List(recycleIds))
        def sequenced(keepIds: String, recycleIds: String, sequenceId: String): ujson.Obj = {
          val payload = body(keepIds, recycleIds)
          payload("sequenceId") = sequenceId
          payload
        }

        List("not-a-uuid", overflowing).foreach {
          bad =>
            withClue(s"$bad: ") {
              shouldBeRefused(post(host, repoId, "resolve", body(bad, other)))
              shouldBeRefused(post(host, repoId, "resolve", body(pick, bad)))
              shouldBeRefused(post(host, repoId, "resolve", sequenced(pick, other, bad)))
              shouldBeRefused(post(host, repoId, "recycle", ujson.Obj("assetIds" -> List(other, bad))))
            }
        }

        def postRaw(action: String, data: String) =
          requests.post(
            s"$host/api/curation/r/$repoId/$action",
            headers = Map("Content-Type" -> "application/json"),
            data = data,
            cookies = testContext.cookies,
            check = false)

        List("resolve", "recycle", "reopen").foreach {
          action =>
            List("[]", "\"text\"", "1", "null", "{", "not json").foreach {
              data => withClue(s"$action $data: ")(shouldBeRefused(postRaw(action, data)))
            }
        }

        stored(keep).sequenceId shouldBe Some(sequenceId)
        List(keep, recycle).map(stored(_).isRecycled) shouldBe List(false, false)
    }
  }

  test("Reopening an unknown asset returns a JSON 404 and changes nothing") {

    /**
     * Setup:
     *
     * A Sequence resolved with one frame kept and one recycled.
     *
     * Assertions:
     *
     * Reopen by an Undo with an unknown ID among those to restore, as a frame purged since would be, is a 404 with the reason in
     * `error`. The recycled frame stays in the trash and the kept frame out of the Sequence.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val sequenceId = UUID.randomUUID().toString
        val List(keep, recycled) = List.fill(2)(triaged()): @unchecked
        testContext.setAssetSequence(List(keep, recycled), sequenceId)
        post(host, repoId, "resolve", outcome(List(keep), List(recycled))).statusCode shouldBe 200

        val restoration = Restoration(Set(recycled.persistedId, UUID.randomUUID().toString), Map(keep.persistedId -> sequenceId))
        val response = post(host, repoId, "reopen", sealedUndo(repoId, restoration))
        response.statusCode shouldBe 404
        ujson.read(response.text())("error").str should not be empty

        stored(recycled).isRecycled shouldBe true
        stored(keep).sequenceId shouldBe None
    }
  }

  test("Every route returns a JSON 404 for an inaccessible Library") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and a second user's repository holding a Sequence of two frames.
     *
     * Assertions:
     *
     * The count, resolve, recycle and reopen are each a JSON 404 through the second user's repository, and its frames stay as
     * they were.
     */
    testContext.persistRepository()
    login()

    val stranger = testContext.persistUser()
    val strangersRepo = testContext.persistRepository()
    testContext.grant(stranger, strangersRepo)
    testApp.service.repository.switchContextToRepository(strangersRepo)
    testApp.service.user.switchContextToUser(stranger)
    val foreign =
      List.fill(2)(testContext.persistAsset(repository = Some(strangersRepo), user = Some(stranger), isTriaged = true))
    val sequenceId = UUID.randomUUID().toString
    testContext.setAssetSequence(foreign, sequenceId)
    val repoId = strangersRepo.persistedId
    val payload = outcome(foreign.take(1), foreign.drop(1))
    payload("assetIds") = ids(foreign)
    payload("undo") = App.altitude.service.undoSigner.seal(
      Restoration(Set.empty, Map(foreign.head.persistedId -> sequenceId)),
      repoId,
      stranger.persistedId,
      Instant.now.plusSeconds(60))

    withServer(App) {
      host =>
        val responses = List(
          requests.get(s"$host/api/curation/r/$repoId/count", cookies = testContext.cookies, check = false),
          post(host, repoId, "resolve", payload),
          post(host, repoId, "recycle", payload),
          post(host, repoId, "reopen", payload)
        )
        responses.foreach {
          response =>
            response.statusCode shouldBe 404
            response.headers("content-type").head should include("application/json")
        }
    }

    foreign.map(stored(_).isRecycled) shouldBe List(false, false)
    foreign.map(stored(_).sequenceId) shouldBe List.fill(2)(Some(sequenceId))
  }

  test("Every route returns a JSON 401 without a session") {

    /**
     * Setup:
     *
     * A repository, and a client that has not logged in.
     *
     * Assertions:
     *
     * The count, resolve, recycle and reopen each answer 401 in JSON, with no redirect.
     */
    testContext.persistRepository()
    val base = s"/api/curation/r/${testContext.repository.persistedId}"
    withServer(App) {
      host =>
        List(
          requests.get(s"$host$base/count", maxRedirects = 0, check = false),
          requests.post(s"$host$base/resolve", maxRedirects = 0, check = false),
          requests.post(s"$host$base/recycle", maxRedirects = 0, check = false),
          requests.post(s"$host$base/reopen", maxRedirects = 0, check = false)
        ).foreach {
          response =>
            response.statusCode shouldBe 401
            response.headers("content-type").head should include("application/json")
        }
    }
  }
}
