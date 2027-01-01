package altitude.core.controller

import altitude.test.IntegrationTestUtil
import altitude.test.Markup.{ cellsOf, divIn, valuesOf }
import java.net.HttpCookie
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ be, include, not, should, shouldBe }

import scala.util.Random
import scala.util.Try

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.Urls
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.CaptureDateSource
import altitude.core.models.CustomFieldType
import altitude.core.models.ExtractedMetadata
import altitude.core.models.Face
import altitude.core.models.Feature
import altitude.core.models.ImageQuality
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Person
import altitude.core.util.ImageMeasurement

/** Exercises the Detail panel, asset-detail modal and Face corrections over HTTP. */
@DoNotDiscover class AssetActionControllerTests extends ControllerTestCore {

  private def face(person: Person, asset: Asset): Face =
    testContext.addTestFace(person, asset, Array.fill(512)(Random.nextFloat()), withFiles = true)

  private def putJson(url: String, body: ujson.Obj): requests.Response =
    requests.put(
      url,
      headers = Map("Content-Type" -> "application/json"),
      data = ujson.write(body),
      cookies = testContext.cookies,
      check = false
    )

  private def changePerson(host: String, repoId: String, faceId: String, body: ujson.Obj): requests.Response =
    putJson(s"$host/htmx/asset/r/$repoId/face/$faceId/person", body)

  private def namePerson(host: String, repoId: String, faceId: String, body: ujson.Obj): requests.Response =
    putJson(s"$host/htmx/asset/r/$repoId/face/$faceId/person/name", body)

  private def mergePerson(host: String, repoId: String, faceId: String, body: ujson.Obj): requests.Response =
    putJson(s"$host/htmx/asset/r/$repoId/face/$faceId/person/merge", body)

  private def removeMatch(host: String, repoId: String, faceId: String): requests.Response =
    requests.delete(s"$host/htmx/asset/r/$repoId/face/$faceId/person", cookies = testContext.cookies, check = false)

  private def rowOf(faceId: String): String = s"""data-face-id="$faceId""""

  test("Reassigning a Face refreshes the People section with the new Person and a result message") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an image holding a Face of Alice and a Face of Bob, Alice with another Face elsewhere.
     *
     * Assertions:
     *
     * Moving Alice's Face to Bob answers the People section with both rows under Bob and the moved message, naming no deleted
     * person. Bob's count stays one because he was already in the image.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val alice = testApp.service.person.addPerson(Person(name = Some("Alice")))
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        val image = testContext.persistAsset()
        val moving = face(alice, image)
        val bobs = face(bob, image)
        face(alice, testContext.persistAsset())

        val response = changePerson(host, repoId, moving.persistedId, ujson.Obj(Api.Field.PERSON_ID -> bob.persistedId))

        response.statusCode shouldBe 200
        val html = response.text()
        html should include("""id="detailPanelPeople"""")
        html should include(rowOf(moving.persistedId))
        html should include(rowOf(bobs.persistedId))
        html should include(s"""data-person-id="${bob.persistedId}"""")
        (html should not).include(s"""data-person-id="${alice.persistedId}"""")
        html should include(s"""data-app-result-message="${Const.Msg.FaceCorrection.MOVED.format("Bob")}"""")
        (html should not).include("data-app-deleted-person-id")
        testApp.service.person.getById(bob.persistedId).numOfFaces shouldBe 1
    }
  }

  test("Reassigning a Face to a new name creates a Person and reports deletion of an empty source") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an unnamed Person whose only Face is on an image.
     *
     * Assertions:
     *
     * Moving the Face to " Carol " answers the row under a new Person named Carol, with the moved message and the deleted
     * source's ID; the source is gone.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val unknown = testApp.service.person.addPerson(Person())
        val f = face(unknown, testContext.persistAsset())

        val response = changePerson(host, repoId, f.persistedId, ujson.Obj(Api.Field.Person.NAME -> " Carol "))

        response.statusCode shouldBe 200
        val html = response.text()
        val carol = testApp.service.person.getLiveByNameKey("carol").get
        html should include(s"""data-person-id="${carol.persistedId}"""")
        html should include("""data-person-name="Carol"""")
        html should include(s"""data-app-result-message="${Const.Msg.FaceCorrection.MOVED.format("Carol")}"""")
        html should include(s"""data-app-deleted-person-id="${unknown.persistedId}"""")
        html should include(Const.Msg.FaceCorrection.PERSON_REMOVED.format(unknown.name.get))
        Try(testApp.service.person.getById(unknown.persistedId)).isSuccess shouldBe false
    }
  }

  test("Removing a Face match refreshes the People section with a new unknown Person and reports an emptied source") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an image holding a Face of Alice, who has another Face, and a Face of Bob, who has none.
     *
     * Assertions:
     *
     * Removing the match of Alice's Face answers its row under a new unnamed Person, with the moved message and no deleted
     * person, and without the button, as that Person has no name. For Bob's Face the answer reports him deleted too.
     *
     * Edge cases:
     *
     * A Face that does not exist answers 404 with the face-gone error.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val alice = testApp.service.person.addPerson(Person(name = Some("Alice")))
        val bob = testApp.service.person.addPerson(Person(name = Some("Bob")))
        val image = testContext.persistAsset()
        val alices = face(alice, image)
        val bobs = face(bob, image)
        face(alice, testContext.persistAsset())

        def unknownOf(face: Face): Person =
          testApp.service.person.getById(testApp.service.person.getFaceById(face.persistedId).personId.get)

        val response = removeMatch(host, repoId, alices.persistedId)
        response.statusCode shouldBe 200
        val unknown = unknownOf(alices)
        unknown.isNamed shouldBe false
        response.text() should include(s"""data-person-id="${unknown.persistedId}"""")
        response.text() should include(
          s"""data-app-result-message="${Const.Msg.FaceCorrection.MOVED.format(unknown.name.get)}"""")
        (response.text() should not).include("data-app-deleted-person-id")
        "data-app-face-unmatch".r.findAllIn(response.text()).size shouldBe 1

        val last = removeMatch(host, repoId, bobs.persistedId)
        last.statusCode shouldBe 200
        last.text() should include(s"""data-person-id="${unknownOf(bobs).persistedId}"""")
        last.text() should include(s"""data-app-deleted-person-id="${bob.persistedId}"""")
        last.text() should include(Const.Msg.FaceCorrection.PERSON_REMOVED.format("Bob"))
        (last.text() should not).include("data-app-face-unmatch")

        val gone = removeMatch(host, repoId, java.util.UUID.randomUUID.toString)
        (gone.statusCode, gone.text()) shouldBe (404, Const.Msg.Err.FACE_GONE)
    }
  }

  test("A Face of a recycled asset is refused as a conflict by both corrections") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person's Face on a recycled asset and another Person.
     *
     * Assertions:
     *
     * Moving the Face and removing its match both answer 409, and the Face keeps its person.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val owner = testApp.service.person.addPerson(Person())
        val other = testApp.service.person.addPerson(Person())
        val asset = testContext.persistAsset()
        val f = face(owner, asset)
        face(other, testContext.persistAsset())
        testApp.service.library.recycleAssets(Set(asset.persistedId))

        changePerson(host, repoId, f.persistedId, ujson.Obj(Api.Field.PERSON_ID -> other.persistedId)).statusCode shouldBe 409
        removeMatch(host, repoId, f.persistedId).statusCode shouldBe 409
        testApp.service.person.getFaceById(f.persistedId).personId shouldBe Some(owner.persistedId)
    }
  }

  test("Reassigning a Face requires one target, either a different Person by ID or a valid new name") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person's Face.
     *
     * Assertions:
     *
     * A body with neither a person nor a name, both, a one-letter or reserved name, or the Face's own person answers 400; an
     * unknown person answers 404. The Face keeps its person.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val owner = testApp.service.person.addPerson(Person(name = Some("Alice")))
        val f = face(owner, testContext.persistAsset())
        val other = testApp.service.person.addPerson(Person(name = Some("Bob")))

        changePerson(host, repoId, f.persistedId, ujson.Obj()).statusCode shouldBe 400
        changePerson(
          host,
          repoId,
          f.persistedId,
          ujson.Obj(Api.Field.PERSON_ID -> other.persistedId, Api.Field.Person.NAME -> "Carol")).statusCode shouldBe 400
        changePerson(host, repoId, f.persistedId, ujson.Obj(Api.Field.Person.NAME -> "C")).statusCode shouldBe 400
        changePerson(host, repoId, f.persistedId, ujson.Obj(Api.Field.Person.NAME -> "Unknown 3")).statusCode shouldBe 400
        changePerson(host, repoId, f.persistedId, ujson.Obj(Api.Field.PERSON_ID -> owner.persistedId)).statusCode shouldBe 400
        changePerson(
          host,
          repoId,
          f.persistedId,
          ujson.Obj(Api.Field.PERSON_ID -> java.util.UUID.randomUUID.toString)).statusCode shouldBe 404

        testApp.service.person.getFaceById(f.persistedId).personId shouldBe Some(owner.persistedId)
    }
  }

  test("Naming a Face's Person refreshes the People section with the new name and a result message") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person with no name and a Face on each of three assets.
     *
     * Assertions:
     *
     * Naming them " Andreea " through one Face answers the row under the same Person with the trimmed name and the named message,
     * naming no deleted or merged Person. The Person is stored named, still counting three assets.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val unknown = testApp.service.person.addPerson(Person())
        val assets = List.fill(3)(testContext.persistAsset())
        val faces = assets.map(face(unknown, _))

        val response = namePerson(
          host,
          repoId,
          faces.head.persistedId,
          ujson.Obj(Api.Field.PERSON_ID -> unknown.persistedId, Api.Field.Person.NAME -> " Andreea "))

        response.statusCode shouldBe 200
        val html = response.text()
        html should include(rowOf(faces.head.persistedId))
        html should include(s"""data-person-id="${unknown.persistedId}"""")
        html should include("""data-person-name="Andreea"""")
        html should include(
          s"""data-app-result-message="${Const.Msg.FaceCorrection.NAMED.format(unknown.name.get, "Andreea")}"""")
        (html should not).include("data-app-deleted-person-id")
        (html should not).include("data-app-merged-person-id")
        val named = testApp.service.person.getById(unknown.persistedId)
        named.name shouldBe Some("Andreea")
        named.isNamed shouldBe true
        named.numOfFaces shouldBe 3
    }
  }

  test("Merging a Face's Person refreshes the People section under the destination and identifies both people in its root") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person with no name and a Face on each of three assets, and Andrei, named, with a Face
     * on each of two others.
     *
     * Assertions:
     *
     * Merging the Person into Andrei through one Face answers the row under Andrei, with the merged message and both people's
     * IDs, and no deleted Person. Andrei counts five assets and holds every Face of the merged Person.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val unknown = testApp.service.person.addPerson(Person())
        val unknownAssets = List.fill(3)(testContext.persistAsset())
        val faces = unknownAssets.map(face(unknown, _))
        val andrei = testApp.service.person.addPerson(Person(name = Some("Andrei")))
        List.fill(2)(testContext.persistAsset()).foreach(face(andrei, _))

        val response = mergePerson(
          host,
          repoId,
          faces.head.persistedId,
          ujson.Obj(Api.Field.PERSON_ID -> unknown.persistedId, Api.Field.Person.DEST_PERSON_ID -> andrei.persistedId))

        response.statusCode shouldBe 200
        val html = response.text()
        html should include(rowOf(faces.head.persistedId))
        html should include(s"""data-person-id="${andrei.persistedId}"""")
        (html should not).include(s"""data-person-id="${unknown.persistedId}"""")
        html should include(
          s"""data-app-result-message="${Const.Msg.FaceCorrection.MERGED.format(unknown.name.get, "Andrei")}"""")
        html should include(s"""data-app-merged-person-id="${unknown.persistedId}"""")
        html should include(s"""data-app-merged-into-id="${andrei.persistedId}"""")
        (html should not).include("data-app-deleted-person-id")
        testApp.service.person.getById(andrei.persistedId).numOfFaces shouldBe 5
        unknownAssets
          .flatMap(asset => testApp.service.person.getAssetFaces(asset.persistedId))
          .map(_.personId.get)
          .toSet shouldBe Set(andrei.persistedId)
    }
  }

  test("Naming a Face's Person requires the Person's ID and an unused name of valid length") {

    /**
     * Setup:
     *
     * A logged-in user's repository with Andrei, named, and a Person with no name with a Face on an asset and another on a
     * recycled asset.
     *
     * Assertions:
     *
     * No Person, a non-UUID Person ID, no name, or a one-letter or reserved name answers 400, as does Andrei's name in another
     * case, with the name-taken error. A Person who is not the Face's answers 404, and the recycled Face 409. The Person stays
     * nameless.
     *
     * Edge cases:
     *
     * Once the Person is named elsewhere, a stale naming answers 409 with the named-since error.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val andrei = testApp.service.person.addPerson(Person(name = Some("Andrei")))
        face(andrei, testContext.persistAsset())
        val unknown = testApp.service.person.addPerson(Person())
        val f = face(unknown, testContext.persistAsset())
        val trashed = testContext.persistAsset()
        val inTrash = face(unknown, trashed)
        testApp.service.library.recycleAssets(Set(trashed.persistedId))

        def name(faceId: String, personId: String, personName: String): requests.Response =
          namePerson(host, repoId, faceId, ujson.Obj(Api.Field.PERSON_ID -> personId, Api.Field.Person.NAME -> personName))

        namePerson(host, repoId, f.persistedId, ujson.Obj(Api.Field.Person.NAME -> "Carol")).statusCode shouldBe 400
        name(f.persistedId, "not-a-uuid", "Carol").statusCode shouldBe 400
        namePerson(host, repoId, f.persistedId, ujson.Obj(Api.Field.PERSON_ID -> unknown.persistedId)).statusCode shouldBe 400
        name(f.persistedId, unknown.persistedId, "C").statusCode shouldBe 400
        name(f.persistedId, unknown.persistedId, "Unknown 3").statusCode shouldBe 400
        val held = name(f.persistedId, unknown.persistedId, "ANDREI")
        held.statusCode shouldBe 400
        held.text() shouldBe Const.Msg.Err.PERSON_NAME_ALREADY_EXISTS
        name(f.persistedId, andrei.persistedId, "Carol").statusCode shouldBe 404
        name(inTrash.persistedId, unknown.persistedId, "Carol").statusCode shouldBe 409
        testApp.service.person.getById(unknown.persistedId).isNamed shouldBe false

        testApp.service.person.updateName(unknown, "Bob")
        val namedSince = name(f.persistedId, unknown.persistedId, "Carol")
        namedSince.statusCode shouldBe 409
        namedSince.text() shouldBe Const.Msg.Err.FACE_PERSON_NAMED_SINCE
        testApp.service.person.getById(unknown.persistedId).name shouldBe Some("Bob")
    }
  }

  test("Merging a Face's Person requires that Person and an active named Person in the same Library") {

    /**
     * Setup:
     *
     * A logged-in user's repository with Andrei, named; another Person with no name; a Person with no name with a Face on an
     * asset and another on a recycled asset; and Eve, named, in a second Library of the user's.
     *
     * Assertions:
     *
     * No destination, a non-UUID one, a nameless one or the Face's own Person answers 400. An unknown destination or Eve answers
     * 404 with the destination-gone error, a Person who is not the Face's 404 with the face-gone error, and the recycled Face
     * 409. The Person stays live and keeps their Face.
     *
     * Edge cases:
     *
     * Once the other nameless Person is merged away, a merge of their Face answers 404 with the person-gone error. Once the
     * Person is named elsewhere, a stale merge answers 409 with the named-since error, and they stay live under that name.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    withServer(App) {
      host =>
        val andrei = testApp.service.person.addPerson(Person(name = Some("Andrei")))
        face(andrei, testContext.persistAsset())
        val otherUnknown = testApp.service.person.addPerson(Person())
        val otherFace = face(otherUnknown, testContext.persistAsset())
        val unknown = testApp.service.person.addPerson(Person())
        val f = face(unknown, testContext.persistAsset())
        val trashed = testContext.persistAsset()
        val inTrash = face(unknown, trashed)
        testApp.service.library.recycleAssets(Set(trashed.persistedId))
        val otherRepo = testContext.persistRepository()
        testApp.service.repository.switchContextToRepository(otherRepo)
        val eve = testApp.service.person.addPerson(Person(name = Some("Eve")))
        testApp.service.repository.switchContextToRepository(repo)

        def merge(faceId: String, personId: String, destId: String): requests.Response =
          mergePerson(host, repoId, faceId, ujson.Obj(Api.Field.PERSON_ID -> personId, Api.Field.Person.DEST_PERSON_ID -> destId))

        mergePerson(host, repoId, f.persistedId, ujson.Obj(Api.Field.PERSON_ID -> unknown.persistedId)).statusCode shouldBe 400
        merge(f.persistedId, unknown.persistedId, "not-a-uuid").statusCode shouldBe 400
        val nameless = merge(f.persistedId, unknown.persistedId, otherUnknown.persistedId)
        nameless.statusCode shouldBe 400
        nameless.text() shouldBe Const.Msg.Err.MERGE_INTO_NAMELESS
        merge(f.persistedId, unknown.persistedId, unknown.persistedId).statusCode shouldBe 400
        for destId <- Seq(java.util.UUID.randomUUID.toString, eve.persistedId) do
          val destGone = merge(f.persistedId, unknown.persistedId, destId)
          destGone.statusCode shouldBe 404
          destGone.text() shouldBe Const.Msg.Err.MERGE_DEST_GONE
        val notTheirs = merge(f.persistedId, otherUnknown.persistedId, andrei.persistedId)
        notTheirs.statusCode shouldBe 404
        notTheirs.text() shouldBe Const.Msg.Err.FACE_GONE
        merge(inTrash.persistedId, unknown.persistedId, andrei.persistedId).statusCode shouldBe 409

        testApp.service.person.getLiveInRepository(unknown.persistedId).persistedId shouldBe unknown.persistedId
        testApp.service.person.getFaceById(f.persistedId).personId shouldBe Some(unknown.persistedId)

        testApp.service.person.merge(andrei, otherUnknown)
        val personGone = merge(otherFace.persistedId, otherUnknown.persistedId, andrei.persistedId)
        personGone.statusCode shouldBe 404
        personGone.text() shouldBe Const.Msg.Err.PERSON_GONE

        testApp.service.person.updateName(unknown, "Bob")
        val namedSince = merge(f.persistedId, unknown.persistedId, andrei.persistedId)
        namedSince.statusCode shouldBe 409
        namedSince.text() shouldBe Const.Msg.Err.FACE_PERSON_NAMED_SINCE
        testApp.service.person.getLiveInRepository(unknown.persistedId).name shouldBe Some("Bob")
    }
  }

  private def detailPanel(host: String, repoId: String, assetId: String): requests.Response =
    requests.get(s"$host/htmx/asset/r/$repoId/detail-panel/$assetId", cookies = testContext.cookies, check = false)

  test("The Detail panel lists the asset's Faces with details and links, marks Hidden people and omits bad matches") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an image in the folder Trips/2026, imported with EXIF camera, aperture and capture time,
     * in the album Iceland and the Location Reykjavik (category Europe). On it are Faces of Alice, the hidden Mia, a nameless
     * Person with a Face on a second image too, and a bad-match Person.
     *
     * Assertions:
     *
     * The People section lists Alice, Mia (marked Hidden) and the nameless Person, not the bad match, each row with its
     * corrections, its Person's asset count and whether it is named. Only the named ones offer Remove face match. The
     * Details show the file data, Date Taken and its source, the folder, album and Location links (opening their search in a new
     * tab) and the camera rows. A sorted, measured asset has no Curation set.
     *
     * Edge cases:
     *
     * The Location's link names its category before it.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val trips = testApp.service.folder.add("Trips")
        val year = testApp.service.folder.add("2026", Some(trips.persistedId))
        val seeded = testContext
          .makeAsset(folder = Some(year))
          .copy(extractedMetadata = ExtractedMetadata(
            Map(
              "Exif IFD0" -> Map("Model" -> "Canon EOS R5"),
              "Exif SubIFD" -> Map("F-Number" -> "f/2.8", "Date/Time Original" -> "2024:07:04 08:09:10"))))
        val image: Asset = testContext.addAsset(testContext.makeAssetWithData(Some(seeded)))
        testContext.setAssetImageQuality(image.persistedId, Some(ImageQuality(100, 0.45, 0, 0, 50)))
        val iceland = testApp.service.album.add("Iceland")
        testApp.service.album.addAssets(iceland.persistedId, Set(image.persistedId))
        val europe = testApp.service.location.addCategory("Europe")
        val reykjavik = testApp.service.location.addLocation("Reykjavik", 64.1466, -21.9426, Some(europe.persistedId))
        testApp.service.location.setLocation(reykjavik.persistedId, Set(image.persistedId))

        val alice = testApp.service.person.addPerson(Person(name = Some("Alice")))
        val mia = testApp.service.person.addPerson(Person(name = Some("Mia")))
        val badMatch = testApp.service.person.addPerson(Person())
        val alices = face(alice, image)
        val mias = face(mia, image)
        val bads = face(badMatch, image)
        val nameless = testApp.service.person.addPerson(Person())
        val namelessFace = face(nameless, image)
        face(testApp.service.person.getById(nameless.persistedId), testContext.persistAsset())
        testApp.service.person.setVisibility(mia, isHidden = true)
        testApp.service.person.markAsBadMatch(badMatch)

        val response = detailPanel(host, repoId, image.persistedId)

        response.statusCode shouldBe 200
        val html = response.text()
        html should include("""id="detailPanelPeople"""")
        html should include(rowOf(alices.persistedId))
        html should include(rowOf(mias.persistedId))
        (html should not).include(rowOf(bads.persistedId))
        html should include("""data-person-hidden="true"""")

        // A row's opening tag, which carries its Person's data attributes
        def rowTag(faceId: String): String = s"""<div ${rowOf(faceId)}[^>]*>""".r.findFirstIn(html).get
        List(alices, mias).foreach(named => rowTag(named.persistedId) should include("""data-person-named="true""""))
        (rowTag(namelessFace.persistedId) should not).include("data-person-named")
        testApp.service.person.getById(alice.persistedId).numOfFaces shouldBe 1
        testApp.service.person.getById(nameless.persistedId).numOfFaces shouldBe 2
        rowTag(alices.persistedId) should include("""data-person-asset-count="1"""")
        rowTag(namelessFace.persistedId) should include("""data-person-asset-count="2"""")
        (html should not).include("data-app-read-only")
        html should include("data-app-face-change")
        "data-app-face-unmatch".r.findAllIn(html).size shouldBe 2
        html should include("""role="combobox"""")
        html should include("""role="listbox"""")

        html should include(image.fileName)
        html should include(s"""<span data-app-detail-dimensions>${image.width} × ${image.height} px</span>""")
        html should include("Jul 4 2024, 8:09AM")
        html should include(CaptureDateSource.ExifOriginal.label)
        html should include(s"""href="/r/$repoId?folderId=${trips.persistedId}" target="_blank"""")
        html should include(s"""href="/r/$repoId?folderId=${year.persistedId}" target="_blank"""")
        html should include(s"""href="/r/$repoId?albumId=${iceland.persistedId}" target="_blank"""")
        html should include(s"""href="/r/$repoId?locationId=${reykjavik.persistedId}" target="_blank"""")
        html should include("""<span class="category">Europe</span>""")
        html should include("Canon EOS R5")
        html should include("f/2.8")
        html should include(s"<dd>${image.assetType.mime}</dd>")
        html should include(" · PNG</span>")
        (html should not).include("data-app-curate-sequence")
    }
  }

  test("The Detail panel is read-only in Trash, reports no Faces when empty and returns 404 for unknown assets") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a recycled image at the root folder holding no Face.
     *
     * Assertions:
     *
     * The panel's People section is read-only and says it has no Faces, and the root has no Folder row; an unknown asset ID
     * answers 404. A recycled image with a Face renders its row without Change or Remove face match.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val image = testContext.persistAsset()
        testApp.service.library.recycleAssets(Set(image.persistedId))

        val response = detailPanel(host, repoId, image.persistedId)

        response.statusCode shouldBe 200
        val html = response.text()
        html should include("""data-app-read-only="true"""")
        html should include("""<p class="empty">""")
        (html should not).include("""class="crumbs"""")

        detailPanel(host, repoId, java.util.UUID.randomUUID.toString).statusCode shouldBe 404

        val withFace = testContext.persistAsset()
        val alices = face(testApp.service.person.addPerson(Person(name = Some("Alice"))), withFace)
        testApp.service.library.recycleAssets(Set(withFace.persistedId))
        val readOnly = detailPanel(host, repoId, withFace.persistedId).text()
        readOnly should include(rowOf(alices.persistedId))
        readOnly should include("""data-app-read-only="true"""")
        (readOnly should not).include("data-app-face-change")
        (readOnly should not).include("data-app-face-unmatch")
    }
  }

  test("The asset-detail JSON carries neither the importer record nor the owner of the asset") {

    /**
     * Setup:
     *
     * A logged-in User's repository holding an image imported by another User who holds a grant in it.
     *
     * Assertions:
     *
     * The JSON carries the file name but no `original_owner` or `owner_user_id`, and none of the importer's email, username or
     * ID.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    val importer = testContext.persistUser()
    testContext.grant(importer, repo)
    testApp.service.user.switchContextToUser(importer)
    val asset = testContext.persistAsset(repository = Some(repo), user = Some(importer))

    withServer(App) {
      host =>
        val response = requests.get(
          s"$host/htmx/asset/r/$repoId/modals/asset-detail/${asset.persistedId}",
          headers = Map("Accept" -> "application/json"),
          cookies = testContext.cookies,
          check = false
        )

        response.statusCode shouldBe 200
        val json = ujson.read(response.text()).obj
        json("file_name").str shouldBe asset.fileName
        json.contains("original_owner") shouldBe false
        json.contains("owner_user_id") shouldBe false
        for (detail <- List(importer.email, importer.username, importer.persistedId)) {
          (response.text() should not).include(detail)
        }
    }
  }

  private def htmlUnescaped(value: String): String =
    value.replace("&quot;", "\"").replace("&#x27;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

  test("Asset detail says whether the account can edit the asset in JSON and HTML") {

    /**
     * Setup:
     *
     * A Library with an image and an image in the trash; a User with every Permission and a User with all but Edit images, each
     * logged in.
     *
     * Assertions:
     *
     * For the first User, the image's JSON carries `editable` true with no `editRefusal`. So does the fragment, with the
     * measurement's clipping levels and box.
     *
     * Edge cases:
     *
     * The trashed image is not editable and gives the reason in `editRefusal`. For the User without Edit images, no image is
     * editable and none gives a reason, since that User has no Edit toggle.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()
    val asset = testContext.persistAsset()
    val recycled = testContext.persistAsset()
    testApp.service.library.recycleAssets(Set(recycled.persistedId))

    val withoutEditImages = testContext.persistUser()
    testContext.grant(withoutEditImages, repo, Permissions(Permissions.all.mask & ~Permission.EditImages.mask))

    withServer(App) {
      host =>
        def detail(asset: Asset, asJson: Boolean, cookies: Map[String, java.net.HttpCookie] = testContext.cookies) = {
          val response = requests.get(
            s"$host/htmx/asset/r/$repoId/modals/asset-detail/${asset.persistedId}",
            headers = if (asJson) Map("Accept" -> "application/json") else Map.empty,
            cookies = cookies,
            check = false
          )
          response.statusCode shouldBe 200
          response.text()
        }
        def attribute(html: String, name: String): Option[String] =
          s"""data-app-image-detail-$name="([^"]*)"""".r.findFirstMatchIn(html).map(m => htmlUnescaped(m.group(1)))

        val json = ujson.read(detail(asset, asJson = true))
        json("editable").bool shouldBe true
        json.obj.contains("editRefusal") shouldBe false
        val fragment = detail(asset, asJson = false)
        attribute(fragment, "editable") shouldBe Some("true")
        attribute(fragment, "edit-refusal") shouldBe None
        fragment should include(s"""data-clipped-level="${ImageMeasurement.CLIPPED_LEVEL}"""")
        fragment should include(s"""data-crushed-level="${ImageMeasurement.CRUSHED_LEVEL}"""")
        fragment should include(s"""data-measurement-box="${ImageMeasurement.MEASUREMENT_BOX_SIZE}"""")

        val recycledJson = ujson.read(detail(recycled, asJson = true))
        recycledJson("editable").bool shouldBe false
        recycledJson("editRefusal").str shouldBe Const.Msg.Err.EDIT_RECYCLED
        val recycledFragment = detail(recycled, asJson = false)
        attribute(recycledFragment, "editable") shouldBe Some("false")
        attribute(recycledFragment, "edit-refusal") shouldBe Some(Const.Msg.Err.EDIT_RECYCLED)

        val cookies = cookiesOf(host, withoutEditImages)
        val withoutJson = ujson.read(detail(recycled, asJson = true, cookies)).obj
        withoutJson("editable").bool shouldBe false
        withoutJson.contains("editRefusal") shouldBe false
        ujson.read(detail(asset, asJson = true, cookies))("editable").bool shouldBe false
        attribute(detail(asset, asJson = false, cookies), "editable") shouldBe Some("false")
        attribute(detail(recycled, asJson = false, cookies), "edit-refusal") shouldBe None
    }
  }

  test("Asset detail describes the latest version, and has no Edit panel with Import off") {

    /**
     * Setup:
     *
     * A Library with an image that has two versions. A User with every Permission and a User with none, each logged in.
     *
     * Assertions:
     *
     * Both Users get the latest version's number, key and upright size in the JSON and in the fragment. Only the first can edit
     * it.
     *
     * Edge cases:
     *
     * With Import off the first User gets no Edit panel, and no reason for it.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    login()
    val asset = testContext.addFile("photo.png", IntegrationTestUtil.generateRandomImagBytesBgr(44))
    val latest = testContext.addVersion(asset, IntegrationTestUtil.generateRandomImagBytesBgr(48))

    withServer(App) {
      host =>
        def detail(cookies: Map[String, HttpCookie], accept: String): String =
          requests
            .get(
              s"$host/htmx/asset/r/$repoId/modals/asset-detail/${asset.persistedId}",
              headers = Map("Accept" -> accept),
              cookies = cookies)
            .text()
        def jsonOf(cookies: Map[String, HttpCookie]) = ujson.read(detail(cookies, "application/json")).obj
        def fragmentOf(cookies: Map[String, HttpCookie]) = detail(cookies, "text/html")

        val member = sessionOf(host, library, AccountType.User, Permissions.none)
        for ((cookies, isEditor) <- List(testContext.cookies -> true, member -> false)) withClue(s"editor $isEditor: ") {
          val json = jsonOf(cookies)
          val version = json("latestVersion")
          (version("version").num, version("fileKey").str) shouldBe (2, latest.fileKey)
          (version("uprightWidth").num, version("uprightHeight").num) shouldBe (48, 48)
          json("editable").bool shouldBe isEditor
          val fragment = fragmentOf(cookies)
          """data-app-image-detail-latest-version="([^"]*)"""".r
            .findFirstMatchIn(fragment)
            .map(found => ujson.read(htmlUnescaped(found.group(1)))) shouldBe Some(version)
          fragment.contains("id=\"editPanel\"") shouldBe isEditor
        }

        App.altitude.isImportEnabled = false
        try {
          val json = jsonOf(testContext.cookies)
          (json("editable").bool, json.contains("editRefusal")) shouldBe (false, false)
          (fragmentOf(testContext.cookies) should not).include("id=\"editPanel\"")
        } finally App.altitude.isImportEnabled = true
    }
  }

  test("Hidden, Recoverable and purge-pending assets return the same 404 as unknown ones") {

    /**
     * Setup:
     *
     * A Library with a triaged asset, which a Guest does not see, an External asset removed from its folder, which is
     * Recoverable, and an asset in the Trash that is marked for purging. A User with every Permission and a Guest, each logged
     * in.
     *
     * Assertions:
     *
     * The Guest gets for the triaged asset, and the User for the other two, the 404 of an unknown asset ID, with the asset
     * table's message rather than the generic fallback.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    login()
    val triaged = testApp.service.intake.persistAndIndex(testContext.makeAsset(isTriaged = true))
    val archive = addExternalFolder("Archive")
    val recoverable = addExternalAsset(archive)
    testApp.service.externalFolder.pause(archive.persistedId)
    val files = testContext.externalMemory(archive).filter(_.assetId.contains(recoverable.persistedId)).map(_.persistedId)
    testApp.service.externalAsset.removeExternalAssets(archive.persistedId)(Set(recoverable.persistedId))(
      _ => testApp.DAO.externalFile.forget(files.toSet))
    val marked = testApp.service.intake.persistAndIndex(testContext.makeAsset(isRecycled = true))
    testApp.service.asset.updateById(marked.persistedId, Map(FieldConst.Asset.IS_PURGED -> true))

    withServer(App) {
      host =>
        val guest = sessionOf(host, library, AccountType.Guest, Permissions.none)

        def detail(assetId: String, cookies: Map[String, HttpCookie]): requests.Response =
          requests.get(s"$host/htmx/asset/r/$repoId/modals/asset-detail/$assetId", cookies = cookies, check = false)

        val unknown = detail(UUID.randomUUID.toString, testContext.cookies)
        unknown.statusCode shouldBe 404
        unknown.text() should not be Const.Msg.Err.NOT_FOUND

        val refused = List(
          "hidden from a Guest" -> detail(triaged.persistedId, guest),
          "Recoverable" -> detail(recoverable.persistedId, testContext.cookies),
          "marked for purging" -> detail(marked.persistedId, testContext.cookies)
        )
        for ((what, response) <- refused) withClue(s"[$what]: ") {
          response.statusCode shouldBe 404
          response.text() shouldBe unknown.text()
        }
    }
  }

  test("Asset detail explains when an External original is unavailable and which actions are disabled") {

    /**
     * Setup:
     *
     * A Library with an asset of its own and the External folder "Archive" with two: an image and a Video. The directory is moved
     * away, as if its drive were unmounted, and then put back; no scan runs. A User with every Permission and a Guest, each
     * logged in.
     *
     * Assertions:
     *
     * While the directory is away, the detail of both says that its original is unavailable, as JSON and in the fragment, also to
     * the Guest. The Preview is still served, and the original is a 404. While the directory is there, before and after, none of
     * this applies, though no scan has found it back. No External image can be edited, whether or not its original is there, and
     * the User is told why.
     *
     * Edge cases:
     *
     * An Edit of a Video is refused because it is a Video. None of this applies to the Library's own asset. Neither account is
     * told where the directory is. Even if the scans marked the External folder unavailable, the detail says so only while its
     * directory is really away.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    login()
    val own = testContext.persistAsset()
    val archive = addExternalFolder("Archive")
    val List(plain, clip) = addExternalAssets(archive, 2): @unchecked
    testContext.setAssetType(clip.persistedId, AssetType("video", "mp4", "video/mp4"))
    testApp.txManager.withTransaction {
      testApp.DAO.externalFolder.setStatusReason(archive.persistedId, archive.path, Some("the drive is away")) shouldBe 1
    }
    val directory = Path.of(archive.path)
    val unmounted = directory.resolveSibling(s"${directory.getFileName}-unmounted")

    withServer(App) {
      host =>
        val guest = sessionOf(host, library, AccountType.Guest, Permissions.none)

        def get(url: String, asGuest: Boolean, headers: (String, String)*): requests.Response =
          requests.get(host + url, headers = headers, cookies = if (asGuest) guest else testContext.cookies, check = false)

        /** Whether the original is unavailable and why the asset cannot be edited, on which the JSON and the fragment must agree */
        def detailOf(asset: Asset, asGuest: Boolean = false): (Boolean, Option[String]) = {
          val url = s"/htmx/asset/r/$repoId/modals/asset-detail/${asset.persistedId}"
          val json = ujson.read(get(url, asGuest, "Accept" -> "application/json").text()).obj
          val fragment = get(url, asGuest).text()
          for (text <- List(ujson.write(json), fragment); secret <- List(archive.path, "the drive is away"))
            (text should not).include(secret)

          def attribute(name: String): Option[String] =
            s"""data-app-image-detail-$name="([^"]*)"""".r.findFirstMatchIn(fragment).map(_.group(1))
          val (isUnavailable, refusal) = (json.get("originalUnavailable").exists(_.bool), json.get("editRefusal").map(_.str))
          attribute("original-unavailable") shouldBe Option.when(isUnavailable)("true")
          attribute("edit-refusal") shouldBe refusal
          attribute("editable") shouldBe Some(json("editable").bool.toString)
          if (asGuest) (json("editable").bool, refusal) shouldBe (false, None)
          else json("editable").bool shouldBe refusal.isEmpty
          (isUnavailable, refusal)
        }

        def contents(asset: Asset): List[Int] =
          List(Urls.Content.preview(asset), Urls.Content.original(asset)).map(get(_, asGuest = true).statusCode)

        def isThere(): Unit = {
          detailOf(own) shouldBe (false, None)
          detailOf(plain) shouldBe (false, Some(Const.Msg.Err.EDIT_EXTERNAL))
          detailOf(clip) shouldBe (false, Some(Const.Msg.Err.EDIT_NOT_STILL))
          for (asset <- List(own, plain, clip)) detailOf(asset, asGuest = true) shouldBe (false, None)
          contents(plain) shouldBe List(200, 200)
        }

        isThere()
        Files.move(directory, unmounted)
        try {
          detailOf(plain) shouldBe (true, Some(Const.Msg.Err.EDIT_EXTERNAL))
          detailOf(clip) shouldBe (true, Some(Const.Msg.Err.EDIT_NOT_STILL))
          detailOf(own) shouldBe (false, None)
          for (asset <- List(own, plain, clip)) detailOf(asset, asGuest = true) shouldBe (asset != own, None)
          contents(plain) shouldBe List(200, 404)
        } finally Files.move(unmounted, directory)
        isThere()
    }
  }

  test("A Face reassignment returns 400 unless the request body is a JSON object sent as JSON") {

    /**
     * Setup:
     *
     * A logged-in user's repository with a Person's Face.
     *
     * Assertions:
     *
     * A body that does not parse, a JSON array and a JSON body sent as plain text each answer 400, and the Face keeps its person.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val owner = testApp.service.person.addPerson(Person())
        val f = face(owner, testContext.persistAsset())

        def put(body: String, contentType: String): Int =
          requests
            .put(
              s"$host/htmx/asset/r/$repoId/face/${f.persistedId}/person",
              headers = Map("Content-Type" -> contentType),
              data = body,
              cookies = testContext.cookies,
              check = false
            )
            .statusCode

        put("{not json", "application/json") shouldBe 400
        put("[]", "application/json") shouldBe 400
        put(ujson.write(ujson.Obj(Api.Field.Person.NAME -> "Carol")), "text/plain") shouldBe 400
        testApp.service.person.getFaceById(f.persistedId).personId shouldBe Some(owner.persistedId)
    }
  }

  test("A triaged image's panel links to the Curation set of its Sequence") {

    /**
     * Setup:
     *
     * A logged-in user's repository with three triaged images in one Sequence, two of which then go to the trash in turn.
     *
     * Assertions:
     *
     * A frame's panel tells its place among the frames, shows each of them, and links to Curation on that Sequence in the Triage
     * view. In triage it has no folder path.
     *
     * Edge cases:
     *
     * A trashed frame is not counted and its own panel has no Curation set, since Curation would not show it. With one frame left
     * there is nothing to curate and no set.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val first = testContext.persistAsset(isTriaged = true)
        val second = testContext.persistAsset(isTriaged = true)
        val third = testContext.persistAsset(isTriaged = true)
        val sequenceId = java.util.UUID.randomUUID.toString
        testContext.setAssetSequence(List(first, second, third), sequenceId)
        val link = "data-app-curate-sequence"
        def framesIn(html: String) = "data-app-detail-member=\"([^\"]+)\"".r.findAllMatchIn(html).map(_.group(1)).toSet

        val html = detailPanel(host, repoId, first.persistedId).text()

        html should include(s"""href="/r/$repoId?view=triage&amp;curate=$sequenceId" target="_blank" $link="$sequenceId"""")
        (html should include).regex("[1-3] of 3")
        framesIn(html) shouldBe Set(first, second, third).map(_.persistedId)
        (html should not).include("""class="crumbs"""")

        testApp.service.library.recycleAssets(Set(third.persistedId))

        val left = detailPanel(host, repoId, first.persistedId).text()
        (left should include).regex("[1-2] of 2")
        framesIn(left) shouldBe Set(first, second).map(_.persistedId)
        (detailPanel(host, repoId, third.persistedId).text() should not).include(link)

        testApp.service.library.recycleAssets(Set(second.persistedId))

        (detailPanel(host, repoId, first.persistedId).text() should not).include(link)
    }
  }

  test("A value is set, removed and cleared from Asset detail, and a refused one comes back with its reason") {

    /**
     * Setup:
     *
     * A logged-in user's Library with an asset, a number field of one value and a keyword field of several, both without Presets,
     * and a keyword field with the Preset Calm.
     *
     * Assertions:
     *
     * Each change is a 200 with the Fields section and shows in the asset's values: a value is set, one beside another is
     * removed, and a field is cleared. A value that its field refuses is a 200 too, with the reason, and changes nothing.
     *
     * Edge cases:
     *
     * A removal that names no value is a 400 and clears nothing. An unknown Preset is refused and never made, even for a holder
     * of Manage metadata. Once the asset is in the Trash, each change is a 409 and changes nothing.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    login()

    withServer(App) {
      host =>
        val fields = testApp.service.customField
        val rating = fields.add("Rating", CustomFieldType.Number).persistedId
        val client = fields.add("Client", CustomFieldType.Keyword).persistedId
        val mood = testContext.addFieldWithPresets("Mood", CustomFieldType.Keyword, isMultiple = true, "Calm")
        val assetId = testContext.persistAsset().persistedId
        val asset = s"$host/htmx/asset/r/$repoId/asset/$assetId"

        def put(fieldId: String, value: String): requests.Response =
          putJson(s"$asset/value", ujson.Obj(Api.Field.CustomField.FIELD_ID -> fieldId, Api.Field.CustomField.VALUE -> value))
        def delete(path: String, params: (String, String)*): requests.Response =
          requests.delete(s"$asset/$path", params = params, cookies = testContext.cookies, check = false)
        def values: Map[String, List[String]] =
          testApp.service.customFieldValue
            .getValues(Set(assetId))
            .getOrElse(assetId, Nil)
            .map(read => read.field.name -> read.values.map(_.value.plain))
            .toMap
        def shouldAnswerSection(response: requests.Response, says: String*): Unit = {
          response.statusCode shouldBe 200
          for (text <- "detailPanelFields" +: says) response.text() should include(text)
        }

        shouldAnswerSection(put(rating, "4"))
        shouldAnswerSection(put(rating, "5"))
        List("ACME", "Zenith").foreach(name => shouldAnswerSection(put(client, name), name))
        shouldAnswerSection(put(mood, "calm"))
        values shouldBe Map("Rating" -> List("5"), "Client" -> List("ACME", "Zenith"), "Mood" -> List("Calm"))

        shouldAnswerSection(put(rating, "high"), Const.Msg.Err.NUMBER_INVALID)
        shouldAnswerSection(put(mood, "Wild"), Const.Msg.Err.CHOICE_UNKNOWN)
        delete("value", "fieldId" -> client).statusCode shouldBe 400
        values shouldBe Map("Rating" -> List("5"), "Client" -> List("ACME", "Zenith"), "Mood" -> List("Calm"))
        testContext.getPresets(mood).map(_.value.plain) shouldBe List("Calm")

        shouldAnswerSection(delete("value", "fieldId" -> client, "value" -> "ACME"))
        shouldAnswerSection(delete("values", "fieldId" -> rating))
        val left = Map("Client" -> List("Zenith"), "Mood" -> List("Calm"))
        values shouldBe left

        testApp.service.library.recycleAssets(Set(assetId))
        val refused =
          List(put(rating, "3"), delete("value", "fieldId" -> client, "value" -> "Zenith"), delete("values", "fieldId" -> client))
        for (response <- refused) {
          response.statusCode shouldBe 409
          response.text() shouldBe Const.Msg.Err.FIELDS_OF_RECYCLED_ASSET
        }
        values shouldBe left
    }
  }

  test("The Fields section is a form for Edit metadata, and shows a Guest only the fields with a value") {

    /**
     * Setup:
     *
     * A Library with an asset, whose Notes hold markup and whose Link is an address, and an empty Client field. An account with
     * Edit metadata alone, one with no Permission and a Guest, each logged in.
     *
     * Assertions:
     *
     * The holder of Edit metadata gets a form with all three fields. The other two get no form, and the Notes and the Link but
     * not the Client. Everyone gets the notes escaped, and the address as a link.
     *
     * Edge cases:
     *
     * An asset in the Trash has no form, even for the holder. Before the Library has a Custom field there is no section.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    login()

    withServer(App) {
      host =>
        val fields = testApp.service.customField
        val values = testApp.service.customFieldValue
        val asset = testContext.persistAsset()
        (detailPanel(host, repoId, asset.persistedId).text() should not).include("detailPanelFields")

        val notes = fields.add("Notes", CustomFieldType.Text).persistedId
        val link = fields.add("Link", CustomFieldType.Url).persistedId
        fields.add("Client", CustomFieldType.Keyword)
        values.addToOne(asset.persistedId, notes, "<b>Roof</b>")
        values.addToOne(asset.persistedId, link, "https://example.com/a?b=1&c=2")

        val editor = sessionOf(host, library, AccountType.User, Permissions.of(Permission.EditMetadata))
        val viewers = List(
          sessionOf(host, library, AccountType.User, Permissions.none),
          sessionOf(host, library, AccountType.Guest, Permissions.none))

        def panel(cookies: Map[String, HttpCookie]): String =
          requests.get(s"$host/htmx/asset/r/$repoId/detail-panel/${asset.persistedId}", cookies = cookies).text()
        def shouldShowValues(html: String): Unit = {
          html should include("&lt;b&gt;Roof&lt;/b&gt;")
          (html should not).include("<b>Roof")
          html should include("""href="https://example.com/a?b=1&amp;c=2"""")
        }

        val form = panel(editor)
        form should include("<form")
        List("Notes", "Link", "Client").foreach(name => form should include(name))
        shouldShowValues(form)
        for (html <- viewers.map(panel)) {
          (html should not).include("<form")
          (html should not).include("Client")
          shouldShowValues(html)
        }

        testApp.service.library.recycleAssets(Set(asset.persistedId))
        (panel(editor) should not).include("<form")
    }
  }

  test("The Detail panel offers albums and a missing Location for Organize, and the date for Edit metadata") {

    /**
     * Setup:
     *
     * An asset in Rome and in an album, one in neither, and a Stack whose primary is in no Location and whose two hidden assets
     * are in Rome. An account with Organize alone, one with every other Permission and a Guest, each logged in.
     *
     * Assertions:
     *
     * The holder of Organize is offered a Location for the asset in none and for the primary, and not for the asset in Rome. The
     * primary's offer counts the two assets in Rome, and the lone asset's counts none. The same account is offered albums for all
     * three, and can take the asset in Rome out of it and out of its album. The account with every other Permission is offered a
     * Date Taken alone, and the Guest nothing. Both see the Location and the album.
     *
     * Edge cases:
     *
     * Nothing is offered for an asset in the Trash, or of a Feature turned off. The offer lists Triaged Locations only when the
     * page does, which a Guest may not ask for.
     */
    val library = testContext.persistRepository()
    val rome = testApp.service.location.addLocation("Rome", 41.9, 12.5, None)
    val List(alone, primary, recycled) = List.fill(3)(testContext.insertAsset())
    val List(inRome, hidden, alsoHidden) = List.fill(3)(testContext.insertAssetAt(rome))
    val album = testApp.service.album.addAssetsToNewAlbum("Portfolio", Set(inRome.persistedId)).album
    testApp.service.stack.stack(List(primary, hidden, alsoHidden).map(_.persistedId))
    testApp.service.library.recycleAssets(Set(recycled.persistedId))

    withServer(App) {
      host =>
        val organizer = sessionOf(host, library, AccountType.User, Permissions.of(Permission.Organize))
        val guest = sessionOf(host, library, AccountType.Guest, Permissions.none)
        val editor =
          sessionOf(host, library, AccountType.User, Permissions.of(Permission.values.filterNot(_ == Permission.Organize)*))

        def request(asset: Asset, cookies: Map[String, HttpCookie], params: (String, String)*): requests.Response =
          requests.get(
            s"$host/htmx/asset/r/${library.persistedId}/detail-panel/${asset.persistedId}",
            params = params,
            cookies = cookies,
            check = false)
        def offered(asset: Asset, cookies: Map[String, HttpCookie] = organizer): List[String] =
          valuesOf(request(asset, cookies).text(), "data-app-detail-picker")
        def othersByLocation(asset: Asset): List[ujson.Value] =
          valuesOf(request(asset, organizer).text(), "data-app-stack-others").map(ujson.read(_))

        def removableFrom(asset: Asset, cookies: Map[String, HttpCookie] = organizer): List[String] =
          valuesOf(request(asset, cookies).text(), "data-option-id")

        val both = List("location", "album")
        List(alone, primary, inRome, recycled).map(offered(_)) shouldBe List(both, both, List("album"), Nil)
        List(alone, inRome).map(removableFrom(_)) shouldBe List(Nil, List(rome.persistedId, album.persistedId))
        othersByLocation(primary) shouldBe List(ujson.Obj(rome.persistedId -> 2))
        othersByLocation(alone) shouldBe List(ujson.Obj())
        offered(recycled, editor) shouldBe Nil
        for ((cookies, kinds) <- List(editor -> List("dateTaken"), guest -> Nil)) {
          offered(alone, cookies) shouldBe kinds
          offered(inRome, cookies) shouldBe kinds
          removableFrom(inRome, cookies) shouldBe Nil
          List(rome.name, album.name).foreach(request(inRome, cookies).text() should include(_))
        }

        val showsTriaged = Api.Field.Search.TRIAGED -> "true"
        def listsTriaged(params: (String, String)*): Boolean =
          valuesOf(request(alone, organizer, params*).text(), "data-options-url").exists(_.contains("triaged=true"))
        listsTriaged() shouldBe false
        listsTriaged(showsTriaged) shouldBe true
        request(alone, guest, showsTriaged).statusCode shouldBe 403

        App.altitude.settings.saveOverrides(Map(Feature.Locations.setting -> Some("false")))
        offered(alone) shouldBe List("album")
        App.altitude.settings.saveOverrides(Map(Feature.Albums.setting -> Some("false")))
        offered(alone) shouldBe Nil
    }
  }

  test("The date rows route returns each asset's Date Taken as its grid cell shows it") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an asset dated by hand with no time and one with no date, and an asset of another
     * Library. Their date rows are requested together, with an unknown ID.
     *
     * Assertions:
     *
     * The answer holds an entry for each of the two assets alone, with the same Date Taken row as the asset's cell in Browse's
     * results, sorted by Date Taken. The entry of the one with no date holds its cell's no date badge too.
     *
     * Edge cases:
     *
     * A Guest is refused.
     */
    testContext.persistRepository()
    val library = testContext.repository
    val repoId = library.persistedId
    login()
    withServer(App) {
      host =>
        val dated = testContext.insertAsset(
          testContext.makeAsset(
            originalCreatedAt = Some(LocalDateTime.parse("2024-07-04T00:00")),
            originalCreatedAtSource = Some(CaptureDateSource.ManualDateOnly)))
        val undated = testContext.insertAsset(testContext.makeAsset(originalCreatedAt = None))
        val grid = requests
          .get(s"$host/htmx/search/r/$repoId", params = Map("sort" -> "original_created_at1"), cookies = testContext.cookies)
          .text()
        val foreign = testContext.insertAsset(testContext.makeAsset(repository = Some(testContext.persistRepository())))

        val url = s"$host/htmx/asset/r/$repoId/date-rows"
        val asked = List(dated, undated, foreign).map(_.persistedId) :+ UUID.randomUUID.toString
        val entries = rowEntriesOf(rowsOf(url, asked)).toMap

        entries.keySet shouldBe Set(dated, undated).map(_.persistedId)
        val badge = """<div class="no-date-marker""""
        for (asset <- List(dated, undated)) withClue(s"${asset.fileName}: ") {
          val cell = cellsOf(List(grid), asset).head
          val entry = entries(asset.persistedId)
          divIn(entry, """<div class="originalCreatedAt"""") shouldBe divIn(cell, """<div class="originalCreatedAt"""")
          entry.contains(badge) shouldBe cell.contains(badge)
        }
        entries(undated.persistedId) should include(badge)

        rowsOf(url, asked, sessionOf(host, library, AccountType.Guest, Permissions.none)).statusCode shouldBe 403
    }
  }

  test("The corrections require a login") {

    /**
     * Setup:
     *
     * A repository with a Person's Face, and no cookie sent.
     *
     * Assertions:
     *
     * Change, name, merge and Remove face match each answer 401. The Face keeps its person, who stays nameless.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    val headers = Map("Accept" -> "application/json", "Content-Type" -> "application/json")

    withServer(App) {
      host =>
        val owner = testApp.service.person.addPerson(Person())
        val f = face(owner, testContext.persistAsset())

        val andrei = testApp.service.person.addPerson(Person(name = Some("Andrei")))
        val bodies = Map(
          "person" -> ujson.Obj(Api.Field.Person.NAME -> "Carol"),
          "person/name" -> ujson.Obj(Api.Field.PERSON_ID -> owner.persistedId, Api.Field.Person.NAME -> "Carol"),
          "person/merge" -> ujson.Obj(
            Api.Field.PERSON_ID -> owner.persistedId,
            Api.Field.Person.DEST_PERSON_ID -> andrei.persistedId)
        )
        bodies.foreach {
          case (route, body) =>
            withClue(route) {
              requests
                .put(
                  s"$host/htmx/asset/r/$repoId/face/${f.persistedId}/$route",
                  headers = headers,
                  data = ujson.write(body),
                  check = false)
                .statusCode shouldBe 401
            }
        }
        requests
          .delete(s"$host/htmx/asset/r/$repoId/face/${f.persistedId}/person", headers = headers, check = false)
          .statusCode shouldBe 401
        testApp.service.person.getFaceById(f.persistedId).personId shouldBe Some(owner.persistedId)
        testApp.service.person.getById(owner.persistedId).isNamed shouldBe false
    }
  }
}
