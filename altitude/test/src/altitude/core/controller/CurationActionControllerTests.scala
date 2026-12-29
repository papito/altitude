package altitude.core.controller

import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.App
import altitude.core.Const
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.CustomFieldType
import altitude.core.models.Histogram
import altitude.core.models.ImageQuality
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Person
import altitude.core.models.Shortcuts
import altitude.core.service.FaceDetectionService

/** The partials of Curation: the modal's shell, the queue's rows, and a Curation set's fragment from a Sequence or a selection */
@DoNotDiscover class CurationActionControllerTests extends ControllerTestCore {
  private val sequenceId = UUID.randomUUID().toString

  /** Measured with nothing wrong: at the luminance the rule aims for, with no clipped or crushed pixels */
  private val fine = ImageQuality(sharpness = 100, luminance = 0.45, clippedHighlights = 0, crushedShadows = 0, score = 50)

  // Identity encoding because the client cannot read a compressed empty body (the 204)
  private val identity = Map("Accept-Encoding" -> "identity")

  /** A triaged frame with the Image quality, inserted without the pipeline: no file, Preview or other measurement, no Sequence */
  private def frame(quality: ImageQuality = fine): Asset = {
    val asset = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    testContext.setAssetImageQuality(asset.persistedId, Some(quality))
    asset
  }

  private def getSet(host: String, repoId: String, sequence: String) =
    requests.get(
      s"$host/htmx/curation/r/$repoId/sequence/$sequence",
      cookies = testContext.cookies,
      headers = identity,
      check = false)

  private def postSelection(
      host: String,
      repoId: String,
      assetIds: Iterable[String],
      cookies: Map[String, java.net.HttpCookie] = testContext.cookies) =
    requests.post(
      s"$host/htmx/curation/r/$repoId/selection",
      headers = Map("Content-Type" -> "application/json"),
      data = ujson.Obj("assetIds" -> assetIds.mkString(",")).toString,
      cookies = cookies,
      check = false
    )

  private def getQueue(host: String, repoId: String) =
    requests.get(s"$host/htmx/curation/r/$repoId/queue", cookies = testContext.cookies, check = false)

  /** The Sequence IDs the queue's rows carry, in the rows' order */
  private def railSequenceIds(html: String): List[String] =
    """data-rail-sequence-id="([^"]+)"""".r.findAllMatchIn(html).map(_.group(1)).toList

  /** The queue's rows, each from its root to the next one's */
  private def queueRows(html: String): List[String] = html.split("<li>").toList.tail.map("<li>" + _)

  private def frameIds(html: String): List[String] =
    """data-frame-id="([^"]+)"""".r.findAllMatchIn(html).map(_.group(1)).toList

  /** The part of the fragment from the heading `name` opens to the next section's */
  private def section(html: String, name: String): String = {
    val start = html.indexOf(s"<h3>$name")
    start should be >= 0
    html.substring(start).split("<section").head
  }

  /** The shell's state with no set that `shows` binds, up to the next block of its kind */
  private def noSetState(html: String, shows: String): String = {
    val start = html.indexOf(s"""x-show="$shows"""")
    start should be >= 0
    html.substring(start).split("curation-no-set").head
  }

  test("The Curation shell contains the host for the Curation set fragment") {

    /**
     * Setup:
     *
     * A logged-in user's repository.
     *
     * Assertions:
     *
     * The shell is an HTML partial with the host a set's fragment swaps into, and no set of its own. Its too-few and unread
     * states both offer Exit, and the unread state also offers Try again and Undo.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val response = requests.get(s"$host/htmx/curation/r/$repoId", cookies = testContext.cookies, check = false)
        response.statusCode shouldBe 200
        response.headers("content-type").head should include("text/html")
        response.text() should startWith("<!doctype html>")
        response.text() should include("""id="curationSet"""")
        frameIds(response.text()) shouldBe empty

        val tooFew = noSetState(response.text(), "showsTooFew")
        val unread = noSetState(response.text(), "showsUnread")
        unread should include("tryAgain()")
        unread should include("undo()")
        List(tooFew, unread).foreach(state => state should include("exit()"))
    }
  }

  test("A shortcut of more than two keys moves from its button to the key hints") {

    /**
     * Setup:
     *
     * A logged-in user with two triaged frames, whose shortcuts for Resolve and for keeping the left frame have three keys, and
     * whose shortcut for Keep all has two.
     *
     * Assertions:
     *
     * The shell, which has the key hints, shows both long shortcuts. The Curation set's fragment, which has their buttons, shows
     * neither.
     *
     * Edge cases:
     *
     * The shortcut of two keys stays on its button and out of the shell.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    val (resolve, keepLeft, keepAll) = ("mod alt k", "mod alt l", "mod j")
    List(Shortcuts.Id.RESOLVE -> resolve, Shortcuts.Id.KEEP_LEFT -> keepLeft, Shortcuts.Id.KEEP_ALL -> keepAll).foreach {
      (id, keys) => testApp.service.shortcuts.change(testContext.user.persistedId, id, keys)
    }
    val frames = List.fill(2)(frame())

    withServer(App) {
      host =>
        val shell = requests.get(s"$host/htmx/curation/r/$repoId", cookies = testContext.cookies, check = false).text()
        val set = postSelection(host, repoId, frames.map(_.persistedId)).text()

        List(resolve, keepLeft).foreach {
          long =>
            shell should include(Shortcuts.html(long))
            (set should not).include(Shortcuts.html(long))
        }
        set should include(Shortcuts.html(keepAll))
        (shell should not).include(Shortcuts.html(keepAll))
    }
  }

  test("The queue fragment lists Sequences in order with their covers, frame counts and dates") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Sequence of three frames from 12 March 2026, persisted before a Sequence of two from 1
     * June 2024; an undated Sequence of two; a Sequence of one frame; and a frame of no Sequence. Within each Sequence the frames
     * are persisted out of capture and import order.
     *
     * Assertions:
     *
     * The fragment has one row per Sequence, earliest capture first and the undated one last. Each row is a button carrying its
     * Sequence's ID, the Preview of its cover (the frame captured first, or imported first when undated), its frame count and its
     * first capture's day; its done mark is an image with a name.
     *
     * Edge cases:
     *
     * A Sequence of one frame and a frame of no Sequence have no row, and a repository with no Sequence answers no rows.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val none = getQueue(host, repoId)
        none.statusCode shouldBe 200
        none.text() should startWith("<!doctype html>")
        railSequenceIds(none.text()) shouldBe empty

        val List(laterFrames, earlierFrames, undatedFrames, lone) =
          List(3, 2, 2, 1).map(frames => List.fill(frames)(testContext.insertAsset(testContext.makeAsset(isTriaged = true))))
        testContext.insertAsset(testContext.makeAsset(isTriaged = true))
        val imported = OffsetDateTime.parse("2026-04-01T10:00:00Z")
        def sequence(assets: List[Asset], taken: Option[LocalDateTime]): String = {
          val id = UUID.randomUUID().toString
          // Each frame persisted later is captured and imported a second earlier, so the cover is the last persisted
          assets.zipWithIndex.foreach {
            (asset, index) =>
              testContext.setAssetDates(asset.persistedId, taken.map(_.minusSeconds(index)), imported.minusSeconds(index))
          }
          testContext.setAssetSequence(assets, id)
          id
        }
        val later = sequence(laterFrames, Some(LocalDateTime.of(2026, 3, 12, 9, 0, 10)))
        val earlier = sequence(earlierFrames, Some(LocalDateTime.of(2024, 6, 1, 12, 0, 5)))
        val undated = sequence(undatedFrames, None)
        sequence(lone, Some(LocalDateTime.of(2024, 1, 1, 0, 0)))

        val response = getQueue(host, repoId)
        response.statusCode shouldBe 200
        response.headers("content-type").head should include("text/html")
        response.text() should startWith("<!doctype html>")
        railSequenceIds(response.text()) shouldBe List(earlier, later, undated)

        val rows = queueRows(response.text())
        rows.size shouldBe 3
        def previewOf(asset: Asset) = s"/content/r/$repoId/preview/${asset.persistedId}"
        rows.zip(List(earlierFrames, laterFrames, undatedFrames)).foreach {
          (row, frames) =>
            row should include(previewOf(frames.last))
            frames.init.foreach(frame => (row should not).include(previewOf(frame)))
        }
        rows.zip(List(earlier, later, undated)).foreach {
          (row, id) =>
            row should include(s"""<button type="button" class="curation-queue-row" data-rail-sequence-id="$id" tabindex="-1">""")
            row should include("""role="img" aria-label="Dealt with"""")
        }
        rows.head should include("2 frames")
        rows.head should include("1 Jun 2024")
        rows(1) should include("3 frames")
        rows(1) should include("12 Mar 2026")
        rows(2) should include("2 frames")
    }
  }

  test("A Sequence fragment shows each Bundle's reasons and marks the sole Contender") {

    /**
     * Setup:
     *
     * A Sequence of a frame with nothing wrong, a frame too dark, and a blurry frame that is also too bright. A frame of no
     * Sequence.
     *
     * Assertions:
     *
     * Each frame appears once, under its one Bundle or as the Contender, marked as the only frame with no detected issues. Each
     * Bundle gives its count and its reason with the measured and compared values, and the blurry frame's other problem is a
     * chip. A Bundle's details switch sits before its Recycle and shows its reasons; the Contenders have none. `data-problems`
     * lists a frame's Bundle, then its chips. The set is not Too close to call, and opens with the Contender pinned and the first
     * Bundle's frame focused.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val contender = frame()
        val dark = frame(fine.copy(luminance = 0.05))
        val blurry = frame(fine.copy(sharpness = 10, clippedHighlights = 0.2))
        val lone = frame()
        testContext.setAssetSequence(List(contender, dark, blurry), sequenceId)

        val response = getSet(host, repoId, sequenceId)
        response.statusCode shouldBe 200
        response.headers("content-type").head should include("text/html")
        val html = response.text()
        html should startWith("<!doctype html>")

        frameIds(html).toSet shouldBe Set(contender, dark, blurry).map(_.persistedId)
        frameIds(html) should have size 3
        frameIds(html) should not contain lone.persistedId

        (html should not).include("Too close to call")
        html should include(s"""data-opening-pinned-id="${contender.persistedId}"""")
        html should include(s"""data-opening-focused-id="${frameIds(html)(1)}"""")
        frameIds(html).head shouldBe contender.persistedId

        val contenders = section(html, "Contenders")
        frameIds(contenders) shouldBe List(contender.persistedId)
        contenders should include("curation-chip sole")

        val tooDark = section(html, "Too dark")
        tooDark should include("(1)")
        frameIds(tooDark) shouldBe List(dark.persistedId)
        tooDark should include("Luminance 5%, under 15%")
        tooDark should include("Brightness 5% (closest to target 45%).")
        tooDark.indexOf("toggleDetails('TooDark')") should be >= 0
        tooDark.indexOf("toggleDetails('TooDark')") should be < tooDark.indexOf("recycleBundle('TooDark')")
        """x-show="showsDetails\('TooDark'\)"""".r.findAllIn(tooDark).size shouldBe 2
        (contenders should not).include("Details(")

        val blur = section(html, "Blurry")
        blur should include("(1)")
        frameIds(blur) shouldBe List(blurry.persistedId)
        blur should include("Sharpness 10 (Sequence best 100).")
        blur should include("""<span class="curation-chip"""")

        def problemsOf(frameId: String) = s"""data-frame-id="$frameId"[^>]*data-problems"""
        s"""${problemsOf(blurry.persistedId)}="Blurry,Too bright"""".r.findFirstIn(html) should not be empty
        s"""${problemsOf(dark.persistedId)}="Too dark"""".r.findFirstIn(html) should not be empty
        problemsOf(contender.persistedId).r.findFirstIn(html) shouldBe empty
    }
  }

  test("Curation labels indistinguishable frames Too close to call and reports problems shared by every frame") {

    /**
     * Setup:
     *
     * A Sequence of two frames with 8% of blown highlights each, and otherwise alike. A second Sequence with one frame the
     * pipeline did not measure beside a frame with nothing wrong.
     *
     * Assertions:
     *
     * The first set is Too close to call with a notice of the shared problem, naming it, the mildest reading and the limit, and
     * both frames are unmarked Contenders, the first pinned and the second focused. The second set is Too close to call too, and
     * notes the unmeasured frame.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val blown = List(frame(fine.copy(clippedHighlights = 0.08)), frame(fine.copy(clippedHighlights = 0.08)))
        val measured = frame()
        val unmeasured = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
        testContext.setAssetSequence(blown, sequenceId)

        val html = getSet(host, repoId, sequenceId).text()
        html should include("Too close to call")
        html should include("All frames flagged as “Too bright” (at least 8% blown highlights, the limit 5%).")
        (html should not).include("curation-chip sole")
        frameIds(section(html, "Contenders")).toSet shouldBe blown.map(_.persistedId).toSet
        html should include(s"""data-opening-pinned-id="${frameIds(html).head}"""")
        html should include(s"""data-opening-focused-id="${frameIds(html)(1)}"""")

        val other = UUID.randomUUID().toString
        testContext.setAssetSequence(List(measured, unmeasured), other)

        val noted = getSet(host, repoId, other).text()
        noted should include("Too close to call")
        noted should include("""class="unmeasured"""")
    }
  }

  test("Curation explains when different thresholds flag the frames and shows each measurement separately") {

    /**
     * Setup:
     *
     * A Sequence of two frames, one with 10% crushed shadows and the other at 10% luminance, both Too dark by different tests. A
     * second Sequence of a soft frame of sharpness 0.4 beside two of 0.9, one of them at 14.6% luminance, rendered while the
     * JVM's default locale is German, which writes a decimal comma.
     *
     * Assertions:
     *
     * The first notice names both readings, each with its limit, and says that each frame breaks at least one. In the second set
     * the dark frame's luminance reads 14.6% under a limit of 15%, and the sharpness reads 0.4 against 0.9, with decimal points.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        testContext.setAssetSequence(List(frame(fine.copy(crushedShadows = 0.1)), frame(fine.copy(luminance = 0.1))), sequenceId)
        getSet(host, repoId, sequenceId).text() should include(
          "All frames flagged as “Too dark.” At least one limit per frame (at least 10% crushed shadows, the limit 5%; luminance at most 10%, under 15%).")

        val other = UUID.randomUUID().toString
        testContext.setAssetSequence(
          List(
            frame(fine.copy(sharpness = 0.9)),
            frame(fine.copy(sharpness = 0.4)),
            frame(fine.copy(sharpness = 0.9, luminance = 0.146))),
          other)
        val before = java.util.Locale.getDefault
        java.util.Locale.setDefault(java.util.Locale.GERMANY)
        val html =
          try getSet(host, repoId, other).text()
          finally java.util.Locale.setDefault(before)
        html should include("Luminance 14.6%, under 15%")
        html should include("Sharpness 0.4 (Sequence best 0.9).")
    }
  }

  test("A Curation set shows Bundle frames without a toggle, marks album membership and gives each frame a face strip column") {

    /**
     * Setup:
     *
     * A Sequence of four frames, one in an album, with a Person in three of them, which makes the fourth a Poor faces Bundle.
     *
     * Assertions:
     *
     * The Bundle lists its frame and says a face was detected in three of four frames, missing from this one. Nothing collapses
     * the Bundle. Only the frame in an album is marked. The face strip holds a crop with its box in upright pixels for each of
     * the three frames, and a dash for the fourth.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val frames = List.fill(4)(frame())
        testContext.setAssetSequence(frames, sequenceId)
        val album = testApp.service.album.add("kept")
        testApp.service.album.addAssets(album.persistedId, Set(frames.head.persistedId))

        val person = testApp.service.person.addPerson(Person())
        val features = Array.fill(FaceDetectionService.EMBEDDING_DIMENSIONS)(0.1f)
        val faces = frames.take(3).map(testContext.addTestFace(person, _, features))

        val html = getSet(host, repoId, sequenceId).text()
        (html should not).include("data-bundles-collapse")
        (html should not).include("toggleBundle(")
        (html should not).include("isBundleOpen(")
        val poorFaces = section(html, "Poor faces")
        frameIds(poorFaces) shouldBe List(frames.last.persistedId)
        poorFaces should include("Missing here. Detected in 3 of 4 frames.")
        s"""data-frame-id="${frames.head.persistedId}"[^>]*data-in-album-or-location""".r.findFirstIn(html) should not be empty
        "data-in-album-or-location".r.findAllIn(html).size shouldBe 1

        val face = faces.head
        html should include(s"/content/r/$repoId/face/${face.persistedId}")
        html should include(s"""data-face-box="${face.x1},${face.y1},${face.width},${face.height}"""")
        "data-face-box".r.findAllIn(html).size shouldBe 3
        "no-face".r.findAllIn(html).size shouldBe 1
    }
  }

  test("The full Triage results show the button that opens the Curation queue") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a triaged asset, a sorted one and one in the Trash.
     *
     * Assertions:
     *
     * The Triage view's results hold the Curate button, and the repository and trash views' do not.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    testContext.insertAsset()
    testApp.service.library.recycleAssets(Set(testContext.insertAsset().persistedId))
    withServer(App) {
      host =>
        def results(view: String) =
          requests.get(s"$host/htmx/search/r/$repoId", params = Map("view" -> view), cookies = testContext.cookies).text()

        results("triage") should include("""id="curateSequences"""")
        (results("repository") should not).include("curateSequences")
        (results("trashbin") should not).include("curateSequences")
    }
  }

  test("Triage's narrowed results do not hold the button that opens Curation on the queue") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a triaged asset, one Person and one folder.
     *
     * Assertions:
     *
     * Triage's results narrowed by Search text, by the Person, by a folder, by a subset, by a Field value, by a date range or by
     * a map area do not hold the Curate button, which would open the whole queue beside results that are not all of Triage.
     *
     * Edge cases:
     *
     * A sort, a grouping and the map layout narrow nothing: Triage's results under each still hold the button.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    withServer(App) {
      host =>
        val person: Person = testApp.service.person.addPerson(Person())
        val folder = testApp.service.folder.add("Trips")
        val printed = testApp.service.customField.add("Printed", CustomFieldType.Boolean).persistedId

        def triage(params: Map[String, String]) =
          requests
            .get(s"$host/htmx/search/r/$repoId", params = params + ("view" -> "triage"), cookies = testContext.cookies)
            .text()

        val narrowed = List(
          Map("q" -> "beach"),
          Map("personId" -> person.persistedId),
          Map("folderId" -> folder.persistedId),
          Map("subset" -> "unknownPeople"),
          Map("subset" -> "noLocation"),
          Map("fieldValues" -> s"$printed:true", "layout" -> "map"),
          Map("takenFrom" -> "2024-01-01"),
          Map("bbox" -> "0,0,10,10"),
          Map("bbox" -> "0,0,10,10", "layout" -> "map")
        )
        for (params <- narrowed)
          withClue(params) {
            (triage(params) should not).include("curateSequences")
          }

        val whole = List(Map("sort" -> "filename0"), Map("groupBy" -> "sequence"), Map("layout" -> "map"))
        for (params <- whole)
          withClue(params) {
            triage(params) should include("""id="curateSequences"""")
          }
    }
  }

  test(
    "Both copies of the Batch ops offer Curate in Triage and Browse but not in Trash, require two images and include the cap") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a triaged asset, a sorted one and one in the Trash.
     *
     * Assertions:
     *
     * The results and the main page of Triage and of Browse, also while triaged items are shown, each hold one Curate button in
     * the non-trash template, shown from two selected images and carrying `Const.Curation.MAX_SELECTION`. The trash's template
     * holds none.
     *
     * Edge cases:
     *
     * The Trash's results and main page hold the batch ops without the button, though the user holds every Permission.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    testContext.insertAsset()
    testApp.service.library.recycleAssets(Set(testContext.insertAsset().persistedId))
    withServer(App) {
      host =>
        def resultsAndMainPage(params: Map[String, String]) =
          List(s"$host/htmx/search/r/$repoId", s"$host/r/$repoId").map(
            requests.get(_, params = params, cookies = testContext.cookies).text())

        val offering =
          List(Map("view" -> "triage"), Map("view" -> "repository"), Map("view" -> "repository", "triaged" -> "true"))
        offering.flatMap(resultsAndMainPage).foreach {
          html =>
            val batchOps = html.substring(html.indexOf("""<div class="batch-ops""""))
            val trashTemplate = batchOps.indexOf("""x-if="$store.currentView.isTrashBinView()"""")
            trashTemplate should be >= 0
            val outsideTrash = batchOps.substring(0, trashTemplate)
            val inTrash = batchOps.substring(trashTemplate).split("</template>").head

            outsideTrash should include("""x-if="!$store.currentView.isTrashBinView()"""")
            val curate = outsideTrash.substring(outsideTrash.lastIndexOf("<button", outsideTrash.indexOf("batchCurateRequested")))
            curate should include("""x-show="$store.selectedAssets.size > 1"""")
            curate should include(s"""data-max-selection="${Const.Curation.MAX_SELECTION}"""")
            (inTrash should not).include("batchCurateRequested")
        }

        resultsAndMainPage(Map("view" -> "trashbin")).foreach {
          html =>
            html should include("""<div class="batch-ops"""")
            (html should not).include("batchCurateRequested")
        }
    }
  }

  test("A Sequence with fewer than two frames returns no content") {

    /**
     * Setup:
     *
     * A Sequence of two frames, one of them recycled.
     *
     * Assertions:
     *
     * The Sequence answers 204 with no body while one frame is left, as does an unknown Sequence. Restoring the frame brings its
     * fragment back.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val frames = List(frame(), frame())
        testContext.setAssetSequence(frames, sequenceId)
        testApp.service.library.recycleAssets(Set(frames.head.persistedId))

        val response = getSet(host, repoId, sequenceId)
        response.statusCode shouldBe 204
        response.text() shouldBe empty

        getSet(host, repoId, UUID.randomUUID().toString).statusCode shouldBe 204

        testApp.service.library.restoreRecycledAssets(Set(frames.head.persistedId))
        frameIds(getSet(host, repoId, sequenceId).text()).toSet shouldBe frames.map(_.persistedId).toSet
    }
  }

  test("A Sequence over the display limit shows the displayed and total frame counts") {

    /**
     * Setup:
     *
     * A Sequence of one frame over `MAX_SEQUENCE_FRAMES`, then with one of its frames recycled.
     *
     * Assertions:
     *
     * Over the window the fragment holds the first `MAX_SEQUENCE_FRAMES` frames, says how many of how many it shows, and that the
     * Sequence stays in the queue. At the window it says neither. Its root gives the Sequence rail's row the Sequence's live
     * frames, including those past the window, and its cover's Preview: the first frame, then the next once that one is recycled.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val max = Const.Curation.MAX_SEQUENCE_FRAMES
        val frames = List.fill(max + 1)(frame())
        testContext.setAssetSequence(frames, sequenceId)

        val over = getSet(host, repoId, sequenceId).text()
        frameIds(over) should have size max
        over should include(s"Comparing the first $max of ${max + 1} frames")
        over should include("This Sequence stays queued.")
        def coverOf(asset: Asset) = s"""data-cover-src="/content/r/$repoId/preview/${asset.persistedId}""""
        over should include(s"""data-sequence-frames="${max + 1}"""")
        over should include(coverOf(frames.head))

        testApp.service.library.recycleAssets(Set(frames.head.persistedId))
        val at = getSet(host, repoId, sequenceId).text()
        frameIds(at) should have size max
        (at should not).include("Comparing the first")
        (at should not).include("stays queued")
        at should include(s"""data-sequence-frames="$max"""")
        at should include(coverOf(frames(1)))
    }
  }

  test("An invalid Sequence UUID returns a plain-text 400") {

    /**
     * Setup:
     *
     * A logged-in user's repository.
     *
     * Assertions:
     *
     * A non-UUID ID, and one of 40 characters that would overflow the column, are each a plain-text 400 with the reason, not the
     * 204 of an unknown Sequence.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        List("not-a-uuid", "x" * 40).foreach {
          bad =>
            val response = getSet(host, repoId, bad)
            response.statusCode shouldBe 400
            response.headers("content-type").head should include("text/plain")
            response.text() shouldBe Const.Msg.Err.VALUE_NOT_A_UUID
        }
    }
  }

  test("A selection request whose body is not a JSON object returns a plain-text 400") {

    /**
     * Setup:
     *
     * A logged-in user's repository.
     *
     * Assertions:
     *
     * An array, a string, a number, a null or no JSON at all is each a plain-text 400 naming the expected field.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        List("[]", "\"text\"", "1", "null", "{", "not json").foreach {
          data =>
            withClue(s"$data: ") {
              val response = requests.post(
                s"$host/htmx/curation/r/$repoId/selection",
                headers = Map("Content-Type" -> "application/json"),
                data = data,
                cookies = testContext.cookies,
                check = false)
              response.statusCode shouldBe 400
              response.headers("content-type").head should include("text/plain")
              response.text() should include("assetIds")
            }
        }
    }
  }

  test("The selection fragment shows the eligible frames named in the request") {

    /**
     * Setup:
     *
     * Three frames of no Sequence, one of them recycled.
     *
     * Assertions:
     *
     * The selection of all three plus an unknown ID reads the two left. Outside a Sequence exposure is not compared, so the
     * darker frame is not bundled for it.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val first = frame()
        val second = frame(fine.copy(luminance = 0.3))
        val recycled = frame()
        testApp.service.library.recycleAssets(Set(recycled.persistedId))

        val ids = List(first, second, recycled).map(_.persistedId) :+ UUID.randomUUID().toString
        val response = postSelection(host, repoId, ids)
        response.statusCode shouldBe 200
        response.headers("content-type").head should include("text/html")
        response.text() should startWith("<!doctype html>")
        frameIds(response.text()).toSet shouldBe Set(first.persistedId, second.persistedId)
        response.text() should include("Too close to call")
    }
  }

  test("Curation offers Stack only when the account may stack every frame") {

    /**
     * Setup:
     *
     * Two triaged frames and a sorted one. Two Users hold Curate all and Recycle, and one of them Organize too.
     *
     * Assertions:
     *
     * Both can stack the triaged frames. Only the holder of Organize can stack a set with the sorted one, which the other still
     * compares.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    val triaged = List(frame(), frame()).map(_.persistedId)
    val withSorted = triaged :+ testContext.insertAsset().persistedId
    def holding(permissions: Permission*) = {
      val user = testContext.persistUser(Some(testContext.makeUser().copy(accountType = AccountType.User)))
      testContext.grant(user, library, Permissions.of(permissions*))
      user
    }
    val curator = holding(Permission.CurateAll, Permission.Recycle)
    val organizer = holding(Permission.CurateAll, Permission.Recycle, Permission.Organize)

    withServer(App) {
      host =>
        for {
          (account, ids, offered) <- List(
            (curator, triaged, true),
            (curator, withSorted, false),
            (organizer, triaged, true),
            (organizer, withSorted, true))
        } {
          val html = postSelection(host, repoId, ids, cookiesOf(host, account)).text()
          frameIds(html).toSet shouldBe ids.toSet
          (html.contains("stackSet()"), html.contains("data-can-stack")) shouldBe (offered, offered)
        }
    }
  }

  test("A measured frame's rail item includes its Histogram and exposure fractions") {

    /**
     * Setup:
     *
     * A frame with its metrics and a Histogram, and a frame with neither, like an image the measurement could not decode.
     *
     * Assertions:
     *
     * The measured frame's rail item carries the Histogram's relative bytes in Base64, its tallest bin's share of the pixels, and
     * its stored crushed and blown fractions. The unmeasured frame's carries none of them. Each frame's Preview button is bound
     * to be `aria-current` while focused, and its marks are images with names.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        def channel(offset: Int): IArray[Float] = IArray.tabulate(Histogram.BINS)(bin => (bin + offset) / 1000f)
        val histogram = Histogram(luminance = channel(0), red = channel(1), green = channel(2), blue = channel(3))
        val measured = frame(fine.copy(clippedHighlights = 0.142, crushedShadows = 0.005))
        testContext.setAssetHistogram(measured.persistedId, Some(histogram))
        val unmeasured = testContext.insertAsset(testContext.makeAsset(isTriaged = true))

        val response = postSelection(host, repoId, List(measured, unmeasured).map(_.persistedId))
        response.statusCode shouldBe 200

        def railItem(asset: Asset): String =
          s"""<li class="curation-frame"[^>]*data-frame-id="${asset.persistedId}"[^>]*>""".r
            .findFirstIn(response.text())
            .getOrElse(fail(s"No rail item of $asset"))

        val relative = java.util.Base64.getEncoder.encodeToString(histogram.relativeBytes)
        railItem(measured) should include(s"""data-histogram="$relative"""")
        railItem(measured) should include(s"""data-histogram-peak="${histogram.peak}"""")
        histogram.peak shouldBe 0.066f
        railItem(measured) should include("""data-crushed-shadows="0.005"""")
        railItem(measured) should include("""data-clipped-highlights="0.142"""")
        response.text() should include(s""":aria-current="focusedId === '${measured.persistedId}'"""")
        response.text() should include("""role="img" aria-label="Pinned"""")
        response.text() should include("""role="img" aria-label="Keep"""")
        List("data-histogram", "data-crushed-shadows", "data-clipped-highlights").foreach {
          attribute => (railItem(unmeasured) should not).include(attribute)
        }
    }
  }

  test("A selection with fewer than two eligible frames returns a fragment explaining why") {

    /**
     * Setup:
     *
     * Two frames, one of them recycled.
     *
     * Assertions:
     *
     * The selection of both, of the one left, and of an unknown ID each answers a fragment that says too few are left and names
     * no frame.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val left = frame()
        val recycled = frame()
        testApp.service.library.recycleAssets(Set(recycled.persistedId))

        List(
          List(left.persistedId, recycled.persistedId),
          List(left.persistedId),
          List(UUID.randomUUID().toString)
        ).foreach {
          ids =>
            val response = postSelection(host, repoId, ids)
            response.statusCode shouldBe 200
            response.text() should startWith("<!doctype html>")
            response.text() should include("Fewer than two images are left to compare")
            frameIds(response.text()) shouldBe empty
        }
    }
  }

  test("A selection is capped at 100 IDs, and a body with no valid selection is refused") {

    /**
     * Setup:
     *
     * Two frames, padded with unknown IDs to a selection of exactly 100, then 101.
     *
     * Assertions:
     *
     * The selection of 100 reads the two frames. The selection of 101 is a plain-text 400 naming the limit.
     *
     * Edge cases:
     *
     * A repeated ID counts once. An empty selection and a non-UUID ID are plain-text 400s too.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    withServer(App) {
      host =>
        val frames = List(frame(), frame()).map(_.persistedId)
        val hundred = frames ++ List.fill(98)(UUID.randomUUID().toString)

        val atCap = postSelection(host, repoId, hundred)
        atCap.statusCode shouldBe 200
        frameIds(atCap.text()).toSet shouldBe frames.toSet

        postSelection(host, repoId, hundred :+ frames.head).statusCode shouldBe 200

        val overCap = postSelection(host, repoId, hundred :+ UUID.randomUUID().toString)
        overCap.statusCode shouldBe 400
        overCap.headers("content-type").head should include("text/plain")
        overCap.text() should include("100")

        List(Nil, List("not-a-uuid")).foreach {
          ids =>
            val refused = postSelection(host, repoId, ids)
            refused.statusCode shouldBe 400
            refused.headers("content-type").head should include("text/plain")
            refused.text() should not be empty
        }
    }
  }

  test("A Curation set reads only the current Library's frames") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and a second user's repository holding a Sequence of two frames.
     *
     * Assertions:
     *
     * Through the user's own repository, the second user's Sequence is a 204, and a selection of its frames says too few are
     * left.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    val stranger = testContext.persistUser()
    val strangersRepo = testContext.persistRepository()
    testContext.grant(stranger, strangersRepo)
    testApp.service.repository.switchContextToRepository(strangersRepo)
    testApp.service.user.switchContextToUser(stranger)
    val foreign =
      List.fill(2)(
        testContext.insertAsset(testContext.makeAsset(repository = Some(strangersRepo), user = Some(stranger), isTriaged = true)))
    testContext.setAssetSequence(foreign, sequenceId)

    withServer(App) {
      host =>
        getSet(host, repoId, sequenceId).statusCode shouldBe 204
        val selection = postSelection(host, repoId, foreign.map(_.persistedId))
        selection.statusCode shouldBe 200
        frameIds(selection.text()) shouldBe empty
    }
  }

  test("Every route returns 404 for an inaccessible Library") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and a second user's repository holding a Sequence of two frames.
     *
     * Assertions:
     *
     * The shell, the queue, the Sequence and the selection are each a 404 through the second user's repository.
     */
    testContext.persistRepository()
    login()

    val stranger = testContext.persistUser()
    val strangersRepo = testContext.persistRepository()
    testContext.grant(stranger, strangersRepo)
    testApp.service.repository.switchContextToRepository(strangersRepo)
    testApp.service.user.switchContextToUser(stranger)
    val foreign =
      List.fill(2)(
        testContext.insertAsset(testContext.makeAsset(repository = Some(strangersRepo), user = Some(stranger), isTriaged = true)))
    testContext.setAssetSequence(foreign, sequenceId)
    val repoId = strangersRepo.persistedId

    withServer(App) {
      host =>
        requests.get(s"$host/htmx/curation/r/$repoId", cookies = testContext.cookies, check = false).statusCode shouldBe 404
        getQueue(host, repoId).statusCode shouldBe 404
        getSet(host, repoId, sequenceId).statusCode shouldBe 404
        postSelection(host, repoId, foreign.map(_.persistedId)).statusCode shouldBe 404
    }
  }

  test("Every route sends a client with no session to log in") {

    /**
     * Setup:
     *
     * A repository, and a client that has not logged in.
     *
     * Assertions:
     *
     * The shell, the queue, the Sequence and the selection each redirect to login, naming where the client was going. Accepting
     * JSON makes each a 401 instead.
     */
    testContext.persistRepository()
    val base = s"/htmx/curation/r/${testContext.repository.persistedId}"
    withServer(App) {
      host =>
        def responses(headers: Map[String, String]) = List(
          requests.get(s"$host$base", headers = headers, maxRedirects = 0, check = false),
          requests.get(s"$host$base/queue", headers = headers, maxRedirects = 0, check = false),
          requests.get(s"$host$base/sequence/$sequenceId", headers = headers, maxRedirects = 0, check = false),
          requests.post(s"$host$base/selection", headers = headers, maxRedirects = 0, check = false)
        )

        responses(Map.empty).foreach {
          response =>
            response.statusCode shouldBe 302
            response.headers("location").head should startWith("/login?redirect=")
        }
        responses(Map("Accept" -> "application/json")).foreach(_.statusCode shouldBe 401)
    }
  }
}
