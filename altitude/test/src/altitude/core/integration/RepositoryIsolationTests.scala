package altitude.core.integration

import altitude.test.TestContext
import java.sql.SQLException
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.ValidationException
import altitude.core.dao.AssetDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.*
import altitude.core.service.BaseService
import altitude.core.service.ExternalFolderService
import altitude.core.service.scan.ScanResult
import altitude.core.util.Query
import altitude.core.util.QueryResult
import altitude.core.util.SearchQuery
import altitude.core.util.Util

/** Every read and write of a repository-scoped table stays in the context repository, on both engines */
@DoNotDiscover class RepositoryIsolationTests(override val testApp: Altitude) extends IntegrationTestCore with WholeSearches {

  /**
   * A row of another repository as a scoped DAO reaches it: `key` selects it alone (by ID, or, for the stats and the overrides,
   * which have no ID, by a dimension or a Setting only that repository has), `update` is a harmless change of one column, and
   * `counter` a numeric column for `increment`, where the table has one
   */
  private case class ScopedRow(
      table: String,
      dao: BaseDao[?],
      key: (String, Any),
      update: (String, Any),
      counter: Option[String] = None) {
    def id: Option[String] = Option.when(key._1 == FieldConst.ID)(key._2.toString)
    def keyQuery: Query = new Query().add(key)
  }

  /** The two repositories and a row of each scoped DAO's table in the second, which also holds the memberships and the stats */
  private case class TwoRepositories(first: Repository, second: Repository, rows: List[ScopedRow])

  private val isolationDimension = "isolation_test"
  private val isolationSetting = Settings.FACE_RECOGNITION_COSINE_DISTANCE_THRESHOLD

  override def afterEach(): Unit = {
    deleteOverrides()
    super.afterEach()
  }

  /**
   * A second repository with a row of every scoped table: an asset (with its Search document), a folder, an album and a Location
   * holding the asset, a Person with a Face on it, marked as different from another, an Import with a pending file, a Watch
   * folder and an External folder that each remember a file, a Recoverable asset of that External folder ([[recoverableAsset]]),
   * an entry of its history with a file ([[historyEntry]]), an entry of the Library history ([[libraryHistoryEntry]]), an
   * imported image with a saved Edit, a version of the asset, a stat of its own, an override of a Setting, and a Custom field
   * with a Preset ([[customField]]) and values on the asset ([[customFieldValues]]). The context is the first repository again
   * when it returns.
   */
  private def twoRepositories(): TwoRepositories = {
    val first = testContext.repository
    val second = testContext.persistRepository()
    switchContextRepo(second)

    val asset = testContext.insertAsset(testContext.makeAsset(repository = Some(second)))
    val folder = testApp.service.folder.add("theirs")
    val album = testApp.service.album.add("theirs")
    testApp.service.album.addAssets(album.persistedId, Set(asset.persistedId))
    val location = testApp.service.location.addLocation("theirs", 48.8566, 2.3522)
    testApp.service.location.setLocation(location.persistedId, Set(asset.persistedId))
    val person = testApp.service.person.addPerson(Person())
    val face = testContext.addTestFace(person, asset, TestContext.unitVector(1))
    testApp.service.person.markAsDistinct(person.persistedId, testApp.service.person.addPerson(Person()).persistedId)
    val opened = testApp.service.imports.open(ImportSource.Upload)
    val importFile = testApp.service.imports.addFile(opened.persistedId, "theirs.jpg", sizeBytes = 1)
    val (watchFolder, watchFolderFile) = rememberingWatchFolder("theirs")
    val (externalFolder, externalFile) = unscannedExternalFolder("their archive")
    recoverableAsset(second, externalFolder, album, location, person, face)
    val entry = historyEntry(externalFolder)
    val libraryEntry = libraryHistoryEntry()
    testApp.txManager.withTransaction(testApp.DAO.stats.add(Stat(isolationDimension, 0)))
    testApp.txManager.withTransaction(testApp.DAO.settingOverride.setValues(Map(isolationSetting -> "0.5")))
    // Imported, as an Edit reads the original's orientation
    val edited = testContext.persistAsset(repository = Some(second))
    testApp.service.assetEdit.save(edited.persistedId, 0, EditRecipe.Identity.copy(exposure = 1), testContext.user)
    // Rendered now, so the render the save queued finds nothing to write while the tests compare the rows
    testApp.service.editRender.render(edited.persistedId)
    val field = customField("theirs")
    customFieldValues(field, asset)

    switchContextRepo(first)

    val rows = List(
      ScopedRow(
        "asset",
        testApp.DAO.asset,
        FieldConst.ID -> asset.persistedId,
        FieldConst.Asset.FILENAME -> "changed",
        Some(FieldConst.Asset.SIZE_BYTES)),
      ScopedRow("folder", testApp.DAO.folder, FieldConst.ID -> folder.persistedId, FieldConst.Folder.NAME -> "changed"),
      ScopedRow("album", testApp.DAO.album, FieldConst.ID -> album.persistedId, FieldConst.Album.NAME -> "changed"),
      ScopedRow(
        "location",
        testApp.DAO.location,
        FieldConst.ID -> location.persistedId,
        FieldConst.Location.NAME -> "changed",
        Some(FieldConst.Location.LATITUDE)),
      ScopedRow(
        "person",
        testApp.DAO.person,
        FieldConst.ID -> person.persistedId,
        FieldConst.Person.IS_HIDDEN -> true,
        Some(FieldConst.Person.NUM_OF_FACES)),
      ScopedRow("face", testApp.DAO.face, FieldConst.ID -> face.persistedId, FieldConst.Face.X1 -> 99, Some(FieldConst.Face.X1)),
      ScopedRow(
        "import",
        testApp.DAO.imports,
        FieldConst.ID -> opened.persistedId,
        FieldConst.Import.NAME -> "changed",
        Some(ImportOutcome.Pending.dbValue)),
      ScopedRow(
        "import_file",
        testApp.DAO.importFile,
        FieldConst.ID -> importFile.persistedId,
        FieldConst.ImportFile.REL_PATH -> "changed",
        Some(FieldConst.ImportFile.SIZE_BYTES)
      ),
      ScopedRow(
        "import_watch_folder",
        testApp.DAO.watchFolder,
        FieldConst.ID -> watchFolder.persistedId,
        FieldConst.WatchFolder.NAME -> "changed"),
      ScopedRow(
        "watch_folder_file",
        testApp.DAO.watchFolderFile,
        FieldConst.ID -> watchFolderFile.persistedId,
        FieldConst.WatchFolderFile.REL_PATH -> "changed",
        Some(FieldConst.WatchFolderFile.ATTEMPTS)
      ),
      ScopedRow(
        "external_folder",
        testApp.DAO.externalFolder,
        FieldConst.ID -> externalFolder.persistedId,
        FieldConst.ExternalFolder.PATH -> "changed"),
      ScopedRow(
        "external_file",
        testApp.DAO.externalFile,
        FieldConst.ID -> externalFile.persistedId,
        FieldConst.ExternalFile.REL_PATH -> "changed",
        Some(FieldConst.ExternalFile.ATTEMPTS)
      ),
      ScopedRow(
        "external_history",
        testApp.DAO.externalHistory,
        FieldConst.ID -> entry.persistedId,
        FieldConst.ExternalHistory.NAME -> "changed"),
      ScopedRow(
        "library_history",
        testApp.DAO.libraryHistory,
        FieldConst.ID -> libraryEntry.persistedId,
        FieldConst.LibraryHistory.ACTION -> "changed"),
      ScopedRow("stats", testApp.DAO.stats, FieldConst.Stat.DIMENSION -> isolationDimension, FieldConst.Stat.DIM_VAL -> 7L),
      ScopedRow(
        "asset_edit",
        testApp.DAO.assetEdit,
        FieldConst.AssetEdit.ASSET_ID -> edited.persistedId,
        FieldConst.AssetEdit.LAST_REV -> 5),
      ScopedRow(
        "asset_version",
        testApp.DAO.assetVersion,
        FieldConst.AssetVersion.ASSET_ID -> asset.persistedId,
        FieldConst.AssetVersion.COMMENT -> "changed"),
      ScopedRow(
        "setting_override",
        testApp.DAO.settingOverride,
        FieldConst.Setting.NAME -> isolationSetting,
        FieldConst.VALUE -> "0.4"),
      ScopedRow(
        "custom_field",
        testApp.DAO.customField,
        FieldConst.ID -> field.persistedId,
        FieldConst.CustomField.NAME -> "changed")
    )

    TwoRepositories(first, second, rows)
  }

  /**
   * A Watch folder of the context repository that remembers one file, written through the DAOs: its path is on no disk, so
   * nothing can scan it
   */
  private def rememberingWatchFolder(name: String): (WatchFolder, WatchFolderFile) =
    testApp.txManager.withTransaction {
      val watchFolder = testApp.DAO.watchFolder.add(
        WatchFolder(
          name = name,
          path = s"/nonexistent/watch-folder-${UUID.randomUUID}",
          accountId = testContext.user.persistedId))
      val file = WatchFolderFile(
        id = Some(UUID.randomUUID.toString),
        watchFolderId = watchFolder.persistedId,
        relPath = s"$name.jpg",
        sizeBytes = 1,
        modifiedAt = 1)
      testApp.DAO.watchFolderFile.addAll(Seq(file), java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC))
      (watchFolder, file)
    }

  /**
   * An External folder of the context repository that remembers one file, written through the DAOs: its path is on no disk, so
   * nothing can scan it
   */
  private def unscannedExternalFolder(name: String): (ExternalFolder, ExternalFile) =
    testApp.txManager.withTransaction {
      val path = s"/nonexistent/external-folder-${UUID.randomUUID}"
      val externalFolder = testApp.DAO.externalFolder.add(
        ExternalFolder(folderId = BaseDao.genId, path = path, accountId = testContext.user.persistedId))
      testApp.service.folder.addExternal(externalFolder, name)
      val file = ExternalFile(
        id = Some(BaseDao.genId),
        externalFolderId = externalFolder.persistedId,
        relPath = s"$name.jpg",
        sizeBytes = 1,
        modifiedAt = 1)
      testApp.DAO.externalFile.addAll(Seq(file), Util.utcNow)
      testApp.DAO.externalFolder.setClosedDirectories(
        externalFolder.persistedId,
        List(ClosedDirectory(name, look = 1, foundAt = Util.utcNow.toLocalDateTime)))
      testApp.DAO.externalFolder.addRemoval(
        externalFolder.persistedId,
        Removals(assets = 1, files = 1),
        Util.utcNow,
        forgottenBy = Util.utcNow.minusDays(1))
      (externalFolder, file)
    }

  /**
   * A Recoverable asset of the External folder, in the context repository, as its removal leaves it: an asset with a Face of the
   * Person, made the External folder's and removed as recoverable (`AssetDao.setRemoved`), with where its file was, its
   * membership of the album and of the Location, and the Person's cover moved off that Face to `newCover`, written by
   * hand-written SQL
   */
  private def recoverableAsset(
      repository: Repository,
      externalFolder: ExternalFolder,
      album: Album,
      location: Location,
      person: Person,
      newCover: Face): Asset = {
    val asset = testContext.insertAsset(testContext.makeAsset(repository = Some(repository)))
    // Read again, so that the Person counts an asset already and keeps `newCover` as their cover
    val counted: Person = testApp.service.person.getById(person.persistedId)
    val face = testContext.addTestFace(counted, asset, TestContext.unitVector(4))
    val (repositoryId, assetId) = (repository.persistedId, asset.persistedId)

    testApp.txManager.withTransaction {
      update(
        "UPDATE asset SET folder_id = ?, external_folder_id = ? WHERE id = ?",
        externalFolder.folderId,
        externalFolder.persistedId,
        assetId)
      testApp.DAO.asset.setRemoved(Set(assetId), Util.utcNow)
      update(
        "INSERT INTO recoverable_asset (repository_id, asset_id, external_folder_id, rel_path, size_bytes) VALUES (?, ?, ?, ?, ?)",
        repositoryId,
        assetId,
        externalFolder.persistedId,
        asset.fileName,
        asset.sizeBytes
      )
      update(
        "INSERT INTO recoverable_membership (repository_id, asset_id, album_id) VALUES (?, ?, ?)",
        repositoryId,
        assetId,
        album.persistedId)
      update(
        "INSERT INTO recoverable_membership (repository_id, asset_id, location_id) VALUES (?, ?, ?)",
        repositoryId,
        assetId,
        location.persistedId)
      update(
        "INSERT INTO recoverable_cover (repository_id, person_id, face_id, given_face_id) VALUES (?, ?, ?, ?)",
        repositoryId,
        person.persistedId,
        face.persistedId,
        newCover.persistedId
      )
    }
    asset
  }

  /** An entry of the External folder's history, in the context repository, with a file of it, written through the DAO */
  private def historyEntry(externalFolder: ExternalFolder): ExternalHistoryEntry =
    testApp.txManager.withTransaction {
      val entry = testApp.DAO.externalHistory.add(
        ExternalHistoryEntry(
          externalFolderId = externalFolder.persistedId,
          name = "archive",
          path = externalFolder.path,
          kind = ExternalHistoryKind.Removed))
      testApp.DAO.externalHistory.addFiles(
        Seq(ExternalHistoryFile(entryId = entry.persistedId, relPath = "gone.jpg", assetId = Some(BaseDao.genId))))
      entry
    }

  /** An entry of the Library history of the context repository */
  private def libraryHistoryEntry(): LibraryHistoryEntry =
    testApp.txManager.withTransaction(testApp.DAO.libraryHistory.add(LibraryHistoryEntry(action = HistoryAction.AssetsMoved)))

  /** A keyword field of the context repository with a Preset, both named `name` */
  private def customField(name: String): CustomField = {
    val field = testApp.service.customField.add(name, CustomFieldType.Keyword, hasPresets = true)
    testApp.service.customField.addPreset(field.persistedId, name)
    field
  }

  /** Gives the asset, of the context repository, the Preset of the field, and a value of its own in another field */
  private def customFieldValues(field: CustomField, asset: Asset): Unit = {
    val values = testApp.service.customFieldValue
    values.add(Set(asset.persistedId), field.persistedId, Seq(field.name))
    val withoutPresets = testApp.service.customField.add(s"${field.name} own", CustomFieldType.Keyword)
    values.add(Set(asset.persistedId), withoutPresets.persistedId, Seq("own")): Unit
  }

  /** The second repository's External folder, read in it */
  private def externalFolderOf(repos: TwoRepositories): ExternalFolder =
    RequestContext.repository.withValue(Some(repos.second)) {
      testApp.service.externalFolder.getById(idOf(repos, "external_folder"))
    }

  /** The ID of the second repository's row of the table */
  private def idOf(repos: TwoRepositories, table: String): String =
    repos.rows.find(_.table == table).flatMap(_.id).get

  /** The DAO's generic `query`; an asset is only ever queried through a view, of which `queryAll` reads every asset */
  private def queryOf(row: ScopedRow, q: Query): QueryResult[?] = row.dao match {
    case assets: AssetDao => assets.queryAll(q)
    case dao => dao.query(q)
  }

  test("Generic DAO reads return only rows in the current Library") {

    /**
     * Setup:
     *
     * Two repositories, the second holding a row of every scoped table, its stat of a dimension and its override of a Setting
     * that only it has.
     *
     * Assertions:
     *
     * From the first repository, each DAO's `getById`, `getByIds`, `getOneByQuery` and `query`, given the second repository's ID
     * (or the stat's dimension, the Edit's asset or the overridden Setting), find nothing: the reads of one row fail with
     * `NotFoundException`, and the reads of many are empty. From the second repository the same reads find each row.
     */
    val repos = twoRepositories()

    testApp.txManager.asReadOnly {
      repos.rows.foreach {
        row =>
          withClue(s"${row.table}: ") {
            row.id.foreach {
              id =>
                intercept[NotFoundException](row.dao.getById(id))
                row.dao.getByIds(Set(id)) shouldBe empty
            }
            intercept[NotFoundException](row.dao.getOneByQuery(row.keyQuery))
            queryOf(row, row.keyQuery).records shouldBe empty
          }
      }
    }

    switchContextRepo(repos.second)
    testApp.txManager.asReadOnly {
      repos.rows.foreach {
        row =>
          withClue(s"${row.table}: ") {
            row.id.foreach {
              id =>
                row.dao.getById(id)
                row.dao.getByIds(Set(id)) should have size 1
            }
            row.dao.getOneByQuery(row.keyQuery)
            queryOf(row, row.keyQuery).records should have size 1
          }
      }
    }
  }

  test("Generic DAO writes affect only rows in the current Library") {

    /**
     * Setup:
     *
     * Two repositories, the second holding a row of every scoped table.
     *
     * Assertions:
     *
     * From the first repository, each DAO's `updateById`, `updateByQuery`, `increment` (where the table has a counter),
     * `deleteById` and `deleteByQuery`, given the second repository's ID (or the stat's dimension, the Edit's asset or the
     * overridden Setting), change no row and report 0. Read again, every row of every scoped table of the second repository is as
     * it was: the same values, counters and memberships.
     */
    val repos = twoRepositories()
    val before = testContext.rowsOf(repos.second)

    testApp.txManager.withTransaction {
      repos.rows.foreach {
        row =>
          withClue(s"${row.table}: ") {
            row.id.foreach(id => row.dao.updateById(id, Map(row.update)) shouldBe 0)
            row.dao.updateByQuery(row.keyQuery, Map(row.update)) shouldBe 0
            for (id <- row.id; counter <- row.counter) row.dao.increment(id, counter) shouldBe 0
          }
      }

      repos.rows.foreach {
        row =>
          withClue(s"${row.table}: ") {
            row.id.foreach(id => row.dao.deleteById(id) shouldBe 0)
            row.dao.deleteByQuery(row.keyQuery) shouldBe 0
          }
      }
    }

    testContext.rowsOf(repos.second) shouldEqual before
  }

  test("An update or a delete by an empty query is refused") {

    /**
     * Setup:
     *
     * Two repositories, the second holding a row of every scoped table.
     *
     * Assertions:
     *
     * Each scoped DAO refuses `updateByQuery` and `deleteByQuery` with a query that has no parameters, and so does a service. No
     * row of either repository changes.
     *
     * Edge cases:
     *
     * The account DAO, whose table has no repository, refuses an empty update too: the refusal does not come from the scoping.
     */
    val repos = twoRepositories()
    val firstBefore = testContext.rowsOf(repos.first)
    val secondBefore = testContext.rowsOf(repos.second)

    testApp.txManager.withTransaction {
      intercept[IllegalArgumentException] {
        testApp.DAO.user.updateByQuery(new Query(), Map(FieldConst.User.NAME -> "changed"))
      }

      repos.rows.foreach {
        row =>
          withClue(s"${row.table}: ") {
            intercept[IllegalArgumentException](row.dao.updateByQuery(new Query(), Map(row.update)))
            intercept[IllegalArgumentException](row.dao.deleteByQuery(new Query()))
          }
      }
    }

    intercept[IllegalArgumentException] {
      testApp.service.album.updateByQuery(new Query(), Map(FieldConst.Album.NAME -> "changed"))
    }
    intercept[IllegalArgumentException](testApp.service.album.deleteByQuery(new Query()))

    testContext.rowsOf(repos.first) shouldEqual firstBefore
    testContext.rowsOf(repos.second) shouldEqual secondBefore
  }

  test("A scoped DAO with no repository in the context refuses every generic read and write") {

    /**
     * Setup:
     *
     * Two repositories, the second holding a row of every scoped table, and no repository in the context.
     *
     * Assertions:
     *
     * Each scoped DAO's `getById`, `getByIds`, `getOneByQuery`, `query`, `updateById`, `updateByQuery`, `increment`, `deleteById`
     * and `deleteByQuery` throw for the missing repository, and the second repository's rows are as they were.
     *
     * Edge cases:
     *
     * The DAOs of the tables with no repository (accounts, repositories) still read by ID with none in the context.
     */
    val repos = twoRepositories()
    val before = testContext.rowsOf(repos.second)

    def refused(f: => Any): Unit =
      intercept[RuntimeException](f).getMessage shouldBe "No repository in context"

    testApp.txManager.withTransaction {
      RequestContext.repository.withValue(None) {
        repos.rows.foreach {
          row =>
            withClue(s"${row.table}: ") {
              refused(row.dao.getOneByQuery(row.keyQuery))
              refused(queryOf(row, row.keyQuery))
              refused(row.dao.updateByQuery(row.keyQuery, Map(row.update)))
              refused(row.dao.deleteByQuery(row.keyQuery))
              row.id.foreach {
                id =>
                  refused(row.dao.getById(id))
                  refused(row.dao.getByIds(Set(id)))
                  refused(row.dao.updateById(id, Map(row.update)))
                  row.counter.foreach(counter => refused(row.dao.increment(id, counter)))
                  refused(row.dao.deleteById(id))
              }
            }
        }

        testApp.DAO.user.getById(testContext.user.persistedId).persistedId shouldBe testContext.user.persistedId
        testApp.DAO.repository.getById(repos.second.persistedId).persistedId shouldBe repos.second.persistedId
      }
    }

    testContext.rowsOf(repos.second) shouldEqual before
  }

  test("A service write by ID treats unknown IDs and rows from other Libraries as missing") {

    /**
     * Setup:
     *
     * Two repositories, the second holding an asset, a folder, an album, a Location and a Person.
     *
     * Assertions:
     *
     * From the first repository, `updateById`, `deleteById` and `increment` of the asset and Person services, `updateById`,
     * `delete` and `increment` of the album and Location services, and `updateById` of the folder service, given the second
     * repository's IDs, fail with `NotFoundException`, as they do given an ID that no row has. Every row of the second repository
     * is as it was.
     */
    val repos = twoRepositories()
    val before = testContext.rowsOf(repos.second)
    val idOf: Map[String, String] = repos.rows.flatMap(row => row.id.map(row.table -> _)).toMap

    val (assets, albums, locations, people) =
      (testApp.service.asset, testApp.service.album, testApp.service.location, testApp.service.person)
    // A folder is never deleted by ID: the library service recycles it
    val services: List[(String, BaseService[?], (String, Any), Option[String], Option[String => Any])] = List(
      ("asset", assets, FieldConst.Asset.FILENAME -> "changed", Some(FieldConst.Asset.SIZE_BYTES), Some(assets.deleteById)),
      ("folder", testApp.service.folder, FieldConst.Folder.NAME -> "changed", None, None),
      ("album", albums, FieldConst.Album.NAME -> "changed", None, Some(albums.delete)),
      ("location", locations, FieldConst.Location.NAME -> "changed", Some(FieldConst.Location.LATITUDE), Some(locations.delete)),
      ("person", people, FieldConst.Person.IS_HIDDEN -> true, Some(FieldConst.Person.NUM_OF_FACES), Some(people.deleteById))
    )

    services.foreach {
      case (table, service, update, counter, delete) =>
        List(idOf(table), "unknown").foreach {
          id =>
            withClue(s"$table [$id]: ") {
              intercept[NotFoundException](service.updateById(id, Map(update)))
              counter.foreach(field => intercept[NotFoundException](service.increment(id, field)))
              delete.foreach(delete => intercept[NotFoundException](delete(id)))
            }
        }
    }

    testContext.rowsOf(repos.second) shouldEqual before
  }

  test("External folder reads, listings, edits, pauses, resumes and scans are scoped to the Library") {

    /**
     * Setup:
     *
     * Two repositories, the second holding an External folder, whose one file is an asset's original that changed, and an Admin.
     *
     * Assertions:
     *
     * From the first repository, the External folder service's read, edit, pause and resume of the second repository's fail with
     * `NotFoundException`, its DAO locks no row of it, and the list is empty. "Scan now" is not found either, and a scan finds no
     * such External folder. Nor are its overview, what its removal would take and a retry of its failed files. The statements of
     * a scan and of a refresh, given its ID and its file's path, read nothing of its memory and change no row. Every row of the
     * second repository is as it was.
     */
    val repos = twoRepositories()
    val id = idOf(repos, "external_folder")
    val file = RequestContext.repository.withValue(Some(repos.second)) {
      testApp.txManager.withTransaction {
        val files = testApp.DAO.externalFile
        val file = files.memoryOf(id).values.head
        files.setIndexed(id, file.relPath, file.sizeBytes, file.modifiedAt, "content", idOf(repos, "asset")) shouldBe 1
        files.changed(id, Seq(file), Util.utcNow)
        files.setRead(id, file.relPath, file.sizeBytes, file.modifiedAt, "changed", isSamePicture = true) shouldBe 1
        files.memoryOf(id).values.head
      }
    }
    val before = testContext.rowsOf(repos.second)
    switchContextUser(testContext.persistAdmin())
    val externalFolders = testApp.service.externalFolder

    intercept[NotFoundException](externalFolders.getById(id))
    intercept[NotFoundException](externalFolders.update(id, ExternalFolderSpec("changed", "/nonexistent/changed")))
    intercept[NotFoundException](externalFolders.pause(id))
    intercept[NotFoundException](externalFolders.resume(id))
    intercept[NotFoundException](externalFolders.remove(id))
    intercept[NotFoundException](externalFolders.retryFailed(id))
    intercept[NotFoundException](externalFolders.overview(id))
    intercept[NotFoundException](externalFolders.workOf(id))
    externalFolders.finishRemovals()
    testApp.txManager.withTransaction(testApp.DAO.externalFolder.lock(id)) shouldBe None
    externalFolders.all() shouldBe empty
    intercept[NotFoundException](externalFolders.scanNow(id))
    Await.result(externalFolders.scan(id), 10.seconds) shouldBe ScanResult.Blocked(ExternalFolderService.REMOVED)

    testApp.txManager.withTransaction {
      val files = testApp.DAO.externalFile
      files.memoryOf(id) shouldBe empty
      files.hasOriginals(id) shouldBe false
      files.changed(id, Seq(file.copy(sizeBytes = 2)), Util.utcNow)
      files.wentAway(id, Set(file.relPath), Util.utcNow) shouldBe 0
      files.foundAgain(id, Set(file.relPath), Map(file.relPath -> Some("changed")), Util.utcNow) shouldBe 0
      files.lookAgain(id) shouldBe 0
      val (size, modifiedAt) = (file.sizeBytes, file.modifiedAt)
      files.setRead(id, file.relPath, size, modifiedAt, checksum = "changed", isSamePicture = true) shouldBe 0
      files.setRefreshed(id, file.relPath, size, modifiedAt, "changed", file.assetId.get) shouldBe 0
      files.refreshFailed(id, file.relPath, size, modifiedAt, attempts = 1) shouldBe 0
      files.asTheyWere(Set(file.assetId.get)) shouldBe empty
      files.hold(id, Util.utcNow) shouldBe 0
      files.relink(Seq(file.copy(assetId = None, state = ExternalFileState.Seen)))
      files.forget(Set(file.persistedId)) shouldBe 0
      files.rereadFreed(id) shouldBe 0
      files.rereadFailed(id) shouldBe 0
      files.countsOf(id).byState shouldBe empty
      testApp.DAO.asset.getWork(Set(file.assetId.get)) shouldBe AssetWork(1, 0, 0, 0, 0)
      files.failed(id, file.relPath, file.sizeBytes, file.modifiedAt, maxAttempts = 1) shouldBe 0
      files.setState(id, file.relPath, file.sizeBytes, file.modifiedAt, ExternalFileState.Duplicate, checksum = None) shouldBe 0
      testApp.DAO.externalFolder.scanned(id, Util.utcNow, Some("changed"), Some("changed")) shouldBe 0
      testApp.DAO.externalFolder.setHeld(id, Some(Util.utcNow)) shouldBe 0
      testApp.DAO.externalFolder.settled(id, externalFolderOf(repos).path) shouldBe 0
      files.maybeSeen(id, Set(file.relPath), Util.utcNow) shouldBe 0
      files.accept(Set(file.persistedId)) shouldBe 0
      testApp.DAO.externalFolder.closedDirectories(id) shouldBe empty
      testApp.DAO.externalFolder.setClosedDirectories(id, Nil)
      testApp.DAO.externalFolder.removalsSince(id, Util.utcNow.minusDays(1)) shouldBe Removals()
      testApp.DAO.externalFolder.addRemoval(id, Removals(1, 1), Util.utcNow, forgottenBy = Util.utcNow)
      testApp.DAO.externalFolder.setPathProven(id, externalFolderOf(repos).path) shouldBe 0
      testApp.DAO.externalFolder.setRemoved(id, Util.utcNow) shouldBe 0
      testApp.DAO.asset.getIdsOfExternalFolder(id) shouldBe empty
      testApp.DAO.asset.countOfExternalFolder(id) shouldBe (0, 0)
      testApp.service.folder.recycleExternal(id)
      testApp.service.folder.deleteExternal(id)
      testApp.DAO.folder.recycleEmptied(id) shouldBe 0
    }

    testContext.rowsOf(repos.second) shouldEqual before
  }

  test("Albums in another Library cannot be deleted, cleared or read for membership") {

    /**
     * Setup:
     *
     * Two repositories, the second holding an album with an asset in it.
     *
     * Assertions:
     *
     * From the first repository, the album DAO's membership removal, given the second repository's album and asset, removes
     * nothing; through the album service, deleting the album and removing the asset from it fail with `NotFoundException`, and
     * its asset IDs read as none. Every row of the second repository is as it was: the album and its membership stay.
     */
    val repos = twoRepositories()
    val before = testContext.rowsOf(repos.second)
    val albumId = idOf(repos, "album")
    val assetId = idOf(repos, "asset")

    testApp.txManager.withTransaction(testApp.DAO.album.removeAssets(albumId, Set(assetId))) shouldBe empty
    intercept[NotFoundException](testApp.service.album.removeAssets(albumId, Set(assetId)))
    intercept[NotFoundException](testApp.service.album.delete(albumId))
    testApp.service.album.getAssetIds(albumId) shouldBe empty

    testContext.rowsOf(repos.second) shouldEqual before
  }

  test("Locations in another Library cannot be cleared or read for membership") {

    /**
     * Setup:
     *
     * Two repositories, the second holding a Location with an asset in it.
     *
     * Assertions:
     *
     * From the first repository, the Location DAO's membership removal, given the second repository's Location and asset, removes
     * nothing; through the Location service, removing the asset from it fails with `NotFoundException`, and its asset IDs read as
     * none. Every row of the second repository is as it was: the Location and its membership stay.
     */
    val repos = twoRepositories()
    val before = testContext.rowsOf(repos.second)
    val locationId = idOf(repos, "location")
    val assetId = idOf(repos, "asset")

    testApp.txManager.withTransaction(testApp.DAO.location.removeAssets(locationId, Set(assetId))) shouldBe empty
    intercept[NotFoundException](testApp.service.location.removeAssets(locationId, Set(assetId)))
    testApp.service.location.getAssetIds(locationId) shouldBe empty

    testContext.rowsOf(repos.second) shouldEqual before
  }

  test("Sorting selected assets or a whole search leaves triaged assets in other Libraries untouched") {

    /**
     * Setup:
     *
     * Two repositories. The second holds a folder, a Location and a Person, and a triaged asset in that folder and that Location
     * with a Face of that Person. The first holds a triaged asset of its own.
     *
     * Assertions:
     *
     * From the first repository, a sort of a selection naming the second repository's asset sorts nothing, and neither does a
     * sort of the Triage view narrowed to the second repository's folder, its Location or its Person: the first repository's
     * asset stays in triage too. A sort of the whole Triage view then sorts only the first repository's asset. Every row of the
     * second repository is as it was, its asset still triaged.
     */
    val first = testContext.repository
    val second = testContext.persistRepository()
    switchContextRepo(second)
    val folder = testApp.service.folder.add("theirs")
    val location = testApp.service.location.addLocation("theirs", 48.8566, 2.3522)
    val person = testApp.service.person.addPerson(Person())
    val theirs =
      testContext.insertAsset(testContext.makeAsset(repository = Some(second), folder = Some(folder), isTriaged = true))
    testApp.service.location.setLocation(location.persistedId, Set(theirs.persistedId))
    testContext.addTestFace(person, theirs, TestContext.unitVector(1))
    switchContextRepo(first)
    val mine = testContext.insertAsset(testContext.makeAsset(repository = Some(first), isTriaged = true))
    val secondBefore = testContext.rowsOf(second)

    def mineIsTriaged: Boolean = testApp.service.asset.getById(mine.persistedId).isTriaged
    def triage(
        folderIds: Set[String] = Set.empty,
        locationIds: Set[String] = Set.empty,
        personIds: Set[String] = Set.empty): SearchQuery =
      new SearchQuery(params = SearchQuery.TRIAGE_VIEW, folderIds = folderIds, locationIds = locationIds, personIds = personIds)

    testApp.service.triage.sortAssets(Set(theirs.persistedId)).numOfAssets shouldBe 0
    val narrowedToTheirs = List(
      triage(folderIds = Set(folder.persistedId)),
      triage(locationIds = Set(location.persistedId)),
      triage(personIds = Set(person.persistedId)))
    for (search <- narrowedToTheirs) withClue(s"$search: ") {
      testApp.service.triage.sortMatching(search, description = None).numOfAssets shouldBe 0
    }
    mineIsTriaged shouldBe true

    testApp.service.triage.sortMatching(triage(), description = None).numOfAssets shouldBe 1
    mineIsTriaged shouldBe false
    testContext.rowsOf(second) shouldEqual secondBefore
  }

  test("Excluding asset IDs from another Library leaves the search unchanged") {

    /**
     * Setup:
     *
     * Two repositories, the first with three triaged assets and the second with one.
     *
     * Assertions:
     *
     * From the first repository, the whole of Triage with the second repository's asset excluded counts three, as with nothing
     * excluded. Sorted with one asset of each repository excluded, it sorts the first repository's other two and leaves the
     * excluded one in triage. Every row of the second repository is as it was, its asset still triaged.
     */
    val first = testContext.repository
    val second = testContext.persistRepository()
    switchContextRepo(second)
    val theirs = testContext.insertAsset(testContext.makeAsset(repository = Some(second), isTriaged = true))
    switchContextRepo(first)
    val mine = List.fill(3)(testContext.insertAsset(testContext.makeAsset(repository = Some(first), isTriaged = true)))
    val secondBefore = testContext.rowsOf(second)

    def triageExcluding(assets: Asset*): SearchQuery =
      new SearchQuery(params = SearchQuery.TRIAGE_VIEW, exceptIds = assets.map(_.persistedId).toSet)

    testApp.service.librarySearch.count(triageExcluding(theirs)) shouldBe 3
    testApp.service.triage.sortMatching(triageExcluding(theirs, mine.head), description = None).numOfAssets shouldBe 2

    mine.map(asset => testApp.service.asset.getById(asset.persistedId).isTriaged) shouldBe List(true, false, false)
    testContext.rowsOf(second) shouldEqual secondBefore
  }

  test("Whole-search operations cannot touch another Library or target its folders, albums or Locations") {

    /**
     * Setup:
     *
     * Two repositories, the second with an asset in an album and in a Location, another asset and a folder. The first holds one
     * asset of its own, an album and a Location. From the first, every operation on a whole search but the sort runs on the whole
     * of Browse or of the Trash, with the second repository's asset as its Exclusion.
     *
     * Assertions:
     *
     * A move into the second repository's folder, or to a new folder under it, and an add to or a removal from its album and its
     * Location, fail with `NotFoundException` and change no row of the first. Into the first repository's own, a new folder and a
     * new album, every operation takes its one asset, and the foreign Exclusion excludes nothing: the moves, the adds and the
     * removals, then a recycle, a restore, a second recycle and a purge. Every row of the second repository is as it was.
     */
    val repos = twoRepositories()
    val secondBefore = testContext.rowsOf(repos.second)
    val theirs = Set(idOf(repos, "asset"))
    val browse = new SearchQuery(params = BROWSE, exceptIds = theirs)
    val trash = new SearchQuery(params = TRASH, exceptIds = theirs)
    val (library, albums, locations) = (testApp.service.library, testApp.service.album, testApp.service.location)
    testContext.insertAsset(testContext.makeAsset(repository = Some(repos.first)))
    val folder = testApp.service.folder.add("mine").persistedId
    val album = albums.add("mine").persistedId
    val location = locations.addLocation("mine", 48.8566, 2.3522).persistedId

    val firstBefore = testContext.rowsOf(repos.first)
    intercept[NotFoundException](library.moveMatching(browse, None, idOf(repos, "folder")))
    intercept[NotFoundException](library.moveMatchingToNewFolder(browse, None, "new", idOf(repos, "folder")))
    intercept[NotFoundException](albums.addMatching(idOf(repos, "album"), browse, None))
    intercept[NotFoundException](albums.removeMatching(idOf(repos, "album"), browse, None))
    intercept[NotFoundException](locations.setMatching(idOf(repos, "location"), browse, None))
    intercept[NotFoundException](locations.removeMatching(idOf(repos, "location"), browse, None))
    testContext.rowsOf(repos.first) shouldEqual firstBefore

    library.moveMatching(browse, None, folder).counts shouldBe BatchCounts(taken = 1, duplicates = 0)
    library.moveMatchingToNewFolder(browse, None, "new", folder)._2.moved.size shouldBe 1
    albums.addMatching(album, browse, None).assetIds.size shouldBe 1
    albums.addMatchingToNewAlbum("new", browse, None).assetIds.size shouldBe 1
    albums.removeMatching(album, browse, None).assetIds.size shouldBe 1
    locations.setMatching(location, browse, None).assetIds.size shouldBe 1
    locations.removeMatching(location, browse, None).assetIds.size shouldBe 1
    library.recycleMatching(browse, None).recycled.size shouldBe 1
    library.restoreMatching(trash, None) shouldBe BatchCounts(taken = 1, duplicates = 0)
    library.recycleMatching(browse, None).recycled.size shouldBe 1
    testApp.service.purge.purgeMatching(trash, None, testApp.service.purge.countPurge(trash).bound) shouldBe 1

    testContext.rowsOf(repos.second) shouldEqual secondBefore
  }

  test("Triaged folders and Locations in another Library stay in Triage") {

    /**
     * Setup:
     *
     * Two repositories. The second holds, all added in Triage, the folder Trips with Beach under it and a Category with a
     * Location in it, and a triaged asset in Beach and in that Location. It also has an empty folder and an empty Location of
     * Browse. The first holds a folder, a Location and a sorted asset of its own.
     *
     * Assertions:
     *
     * From the first repository nothing takes the second repository's folders, Location or Category into Browse. Entering Browse
     * by their IDs writes nothing, through the services and through the DAO statements, which read none of them as triaged. A
     * return to Triage by the IDs of the two of Browse writes nothing either. A sort naming their asset sorts nothing. Moving the
     * first repository's sorted asset into their folder, adding it to their Location, adding a folder under their folder, moving
     * a Location into their Category, adding a Location into it and ensuring a path under their folder fail with
     * `NotFoundException`, and moving the first repository's folder under theirs is refused as a move into a folder that does not
     * exist (`ValidationException`). Every row of both repositories is as it was: all four of the second repository's rows are
     * still triaged.
     */
    val first = testContext.repository
    val second = testContext.persistRepository()
    switchContextRepo(second)
    val trips = testApp.service.folder.add("Trips", fromTriage = true)
    val beach = testApp.service.folder.add("Beach", trips.id, fromTriage = true)
    val category = testApp.service.location.addCategory("Italy", fromTriage = true)
    val location = testApp.service.location.addLocation("Rome", 41.9, 12.5, Some(category.persistedId), fromTriage = true)
    val theirs = testContext.insertAsset(testContext.makeAsset(repository = Some(second), isTriaged = true))
    testApp.service.library.moveAssetsToFolder(Set(theirs.persistedId), beach.persistedId)
    testApp.service.location.setLocation(location.persistedId, Set(theirs.persistedId))
    val theirBrowseFolder = testApp.service.folder.add("Work")
    val theirBrowseLocation = testApp.service.location.addLocation("Oslo", 59.9, 10.7)
    switchContextRepo(first)
    val myFolder = testApp.service.folder.add("mine")
    val myLocation = testApp.service.location.addLocation("mine", 48.8566, 2.3522)
    val mySorted = testContext.insertAsset(testContext.makeAsset(repository = Some(first)))
    val firstBefore = testContext.rowsOf(first)
    val secondBefore = testContext.rowsOf(second)
    val theirFolders = Set(trips.persistedId, beach.persistedId)
    val theirLocations = Set(location.persistedId, category.persistedId)

    testApp.service.folder.enterBrowse(theirFolders) shouldBe Set.empty
    testApp.service.location.enterBrowse(theirLocations) shouldBe Set.empty
    testApp.service.folder.returnToTriage(Set(theirBrowseFolder.persistedId)) shouldBe Set.empty
    testApp.service.location.returnToTriage(Set(theirBrowseLocation.persistedId)) shouldBe Set.empty
    testApp.txManager.withTransaction {
      testApp.DAO.folder.clearTriaged(theirFolders) shouldBe Set.empty
      testApp.DAO.location.anyTriaged(theirLocations) shouldBe false
      for (kind <- LocationKind.values) testApp.DAO.location.clearTriaged(theirLocations, kind) shouldBe Set.empty
    }
    testApp.service.triage.sortAssets(Set(theirs.persistedId)).numOfAssets shouldBe 0

    intercept[NotFoundException](testApp.service.library.moveAssetsToFolder(Set(mySorted.persistedId), beach.persistedId))
    intercept[NotFoundException](testApp.service.location.setLocation(location.persistedId, Set(mySorted.persistedId)))
    intercept[NotFoundException](testApp.service.folder.add("under theirs", beach.id))
    intercept[NotFoundException](testApp.service.location.moveToCategory(myLocation.persistedId, Some(category.persistedId)))
    intercept[NotFoundException](testApp.service.location.addLocation("into theirs", 1.0, 2.0, Some(category.persistedId)))
    intercept[NotFoundException](testApp.service.folder.ensurePath(beach.persistedId, Seq("Dunes")))
    intercept[ValidationException](testApp.service.folder.move(myFolder.persistedId, beach.persistedId))

    testContext.rowsOf(first) shouldEqual firstBefore
    testContext.rowsOf(second) shouldEqual secondBefore
    switchContextRepo(second)
    testApp.service.folder.getAll.filter(_.isTriaged).map(_.persistedId).toSet shouldBe theirFolders
    testApp.service.location.getAll.filter(_.isTriaged).map(_.persistedId).toSet shouldBe theirLocations
  }

  test("Another Library's folders cannot be renamed, moved, targeted by a move, deleted or read as a tree") {

    /**
     * Setup:
     *
     * Two repositories, the second holding a folder with a child folder under it, and the first a folder of its own.
     *
     * Assertions:
     *
     * From the first repository, the descendants and ancestors of the second repository's folders, its root included, read as
     * none. So does the path of one, requested alone or with the first repository's folder, in which case only the latter's path
     * is returned. Renaming its folder, moving it, and moving its root folder fail with `NotFoundException`; moving the first
     * repository's folder into either of them is refused as a move into a folder that does not exist (`ValidationException`);
     * deleting its folder fails with `NotFoundException`. Every row of both repositories is as it was.
     */
    val repos = twoRepositories()
    val theirs = idOf(repos, "folder")
    val theirRoot = repos.second.rootFolderId
    switchContextRepo(repos.second)
    val theirChild = testApp.service.folder.add("their child", Some(theirs))
    switchContextRepo(repos.first)
    val mine = testApp.service.folder.add("mine")
    val firstBefore = testContext.rowsOf(repos.first)
    val secondBefore = testContext.rowsOf(repos.second)

    List(theirs, theirRoot).foreach {
      folderId =>
        withClue(s"[$folderId]: ") {
          testApp.service.folder.getChildrenRecursive(folderId) shouldBe empty
        }
    }
    testApp.service.folder.getAncestors(theirChild.persistedId) shouldBe empty
    testApp.service.folder.getPath(theirChild.persistedId) shouldBe empty
    testApp.service.folder.getPaths(Set(theirChild.persistedId, mine.persistedId)).keySet shouldBe Set(mine.persistedId)

    intercept[NotFoundException](testApp.service.folder.rename(theirs, "changed"))
    intercept[NotFoundException](testApp.service.folder.move(theirs, mine.persistedId))
    intercept[NotFoundException](testApp.service.folder.move(theirRoot, mine.persistedId))
    intercept[ValidationException](testApp.service.folder.move(mine.persistedId, theirs))
    intercept[ValidationException](testApp.service.folder.move(mine.persistedId, theirRoot))
    intercept[NotFoundException](testApp.service.library.deleteFolderById(theirs))

    testContext.rowsOf(repos.first) shouldEqual firstBefore
    testContext.rowsOf(repos.second) shouldEqual secondBefore
  }

  test("Another Library's Person cannot be read, changed or used in a merge") {

    /**
     * Setup:
     *
     * Two repositories, the second holding a Person with a Face, and the first a Person with a Face of their own.
     *
     * Assertions:
     *
     * From the first repository, the second repository's Person is not found by ID and their Faces read as none. Hiding, showing
     * or renaming them, marking them as a bad match and setting their cover fail with `NotFoundException`, and so does a merge
     * with them, as the source or as the destination. Taking the second repository's asset from the face counts, or giving it
     * back, changes no count. Every row of both repositories is as it was: both people, their Faces and their counts.
     */
    val repos = twoRepositories()
    val theirId = idOf(repos, "person")
    val theirs = Person(id = Some(theirId))
    val myAsset = testContext.insertAsset(testContext.makeAsset(repository = Some(repos.first)))
    val added = testApp.service.person.addPerson(Person())
    val myFace = testContext.addTestFace(added, myAsset, TestContext.unitVector(2))
    val mine: Person = testApp.service.person.getById(added.persistedId)
    val firstBefore = testContext.rowsOf(repos.first)
    val secondBefore = testContext.rowsOf(repos.second)

    intercept[NotFoundException](testApp.service.person.getById(theirId))
    testApp.service.person.getPersonFaces(theirId) shouldBe empty

    intercept[NotFoundException](testApp.service.person.setVisibility(theirs, isHidden = true))
    intercept[NotFoundException](testApp.service.person.setVisibility(theirs, isHidden = false))
    intercept[NotFoundException](testApp.service.person.markAsBadMatch(theirs))
    intercept[NotFoundException](testApp.service.person.updateName(theirs, "Changed"))
    intercept[NotFoundException](testApp.service.person.setFaceAsCover(theirId, myFace.persistedId))
    intercept[NotFoundException](testApp.service.person.merge(dest = mine, source = theirs))
    intercept[NotFoundException](testApp.service.person.merge(dest = theirs, source = mine))
    intercept[NotFoundException](testApp.service.person.mergeSuggestions(theirId))
    intercept[NotFoundException](testApp.service.person.markAsDistinct(mine.persistedId, theirId))
    testApp.service.person.recycleFacesForAssets(Set(idOf(repos, "asset")))
    testContext.rowsOf(repos.second) shouldEqual secondBefore
    testApp.service.person.restoreFacesForAssets(Set(idOf(repos, "asset")))

    testContext.rowsOf(repos.first) shouldEqual firstBefore
    testContext.rowsOf(repos.second) shouldEqual secondBefore
  }

  test("Another Library's Custom field, its Presets and its values cannot be read or changed") {

    /**
     * Setup:
     *
     * Two repositories, each with an asset and with a Custom field that has a Preset. The second repository's asset has values.
     *
     * Assertions:
     *
     * From the first repository, the form of the second repository's field, a save of it, an add of a Preset, the values to pick
     * from or in use there, the count of the assets with a value in it, and its delete fail with `NotFoundException`. The list
     * has the first repository's field alone. An add, a removal and a clear of values fail the same way, given that field or the
     * second repository's asset, and a read of that asset's values finds none. Every row of the second repository is as it was.
     *
     * Edge cases:
     *
     * The second repository's Preset is not found by a save of the first repository's field that lists or deletes it.
     */
    val repos = twoRepositories()
    val fields = testApp.service.customField
    val theirs = idOf(repos, "custom_field")
    val (theirForm, theirState) = RequestContext.repository.withValue(Some(repos.second))(testContext.openedForm(theirs))
    val mine = customField("mine").persistedId
    val before = testContext.rowsOf(repos.second)

    intercept[NotFoundException](fields.openForEdit(theirs))
    intercept[NotFoundException](fields.saveForm(theirs, theirState, theirForm.copy(name = "changed")))
    intercept[NotFoundException](fields.addPreset(theirs, "changed"))
    intercept[NotFoundException](fields.getOptions(theirs, typed = ""))
    intercept[NotFoundException](fields.getValuesInUse(theirs))
    intercept[NotFoundException](fields.countAssets(theirs))
    intercept[NotFoundException](fields.delete(theirs, confirmed = 1))
    fields.getAll.map(_.persistedId) shouldBe List(mine)

    val theirPreset = theirForm.presets.head
    for (row <- List(theirPreset, theirPreset.copy(text = "changed"), theirPreset.copy(isDeleted = true)))
      intercept[NotFoundException](testContext.saveField(mine)(form => form.copy(presets = List(row))))

    val values = testApp.service.customFieldValue
    val theirAsset = idOf(repos, "asset")
    val myAsset = testContext.insertAsset(testContext.makeAsset(repository = Some(repos.first)))
    values.getValues(Set(theirAsset)) shouldBe empty
    for ((assetId, fieldId, text) <- List((theirAsset, mine, "mine"), (myAsset.persistedId, theirs, "theirs")))
      withClue(s"$text: ") {
        intercept[NotFoundException](values.add(Set(assetId), fieldId, Seq(text)))
        intercept[NotFoundException](values.remove(Set(assetId), fieldId, text))
        intercept[NotFoundException](values.clear(Set(assetId), fieldId))
      }

    testContext.rowsOf(repos.second) shouldEqual before
  }

  test("Another Library's asset cannot be refreshed or queued for rendering and loses no Face") {

    /**
     * Setup:
     *
     * Two repositories, the second holding an asset with a Face and one with a rendered Edit.
     *
     * Assertions:
     *
     * From the first repository, what is read from a file is not written to the second repository's asset, which is not found;
     * its Faces are not deleted, and its Edit is not queued for rendering. Every row of the second repository is as it was.
     */
    val repos = twoRepositories()
    val (asset, edited) = RequestContext.repository.withValue(Some(repos.second)) {
      val edited = testApp.service.asset.queryAll(new Query()).records.find(_.editRev > 0).get
      (testApp.service.asset.getById(idOf(repos, "asset")), edited)
    }
    val before = testContext.rowsOf(repos.second)

    testApp.txManager.withTransaction {
      testApp.DAO.asset.setOfFile(asset.copy(checksum = "changed")) shouldBe 0
      testApp.DAO.assetEdit.setToRender(edited.persistedId, Some((1, 1))) shouldBe 0
      testApp.service.person.deleteAssetFaces(asset.persistedId) shouldBe empty
    }
    intercept[NotFoundException](testApp.service.asset.setOfFile(asset.copy(checksum = "changed")))

    testContext.rowsOf(repos.second) shouldEqual before
  }

  /** A constraint the database checks, as each engine reports its violation */
  private enum Violation(val sqlState: String, val sqliteMessage: String):
    case ForeignKey extends Violation("23503", "FOREIGN KEY constraint failed")
    case NotNull extends Violation("23502", "NOT NULL constraint failed")
    case Check extends Violation("23514", "CHECK constraint failed")

  /** Runs a hand-written write in a transaction of its own, which the database refuses with a violation of `violation` */
  private def refusedAs(violation: Violation)(sql: String, values: Any*): Unit = {
    val ex = intercept[SQLException](testApp.txManager.withTransaction(update(sql, values*)))
    testApp.dataSourceType match {
      case Const.DbEngineName.POSTGRES => ex.getSQLState shouldBe violation.sqlState
      case _ => ex.getMessage should include(violation.sqliteMessage)
    }
  }

  /**
   * In the first repository, a row of every scoped table: an asset with its Search document in a folder, an album and a Location
   * holding it, a Person with a Face on it, marked as different from another, an Import with a pending file, a Watch folder and
   * an External folder that each remember a file, a Recoverable asset of that External folder ([[recoverableAsset]]), an entry of
   * its history with a file ([[historyEntry]]), an entry of the Library history ([[libraryHistoryEntry]]), a saved Edit and a
   * version of the asset, an override of a Setting, and a Custom field with a Preset ([[customField]]) and values on the asset
   * ([[customFieldValues]]). Its IDs by table.
   */
  private def rowsInFirst(repos: TwoRepositories): Map[String, String] = {
    // Imported, as an Edit reads the original's orientation
    val asset = testContext.persistAsset(repository = Some(repos.first))
    val folder = testApp.service.folder.add("mine")
    val album = testApp.service.album.add("mine")
    testApp.service.album.addAssets(album.persistedId, Set(asset.persistedId))
    val location = testApp.service.location.addLocation("mine", 1.0, 1.0)
    testApp.service.location.setLocation(location.persistedId, Set(asset.persistedId))
    val person = testApp.service.person.addPerson(Person())
    val face = testContext.addTestFace(person, asset, TestContext.unitVector(3))
    testApp.service.person.markAsDistinct(person.persistedId, testApp.service.person.addPerson(Person()).persistedId)
    val opened = testApp.service.imports.open(ImportSource.Upload)
    val importFile = testApp.service.imports.addFile(opened.persistedId, "mine.jpg", sizeBytes = 1)
    val (watchFolder, watchFolderFile) = rememberingWatchFolder("mine")
    val (externalFolder, externalFile) = unscannedExternalFolder("my archive")
    recoverableAsset(repos.first, externalFolder, album, location, person, face)
    val entry = historyEntry(externalFolder)
    val libraryEntry = libraryHistoryEntry()
    testApp.service.assetEdit.save(asset.persistedId, 0, EditRecipe.Identity.copy(exposure = 1), testContext.user)
    // Rendered now, so the render the save queued finds nothing to write while the tests compare the rows
    testApp.service.editRender.render(asset.persistedId)
    testApp.txManager.withTransaction(testApp.DAO.settingOverride.setValues(Map(Settings.FACE_RECOGNITION_MATCH_COUNT -> "3")))
    val field = customField("mine")
    customFieldValues(field, asset)

    Map(
      "asset" -> asset.persistedId,
      "folder" -> folder.persistedId,
      "album" -> album.persistedId,
      "location" -> location.persistedId,
      "person" -> person.persistedId,
      "face" -> face.persistedId,
      "import" -> opened.persistedId,
      "import_file" -> importFile.persistedId,
      "import_watch_folder" -> watchFolder.persistedId,
      "watch_folder_file" -> watchFolderFile.persistedId,
      "external_folder" -> externalFolder.persistedId,
      "external_file" -> externalFile.persistedId,
      "external_history" -> entry.persistedId,
      "library_history" -> libraryEntry.persistedId,
      "custom_field" -> field.persistedId
    )
  }

  test("The database refuses a row that references another repository's row") {

    /**
     * Setup:
     *
     * Two repositories, each with a row of every scoped table, a Location category and an asset in no Location in the second, and
     * another Custom field with a Preset in the first.
     *
     * Assertions:
     *
     * A hand-written update of a row of the first repository that points one of its references at the second repository's row is
     * refused by a foreign key violation, one per reference: a Face's asset and Person, an album membership's album and asset, a
     * Location membership's Location and asset, a Search document's asset, a Location's category, a folder's parent and External
     * folder, an asset's folder, External folder and Stack's primary, an Import file's Import, an Import's destination folder, a
     * remembered file's Watch folder, or its External folder and asset, a Watch folder's destination folder, an External folder's
     * top folder (at the commit, as that key is deferred), an Edit's and a version's asset, and what a Recoverable asset keeps:
     * where its file was by its asset and its External folder, a membership's asset, album and Location, and a moved cover's
     * Person, the Face it was on and the Face given in its place, a Preset's Custom field, and the asset, the Custom field and
     * the Preset of an asset's value. A `person_distinct` pair across repositories is refused on insert, as is a file of the
     * External folder history into the second repository's entry, and an entry of the Library history that takes back the second
     * repository's, as the rows of both are written once. Every row of both repositories is as it was.
     *
     * Edge cases:
     *
     * A value cannot name a Preset of another Custom field of its own repository either.
     */
    val repos = twoRepositories()
    val mine = rowsInFirst(repos)
    val first = repos.first.persistedId
    switchContextRepo(repos.second)
    val theirCategory = testApp.service.location.addCategory("their category")
    val theirUnplaced = testContext.insertAsset(testContext.makeAsset(repository = Some(repos.second))).persistedId
    val theirPreset = testContext.getPresets(idOf(repos, "custom_field")).head
    switchContextRepo(repos.first)
    val otherPreset = testContext.getPresets(customField("other").persistedId).head
    val theirAsset = idOf(repos, "asset")
    val firstBefore = testContext.rowsOf(repos.first)
    val secondBefore = testContext.rowsOf(repos.second)

    def foreignKey(sql: String, values: Any*): Unit = refusedAs(Violation.ForeignKey)(sql, values*)
    foreignKey("UPDATE face SET asset_id = ? WHERE id = ?", theirAsset, mine("face"))
    foreignKey("UPDATE face SET person_id = ? WHERE id = ?", idOf(repos, "person"), mine("face"))
    foreignKey("UPDATE album_asset SET album_id = ? WHERE repository_id = ?", idOf(repos, "album"), first)
    foreignKey("UPDATE album_asset SET asset_id = ? WHERE repository_id = ?", theirAsset, first)
    foreignKey("UPDATE location_asset SET location_id = ? WHERE repository_id = ?", idOf(repos, "location"), first)
    // In no Location: for one that is, the unique index would refuse the row first
    foreignKey("UPDATE location_asset SET asset_id = ? WHERE repository_id = ?", theirUnplaced, first)
    foreignKey("UPDATE search_document SET asset_id = ? WHERE asset_id = ?", theirAsset, mine("asset"))
    foreignKey("UPDATE location SET category_id = ? WHERE id = ?", theirCategory.persistedId, mine("location"))
    foreignKey("UPDATE folder SET parent_id = ? WHERE id = ?", idOf(repos, "folder"), mine("folder"))
    foreignKey("UPDATE asset SET folder_id = ? WHERE id = ?", idOf(repos, "folder"), mine("asset"))
    foreignKey("UPDATE import_file SET import_id = ? WHERE id = ?", idOf(repos, "import"), mine("import_file"))
    foreignKey("UPDATE import SET dest_folder_id = ? WHERE id = ?", idOf(repos, "folder"), mine("import"))
    foreignKey(
      "UPDATE watch_folder_file SET watch_folder_id = ? WHERE id = ?",
      idOf(repos, "import_watch_folder"),
      mine("watch_folder_file"))
    foreignKey(
      "UPDATE import_watch_folder SET dest_folder_id = ? WHERE id = ?",
      idOf(repos, "folder"),
      mine("import_watch_folder"))
    foreignKey("UPDATE external_folder SET folder_id = ? WHERE id = ?", idOf(repos, "folder"), mine("external_folder"))
    foreignKey("UPDATE folder SET external_folder_id = ? WHERE id = ?", idOf(repos, "external_folder"), mine("folder"))
    foreignKey("UPDATE asset SET external_folder_id = ? WHERE id = ?", idOf(repos, "external_folder"), mine("asset"))
    foreignKey("UPDATE asset SET stack_primary_id = ? WHERE id = ?", theirAsset, mine("asset"))
    foreignKey(
      "UPDATE external_file SET external_folder_id = ? WHERE id = ?",
      idOf(repos, "external_folder"),
      mine("external_file"))
    foreignKey("UPDATE external_file SET asset_id = ? WHERE id = ?", theirAsset, mine("external_file"))
    for (table <- List("external_closed_directory", "external_removal"))
      foreignKey(s"UPDATE $table SET external_folder_id = ? WHERE repository_id = ?", idOf(repos, "external_folder"), first)
    for (table <- List("asset_edit", "asset_version"))
      foreignKey(s"UPDATE $table SET asset_id = ? WHERE asset_id = ?", theirAsset, mine("asset"))
    foreignKey(
      "UPDATE custom_field_preset SET field_id = ? WHERE field_id = ?",
      idOf(repos, "custom_field"),
      mine("custom_field"))
    foreignKey("UPDATE custom_field_value SET asset_id = ? WHERE repository_id = ?", theirAsset, first)
    // On the value that names no Preset: on the other, the key of the Preset would refuse it too
    foreignKey(
      "UPDATE custom_field_value SET field_id = ? WHERE repository_id = ? AND preset_id IS NULL",
      idOf(repos, "custom_field"),
      first)
    for (preset <- List(theirPreset, otherPreset))
      foreignKey(
        "UPDATE custom_field_value SET preset_id = ? WHERE repository_id = ? AND preset_id IS NOT NULL",
        preset.persistedId,
        first)
    foreignKey("UPDATE recoverable_asset SET asset_id = ? WHERE repository_id = ?", theirAsset, first)
    foreignKey(
      "UPDATE recoverable_asset SET external_folder_id = ? WHERE repository_id = ?",
      idOf(repos, "external_folder"),
      first)
    foreignKey("UPDATE recoverable_membership SET asset_id = ? WHERE repository_id = ?", theirUnplaced, first)
    // Each on the row of its own kind: on the other's, the check that a row is of one kind would refuse it first
    foreignKey(
      "UPDATE recoverable_membership SET album_id = ? WHERE repository_id = ? AND album_id IS NOT NULL",
      idOf(repos, "album"),
      first)
    foreignKey(
      "UPDATE recoverable_membership SET location_id = ? WHERE repository_id = ? AND location_id IS NOT NULL",
      idOf(repos, "location"),
      first)
    foreignKey("UPDATE recoverable_cover SET person_id = ? WHERE repository_id = ?", idOf(repos, "person"), first)
    // Sorted, or the table's check would fail before the foreign key
    foreignKey(
      "INSERT INTO person_distinct (repository_id, person_id, other_person_id) VALUES (?, ?, ?)",
      first :: List(mine("person"), idOf(repos, "person")).sorted*)
    for (column <- List("face_id", "given_face_id"))
      foreignKey(s"UPDATE recoverable_cover SET $column = ? WHERE repository_id = ?", idOf(repos, "face"), first)
    foreignKey(
      "INSERT INTO external_history_file (id, repository_id, entry_id, rel_path) VALUES (?, ?, ?, ?)",
      BaseDao.genId,
      first,
      idOf(repos, "external_history"),
      "mine.jpg"
    )
    foreignKey(
      """INSERT INTO library_history (id, repository_id, action, names, detail, undoes_id)
           VALUES (?, ?, 'asset_moved', '', '{}', ?)""",
      BaseDao.genId,
      first,
      idOf(repos, "library_history")
    )

    testContext.rowsOf(repos.first) shouldEqual firstBefore
    testContext.rowsOf(repos.second) shouldEqual secondBefore
  }

  test("The database refuses a row of a scoped table with no repository") {

    /**
     * Setup:
     *
     * A repository with a row of every scoped table.
     *
     * Assertions:
     *
     * A hand-written update that clears the repository of the table's rows is refused by a NOT NULL violation, for every scoped
     * table, and every row is as it was.
     *
     * Edge cases:
     *
     * The tables of the External folder history and of the Library history refuse every update, so a row of each with no
     * repository is refused as it is written instead.
     */
    val repos = twoRepositories()
    val mine = rowsInFirst(repos)
    val first = repos.first.persistedId
    val before = testContext.rowsOf(repos.first)
    // Each statement with its values
    val written: Map[String, (String, List[Any])] = Map(
      "external_history" -> (
        "INSERT INTO external_history (id, repository_id, external_folder_id, name, path, kind) VALUES (?, NULL, ?, ?, ?, ?)",
        List(BaseDao.genId, idOf(repos, "external_folder"), "archive", "/archive", ExternalHistoryKind.Deleted.dbValue)
      ),
      "external_history_file" -> (
        "INSERT INTO external_history_file (id, repository_id, entry_id, rel_path) VALUES (?, NULL, ?, ?)",
        List(BaseDao.genId, mine("external_history"), "mine.jpg")
      ),
      "library_history" -> (
        "INSERT INTO library_history (id, repository_id, action, names, detail) VALUES (?, NULL, 'asset_moved', '', '{}')",
        List(BaseDao.genId)
      )
    )

    TestContext.SCOPED_TABLES.foreach {
      table =>
        withClue(s"$table: ") {
          val (sql, values) =
            written.getOrElse(table, (s"UPDATE $table SET repository_id = NULL WHERE repository_id = ?", List(first)))
          refusedAs(Violation.NotNull)(sql, values*)
        }
    }

    testContext.rowsOf(repos.first) shouldEqual before
  }

  test("The database stores as recoverable only an External asset marked for purging, with the time of its removal") {

    /**
     * Setup:
     *
     * A repository with an External folder, and an asset for each case: one of the Library's own marked for purging, one of the
     * External folder that is live, one of the External folder marked for purging with no time of its removal, and one of the
     * External folder marked for purging at a time.
     *
     * Assertions:
     *
     * A hand-written update that marks the asset recoverable, with what its case sets, is refused by a check violation for the
     * first three, each of which stays unrecoverable, and stored for the last.
     */
    val (externalFolder, _) = unscannedExternalFolder("archive")
    val removed = List("is_recycled = TRUE", "is_purged = TRUE", "recycled_at = CURRENT_TIMESTAMP")
    val cases = List(
      ("a Library asset marked for purging", false, removed, false),
      ("a live External asset", true, Nil, false),
      ("an External asset marked for purging with no time of its removal", true, removed.init, false),
      ("an External asset marked for purging", true, removed, true)
    )

    for ((name, isExternal, removal, isStored) <- cases) withClue(s"$name: ") {
      val assetId = testContext.insertAsset().persistedId
      val external = Option.when(isExternal)("external_folder_id = ?" -> externalFolder.persistedId)
      val assignments = external.map(_._1).toList ::: removal ::: List("is_recoverable = TRUE")
      val sql = s"UPDATE asset SET ${assignments.mkString(", ")} WHERE id = ?"
      val values = external.map(_._2).toList :+ assetId

      if (isStored) testApp.txManager.withTransaction(update(sql, values*))
      else refusedAs(Violation.Check)(sql, values*)
      val recoverable = testApp.txManager.asReadOnly {
        query("SELECT id FROM asset WHERE id = ? AND is_recoverable = TRUE", assetId)
      }
      recoverable.nonEmpty shouldBe isStored
    }
  }

  test("A triaged asset is stored in no folder, and its model reads an empty folder ID") {

    /**
     * Setup:
     *
     * A repository with a triaged asset, in no folder, and a sorted asset in its root folder.
     *
     * Assertions:
     *
     * The triaged asset's row holds NULL, which the asset's folder key does not check, and its model reads an empty folder ID.
     * The sorted asset's row and model hold the root folder. Once the triaged asset is moved into the root folder, its row holds
     * that folder.
     */
    val triaged = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    val sorted = testContext.insertAsset()
    val rootFolderId = testContext.repository.rootFolderId

    def storedFolderOf(asset: Asset): Option[String] = testApp.txManager.asReadOnly {
      query("SELECT folder_id FROM asset WHERE id = ?", asset.persistedId).head
        .get("folder_id")
        .flatMap(Option(_))
        .map(_.toString)
    }

    storedFolderOf(triaged) shouldBe None
    (testApp.service.asset.getById(triaged.persistedId): Asset).folderId shouldBe ""
    testApp.service.asset.queryAll(new Query().add(FieldConst.ID -> triaged.persistedId)).records.head.folderId shouldBe ""
    storedFolderOf(sorted) shouldBe Some(rootFolderId)
    (testApp.service.asset.getById(sorted.persistedId): Asset).folderId shouldBe rootFolderId

    testApp.service.library.moveAssetsToFolder(Set(triaged.persistedId), rootFolderId)
    storedFolderOf(triaged) shouldBe Some(rootFolderId)
  }

  test("A cover must reference a Face, and deleting that Face clears the cover") {

    /**
     * Setup:
     *
     * A repository with a Person whose cover is their one Face.
     *
     * Assertions:
     *
     * A hand-written update that sets the Person's cover to an ID that is no Face is refused by a foreign key violation, and the
     * cover stays. Deleting the cover Face by hand, with no repick before it, leaves the Person with no cover.
     */
    val person = testApp.service.person.addPerson(Person())
    val face = testContext.addTestFace(person, testContext.insertAsset(), TestContext.unitVector(1))
    (testApp.service.person.getById(person.persistedId): Person).coverFaceId shouldBe Some(face.persistedId)

    refusedAs(Violation.ForeignKey)(
      "UPDATE person SET cover_face_id = ? WHERE id = ?",
      UUID.randomUUID.toString,
      person.persistedId)
    (testApp.service.person.getById(person.persistedId): Person).coverFaceId shouldBe Some(face.persistedId)

    testApp.txManager.withTransaction(update("DELETE FROM face WHERE id = ?", face.persistedId))
    (testApp.service.person.getById(person.persistedId): Person).coverFaceId shouldBe None
  }
}
