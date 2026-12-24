package altitude.core.controller

import altitude.test.SwitchableFileStores
import java.net.HttpCookie
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.App
import altitude.core.actors.ProgressWsActor
import altitude.core.models.AccountType
import altitude.core.models.ImportOutcome
import altitude.core.models.ImportSource
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Report
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.models.TaskState

@DoNotDiscover class ProgressControllerTests extends ControllerTestCore {

  private def feedPath(repoId: String): String = s"/progress/r/$repoId/feed"

  private def allBut(permission: Permission): Permissions = Permissions(Permissions.all.mask & ~permission.mask)

  test("The progress WebSocket refuses another origin, no login, a Library the account cannot see, and a Guest") {

    /**
     * Setup:
     *
     * A Library with a Guest and a User holding no Permission in it, and a User whose only grant is in another Library.
     *
     * Assertions:
     *
     * A handshake from another origin is a 403, one with no login a 401, one by the User with no grant in the Library a 404, and
     * one by the Guest a 403.
     *
     * Edge cases:
     *
     * The User holding no Permission connects, as the feed takes none.
     */
    val library = testContext.persistRepository()
    val path = feedPath(library.persistedId)

    withServer(App) {
      host =>
        val member = sessionOf(host, library, AccountType.User, Permissions.none)
        val guest = sessionOf(host, library, AccountType.Guest, Permissions.none)
        val stranger = sessionOf(host, testContext.persistRepository(), AccountType.User, Permissions.all)

        val refusals = List[(String, Map[String, HttpCookie], Option[String], Int)](
          ("another origin", member, Some("http://evil.example"), 403),
          ("no login", Map.empty, None, 401),
          ("no grant in the Library", stranger, None, 404),
          ("a Guest", guest, None, 403)
        )
        for ((who, cookies, origin, status) <- refusals) withClue(s"$who: ") {
          handshake(host, cookies, path, origin) shouldBe Left(status)
        }

        handshake(host, member, path).isRight shouldBe true
    }
  }

  test("The progress WebSocket shows an account only the task classes its Permissions allow") {

    /**
     * Setup:
     *
     * A Library with an upload, a scan of an External folder and a purge under way, each reported to the server's progress actor.
     * Three Users in it: one holding every Permission, one all but Import and one all but Purge.
     *
     * Assertions:
     *
     * Once the tasks are old enough to be shown, the first message of the User holding every Permission lists the three classes.
     * The User without Import gets no upload class, and the User without Purge no purge class.
     */
    val library = testContext.persistRepository()
    val path = feedPath(library.persistedId)

    for (
      (taskClass, phase) <- List(
        TaskClass.Upload -> TaskPhase.Importing,
        TaskClass.ExternalFolder -> TaskPhase.Scanning,
        TaskClass.Purge -> TaskPhase.Purging)
    )
      App.altitude.actorSystem ! ProgressWsActor.Reported(
        Report(
          id = UUID.randomUUID.toString,
          taskClass = taskClass,
          phase = phase,
          scope = TaskScope.Library(library.persistedId),
          label = None,
          done = 1,
          total = Some(10),
          state = TaskState.Running,
          seq = 1
        ))

    withServer(App) {
      host =>
        def classesShownTo(permissions: Permissions): List[String] = {
          val message = handshake(host, sessionOf(host, library, AccountType.User, permissions), path).toOption.get
          ujson.read(message)(Api.Field.Progress.CLASSES).arr.map(_(Api.Field.Progress.CLASS).str).toList
        }
        def classes(shown: TaskClass*): List[String] = shown.map(_.apiValue).toList

        eventually {
          classesShownTo(Permissions.all) shouldBe classes(TaskClass.Upload, TaskClass.ExternalFolder, TaskClass.Purge)
        }
        classesShownTo(allBut(Permission.Import)) shouldBe classes(TaskClass.ExternalFolder, TaskClass.Purge)
        classesShownTo(allBut(Permission.Purge)) shouldBe classes(TaskClass.Upload, TaskClass.ExternalFolder)
    }
  }

  test("The progress WebSocket shows an upload with its Import's ID, name and counts") {

    /**
     * Setup:
     *
     * A User logged in to a Library with only the Import Permission. On the server's instance, the User's upload "Holiday" opens,
     * expecting two files, and its first file settles.
     *
     * Assertions:
     *
     * Once the upload is old enough to be shown, the User's progress WebSocket lists one class, upload, with one task. The task
     * has the Import's ID and name, and shows one of two files done.
     */
    val repoId = loginAs(AccountType.User, Permissions.of(Permission.Import))
    // The server's instance: only its listeners reach the actor that holds the server's sockets
    val imports = App.altitude.service.imports
    val importId = imports.open(ImportSource.Upload, name = Some("Holiday"), expectedFiles = Some(2)).persistedId
    imports.settle(imports.addFile(importId, "sea.jpg", sizeBytes = 10).persistedId, ImportOutcome.Imported)

    withServer(App) {
      host =>
        val F = Api.Field.Progress
        eventually {
          val classes = ujson.read(handshake(host, testContext.cookies, feedPath(repoId)).toOption.get)(F.CLASSES).arr.toList
          classes.map(_(F.CLASS).str) shouldBe List(TaskClass.Upload.apiValue)
          classes
            .head(F.TASKS)
            .arr
            .toList
            .map(task => (task(F.ID).str, task(F.LABEL).str, task(F.DONE).num, task(F.TOTAL).num)) shouldBe
            List((importId, "Holiday", 1, 2))
        }
    }
  }

  test("The progress WebSocket says whether the Library's files can be reached, and tells of a change") {

    /**
     * Setup:
     *
     * A User logged in to a Library whose Object store does not answer, and later does.
     *
     * Assertions:
     *
     * The first message says that the files are out of reach, and names no reason. Once the Object store answers and has been
     * checked again, a further message says that they can be reached.
     */
    val path = feedPath(loginAs(AccountType.User, Permissions.none))
    cutOff(testContext.repository)
    def files(message: String): String = ujson.read(message)(Api.Field.Progress.FILES).str

    withServer(App) {
      host =>
        val socket = openSocket(host, testContext.cookies, path).toOption.get
        val first = socket.next()
        files(first) shouldBe "unreachable"
        (first should not).include("Object store")

        serverFileStores.answering(SwitchableFileStores.markerFor) {
          serverFileStores.checkAgain()
          // The push of the change to Unreachable may still have been due as the socket opened
          Iterator.continually(files(socket.next())).find(_ != "unreachable") shouldBe Some("reachable")
        }
        socket.socket.abort()
    }
  }

  test("An account's open progress WebSockets close when the account changes or its tokens are revoked") {

    /**
     * Setup:
     *
     * A User logged in to a Library without any Permission in it, with two progress WebSockets open. The account's version is
     * raised, then the User opens a third WebSocket and the account's tokens are revoked.
     *
     * Assertions:
     *
     * Raising the version closes both sockets with 1013 (try again later), and revoking the tokens closes the third with 1008
     * (policy violation).
     */
    val path = feedPath(loginAs(AccountType.User, Permissions.none))

    withServer(App)(host => assertSocketsCloseWithAccount(host, path))
  }
}
