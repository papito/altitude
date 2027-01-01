package altitude.core.controller

import java.net.HttpCookie
import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ include, not, should, shouldBe }

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.CaptureDateSource
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Repository

@DoNotDiscover class AssetControllerTests extends ControllerTestCore {

  private def takenAt(at: String, library: Repository): Asset =
    testContext.insertAsset(
      testContext.makeAsset(
        repository = Some(library),
        originalCreatedAt = Some(LocalDateTime.parse(at)),
        originalCreatedAtSource = Some(CaptureDateSource.ExifOriginal)))

  private def setDate(
      host: String,
      library: Repository,
      asset: Asset,
      form: ujson.Obj,
      cookies: Map[String, HttpCookie] = testContext.cookies): (Int, ujson.Value) = {
    val response = requests.put(
      s"$host/api/asset/r/${library.persistedId}/date-taken/${asset.persistedId}",
      cookies = cookies,
      headers = Map("Content-Type" -> "application/json"),
      data = ujson.write(form),
      check = false
    )
    (response.statusCode, ujson.read(response.text()))
  }

  test("Restore reports which assets returned and which already have live duplicates") {

    /**
     * Setup:
     *
     * A logged-in user's repository with two recycled assets: one whose content exists nowhere else, and one whose file is
     * imported again after it was recycled.
     *
     * Assertions:
     *
     * The restore endpoint answers the IDs it restored and, separately, the IDs it left in the trash because their content is
     * live again.
     *
     * Edge cases:
     *
     * A copy of a file imported after the first was recycled keeps the first from being restored.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val restorable = testContext.persistAsset()

        val dataAsset = testContext.makeAssetWithData()
        val secondCopy = dataAsset.copy(path = testApp.service.staging.stageCopy(dataAsset.path))
        val duplicate: Asset = testContext.addAsset(dataAsset)

        testApp.service.library.recycleAssets(Set(restorable.persistedId, duplicate.persistedId))
        testContext.addAsset(secondCopy)

        val payload = ujson.Obj(Api.Field.ASSET_IDS -> Seq(restorable.persistedId, duplicate.persistedId))

        val response = requests.put(
          s"$host/api/asset/r/$repoId/restore",
          cookies = testContext.cookies,
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(payload)
        )

        response.statusCode.shouldBe(200)
        val json = ujson.read(response.text())
        json(Api.Field.Asset.RESTORED).arr.map(_.str).toList.shouldBe(List(restorable.persistedId))
        json(Api.Field.Asset.DUPLICATES).arr.map(_.str).toList.shouldBe(List(duplicate.persistedId))
    }
  }

  test("Moving assets out of Trash reports which assets returned and which already have live duplicates") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a live asset and two recycled ones: one whose content exists nowhere else, and one whose
     * file is imported again after it was recycled. All three are moved into the folder "target-folder".
     *
     * Assertions:
     *
     * The move endpoint answers as the restore does: the IDs it restored out of the trash and, separately, the IDs it left there
     * because their content is live again, which stay out of the folder.
     *
     * Edge cases:
     *
     * The live asset moves and is in neither list.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val live = testContext.persistAsset()
        val restorable = testContext.persistAsset()

        val dataAsset = testContext.makeAssetWithData()
        val secondCopy = dataAsset.copy(path = testApp.service.staging.stageCopy(dataAsset.path))
        val duplicate: Asset = testContext.addAsset(dataAsset)

        testApp.service.library.recycleAssets(Set(restorable.persistedId, duplicate.persistedId))
        testContext.addAsset(secondCopy)
        val targetFolder = testApp.service.folder.add("target-folder")

        val payload = ujson.Obj(
          Api.Field.FOLDER_ID -> targetFolder.persistedId,
          Api.Field.ASSET_IDS -> Seq(live.persistedId, restorable.persistedId, duplicate.persistedId))

        val response = requests.put(
          s"$host/api/asset/r/$repoId/move",
          cookies = testContext.cookies,
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(payload),
          check = false
        )

        response.statusCode.shouldBe(200)
        val json = ujson.read(response.text())
        json(Api.Field.Asset.RESTORED).arr.map(_.str).toList.shouldBe(List(restorable.persistedId))
        json(Api.Field.Asset.DUPLICATES).arr.map(_.str).toList.shouldBe(List(duplicate.persistedId))
        List(live, restorable).foreach(
          asset =>
            (testApp.service.asset.getById(asset.persistedId): Asset).folderId shouldBe
              targetFolder.persistedId)
        (testApp.service.asset.getById(duplicate.persistedId): Asset).isRecycled.shouldBe(true)
    }
  }

  test("The PUT endpoint sorts picked assets out of Triage and reports how many were sorted") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "target-folder" and two triaged assets, one in the folder and one in no
     * folder; also a sorted asset and a triaged asset recycled from Triage. A second repository of theirs holds a triaged asset.
     * All five IDs are sent in one selection, with an ID no asset has.
     *
     * Assertions:
     *
     * The sort endpoint answers a JSON 200 saying 2 were sorted and naming an Undo. The two triaged assets are out of triage, the
     * one in the folder still there and the one in no folder in the root folder.
     *
     * Edge cases:
     *
     * The other IDs are left out, not refused: the recycled asset stays triaged in the Trash, the sorted asset stays where it
     * was, and no row of the second repository changes. The same selection sent again says 0 and names no Undo.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val folder = testApp.service.folder.add("target-folder")
        val inFolder = testContext.insertAsset(testContext.makeAsset(folder = Some(folder), isTriaged = true))
        val folderless = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
        val sorted = testContext.insertAsset()
        val recycled = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
        testApp.service.library.recycleAssets(Set(recycled.persistedId))

        val otherRepo = testContext.persistRepository()
        testContext.grant(testContext.user, otherRepo)
        testApp.service.repository.switchContextToRepository(otherRepo)
        val theirs = testContext.insertAsset(testContext.makeAsset(repository = Some(otherRepo), isTriaged = true))
        testApp.service.repository.switchContextToRepository(repo)
        val othersBefore = testContext.rowsOf(otherRepo)

        val selection =
          Seq(inFolder, folderless, sorted, recycled, theirs).map(_.persistedId) :+ java.util.UUID.randomUUID.toString
        def sort() = requests.put(
          s"$host/api/asset/r/$repoId/sort",
          cookies = testContext.cookies,
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(ujson.Obj(Api.Field.ASSET_IDS -> selection)),
          check = false
        )

        val response = sort()
        response.statusCode shouldBe 200
        response.headers("content-type").head should include("application/json")
        val answer = ujson.read(response.text()).obj
        answer(Api.Field.Asset.SORTED).num shouldBe 2
        answer.contains(Api.Field.Undo.UNDO) shouldBe true

        def stored(asset: Asset): Asset = testApp.service.asset.getById(asset.persistedId)
        (stored(inFolder).isTriaged, stored(inFolder).folderId) shouldBe (false, folder.persistedId)
        (stored(folderless).isTriaged, stored(folderless).folderId) shouldBe (false, repo.rootFolderId)
        (stored(recycled).isTriaged, stored(recycled).isRecycled) shouldBe (true, true)
        stored(sorted).folderId shouldBe sorted.folderId
        testContext.rowsOf(otherRepo) shouldBe othersBefore

        ujson.read(sort().text()) shouldBe ujson.Obj(Api.Field.Asset.SORTED -> 0)
    }
  }

  test("Assets in a repository the user cannot see cannot be recycled") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and a second user's repository holding one asset.
     *
     * Assertions:
     *
     * Recycling that asset through the second user's repository is a JSON 404, and the asset stays live.
     */
    testContext.persistRepository()
    login()

    val stranger = testContext.persistUser()
    val strangersRepo = testContext.persistRepository()
    testContext.grant(stranger, strangersRepo)
    testApp.service.repository.switchContextToRepository(strangersRepo)
    testApp.service.user.switchContextToUser(stranger)
    val foreign = testContext.persistAsset(repository = Some(strangersRepo), user = Some(stranger))

    withServer(App) {
      host =>
        val response = requests.delete(
          s"$host/api/asset/r/${strangersRepo.persistedId}/move",
          cookies = testContext.cookies,
          data = ujson.write(ujson.Obj(Api.Field.ASSET_IDS -> Seq(foreign.persistedId))),
          check = false
        )

        response.statusCode.shouldBe(404)
        response.headers("content-type").head.shouldBe("application/json")
    }

    testApp.service.repository.switchContextToRepository(strangersRepo)
    (testApp.service.asset.getById(foreign.persistedId): Asset).isRecycled.shouldBe(false)
  }

  test("Moving assets into an External folder returns a JSON error and changes nothing") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a sorted asset and one in the Trash, and the External folder "Archive" with the folder
     * "Scans" in it.
     *
     * Assertions:
     *
     * Moving the assets into Archive or into Scans answers the JSON 400 of a refused operation, saying that an External folder
     * cannot be changed here. No row changes.
     */
    val repo = testContext.persistRepository()
    login()

    withServer(App) {
      host =>
        val assets = List.fill(2)(testContext.insertAsset().persistedId)
        testApp.service.library.recycleAssets(Set(assets.last))
        val external = addExternalFolder("Archive")
        val scans = testApp.service.folder.ensurePath(external.folderId, Seq("Scans"), external.id)
        val before = testContext.rowsOf(repo)

        for (folderId <- List(external.folderId, scans.persistedId)) withClue(s"[$folderId]: ") {
          val response = requests.put(
            s"$host/api/asset/r/${repo.persistedId}/move",
            cookies = testContext.cookies,
            headers = Map("Content-Type" -> "application/json"),
            data = ujson.write(ujson.Obj(Api.Field.FOLDER_ID -> folderId, Api.Field.ASSET_IDS -> assets)),
            check = false
          )

          response.statusCode shouldBe 400
          ujson.read(response.text())(Api.Field.ERROR).str shouldBe Const.Msg.Err.EXTERNAL_FOLDER_READ_ONLY
          testContext.rowsOf(repo) shouldBe before
        }
    }
  }

  test("Move and recycle skip External assets and report which were skipped and how many were affected") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "target-folder", an asset, and two assets of an External folder. The two
     * External ones, and then all three, are moved into the folder and recycled.
     *
     * Assertions:
     *
     * For all three, the move answers one moved, none restored and no duplicates, and the recycle one recycled. Each names the
     * two External assets it skipped, so that the page keeps them picked, and an Undo. The asset is in the folder and then in the
     * Trash. For the External ones alone, each answers none, names the two and no Undo, and changes no row. The External assets
     * are unchanged.
     *
     * Edge cases:
     *
     * For the Library's own asset alone, each names none. As it is in the folder or in the Trash already, there is no Undo
     * either.
     */
    val repo = testContext.persistRepository()
    login()

    withServer(App) {
      host =>
        val folder = testApp.service.folder.add("target-folder")
        val own = testContext.insertAsset()
        val external = addExternalAssets(addExternalFolder("Archive"), 2)
        def stored(asset: Asset): Asset = testApp.service.asset.getById(asset.persistedId)
        val before = external.map(stored)

        /** The answer and, separately, the External assets it names, in any order, and whether it names an Undo */
        def send(method: String, assets: List[Asset], more: (String, ujson.Value)*): (ujson.Value, Set[String], Boolean) = {
          val body = ujson.Obj(Api.Field.ASSET_IDS -> assets.map(_.persistedId))
          body.value ++= more
          val response = requests.send(method)(
            s"$host/api/asset/r/${repo.persistedId}/move",
            cookies = testContext.cookies,
            headers = Map("Content-Type" -> "application/json"),
            data = ujson.write(body),
            check = false
          )
          response.statusCode shouldBe 200
          val answer = ujson.read(response.text()).obj
          val left = answer.remove("external").get.arr
          val undo = answer.remove("undo")
          (ujson.Obj.from(answer), left.map(_.str).toSet, undo.isDefined)
        }
        def move(assets: List[Asset]) = send("PUT", assets, Api.Field.FOLDER_ID -> folder.persistedId)
        def recycle(assets: List[Asset]) = send("DELETE", assets)
        def moved(count: Int) = ujson.Obj("restored" -> ujson.Arr(), "duplicates" -> ujson.Arr(), "moved" -> count)
        def recycled(count: Int) = ujson.Obj("recycled" -> count)
        val left = external.map(_.persistedId).toSet

        val rows = testContext.rowsOf(repo)
        move(external) shouldBe (moved(0), left, false)
        recycle(external) shouldBe (recycled(0), left, false)
        testContext.rowsOf(repo) shouldBe rows

        move(own :: external) shouldBe (moved(1), left, true)
        stored(own).folderId shouldBe folder.persistedId
        move(List(own)) shouldBe (moved(1), Set.empty, false)
        recycle(own :: external) shouldBe (recycled(1), left, true)
        stored(own).isRecycled shouldBe true
        recycle(List(own)) shouldBe (recycled(0), Set.empty, false)
        external.map(stored) shouldBe before
    }
  }

  test("Restoring an unknown asset or an asset in another Library returns JSON 404 and restores nothing") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a recycled asset, and a second repository of theirs with a recycled asset.
     *
     * Assertions:
     *
     * Through the first repository, restoring the user's asset together with the other repository's, or with an unknown asset ID,
     * answers a JSON 404 without the other asset's file name. No row of either repository changes.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val mine = testContext.insertAsset(testContext.makeAsset(repository = Some(repo)))
        testApp.service.library.recycleAssets(Set(mine.persistedId))
        val otherRepo = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherRepo)
        val theirs = testContext.insertAsset(testContext.makeAsset(repository = Some(otherRepo)))
        testApp.service.library.recycleAssets(Set(theirs.persistedId))
        testApp.service.repository.switchContextToRepository(repo)
        val ownBefore = testContext.rowsOf(repo)
        val othersBefore = testContext.rowsOf(otherRepo)

        for (otherId <- List(java.util.UUID.randomUUID.toString, theirs.persistedId)) withClue(s"[$otherId]: ") {
          val response = requests.put(
            s"$host/api/asset/r/$repoId/restore",
            cookies = testContext.cookies,
            headers = Map("Content-Type" -> "application/json"),
            data = ujson.write(ujson.Obj(Api.Field.ASSET_IDS -> Seq(mine.persistedId, otherId))),
            check = false
          )

          response.statusCode shouldBe 404
          response.headers("content-type") shouldBe Seq("application/json")
          (response.text() should not).include(theirs.fileName)
        }

        testContext.rowsOf(repo) shouldBe ownBefore
        testContext.rowsOf(otherRepo) shouldBe othersBefore
    }
  }

  test("A malformed body, or an ID that is not a UUID, is a JSON 400 on every asset route and changes nothing") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a live asset, a recycled one, a triaged one and the folder "target-folder".
     *
     * Assertions:
     *
     * Moving, sorting, recycling, restoring and purging each answer a JSON 400 with the reason in `error` for a body that is not
     * JSON or not an object, a missing or non-array `assetIds`, a non-string ID, and an ID that is not a UUID (40 characters
     * among them, which overflow `CHAR(36)` on PostgreSQL); a move also for a missing folder or one that is not a UUID. No asset
     * moves, leaves or enters the trash, leaves triage, or is purged.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val live = testContext.persistAsset()
        val recycled = testContext.persistAsset()
        testApp.service.library.recycleAssets(Set(recycled.persistedId))
        val triaged = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
        val folderId = testApp.service.folder.add("target-folder").persistedId

        def send(method: String, route: String, data: String) =
          requests.send(method)(
            s"$host/api/asset/r/$repoId/$route",
            cookies = testContext.cookies,
            headers = Map("Content-Type" -> "application/json"),
            data = data,
            check = false)

        val routes = List("PUT" -> "move", "PUT" -> "sort", "DELETE" -> "move", "PUT" -> "restore", "DELETE" -> "purge")
        def withIds(ids: ujson.Value) = ujson.Obj(Api.Field.FOLDER_ID -> folderId, Api.Field.ASSET_IDS -> ids)
        val malformed = List("[]", "1", "{", "not json") ++ List(
          ujson.Obj(Api.Field.FOLDER_ID -> folderId),
          withIds(ujson.Str(live.persistedId)),
          withIds(ujson.Arr(1)),
          withIds(ujson.Arr(live.persistedId, "not-a-uuid")),
          withIds(ujson.Arr(triaged.persistedId, "not-a-uuid")),
          withIds(ujson.Arr(recycled.persistedId, "x" * 40))
        ).map(ujson.write(_))
        val badFolders = List(
          ujson.Obj(Api.Field.ASSET_IDS -> Seq(live.persistedId)),
          ujson.Obj(Api.Field.FOLDER_ID -> "not-a-uuid", Api.Field.ASSET_IDS -> Seq(live.persistedId))
        ).map(ujson.write(_))

        val refusals = routes.flatMap((method, route) => malformed.map((method, route, _))) ++
          badFolders.map(("PUT", "move", _))
        refusals.foreach {
          (method, route, data) =>
            withClue(s"$method $route $data: ") {
              val response = send(method, route, data)
              response.statusCode shouldBe 400
              response.headers("content-type").head should include("application/json")
              ujson.read(response.text())("error").str.nonEmpty shouldBe true
            }
        }

        val liveNow: Asset = testApp.service.asset.getById(live.persistedId)
        val recycledNow: Asset = testApp.service.asset.getById(recycled.persistedId)
        (liveNow.isRecycled, liveNow.folderId) shouldBe (false, live.folderId)
        recycledNow.isRecycled shouldBe true
        val triagedNow: Asset = testApp.service.asset.getById(triaged.persistedId)
        (triagedNow.isTriaged, triagedNow.isRecycled, triagedNow.folderId) shouldBe (true, false, "")
    }
  }

  test("Setting the date of the primary of a Stack changes that asset alone, and keeps its seconds") {

    /**
     * Setup:
     *
     * A logged-in user's Library with a Stack of two assets, each taken at a known time to the second.
     *
     * Assertions:
     *
     * A new day sent for the primary, with the hour and minute it has, answers that 1 asset changed and names an Undo. The
     * primary keeps its seconds on the new day, and the asset that the Stack hides keeps its date.
     *
     * Edge cases:
     *
     * The same values sent again answer that none changed, and name no Undo. A blank time stores the day alone.
     */
    val library = testContext.persistRepository()
    login()

    withServer(App) {
      host =>
        val List(primary, hidden) = List.fill(2)(takenAt("2024-07-04T08:09:10", library)): @unchecked
        testApp.service.stack.stack(List(primary, hidden).map(_.persistedId))
        def dateOf(asset: Asset) = {
          val stored: Asset = testApp.service.asset.getById(asset.persistedId)
          (stored.originalCreatedAt, stored.originalCreatedAtSource)
        }
        def stored(at: String, source: CaptureDateSource) = (Some(LocalDateTime.parse(at)), Some(source))
        val newDay = ujson.Obj(Api.Field.TAKEN_DATE -> "2023-01-02", Api.Field.TAKEN_TIME -> "08:09")

        val (status, answer) = setDate(host, library, primary, newDay)

        (status, answer("changed").num) shouldBe (200, 1)
        answer.obj.contains(Api.Field.Undo.UNDO) shouldBe true
        dateOf(primary) shouldBe stored("2023-01-02T08:09:10", CaptureDateSource.Manual)

        setDate(host, library, primary, newDay) shouldBe (200, ujson.Obj("changed" -> 0))

        newDay(Api.Field.TAKEN_TIME) = ""
        setDate(host, library, primary, newDay)._1 shouldBe 200
        dateOf(primary) shouldBe stored("2023-01-02T00:00", CaptureDateSource.ManualDateOnly)
        dateOf(hidden) shouldBe stored("2024-07-04T08:09:10", CaptureDateSource.ExifOriginal)
    }
  }

  test("A refused date, a missing Permission and an asset of another Library each leave every date as it was") {

    /**
     * Setup:
     *
     * A logged-in user's Library with a dated asset, and a second Library of theirs with another. One more account holds every
     * Permission in the first Library but Edit metadata.
     *
     * Assertions:
     *
     * A missing date, a blank one, one that no calendar has and a time that no clock shows are each a JSON 400 with a reason. The
     * account without Edit metadata gets a 403. The second Library's asset, sent through the first, is a 404. No row of either
     * Library changes.
     *
     * Edge cases:
     *
     * An asset ID that is not a UUID is a 400 too.
     */
    val library = testContext.persistRepository()
    login()

    withServer(App) {
      host =>
        val mine = takenAt("2024-07-04T08:09:10", library)
        val otherLibrary = testContext.persistRepository()
        testContext.grant(testContext.user, otherLibrary)
        testApp.service.repository.switchContextToRepository(otherLibrary)
        val theirs = takenAt("2024-07-04T08:09:10", otherLibrary)
        testApp.service.repository.switchContextToRepository(library)
        val others = Permissions.of(Permission.values.filterNot(_ == Permission.EditMetadata)*)
        val organizer = sessionOf(host, library, AccountType.User, others)
        val before = List(library, otherLibrary).map(testContext.rowsOf)

        def form(date: String, time: String = "") = ujson.Obj(Api.Field.TAKEN_DATE -> date, Api.Field.TAKEN_TIME -> time)
        val valid = form("2023-01-02", "08:09")

        for (refused <- List(ujson.Obj(), form(""), form("2023-02-30"), form("2023-01-02", "25:00"))) withClue(s"$refused: ") {
          val (status, answer) = setDate(host, library, mine, refused)
          status shouldBe 400
          answer(Api.Field.ERROR).str.nonEmpty shouldBe true
        }
        setDate(host, library, mine.copy(id = Some("not-a-uuid")), valid)._1 shouldBe 400
        setDate(host, library, mine, valid, organizer)._1 shouldBe 403
        setDate(host, library, theirs, valid)._1 shouldBe 404

        List(library, otherLibrary).map(testContext.rowsOf) shouldBe before
    }
  }
}
