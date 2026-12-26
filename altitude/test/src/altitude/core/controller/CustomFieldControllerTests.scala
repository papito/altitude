package altitude.core.controller

import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.shouldBe

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.AccountType
import altitude.core.models.CustomFieldType
import altitude.core.models.Permission
import altitude.core.models.Permissions

@DoNotDiscover class CustomFieldControllerTests extends ControllerTestCore {

  test("Giving a value answers how many assets changed, how many had another value, and an Undo") {

    /**
     * Setup:
     *
     * A User holding every Permission, whose Library has a field "Rating" that takes one of the Presets 3 and 5. Of three assets,
     * one has 5, one has 3 and one has no value.
     *
     * Assertions:
     *
     * The value 5 for all three answers that two assets changed and that one of them had another value. All three have it. The
     * Undo of the ID in the answer gives each its former value back.
     *
     * Edge cases:
     *
     * Given again, the value changes nothing, and the answer has no Undo. The former value of a Preset that was changed meanwhile
     * is refused with a 400, though the account may add Presets. No Preset is added, and no asset changes.
     */
    val repoId = loginAs(AccountType.User, Permissions.all)
    val fields = testApp.service.customField
    val rating = testContext.addFieldWithPresets("Rating", CustomFieldType.Number, isMultiple = false, "3", "5")
    val List(five, three, none) = List.fill(3)(testContext.insertAsset().persistedId): @unchecked
    testApp.service.customFieldValue.addToOne(five, rating, "5")
    testApp.service.customFieldValue.addToOne(three, rating, "3")
    def values: List[Option[String]] =
      val held = testApp.service.customFieldValue.getValues(Set(five, three, none))
      List(five, three, none).map(id => held.get(id).map(_.head.values.head.value.plain))
    val before = values

    withServer(App) {
      host =>
        def send(method: String, url: String, body: ujson.Obj): (Int, ujson.Value) = {
          val answer = requests.send(method)(
            host + url,
            headers = Map("Content-Type" -> "application/json"),
            data = ujson.write(body),
            cookies = testContext.cookies,
            check = false)
          (answer.statusCode, ujson.read(answer.text()))
        }
        def give(value: String) = send(
          "PUT",
          s"/api/custom-field/r/$repoId/values",
          ujson.Obj(
            Api.Field.CustomField.FIELD_ID -> rating,
            Api.Field.CustomField.VALUE -> value,
            Api.Field.ASSET_IDS -> ujson.Arr(five, three, none))
        )

        val (status, given5) = give("5")
        status shouldBe 200
        (given5("changed").num, given5("replaced").num) shouldBe (2, 1)
        values shouldBe List.fill(3)(Some("5"))
        give("5") shouldBe (200, ujson.Obj("changed" -> 0, "replaced" -> 0))

        val undo = ujson.Obj(Api.Field.Undo.UNDO -> given5(Api.Field.Undo.UNDO))
        send("POST", s"/api/undo/r/$repoId", undo)._1 shouldBe 200
        values shouldBe before

        testContext.saveField(rating)(form => form.copy(presets = List(form.presets.head, form.presets.last.copy(text = "4"))))
        val afterRename = values
        give("5") shouldBe (400, ujson.Obj("error" -> Const.Msg.Err.CHOICE_UNKNOWN))
        values shouldBe afterRename
        testContext.getPresets(rating).map(_.value.plain) shouldBe List("3", "4")
    }
  }
}
