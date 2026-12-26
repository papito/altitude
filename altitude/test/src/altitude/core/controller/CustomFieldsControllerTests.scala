package altitude.core.controller

import altitude.test.Markup
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.AccountType
import altitude.core.models.CustomField
import altitude.core.models.CustomFieldType
import altitude.core.models.Permission
import altitude.core.models.Permissions

/** The Custom fields page: its list, and the dialogs that add, edit and delete a field */
@DoNotDiscover class CustomFieldsControllerTests extends ControllerTestCore {

  private val F = Api.Field.CustomField

  private def fields = testApp.service.customField

  private def request(method: String, url: String, body: Map[String, String] = Map.empty): requests.Response =
    requests.send(method)(
      url,
      // Identity, because the client cannot read a compressed empty body
      headers = Map("Content-Type" -> "application/json", "Accept-Encoding" -> "identity"),
      data = if (method == "GET") "" else ujson.write(body),
      cookies = testContext.cookies,
      check = false,
      maxRedirects = 0
    )

  private def messageOf(response: requests.Response): String =
    ujson.read(response.headers("app-success-detail").head)("message").str

  /** The rows of the form's Presets as its script reads them, each with the reason that it was refused for, if any */
  private def rowsOf(html: String): List[ujson.Obj] =
    """(?s)<li data-app-preset="([^"]*)" data-app-value-in-use="([^"]*)" data-app-confirmed="(\d+)"([^>]*)>(.*?)</li>""".r
      .findAllMatchIn(Markup.shown(html))
      .map {
        row =>
          ujson.Obj(
            F.PRESET_ID -> row.group(1),
            F.VALUE_IN_USE -> row.group(2),
            F.TEXT -> Markup.valuesOf(Markup.textFieldIn(row.group(5)), "value").head,
            F.IS_DELETED -> row.group(4).contains("data-app-deleted"),
            F.CONFIRMED -> row.group(3).toInt,
            "errors" -> Markup.errorsIn(row.group(5))
          )
      }
      .toList

  private def textsIn(html: String): List[String] = rowsOf(html).map(_(F.TEXT).str)

  private def errorsOf(html: String): List[List[String]] = rowsOf(html).map(_("errors").arr.map(_.str).toList)

  /** The body that the form would send unedited, except for the fields in `changed` and what `change` does to each row */
  private def bodyOf(html: String, changed: (String, String)*)(change: ujson.Obj => Unit): Map[String, String] = {
    val state = ujson.read(Markup.valuesOf(html, "data-app-custom-field").head)
    val rows = rowsOf(html)
    rows.foreach(change)
    Markup.hiddenFieldsOf(html).toMap ++ Map(
      F.NAME -> Markup.valuesOf(Markup.textFieldIn(html), "value").head,
      F.IS_MULTIPLE -> state(F.IS_MULTIPLE).bool.toString,
      F.HAS_PRESETS -> state(F.HAS_PRESETS).bool.toString,
      F.PRESETS -> ujson.write(rows),
      F.CONFIRMED_UNUSED -> state(F.CONFIRMED_UNUSED).num.toInt.toString
    ) ++ changed
  }

  private def presetsOf(field: CustomField): List[String] = testContext.getPresets(field.persistedId).map(_.value.plain)

  test("A Custom field is added, edited and deleted on its page, and a refused form keeps what was typed") {

    /**
     * Setup:
     *
     * A User holding Manage metadata alone, and a Library with no field and two assets.
     *
     * Assertions:
     *
     * An add answers the message of its success, and the list then shows the field with its Presets. The edit's form opens with
     * what is stored, and its save changes the name and a Preset. The delete's dialog names the number of assets with a value,
     * and the delete takes the field.
     *
     * Edge cases:
     *
     * A form that is refused comes back with the name and the Presets as they were typed, and with the reason at the name or at
     * the Preset. Where another asset got a value since the delete's dialog opened, the delete answers the dialog with the new
     * number, and deletes nothing. The page's own route shows the same list, and Settings leads to it.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.ManageMetadata))
    val List(one, two) = List.fill(2)(testContext.insertAsset().persistedId): @unchecked

    withServer(App) {
      host =>
        val routes = s"$host/htmx/custom-fields/r/$repoId"
        val page = request("GET", s"$host/custom-fields/r/$repoId")
        page.statusCode shouldBe 200
        page.text() should include(s"""href="/custom-fields/r/$repoId" aria-checked="true"""")

        val blank = request("GET", s"$routes/dialogs/add").text()
        val add = bodyOf(
          blank,
          F.TYPE -> CustomFieldType.Number.dbValue,
          F.NAME -> "Rating",
          F.COLOR -> "yellow",
          F.HAS_PRESETS -> "true",
          F.PRESETS -> """[{"text": "5"}, {"text": "four"}]"""
        )(identity)
        val refusedAdd = request("POST", s"$routes/add", add + (F.NAME -> " "))
        refusedAdd.statusCode shouldBe 200
        Markup.errorsIn(refusedAdd.text()) should contain(Const.Msg.Err.VALUE_REQUIRED)
        textsIn(refusedAdd.text()) shouldBe List("5", "four")
        errorsOf(refusedAdd.text()) shouldBe List(Nil, List(Const.Msg.Err.NUMBER_INVALID))
        fields.getAll shouldBe empty

        val added = request("POST", s"$routes/add", add + (F.PRESETS -> """[{"text": "5"}, {"text": "4"}]"""))
        messageOf(added) shouldBe "Custom field Rating added"
        val rating = fields.getAll.head
        presetsOf(rating) shouldBe List("5", "4")
        for (list <- List(s"$routes/list", s"$host/custom-fields/r/$repoId")) {
          val shown = Markup.plain(request("GET", list).text())
          shown should include("Rating")
          shown should include("5 4")
        }

        val id = rating.persistedId
        val form = request("GET", s"$routes/dialogs/edit?id=$id").text()
        textsIn(form) shouldBe List("5", "4")
        val refusedEdit = request("PUT", s"$routes/edit", bodyOf(form, F.NAME -> "Stars")(_(F.TEXT) = "4.0")).text()
        Markup.valuesOf(Markup.textFieldIn(refusedEdit), "value") shouldBe List("Stars")
        errorsOf(refusedEdit) shouldBe List(Nil, List(Const.Msg.Err.PRESET_REPEATED))
        fields.add("Client", CustomFieldType.Text)
        val taken = request("PUT", s"$routes/edit", bodyOf(form, F.NAME -> "client")(identity)).text()
        Markup.errorsIn(taken) shouldBe List(Const.Msg.Err.FIELD_NAME_EXISTS)
        fields.getAll.map(_.name) shouldBe List("Client", "Rating")

        val renamed = bodyOf(form, F.NAME -> "Stars")(row => if (row(F.TEXT).str == "4") row(F.TEXT) = "4.5")
        val edited = request("PUT", s"$routes/edit", renamed)
        messageOf(edited) shouldBe "Custom field Stars saved"
        presetsOf(rating) shouldBe List("5", "4.5")

        testApp.service.customFieldValue.add(Set(one), id, Seq("5"))
        Markup.plain(request("GET", s"$routes/dialogs/delete?id=$id").text()) should include("1 asset")
        testApp.service.customFieldValue.add(Set(two), id, Seq("5"))
        val refusedDelete = request("DELETE", s"$routes/field?id=$id&confirmed=1")
        refusedDelete.headers.contains("app-success-detail") shouldBe false
        Markup.plain(refusedDelete.text()) should include("2 assets")
        fields.getAll should have size 2
        messageOf(request("DELETE", s"$routes/field?id=$id&confirmed=2")) shouldBe "Custom field Stars deleted"
        fields.getAll.map(_.name) shouldBe List("Client")
    }
  }

  test("A save of a Custom field asks before it loses Presets, and goes through once the numbers are sent back") {

    /**
     * Setup:
     *
     * A field with the Presets calm, which one asset has, and wild and sad, which none has. One form of it deletes calm, and a
     * later one turns Presets off.
     *
     * Assertions:
     *
     * Each save answers the form again with what would be lost, the number of assets that have calm or of unused Presets, and
     * changes nothing. Sent again from that form, with its numbers, the save goes through.
     *
     * Edge cases:
     *
     * Where another asset got calm meanwhile, the save asks again with the new number.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.ManageMetadata))
    val List(one, two) = List.fill(2)(testContext.insertAsset().persistedId): @unchecked
    val id = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "calm", "wild", "sad")
    def give(assetId: String): Unit = testApp.service.customFieldValue.add(Set(assetId), id, Seq("calm")): Unit
    give(one)
    val mood = fields.getAll.head

    withServer(App) {
      host =>
        val routes = s"$host/htmx/custom-fields/r/$repoId"
        def open(): String = request("GET", s"$routes/dialogs/edit?id=$id").text()
        def saved(body: Map[String, String]): requests.Response = request("PUT", s"$routes/edit", body)

        val form = open()
        val asked = saved(bodyOf(form)(row => if (row(F.TEXT).str == "calm") row(F.IS_DELETED) = true)).text()
        Markup.plain(asked) should include("1 asset")
        presetsOf(mood) shouldBe List("calm", "wild", "sad")

        give(two)
        val askedAgain = saved(bodyOf(asked)(identity)).text()
        Markup.plain(askedAgain) should include("2 assets")
        presetsOf(mood) shouldBe List("calm", "wild", "sad")

        messageOf(saved(bodyOf(askedAgain)(identity))) shouldBe "Custom field Mood saved"
        presetsOf(mood) shouldBe List("wild", "sad")

        val rest = open()
        val askedOff = saved(bodyOf(rest, F.HAS_PRESETS -> "false")(identity)).text()
        Markup.plain(askedOff) should include("2 unused Presets")
        presetsOf(mood) shouldBe List("wild", "sad")
        messageOf(saved(bodyOf(askedOff)(identity))) shouldBe "Custom field Mood saved"
        fields.getAll.head.hasPresets shouldBe false
    }
  }
}
