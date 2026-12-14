package altitude.core.controller

import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ include, not, should, shouldBe }

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.models.Asset

@DoNotDiscover class AssetControllerTests extends ControllerTestCore {

  test("Move assets to folder via PUT endpoint") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "target-folder" and two imported assets in the root folder.
     *
     * Assertions:
     *
     * The move endpoint puts both assets in the folder, and neither ends up recycled.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val targetFolder = testApp.service.folder.add("target-folder")

        val asset1 = testContext.persistAsset()
        val asset2 = testContext.persistAsset()

        val assetIds = Seq(asset1.persistedId, asset2.persistedId)

        val payload = ujson.Obj(
          Api.Field.FOLDER_ID -> targetFolder.persistedId,
          Api.Field.ASSET_IDS -> assetIds
        )

        val response = requests.put(
          s"$host/api/asset/r/$repoId/move",
          cookies = testContext.cookies,
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(payload)
        )

        response.statusCode.shouldBe(200)

        val movedAsset1: Asset = testApp.service.asset.getById(asset1.persistedId)
        val movedAsset2: Asset = testApp.service.asset.getById(asset2.persistedId)

        movedAsset1.folderId.shouldBe(targetFolder.persistedId)
        movedAsset2.folderId.shouldBe(targetFolder.persistedId)
        movedAsset1.isRecycled.shouldBe(false)
        movedAsset2.isRecycled.shouldBe(false)
    }
  }

  test("Move assets to trash via DELETE endpoint") {

    /**
     * Setup:
     *
     * A logged-in user's repository with two imported assets.
     *
     * Assertions:
     *
     * A DELETE on the move endpoint recycles both assets.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val asset1 = testContext.persistAsset()
        val asset2 = testContext.persistAsset()

        val assetIds = Seq(asset1.persistedId, asset2.persistedId)

        val payload = ujson.Obj(
          Api.Field.ASSET_IDS -> assetIds
        )

        val response = requests.delete(
          s"$host/api/asset/r/$repoId/move",
          cookies = testContext.cookies,
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(payload)
        )

        response.statusCode.shouldBe(200)

        val recycledAsset1: Asset = testApp.service.asset.getById(asset1.persistedId)
        val recycledAsset2: Asset = testApp.service.asset.getById(asset2.persistedId)

        recycledAsset1.isRecycled.shouldBe(true)
        recycledAsset2.isRecycled.shouldBe(true)
    }
  }

  test("Moving recycled asset to folder should restore it") {

    /**
     * Setup:
     *
     * A logged-in user's repository with one imported asset, recycled before the request, and the folder "restore-folder".
     *
     * Assertions:
     *
     * Moving the recycled asset into the folder restores it there.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val asset = testContext.persistAsset()
        testApp.service.library.recycleAssets(Set(asset.persistedId))

        val recycledAsset: Asset = testApp.service.asset.getById(asset.persistedId)
        recycledAsset.isRecycled.shouldBe(true)

        val targetFolder = testApp.service.folder.add("restore-folder")

        val payload = ujson.Obj(
          Api.Field.FOLDER_ID -> targetFolder.persistedId,
          Api.Field.ASSET_IDS -> Seq(asset.persistedId)
        )

        val response = requests.put(
          s"$host/api/asset/r/$repoId/move",
          cookies = testContext.cookies,
          headers = Map("Content-Type" -> "application/json"),
          data = ujson.write(payload)
        )

        response.statusCode.shouldBe(200)

        val restoredAsset: Asset = testApp.service.asset.getById(asset.persistedId)
        restoredAsset.folderId.shouldBe(targetFolder.persistedId)
        restoredAsset.isRecycled.shouldBe(false)
    }
  }

  test("Restoring assets reports the restored ones and the ones whose content is live again") {

    /**
     * Setup:
     *
     * A logged-in user's repository with two recycled assets: one whose content exists nowhere else, and one whose same file is
     * imported again after it was recycled.
     *
     * Assertions:
     *
     * The restore endpoint answers the IDs it restored, and apart from them the IDs it left in the trash because their content is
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
        val duplicate: Asset = testApp.service.library.addAsset(dataAsset)

        testApp.service.library.recycleAssets(Set(restorable.persistedId, duplicate.persistedId))
        testApp.service.library.addAsset(secondCopy)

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

  test("Moving assets out of the trash reports the restored ones and the ones whose content is live again") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a live asset and two recycled ones: one whose content exists nowhere else, and one whose
     * same file is imported again after it was recycled. All three are moved into the folder "target-folder".
     *
     * Assertions:
     *
     * The move endpoint answers as the restore does: the IDs it restored out of the trash, and apart from them the IDs it left
     * there because their content is live again, which stay out of the folder.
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
        val duplicate: Asset = testApp.service.library.addAsset(dataAsset)

        testApp.service.library.recycleAssets(Set(restorable.persistedId, duplicate.persistedId))
        testApp.service.library.addAsset(secondCopy)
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

  test("Sorting a selection via the PUT endpoint takes its triaged assets out of Triage and answers how many") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "target-folder" and two triaged assets, one in the folder and one in no
     * folder; also a sorted asset and a triaged asset recycled from Triage. A second repository of theirs holds a triaged asset.
     * All five IDs are sent in one selection, with an ID no asset has.
     *
     * Assertions:
     *
     * The sort endpoint answers a JSON 200 saying 2 were sorted. The two triaged assets are out of triage, the one in the folder
     * still there and the one in no folder in the root folder.
     *
     * Edge cases:
     *
     * The other IDs are left out, not refused: the recycled asset stays triaged in the Trash, the sorted asset stays where it
     * was, and no row of the second repository changes. The same selection sent again says 0.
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
        ujson.read(response.text()) shouldBe ujson.Obj(Api.Field.Asset.SORTED -> 2)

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

  test("Assets are not moved into another repository's folder, nor into one that does not exist") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an imported asset in its root folder, and a second repository of theirs with the folder
     * "Eve's folder".
     *
     * Assertions:
     *
     * Through the first repository, moving the asset into "Eve's folder" or an unknown folder ID answers a JSON 404 without the
     * folder's name. No row of either repository changes.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val asset = testContext.insertAsset(testContext.makeAsset(repository = Some(repo)))
        val otherRepo = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherRepo)
        val eves = testApp.service.folder.add("Eve's folder")
        testApp.service.repository.switchContextToRepository(repo)
        val ownBefore = testContext.rowsOf(repo)
        val othersBefore = testContext.rowsOf(otherRepo)

        for (folderId <- List(java.util.UUID.randomUUID.toString, eves.persistedId)) withClue(s"[$folderId]: ") {
          val response = requests.put(
            s"$host/api/asset/r/$repoId/move",
            cookies = testContext.cookies,
            headers = Map("Content-Type" -> "application/json"),
            data = ujson.write(ujson.Obj(Api.Field.FOLDER_ID -> folderId, Api.Field.ASSET_IDS -> Seq(asset.persistedId))),
            check = false
          )

          response.statusCode shouldBe 404
          response.headers("content-type") shouldBe Seq("application/json")
          (response.text() should not).include("Eve")
        }

        testContext.rowsOf(repo) shouldBe ownBefore
        testContext.rowsOf(otherRepo) shouldBe othersBefore
    }
  }

  test("Assets are not moved into an External folder: a JSON refusal in its words, and nothing changes") {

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

  test("A move and a recycle of a selection leave its External assets and name them, and answer how many assets they took") {

    /**
     * Setup:
     *
     * A logged-in user's repository with the folder "target-folder", an asset, and two assets of an External folder. All three
     * are moved into the folder and then recycled, and the two External ones are alone.
     *
     * Assertions:
     *
     * The move answers one moved, none restored and no duplicate, and the recycle one recycled. Each names the two External
     * assets it left, by which the page keeps them picked. The asset is in the folder and then in the Trash. Of the External ones
     * alone each answers none and names the two, and changes no row. The External assets are as they were.
     *
     * Edge cases:
     *
     * Of the asset of the Library's own alone each names none.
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

        /** The answer, and apart from the rest of it the External assets it names, which come in any order */
        def send(method: String, assets: List[Asset], more: (String, ujson.Value)*): (ujson.Value, Set[String]) = {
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
          (ujson.Obj.from(answer), left.map(_.str).toSet)
        }
        def move(assets: List[Asset]) = send("PUT", assets, Api.Field.FOLDER_ID -> folder.persistedId)
        def recycle(assets: List[Asset]) = send("DELETE", assets)
        def moved(count: Int) = ujson.Obj("restored" -> ujson.Arr(), "duplicates" -> ujson.Arr(), "moved" -> count)
        def recycled(count: Int) = ujson.Obj("recycled" -> count)
        val left = external.map(_.persistedId).toSet

        val rows = testContext.rowsOf(repo)
        move(external) shouldBe (moved(0), left)
        recycle(external) shouldBe (recycled(0), left)
        testContext.rowsOf(repo) shouldBe rows

        move(own :: external) shouldBe (moved(1), left)
        stored(own).folderId shouldBe folder.persistedId
        move(List(own)) shouldBe (moved(1), Set.empty)
        recycle(own :: external) shouldBe (recycled(1), left)
        stored(own).isRecycled shouldBe true
        recycle(List(own)) shouldBe (recycled(0), Set.empty)
        external.map(stored) shouldBe before
    }
  }

  test("Restoring another repository's asset, or one that does not exist, is a JSON 404 that restores nothing") {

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
     * Moving, sorting, recycling, restoring and purging each answer a JSON 400 with the reason in `error` for a body that is no
     * JSON object or no JSON, a missing or non-array `assetIds`, an ID of no string, and an ID that is not a UUID (40 characters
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
}
