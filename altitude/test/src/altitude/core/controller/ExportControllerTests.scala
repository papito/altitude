package altitude.core.controller

import altitude.test.Archives.unpacked
import altitude.test.IntegrationTestUtil
import altitude.test.InterceptedHttp
import altitude.test.Markup.checkedIn
import altitude.test.Markup.hiddenFieldsOf
import altitude.test.Markup.plain
import altitude.test.Markup.radiosIn
import altitude.test.Markup.valuesOf
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpCookie
import java.net.URLConnection
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.EditRecipe
import altitude.core.models.Feature
import altitude.core.models.Permissions
import altitude.core.models.SeenVersion
import altitude.core.routes.ArchiveFormat
import altitude.core.routes.decorators.SMALL_BODY_BYTES
import altitude.core.util.ExportLayout

@DoNotDiscover class ExportControllerTests extends ControllerTestCore {
  private val fields = Api.Field.Search
  private val ofBrowse = Map(fields.VIEW -> Const.Search.View.DEFAULT)
  private val ofTriage = Map(fields.VIEW -> Const.Search.View.TRIAGE)
  private val ofTrash = Map(fields.VIEW -> Const.Search.View.TRASHBIN)

  private val files = ExportLayout.Files.apiValue
  private val tree = ExportLayout.Tree.apiValue
  private val zip = ArchiveFormat.Zip.apiValue
  private val tar = ArchiveFormat.Tar.apiValue
  private val separate = ArchiveFormat.SEPARATE_FILES

  private def repoId: String = testContext.repositories.head.persistedId

  private def picking(assets: Asset*): Map[String, String] =
    Map(Api.Field.ASSET_IDS -> assets.map(_.persistedId).mkString(","))

  /** What a folder's menu sends of it */
  private def ofFolder(folderId: String): Map[String, String] =
    ofBrowse ++ Map(fields.FOLDER_ID -> folderId, Api.Field.Export.FROM_FOLDER -> "true")

  private def textOf(scope: Map[String, String]): String = ujson.write(ujson.Obj.from(scope.view.mapValues(ujson.Str(_))))

  private def dialogOf(host: String, scope: Map[String, String]): requests.Response = dialogOf(host, textOf(scope))

  private def dialogOf(host: String, scope: String): requests.Response = sent(host + Urls.Export.dialog(repoId), scope)

  /** What the page asks before it starts a download. `scope` is the text of the dialog's hidden field. */
  private def checkOf(host: String, scope: String): requests.Response =
    sent(host + Urls.Export.check(repoId), textOf(Map(Api.Field.Export.SCOPE -> scope)))

  private def sent(url: String, json: String): requests.Response =
    requests.post(
      url,
      headers = Map("Content-Type" -> "application/json"),
      data = json,
      cookies = testContext.cookies,
      check = false)

  /** The answer to the dialog's form, sent as a browser sends it. `scope` is the text of its hidden field. */
  private def archiveOf(
      host: String,
      scope: String,
      layout: String = files,
      format: String = zip,
      cookies: Map[String, HttpCookie] = testContext.cookies): requests.Response =
    val form = Map(Api.Field.Export.SCOPE -> scope, Api.Field.Export.LAYOUT -> layout, Api.Field.Export.FORMAT -> format)
    requests.post(host + Urls.Export.archive(repoId), data = form, cookies = cookies, check = false)

  private def fileOf(
      host: String,
      assetId: String,
      cookies: Map[String, HttpCookie] = testContext.cookies,
      params: Map[String, String] = Map.empty): requests.Response =
    requests.get(s"$host/export/r/$repoId/file/$assetId", params = params, cookies = cookies, check = false)

  private def originalOf(asset: Asset): Path = testContext.storedFile(asset)

  /** The text that the dialog hands on to its form */
  private def scopeIn(dialog: requests.Response): String =
    dialog.statusCode shouldBe 200
    hiddenFieldsOf(dialog.text()).toMap.apply(Api.Field.Export.SCOPE)

  /** The bytes of an answer that a browser saves under this name, and does not keep in its cache. The client accepts gzip. */
  private def saved(response: requests.Response, name: String): Array[Byte] =
    response.statusCode shouldBe 200
    response.headers("content-disposition").head should startWith(s"""attachment; filename="$name"""")
    response.headers("cache-control") shouldBe Seq("no-store")
    response.headers("x-content-type-options") shouldBe Seq("nosniff")
    response.headers.get("content-encoding") shouldBe None
    response.bytes

  /** The text of a refusal, which a browser does not save as a file */
  private def refused(response: requests.Response, status: Int): String =
    response.statusCode shouldBe status
    response.headers("content-type").head should startWith("text/plain")
    response.headers.get("content-disposition") shouldBe None
    response.text()

  private def urlsIn(dialog: String): Option[Set[String]] =
    valuesOf(dialog, "data-app-export-files").headOption.map(ujson.read(_).arr.map(_.str).toSet)

  private def offersSeparateFiles(dialog: String): Boolean =
    radiosIn(dialog) should contain(separate)
    s"""value="$separate"[^>]* disabled""".r.findFirstIn(dialog).isEmpty

  test("The dialog's form downloads a folder or a selection as a named archive, in the chosen layout") {

    /**
     * Setup:
     *
     * A folder in another one, with an asset, and an asset of the root folder.
     *
     * Assertions:
     *
     * The form that each dialog hands on is answered an archive to save: a tree of the inner folder as a zip and a tar with the
     * folder's name, and the two assets picked, as files, under the Library's name and the date. A tree of the root folder has
     * that name too, and holds the whole Library. Each has the expected paths, and none is gzipped.
     *
     * Edge cases:
     *
     * The assets are picked with 2,000 that are gone, whose IDs make a longer form than the login takes.
     */
    val library = testContext.persistRepository()
    login()
    val travel = testApp.service.folder.add("Travel")
    val paris = testApp.service.folder.add("Paris", parentId = travel.id)
    val inner = testContext.persistAsset(folder = Some(paris))
    val top = testContext.persistAsset()
    val inTree = s"Travel/Paris/${inner.fileName}"
    val ofLibrary = s"${library.name} ${LocalDate.now}"
    val picked = (List(inner, top).map(_.persistedId) ++ List.fill(2000)(UUID.randomUUID.toString)).mkString(",")
    picked.length.toLong should be > SMALL_BODY_BYTES

    withServer(App) {
      host =>
        for {
          (scope, layout, format, name, paths) <- List(
            (ofFolder(paris.persistedId), tree, ArchiveFormat.Zip, "Paris.zip", Set(inTree)),
            (ofFolder(paris.persistedId), tree, ArchiveFormat.Tar, "Paris.tar", Set(inTree)),
            (Map(Api.Field.ASSET_IDS -> picked), files, ArchiveFormat.Tar, s"$ofLibrary.tar", Set(inner.fileName, top.fileName)),
            (ofFolder(library.rootFolderId), tree, ArchiveFormat.Zip, s"$ofLibrary.zip", Set(inTree, s"root/${top.fileName}"))
          )
        } withClue(s"$name, $layout: ") {
          val dialog = dialogOf(host, scope)
          plain(dialog.text()) should include(name.takeWhile(_ != '.'))
          val archive = saved(archiveOf(host, scopeIn(dialog), layout, format.apiValue), name)
          unpacked(format, archive).map(_._1).toSet shouldBe paths
        }
    }
  }

  test("The dialog opens on what fits the export, and offers separate files for up to 25 assets") {

    /**
     * Setup:
     *
     * A folder with one asset, 26 more assets, and an External folder with two whose drive is away.
     *
     * Assertions:
     *
     * A folder's dialog opens on a tree as a zip, also with one asset. That of one asset picked opens on separate files, and of
     * more on files as a zip. Separate files are offered beside files alone, and up to 25 assets the dialog has the URL of each
     * one's file.
     *
     * Edge cases:
     *
     * For 26 assets separate files are disabled, and there are no URLs. Unreadable assets do not count among the 25, nor in the
     * number or the size stated. With no other asset, or with none at all, the dialog has no field and no button.
     */
    testContext.persistRepository()
    login()
    val folder = testApp.service.folder.add("Travel")
    val inFolder = testContext.insertAssetIn(folder)
    val many = List.fill(26)(testContext.insertAsset(testContext.makeAsset().copy(sizeBytes = 1024)))
    val archive = addExternalFolder("Archive")
    val away = addExternalAssets(archive, 2)
    testApp.txManager.withTransaction {
      testApp.DAO.externalFolder.setStatusReason(archive.persistedId, archive.path, Some("the drive is away")) shouldBe 1
    }
    def urlsOf(assets: Seq[Asset]): Option[Set[String]] =
      Some(assets.map(asset => s"/export/r/$repoId/file/${asset.persistedId}").toSet)

    withServer(App) {
      host =>
        def dialog(scope: Map[String, String]): String =
          val response = dialogOf(host, scope)
          response.statusCode shouldBe 200
          response.text()

        for (
          (scope, opensOn, exported) <- List(
            (ofFolder(folder.persistedId), List(tree, zip), List(inFolder)),
            (picking(inFolder), List(files, separate), List(inFolder)),
            (picking(many.take(2)*), List(files, zip), many.take(2)),
            (picking(many.take(25) ++ away*), List(files, zip), many.take(25))
          )
        ) withClue(s"${exported.size} assets on $opensOn: ") {
          val page = dialog(scope)
          checkedIn(page) shouldBe opensOn
          offersSeparateFiles(page) shouldBe (opensOn.head == files)
          urlsIn(page) shouldBe urlsOf(exported)
        }

        plain(dialog(picking(many.take(25) ++ away*))) should (include("25 assets, 25.0 KB").and(include("2 assets")))

        val tooMany = dialog(picking(many*))
        checkedIn(tooMany) shouldBe List(files, zip)
        offersSeparateFiles(tooMany) shouldBe false
        urlsIn(tooMany) shouldBe None

        for (nothing <- List(picking(away*), Map(Api.Field.ASSET_IDS -> UUID.randomUUID.toString))) {
          val page = dialog(nothing)
          plain(page) should not be empty
          (page should not).include("<input")
          (page should not).include("<button")
        }
    }
  }

  test("With Folders off, an export has no tree") {

    /**
     * Setup:
     *
     * An asset in the folder Travel, in a Library with Folders turned off.
     *
     * Assertions:
     *
     * The dialog of the asset offers the files alone, and its form is answered a zip of them.
     *
     * Edge cases:
     *
     * A tree, as a dialog from before asks for it, is refused with a 409.
     */
    testContext.persistRepository()
    login()
    val asset = testContext.persistAsset(folder = Some(testApp.service.folder.add("Travel")))

    withServer(App) {
      host =>
        App.altitude.settings.load()
        RequestContext.repository.withValue(Some(testContext.repository)) {
          App.altitude.settings.saveOverrides(Map(Feature.Folders.setting -> Some("false")))
        }
        val dialog = dialogOf(host, picking(asset))
        radiosIn(dialog.text()) should contain(files)
        (radiosIn(dialog.text()) should not).contain(tree)

        val archive = archiveOf(host, scopeIn(dialog))
        archive.statusCode shouldBe 200
        unpacked(ArchiveFormat.Zip, archive.bytes).map(_._1) shouldBe List(asset.fileName)
        refused(archiveOf(host, scopeIn(dialog), tree), 409) shouldBe
          Const.Msg.Err.FEATURE_OFF.format(Feature.Folders.label)
    }
  }

  test("An export that cannot be made is refused in plain text, by the check and the dialog too") {

    /**
     * Setup:
     *
     * A Library with an asset, and one in the Trash.
     *
     * Assertions:
     *
     * An archive is a 400 for separate files, for another layout or format that there is not, for a search of the Trash, for a
     * folder's export that names no folder and for a scope that is no JSON object, and a 409 for a Describe search. The check and
     * the dialog refuse the scopes in the same words.
     *
     * Edge cases:
     *
     * With nothing to export, as when the asset has gone since the dialog opened, the archive and the check are a 409. The check
     * is an empty 200 where there is something.
     */
    testContext.persistRepository()
    login()
    val asset = testContext.insertAsset()
    val recycled = testContext.insertAsset()
    testApp.service.library.recycleAssets(Set(recycled.persistedId))
    val picked = textOf(picking(asset))

    withServer(App) {
      host =>
        for (
          (layout, format) <- List(
            (files, separate),
            ("folders", zip),
            (files, "rar")
          )
        ) withClue(s"$layout, $format: ") {
          refused(archiveOf(host, picked, layout, format), 400) should not be empty
        }

        val nothing = textOf(picking(recycled))
        val why = refused(archiveOf(host, nothing), 409)
        why should not be empty
        refused(checkOf(host, nothing), 409) shouldBe why

        val allowed = checkOf(host, picked)
        allowed.statusCode shouldBe 200
        allowed.text() shouldBe empty

        for (
          (scope, status) <- List(
            "[]" -> 400,
            "{" -> 400,
            textOf(ofTrash) -> 400,
            textOf(ofBrowse + (Api.Field.Export.FROM_FOLDER -> "true")) -> 400,
            textOf(ofBrowse + (fields.DESCRIBE -> "a dog on a beach")) -> 409
          )
        ) withClue(s"$scope: ") {
          val why = refused(archiveOf(host, scope), status)
          why should not be empty
          refused(checkOf(host, scope), status) shouldBe why
          refused(dialogOf(host, scope), status) shouldBe why
        }
    }
  }

  test("An archive that fails once its download has begun breaks the connection") {

    /**
     * Setup:
     *
     * An asset of 1 MB, and after it in the export one whose stored metadata cannot be read, which ends an export.
     *
     * Assertions:
     *
     * As a zip and as a tar, the answer breaks off while the client reads its body, so no browser takes the archive for whole.
     */
    testContext.persistRepository()
    login()
    val first = testContext.insertAsset(testContext.makeAsset(filename = "1.mp4"))
    Files.createDirectories(originalOf(first).getParent)
    Files.write(originalOf(first), Array.ofDim[Byte](1024 * 1024))

    val broken = testContext.insertAsset(testContext.makeAsset(filename = "2.jpg"))
    testApp.txManager.withTransaction {
      testApp.DAO.asset.updateById(broken.persistedId, Map(FieldConst.Asset.EXTRACTED_METADATA -> "[1]")) shouldBe 1
    }

    withServer(App) {
      host =>
        for (format <- List(zip, tar)) withClue(s"$format: ") {
          // Thrown only while the body is read: before that, the client throws a RequestsException
          intercept[IOException](archiveOf(host, textOf(picking(first, broken)), format = format))
        }
    }
  }

  test("A Guest exports what Browse shows it and nothing triaged") {

    /**
     * Setup:
     *
     * A Guest of a Library with a sorted and a triaged asset.
     *
     * Assertions:
     *
     * The Guest gets the sorted asset by a search of Browse, in the dialog and in the archive, and its file. A search of Triage,
     * and one of Browse with the triaged items shown, are 403s in both, and in the check. The triaged asset's file is a 404.
     *
     * Edge cases:
     *
     * Picked with the sorted asset, the triaged one is left out.
     */
    loginAs(AccountType.Guest, Permissions.none)
    val sorted = testContext.persistAsset()
    val triaged = testContext.persistAsset(isTriaged = true)

    withServer(App) {
      host =>
        for (scope <- List(ofBrowse, picking(sorted, triaged))) withClue(s"$scope: ") {
          val dialog = dialogOf(host, scope)
          urlsIn(dialog.text()).get.map(_.split("/").last) shouldBe Set(sorted.persistedId)
          unpacked(ArchiveFormat.Zip, archiveOf(host, scopeIn(dialog)).bytes).map(_._1) shouldBe List(sorted.fileName)
        }

        for (scope <- List(ofTriage, ofBrowse + (fields.TRIAGED -> "true"))) withClue(s"$scope: ") {
          refused(dialogOf(host, scope), 403)
          refused(checkOf(host, textOf(scope)), 403)
          refused(archiveOf(host, textOf(scope)), 403)
        }

        fileOf(host, sorted.persistedId).statusCode shouldBe 200
        refused(fileOf(host, triaged.persistedId), 404)
    }
  }

  test("One asset's file downloads as its latest version under the name an export gives it") {

    /**
     * Setup:
     *
     * An asset whose name has characters that Windows refuses, an edited GIF, an asset whose original is gone, and a Stack whose
     * primary sorts last by name.
     *
     * Assertions:
     *
     * The first downloads byte for byte, under a safe name, and offers no byte ranges, as none is honored. The edited GIF
     * downloads as a PNG, with that extension. Each member of the Stack downloads under its own name. None may be cached.
     *
     * Edge cases:
     *
     * An asset with no original to read is a 404, as an unknown one is, and an ID that is no UUID is a 400.
     */
    testContext.persistRepository()
    login()
    val original = "the original".getBytes
    val List(named, primary, hidden) = List("a:b?.jpg", "z.jpg", "a.jpg").map {
      name =>
        val asset = testContext.insertAsset(testContext.makeAsset(filename = name))
        Files.createDirectories(originalOf(asset).getParent)
        Files.write(originalOf(asset), original)
        asset
    }: @unchecked
    testApp.service.stack.stack(List(primary, hidden).map(_.persistedId))

    val gif = testContext.addEdit(
      testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/2.gif")),
      EditRecipe.Identity.copy(exposure = 0.4))
    val gone = testContext.persistAsset()
    Files.delete(originalOf(gone))

    withServer(App) {
      host =>
        val download = fileOf(host, named.persistedId)
        saved(download, "a_b_.jpg") shouldBe original
        download.headers.get("accept-ranges") shouldBe None

        for (member <- List(primary, hidden)) withClue(s"${member.fileName} of the Stack: ") {
          saved(fileOf(host, member.persistedId), member.fileName)
        }

        val edited = saved(fileOf(host, gif.persistedId), "2.png")
        URLConnection.guessContentTypeFromStream(ByteArrayInputStream(edited)) shouldBe "image/png"

        for (assetId <- List(gone.persistedId, UUID.randomUUID.toString)) withClue(s"$assetId: ") {
          refused(fileOf(host, assetId), 404)
        }
        refused(fileOf(host, "not-a-uuid"), 400)
    }
  }

  test("An older version's file downloads with its number, and not for a Guest") {

    /**
     * Setup:
     *
     * An asset with an Edit, whose version 1 was made latest again.
     *
     * Assertions:
     *
     * Version 2 downloads with its number before the extension, and so does version 1, though the latest version has the same
     * file. The latest version downloads under the plain name, by its number too.
     *
     * Edge cases:
     *
     * A number that the asset does not have, and the number of one version with the file key of another, are 404s. A Guest gets a
     * 404 for every number, that of the latest version too, which would tell that others exist.
     */
    testContext.persistRepository()
    login()
    val asset = testContext.addFile("photo.png", IntegrationTestUtil.generateRandomImagBytesBgr(60))
    testApp.service.triage.sortAssets(Set(asset.persistedId))
    val edited = testContext.addEdit(asset, EditRecipe.Identity.copy(exposure = 0.4))
    testApp.service.version.makeLatest(asset.persistedId, SeenVersion.of(edited), version = 1)
    val library = testContext.repository

    withServer(App) {
      host =>
        def of(version: Int, more: Map[String, String] = Map.empty, cookies: Map[String, HttpCookie] = testContext.cookies) =
          fileOf(host, asset.persistedId, cookies, Map("version" -> version.toString) ++ more)
        val original = Files.readAllBytes(originalOf(asset)).toSeq
        saved(of(1), "photo-v1.png").toSeq shouldBe original
        saved(of(3), "photo.png").toSeq shouldBe original
        saved(of(2, Map("c" -> edited.fileKey)), "photo-v2.png").toSeq shouldBe Files.readAllBytes(originalOf(edited)).toSeq

        refused(of(4), 404)
        refused(of(2), 404)

        val guest = sessionOf(host, library, AccountType.Guest, Permissions.none)
        fileOf(host, asset.persistedId, guest).statusCode shouldBe 200
        for (version <- 1 to 3) withClue(s"$version: ")(refused(of(version, cookies = guest), 404))
    }
  }

  test("While the Library's files cannot be reached, no export starts, and other refusals stay the same") {

    /**
     * Setup:
     *
     * A Guest of a Library with a sorted, a triaged and an External asset, whose Object store does not answer.
     *
     * Mocks:
     *
     * The HTTP answers of an Object store that is back but asks for fewer requests, as the bundle has none.
     *
     * Assertions:
     *
     * The dialog, the check, the archive and the file of the sorted asset are each a 503 with the message for people, and nothing
     * is sent to save.
     *
     * Edge cases:
     *
     * So is the file of the External asset, though it is on the server's disk. A search of Triage is a 403 and the triaged
     * asset's file a 404 all the same. In a Library that is Reachable, the file is a 503 too where the Object store fails to give
     * it, and never a 404, which would say that it is gone.
     */
    loginAs(AccountType.Guest, Permissions.none)
    val sorted = testContext.persistAsset()
    val triaged = testContext.persistAsset(isTriaged = true)
    val external = addExternalAsset(addExternalFolder("Archive"))
    val scope = textOf(picking(sorted, external))
    val library = cutOff(testContext.repository)

    withServer(App) {
      host =>
        val answers = List(
          dialogOf(host, scope),
          checkOf(host, scope),
          archiveOf(host, scope),
          fileOf(host, sorted.persistedId),
          fileOf(host, external.persistedId))
        for (answer <- answers) refused(answer, 503) shouldBe Const.Msg.Err.FILES_UNREACHABLE

        refused(dialogOf(host, ofTriage), 403)
        refused(archiveOf(host, textOf(ofTriage)), 403)
        refused(fileOf(host, triaged.persistedId), 404)

        serverFileStores.answering {
          request => serverFileStores.markerFor(request).orElse(Some(InterceptedHttp.refusal(503, "SlowDown")))
        } {
          serverFileStores.comeBack(library)
          checkOf(host, scope).statusCode shouldBe 200
          refused(fileOf(host, sorted.persistedId), 503) shouldBe Const.Msg.Err.FILES_UNREACHABLE
        }
    }
  }
}
