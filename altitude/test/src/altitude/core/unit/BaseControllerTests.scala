package altitude.core.unit

import org.scalatest.{ funsuite, DoNotDiscover }
import org.scalatest.matchers.should.Matchers.shouldBe
import org.slf4j.{ Logger, LoggerFactory }

import altitude.core.Api
import altitude.core.Const
import altitude.core.LibraryBusyException
import altitude.core.QueryTimeoutException
import altitude.core.ValidationException
import altitude.core.routes.BaseController

@DoNotDiscover class BaseControllerTests extends funsuite.AnyFunSuite {

  private given Logger = LoggerFactory.getLogger(getClass)

  private object controller extends BaseController

  test("A dialog's success detail is ASCII in its header, so text outside Latin-1 reaches the client intact") {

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

  test("A JSON route's bad request is a JSON 400 saying why, as a plain-text route's is") {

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

  test("A write that gave up on a busy library is a 409 saying so, JSON or plain text") {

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

  test("A read past the time limit is a plain-text 503 from any route that answers its refusals in plain text") {

    /**
     * Setup:
     *
     * A route that throws `QueryTimeoutException`, as a read past the read time limit does, and catches nothing itself.
     *
     * Assertions:
     *
     * It is a plain-text 503 saying that the search took too long, not the 500 of a failure, and none of the database's words.
     */
    val late = controller.answering(throw QueryTimeoutException("canceling statement due to statement timeout"))
    (late.statusCode, late.data) shouldBe (503, Const.Msg.Err.SEARCH_TIMED_OUT)
    late.headers.toMap.get("Content-Type") shouldBe Some("text/plain")
  }
}
