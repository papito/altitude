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
import altitude.core.util.TriageSubset

@DoNotDiscover class CustomFieldControllerTests extends ControllerTestCore {

  /** Asks for the Library's list of fields, with these search parameters, and answers its status and JSON */
  private def fieldList(host: String, repoId: String, search: (String, String)*): (Int, ujson.Value) = {
    val answer =
      requests.get(s"$host/api/custom-field/r/$repoId/list", params = search.toMap, cookies = testContext.cookies, check = false)
    (answer.statusCode, ujson.read(answer.text()))
  }

  /** The count of each listed value by its label, with None for a value that has no count */
  private def countsIn(fields: ujson.Value): Map[String, Option[Int]] =
    fields.arr.flatMap(_("values").arr).map(value => value("label").str -> value("numOfAssets").numOpt.map(_.toInt)).toMap

  test("The list of fields has the count of each value in the search it is asked for, and none for a Describe search") {

    /**
     * Setup:
     *
     * A User holding Edit metadata, whose Library has a keyword field with the Presets Red and Blue, a boolean field, a keyword
     * field without Presets, and one that uses Presets but has none. Of three assets, one in the folder Trips is Red and Yes, one
     * outside it is Blue and Yes, and a triaged one is Red.
     *
     * Assertions:
     *
     * The answer has every field in order, with what the tab shows of it. Each value has the ID that the `fieldValues` parameter
     * takes, and the count of the results in Browse. The fields without Presets have no values.
     *
     * The counts follow the folder, the values picked in another field, the triaged assets shown and Triage. A Describe search
     * has the same fields and values, without counts.
     *
     * Edge cases:
     *
     * A value picked in a field does not change the counts of the field's other values. A value that no result has counts 0. A
     * search that the server cannot read is a 400.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.EditMetadata))
    val fields = testApp.service.customField
    val colour = testContext.addFieldWithPresets("Colour", CustomFieldType.Keyword, isMultiple = true, "Red", "Blue")
    val List(red, blue) = testContext.getPresets(colour).map(_.persistedId): @unchecked
    val note = fields.add("Note", CustomFieldType.Keyword).persistedId
    val printed = fields.add("Printed", CustomFieldType.Boolean).persistedId
    val unused = testContext.addFieldWithPresets("Unused", CustomFieldType.Keyword, isMultiple = false)
    val trips = testApp.service.folder.add("Trips")
    val inTrips = testContext.insertAssetIn(trips).persistedId
    val outside = testContext.insertAsset().persistedId
    val triaged = testContext.insertAsset(testContext.makeAsset(isTriaged = true)).persistedId
    val values = testApp.service.customFieldValue
    values.add(Set(inTrips, triaged), colour, Seq("Red"))
    values.add(Set(outside), colour, Seq("Blue"))
    values.add(Set(inTrips, outside), printed, Seq("true"))

    withServer(App) {
      host =>
        def counts(search: (String, String)*) = {
          val (status, fields) = fieldList(host, repoId, search*)
          status shouldBe 200
          val inList = countsIn(fields)
          List("Red", "Blue", "Yes", "No").map(inList)
        }
        def field(id: String, name: String, isMultiple: Boolean, takesAnyValue: Boolean)(values: ujson.Obj*) =
          ujson.Obj(
            "id" -> id,
            "name" -> name,
            "color" -> ujson.Null,
            "isMultiple" -> isMultiple,
            "takesAnyValue" -> takesAnyValue,
            "values" -> values)
        def value(id: String, plain: String, label: String, count: Int) =
          ujson.Obj("id" -> id, "value" -> plain, "label" -> label, "numOfAssets" -> count)

        fieldList(host, repoId) shouldBe (
          200,
          ujson.Arr(
            field(colour, "Colour", isMultiple = true, takesAnyValue = false)(
              value(red, "Red", "Red", 1),
              value(blue, "Blue", "Blue", 1)),
            field(note, "Note", isMultiple = true, takesAnyValue = true)(),
            field(printed, "Printed", isMultiple = false, takesAnyValue = false)(
              value("true", "true", "Yes", 2),
              value("false", "false", "No", 0)),
            field(unused, "Unused", isMultiple = false, takesAnyValue = false)()
          )
        )

        counts("folderId" -> trips.persistedId) shouldBe List(1, 0, 1, 0).map(Some(_))
        counts("fieldValues" -> s"$colour:$red") shouldBe List(1, 1, 1, 0).map(Some(_))
        counts("triaged" -> "true") shouldBe List(2, 1, 2, 0).map(Some(_))
        counts("view" -> "triage") shouldBe List(1, 0, 0, 0).map(Some(_))
        counts("describe" -> "a cactus", "fieldValues" -> s"$colour:$red") shouldBe List.fill(4)(None)
        fieldList(host, repoId, "fieldValues" -> red)._1 shouldBe 400
    }
  }

  test("Without Edit metadata, only fields that can be searched are listed, and a Guest cannot count triaged assets") {

    /**
     * Setup:
     *
     * A Library with a keyword field with the Preset Red, a keyword field without Presets, and one that uses Presets but has
     * none. One asset in Browse and one in Triage are Red, and neither has a Date Taken. A User without a Permission and a Guest
     * have access.
     *
     * Assertions:
     *
     * Both accounts get the first field alone, and Red counts the asset in Browse. The User can also count the triaged one.
     *
     * The Guest is refused Triage, the triaged assets and the Trash with a 403.
     *
     * Edge cases:
     *
     * A Triage subset, which a Guest can name without a view, does not count the triaged asset either.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    val colour = testContext.addFieldWithPresets("Colour", CustomFieldType.Keyword, isMultiple = false, "Red")
    testApp.service.customField.add("Note", CustomFieldType.Keyword)
    testContext.addFieldWithPresets("Unused", CustomFieldType.Keyword, isMultiple = false)
    val sorted = testContext.insertAsset().persistedId
    val triaged = testContext.insertAsset(testContext.makeAsset(isTriaged = true)).persistedId
    testApp.service.customFieldValue.add(Set(sorted, triaged), colour, Seq("Red"))

    withServer(App) {
      host =>
        for (accountType <- List(AccountType.User, AccountType.Guest)) withClue(s"$accountType: ") {
          testContext.cookies = sessionOf(host, library, accountType, Permissions.none)

          val (status, listed) = fieldList(host, repoId)
          status shouldBe 200
          listed.arr.map(_("id").str).toList shouldBe List(colour)
          countsIn(listed) shouldBe Map("Red" -> Some(1))

          val ofSubset = fieldList(host, repoId, "subset" -> TriageSubset.NoDateTaken.apiValue)
          countsIn(ofSubset._2) shouldBe Map("Red" -> Some(1))

          val ofTriaged = List("triaged" -> "true", "view" -> "triage", "view" -> "trashbin").map(fieldList(host, repoId, _))
          if (accountType == AccountType.Guest) ofTriaged.map(_._1) shouldBe List.fill(3)(403)
          else ofTriaged.map((_, answer) => countsIn(answer)("Red")) shouldBe List(Some(2), Some(1), Some(0))
        }
    }
  }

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
