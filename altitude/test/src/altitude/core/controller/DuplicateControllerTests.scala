package altitude.core.controller

import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.ExtractedMetadata
import altitude.core.models.Feature
import altitude.core.models.RawFormat
import altitude.core.service.NearDuplicateService

/** The two actions on Duplicate sets over HTTP. What they change is `NearDuplicateAcceptTests`' and `NearDuplicateDismissTests`'. */
@DoNotDiscover class DuplicateControllerTests extends ControllerTestCore {

  /** A set of photos of which the first matches each of the others */
  private def matching(size: Int): List[Asset] = matching(List.fill(size)(testContext.insertAsset()))

  private def matching(photos: List[Asset]): List[Asset] = {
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

  private def get(url: String): requests.Response =
    requests.get(url, cookies = testContext.cookies, check = false, maxRedirects = 0)

  private def listedIn(html: String): List[String] =
    """data-app-copy="([^"]+)"""".r.findAllMatchIn(html).map(_.group(1)).toList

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

  test("The dialogs over all sets count what they will do, and hold the sets as the actions take them") {

    /**
     * Setup:
     *
     * 101 Duplicate sets. In one, a photo matches the second copy and not the largest. All others are of two photos.
     *
     * Assertions:
     *
     * The dialog that keeps the largest copies names 101 sets and as many copies to trash, and the one that dismisses names 101
     * sets. Each holds sets that its action takes as they are. Accepting trashes one copy of each set and leaves the photo that
     * does not match the largest. After the Undo, dismissing leaves no set.
     *
     * Edge cases:
     *
     * With no set left, neither dialog holds any.
     */
    val repoId = testContext.persistRepository().persistedId
    login()
    val largest = testContext.insertAsset(testContext.makeAsset().copy(width = 4000, height = 3000))
    val List(copy, staying) = matching(2): @unchecked
    testApp.txManager.withTransaction {
      testApp.DAO.nearDuplicate.clearWaiting(largest.persistedId) shouldBe 1
      testApp.DAO.nearDuplicate.replacePairs(largest.persistedId, Map(copy.persistedId -> 1.0))
    }
    val numOfSets = 1 + List.fill(100)(matching(2)).size

    withServer(App) {
      host =>
        def dialog(action: String): String = get(s"$host/htmx/duplicate/r/$repoId/dialogs/$action-all").text()
        def setsIn(html: String): Seq[ujson.Value] = {
          val json = """data-app-sets="([^"]+)"""".r.findFirstMatchIn(html).get.group(1).replace("&quot;", "\"")
          ujson.read(json).arr.toSeq
        }
        def countsIn(html: String): List[Int] =
          """<strong>(\d+)""".r.findAllMatchIn(html).map(_.group(1).toInt).toList

        val accepting = dialog("accept")
        countsIn(accepting) shouldBe List(numOfSets, numOfSets)
        val (status, answer) = post(host, "accept", setsIn(accepting))
        (status, answer("sets").num, answer("recycled").arr.size) shouldBe (200, numOfSets, numOfSets)
        List(largest, copy, staying).map(isRecycled) shouldBe List(false, true, false)
        undo(host, answer)

        val dismissing = dialog("dismiss")
        countsIn(dismissing) shouldBe List(numOfSets)
        post(host, "dismiss", setsIn(dismissing))._2("sets").num shouldBe numOfSets
        shown shouldBe Set.empty

        for (action <- List("accept", "dismiss")) dialog(action) shouldNot include("data-app-sets")
    }
  }

  test("A request that names no proper sets is refused and changes nothing") {

    /**
     * Setup:
     *
     * A Duplicate set of two photos.
     *
     * Assertions:
     *
     * Both actions answer a 400 to a body that is not JSON, has no list of sets, an empty one, or one with something else than a
     * set. So they do to a set with no asset, with an ID that is no UUID, and to one that leaves nothing to compare: of one photo
     * for a dismissal, or whose kept photo is also to be trashed for an accept. The set is still shown.
     */
    testContext.persistRepository()
    login()
    val photos = matching(2)
    val List(keptId, copyId) = photos.map(_.persistedId): @unchecked
    def randomId = UUID.randomUUID.toString
    def sets(values: ujson.Value*): String = ujson.write(ujson.Obj("sets" -> values))
    val dismissal = ofSet(Set(keptId, copyId))
    val accepted = choice(keptId, Set(copyId))

    val refused = List(
      "dismiss" -> sets(dismissal, ofSet(Nil)),
      "dismiss" -> sets(dismissal, ofSet(List(keptId, keptId))),
      "dismiss" -> sets(dismissal, ofSet(List(keptId, "photo"))),
      "dismiss" -> sets(dismissal, ujson.Obj()),
      "accept" -> sets(accepted, choice(randomId, Nil)),
      "accept" -> sets(accepted, choice(keptId, List(keptId, copyId))),
      "accept" -> sets(accepted, choice("photo", List(randomId))),
      "accept" -> sets(accepted, ujson.Obj("trashIds" -> List(randomId)))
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

  test("The page lists every set once over its pages, each copy with its place and its size as it is shown") {

    /**
     * Setup:
     *
     * One Duplicate set more than a page holds. The latest is of a photo in a folder whose camera stored it on its side, and of
     * one in Triage.
     *
     * Assertions:
     *
     * The page has a page's sets, and the address in it leads to the one left, so that no photo is missing or listed twice. Asked
     * for as many sets as there are, the list has them all at once. Every page has the number of all sets. The latest set is the
     * first, and shows the folder's name, Triage, and the upright size.
     *
     * Edge cases:
     *
     * A position that is no time and ID, and a number of sets below 1, are a 400.
     */
    val repoId = testContext.persistRepository().persistedId
    login()
    val others = List.fill(NearDuplicateService.SETS_PAGE)(matching(2)).flatten
    val folder = testApp.service.folder.add("Lake")
    val onItsSide = ExtractedMetadata()
    onItsSide.addValue(ExtractedMetadata.EXIF_IFD0, ExtractedMetadata.ORIENTATION, "Right side, top (Rotate 90 CW)")
    val turned = testContext.makeAsset(folder = Some(folder)).copy(width = 400, height = 300)
    val latest = matching(
      List(
        testContext.insertAsset(turned.copy(extractedMetadata = onItsSide)),
        testContext.insertAsset(testContext.makeAsset(isTriaged = true).copy(width = 30, height = 40))
      ))

    withServer(App) {
      host =>
        val sets = s"$host/htmx/duplicate/r/$repoId/sets"
        val page = get(s"$host/r/$repoId/duplicates").text()
        val more = """data-app-more-sets="([^"]+)"""".r.findFirstMatchIn(page).get.group(1).replace("&amp;", "&")
        val rest = get(s"$host$more").text()

        listedIn(page).size shouldBe 2 * NearDuplicateService.SETS_PAGE
        for (answer <- List(page, rest)) answer should include(s"""data-app-total-sets="${NearDuplicateService.SETS_PAGE + 1}"""")
        (listedIn(page) ++ listedIn(rest)).sorted shouldBe (others ++ latest).map(_.persistedId).sorted
        listedIn(get(s"$sets?shown=${NearDuplicateService.SETS_PAGE + 1}").text()).toSet shouldBe ids((others ++ latest)*)

        listedIn(page).take(2) shouldBe latest.map(_.persistedId)
        val first = page.substring(page.indexOf("data-app-duplicate-set"), page.indexOf(others.last.persistedId))
        List("300 x 400", "Lake", "Triage").filterNot(first.contains) shouldBe Nil

        for (query <- List("after=yesterday", "after=2026-01-01T10:00:00,photo", "shown=0"))
          withClue(s"$query: ")(get(s"$sets?$query").statusCode shouldBe 400)
    }
  }

  test("Each copy names the picture that a browser can show, which for a raw photo is its Camera picture") {

    /**
     * Setup:
     *
     * A Duplicate set of two raw photos, and one of two JPEGs.
     *
     * Assertions:
     *
     * A raw copy names its Camera picture, and a JPEG its own file.
     */
    val repoId = testContext.persistRepository().persistedId
    login()
    def setOf(assetType: AssetType): List[Asset] =
      matching(List.fill(2)(testContext.insertAsset(testContext.makeAsset().copy(assetType = assetType))))
    val raws = setOf(RawFormat.Cr2.assetType)
    val jpegs = setOf(AssetType("image", "jpeg", "image/jpeg"))

    withServer(App) {
      host =>
        val page = get(s"$host/r/$repoId/duplicates").text()
        val pictures = """data-app-picture="([^"?]+)""".r.findAllMatchIn(page).map(_.group(1)).toSet

        pictures shouldBe (raws.map(raw => Urls.Content.item(Const.DataStore.CAMERA, raw.persistedId)) ++
          jpegs.map(jpeg => Urls.Content.item(Const.DataStore.FILE, jpeg.persistedId))).toSet
    }
  }

  test("Browse and the Triage summary count the sets, and with Triage off Browse has no notice and the rest is refused") {

    /**
     * Setup:
     *
     * A Duplicate set of two photos in a Library whose Triage is turned off once it was found.
     *
     * Assertions:
     *
     * The notice over Browse and the Triage summary link to the page while there is a set, and no longer once it is dismissed.
     * With the set back and Triage off, Browse has no room for the notice, and the page redirects to Browse. The notice, the
     * list, both dialogs and both actions answer a 409, and no photo is in the Trash.
     *
     * Edge cases:
     *
     * Of Triage's results, the Trash and Browse narrowed by Search text, none has room for the notice. Browse under another sort
     * has.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    login()
    val photos = matching(2)
    val List(keptId, copyId) = photos.map(_.persistedId): @unchecked

    withServer(App) {
      host =>
        val notice = s"$host/htmx/duplicate/r/$repoId/notice"
        val counts = List(notice, s"$host/htmx/triage/r/$repoId/summary")
        def linking: List[Boolean] = counts.map(get(_).text().contains(s"""href="/r/$repoId/duplicates""""))
        def hasNotice(query: String): Boolean =
          get(s"$host/htmx/search/r/$repoId?$query").text().contains("/htmx/duplicate/")

        get(s"$host/r/$repoId/duplicates").statusCode shouldBe 200
        linking shouldBe List(true, true)
        val (_, dismissal) = post(host, "dismiss", Seq(ofSet(ids(photos*))))
        linking shouldBe List(false, false)
        undo(host, dismissal)
        List("", "sort=filename0", "q=lake", "view=triage", "view=trashbin").map(hasNotice) shouldBe
          List(true, true, false, false, false)

        RequestContext.repository.withValue(Some(library)) {
          App.altitude.settings.saveOverrides(Map(Feature.Triage.setting -> Some("false")))
        }

        val page = get(s"$host/r/$repoId/duplicates")
        (page.statusCode, page.headers("location").head) shouldBe (302, s"/r/$repoId")
        hasNotice("") shouldBe false
        get(notice).statusCode shouldBe 409
        for (route <- List("sets", "dialogs/accept-all", "dialogs/dismiss-all"))
          withClue(s"$route: ")(get(s"$host/htmx/duplicate/r/$repoId/$route").statusCode shouldBe 409)
        post(host, "dismiss", Seq(ofSet(ids(photos*))))._1 shouldBe 409
        post(host, "accept", Seq(choice(keptId, Set(copyId))))._1 shouldBe 409
        photos.exists(isRecycled) shouldBe false
    }
  }
}
