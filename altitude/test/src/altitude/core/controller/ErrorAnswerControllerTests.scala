package altitude.core.controller

import altitude.test.LoggedLine
import ch.qos.logback.classic.Level
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.App
import altitude.core.Environment
import altitude.core.routes.CaskLog

/** Routes that throw, and one whose argument can be refused, as any route of `App` may */
class FailingRoutes extends cask.Routes:

  @cask.get("/fails")
  def fails(): String = throw IllegalStateException(FailingRoutes.DETAIL)

  @cask.get("/takes-a-number")
  def takesANumber(number: Int): String = number.toString

  @cask.get("/takes-a-number/:label")
  def takesALabelledNumber(label: String, number: Int): String = s"$label $number"

  /** Under `/content`, where the request logger writes no START or END line, and with a signed URL's query */
  @cask.get("/content/fails")
  def contentFails(sig: String): String = throw IllegalStateException(FailingRoutes.DETAIL)

  initialize()

object FailingRoutes:
  /** What an exception's message may hold, and no client should read */
  val DETAIL = "SELECT password_hash FROM account"

/** The failing routes answered as `App` answers an error: with its debug mode */
object FailingApp extends cask.Main:
  override def debugMode: Boolean = App.debugMode
  override def allRoutes: Seq[cask.Routes] = Seq(new FailingRoutes)
  // Keeps the failing routes' stack traces, which cask prints for every error whatever the debug mode, out of the test output
  implicit override def log: cask.util.Logger = CaskLog.Silent

/** The failing routes served as `App` serves its own: with its decorators, its answer to an error and its cask logger */
object FailingLoggedApp extends cask.Main:
  override def debugMode: Boolean = App.debugMode
  override def mainDecorators: Seq[cask.router.Decorator[?, ?, ?, ?]] = App.mainDecorators
  override def allRoutes: Seq[cask.Routes] = Seq(new FailingRoutes)
  override def handleEndpointError(
      routes: cask.Routes,
      metadata: cask.router.EndpointMetadata[?],
      e: cask.router.Result.Error,
      req: cask.Request): cask.Response.Raw = App.handleEndpointError(routes, metadata, e, req)
  implicit override def log: cask.util.Logger = App.log

/** The failing routes answered in debug mode, as `App` answers in dev */
object FailingDebugApp extends cask.Main:
  override def debugMode: Boolean = true
  override def allRoutes: Seq[cask.Routes] = Seq(new FailingRoutes)
  implicit override def log: cask.util.Logger = CaskLog.Silent

@DoNotDiscover class ErrorAnswerControllerTests extends ControllerTestCore {

  test("Outside development, an error response omits the stack trace and exception message") {

    /**
     * Setup:
     *
     * The test environment, which is not dev, and two routes served with `App`'s debug mode: one that throws an exception whose
     * message quotes SQL, and one called with an argument it cannot read. The same routes are also served in debug mode, as dev
     * answers.
     *
     * Assertions:
     *
     * `App`'s debug mode is off. The exception is a 500 and the bad argument a 400, each with the status line alone as its body:
     * no exception class, no message, no stack frame, no argument name.
     *
     * Edge cases:
     *
     * In debug mode the same two requests do show the exception with its message and the argument's name, so the debug mode is
     * what keeps them from a client. A request `App` itself cannot bind, a login with no fields, is answered the same bare way.
     */
    Environment.isDev shouldBe false
    App.debugMode shouldBe false

    withServer(FailingApp) {
      host =>
        val failed = requests.get(s"$host/fails", check = false)
        failed.statusCode shouldBe 500
        failed.text() shouldBe "Error 500: Internal Server Error"

        val refused = requests.get(s"$host/takes-a-number?number=seven", check = false)
        refused.statusCode shouldBe 400
        refused.text() shouldBe "Error 400: Bad Request"
    }

    withServer(FailingDebugApp) {
      host =>
        val failed = requests.get(s"$host/fails", check = false)
        failed.statusCode shouldBe 500
        failed.text() should include(FailingRoutes.DETAIL)
        failed.text() should include("IllegalStateException")
        failed.text() should include("FailingRoutes")

        val refused = requests.get(s"$host/takes-a-number?number=seven", check = false)
        refused.statusCode shouldBe 400
        refused.text() should include("number")
    }

    withServer(App) {
      host =>
        val unbound = requests.post(s"$host/login", check = false, maxRedirects = 0, data = Map("unknown" -> "field"))
        unbound.statusCode shouldBe 400
        unbound.text() shouldBe "Error 400: Bad Request"
    }
  }

  test("A route's failure is logged once with its stack trace, and a request that cannot be bound at WARN") {

    /**
     * Setup:
     *
     * The failing routes served with `App`'s decorators, answer to an error and cask logger, while stderr is captured: a route
     * that throws, one called with an argument it cannot read, one under `/content` that throws, called with a signed URL's
     * `sig` in its query, and one called with a line break in its path and in the name of a parameter it does not declare.
     *
     * Assertions:
     *
     * The route that throws gets one ERROR line, which carries its request ID and the exception as its throwable, so its stack
     * trace is in the log; no other line carries the exception, and stderr holds nothing of it. The argument that cannot be read
     * gets one WARN line, naming the route, and no ERROR line. The route under `/content` that throws gets one ERROR line with
     * the exception as its throwable, and no request ID.
     *
     * Edge cases:
     *
     * No line holds the value of the `/content` request's `sig`, nor the argument that cannot be read. The WARN line of the
     * request with line breaks holds none, so the client cannot forge a line.
     */
    val sig = "a-signature-to-keep-out-of-the-log"
    val stderr = ByteArrayOutputStream()
    val was = System.err
    System.setErr(PrintStream(stderr, true))
    val (failed, refused, failedContent, forging) =
      try
        withServer(FailingLoggedApp) {
          host =>
            def linesOf(request: => Any): Seq[LoggedLine] =
              LoggedLine.during(request).filter(_.onRequestThread)
            (
              linesOf(requests.get(s"$host/fails", check = false).statusCode shouldBe 500),
              linesOf(requests.get(s"$host/takes-a-number?number=seven", check = false).statusCode shouldBe 400),
              linesOf(requests.get(s"$host/content/fails?sig=$sig", check = false).statusCode shouldBe 500),
              linesOf(
                requests
                  .get(s"$host/takes-a-number/a%0Aforged", params = Map("number" -> "1", "x\nforged" -> "1"), check = false)
                  .statusCode shouldBe 400))
        }
      finally System.setErr(was)

    val traced = failed.filter(_.cause.isDefined)
    traced.map(line => (line.level, line.cause.map(_.getClassName))) shouldBe Seq((Level.ERROR, Some(classOf[IllegalStateException].getName)))
    traced.head.requestId should not be empty
    failed.filter(_.level == Level.ERROR) should have size 1
    (stderr.toString should not).include(FailingRoutes.DETAIL)

    refused.filter(_.level == Level.ERROR) shouldBe empty
    val warned = refused.filter(_.level == Level.WARN)
    warned should have size 1
    warned.head.message should include("/takes-a-number")
    (warned.head.message should not).include("seven")

    failedContent.map(line => (line.level, line.cause.map(_.getClassName), line.requestId)) shouldBe
      Seq((Level.ERROR, Some(classOf[IllegalStateException].getName), None))
    (failed ++ refused ++ failedContent).filter(_.message.contains(sig)) shouldBe empty

    val forged = forging.filter(_.level == Level.WARN)
    forged should have size 1
    (forged.head.message should not).include("\n")
  }
}
