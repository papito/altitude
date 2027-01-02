package altitude.core.controller

import altitude.test.ChildJvm
import altitude.test.TestFocus
import altitude.test.TestMigrations
import com.typesafe.config.Config
import com.typesafe.config.ConfigValueFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.LoneElement
import org.scalatest.concurrent.Eventually
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*
import scala.util.Using

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.Urls
import altitude.core.dao.Daos
import altitude.core.dao.jdbc
import altitude.core.dao.sqlite.SqliteOverrides
import altitude.core.models.AccountType
import altitude.core.models.User
import altitude.core.service.migration.MigrationService
import altitude.core.service.migration.MigrationService.DatabaseState
import altitude.core.transactions.TransactionManager
import altitude.core.util.PasswordHash
import altitude.core.util.Util

/**
 * A later build started on a database that is behind: [[LaterApp]] in a second JVM as prod, on a free port, with SQLite in a
 * scratch Data directory.
 */
@DoNotDiscover class MigrationServerTests extends AnyFunSuite with Eventually with LoneElement with TestFocus with WebSockets {

  private val LATER_APP = LaterApp.getClass.getName.stripSuffix("$")

  private val PASSWORD = "correct-horse-battery"

  implicit override val patienceConfig: PatienceConfig =
    PatienceConfig(timeout = Span(60, Seconds), interval = Span(50, Millis))

  /** A Data directory whose database is at the app's own schema version and not set up, and the later build that runs on it */
  private class Installation(data: Path) {
    private val config: Config = Altitude.prepareConfig(
      Altitude
        .testConfig(Some(Const.DbEngineName.SQLITE))
        .withValue(Const.Conf.TEST_DIR, ConfigValueFactory.fromAnyRef(data.toString)))

    withManager(MigrationService(config, _).ensureSchema())

    private def withManager[T](f: TransactionManager => T): T = {
      val manager = TransactionManager(config, None, () => None)
      try f(manager)
      finally manager.shutdown()
    }

    /** Marks the installation set up, and answers its Admin */
    def setUp(): User = {
      withManager(_.withTransaction(Daos(config).systemMetadata.setInitialized()): Unit)
      addAccount(AccountType.Admin)
    }

    /** An account with the password `PASSWORD` */
    def addAccount(accountType: AccountType, isActive: Boolean = true): User = {
      val username = Util.randomStr()
      val account =
        User(
          email = s"$username@example.com",
          username = username,
          name = username,
          accountType = accountType,
          isActive = isActive)
      val users = new jdbc.UserDao(config) with SqliteOverrides
      withManager(_.withTransaction(users.addUser(account, PasswordHash.of(PASSWORD))))
    }

    /** The state of the database, for the later build */
    def state: DatabaseState = withManager(MigrationService(config, _, TestMigrations.versions()).state)

    /** The steps that ran, in order: an entry for each batch of a data step, with its last item, and one for a script, with 0 */
    def stepLog: List[(String, Int)] = withManager {
      _.withConnection(readOnly = true) {
        TransactionManager.rowsOf(_, "SELECT step, item FROM step_log ORDER BY id")(row => (row.getString(1), row.getInt(2)))
      }
    }

    /** Runs the later build, with the arguments of [[LaterApp]], until it ends, and answers its exit code and output */
    def runToEnd(arguments: Seq[String], jvmOptions: Seq[String] = Seq.empty): (Int, String) =
      ChildJvm.run(LATER_APP, arguments, ChildJvm.prodOver(data), jvmOptions = ChildJvm.PROD_LOGGING +: jvmOptions)

    /** Runs `f` with the later build, started with the arguments of [[LaterApp]], once it listens */
    def whileServed[T](arguments: String*)(f: ChildJvm.Started => T): T =
      Using.resource(ChildJvm.start(LATER_APP, arguments, ChildJvm.prodOver(data), jvmOptions = Seq(ChildJvm.PROD_LOGGING))) {
        server =>
          eventually(withClue(server.output)(addressOf(server)))
          f(server)
      }
  }

  /** Where the later build listens */
  private def addressOf(server: ChildJvm.Started): String =
    "listening on (\\S+)".r.findAllMatchIn(server.output).map(_.group(1)).toList.loneElement

  /** The status that the health check gives */
  private def healthOf(server: ChildJvm.Started): String =
    ujson.read(requests.get(s"${addressOf(server)}/api/health").text())("status").str

  /** The migration page's socket. The page has no login. */
  private def feedOf(server: ChildJvm.Started): OpenSocket =
    openSocket(addressOf(server), Map.empty, Urls.Migration.feed()).toOption.get

  /** The version, key and state of each step in a message of the feed */
  private def stepsIn(message: ujson.Value): List[(Option[Int], String, String)] =
    message("steps").arr.toList.map(step => (step("version").numOpt.map(_.toInt), step("key").str, step("state").str))

  private def start(server: ChildJvm.Started, login: String, password: String = PASSWORD): requests.Response =
    requests.post(
      addressOf(server) + Urls.Migration.start(),
      data = Map("login" -> login, "password" -> password),
      maxRedirects = 0,
      check = false)

  private def withInstallation(f: Installation => Unit): Unit = {
    val data = Files.createTempDirectory("migration-server")
    try f(Installation(data))
    finally FileUtils.deleteDirectory(data.toFile)
  }

  test("A database that was never set up is migrated without an Admin, and the app then starts") {

    /**
     * Setup:
     *
     * A database at the app's own schema version that was never set up, and a build with two versions more. At its first start
     * OpenCV does not load, as on a system that lacks a library it needs. At the next one a step of the second version fails.
     * Then it is started again.
     *
     * Assertions:
     *
     * The first process ends by itself with status 1 and has not begun the Migration. So does the second, but in the middle of
     * the Migration. Its log says why the start failed, and has the failure's stack trace once. The third process goes on with
     * the Migration, and then serves the app, which leads to Setup. The database is at the later build's version.
     */
    withInstallation {
      installation =>
        // OpenCV has no build for such a platform
        val (withoutLibraries, log) = installation.runToEnd(Seq.empty, Seq("-Dorg.bytedeco.javacpp.platform=none"))
        withClue(log) {
          withoutLibraries shouldBe 1
          installation.state should matchPattern { case DatabaseState.Behind(_, false) => }
        }

        val (exitCode, output) = installation.runToEnd(Seq("write-files"))
        withClue(output) {
          exitCode shouldBe 1
          output should include("Altitude could not start: ")
          "\nCaused by: .*The step was made to fail".r.findAllIn(output) should have size 1
        }

        installation.whileServed() {
          server =>
            requests.get(addressOf(server), maxRedirects = 0, check = false).headers("location").head shouldBe Urls.Page.setup()
        }
        installation.state shouldBe DatabaseState.Current
    }
  }

  test("While a Migration waits for an Admin, pages and API calls get a 503 and the health check a 200") {

    /**
     * Setup:
     *
     * A database at the app's own schema version that is set up, and a build with two versions more.
     *
     * Assertions:
     *
     * Every path of the app answers a 503, whatever the method: a page with the Start form, or JSON below `/api/`. The health
     * check answers 200 with the status `migrating`, and the stylesheet that the page links to is served. Nothing is migrated.
     *
     * Edge cases:
     *
     * Paths that name a Library, a path that no version of the app has, and a method that the health check does not take.
     */
    val libraryId = UUID.randomUUID.toString

    withInstallation {
      installation =>
        installation.setUp()
        installation.whileServed() {
          server =>
            def ask(method: String, path: String): requests.Response =
              requests.send(method)(s"${addressOf(server)}$path", maxRedirects = 0, check = false)

            for (
              (method, path) <- List(
                "GET" -> Urls.Page.home(),
                "GET" -> Urls.Session.login(),
                "POST" -> Urls.Setup.submit(),
                "GET" -> Urls.Page.library(libraryId),
                "DELETE" -> Urls.Album.delete(libraryId),
                "GET" -> "/no/such/page"
              )
            ) withClue(s"$method $path: ") {
              val answer = ask(method, path)
              answer.statusCode shouldBe 503
              answer.headers("content-type").head should startWith("text/html")
              answer.text() should include(s"""action="${Urls.Migration.start()}"""")
            }

            for ((method, path) <- List("GET" -> s"/api/folder/r/$libraryId", "POST" -> "/api/logout", "POST" -> "/api/health"))
              withClue(s"$method $path: ") {
                val answer = ask(method, path)
                answer.statusCode shouldBe 503
                ujson.read(answer.text()).obj.keySet shouldBe Set("error")
              }

            healthOf(server) shouldBe "migrating"
            val stylesheet = "href=\"(/assets/[^\"]+)\"".r.findFirstMatchIn(ask("GET", "/").text()).get.group(1)
            ask("GET", stylesheet).statusCode shouldBe 200
        }
        installation.state should matchPattern { case DatabaseState.Behind(_, false) => }
    }
  }

  test("A Start is refused alike to all but an active Admin with the right password") {

    /**
     * Setup:
     *
     * A database at the app's own schema version that is set up, with an Admin, a User, a Guest and a deactivated Admin, and a
     * build with two versions more. The Start form is submitted for each.
     *
     * Assertions:
     *
     * The Admin with a wrong password, and the others with their right one, get the same 401 with the migration page. Nothing is
     * migrated. The log names each refused login and holds no password.
     *
     * Edge cases:
     *
     * A login that names no account gets that answer too.
     */
    withInstallation {
      installation =>
        val admin = installation.setUp()
        val attempts = List(
          ("a wrong password", admin.username, s"$PASSWORD!"),
          ("an unknown login", "nobody", PASSWORD),
          ("a User", installation.addAccount(AccountType.User).username, PASSWORD),
          ("a Guest", installation.addAccount(AccountType.Guest).email, PASSWORD),
          ("a deactivated Admin", installation.addAccount(AccountType.Admin, isActive = false).username, PASSWORD)
        )

        installation.whileServed() {
          server =>
            val pages = for ((who, login, password) <- attempts) yield withClue(s"$who: ") {
              val answer = start(server, login, password)
              answer.statusCode shouldBe 401
              server.output should include(s"[$login]")
              // The form keeps the login as typed
              answer.text().replace(login, "")
            }
            pages.distinct should have size 1
            server.output shouldNot include(PASSWORD)
        }
        installation.state should matchPattern { case DatabaseState.Behind(_, false) => }
    }
  }

  test("An Admin's Start migrates the database, even after a step has failed, and the same port then serves the app") {

    /**
     * Setup:
     *
     * A database at the app's own schema version that is set up, and a build with two versions more. A step of the first version
     * fails once. The Admin starts the Migration, and starts it again after the failure.
     *
     * Assertions:
     *
     * The first Start leads back to the migration page, and the server is still up after the failure. After the second one the
     * same address answers with the migration page until it serves the app's login page, and never refuses a connection. The
     * health check answers 200 all along: with the status `migrating`, also after the failure, then `starting`, and `ok` only
     * once the app is served. The database is then at the later build's version. The log names the account that started the
     * Migration, and never its password.
     *
     * Edge cases:
     *
     * The Admin logs in by username, then by email address, each in a different case from the account's.
     */
    withInstallation {
      installation =>
        val admin = installation.setUp()
        installation.whileServed("log-items") {
          server =>
            val address = addressOf(server)
            def loginPageStatus: Int = requests.get(address + Urls.Session.login(), check = false).statusCode

            val started = start(server, admin.username.toUpperCase)
            started.statusCode shouldBe 302
            started.headers("location").head shouldBe Urls.Page.home()

            eventually(server.output should include("The step was made to fail"))
            installation.state should matchPattern { case DatabaseState.Behind(_, true) => }
            healthOf(server) shouldBe "migrating"

            // Repeated, as the server logs the failure a moment before it takes another Start
            eventually {
              start(server, admin.email.toUpperCase)
              s"${admin.persistedId}.* started the Migration".r.findAllIn(server.output) should have size 2
            }

            // Not with `eventually`, which would hide a refused connection by trying again
            val deadline = 60.seconds.fromNow
            val (health, loginPages) = Iterator
              .continually {
                Thread.sleep(20)
                (healthOf(server), loginPageStatus)
              }
              .takeWhile((_, loginPage) => loginPage != 200 && deadline.hasTimeLeft())
              .toList
              .unzip
            loginPages.toSet shouldBe Set(503)
            // In this order, though either can be too short to be seen
            health shouldBe List("migrating", "starting").flatMap(status => health.filter(_ == status))
            loginPageStatus shouldBe 200
            healthOf(server) shouldBe "ok"

            addressOf(server) shouldBe address
            server.output shouldNot include(PASSWORD)
        }
        installation.state shouldBe DatabaseState.Current
    }
  }

  test("A stop saves the batch under way, and the next start goes on from there without an Admin") {

    /**
     * Setup:
     *
     * A database at the app's own schema version that is set up, and a build with two versions more. An Admin starts the
     * Migration. While the first batch of its first data step is done but not saved, the server gets a SIGTERM. Then the build is
     * started again, and held at the next batch for a while. A page listens to the feed of each process.
     *
     * Assertions:
     *
     * The first process waits for the batch, which is saved, and begins no other. It then ends with the status of a SIGTERM and
     * no error in its log. The Migration is still under way. The second process finishes it with no Start, and serves the app.
     * Every script and every batch ran once.
     *
     * The first page is told of no item of the batch before it is saved, and of no failure. The second one is told of all the
     * steps, with the items that the step had before the stop, and that it went on from there. Its last message says that the app
     * is starting. Then its socket closes, with a code after which a page connects again.
     *
     * Edge cases:
     *
     * After the stop, the copy of the database is reported as finished, with its file name and no times.
     */
    val hold = Files.createTempFile("migration-hold", "")
    try
      withInstallation {
        installation =>
          val admin = installation.setUp()
          installation.whileServed(s"log-items=$hold") {
            server =>
              start(server, admin.username).statusCode shouldBe 302
              eventually(server.output should include(LaterApp.HOLDING))
              // The counts are reported a moment after the step begins
              val held = eventually {
                val message = ujson.read(feedOf(server).next())
                message("steps")(2)("total").num shouldBe 5
                message
              }
              stepsIn(held).map(_._3) shouldBe List("finished", "finished", "running", "waiting", "waiting")
              held("steps")(2)("done").num shouldBe 0
              val page = feedOf(server)

              server.process.destroy()
              eventually(server.output should include("to finish"))
              Files.delete(hold)

              val (exitCode, output) = server.await(30.seconds)
              withClue(output) {
                exitCode shouldBe 128 + 15
                output shouldNot include("ERROR")
              }
              page.messages.asScala.map(ujson.read(_)("state").str).toSet shouldBe Set("running")
          }
          Files.createFile(hold)
          val beforeStop = List("add-log" -> 0, "log-items" -> 2)
          installation.stepLog shouldBe beforeStop
          installation.state should matchPattern { case DatabaseState.Behind(_, true) => }

          installation.whileServed(s"log-items=$hold") {
            server =>
              eventually(server.output should include(LaterApp.HOLDING))
              val page = feedOf(server)
              val resumed = ujson.read(page.next())
              stepsIn(resumed) shouldBe List(
                (None, "snapshot", "finished"),
                (Some(11), "add-log", "finished"),
                (Some(11), "log-items", "running"),
                (Some(12), "write-files", "waiting"),
                (Some(12), "finish-log", "waiting")
              )
              resumed("snapshot").str should startWith("altitude-v10-")
              resumed("steps")(0)("started_at") shouldBe ujson.Null
              val step = resumed("steps")(2)
              List("done", "total", "resumed_from").map(step(_).num) shouldBe List(2, 5, 2)
              step("resumed_at").num should be > step("started_at").num

              Files.delete(hold)
              page.closedWith.get(60, TimeUnit.SECONDS) shouldBe 1012
              val last = ujson.read(page.messages.asScala.last)
              last("state").str shouldBe "starting"
              stepsIn(last).map(_._3).toSet shouldBe Set("finished")
              eventually(requests.get(addressOf(server) + Urls.Session.login(), check = false).statusCode shouldBe 200)
          }
          installation.state shouldBe DatabaseState.Current
          installation.stepLog shouldBe beforeStop ++ List(
            "log-items" -> 4,
            "log-items" -> 5,
            "write-files" -> 2,
            "write-files" -> 4,
            "write-files" -> 5,
            "finish-log" -> 0)
      }
    finally Files.deleteIfExists(hold)
  }
}
