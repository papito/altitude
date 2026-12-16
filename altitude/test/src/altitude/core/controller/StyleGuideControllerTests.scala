package altitude.core.controller

import altitude.test.Markup.divIn
import altitude.test.Markup.plain
import altitude.test.Markup.radiosIn
import altitude.test.Markup.shown
import altitude.test.Markup.valuesOf
import cask.router.Decorator
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ be, fullyMatch, have, include, not, regex, should, shouldBe, startWith }
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.ExternalHistoryKind
import altitude.core.routes.web.ExternalHistorySample
import altitude.core.routes.web.StyleGuideController
import altitude.core.util.Util

/** `App` as it is in dev: its decorators and routes, plus the style guide's, which `App` registers only there */
object DevApp extends cask.Main:
  given logger: Logger = LoggerFactory.getLogger(getClass)

  override def mainDecorators: Seq[Decorator[?, ?, ?, ?]] = App.mainDecorators

  override def allRoutes: Seq[cask.Routes] = App.allRoutes :+ new StyleGuideController

@DoNotDiscover class StyleGuideControllerTests extends ControllerTestCore {

  private val sectionIds = Seq(
    "colors",
    "typography",
    "spacing",
    "borders-shadows",
    "panels-layout",
    "icons",
    "buttons",
    "forms",
    "navigation-tabs",
    "menus-dialogs",
    "feedback",
    "badges-states",
    "token-audit"
  )

  test(
    "Outside dev the style guide and the design tweaks panel do not exist: the routes answer 404 and the pages carry neither") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and the app as the test environment starts it.
     *
     * Assertions:
     *
     * The page, the scan JSON, both sample dialogs and their submissions answer 404, and neither the main page's nav nor a nav
     * reload carries the Style Guide button. The main page loads no part of the design tweaks panel and no script reading the
     * tweaks.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        def get(path: String) = requests.get(s"$host/$path", cookies = testContext.cookies, check = false)

        get(s"style-guide/r/$repoId").statusCode shouldBe 404
        get("style-guide/scan.json").statusCode shouldBe 404
        for (sample <- List("sample", "new-library")) {
          withClue(s"[$sample]: ") {
            get(s"htmx/style-guide/r/$repoId/dialogs/$sample").statusCode shouldBe 404
            requests
              .post(
                s"$host/htmx/style-guide/r/$repoId/$sample",
                headers = Map("Content-Type" -> "application/json"),
                data = ujson.write(ujson.Obj("name" -> "x")),
                cookies = testContext.cookies,
                check = false
              )
              .statusCode shouldBe 404
          }
        }

        val index = get(s"r/$repoId")
        index.statusCode shouldBe 200
        index.text().contains("menu style-guide") shouldBe false
        index.text().contains("design-tweaks") shouldBe false
        index.text().contains("designTweaks") shouldBe false
        index.text().contains("tokentweak") shouldBe false
        val nav = get(s"htmx/nav/r/$repoId").text()
        nav.contains("menu style-guide") shouldBe false
        nav.contains("tokentweak") shouldBe false
    }
  }

  test("The scan JSON route answers the source scan as JSON, with the tokens, the literals and the length literals") {

    /**
     * Setup:
     *
     * A logged-in user, and the app with the style guide's routes registered, as in dev.
     *
     * Assertions:
     *
     * The route answers 200 with the scan as JSON: `version` 1 (the sources schema tokentweak reads), the root tokens, the color
     * and length literals with their locations, and the icon and token reference counts. The test sandbox's working directory
     * holds no sources, so the scan is empty here; `StyleGuideScanTests` scans the real tree.
     */
    testContext.persistRepository()
    login()

    withServer(DevApp) {
      host =>
        val response = requests.get(s"$host/style-guide/scan.json", cookies = testContext.cookies, check = false)

        response.statusCode shouldBe 200
        response.headers("content-type").head should include("application/json")

        val scan = ujson.read(response.text())
        scan("version").num shouldBe 1
        scan("rootTokens").arr.foreach {
          t =>
            t("name").str should startWith("--")
            t("value").str.nonEmpty shouldBe true
            t("location").str should include(":")
        }
        scan("literals").arr.foreach(l => l("locations").arr.nonEmpty shouldBe true)
        scan("lengthLiterals").arr.foreach {
          l =>
            l("property").str.nonEmpty shouldBe true
            (l("value").str should fullyMatch).regex("\\d*\\.?\\d+(?:px|rem|em)")
            l("locations").arr.nonEmpty shouldBe true
        }
        scan("icons").obj.values.foreach(_.num should be >= 1.0)
        scan("references").obj.values.foreach(_.num should be >= 1.0)
    }
  }

  test("The style guide page renders every section and embeds the source scan") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and the app with the style guide's routes registered, as in dev.
     *
     * Assertions:
     *
     * The page answers 200 with the scan JSON, every section and the two libraries the app start and the sample dialog need. Its
     * Library menu specimen opens the New library sample.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(DevApp) {
      host =>
        val page = requests.get(s"$host/style-guide/r/$repoId", cookies = testContext.cookies, check = false)

        page.statusCode shouldBe 200
        page.text() should include("""<script type="application/json" id="styleGuideScan">""")
        sectionIds.foreach(id => page.text() should include(s"""<section id="$id">"""))
        page.text() should include("/static/js/lib/interact.min.js")
        page.text() should include("/static/js/lib/json-enc.js")
        page.text() should include("""id="styleGuideLibraryMenuHost"""")
        page.text() should include(s"""hx-get="/htmx/style-guide/r/$repoId/dialogs/new-library"""")
    }
  }

  test("The style guide shows the triaged marker on folder and Location rows, and Triage's row with its sort button") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and the app with the style guide's routes registered, as in dev.
     *
     * Assertions:
     *
     * The page holds a folder tree and a Location list specimen inside the IDs their rules are scoped by, with a Triaged folder,
     * a Triaged Location and a Triaged Category marked by `data-is-triaged`, each naming itself in hidden text. It holds Triage's
     * row (`#triageRow`) ending with the button that moves assets out of Triage (`#sortOutOfTriage`), a small success action
     * button with a static label and no Alpine component, so nothing binds to it.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(DevApp) {
      host =>
        val page = requests.get(s"$host/style-guide/r/$repoId", cookies = testContext.cookies, check = false).text()

        page should include("""<div id="rootFolderList" class="folder-list">""")
        page should include("""<div id="locationList" class="location-list">""")
        page should include("""data-is-triaged="true"""")
        for (term <- List("Triaged folder", "Triaged Location", "Triaged Category")) {
          page should include(s"""<span class="visually-hidden">, $term</span>""")
        }
        page should include("""<div id="triageRow">""")
        page should include(
          """<button id="sortOutOfTriage" type="button" class="action-button small success">Move all 120 out of Triage</button>""")
    }
  }

  test(
    "The style guide shows Select all, the Batch ops bar after it, and a cell selected, excluded and plain, all of them inert") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and the app with the style guide's routes registered, as in dev.
     *
     * Assertions:
     *
     * The page holds the results toolbar's lead three times: with the "Select all" button alone, with the button hidden in its
     * place before the bar that says "All 1234 selected", and with both, the bar saying "All 1234 but 3 selected". The bar opens
     * with the trigger of the Move to menu, and shows no Curate Selected. Three grid cells wear the check, the minus and neither.
     *
     * Edge cases:
     *
     * Nothing there starts a Batch op or selects anything: the page has no `#selectAll`, which its key looks for, no element the
     * confirmation's request is issued from, no thumbnail's box to drag, and no button announcing an op. The trigger opens no
     * menu.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(DevApp) {
      host =>
        val page = requests.get(s"$host/style-guide/r/$repoId", cookies = testContext.cookies, check = false).text()
        def count(text: String): Int = page.split(java.util.regex.Pattern.quote(text), -1).length - 1

        page should include("""<div id="searchControl">""")
        count(
          """<button type="button" class="action-button small" title="Select everything these results hold (Ctrl+A)">Select all</button>""") shouldBe 2
        count(
          """<button type="button" class="action-button small invisible" title="Select everything these results hold (Ctrl+A)">Select all</button>""") shouldBe 1
        count("""<div class="batch-ops">""") shouldBe 2
        val bar = divIn(page, """<div class="batch-ops">""")
        plain(bar) shouldBe "Move to… Recycle All 1234 selected"
        plain(divIn(bar, """<div class="menu-ctrl">""")) shouldBe "Move to…"
        valuesOf(bar, "popovertarget") shouldBe Nil
        page should include("""<span class="selected-count">All 1234 selected</span>""")
        page should include("""<span class="selected-count">All 1234 but 3 selected</span>""")
        (page should not).include("Curate Selected</button>")
        page should include("""<span class="sg-thumbnail selected"><span class="checkmark"></span></span>""")
        page should include("""<span class="sg-thumbnail excluded"><span class="checkmark"></span></span>""")
        page should include("""<span class="sg-thumbnail"><span class="checkmark"></span></span>""")

        for (live <- List("""id="selectAll"""", "batchOpRequests", "drag-drop\"", "data-asset-id", "Const.events.batch")) {
          withClue(s"[$live]: ")((page should not).include(live))
        }
    }
  }

  test("The style guide shows an External folder in each state, its assets' cells, and its three dialogs, which send nothing") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and the app with the style guide's routes registered, as in dev.
     *
     * Assertions:
     *
     * The folder tree holds a row of an External folder in each of its states, all of which but the available one follow its name
     * and end its hidden text, and one of a folder in it. The eye of the unavailable one alone is slashed. Three cells have the
     * badge: with both eyes open, with both slashed for a folder that is unavailable, and with the badge alone slashed for a file
     * that is gone. The form, the dialog of one on a Removal hold and the confirmation of its deletion are there.
     *
     * Edge cases:
     *
     * None of the three names a route of the External folders.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(DevApp) {
      host =>
        val page = requests.get(s"$host/style-guide/r/$repoId", cookies = testContext.cookies, check = false).text()
        def count(text: String): Int = page.split(java.util.regex.Pattern.quote(text), -1).length - 1

        val states = ExternalFolderStatus.values.toList.filterNot(_ == ExternalFolderStatus.Available)
        for (state <- states) withClue(s"$state: ") {
          val words = state.label.toLowerCase
          count(s"""data-external-state="$words"""") shouldBe 1
          count(s"""<span class="visually-hidden">, External folder, $words</span>""") shouldBe 1
          page should include(s"""<span class="status-chip ${state.jsonValue}">${state.label}</span>""")
        }
        count("""<span class="visually-hidden">, External folder</span>""") shouldBe 2
        count("""folder-icon external-icon unavailable" aria-hidden="true"></i>""") shouldBe 1

        val badges =
          """(?s)<div class="external-badge( unavailable)?">.*?<div class="folderPath".*?external-icon( unavailable)?"""".r
            .findAllMatchIn(page)
            .map(found => (found.group(1) != null, found.group(2) != null))
        badges.toList shouldBe List((false, false), (true, true), (true, false))

        for (id <- List("externalFolderForm", "externalFolder", "deleteExternalFolder")) count(s"""id="$id"""") shouldBe 1
        (page should not).include("external-folders/r/")
    }
  }

  test(
    "The style guide's History opens a sample External folder history: every kind of entry, every fate of a file and both confirmations, by routes of its own") {

    /**
     * Setup:
     *
     * A logged-in Admin's Library, which has no External folder history, and the app with the style guide's routes registered, as
     * in dev.
     *
     * Assertions:
     *
     * The page's History control asks for the sample, which is the Library's history in its dialog: as many entries as a history
     * shows at first, of every kind among them, and "Show more". Every control of it asks the style guide's routes: the files of
     * the removal of what was on hold have every fate, from back in the Library to no asset's, with a file held past the end of
     * its window and why, and Purge now of all it keeps; the deletion of Old drive lists its files a page at a time; Purge now of
     * Old drive and Restore of it confirm what they would do, and are sent to the style guide's routes too.
     *
     * Edge cases:
     *
     * Nothing of the sample names a route of the External folders.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    // Every kind is among the entries that the history shows at first
    val first = ExternalHistorySample(Util.utcNow.toLocalDateTime).page(Const.ExternalHistory.ENTRIES_STEP)
    first.entries.map(_.entry.kind).toSet shouldBe ExternalHistoryKind.values.toSet

    withServer(DevApp) {
      host =>
        def get(path: String) = requests.get(s"$host$path", cookies = testContext.cookies, check = false)
        val sample = s"/htmx/style-guide/r/$repoId"
        def isOwn(urls: List[String]) = urls.foreach(url => url should startWith(sample))

        val page = get(s"/style-guide/r/$repoId").text()
        page should include(s"""id="externalHistoryBtn" class="action-button small"""")
        page should include(s"""hx-get="$sample/dialogs/external-history"""")

        val dialog = get(s"$sample/dialogs/external-history")
        dialog.statusCode shouldBe 200
        val history = dialog.text()
        history should include("""<div id="externalHistoryDialog"""")
        valuesOf(history, "data-app-history-entry") should have size Const.ExternalHistory.ENTRIES_STEP.toLong
        isOwn(valuesOf(history, "data-app-more-entries") ++ valuesOf(history, "data-app-files-url"))
        valuesOf(history, "data-app-confirm-url") shouldBe List(s"$sample/dialogs/restore", s"$sample/dialogs/purge-now") ++
          List(s"$sample/dialogs/restore", s"$sample/dialogs/purge-now")
        plain(history) should include("DriveAsleep (minutes: 20)")

        val held = get(s"$sample/external-history/files?entryId=styleGuideEntryRemovedGone").text()
        """<li class="(\w+)"""".r.findAllMatchIn(held).map(_.group(1)).toSet shouldBe
          Set("back", "recoverable", "removed", "purged", "none")
        held should include("""<p class="purge-all">""")
        plain(held) should include("Its Recovery window ended on")
        isOwn(valuesOf(held, "data-app-confirm-url"))

        val remembered = get(s"$sample/external-history/files?entryId=styleGuideEntryOldDriveDeleted").text()
        "<li ".r.findAllIn(remembered) should have size Const.ExternalHistory.FILES_PAGE.toLong
        val List(next) = valuesOf(remembered, "data-app-more-files"): @unchecked
        isOwn(List(next))
        "<li ".r.findAllIn(get(next).text()) should have size Const.ExternalHistory.FILES_PAGE.toLong

        val purge = get(
          s"$sample/dialogs/purge-now?externalFolderId=styleGuideOldDrive" +
            "&entryId=styleGuideEntryOldDriveDeleted&deleted=true&ofLibrary=true").text()
        purge should include("""<form id="purgeNow"""")
        purge should include(s"""hx-put="$sample/purge-now"""")
        plain(purge) should include("Purge Old drive now, deleted on")

        val restore = get(s"$sample/dialogs/restore?externalFolderId=styleGuideOldDrive&ofLibrary=true").text()
        restore should include("""<form id="restoreExternalFolder"""")
        restore should include(s"""hx-put="$sample/restore"""")
        plain(restore) should include("It comes back paused, as it was")

        for (answer <- List(history, held, remembered, purge, restore)) (answer should not).include("external-folders/r/")
    }
  }

  test(
    "The sample External folder history's Purge now and Restore answer as the real ones do, store nothing, and send no event") {

    /**
     * Setup:
     *
     * A logged-in Admin's Library, which has no External folder history, the app with the style guide's routes registered, and
     * the sample's Purge now and Restore confirmed.
     *
     * Assertions:
     *
     * Purge now of Old drive answers the history with one more entry, its own first, and the entry it was asked from open, which
     * offers no Restore any more. The Restore of Old drive is refused, as another External folder has its path: the confirmation
     * comes back with why under its Restore, which keeps the focus. That of Scans 2019 answers the history with its entry first
     * and what came of it, which has the focus: the assets that came back, and the two whose contents other assets have, each
     * with a link to the one that has it.
     *
     * Edge cases:
     *
     * Each answer is retargeted at the confirmation with no success detail, so the page sends no event, which would read the
     * Library's folders into the page's specimen of them. The Library's history is still empty after them.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(DevApp) {
      host =>
        val sample = s"/htmx/style-guide/r/$repoId"
        def put(path: String, fields: (String, String)*) = requests.put(
          s"$host$sample/$path",
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(ujson.Obj.from(fields.map((name, value) => name -> ujson.Str(value)))),
          cookies = testContext.cookies,
          check = false
        )
        def asRefused(answer: requests.Response): String = {
          answer.statusCode shouldBe 200
          answer.headers("hx-retarget") shouldBe Seq("this")
          answer.headers.get(Api.Field.SUCCESS_DETAIL_HEADER.toLowerCase) shouldBe None
          answer.text()
        }
        val step = Const.ExternalHistory.ENTRIES_STEP.toString

        val purged = asRefused(
          put(
            "purge-now",
            "externalFolderId" -> "styleGuideOldDrive",
            "entryId" -> "styleGuideEntryOldDriveDeleted",
            "entries" -> step,
            "shown" -> "styleGuide",
            "deleted" -> "true",
            "ofLibrary" -> "true"
          ))
        valuesOf(purged, "data-app-history-entry").take(2) shouldBe List("styleGuideEntryDone", "styleGuideEntryHeldNow")
        valuesOf(purged, "data-app-history-entry") should have size (Const.ExternalHistory.ENTRIES_STEP + 1).toLong
        plain(purged) should include("The deleted External folder was purged with them")
        valuesOf(purged, "data-app-dialog-autofocus-selector") shouldBe List(
          "#externalHistoryEntry-styleGuideEntryOldDriveDeleted")
        valuesOf(purged, "data-app-confirm-url") should have size 2

        val refused = asRefused(put("restore", "externalFolderId" -> "styleGuideOldDrive", "entries" -> step))
        refused should include("""<form id="restoreExternalFolder"""")
        valuesOf(refused, "data-app-dialog-autofocus-selector") shouldBe List("#restoreExternalFolderBtn")
        plain(divIn(refused, """<div id="restoreExternalFolderRefused" class="error">""")) shouldBe
          "This path is the External folder \"Archive\". Edit or delete the other one first, then restore this one."

        val restored = asRefused(put("restore", "externalFolderId" -> "styleGuideScans", "entries" -> step))
        valuesOf(restored, "data-app-history-entry").head shouldBe "styleGuideEntryDone"
        valuesOf(restored, "data-app-dialog-autofocus-selector") shouldBe List("#externalRestored")
        val outcome = divIn(restored, """<div id="externalRestored"""")
        plain(outcome) should include("Scans 2019 is restored, with 118 assets.")
        plain(outcome) should include("1998/Scan 0007.tif")
        valuesOf(outcome, "href") shouldBe
          List(s"/r/$repoId/asset/styleGuideHolder6", s"/r/$repoId/asset/styleGuideHolder7")

        testApp.service.externalFolder.history(Const.ExternalHistory.ENTRIES_STEP).entries shouldBe Nil
    }
  }

  test("The style guide holds the dialog a move's folder is chosen in, which moves nothing, and no ID is twice on the page") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and the app with the style guide's routes registered, as in dev.
     *
     * Assertions:
     *
     * The page holds the dialog's markup in a template, its tree with Trips open, Archive closed over the folder in it and the
     * Triaged folder Inbox marked as one, under the filter box, which is labelled and empty, a click anywhere in it going to the
     * field, and beside the New folder button, which submits nothing and has an empty row to copy in a template of the dialog's
     * own. Above the box are three Recent destinations, as the dialog's script writes them: a folder by its path, with the folder
     * above it apart, the Triaged folder marked as one, and the root folder. Each submits the ID of a folder of the tree, which
     * the script finds it by. The dialog is as a form answered again: first in Trips is the row of a new folder Lisbon, the one
     * choice checked, its name refused, with the reason under it, and the focus goes to that name. The Destination says it by its
     * path.
     *
     * Edge cases:
     *
     * The form names no route and its submit is stopped, so its action sends nothing. The filter box has no name, as in the
     * dialog itself. The root folder is "/" in the tree and "The root folder" among the Recent destinations. Every ID of the
     * page, the templates' too, is there once.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(DevApp) {
      host =>
        val page = requests.get(s"$host/style-guide/r/$repoId", cookies = testContext.cookies, check = false).text()

        page should include("""<template id="styleGuideMoveToFolderDialog">""")
        val form = """(?s)<form id="moveToFolder".*?</form>""".r.findFirstIn(page).get
        val dialog = shown(form)
        val recents = divIn(dialog, """<div class="recents" role="group"""")
        val tree = divIn(dialog, """<div class="tree"""")
        radiosIn(tree) shouldBe List("root", "archive", "scans", "inbox", "trips", "trips", "iceland", "lisbon")
        valuesOf(dialog, "aria-label") shouldBe
          List(
            "Recent destinations",
            "Filter folders",
            "Folders",
            "Subfolders of Archive",
            "Subfolders of Trips",
            "New folder",
            "New folder name",
            "Take the new folder away"
          )
        valuesOf(dialog, "aria-expanded") shouldBe List("false", "true")
        val List(filterBox) = """<input type="search"[^>]*>""".r.findAllIn(dialog).toList: @unchecked
        for (attribute <- List("name", "value")) withClue(s"[$attribute]: ")(valuesOf(filterBox, attribute) shouldBe Nil)
        (dialog should include).regex(
          s"""<label class="box">\\s*<i [^>]*></i>\\s*\\Q$filterBox\\E\\s*</label>""" +
            """\s*<button type="button" class="action-button small new-folder">""")
        (dialog should include).regex(
          s"""<label>Recent</label>\\s*\\Q$recents\\E\\s*</div>\\s*<div class="filter-row">\\s*<label class="box">""")
        radiosIn(recents) shouldBe List("lisbon", "inbox", "root")
        radiosIn(dialog) shouldBe radiosIn(recents) ++ radiosIn(tree)
        plain(recents) shouldBe "Trips › Lisbon Inbox, Triaged folder The root folder"
        valuesOf(recents, "title") shouldBe List("Trips › Lisbon", "Inbox", "The root folder")
        valuesOf(recents, "data-name") shouldBe List("Lisbon", "Inbox", "The root folder")
        recents should include("""<span class="folders-above">Trips › </span><span class="name" data-name="Lisbon">""")
        recents should include("""<label title="Inbox" data-is-triaged="true"><input """)
        recents.split("data-is-triaged", -1) should have size 2
        (recents should not).include("<i ")
        dialog should include("""<div id="moveToFolder-children-archive" class="children" hidden>""")
        dialog should include("""<div id="moveToFolder-children-trips" class="children">""")
        dialog should include("""<div class="folder" data-folder-id="inbox" data-is-triaged="true">""")
        plain(dialog) should include("Destination Trips › Lisbon Cancel Move")

        val row = """<div class="folder pending""""
        val refused = divIn(divIn(dialog, """<div class="folder" data-folder-id="trips""""), row)
        " checked".r.findAllIn(dialog) should have size 1
        refused should include("""value="trips" checked""")
        refused should include("""<input type="text" name="name" value="Lisbon" class="error"""")
        refused should include("""<div class="error">Folder name already exists at this level</div>""")
        valuesOf(dialog, "data-app-dialog-autofocus-selector") shouldBe List(".pending [type=text]")

        divIn("(?s)<template>(.*?)</template>".r.findFirstMatchIn(form).get.group(1), row) should include("""value="" checked""")

        dialog should include("x-on:submit.prevent=")
        for (live <- List("hx-", "action=", "data-app-success-event"))
          withClue(s"[$live]: ")((dialog should not).include(live))

        val ids = valuesOf(page, "id")
        ids.diff(ids.distinct) shouldBe Nil
    }
  }

  test("The sample dialog renders, and submitting it validates the name without persisting anything") {

    /**
     * Setup:
     *
     * A logged-in user's repository, the app with the style guide's routes registered, and names posted to the sample endpoint.
     *
     * Assertions:
     *
     * The dialog renders its form. A name answers an empty 200; a blank name answers the form with the error, retargeted to
     * replace the submitted one.
     *
     * Edge cases:
     *
     * A name of spaces only is blank.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(DevApp) {
      host =>
        val dialog =
          requests.get(s"$host/htmx/style-guide/r/$repoId/dialogs/sample", cookies = testContext.cookies, check = false)
        dialog.statusCode shouldBe 200
        dialog.text() should include("""id="styleGuideSample"""")

        def post(name: String) = requests.post(
          s"$host/htmx/style-guide/r/$repoId/sample",
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(ujson.Obj("name" -> name)),
          cookies = testContext.cookies,
          check = false
        )

        val named = post("A name")
        named.statusCode shouldBe 200
        named.text() shouldBe ""

        val blank = post("   ")
        blank.statusCode shouldBe 200
        blank.headers("hx-retarget") shouldBe Seq("this")
        blank.text() should include("""id="styleGuideSample"""")
        blank.text() should include("""class="error"""")
    }
  }

  test("The New library sample is the New library dialog in error, and submitting it applies the name rule and creates nothing") {

    /**
     * Setup:
     *
     * A logged-in user's Library, the app with the style guide's routes registered, and names posted to the New library sample.
     *
     * Assertions:
     *
     * The sample renders the New library dialog with "client smith" typed and the taken-name error, posting to the sample's
     * endpoint rather than the create route. A blank and a one-character name answer the dialog with the Library name rule's
     * error under the field, retargeted to replace the submitted form; a valid name answers an empty 200.
     *
     * Edge cases:
     *
     * No submission creates a Library.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()
    val libraries = testApp.service.repository.getAll.size

    withServer(DevApp) {
      host =>
        val dialog =
          requests.get(s"$host/htmx/style-guide/r/$repoId/dialogs/new-library", cookies = testContext.cookies, check = false)
        dialog.statusCode shouldBe 200
        dialog.text() should include("""id="newLibrary"""")
        dialog.text() should include(s"""hx-post="/htmx/style-guide/r/$repoId/new-library"""")
        dialog.text() should include("""value="client  smith"""")
        dialog.text() should include(s"""<div class="error">${Const.Msg.Err.LIBRARY_NAME_TAKEN.format("client smith")}</div>""")

        def post(name: String) = requests.post(
          s"$host/htmx/style-guide/r/$repoId/new-library",
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(ujson.Obj(Api.Field.Library.NAME -> name)),
          cookies = testContext.cookies,
          check = false
        )

        for (
          (name, error) <- List("" -> Const.Msg.Err.LIBRARY_NAME_REQUIRED, "C" -> Const.Msg.Err.LIBRARY_NAME_TOO_SHORT.format(2))
        ) {
          withClue(s"[$name]: ") {
            val refused = post(name)
            refused.statusCode shouldBe 200
            refused.headers("hx-retarget") shouldBe Seq("this")
            refused.text() should include("""id="newLibrary"""")
            refused.text() should include(s"""<div class="error">$error</div>""")
            refused.text() should include(s"""value="$name"""")
          }
        }

        val valid = post("Client Smith")
        valid.statusCode shouldBe 200
        valid.text() shouldBe ""

        testApp.service.repository.getAll.size shouldBe libraries
    }
  }

  test("The style guide page's browser tab title names the page and its Library") {

    /**
     * Setup:
     *
     * A logged-in user with the Library "Smith & Sons", and the app as it is in dev.
     *
     * Assertions:
     *
     * The title is "Style Guide · Smith & Sons · Altitude", the name HTML-escaped and isolated between U+2068 and U+2069.
     */
    val user = testContext.persistUser()
    val repoId = addLibrary("Smith & Sons", user).persistedId
    login()

    withServer(DevApp) {
      host =>
        val page = requests.get(s"$host/style-guide/r/$repoId", cookies = testContext.cookies, check = false)

        page.statusCode shouldBe 200
        page.text() should include("<title>Style Guide · \u2068Smith &amp; Sons\u2069 · Altitude</title>")
    }
  }

  test("The style guide page records its Library as the last active one, and a reload writes nothing") {

    /**
     * Setup:
     *
     * A logged-in user with Libraries A and B, and the app as it is in dev.
     *
     * Assertions:
     *
     * With B recorded, A's style guide page records A, and a reload writes nothing.
     */
    val user = testContext.persistUser()
    val a = addLibrary("Library A", user)
    val b = addLibrary("Library B", user)
    login()

    withServer(DevApp)(host => assertPageRecords(host, user, s"style-guide/r/${a.persistedId}", a, b))
  }
}
