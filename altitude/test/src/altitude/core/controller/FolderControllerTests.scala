package altitude.core.controller

import java.nio.file.Path
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ include, not, should, shouldBe }

import altitude.core.App
import altitude.core.Const
import altitude.core.models.AccountType
import altitude.core.models.Folder
import altitude.core.models.Permissions
import altitude.core.util.Util

@DoNotDiscover class FolderControllerTests extends ControllerTestCore {

  test("Folder tree JSON carries recursive asset counts, of the triaged assets too only with triaged=true") {

    /**
     * Setup:
     *
     * A logged-in user's repository with folder1 and its child folder1_1: two imported assets in folder1_1, one in folder1, a
     * triaged asset moved into folder1_1, and one triaged asset outside any folder.
     *
     * Assertions:
     *
     * The folder tree API nests folder1_1 under folder1 under the root, and gives each folder its number of children and an asset
     * count that includes the assets of every folder below it. Asked with no `triaged`, the counts are of the sorted assets: two
     * in folder1_1, three in folder1 and the root. Asked with `triaged=true` they hold the triaged asset in folder1_1 too: three
     * in folder1_1, four in folder1 and the root.
     *
     * Edge cases:
     *
     * The triaged asset outside any folder is counted nowhere, not even in the root.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val folder1: Folder = testApp.service.folder.add("folder1")
        val folder1_1: Folder = testApp.service.folder.add("folder1_1", parentId = folder1.id)

        testContext.persistAsset(folder = Some(folder1_1))
        testContext.persistAsset(folder = Some(folder1_1))
        testContext.persistAsset(folder = Some(folder1))
        val movedIn = testContext.persistAsset(isTriaged = true)
        testApp.service.library.moveAssetsToFolder(Set(movedIn.persistedId), folder1_1.persistedId): Unit
        testContext.persistAsset(isTriaged = true)

        /** The tree's answer, with the root's, folder1's and folder1_1's counts */
        def countsOf(query: String): List[Int] = {
          val response = requests.get(s"$host/api/folder/r/$repoId/tree$query", cookies = testContext.cookies)

          response.statusCode shouldBe 200
          response.headers("content-type").head should include("application/json")

          val root = ujson.read(response.text())
          root("isRoot").bool shouldBe true

          val folder1Json = root("children")(0)
          folder1Json("id").str shouldBe folder1.persistedId
          folder1Json("numOfChildren").num shouldBe 1

          val folder1_1Json = folder1Json("children")(0)
          folder1_1Json("id").str shouldBe folder1_1.persistedId
          folder1_1Json("numOfChildren").num shouldBe 0

          List(root, folder1Json, folder1_1Json).map(_("numOfAssets").num.toInt)
        }

        countsOf("") shouldBe List(3, 3, 2)
        countsOf("?triaged=true") shouldBe List(4, 4, 3)
    }
  }

  test("The folder tree lists the Triaged folders only when asked with triaged=true, and every folder says whether it is one") {

    /**
     * Setup:
     *
     * A logged-in user's repository with Work, a folder of Browse, holding Plans, added in Browse, and Drafts, added in Triage;
     * and Trips, added in Triage, with Beach, added in Triage, below it.
     *
     * Assertions:
     *
     * Asked with no `triaged`, the folder tree API answers the root, Work and Plans, Work with one child, each with `isTriaged`
     * false. Asked with `triaged=true` it answers every folder: Drafts, Trips and Beach with `isTriaged` true, Work with two
     * children and Trips with one.
     *
     * Edge cases:
     *
     * `triaged=false` reads as none does. A `triaged` that is no boolean is a 400.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val folders = testApp.service.folder
        val work = folders.add("Work")
        folders.add("Plans", work.id)
        folders.add("Drafts", work.id, fromTriage = true)
        val trips = folders.add("Trips", fromTriage = true)
        folders.add("Beach", trips.id, fromTriage = true)

        def tree(params: Map[String, String]): requests.Response =
          requests.get(s"$host/api/folder/r/$repoId/tree", params = params, cookies = testContext.cookies, check = false)

        /** Each folder of the tree by its path, with its number of children and its triaged flag */
        def listed(node: ujson.Value, path: String = ""): Map[String, (Int, Boolean)] =
          node("children").arr.flatMap(child => listed(child, s"$path/${child("name").str}")).toMap +
            (path -> (node("numOfChildren").num.toInt, node("isTriaged").bool))

        for (params <- List(Map.empty[String, String], Map("triaged" -> "false"))) withClue(s"$params: ") {
          val response = tree(params)
          response.statusCode shouldBe 200
          listed(ujson.read(response.text())) shouldBe
            Map("" -> (1, false), "/Work" -> (1, false), "/Work/Plans" -> (0, false))
        }

        listed(ujson.read(tree(Map("triaged" -> "true")).text())) shouldBe Map(
          "" -> (2, false),
          "/Trips" -> (1, true),
          "/Trips/Beach" -> (0, true),
          "/Work" -> (2, false),
          "/Work/Drafts" -> (0, true),
          "/Work/Plans" -> (0, false))

        tree(Map("triaged" -> "maybe")).statusCode shouldBe 400
    }
  }

  test("The folder tree names the External folder of each folder of one, with its status on the top one, and no path or reason") {

    /**
     * Setup:
     *
     * A Library with four External folders: Archive, whose directory is available, with 2026 in it and Lisbon in that; Backup,
     * whose directory a scan found gone; Camera, paused because its owner is no Admin any more; and Drive, on a Removal hold.
     * Beside them Trips, a folder of the Library's own, and an Admin, a User with no Permission and a Guest of the Library,
     * logged in.
     *
     * Assertions:
     *
     * The folder tree API answers each of the three alike. Archive, 2026 and Lisbon name Archive's External folder, Backup,
     * Camera and Drive each its own, and the root and Trips none. The top folders alone have a status: available, unavailable,
     * paused and on hold. Neither the path of a directory, nor the reason of a status, nor the owner's ID is anywhere in the
     * answer.
     *
     * Edge cases:
     *
     * Asked with `triaged=true`, as in Triage, the Admin and the User are answered the same.
     */
    val library = testContext.persistRepository()
    val folders = testApp.service.folder
    val all = List("Archive", "Backup", "Camera", "Drive").map(addExternalFolder)
    val List(archive, backup, camera, drive) = all: @unchecked
    folders.ensurePath(archive.folderId, Seq("2026", "Lisbon"), archive.id)
    folders.add("Trips")
    val reasons = List(Const.ScannedDirectory.PATH_MISSING, Const.ScannedDirectory.OWNER_DEMOTED)
    testApp.txManager.withTransaction {
      testApp.DAO.externalFolder.setStatusReason(backup.persistedId, backup.path, Some(reasons.head)) shouldBe 1
      testApp.DAO.externalFolder.setPaused(camera.persistedId, isPaused = true, Some(reasons.last)) shouldBe 1
      testApp.DAO.externalFolder.setHeld(drive.persistedId, Some(Util.utcNow)) shouldBe 1
    }

    /** Each folder of the tree by its path, with the External folder it names and its status */
    def listed(node: ujson.Value, path: String = ""): Map[String, (Option[String], Option[String])] = {
      def text(key: String): Option[String] = node.obj.get(key).map(_.str)
      node("children").arr.flatMap(child => listed(child, s"$path/${child("name").str}")).toMap +
        (path -> (text("externalFolderId"), text("externalFolderStatus")))
    }

    withServer(App) {
      host =>
        val member = sessionOf(host, library, AccountType.User, Permissions.none)
        val admin = cookiesOf(host, testContext.persistAdmin())
        val guest = sessionOf(host, library, AccountType.Guest, Permissions.none)
        val asked =
          List("Admin" -> admin, "User" -> member, "Guest" -> guest).map((account, session) => (account, session, "")) :::
            List("Admin" -> admin, "User" -> member).map((account, session) => (account, session, "?triaged=true"))

        for ((account, session, query) <- asked) withClue(s"$account, [$query]: ") {
          val answer = requests.get(s"$host/api/folder/r/${library.persistedId}/tree$query", cookies = session).text()

          listed(ujson.read(answer)) shouldBe Map(
            "" -> (None, None),
            "/Archive" -> (archive.id, Some("available")),
            "/Archive/2026" -> (archive.id, None),
            "/Archive/2026/Lisbon" -> (archive.id, None),
            "/Backup" -> (backup.id, Some("unavailable")),
            "/Camera" -> (camera.id, Some("paused")),
            "/Drive" -> (drive.id, Some("on_hold")),
            "/Trips" -> (None, None)
          )
          val unsaid = reasons ::: archive.accountId :: all.map(_.path).map(Path.of(_).getFileName.toString)
          unsaid.foreach(answer should not include _)
        }
    }
  }
}
