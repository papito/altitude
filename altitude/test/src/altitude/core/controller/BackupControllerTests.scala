package altitude.core.controller

import altitude.test.Markup.errorsIn
import altitude.test.Markup.plain
import altitude.test.Markup.valuesOf
import java.io.RandomAccessFile
import java.net.HttpCookie
import java.nio.file.Files
import java.nio.file.FileSystems
import java.nio.file.Path
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import altitude.core.App
import altitude.core.FieldConst
import altitude.core.Urls
import altitude.core.models.AccountType
import altitude.core.models.Permissions
import altitude.core.routes.web.partial.BackupController
import altitude.core.service.backup.Backup
import altitude.core.service.backup.BackupMarker

/** The Backup page: what an Admin enters on it, Back up now, and the Backups that it lists */
@DoNotDiscover class BackupControllerTests extends ControllerTestCore {
  private val F = FieldConst.Backup

  // Holds every directory that a test backs up to, and is deleted with the suite
  private var tempRoot: Path = scala.compiletime.uninitialized

  override def beforeAll(): Unit = {
    super.beforeAll()
    tempRoot = Files.createTempDirectory("altitude-backup-routes")
  }

  override def afterAll(): Unit =
    try FileUtils.deleteDirectory(tempRoot.toFile)
    finally super.afterAll()

  private def directory(): Path = Files.createTempDirectory(tempRoot, "backups").toRealPath()

  private def page(host: String, repoId: String): requests.Response =
    requests.get(s"$host/settings/backup/r/$repoId", cookies = testContext.cookies, check = false)

  private def fragment(host: String, repoId: String, name: String): requests.Response =
    requests.get(s"$host/htmx/backup/r/$repoId/$name", cookies = testContext.cookies, check = false)

  private def save(host: String, repoId: String, destination: String, changes: (String, String)*): requests.Response = {
    val entered = Map(
      F.DESTINATION -> destination,
      F.FORMAT -> "incremental",
      F.SCHEDULE_KIND -> "off",
      F.SCHEDULE_WEEKDAY -> "7",
      F.SCHEDULE_MINUTE -> "03:00",
      F.KEEP_COUNT -> "7") ++ changes
    postRows(s"$host/htmx/backup/r/$repoId", ujson.write(entered))
  }

  private def backUpNow(host: String, repoId: String): requests.Response =
    requests.post(
      s"$host/htmx/backup/r/$repoId/start",
      // Identity, because the client cannot read a compressed empty body (a 204)
      headers = Map("Accept-Encoding" -> "identity"),
      cookies = testContext.cookies,
      check = false
    )

  private def eventuallyEnded(eachTime: => Unit = ()): Unit =
    Eventually.eventually(Eventually.timeout(Span(60, Seconds)), Eventually.interval(Span(50, Millis))) {
      eachTime
      App.altitude.service.backup.status.underWay shouldBe None
    }: Unit

  test("The Backup page saves what an Admin enters, and says of each refused path what is wrong with it") {

    /**
     * Setup:
     *
     * An Admin, whose Library has an External folder. Nothing was saved on the Backup page yet.
     *
     * Assertions:
     *
     * Each path that cannot be used comes back in the form, with one error that is not the one of any other path. A valid form is
     * saved, and the page then shows its values. Each checkbox is checked only where it was sent.
     *
     * Edge cases:
     *
     * Where every field is wrong, each has its error. A body with no field at all is refused as such a form is.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val foreign = directory()
    BackupMarker.write(foreign, "another server")

    withServer(App) {
      host =>
        val refusedPaths = List(
          "",
          "backups",
          directory().resolve("missing").toString,
          Files.writeString(directory().resolve("file.txt"), "text").toString,
          App.altitude.dataPath,
          addExternalFolder("Drive").path,
          foreign.toString
        )
        val errors = for (path <- refusedPaths) yield withClue(s"[$path]: ") {
          val refused = save(host, repoId, path)
          refused.statusCode shouldBe 200
          refused.headers.get("hx-retarget").map(_.head) shouldBe Some("this")
          valuesOf(refused.text(), "value") should contain(path)
          val shown = errorsIn(refused.text())
          shown should have size 1
          shown.head
        }
        errors.distinct shouldBe errors

        def checkedIn(form: requests.Response): List[String] =
          List(F.LEAVES_OUT_PREVIEWS, F.INCLUDES_JSON_COPY)
            .filter(name => form.text().contains(s"""name="$name" value="true" checked"""))

        val allWrong = save(
          host,
          repoId,
          "backups",
          F.LEAVES_OUT_PREVIEWS -> "true",
          F.INCLUDES_JSON_COPY -> "true",
          F.FORMAT -> "tar",
          F.SCHEDULE_KIND -> "weekly",
          F.SCHEDULE_WEEKDAY -> "8",
          F.SCHEDULE_MINUTE -> "24:00",
          F.KEEP_COUNT -> "0"
        )
        errorsIn(allWrong.text()) should have size 5
        checkedIn(allWrong) shouldBe List(F.LEAVES_OUT_PREVIEWS, F.INCLUDES_JSON_COPY)
        errorsIn(postRows(s"$host/htmx/backup/r/$repoId", "{}").text()) should have size 4

        val destination = directory()
        checkedIn(save(host, repoId, destination.toString, F.INCLUDES_JSON_COPY -> "true")) shouldBe List(F.INCLUDES_JSON_COPY)
        val saved = save(
          host,
          repoId,
          destination.toString,
          F.LEAVES_OUT_PREVIEWS -> "true",
          F.FORMAT -> "archive",
          F.SCHEDULE_KIND -> "weekly",
          F.SCHEDULE_WEEKDAY -> "2",
          F.SCHEDULE_MINUTE -> "04:30",
          F.KEEP_COUNT -> "12"
        )
        saved.statusCode shouldBe 200
        saved.headers.get("hx-retarget") shouldBe None
        errorsIn(saved.text()) shouldBe empty

        val shown = page(host, repoId)
        shown.statusCode shouldBe 200
        (valuesOf(shown.text(), "value") should contain).allOf(destination.toString, "04:30", "12")
        checkedIn(shown) shouldBe List(F.LEAVES_OUT_PREVIEWS)
        for (chosen <- List("""value="archive" checked""", """value="weekly" selected""", """value="2" selected"""))
          shown.text() should include(chosen)
    }
  }

  test("The Backup page names the Libraries whose files no Backup has") {

    /**
     * Setup:
     *
     * An Admin with a Library on This server and one on an Object store.
     *
     * Assertions:
     *
     * The page's note on what to copy separately names the second Library alone. While both were on This server, it named none.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val remote = addLibrary("Studio Jones", testContext.user)

    withServer(App) {
      host =>
        def named =
          """(?s)<p[^>]*data-app-not-backed-up[^>]*>(.*?)</p>""".r.findFirstMatchIn(page(host, repoId).text()).map(_.group(1))
        named shouldBe None
        keepOnObjectStore(remote)
        named.get should include("Studio Jones")
        (named.get should not).include(testApp.service.repository.getById(repoId).name)
    }
  }

  test("Back up now makes a Backup that the page lists, and is refused while one runs or nothing was saved") {

    /**
     * Setup:
     *
     * An Admin and a directory for the Backups. For the second backup a named pipe stands in for its marker, as to read one waits
     * for a writer, so that backup runs until the test ends the wait.
     *
     * Assertions:
     *
     * Before the page is saved, Back up now is refused. Then it makes a Backup, which is listed with commands that restore it,
     * and that have no character that a shell reads. While the next one runs it is refused again, in other words, and the status
     * is read again by itself. Once no backup runs, it is not.
     *
     * Edge cases:
     *
     * A Backup that cannot be read is listed too, with no command. The backup that is held fails, as the pipe is no marker, and
     * the status says why.
     */
    assume(FileSystems.getDefault.supportedFileAttributeViews.contains("posix"), "Only these systems have named pipes")
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val destination = directory()
    def readsAgain(status: requests.Response): Boolean = status.text().contains("every[")

    withServer(App) {
      host =>
        val notSaved = backUpNow(host, repoId)
        notSaved.statusCode shouldBe 409

        save(host, repoId, destination.toString).statusCode shouldBe 200
        backUpNow(host, repoId).statusCode shouldBe 204
        eventuallyEnded()
        val List(made) = Backup.allIn(destination): @unchecked
        val damaged = Files.createDirectory(destination.resolve("altitude-20200101T000000Z"))
        Files.writeString(damaged.resolve(Backup.MANIFEST), "{")

        val listed = plain(fragment(host, repoId, "list").text())
        listed should include(s"--restore ${made.path}")
        for ((_, command) <- BackupController.restoreCommands(made)) command should fullyMatch.regex("[\\w ./-]+")
        listed should include(damaged.getFileName.toString)
        (listed should not).include(s"--restore $damaged")

        val marker = destination.resolve(BackupMarker.FILE)
        Files.delete(marker)
        new ProcessBuilder("mkfifo", marker.toString).start().waitFor() shouldBe 0
        try {
          backUpNow(host, repoId).statusCode shouldBe 204

          val refused = backUpNow(host, repoId)
          refused.statusCode shouldBe 409
          refused.headers("content-type").head should include("text/plain")
          refused.text() should not be notSaved.text()
          readsAgain(fragment(host, repoId, "status")) shouldBe true
        }
        // Opened both ways it waits for nobody, and ends a read that has begun, which the backup's may not have yet
        finally eventuallyEnded(new RandomAccessFile(marker.toFile, "rw").close())

        val ended = fragment(host, repoId, "status")
        readsAgain(ended) shouldBe false
        plain(ended.text()) should include(App.altitude.service.backup.status.lastEnded.flatMap(_.error).get)
    }
  }

  test("The nav marks the Backup page after a failed backup, to Admins alone, until one succeeds") {

    /**
     * Setup:
     *
     * An Admin who saved the Backup page, and a User with every Permission in the same Library. The first backup fails, as its
     * marker is gone.
     *
     * Assertions:
     *
     * After the failure the main page and a nav reload have the mark for the Admin. The save that writes the marker again leaves
     * it there, and the backup that then succeeds takes it away.
     *
     * Edge cases:
     *
     * The User sees neither the mark nor the entry that it is on.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)
    val user = testContext.persistUser()
    testContext.grant(user, testContext.repository, Permissions.all)
    val destination = directory()

    withServer(App) {
      host =>
        def navs(cookies: Map[String, HttpCookie]): List[String] =
          for (path <- List(s"r/$repoId", s"htmx/nav/r/$repoId")) yield {
            val response = requests.get(s"$host/$path", cookies = cookies, check = false)
            response.statusCode shouldBe 200
            response.text()
          }
        def marks: List[Boolean] = navs(testContext.cookies).map(_.contains("data-app-attention"))

        save(host, repoId, destination.toString).statusCode shouldBe 200
        Files.delete(destination.resolve(BackupMarker.FILE))
        backUpNow(host, repoId).statusCode shouldBe 204
        eventuallyEnded()
        marks shouldBe List(true, true)
        for (nav <- navs(cookiesOf(host, user))) {
          (nav should not).include("data-app-attention")
          (nav should not).include(Urls.Page.backup(repoId))
        }

        save(host, repoId, destination.toString).statusCode shouldBe 200
        marks shouldBe List(true, true)
        backUpNow(host, repoId).statusCode shouldBe 204
        eventuallyEnded()
        marks shouldBe List(false, false)
        navs(testContext.cookies).foreach(_ should include(Urls.Page.backup(repoId)))
    }
  }
}
