package altitude.core.controller

import java.util.concurrent.atomic.AtomicInteger
import org.apache.pekko.actor.typed.ActorSystem
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt

import altitude.core.MigrationApp
import altitude.core.Urls
import altitude.core.actors.MigrationWsActor
import altitude.core.models.MigrationState
import altitude.core.models.MigrationStatus

@DoNotDiscover class MigrationControllerTests extends ControllerTestCore {

  test("A Migration that makes no copy of the database starts only once a backup is confirmed") {

    /**
     * Setup:
     *
     * The migration server as it is on PostgreSQL, where an Admin has to confirm a backup. The first try of its Migration fails.
     *
     * Mocks:
     *
     * The Migration only counts its tries, and every login is an Admin's, as the form alone is tested.
     *
     * Assertions:
     *
     * The page asks for the backup. An Admin's Start without a confirmed backup gets a 400 and starts nothing. One with it starts
     * the Migration.
     *
     * Edge cases:
     *
     * Trying again after the failure takes no confirmation, as the database is half changed by then, and the page no longer asks
     * for one.
     */
    val tries = AtomicInteger()
    val app = MigrationApp(
      migrate = () => if (tries.incrementAndGet() == 1) throw RuntimeException("The first try fails"),
      adminOf = (_, _) => Some("admin"),
      needsBackup = true,
      assets = 0,
      tellFeed = _ => ()
    )
    val field = "hasBackup"

    withServer(app) {
      host =>
        def page: String = requests.get(host, check = false).text()
        def start(fields: (String, String)*): Int =
          requests
            .post(
              host + Urls.Migration.start(),
              data = Map("login" -> "admin", "password" -> "secret") ++ fields,
              maxRedirects = 0,
              check = false)
            .statusCode

        val run = Future(app.run(isApproved = false))
        page should include(s"""name="$field"""")
        eventually(start() shouldBe 400)
        tries.get shouldBe 0

        start(field -> "true") shouldBe 302
        eventually(tries.get shouldBe 1)

        eventually {
          start() shouldBe 302
          tries.get shouldBe 2
        }
        page shouldNot include(s"""name="$field"""")
        Await.result(run, 10.seconds)
    }
  }

  test("The health check status changes from migrating to starting when the Migration ends") {

    /**
     * Setup:
     *
     * The migration server, before and after its Migration.
     *
     * Mocks:
     *
     * The Migration does nothing, as only its end matters.
     *
     * Assertions:
     *
     * The status is `migrating` until the Migration ends, and `starting` after it.
     */
    val app = MigrationApp(migrate = () => (), adminOf = (_, _) => None, needsBackup = false, assets = 0, tellFeed = _ => ())

    withServer(app) {
      host =>
        def health: ujson.Value = ujson.read(requests.get(s"$host/api/health").text())

        health shouldBe ujson.Obj("status" -> "migrating")
        app.run(isApproved = true)
        health shouldBe ujson.Obj("status" -> "starting")
    }
  }

  test("The migration feed needs no login, but refuses other origins, long messages and sockets opened after the Migration") {

    /**
     * Setup:
     *
     * The migration server with the actor of its feed, before and after its Migration.
     *
     * Mocks:
     *
     * The Migration does nothing, as only its end matters.
     *
     * Assertions:
     *
     * A socket with no login gets the status. One from a page of another site is refused with a 403. After the end of the
     * Migration, every one is refused with a 503.
     *
     * Edge cases:
     *
     * A page sends no text, so a socket that does is closed. Otherwise anyone could fill the server's memory.
     */
    val system = ActorSystem(MigrationWsActor(MigrationStatus(MigrationState.Waiting, None, Nil)), "migration-feed-test")
    try {
      val app = MigrationApp(migrate = () => (), adminOf = (_, _) => None, needsBackup = false, assets = 0, tellFeed = system ! _)
      withServer(app) {
        host =>
          def open(origin: Option[String] = None): Either[Int, OpenSocket] =
            openSocket(host, Map.empty, Urls.Migration.feed(), origin).left.map(_.statusCode)

          val page = open(Some(host)).toOption.get
          ujson.read(page.next())("state").str shouldBe "waiting"
          open(Some("http://elsewhere.example")).left.toOption shouldBe Some(403)

          page.socket.sendText("Some text", true)
          eventually(page.socket.isInputClosed shouldBe true)

          app.run(isApproved = true)
          open().left.toOption shouldBe Some(503)
      }
    } finally system.terminate()
  }
}
