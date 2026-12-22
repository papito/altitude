package altitude.core.unit

import altitude.test.LoggedLine
import altitude.test.NominatimStub
import altitude.test.TestFocus
import altitude.test.TestSettings
import ch.qos.logback.classic.Level
import java.net.ServerSocket
import org.scalatest.BeforeAndAfterAll
import org.scalatest.DoNotDiscover
import org.scalatest.OptionValues
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.GeocoderException
import altitude.core.IllegalOperationException
import altitude.core.models.GeocoderResult
import altitude.core.models.ServerSettings
import altitude.core.models.Settings
import altitude.core.service.GeocoderService

/**
 * The geocoder proxy against a local Nominatim-compatible stub, with no network: the Setting gate, the request it sends (with the
 * identifying `User-Agent` Nominatim's policy asks for), and what it makes of the answer.
 */
@DoNotDiscover class GeocoderServiceTests extends AnyFunSuite with BeforeAndAfterAll with OptionValues with TestFocus {

  private val stub = NominatimStub()

  override def beforeAll(): Unit = stub.start()
  override def afterAll(): Unit = stub.stop()

  private def settings(enabled: Boolean): () => ServerSettings =
    val snapshot =
      TestSettings(Map(Settings.MAP_GEOCODER_ENABLED -> enabled.toString, Settings.MAP_GEOCODER_URL -> stub.url)).server
    () => snapshot

  private val nominatimBody: String =
    """[
      {"place_id": 1, "display_name": "Paris, Île-de-France, France", "lat": "48.8588897", "lon": "2.3200410"},
      {"place_id": 2, "display_name": "Paris, Texas, United States", "lat": "33.6617962", "lon": "-95.5555130"}
    ]"""

  test("A disabled geocoder rejects searches with an explanation") {

    /**
     * Setup:
     *
     * A geocoder service whose Settings have the geocoder off, pointed at the local stub.
     *
     * Assertions:
     *
     * It refuses a search and never sends a request to the stub.
     */
    stub.lastQuery = None
    intercept[IllegalOperationException] {
      GeocoderService(settings(enabled = false)).search("Paris")
    }
    stub.lastQuery shouldBe None
  }

  test("The geocoder sends a trimmed JSON search with a result limit and User-Agent and maps results in order") {

    /**
     * Setup:
     *
     * An enabled geocoder service and a stub answering with two Nominatim places named Paris; the query is padded with spaces.
     *
     * Assertions:
     *
     * The places map to labelled results in order, and the request carries the trimmed query, format=json, a limit of five and
     * the Altitude User-Agent.
     */
    stub.response = (200, nominatimBody)
    val results = GeocoderService(settings(enabled = true)).search("  Paris ")

    results shouldEqual List(
      GeocoderResult("Paris, Île-de-France, France", 48.8588897, 2.3200410),
      GeocoderResult("Paris, Texas, United States", 33.6617962, -95.5555130))

    val parameters = stub.lastQuery.value.split("&").toSet
    parameters should contain("format=json")
    parameters should contain("limit=5")
    parameters should contain("q=Paris")
    stub.lastUserAgent.value should startWith("Altitude")
  }

  test("A blank query sends no geocoder request") {

    /**
     * Setup:
     *
     * An enabled geocoder service and a query of only whitespace.
     *
     * Assertions:
     *
     * The search returns nothing without sending a request.
     */
    stub.lastQuery = None
    GeocoderService(settings(enabled = true)).search(" \t ") shouldBe Nil
    stub.lastQuery shouldBe None
  }

  test("Query text is URL-encoded, and a place without coordinates is skipped") {

    /**
     * Setup:
     *
     * A stub answering with three places, with coordinates, without, and with coordinates that are not numbers, and a query with
     * an apostrophe, an accented letter and an ampersand.
     *
     * Assertions:
     *
     * Only the place with usable coordinates comes back, and the query reaches the stub URL-encoded.
     */
    stub.response = (
      200,
      """[{"display_name": "Somewhere", "lat": "1.5", "lon": "2.5"}, {"display_name": "Nowhere"}, {"display_name": "Bad", "lat": "x", "lon": "y"}]""")
    GeocoderService(settings(enabled = true)).search("Rue de l'Église & co") shouldEqual List(
      GeocoderResult("Somewhere", 1.5, 2.5))
    stub.lastQuery.value should include("q=Rue+de+l%27%C3%89glise+%26+co")
  }

  test("Geocoding throws GeocoderException on an upstream failure or an invalid response body, and logs it at WARN") {

    /**
     * Setup:
     *
     * A stub answering in turn with a 503, an HTML page, and a JSON error object.
     *
     * Assertions:
     *
     * Each fails the search with a GeocoderException rather than an empty result, and is logged at WARN once.
     */
    for ((status, body) <- List((503, "busy"), (200, "<html>not json</html>"), (200, """{"error": "Unable to geocode"}"""))) {
      withClue(s"[$status $body]: ") {
        stub.response = (status, body)
        val lines = LoggedLine.during {
          intercept[GeocoderException](GeocoderService(settings(enabled = true)).search("Paris"))
        }
        lines.count(_.level == Level.WARN) shouldBe 1
      }
    }
  }

  test("An unreachable geocoder gives a generic error and logs the cause without the full URL") {

    /**
     * Setup:
     *
     * A geocoder URL with a key in its query, on a port nothing listens on.
     *
     * Assertions:
     *
     * The search fails with a GeocoderException whose message, which the map shows, names nothing of the cause: neither its class
     * nor its message. The cause is logged at WARN with its stack, and no line holds the key.
     */
    val closedPort = {
      val socket = ServerSocket(0);
      try socket.getLocalPort
      finally socket.close()
    }
    val url = s"http://localhost:$closedPort/search?key=SECRET-KEY"
    val unreachable = TestSettings(Map(Settings.MAP_GEOCODER_ENABLED -> "true", Settings.MAP_GEOCODER_URL -> url)).server

    val (error, lines) = LoggedLine.capturing {
      lines =>
        val error = intercept[GeocoderException](GeocoderService(() => unreachable).search("Paris"))
        (error, lines())
    }

    val causes = lines.filter(_.level == Level.WARN).flatMap(_.cause)
    causes should have size 1
    (error.getMessage should not).include(causes.head.getClassName)
    Option(causes.head.getMessage).foreach(message => (error.getMessage should not).include(message))
    for (line <- lines) (line.message should not).include("SECRET-KEY")
  }
}
