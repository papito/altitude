package altitude.core.unit

import org.scalatest.{ funsuite, DoNotDiscover }
import org.scalatest.matchers.should.Matchers.*
import play.twirl.api.Html

import altitude.core.Api
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.LibraryBusyException
import altitude.core.NotFoundException
import altitude.core.QueryTimeoutException
import altitude.core.ValidationException
import altitude.core.routes.BaseController

@DoNotDiscover class BaseControllerTests extends funsuite.AnyFunSuite {

  private object controller extends BaseController

  /** A form that renders only its errors, each as `field=error`, sorted by field */
  private def form(errors: Map[String, String]): Html =
    Html(errors.toList.sorted.map((field, error) => s"$field=$error").mkString("<form>", ";", "</form>"))

  test("A dialog's success header encodes text as ASCII so characters outside Latin-1 reach the client intact") {

    /**
     * Setup:
     *
     * A dialog success response whose detail holds a name outside Latin-1.
     *
     * Assertions:
     *
     * The success detail header is pure ASCII, and parsing it as JSON gives back the name unchanged.
     */
    val header = controller
      .dialogSuccessResponse(ujson.Obj("name" -> "Zürich 東京"))
      .headers
      .collectFirst { case (Api.Field.SUCCESS_DETAIL_HEADER, value) => value }
      .get

    header.forall(_ < 128) shouldBe true
    ujson.read(header)("name").str shouldBe "Zürich 東京"
  }

  test("JSON and plain-text routes return the same explanation for a 400 response") {

    /**
     * Setup:
     *
     * Two JSON answers that fail validation: one with a message, and one with field errors alone.
     *
     * Assertions:
     *
     * Each is a JSON 400 `{"error": ...}` carrying the message, or the field errors joined, as the plain-text `answering` does.
     */
    val withMessage = controller.answeringJson(throw ValidationException("Not a UUID"))
    withMessage.statusCode shouldBe 400
    withMessage.headers.toMap.get("Content-Type") shouldBe Some("application/json")
    ujson.read(withMessage.data)("error").str shouldBe "Not a UUID"

    val fieldErrors = ValidationException()
    fieldErrors.errors += Api.Field.ASSET_IDS -> "Required"
    val withFieldErrors = controller.answeringJson(throw fieldErrors)
    withFieldErrors.statusCode shouldBe 400
    ujson.read(withFieldErrors.data)("error").str shouldBe "Required"
    controller.answering(throw fieldErrors).data shouldBe "Required"
  }

  test("A write that gives up on a busy Library returns a 409 error with an explanation") {

    /**
     * Setup:
     *
     * A route that throws `LibraryBusyException`, answered as JSON and as plain text.
     *
     * Assertions:
     *
     * Each is a 409 carrying the message: not the 503 of a stop, nor a 500.
     */
    val busy = controller.answeringJson(throw LibraryBusyException(Const.Msg.Err.LIBRARY_BUSY))
    busy.statusCode shouldBe 409
    ujson.read(busy.data)("error").str shouldBe Const.Msg.Err.LIBRARY_BUSY
    val plain = controller.answering(throw LibraryBusyException(Const.Msg.Err.LIBRARY_BUSY))
    (plain.statusCode, plain.data) shouldBe (409, Const.Msg.Err.LIBRARY_BUSY)
  }

  test("A read that times out returns a plain-text 503 on routes that use plain-text errors") {

    /**
     * Setup:
     *
     * A route that throws `QueryTimeoutException`, as a read past the read time limit does, and catches nothing itself.
     *
     * Assertions:
     *
     * It is a plain-text 503 saying that the search took too long, not the 500 of a failure, and quotes nothing from the
     * database.
     */
    val late = controller.answering(throw QueryTimeoutException("canceling statement due to statement timeout"))
    (late.statusCode, late.data) shouldBe (503, Const.Msg.Err.SEARCH_TIMED_OUT)
    late.headers.toMap.get("Content-Type") shouldBe Some("text/plain")
  }

  test("A refused dialog form is re-rendered in place with each error at its field") {

    /**
     * Setup:
     *
     * A form whose write is refused with two field errors: one keyed by the service's name for a field that the form names
     * differently, and one keyed by the form's own field name.
     *
     * Assertions:
     *
     * The response is a 200 with the doctype and the two headers that make the form replace itself. The form shows the first
     * error at the form's field and the second at its key, and the response announces no success.
     */
    val refused = ValidationException()
    refused.errors ++= List("dest_folder_id" -> "No such folder", "name" -> "Too long")

    val answer = controller.answering {
      controller.submitting(form, fieldOf = Map("dest_folder_id" -> "destFolderId"))(throw refused)
    }

    answer.statusCode shouldBe 200
    answer.data shouldBe "<!doctype html><form>destFolderId=No such folder;name=Too long</form>"
    val headers = answer.headers.toMap
    headers.get("HX-Retarget") shouldBe Some("this")
    headers.get("HX-Reswap") shouldBe Some("outerHTML settle:0")
    headers.get(Api.Field.SUCCESS_DETAIL_HEADER) shouldBe None
  }

  test("A refusal with a message but no field returns a plain-text 400 without re-rendering the form") {

    /**
     * Setup:
     *
     * A form that records whether it is rendered, and whose write is refused with a message that names no field.
     *
     * Assertions:
     *
     * The response is the plain-text 400 from `answering` with the message, and the form is never rendered.
     */
    var drawn = false
    val answer = controller.answering {
      controller.submitting(errors => { drawn = true; form(errors) })(throw ValidationException("Not a UUID"))
    }

    (answer.statusCode, answer.data) shouldBe (400, "Not a UUID")
    answer.headers.toMap.get("Content-Type") shouldBe Some("text/plain")
    drawn shouldBe false
  }

  test("A duplicate name is shown at the form's name field") {

    /**
     * Setup:
     *
     * A form that gives its name field and a fallback message for a duplicate name. Its write is refused as a duplicate, once
     * with a message of its own and once with none.
     *
     * Assertions:
     *
     * The form is re-rendered with the error at its name field: the refusal's message when it has one, otherwise the fallback.
     *
     * Edge cases:
     *
     * A form that gives no name field lets the duplicate propagate to its route.
     */
    val taken = Some("albumName" -> "Album already exists")
    def answerTo(refusal: DuplicateException) =
      controller.answering(controller.submitting(form, taken = taken)(throw refusal))

    answerTo(DuplicateException(Some("A Triaged album has this name"))).data shouldBe
      "<!doctype html><form>albumName=A Triaged album has this name</form>"
    answerTo(DuplicateException()).data shouldBe "<!doctype html><form>albumName=Album already exists</form>"

    intercept[DuplicateException](controller.answering(controller.submitting(form)(throw DuplicateException())))
  }

  test("A missing record or a rejected operation is shown at the field the form designates") {

    /**
     * Setup:
     *
     * A write that finds no record, whose refusal has one message for the log and another for the user, and a write that is a
     * rejected operation. Each runs in a form that designates a field for such refusals and in a form that designates none.
     *
     * Assertions:
     *
     * The form that designates a field is re-rendered with the error there: the user's message for the missing record, and the
     * rejected operation's own message. The form that designates none leaves both to `answering`, which returns 404 and 409.
     *
     * Edge cases:
     *
     * A refusal for a missing Permission returns 403 with either form.
     */
    val gone = NotFoundException("Cannot find record in 'album'", Some("Album no longer available."))
    val refused = IllegalOperationException("External folders cannot be changed")
    def answerTo(refusal: Exception, refusedAt: Option[String]) =
      controller.answering(controller.submitting(form, refusedAt = refusedAt)(throw refusal))

    answerTo(gone, Some("albumId")).data shouldBe "<!doctype html><form>albumId=Album no longer available.</form>"
    answerTo(refused, Some("albumId")).data shouldBe "<!doctype html><form>albumId=External folders cannot be changed</form>"

    val missing = answerTo(gone, None)
    (missing.statusCode, missing.data) shouldBe (404, "Album no longer available.")
    val conflict = answerTo(refused, None)
    (conflict.statusCode, conflict.data) shouldBe (409, "External folders cannot be changed")

    List(Some("albumId"), None).foreach(answerTo(ForbiddenException("Admins only"), _).statusCode shouldBe 403)
  }
}
