package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.IntegrationTestUtil.pngWithTextChunk
import altitude.test.LoggedLine
import altitude.test.StatementCall
import altitude.test.TestContext
import altitude.test.TestVideos
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.ContentImportedMeanwhileException
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.models.EditRecipe
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFolder
import altitude.core.models.Face
import altitude.core.models.ImportOutcome
import altitude.core.models.Person
import altitude.core.models.Stats
import altitude.core.service.EditRenderService
import altitude.core.service.EditRenderService.Outcome
import altitude.core.service.scan.ExternalReturns.Match
import altitude.core.service.scan.ExternalReturns.Recoverables
import altitude.core.service.scan.ScanResult
import altitude.core.util.Query
import altitude.core.util.Sha256

/**
 * The files that come back to an External folder: each is looked up among the folder's Recoverable assets, by content or by name
 * and picture, and the asset it belongs to comes back whole. Only the tests write to the directories.
 */
@DoNotDiscover class ExternalFolderReturnTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories {

  private def people = testApp.service.person
  private def edits = testApp.service.assetEdit
  private val darker = EditRecipe.Identity.copy(exposure = -1)

  /** The PNG with only its metadata changed: the same picture with different content */
  private def retagged(png: Array[Byte], value: String): Array[Byte] = pngWithTextChunk(png, "Comment", value)

  /** A Video of the person in the image for so many seconds, with the comment in its metadata if any */
  private def clip(comment: Option[String] = None, seconds: Double = 1, image: String = "affleck.jpg"): Array[Byte] =
    Files.readAllBytes(TestVideos.clip(Seq(TestVideos.person(image, seconds)), metadata = comment.map("comment" -> _).toMap))

  private def named(archive: ExternalFolder): String = s"External folder [${archive.persistedId}] \"${nameOf(archive)}\""

  /** What the log says of an asset that came back with the file at the path, by its content */
  private def cameBack(archive: ExternalFolder, assetId: String, relPath: String): String =
    s"Asset [$assetId] of ${named(archive)} came back with $relPath, by its content"

  /** The file at the path below the directory, described where it is, as a scan describes one it has read */
  private def described(dir: Path, relPath: String): AssetWithData = {
    val path = dir.resolve(relPath)
    testApp.service.library.fileToAsset(path.getFileName.toString, path)
  }

  /** How the file matches Recoverable assets, if it does, with the IDs of those assets */
  private def lookFor(recoverables: Recoverables, file: AssetWithData): Option[(String, Set[String])] =
    recoverables.find(file).map {
      case Match.ByContent(asset) => "content" -> Set(asset.assetId)
      case Match.ByPicture(asset) => "picture" -> Set(asset.assetId)
      case Match.Several(assetIds) => "several" -> assetIds.toSet
    }

  /**
   * An External folder on a new directory with the files and two more images than that, which stay, all indexed. Returns the
   * directory and the External folder.
   */
  private def indexed(files: Map[String, Array[Byte]]): (Path, ExternalFolder) = {
    val dir = directory()
    for ((path, bytes) <- files) written(dir, path, bytes)
    for ((path, n) <- numbered(1 to files.size + 2, in = "stay/").zipWithIndex) image(dir, path, size = 60 + n)
    val archive = external(dir, name = s"Archive ${UUID.randomUUID}")
    scanTwice(archive) shouldBe ScanResult.Scanned(files.size * 2 + 2)
    (dir, archive)
  }

  /**
   * Deletes the files at the paths, fewer than half of all, and has the scans remove their assets, which are then Recoverable
   * assets. Returns their IDs by path.
   */
  private def removed(dir: Path, archive: ExternalFolder, paths: Set[String]): Map[String, String] = {
    val ids = paths.map(path => path -> assetAt(archive, path).persistedId).toMap
    for (path <- paths) Files.delete(dir.resolve(path))
    scanTwice(archive)
    recoverable.intersect(ids.values.toSet) shouldBe ids.values.toSet
    ids
  }

  /**
   * [[indexed]] with the files, then [[removed]] for those at the paths in `gone`. Returns the directory, the External folder,
   * and the IDs of the now Recoverable assets by path.
   */
  private def removedFrom(files: Map[String, Array[Byte]], gone: Set[String]): (Path, ExternalFolder, Map[String, String]) = {
    val (dir, archive) = indexed(files)
    (dir, archive, removed(dir, archive, gone))
  }

  /** The file of the External folder at the path, as remembered */
  private def fileAt(archive: ExternalFolder, relPath: String): ExternalFile =
    testContext.externalMemory(archive).find(_.relPath == relPath).getOrElse(fail(s"Nothing is remembered at $relPath"))

  /** The one Face of the asset */
  private def faceOf(assetId: String): Face = people.getAllAssetFaces(assetId) match {
    case List(face) => face
    case faces => fail(s"Not one Face: $faces")
  }

  /** Waits until the asset's Edit is rendered at the version it was last saved at */
  private def rendered(assetId: String): Unit =
    eventually {
      val state = edits.status(assetId)
      state.renderedVersion shouldBe Some(state.editVersion)
    }

  /**
   * Everything a removal keeps of the asset and a return must restore, as stored now: what [[workOn]] gives it, with its Faces,
   * each with its person and their count, the rows of what was made of it, and its Preview
   */
  private def wholeOf(assetId: String): Map[String, Any] =
    workOf(assetId) ++ Map(
      "people" -> people
        .getAssetFacesWithPeople(assetId)
        .map((face, person) => face.persistedId -> (person.persistedId, person.numOfFaces))
        .toSet,
      "rows" -> rowsMadeOf(assetId),
      "preview" -> Sha256.hex(assets.getPreview(assetId).data)
    )

  test("A Recoverable asset matches by content or by name and picture within its own External folder") {

    /**
     * Setup:
     *
     * An External folder with two images, two more with one name in two directories and one picture with other tags, and a Video,
     * beside seven images that stay. A scan removes the five whose files are deleted, which are then Recoverable assets. Another
     * External folder has a Recoverable asset of its own. Files arrive in the directories, and each is looked up among the
     * Recoverable assets of its own External folder.
     *
     * Assertions:
     *
     * A file with the content that an asset was made from belongs to that asset, at its old path or at another, even where
     * another asset has its name and picture. One with an asset's name and picture but other content also belongs to that asset:
     * an image or a Video whose tags were rewritten. One with the name and picture of two assets belongs to neither, and the
     * lookup names both.
     *
     * Edge cases:
     *
     * A file with the picture under another name, as another frame of a burst may have it, matches no asset, and neither does one
     * with the name and another picture of the same size. The content of one External folder's asset matches no asset in the
     * other.
     */
    val c = IntegrationTestUtil.generateRandomImagBytesBgr(34)
    val files = Map(
      "Trips/a.png" -> IntegrationTestUtil.generateRandomImagBytesBgr(32),
      "b.png" -> IntegrationTestUtil.generateRandomImagBytesBgr(33),
      "x/c.png" -> c,
      "y/c.png" -> retagged(c, "y"),
      "clip.mp4" -> clip()
    )
    val (dir, archive, ids) = removedFrom(files, files.keySet)
    val (other, elsewhere, _) = removedFrom(Map("own.png" -> IntegrationTestUtil.generateRandomImagBytesBgr(35)), Set("own.png"))

    val cases = List(
      ("its content at its old path", "Trips/a.png", files("Trips/a.png"), Some("content" -> Set(ids("Trips/a.png")))),
      ("its content at another path", "Moved/renamed.png", files("Trips/a.png"), Some("content" -> Set(ids("Trips/a.png")))),
      ("the content of one with the name and the picture of another", "z/c.png", c, Some("content" -> Set(ids("x/c.png")))),
      ("its name and picture, retagged", "b.png", retagged(files("b.png"), "tagged"), Some("picture" -> Set(ids("b.png")))),
      ("a Video's name and picture, retagged", "clip.mp4", clip(Some("a tag")), Some("picture" -> Set(ids("clip.mp4")))),
      ("the name and the picture of two", "z/c.png", retagged(c, "z"), Some("several" -> Set(ids("x/c.png"), ids("y/c.png")))),
      ("the picture under another name", "b-2.png", retagged(files("b.png"), "burst"), None),
      ("the name with another picture", "b.png", IntegrationTestUtil.generateRandomImagBytesBgr(33), None)
    )
    val recoverables = Recoverables(testApp, archive.persistedId)
    for ((name, relPath, bytes, expected) <- cases) withClue(s"$name: ") {
      written(dir, relPath, bytes)
      lookFor(recoverables, described(dir, relPath)) shouldBe expected
    }

    written(other, "a.png", files("Trips/a.png"))
    lookFor(Recoverables(testApp, elsewhere.persistedId), described(other, "a.png")) shouldBe None
  }

  test("A scan reads Recoverable assets once for the whole External folder and skips the query if there are none") {

    /**
     * Setup:
     *
     * Two External folders, each with an image beside three that stay. A scan removes the image of the first, whose file is
     * deleted. In each, three files are looked up as a scan does: one with the content of the removed image, one with its name
     * and picture, and a new one. The statements that the lookups run are recorded (`StatementCall`).
     *
     * Assertions:
     *
     * In the first External folder, the first two files match the Recoverable asset, and the lookups query the database twice in
     * all, only about Recoverable assets: whether it has any, which reads no asset row, and then what they are. In the second,
     * which has none, they find nothing and query only whether it has any: no asset row is read.
     *
     * Edge cases:
     *
     * A scan with no file to look up runs no query.
     */
    val image = IntegrationTestUtil.generateRandomImagBytesBgr(36)
    val (dir, archive, ids) = removedFrom(Map("photo.png" -> image), Set("photo.png"))
    val (noneDir, withNone, _) = removedFrom(Map("photo.png" -> IntegrationTestUtil.generateRandomImagBytesBgr(37)), Set())
    val comeBack =
      Map(
        "back.png" -> image,
        "photo.png" -> retagged(image, "tagged"),
        "new.png" -> IntegrationTestUtil.generateRandomImagBytesBgr(38))

    // What the lookups of the files find, and which of their statements, all on the table of Recoverable assets, also read
    // asset rows
    def looksOf(
        externalFolder: ExternalFolder,
        in: Path,
        relPaths: List[String]): (List[Option[(String, Set[String])]], List[Boolean]) = {
      for (path <- relPaths) written(in, path, comeBack(path))
      val files = relPaths.map(described(in, _))
      testApp.txManager.withTransaction {
        val recoverables = Recoverables(testApp, externalFolder.persistedId)
        var found = List.empty[Option[(String, Set[String])]]
        val calls = StatementCall.during { found = files.map(lookFor(recoverables, _)) }.filter(_.isRun)
        calls.filterNot(_.sql.contains("recoverable_asset")) shouldBe empty
        (found, calls.map(_.sql.matches("(?s).*\\bJOIN asset\\b.*")).toList)
      }
    }

    val files = List("back.png", "photo.png", "new.png")
    val asset = ids("photo.png")
    looksOf(archive, dir, files) shouldBe (
      List(Some("content" -> Set(asset)), Some("picture" -> Set(asset)), None),
      List(false, true))
    looksOf(archive, dir, Nil) shouldBe (Nil, Nil)
    looksOf(withNone, noneDir, files) shouldBe (List(None, None, None), List(false))
  }

  test("A still image returns with its metadata by content at any path or by name and picture after retagging") {

    /**
     * Setup:
     *
     * For each way back, an External folder with an image in a directory, beside images that stay. The image is in an album and
     * at a Location, has a metadata value and an Edit, rendered, and a Face each of a named and an unnamed Person, which is that
     * Person's cover. Its file is deleted, and scans remove its asset, which is then a Recoverable asset. The file comes back as
     * it was, at its path or in another directory under another name, or at its path with its tags rewritten, and three scans
     * follow.
     *
     * Assertions:
     *
     * The asset comes back, by its content or by its name and picture, and nothing is imported: the Library has the same assets
     * as before the removal, and the External folder's Imports have no new file. The asset is in the folder that mirrors the
     * file's directory, under the file's name, which is also in its Search document. Its albums, Locations, metadata values,
     * Edit, Faces with their people, the people's counts and covers, the rows of all that and its Preview are as before the
     * removal, and so are the stats. Nothing of what the removal kept is left. The file is its original, with its current
     * content: the asset that came back retagged was refreshed from it, once, and the stats count the file's current bytes.
     *
     * Edge cases:
     *
     * The scans write nothing to the directory.
     */
    val ways = List(
      ("by its content at its path", "Trips/photo.png", false),
      ("by its content at another path", "Moved/renamed.png", false),
      ("by its name and picture, retagged", "Trips/photo.png", true)
    )
    for ((way, relPath, isByPicture) <- ways) withClue(s"$way: ") {
      val png = IntegrationTestUtil.generateRandomImagBytesBgr(44)
      val (dir, archive) = indexed(Map("Trips/photo.png" -> png))
      val asset = assetAt(archive, "Trips/photo.png")
      val id = asset.persistedId
      workOn(asset)
      rendered(id)
      val peopleOfIt = people.getAssetFacesWithPeople(id).map(_._2)
      val (whole, words, stats, live, files) = (wholeOf(id), searchWordsOf(id), storedStats, liveAssets, recorded(archive))

      removed(dir, archive, Set("Trips/photo.png"))
      coversMovedOf(peopleOfIt*) should have size 2
      val comeBack = if (isByPicture) retagged(png, "tagged") else png
      written(dir, relPath, comeBack)
      val onDisk = aged(dir)
      // Two scans read it, and the next would refresh the asset where it was rewritten, if those had not
      val lines = LoggedLine.during(List.fill(3)(scanAndSettle(archive)).toSet shouldBe Set(ScanResult.Scanned(0))).map(_.message)

      val by = if (isByPicture) "its name and its picture" else "its content"
      lines should contain(s"Asset [$id] of ${named(archive)} came back with $relPath, by $by")
      lines should contain(s"1 Recoverable assets of ${named(archive)} came back with their files")
      lines.filter(_.contains(s"is refreshed from $relPath")).size shouldBe (if (isByPicture) 1 else 0)
      (liveAssets, recorded(archive)) shouldBe (live, files)
      val back = assets.getById(id)
      val names = relPath.split("/").toList
      (placeOf(back), back.fileName) shouldBe (nameOf(archive) :: names.init, names.last)
      searchWordsOf(id) shouldBe (if (names.last == "photo.png") words else words - "photo" + "renamed")
      wholeOf(id) shouldBe whole
      storedStats shouldBe stats.updated(Stats.SORTED_BYTES, stats(Stats.SORTED_BYTES) + comeBack.length - png.length)
      (keptOf(id), coversMovedOf(peopleOfIt*), recoverable, unheld) shouldBe
        (Kept(isRecoverable = false, None, Set()), Set(), Set(), (Set(), Set()))
      // Refreshed from the file as it is now where it was rewritten
      (back.checksum, back.sizeBytes) shouldBe (Sha256.hex(comeBack), comeBack.length.toLong)
      val file = fileAt(archive, relPath)
      (file.assetId, file.state, file.checksum, file.newChecksum) shouldBe
        (Some(id), State.Indexed, Some(back.checksum), None)
      contentsOf(dir) shouldBe onDisk
    }
  }

  test("A Recoverable asset stays recoverable when its content is taken or its original is ambiguous") {

    /**
     * Setup:
     *
     * For each case, an External folder of images beside images that stay, of which those whose files are deleted are each put in
     * an album and then removed by scans: they are then Recoverable assets. Meanwhile, in some cases, another asset takes the
     * content of one: an asset of the same External folder whose file is rewritten with it, an asset of another External folder,
     * or an upload. Then a file comes to the directory, or to another External folder's, and two scans follow.
     *
     * Assertions:
     *
     * No Recoverable asset comes back: each is as it was, with its row, what its removal kept and what was made of it. The file
     * is offered to the import, and is a duplicate of the asset that has its content, or a new asset. The log says why for each
     * asset the file may belong to, by content or by name and picture: another asset, which the log names, has the content that
     * the asset was made from or that the file has now; or two assets have the file's name and picture, and the log names both.
     * It counts the file once for the scan.
     *
     * Edge cases:
     *
     * A file with the picture of a Recoverable asset under another name, as another frame of a burst may have it, and one with
     * its content in another External folder, which looks only among its own Recoverable assets, are new assets, and the log says
     * nothing of the asset.
     */
    // What a case comes to: the Recoverable assets that are to stay so, where the file comes and with what, the asset whose
    // duplicate it is (none for a new asset), and the line that says why no asset comes back with it, if any could
    case class Arranged(
        stay: Set[String],
        archive: ExternalFolder,
        dir: Path,
        relPath: String,
        bytes: Array[Byte],
        duplicateOf: Option[String],
        why: Option[String])

    def taken(archive: ExternalFolder, id: String, holder: String, which: String) =
      s"Asset [$id] of ${named(archive)} stays a Recoverable asset: asset [$holder] has the content that $which"
    def picture(size: Int) = IntegrationTestUtil.generateRandomImagBytesBgr(size)
    // An External folder with the files, of which those at the paths of `gone` are each put in an album, then removed
    def removedFromAlbums(files: Map[String, Array[Byte]], gone: Set[String]): (Path, ExternalFolder, Map[String, String]) = {
      val (dir, archive) = indexed(files)
      for (path <- gone)
        testApp.service.album.addAssetsToNewAlbum(s"Album ${UUID.randomUUID}", Set(assetAt(archive, path).persistedId))
      (dir, archive, removed(dir, archive, gone))
    }
    def uploaded(bytes: Array[Byte]): String = {
      val library = testApp.service.library
      library.addAsset(library.fileToAsset("upload.png", testApp.service.staging.stage(bytes))).persistedId
    }

    def arranging(name: String)(arrange: => Arranged): (String, () => Arranged) = name -> (() => arrange)

    val cases = List(
      arranging("its content, which an asset of its External folder took as its file was rewritten") {
        val c = picture(50)
        val (dir, archive, ids) = removedFromAlbums(Map("a.png" -> c, "b.png" -> retagged(c, "b")), Set("a.png"))
        val copy = assetAt(archive, "b.png").persistedId
        // The same picture with other tags, from which its asset is refreshed
        written(dir, "b.png", c)
        List.fill(3)(scanAndSettle(archive))
        assets.getById(copy).checksum shouldBe Sha256.hex(c)
        val id = ids("a.png")
        Arranged(Set(id), archive, dir, "a.png", c, Some(copy), Some(taken(archive, id, copy, "it was made from")))
      },
      arranging("its content, which an asset of another External folder took") {
        val c = picture(51)
        val (dir, archive, ids) = removedFromAlbums(Map("a.png" -> c), Set("a.png"))
        val (otherDir, other) = indexed(Map())
        written(otherDir, "copy.png", c)
        scanTwice(other)
        val copy = assetAt(other, "copy.png").persistedId
        val id = ids("a.png")
        Arranged(Set(id), archive, dir, "a.png", c, Some(copy), Some(taken(archive, id, copy, "it was made from")))
      },
      arranging("its content, which an upload took") {
        val c = picture(52)
        val (dir, archive, ids) = removedFromAlbums(Map("a.png" -> c), Set("a.png"))
        val upload = uploaded(c)
        val id = ids("a.png")
        Arranged(Set(id), archive, dir, "a.png", c, Some(upload), Some(taken(archive, id, upload, "it was made from")))
      },
      arranging("its name and picture, with the content of another asset") {
        val png = picture(53)
        val tagged = retagged(png, "tagged")
        val (dir, archive, ids) = removedFromAlbums(Map("p.png" -> png, "x.png" -> tagged), Set("p.png"))
        val copy = assetAt(archive, "x.png").persistedId
        val id = ids("p.png")
        Arranged(Set(id), archive, dir, "p.png", tagged, Some(copy), Some(taken(archive, id, copy, "p.png has now")))
      },
      arranging("its name and picture, where an upload took the content it was made from") {
        val png = picture(54)
        val (dir, archive, ids) = removedFromAlbums(Map("p.png" -> png), Set("p.png"))
        val upload = uploaded(png)
        val id = ids("p.png")
        val why = taken(archive, id, upload, "it was made from")
        Arranged(Set(id), archive, dir, "p.png", retagged(png, "tagged"), None, Some(why))
      },
      arranging("the name and the picture of two") {
        val c = picture(55)
        val (dir, archive, ids) =
          removedFromAlbums(Map("x/c.png" -> c, "y/c.png" -> retagged(c, "y")), Set("x/c.png", "y/c.png"))
        val both = ids.values.toList.sorted
        val why = s"Assets [${both.mkString(", ")}] of ${named(archive)} stay Recoverable assets: z/c.png may be the file of each"
        Arranged(both.toSet, archive, dir, "z/c.png", retagged(c, "z"), None, Some(why))
      },
      arranging("its picture under another name, as another frame of a burst") {
        val b = picture(56)
        val (dir, archive, ids) = removedFromAlbums(Map("b.png" -> b), Set("b.png"))
        Arranged(Set(ids("b.png")), archive, dir, "b-2.png", retagged(b, "burst"), None, None)
      },
      arranging("its content in another External folder") {
        val c = picture(57)
        val (_, _, ids) = removedFromAlbums(Map("a.png" -> c), Set("a.png"))
        val (otherDir, other) = indexed(Map())
        Arranged(Set(ids("a.png")), other, otherDir, "a.png", c, None, None)
      }
    )

    for ((name, arrange) <- cases) withClue(s"$name: ") {
      val Arranged(stay, archive, dir, relPath, bytes, duplicateOf, why) = arrange()
      // All that is stored of each: its row, what its removal kept, and how many rows it has of what was made of it
      def asStored =
        stay.map(id => id -> (assets.queryAll(new Query().add(FieldConst.ID -> id)).records, keptOf(id), rowsMadeOf(id))).toMap
      val (before, live) = (asStored, liveAssets)
      written(dir, relPath, bytes)
      val lines = LoggedLine.during(scanTwice(archive) shouldBe ScanResult.Scanned(1)).map(_.message)

      (asStored, stay.map(keptOf(_).isRecoverable)) shouldBe (before, Set(true))
      val file = testContext.importFiles(importsOf(archive).last.persistedId).find(_.relPath == relPath).get
      duplicateOf match {
        case Some(holder) => (file.outcome, file.assetId, liveAssets) shouldBe (ImportOutcome.Duplicate, Some(holder), live)
        case None =>
          (file.outcome, file.assetId.isDefined, liveAssets) shouldBe (ImportOutcome.Imported, true, live ++ file.assetId)
      }
      lines.filter(line => stay.exists(line.contains)) shouldBe why.toList
      val counted = s"Recoverable assets of ${named(archive)} did not come back with 1 files that may be theirs, " +
        "which are offered to the import"
      lines.count(_ == counted) shouldBe why.size
    }
  }

  test("A Video returned by content keeps its Face, and a return by name and picture reruns Face detection") {

    /**
     * Setup:
     *
     * For each way back, an External folder with a Video of a person, a different one for each, beside images that stay. The Face
     * detected in it is the cover of its person, who is given a name. Its file is deleted, and scans remove its asset. The file
     * comes back as it was, or with another comment in its metadata, and three scans follow.
     *
     * Assertions:
     *
     * The asset comes back, by its content or by its name and picture, and nothing is imported. By its content, it has its Face,
     * which is its person's cover again and counts for them. By its name and picture, it is refreshed from the file as it is now,
     * as a rewritten Video is: its Face is a new one, of the same person, who has only that one.
     */
    // Each shows a different person, who has only that Face
    val ways = List(("by its content", "affleck.jpg", false), ("by its name and picture", "damon.jpg", true))
    for ((way, image, isByPicture) <- ways) withClue(s"$way: ") {
      // Long enough for a Face to be detected in it
      val video = clip(Some(s"before, $way"), seconds = 2, image)
      val (dir, archive) = indexed(Map("clip.mp4" -> video))
      val id = assetAt(archive, "clip.mp4").persistedId
      val face = faceOf(id)
      val person = people.updateName(people.getById(face.personId.get), s"Ben, $way")
      def coverAndCount(person: Person) = {
        val stored = people.getById(person.persistedId)
        (stored.coverFaceId, stored.numOfFaces)
      }
      val (whose, live) = (coverAndCount(person), liveAssets)
      whose shouldBe (face.id, 1)

      removed(dir, archive, Set("clip.mp4"))
      written(dir, "clip.mp4", if (isByPicture) clip(Some(s"after, $way"), seconds = 2, image) else video)
      val lines = LoggedLine.during(List.fill(3)(scanAndSettle(archive)).toSet shouldBe Set(ScanResult.Scanned(0))).map(_.message)

      val by = if (isByPicture) "its name and its picture" else "its content"
      lines.exists(line => line.startsWith(s"Asset [$id] of ") && line.endsWith(s"came back with clip.mp4, by $by")) shouldBe true
      liveAssets shouldBe live
      assets.getById(id).checksum shouldBe Sha256.hex(dir.resolve("clip.mp4"))
      if (!isByPicture) (faceOf(id).persistedId, coverAndCount(person)) shouldBe (face.persistedId, whose)
      else {
        val detected = faceOf(id)
        (detected.persistedId == face.persistedId, detected.personId) shouldBe (false, person.id)
        coverAndCount(person)._2 shouldBe 1
      }
    }
  }

  test("A returning asset omits deleted albums and does not overwrite covers changed since removal") {

    /**
     * Setup:
     *
     * An External folder with three images, beside images that stay. The first is in two albums and at a Location, and has a Face
     * of each of two people, whose cover each is. Each has a Face on the second image too, and the second person one on the
     * third. The first file is deleted, and scans remove its asset, which moves each cover to another Face of theirs. Meanwhile
     * one of the albums is deleted, and the second person is given their other Face as cover. Then the file comes back.
     *
     * Assertions:
     *
     * The asset is back in the album that is left and at the Location. The first person has their cover on it again, and the
     * second keeps the one they were given meanwhile. Nothing of what the removal kept is left.
     */
    val files = (1 to 3).map(n => s"$n.png" -> IntegrationTestUtil.generateRandomImagBytesBgr(40 + n)).toMap
    val (dir, archive) = indexed(files)
    val List(first, second, third) = List("1.png", "2.png", "3.png").map(assetAt(archive, _)): @unchecked
    val id = first.persistedId
    val (kept, deleted) = (
      testApp.service.album.addAssetsToNewAlbum(s"Kept ${UUID.randomUUID}", Set(id))._1,
      testApp.service.album.addAssetsToNewAlbum(s"Deleted ${UUID.randomUUID}", Set(id))._1)
    val location = testApp.service.location.addLocation(s"Place ${UUID.randomUUID}", 1, 2)
    testApp.service.location.addAssets(location.persistedId, Set(id))
    val List(left, changed) = List.fill(2)(people.addPerson(Person())): @unchecked
    val List((leftCover, _), (changedCover, onSecond)) = List(left, changed).zipWithIndex.map {
      (person, n) =>
        testContext.addTestFace(person, first, TestContext.unitVector(n)) ->
          testContext.addTestFace(person, second, TestContext.unitVector(n + 10))
    }: @unchecked
    val onThird = testContext.addTestFace(changed, third, TestContext.unitVector(20))
    // Once each has all their Faces, as a Face added may become the cover
    for ((person, cover) <- List(left -> leftCover, changed -> changedCover))
      people.setFaceAsCover(person.persistedId, cover.persistedId)
    def coverOf(person: Person) = people.getById(person.persistedId).coverFaceId

    removed(dir, archive, Set("1.png"))
    coversMovedOf(left, changed).map(_._2) shouldBe Set(leftCover.persistedId, changedCover.persistedId)
    val chosen = List(onSecond, onThird).filterNot(face => coverOf(changed) == face.id).head
    people.setFaceAsCover(changed.persistedId, chosen.persistedId)
    testApp.service.album.deleteById(deleted.persistedId)
    written(dir, "1.png", files("1.png"))
    scanTwice(archive) shouldBe ScanResult.Scanned(0)

    testApp.service.album.getAlbumsOfAsset(id).map(_.persistedId) shouldBe List(kept.persistedId)
    testApp.service.location.getLocationsOfAsset(id).map(_.persistedId) shouldBe List(location.persistedId)
    (coverOf(left), coverOf(changed)) shouldBe (leftCover.id, chosen.id)
    (keptOf(id), coversMovedOf(left, changed)) shouldBe (Kept(isRecoverable = false, None, Set()), Set())
  }

  test("A return blocked by a live duplicate creates no folder") {

    /**
     * Setup:
     *
     * An External folder with an image beside images that stay. Its file is deleted and scans remove its asset. An asset of the
     * same content is then imported. In one transaction, as a scan's return runs, the asset is locked as a Recoverable asset and
     * asked to come back with a file in a directory that no folder mirrors yet.
     *
     * Assertions:
     *
     * The return is refused as one of a content imported meanwhile. The asset stays a Recoverable asset as its removal left it,
     * and no folder mirrors the directory.
     */
    val png = IntegrationTestUtil.generateRandomImagBytesBgr(44)
    val (_, archive, ids) = removedFrom(Map("1.png" -> png), Set("1.png"))
    val id = ids("1.png")
    val kept = keptOf(id)
    testContext.insertAsset(testContext.makeAsset(user = Some(admin)).copy(checksum = Sha256.hex(png)))

    intercept[ContentImportedMeanwhileException] {
      testApp.txManager.withTransaction {
        testApp.service.folder.lockTree()
        val asset = assets.lockRecoverable(id).get
        testApp.service.library.returnExternalAsset(asset, archive, "new/1.png", Set(List("new")))
      }
    }

    (keptOf(id), mirroredFolders(archive)) shouldBe (kept, Set("stay"))
  }

  test("Returning an asset queues its pending Edit render without waiting for another scan") {

    /**
     * Setup:
     *
     * For each change, an External folder with an image whose Edit is rendered, beside images that stay. The Edit is changed, or
     * reverted to the original, and before that is rendered the file is deleted and scans remove the asset. The render then runs,
     * and waits for the original, or finds no asset to write to. The file comes back, and two scans follow.
     *
     * Assertions:
     *
     * Once the asset has come back, the Edit is rendered at the version it was last saved at, with no other scan and no restart.
     */
    val renders = testApp.service.editRender
    val changes = List(
      ("changed", darker.copy(contrast = 10), Outcome.Waiting),
      ("reverted to the original", EditRecipe.Identity, Outcome.Gone))
    for ((change, recipe, outcome) <- changes) withClue(s"$change: ") {
      val png = IntegrationTestUtil.generateRandomImagBytesBgr(44)
      val (dir, archive) = indexed(Map("photo.png" -> png))
      val id = assetAt(archive, "photo.png").persistedId
      try {
        renders.debounce = 50.millis
        edits.save(id, 0, darker, admin)
        rendered(id)
        renders.debounce = 1.hour
        edits.save(id, 1, recipe, admin)
        removed(dir, archive, Set("photo.png"))
        renders.render(id) shouldBe outcome

        renders.debounce = 50.millis
        written(dir, "photo.png", png)
        scanTwice(archive) shouldBe ScanResult.Scanned(0)
        rendered(id)
        edits.status(id).renderedVersion shouldBe Some(2)
      } finally renders.debounce = EditRenderService.DEBOUNCE
    }
  }

  // -- Locks -------------------------------------------------------------------------------------------------------------------

  /**
   * Locks the row of where the Recoverable asset's file was, for a holder of `workWhileHolding`: its return deletes it once the
   * asset is written back with its Faces and memberships, so it waits there with all of those locked
   */
  private def heldPlace(assetId: String): Unit =
    query("SELECT asset_id FROM recoverable_asset WHERE asset_id = ? FOR UPDATE", assetId) should have size 1

  test("Returning an asset serializes with deleting or renaming its owner and uses the resulting account") {

    /**
     * Setup:
     *
     * On PostgreSQL, for each of the two writes and each order: an Admin of their own whose External folder has "a/1.png" and
     * "b/2.png" beside images that stay, all their assets, and which the suite's Admin then takes over by an edit. The file of
     * "a/1.png" is deleted and scans remove its asset; it comes back as "b/3.png", and a scan sees it. As the next scan reads it,
     * either a third transaction holds the folder of "b" while the return waits to write the asset into it, and the suite's Admin
     * deletes or renames the owner, which waits for the asset; then the folder is let go. Or the delete or the rename is held
     * open, the owner's assets written, while the return waits for the asset (`workWhileHolding`).
     *
     * Assertions:
     *
     * Both commit, with no deadlock: the asset comes back with the file in that scan, in the folder of "b" under its new name,
     * and nothing of what its removal kept is left. Whichever is first, the asset is the suite's Admin's after the delete, and
     * its importer record has the owner's new name after the rename.
     *
     * Edge cases:
     *
     * The return writes the asset's row once, so it share-locks no account that the delete or the rename holds (**Lock order**).
     * The owner's External folder is the suite's Admin's, so the delete takes none, and the scan meets the write at the asset.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val users = testApp.service.user
    for (write <- List("delete", "rename"); isReturnFirst <- List(true, false))
      withClue(s"$write, the return first: $isReturnFirst: ") {
        val owner = testContext.persistAdmin()
        val png = IntegrationTestUtil.generateRandomImagBytesBgr(44)
        val files = Map("a/1.png" -> png, "b/2.png" -> IntegrationTestUtil.generateRandomImagBytesBgr(45))
        val (dir, archive) = RequestContext.account.withValue(Some(owner))(indexed(files))
        editTo(archive, dir)
        val id = removed(dir, archive, Set("a/1.png"))("a/1.png")
        val into = assetAt(archive, "b/2.png").folderId
        written(dir, "b/3.png", png)
        scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
        val renamed = owner.copy(name = s"Renamed ${UUID.randomUUID}")
        val opened = users.openForEdit(owner.persistedId).state
        def change(): Unit =
          if (write == "delete") users.delete(admin.persistedId, owner.persistedId): Unit
          else users.update(admin.persistedId, renamed, Map.empty, opened): Unit

        val lines = LoggedLine.during {
          val held =
            if (isReturnFirst)
              workWhileHolding(query("SELECT id FROM folder WHERE id = ? FOR UPDATE", into): Unit)(
                externalFolders.scan(archive.persistedId))(() => change())
            else workWhileHolding(change())(externalFolders.scan(archive.persistedId))()
          held shouldBe (ScanResult.Scanned(0), if (isReturnFirst) List(None) else Nil)
        }

        lines.map(_.message) should contain(cameBack(archive, id, "b/3.png"))
        val back = assets.getById(id)
        (back.folderId, back.fileName, keptOf(id)) shouldBe (into, "3.png", Kept(isRecoverable = false, None, Set()))
        if (write == "delete") back.ownerUserId shouldBe admin.persistedId
        else (back.ownerUserId, back.originalOwner.name) shouldBe (owner.persistedId, renamed.name)
      }
  }

  test("An asset return and deletion of an associated album or Location serialize without leaving a stale membership") {

    /**
     * Setup:
     *
     * On PostgreSQL, for each of an album and a Location and each order: an External folder with an image beside images that
     * stay, the image in two albums or at two Locations. Its file is deleted and scans remove its asset; then it comes back, and
     * a scan sees it. As the next scan reads it, either a third transaction holds the row of where the asset's file was, which
     * the return deletes once it has put the asset back in both, while the return waits there, and one of the two is deleted,
     * which waits for the return; then the row is let go. Or the delete is held open while the return waits for it
     * (`workWhileHolding`).
     *
     * Assertions:
     *
     * Both commit, with no deadlock: the asset comes back with the file in that scan, only in the album or at the Location that
     * is left, and nothing of what its removal kept is left.
     *
     * Edge cases:
     *
     * A return that comes second share-locks the albums and the Locations it puts the asset back in before it writes any
     * membership, so it waits for the delete and passes over the one deleted, where an insert that met the delete at the
     * membership's key would fail the return.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val (albums, locations) = (testApp.service.album, testApp.service.location)
    for (kind <- List("album", "Location"); isReturnFirst <- List(true, false))
      withClue(s"$kind, the return first: $isReturnFirst: ") {
        val png = IntegrationTestUtil.generateRandomImagBytesBgr(44)
        val (dir, archive) = indexed(Map("1.png" -> png))
        val id = assetAt(archive, "1.png").persistedId
        val List(left, deleted) = List("Left", "Deleted").map {
          name =>
            val title = s"$name ${UUID.randomUUID}"
            if (kind == "album") albums.addAssetsToNewAlbum(title, Set(id))._1.persistedId
            else {
              val location = locations.addLocation(title, 1, 2)
              locations.addAssets(location.persistedId, Set(id))
              location.persistedId
            }
        }: @unchecked
        removed(dir, archive, Set("1.png"))
        keptOf(id).memberships shouldBe Set(left, deleted)
        written(dir, "1.png", png)
        scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
        def delete(): Unit = if (kind == "album") albums.deleteById(deleted): Unit else locations.deleteById(deleted): Unit

        val lines = LoggedLine.during {
          val held =
            if (isReturnFirst) workWhileHolding(heldPlace(id))(externalFolders.scan(archive.persistedId))(() => delete())
            else workWhileHolding(delete())(externalFolders.scan(archive.persistedId))()
          held shouldBe (ScanResult.Scanned(0), if (isReturnFirst) List(None) else Nil)
        }

        lines.map(_.message) should contain(cameBack(archive, id, "1.png"))
        val holding =
          if (kind == "album") albums.getAlbumsOfAsset(id).map(_.persistedId)
          else locations.getLocationsOfAsset(id).map(_.persistedId)
        (holding, keptOf(id)) shouldBe (List(left), Kept(isRecoverable = false, None, Set()))
      }
  }

  test("An asset return and Import of the same content serialize, with the first write claiming the content") {

    /**
     * Setup:
     *
     * On PostgreSQL, for each order: an External folder with an image beside images that stay. Its file is deleted and scans
     * remove its asset; then it comes back, and a scan sees it. As the next scan reads it, either an import's insert of an asset
     * of the same content is held open while the return waits for it, at the one live asset that a content may have (`asset_01`).
     * Or a third transaction holds the row of where the asset's file was, which the return deletes once it has written the asset
     * back, while the return waits there, and the import's insert comes and waits for the return; then the row is let go
     * (`workWhileHolding`). An import whose insert committed completes its asset as the scan offers the file.
     *
     * Assertions:
     *
     * Neither deadlocks, and the content goes to whichever was first. After the import's insert, the asset stays a Recoverable
     * asset as its removal left it, the log says that the asset of the import took its content as it came back, and the file is
     * offered to the import, which finds it a duplicate of that asset. After the return, the asset comes back with the file in
     * that scan, and the import's insert is refused as a duplicate.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val (library, repository) = (testApp.service.library, testContext.repository)
    for (isReturnFirst <- List(true, false)) withClue(s"the return first: $isReturnFirst: ") {
      val png = IntegrationTestUtil.generateRandomImagBytesBgr(44)
      val (dir, archive, ids) = removedFrom(Map("1.png" -> png), Set("1.png"))
      val id = ids("1.png")
      written(dir, "1.png", png)
      scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
      val kept = keptOf(id)
      val inserted = new AtomicReference[Option[Asset]](None)
      def insert(): Unit =
        inserted.set(Some(library.persistAndIndex(testContext.makeAsset(user = Some(admin)).copy(checksum = Sha256.hex(png)))))
      // The import completes its asset once its insert has committed, here before the file that the scan offers is checked for a
      // copy
      val completing = pipelineThat(asAdmin(repository)(inserted.get.foreach(library.completeImport(_): Unit)))

      val lines = LoggedLine.during {
        withPipeline(completing) {
          pipeline =>
            // Started once the holder holds
            def scanning = externalFolders.scan(archive.persistedId, pipeline)
            val (result, failures) =
              if (isReturnFirst) workWhileHolding(heldPlace(id))(scanning)(() => insert())
              else workWhileHolding(insert())(scanning)()
            val refused = failures.map(_.map(_.getClass))
            if (isReturnFirst) (result, refused) shouldBe (ScanResult.Scanned(0), List(Some(classOf[DuplicateException])))
            else (result, refused) shouldBe (ScanResult.Scanned(1), Nil)
            settle(archive)
        }
      }

      if (isReturnFirst) {
        lines.map(_.message) should contain(cameBack(archive, id, "1.png"))
        (keptOf(id), inserted.get) shouldBe (Kept(isRecoverable = false, None, Set()), None)
      } else {
        val holder = inserted.get.get.persistedId
        lines.map(_.message) should contain(
          s"Asset [$id] of ${named(archive)} stays a Recoverable asset: " +
            s"asset [$holder] of its content was imported as it came back with 1.png")
        keptOf(id) shouldBe kept
        val file = testContext.importFiles(importsOf(archive).last.persistedId).find(_.relPath == "1.png").get
        (file.outcome, file.assetId) shouldBe (ImportOutcome.Duplicate, Some(holder))
      }
    }
  }
}
