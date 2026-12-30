package altitude.core.controller

import altitude.test.{ TestContext, TestObjectStore }
import altitude.test.Markup.{ divIn, errorsIn, hiddenFieldsOf, plain, valuesOf }
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ be, contain, empty, have, include, not, should, shouldBe }

import scala.util.matching.Regex

import altitude.core.Api
import altitude.core.App
import altitude.core.RequestContext
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.Feature
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.models.Settings
import altitude.core.models.SettingScope
import altitude.core.models.Storage

/**
 * The settings pages: Defaults, Library Features and Library Overrides, an Admin's pages and saves, refused to everyone else;
 * Library Statistics, every member's; User Preferences, every account's own.
 */
@DoNotDiscover class SettingsControllerTests extends ControllerTestCore {

  private def pageUrl(host: String, repoId: String) = s"$host/settings/defaults/r/$repoId"
  private def overridesUrl(host: String, repoId: String) = s"$host/settings/library/r/$repoId"
  private def featuresUrl(host: String, repoId: String) = s"$host/settings/features/r/$repoId"
  private def preferencesUrl(host: String, repoId: String) = s"$host/settings/preferences/r/$repoId"

  private def save(host: String, repoId: String, values: ujson.Obj): requests.Response =
    postJson(s"$host/htmx/settings/r/$repoId", values)

  private def saveOverrides(host: String, repoId: String, values: ujson.Obj): requests.Response =
    postJson(s"$host/htmx/settings/r/$repoId/library", values)

  private def saveFeatures(host: String, repoId: String, values: ujson.Obj): requests.Response =
    postJson(s"$host/htmx/settings/r/$repoId/features", values)

  private def postJson(url: String, values: ujson.Obj): requests.Response =
    requests.post(
      url,
      data = values.toString,
      headers = Map("Content-Type" -> "application/json"),
      cookies = testContext.cookies,
      check = false)

  /** The stored value of a Setting, reloaded from the database */
  private def storedValue(name: String): String = {
    testApp.settings.load()
    testApp.settings.defaults.value(name)
  }

  /** The stored overrides of a Library, reloaded from the database */
  private def storedOverrides(library: Repository): Map[String, String] = {
    testApp.settings.load()
    RequestContext.repository.withValue(Some(library))(testApp.settings.overrides)
  }

  /** The names of the Settings a form has a field for */
  private def fieldsOf(html: String): Set[String] = """id="field-([^"]+)"""".r.findAllMatchIn(html).map(_.group(1)).toSet

  /** The row of the `name` Setting on a form, from its opening tag to its own closing one */
  private def rowOf(html: String, name: String): String = {
    val opening = """<div class="setting"""
    divIn(html.substring(html.lastIndexOf(opening, html.indexOf(s"""id="field-$name""""))), opening)
  }

  /** A regex for the nav's link to a settings page, marked as the page shown when `checked` */
  private def menuLink(path: String, checked: Boolean): String =
    s"""<a href="$path"${if (checked) " aria-checked=\"true\"" else ""}>"""

  /** A regex for the `name` input carrying `value`, whatever attributes sit around and between them */
  private def field(name: String, value: String): String = s"""<input[^>]*name="${name.replace(".", "\\.")}"[^>]*value="$value""""

  test("An Admin opens the Defaults page") {

    /**
     * Setup:
     *
     * An Admin, logged in to a repository.
     *
     * Assertions:
     *
     * The page answers 200 with the form, a Setting's label and its name as a field. The nav's Settings menu links to every
     * settings page, the account's own pages first, then the Library's pages, then the server's, and marks Defaults as the page
     * shown.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)

    withServer(App) {
      host =>
        val response = requests.get(pageUrl(host, repoId), cookies = testContext.cookies, check = false)

        response.statusCode shouldBe 200
        response.text() should include("""id="settingsForm"""")
        response.text() should include("Detector confidence threshold")
        response.text() should include(s"""name="${Settings.FACE_YUNET_CONFIDENCE_THRESHOLD}"""")
        (response.text() should include).regex(menuLink(s"/settings/defaults/r/$repoId", checked = true))
        val menu = divIn(response.text(), """<div id="settingsMenuHost"""")
        """href="([^"]+)"""".r.findAllMatchIn(menu).map(_.group(1)).toList shouldBe List(
          s"/settings/preferences/r/$repoId",
          s"/settings/user-history/r/$repoId",
          s"/custom-fields/r/$repoId",
          s"/settings/features/r/$repoId",
          s"/settings/library/r/$repoId",
          s"/settings/statistics/r/$repoId",
          s"/settings/library-history/r/$repoId",
          s"/settings/defaults/r/$repoId",
          s"/settings/libraries/r/$repoId",
          s"/settings/backup/r/$repoId"
        )
    }
  }

  test("Settings Defaults returns 403 without a redirect for Users and Guests") {

    /**
     * Setup:
     *
     * A User, then a Guest, each logged in to a repository it holds a grant in.
     *
     * Assertions:
     *
     * The page answers 403 as plain text to a browser and as JSON to a JSON request, and the save is refused too. The nav's
     * Settings menu links to User Preferences, and to none of Defaults, Library Features and Library Overrides.
     */
    for (accountType <- List(AccountType.User, AccountType.Guest)) {
      testContext = new TestContext(testApp)
      val repoId = loginAs(accountType, Permissions.none)

      withServer(App) {
        host =>
          val page = requests.get(pageUrl(host, repoId), cookies = testContext.cookies, check = false, maxRedirects = 0)
          page.statusCode shouldBe 403
          page.headers("content-type").head should include("text/plain")

          val api = requests.get(
            pageUrl(host, repoId),
            headers = Map("Accept" -> "application/json"),
            cookies = testContext.cookies,
            check = false,
            maxRedirects = 0)
          api.statusCode shouldBe 403
          api.headers("content-type").head should include("application/json")
          ujson.read(api.text())("error").str shouldBe "Admin only"

          val saved = save(host, repoId, ujson.Obj(Settings.FACE_YUNET_CONFIDENCE_THRESHOLD -> "0.9"))
          saved.statusCode shouldBe 403
          storedValue(Settings.FACE_YUNET_CONFIDENCE_THRESHOLD) shouldBe "0.85"

          val mainPage = requests.get(s"$host/r/$repoId", cookies = testContext.cookies, check = false)
          mainPage.statusCode shouldBe 200
          (mainPage.text() should not).include(s"""href="/settings/defaults/r/$repoId"""")
          (mainPage.text() should not).include(s"""href="/settings/library/r/$repoId"""")
          (mainPage.text() should not).include(s"""href="/settings/features/r/$repoId"""")
          (mainPage.text() should include).regex(menuLink(s"/settings/preferences/r/$repoId", checked = false))
      }
    }
  }

  test("An Admin sees every Library with its asset count and size, and only an Admin gets the Library menu's link there") {

    /**
     * Setup:
     *
     * An Admin logged in to a Library with 1,234 bytes of sorted PNG and a triaged asset of 100 bytes, and a second, empty
     * Library. Then a User with every Permission in a Library of its own.
     *
     * Assertions:
     *
     * The page has a row for each Library, with both assets and their size in the first one's. The Admin's Library menu links to
     * the page, the User's does not, and the page answers the User 403.
     */
    def linksOf(html: String): List[String] = valuesOf(divIn(html, """<div id="libraryMenuHost""""), "href")
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    testContext.insertAsset(testContext.makeAsset().copy(sizeBytes = 1234))
    testContext.insertAsset(testContext.makeAsset(isTriaged = true).copy(sizeBytes = 100))
    val names = testContext.repository.name :: addLibrary("Empty <one>", testContext.user).name :: Nil

    withServer(App) {
      host =>
        val pagePath = s"/settings/libraries/r/$repoId"
        val page = requests.get(s"$host$pagePath", cookies = testContext.cookies).text()
        val rows = """(?s)<tr>.*?</tr>""".r.findAllIn(page.substring(page.indexOf("<tbody>"))).toList
        def numbersOf(name: String): List[String] =
          """<td class="number">(.*?)</td>""".r.findAllMatchIn(rows.find(plain(_).startsWith(name)).get).map(_.group(1)).toList
        rows should have size 2
        names.map(numbersOf) shouldBe List(List("2", "1.3 KB"), List("0", "0 B"))
        linksOf(page) should contain(pagePath)
    }

    testContext = new TestContext(testApp)
    val ownId = loginAs(AccountType.User, Permissions.all)
    withServer(App) {
      host =>
        val pagePath = s"/settings/libraries/r/$ownId"
        linksOf(requests.get(s"$host/r/$ownId", cookies = testContext.cookies).text()) should not contain pagePath
        requests.get(s"$host$pagePath", cookies = testContext.cookies, check = false).statusCode shouldBe 403
    }
  }

  test("Members can open the Library statistics, and Guests get no link to them") {

    /**
     * Setup:
     *
     * A User with no Permission, then a Guest, each logged in to a Library of its own with 1,234 bytes of sorted PNG and a
     * triaged asset of 100 bytes.
     *
     * Assertions:
     *
     * The User's page answers 200 with the size of the sorted asset and of both, and the nav's Settings menu marks it as the page
     * shown. It loads the script by which the nav's dialogs post JSON. The breakdowns, which the page reads by themselves, name
     * the MIME type and add both assets up. The Guest's nav has no link to the page.
     */
    for (accountType <- List(AccountType.User, AccountType.Guest)) {
      testContext = new TestContext(testApp)
      val repoId = loginAs(accountType, Permissions.none)
      testContext.insertAsset(testContext.makeAsset().copy(sizeBytes = 1234))
      testContext.insertAsset(testContext.makeAsset(isTriaged = true).copy(sizeBytes = 100))

      withServer(App) {
        host =>
          def get(path: String): String =
            requests.get(s"$host$path", cookies = testContext.cookies).text()

          val pagePath = s"/settings/statistics/r/$repoId"
          if (accountType == AccountType.Guest) (get(s"/r/$repoId") should not).include(pagePath)
          else {
            val breakdownPath = s"/htmx/statistics/r/$repoId/breakdown"
            val page = get(pagePath)
            (page should include).regex(menuLink(pagePath, checked = true))
            page should include("/static/js/lib/json-enc.js")
            page should include(s"""hx-get="$breakdownPath"""")
            plain(page) should include("1.2 KB")
            plain(page) should include("1.3 KB")

            val breakdown = plain(get(breakdownPath))
            breakdown should include("image/png")
            breakdown should include("1.3 KB")
          }
      }
    }
  }

  test("Every account can open its User Preferences page and see its keyboard shortcuts") {

    /**
     * Setup:
     *
     * An Admin, then a User, then a Guest, each logged in to a repository.
     *
     * Assertions:
     *
     * The page answers 200 with its Keyboard shortcuts tab and the shortcuts table, and the nav's Settings menu marks User
     * Preferences as the page shown. The "+" that joins two keys, or a key and a mouse gesture, is marked to be spaced.
     */
    for (accountType <- List(AccountType.Admin, AccountType.User, AccountType.Guest)) {
      testContext = new TestContext(testApp)
      val repoId = loginAs(accountType, if (accountType == AccountType.Admin) Permissions.all else Permissions.none)

      withServer(App) {
        host =>
          val page = requests.get(preferencesUrl(host, repoId), cookies = testContext.cookies, check = false)
          page.statusCode shouldBe 200
          page.text() should include("Keyboard shortcuts")
          page.text() should include("""<kbd>Ctrl/Cmd</kbd><span class="key-plus">+</span><kbd>A</kbd>""")
          page.text() should include("""<kbd>Shift</kbd><span class="key-plus">+</span>click""")
          (page.text() should include).regex(menuLink(s"/settings/preferences/r/$repoId", checked = true))
      }
    }
  }

  test("User Preferences redirects to the login page without a session") {

    /**
     * Setup:
     *
     * A repository, and no login.
     *
     * Assertions:
     *
     * The login requirement answers first, with the redirect every page gets, not the Admin check's 403.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId

    withServer(App) {
      host =>
        val response = requests.get(pageUrl(host, repoId), check = false, maxRedirects = 0)
        response.statusCode shouldBe 302
        response.headers("location").head should include("/login")
    }
  }

  test("An invalid save re-renders the form in place with the error beside its field and writes nothing") {

    /**
     * Setup:
     *
     * An Admin saves a detector threshold above its bound and a smallest face larger than the detection box.
     *
     * Assertions:
     *
     * The answer is a validation replacement of the form with both errors beside their fields, which keep the submitted values;
     * no row changed.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)

    withServer(App) {
      host =>
        val response = save(
          host,
          repoId,
          ujson.Obj(
            Settings.FACE_YUNET_CONFIDENCE_THRESHOLD -> "7",
            Settings.FACE_DETECTION_MIN_FACE_SIZE -> "5000"
          ))

        response.statusCode shouldBe 200
        response.headers("hx-retarget") shouldBe Seq("this")
        response.headers("hx-reswap") shouldBe Seq("outerHTML settle:0")
        response.text() should include("Must be at most 1")
        response.text() should include("Must be at least the Smallest face value.")
        (response.text() should include).regex(field(Settings.FACE_YUNET_CONFIDENCE_THRESHOLD, "7"))
        (response.text() should include).regex(field(Settings.FACE_DETECTION_MIN_FACE_SIZE, "5000"))

        storedValue(Settings.FACE_YUNET_CONFIDENCE_THRESHOLD) shouldBe "0.85"
        storedValue(Settings.FACE_DETECTION_MIN_FACE_SIZE) shouldBe "50"
        storedValue(Settings.FACE_DETECTION_BOUNDING_BOX_SIZE) shouldBe "1280"
    }
  }

  test("A successful save writes the settings, re-renders the form and emits the success event") {

    /**
     * Setup:
     *
     * An Admin saves a new detector threshold, turns the place-name search on and leaves everything else as it is.
     *
     * Assertions:
     *
     * The answer is the form itself, not retargeted, carrying the success event and the saved values, which the rows hold. A
     * Setting not submitted keeps its value; a flag that the form showed unchecked is saved as false.
     *
     * Edge cases:
     *
     * A request that leaves out a flag which it does not say that it showed as on changes no flag: not one that names none, and
     * not one of a page that was opened while the flag was off. Turning Triage off so could not be undone.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)

    withServer(App) {
      host =>
        val response = save(
          host,
          repoId,
          ujson.Obj(
            Settings.FACE_YUNET_CONFIDENCE_THRESHOLD -> "0.9",
            Settings.MAP_GEOCODER_ENABLED -> "true"
          ))

        response.statusCode shouldBe 200
        response.headers.contains("hx-retarget") shouldBe false
        response.text() should include("""id="settingsForm"""")
        response.text() should include("""data-app-success-event="SETTINGS_SAVED_EVENT"""")
        (response.text() should include).regex(field(Settings.FACE_YUNET_CONFIDENCE_THRESHOLD, "0.9"))

        storedValue(Settings.FACE_YUNET_CONFIDENCE_THRESHOLD) shouldBe "0.9"
        storedValue(Settings.MAP_GEOCODER_ENABLED) shouldBe "true"
        storedValue(Settings.FACE_DETECTION_MIN_FACE_SIZE) shouldBe "50"

        save(host, repoId, ujson.Obj(Settings.FACE_YUNET_CONFIDENCE_THRESHOLD -> "0.9")).statusCode shouldBe 200
        storedValue(Settings.MAP_GEOCODER_ENABLED) shouldBe "true"
        storedValue(Feature.Albums.setting) shouldBe "true"

        // A form with the flag unchecked submits no value for it, and says that it showed it as on
        val shownAsOn = hiddenFieldsOf(response.text()).toMap.apply(Api.Field.FLAGS_SHOWN)
        shownAsOn.split(",").toSet shouldBe Feature.values.map(_.setting).toSet + Settings.MAP_GEOCODER_ENABLED
        val unchecked = Feature.values.map(_.setting -> ujson.Str("true")) :+ (Api.Field.FLAGS_SHOWN -> ujson.Str(shownAsOn))
        save(host, repoId, ujson.Obj.from(unchecked)).statusCode shouldBe 200
        storedValue(Settings.MAP_GEOCODER_ENABLED) shouldBe "false"
        storedValue(Feature.Albums.setting) shouldBe "true"

        // A page from when Albums was off, saved once it is on again by somebody else
        val stale = Feature.values.filter(_ != Feature.Albums)
        save(
          host,
          repoId,
          ujson.Obj.from(stale.map(_.setting -> ujson.Str("true")).toList :+ flagsShown(stale*))).statusCode shouldBe 200
        storedValue(Feature.Albums.setting) shouldBe "true"
    }
  }

  test("The Triage switch says how many assets a save would sort, and the save sorts as many") {

    /**
     * Setup:
     *
     * A Library with two assets in Triage, one hidden by the other in a Stack, and one recycled from it, and one with an asset in
     * Triage and an override that keeps Triage on. An Admin opens Library Features in the first, then Defaults, before and after
     * that one asset comes to follow them too.
     *
     * Assertions:
     *
     * Library Features says that two would leave Triage, and the save that turns it off sorts these two. The form it answers with
     * says nothing more of it. Defaults counts the Libraries that follow them alone, so its number falls by two with the first
     * Library's override and rises by one as the other loses its own.
     *
     * Edge cases:
     *
     * Where the sort of a save failed, the form still says what is in Triage, and the next save sorts it, whatever it changes.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val library = testContext.repository
    val other = testContext.persistRepository()
    def inTriage(of: Repository, count: Int): List[Asset] =
      RequestContext.repository.withValue(Some(of)) {
        List.fill(count)(testContext.insertAsset(testContext.makeAsset(repository = Some(of), isTriaged = true)))
      }
    val mine = inTriage(library, 3)
    RequestContext.repository.withValue(Some(library)) {
      testApp.service.library.recycleAssets(Set(mine.last.persistedId)): Unit
      testApp.service.stack.stack(mine.take(2).map(_.persistedId)): Unit
    }
    inTriage(other, 1): Unit

    withServer(App) {
      host =>
        def overriding(of: Repository, value: Option[String]): Unit = {
          testApp.txManager.withTransaction {
            RequestContext.repository.withValue(Some(of)) {
              value match {
                case Some(set) => testApp.DAO.settingOverride.setValues(Map(Feature.Triage.setting -> set))
                case None => testApp.DAO.settingOverride.deleteByNames(Set(Feature.Triage.setting))
              }
            }
          }
          App.altitude.settings.load()
        }
        def counted(url: String): Option[Int] =
          """data-app-leaves-triage="(\d+)"""".r
            .findFirstMatchIn(requests.get(url, cookies = testContext.cookies).text())
            .map(_.group(1).toInt)

        overriding(other, Some("true"))
        counted(featuresUrl(host, repoId)) shouldBe Some(2)
        val following = counted(pageUrl(host, repoId)).get

        val saved = saveFeatures(host, repoId, ujson.Obj(Feature.Triage.setting -> "false"))
        saved.statusCode shouldBe 200
        (saved.text() should not).include("data-app-leaves-triage")
        RequestContext.repository.withValue(Some(library)) {
          mine.map(asset => (testApp.service.asset.getById(asset.persistedId): Asset).isTriaged) shouldBe List.fill(3)(false)
          testApp.service.stats.getStats.getSortedAssetCount shouldBe 2
        }

        counted(pageUrl(host, repoId)).getOrElse(0) shouldBe following - 2
        overriding(other, None)
        counted(pageUrl(host, repoId)) shouldBe Some(following - 1)

        // As where the sort of a save had failed: Triage is off and holds an asset, which the next save sorts
        overriding(library, None)
        val left = inTriage(library, 1).head
        overriding(library, Some("false"))
        counted(featuresUrl(host, repoId)) shouldBe Some(1)
        saveOverrides(host, repoId, ujson.Obj(Settings.FACE_DETECTION_MIN_FACE_SIZE -> "60")).statusCode shouldBe 200
        counted(featuresUrl(host, repoId)) shouldBe None
        RequestContext.repository.withValue(Some(library)) {
          (testApp.service.asset.getById(left.persistedId): Asset).isTriaged shouldBe false
        }
    }
  }

  test("Settings save JSON booleans and numbers as text and reject other JSON types") {

    /**
     * Setup:
     *
     * An Admin saves a JSON boolean and a JSON number, then a JSON array.
     *
     * Assertions:
     *
     * The boolean and the number are stored as text. The array is refused as a validation replacement, and nothing is written.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)

    withServer(App) {
      host =>
        val typed =
          save(host, repoId, ujson.Obj(Settings.MAP_GEOCODER_ENABLED -> true, Settings.FACE_RECOGNITION_MATCH_COUNT -> 7))
        typed.statusCode shouldBe 200
        typed.headers.contains("hx-retarget") shouldBe false
        storedValue(Settings.MAP_GEOCODER_ENABLED) shouldBe "true"
        storedValue(Settings.FACE_RECOGNITION_MATCH_COUNT) shouldBe "7"

        val refused = save(host, repoId, ujson.Obj(Settings.FACE_RECOGNITION_MATCH_COUNT -> ujson.Arr(1)))
        refused.statusCode shouldBe 200
        refused.headers("hx-retarget") shouldBe Seq("this")
        refused.text() should include("Incorrect value type")
        storedValue(Settings.FACE_RECOGNITION_MATCH_COUNT) shouldBe "7"
    }
  }

  test("The Search section shows the Describe match threshold as 0.00009 and saves a small probability in plain notation") {

    /**
     * Setup:
     *
     * An Admin's page, then three saves of the Describe match threshold, whose default 0.00009 a JVM prints as 9.0E-5: the
     * default as text, a smaller value as a JSON number, and a value with an exponent.
     *
     * Assertions:
     *
     * The Search section lists the threshold, the result limit and the weaker matches ratio, and the threshold's field, Reset
     * default and help show 0.00009. Saving the default back leaves the field and the row at 0.00009. The JSON number is stored
     * and shown as 0.00002.
     *
     * Edge cases:
     *
     * The value with an exponent is refused as not a plain decimal, rather than as not a number, and nothing is written.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val threshold = Settings.SEARCH_DESCRIBE_MIN_PROBABILITY

    withServer(App) {
      host =>
        val page = requests.get(pageUrl(host, repoId), cookies = testContext.cookies, check = false).text()
        page should include("<h2>Search</h2>")
        page should include("Describe match threshold")
        page should include("Describe result limit")
        page should include("Describe weaker matches")
        (page should include).regex(field(threshold, "0\\.00009"))
        (page should include).regex(field(Settings.SEARCH_DESCRIBE_MAX_RESULTS, "15000"))
        page should include("""data-setting-default="0.00009"""")
        page should include("Default: 0.00009")
        (page should not).include("E-5")

        val unchanged = save(host, repoId, ujson.Obj(threshold -> "0.00009"))
        unchanged.statusCode shouldBe 200
        unchanged.headers.contains("hx-retarget") shouldBe false
        (unchanged.text() should include).regex(field(threshold, "0\\.00009"))
        storedValue(threshold) shouldBe "0.00009"

        val typed = save(host, repoId, ujson.Obj(threshold -> 0.00002))
        typed.statusCode shouldBe 200
        typed.headers.contains("hx-retarget") shouldBe false
        (typed.text() should include).regex(field(threshold, "0\\.00002"))
        (typed.text() should not).include("E-5")
        storedValue(threshold) shouldBe "0.00002"
        testApp.settings.defaults.libraryWith(Map.empty).searchDescribeMinProbability shouldBe 0.00002

        val refused = save(host, repoId, ujson.Obj(threshold -> "3e-5"))
        refused.statusCode shouldBe 200
        refused.headers("hx-retarget") shouldBe Seq("this")
        refused.text() should include("Use decimal notation, such as 0.001.")
        (refused.text() should not).include("Must be a number")
        storedValue(threshold) shouldBe "0.00002"
    }
  }

  test("Changing a Restart setting shows both the saved and running values") {

    /**
     * Setup:
     *
     * An Admin saves an import parallelism of 3 while the server runs with the seed, 0.
     *
     * Assertions:
     *
     * The re-rendered form carries the notice with both values; saving the running value back removes it.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)

    withServer(App) {
      host =>
        val response = save(host, repoId, ujson.Obj(Settings.IMPORT_PARALLELISM -> "3"))

        response.statusCode shouldBe 200
        response.text() should include("3 after restart · 0 now")

        (save(host, repoId, ujson.Obj(Settings.IMPORT_PARALLELISM -> "0")).text() should not).include("after restart ·")
    }
  }

  test("The import parallelism field explains the running value on the page and after a save") {

    /**
     * Setup:
     *
     * An Admin's page, then a save of another import parallelism, while the server runs with the seed, 0.
     *
     * Assertions:
     *
     * The page carries the running line as the form's only note. A save's answer keeps it, since the saved value runs only from
     * the next start, between the restart notice and the field's help.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)

    withServer(App) {
      host =>
        val note = s"""<div class="note">Running ${App.altitude.importParallelismResolution.summary}</div>"""

        val page = requests.get(pageUrl(host, repoId), cookies = testContext.cookies, check = false).text()
        page should include(note)
        "class=\"note\"".r.findAllIn(page).size shouldBe 1

        val saved = save(host, repoId, ujson.Obj(Settings.IMPORT_PARALLELISM -> "3")).text()
        val notice = saved.indexOf("3 after restart · 0 now")
        notice should be > -1
        saved.indexOf(note) should be > notice
        (saved should include).regex(Regex.quote(note) + """\s*<div class="help">""")
    }
  }

  test("The PostgreSQL-only Settings are not rendered on SQLite") {

    /**
     * Setup:
     *
     * An Admin's page, on the controller tests' SQLite instance.
     *
     * Assertions:
     *
     * Neither PostgreSQL-only Setting is on the page; an Operations Setting of both engines is.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)

    withServer(App) {
      host =>
        val response = requests.get(pageUrl(host, repoId), cookies = testContext.cookies, check = false)

        response.statusCode shouldBe 200
        (response.text() should not).include(Settings.FACE_RECOGNITION_HNSW_EF_SEARCH)
        (response.text() should not).include(Settings.DB_POSTGRES_READ_STATEMENT_TIMEOUT)
        response.text() should include(Settings.PIPELINE_SHUTDOWN_TIMEOUT)
    }
  }

  test("Library Overrides shows an Admin the Library's name and current settings for its database engine") {

    /**
     * Setup:
     *
     * An Admin's Library. Defaults has Sequence DINOv2 similarity at 0.78 and Sequence SigLIP 2 similarity at 0.85, both changed
     * from their seeds, and the Library overrides the first with 0.72.
     *
     * Assertions:
     *
     * The page answers 200 under the heading "Library Overrides · <the Library's name>", and the nav's Settings menu marks it as
     * the page shown. It has a field for each Library setting of this engine but the Features, and for no Map or Operations
     * Setting. The overridden Setting shows its override, the "Overridden" badge and the chip "Default: 0.78"; the other shows
     * its Default with neither.
     *
     * Edge cases:
     *
     * The Default the page shows is the value saved on Defaults, not the seed.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val dinov2 = Settings.SEQUENCE_DINOV2_MIN_SIMILARITY
    val siglip2 = Settings.SEQUENCE_SIGLIP2_MIN_SIMILARITY
    App.altitude.settings.save(Map(dinov2 -> "0.78", siglip2 -> "0.85"))
    App.altitude.settings.saveOverrides(Map(dinov2 -> Some("0.72")))

    withServer(App) {
      host =>
        val response = requests.get(overridesUrl(host, repoId), cookies = testContext.cookies, check = false)
        response.statusCode shouldBe 200
        val page = response.text()

        plain(page) should include(s"Library Overrides · ${testContext.repository.name}")
        (page should include).regex(menuLink(s"/settings/library/r/$repoId", checked = true))
        fieldsOf(page) shouldBe Settings.all
          .filter(s => s.scope == SettingScope.Library && s.engine.forall(_ == App.altitude.dataSourceType))
          .map(_.name)
          .toSet -- Feature.values.map(_.setting)

        // Each Setting, the value its field shows, and the chip it carries when overridden
        for ((name, shown, chip) <- List((dinov2, "0.72", Some("Default: 0.78")), (siglip2, "0.85", None)))
          withClue(s"[$name]: ") {
            val row = rowOf(page, name)
            (row should include).regex(field(name, shown))
            plain(row).contains("Overridden") shouldBe chip.isDefined
            chip match {
              case Some(text) => plain(row) should include(text)
              case None => (plain(row) should not).include("Default:")
            }
          }
    }
  }

  test("Library Features shows and saves the Features of its Library alone") {

    /**
     * Setup:
     *
     * An Admin and two Libraries, the second with Sequence DINOv2 similarity overridden. Through the second Library's form, the
     * Admin turns Albums off, sending a similarity along with it, then sends Albums as null, as for a Feature back at its
     * Default.
     *
     * Assertions:
     *
     * The page answers 200 with the second Library's name, a field for each Feature and no other, and the nav's Settings menu
     * marks it as the page shown. Each save answers the same form, the box as saved, with neither an "Overridden" badge nor a
     * reset button. The first stores the override for the second Library alone, and the second removes it.
     *
     * Edge cases:
     *
     * Library Overrides counts its own overrides alone, and a save of either page leaves out what the other one shows.
     */
    loginAs(AccountType.Admin, Permissions.all)
    val first = testContext.repository
    val second = testContext.persistRepository()
    val repoId = second.persistedId
    val albums = Feature.Albums.setting
    val dinov2 = Settings.SEQUENCE_DINOV2_MIN_SIMILARITY
    RequestContext.repository.withValue(Some(second))(App.altitude.settings.saveOverrides(Map(dinov2 -> Some("0.72"))))

    withServer(App) {
      host =>
        def get(url: String): String = requests.get(url, cookies = testContext.cookies).text()
        val page = get(featuresUrl(host, repoId))
        plain(page) should include(s"Library Features · ${second.name}")
        fieldsOf(page) shouldBe Feature.values.map(_.setting).toSet
        (page should include).regex(menuLink(s"/settings/features/r/$repoId", checked = true))

        // Each value sent, and whether Albums is then on
        for ((sent, isOn) <- List(ujson.Str("false") -> false, ujson.Null -> true))
          withClue(s"[$sent]: ") {
            val response = saveFeatures(host, repoId, ujson.Obj(albums -> sent, dinov2 -> "0.75"))
            response.statusCode shouldBe 200
            response.headers.contains("hx-retarget") shouldBe false
            fieldsOf(response.text()) shouldBe Feature.values.map(_.setting).toSet
            val row = rowOf(response.text(), albums)
            """<input[^>]*\schecked""".r.findFirstIn(row).isDefined shouldBe isOn
            (row should not).include("data-app-reset-setting")
            (plain(row) should not).include("Overridden")

            storedOverrides(second) shouldBe Map(dinov2 -> "0.72") ++ Option.unless(isOn)(albums -> "false")
            storedOverrides(first) shouldBe empty
            plain(get(overridesUrl(host, repoId))) should include("Show only overridden (1)")
          }

        saveOverrides(host, repoId, ujson.Obj(albums -> "false")).statusCode shouldBe 200
        storedOverrides(second) shouldBe Map(dinov2 -> "0.72")
    }
  }

  test("Library Overrides names the Library's own Storage") {

    /**
     * Setup:
     *
     * An Admin and three Libraries: one on This server, one on the server's Object store, and one on an Object store that the
     * config does not have.
     *
     * Assertions:
     *
     * Each Library's page answers 200 and names the Storage of that Library.
     */
    val onThisServer = loginAs(AccountType.Admin, Permissions.all)
    val onObjectStore = testContext.keepOnObjectStore(testContext.persistRepository(), isMarked = false).persistedId
    val gone = Storage.OnObjectStore("Old archive")
    val onGoneObjectStore = testContext
      .setStorage(testContext.persistRepository(), gone.fileStoreType, ujson.write(gone.fileStoreConfig))
      .persistedId
    App.altitude.clearState()

    withServer(App) {
      host =>
        for (
          (repoId, storage) <- List(
            onThisServer -> Storage.ThisServer.name,
            onObjectStore -> TestObjectStore.NAME,
            onGoneObjectStore -> gone.name)
        )
          withClue(s"[$storage]: ") {
            val page = requests.get(overridesUrl(host, repoId), cookies = testContext.cookies, check = false)
            page.statusCode shouldBe 200
            plain(page.text()) should include(s"Storage: $storage")
          }
    }
  }

  test("Saving Library Overrides affects only the requested Library and removes overrides that match the defaults") {

    /**
     * Setup:
     *
     * An Admin and two Libraries. Through the second Library's form, the Admin saves Sequence DINOv2 similarity as 0.72, then as
     * its Default, 0.80.
     *
     * Assertions:
     *
     * Each answer is the second Library's form, not retargeted and carrying the success event, its field at the saved value, with
     * the "Overridden" badge after the first save and without it after the second. The first save stores the override for the
     * second Library alone, the first Library and Defaults keeping 0.80; the second save removes it.
     */
    loginAs(AccountType.Admin, Permissions.all)
    val first = testContext.repository
    val second = testContext.persistRepository()
    val dinov2 = Settings.SEQUENCE_DINOV2_MIN_SIMILARITY

    withServer(App) {
      host =>
        // Each value saved, and the second Library's overrides it leaves
        for ((sent, stored) <- List("0.72" -> Map(dinov2 -> "0.72"), "0.80" -> Map.empty[String, String]))
          withClue(s"[$sent]: ") {
            val response = saveOverrides(host, second.persistedId, ujson.Obj(dinov2 -> sent))
            response.statusCode shouldBe 200
            response.headers.contains("hx-retarget") shouldBe false
            val form = response.text()
            form should include("""data-app-success-event="SETTINGS_SAVED_EVENT"""")
            plain(form) should include(s"Library Overrides · ${second.name}")
            (rowOf(form, dinov2) should include).regex(field(dinov2, sent))
            plain(rowOf(form, dinov2)).contains("Overridden") shouldBe stored.nonEmpty

            storedOverrides(second) shouldBe stored
            storedOverrides(first) shouldBe empty
            storedValue(dinov2) shouldBe "0.80"
          }
    }
  }

  test("An invalid save on Library Overrides re-renders the form with the error under its field and writes nothing") {

    /**
     * Setup:
     *
     * An Admin's Library overrides Smallest face with 100. The Admin saves Sequence DINOv2 similarity as 0.72 and Detection box
     * size as 80.
     *
     * Assertions:
     *
     * The replacement form shows the minimum-size error under Detection box size and keeps the submitted value of 80. The
     * Library's only saved override is still Smallest face.
     *
     * Edge cases:
     *
     * The rule is judged on the Library's values: against the Default Smallest face, 50, the box size would pass.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val box = Settings.FACE_DETECTION_BOUNDING_BOX_SIZE
    val smallest = Settings.FACE_DETECTION_MIN_FACE_SIZE
    App.altitude.settings.saveOverrides(Map(smallest -> Some("100")))

    withServer(App) {
      host =>
        val response = saveOverrides(host, repoId, ujson.Obj(box -> "80", Settings.SEQUENCE_DINOV2_MIN_SIMILARITY -> "0.72"))

        response.statusCode shouldBe 200
        response.headers("hx-retarget") shouldBe Seq("this")
        response.headers("hx-reswap") shouldBe Seq("outerHTML settle:0")
        val row = rowOf(response.text(), box)
        errorsIn(row) shouldBe List("Must be at least the Smallest face value.")
        (row should include).regex(field(box, "80"))

        storedOverrides(testContext.repository) shouldBe Map(smallest -> "100")
    }
  }

  test("Saving a null Library override uses the current default") {

    /**
     * Setup:
     *
     * An Admin's Library overrides Sequence DINOv2 similarity with 0.72, and the Default then changes from 0.80 to 0.85, as from
     * another tab once the page is open. The Admin sends the Setting as null, as Revert to default does: first beside an invalid
     * Cosine distance threshold, then alone.
     *
     * Assertions:
     *
     * The first save is refused: the form comes back as a validation replacement, the field at the Default as it is now, 0.85,
     * and the override kept, with its "Overridden" badge. The second answers the form, the field at 0.85 with no badge, and
     * deletes the override, so the Library follows the Default.
     *
     * Edge cases:
     *
     * The Default followed is the one at the save, not the 0.80 the page showed.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val dinov2 = Settings.SEQUENCE_DINOV2_MIN_SIMILARITY
    App.altitude.settings.saveOverrides(Map(dinov2 -> Some("0.72")))
    App.altitude.settings.save(Map(dinov2 -> "0.85"))
    val invalid = ujson.Obj(dinov2 -> ujson.Null, Settings.FACE_RECOGNITION_COSINE_DISTANCE_THRESHOLD -> "abc")

    withServer(App) {
      host =>
        // Each body sent, whether it is refused, and the Library's overrides it leaves
        for (
          (sent, refused, stored) <- List(
            (invalid, true, Map(dinov2 -> "0.72")),
            (ujson.Obj(dinov2 -> ujson.Null), false, Map.empty[String, String]))
        )
          withClue(s"$sent: ") {
            val response = saveOverrides(host, repoId, sent)
            response.statusCode shouldBe 200
            response.headers.contains("hx-retarget") shouldBe refused
            val row = rowOf(response.text(), dinov2)
            (row should include).regex(field(dinov2, "0.85"))
            plain(row).contains("Overridden") shouldBe refused

            storedOverrides(testContext.repository) shouldBe stored
          }
    }
  }
}
