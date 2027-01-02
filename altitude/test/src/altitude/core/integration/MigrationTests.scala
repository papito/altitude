package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import altitude.test.TestContext
import altitude.test.TestFocus
import altitude.test.TestMigrations
import altitude.test.TestVideos
import ch.qos.logback.classic.Level
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.SnapshotException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.AssetVersion
import altitude.core.models.CustomFieldType
import altitude.core.models.MigrationStatus
import altitude.core.models.Settings
import altitude.core.models.StepMessage
import altitude.core.models.StepState
import altitude.core.models.VersionSource
import altitude.core.service.migration.Batch
import altitude.core.service.migration.DatabaseSnapshot
import altitude.core.service.migration.MigrationService
import altitude.core.service.migration.MigrationService.DatabaseState
import altitude.core.service.migration.MigrationVersion
import altitude.core.service.migration.ScriptStep
import altitude.core.suites.TestDatabase
import altitude.core.transactions.TransactionManager
import altitude.core.util.Query
import altitude.core.util.SearchQuery
import altitude.core.util.Sha256

/** The Migration of a database that is behind, with the versions of [[TestMigrations]] or, from version 1, the app's own */
@DoNotDiscover class MigrationTests(override val testApp: Altitude) extends IntegrationTestCore with TestFocus {

  // The file exists only on SQLite
  private val database = Altitude.sqliteFileOf(testApp.config)

  private def filesBesideDatabase: Set[String] = Option(database.getParent.toFile.list).fold(Set.empty)(_.toSet)

  // Each test leaves the database at another schema version, and on SQLite a snapshot of it
  override def afterEach(): Unit = {
    TestDatabase.reset(testApp)
    filesBesideDatabase.filter(_.startsWith("altitude-v")).foreach(name => Files.delete(database.resolveSibling(name)))
    super.afterEach()
  }

  private def buildWith(versions: List[MigrationVersion]): MigrationService =
    MigrationService(testApp.config, testApp.txManager, versions, TestMigrations.SCRIPTS_DIR)

  /** The schema version, and the one that a Migration under way leads to */
  private def storedVersions: (Int, Option[Int]) = {
    val system = testApp.service.system.readMetadata
    (system.version, system.upgradingTo)
  }

  /** Sets the stored versions, whatever they are, in the current transaction */
  private def store(version: Int, upgradingTo: Option[Int]): Unit =
    update("UPDATE system SET version = ?, upgrading_to = ?", version, upgradingTo.orNull)

  /** What a start of the build would tell the migration page: the plan, with what the database knows of it */
  private def statusFor(build: MigrationService): MigrationStatus = build.state match {
    case database: DatabaseState.Behind => build.statusOf(database)
    case other => fail(s"The database is $other")
  }

  /** What ran, in order: the step, the last item of its batch (0 for a script), and the stored versions that it found */
  private def stepLog: List[(Any, Any, Any, Any)] =
    testApp.txManager.asReadOnly(query("SELECT * FROM step_log ORDER BY id")).map {
      row => (row("step"), row("item"), row("found_version"), row("upgrading_to"))
    }

  /** The log of a Migration to version 12 in which everything ran once */
  private val WHOLE_LOG = List(
    ("add-log", 0, 10, 12),
    ("log-items", 2, 10, 12),
    ("log-items", 4, 10, 12),
    ("log-items", 5, 10, 12),
    ("write-files", 2, 11, 12),
    ("write-files", 4, 11, 12),
    ("write-files", 5, 11, 12),
    ("finish-log", 0, 11, 12)
  )

  test("A database two versions behind gets every step in order, and each version is stamped after its last step") {

    /**
     * Setup:
     *
     * The test database at the app's schema version, and a build with two versions after it: the first with a script and a data
     * step, the second with a data step that writes files and a script. Each script and each batch logs the versions that it
     * finds. The first script also adds a column to the `system` table. The last one adds a constraint to the log, for which
     * SQLite needs a new table, and a note refers to a row of the log (`ON DELETE CASCADE`). The database has two assets.
     *
     * Assertions:
     *
     * Every step ran in the registry's order, a data step batch by batch, and the files are there. All steps of a version found
     * the version before it, and a Migration to the last one under way. The database ends at the last version, with no Migration
     * under way. The note is still there. Before the Migration, the later build counts the two assets.
     */
    for (_ <- 1 to 2) testContext.persistAsset()
    val build = buildWith(TestMigrations.versions())
    build.assetCount shouldBe 2

    build.migrate(Map.empty)

    stepLog shouldBe WHOLE_LOG
    val filesDir = Path.of(testApp.dataPath, Const.DataStore.REPOSITORIES)
    for (item <- 1 to 5) Files.exists(TestMigrations.fileOf(filesDir, item)) shouldBe true
    storedVersions shouldBe (12, None)
    testApp.txManager.asReadOnly(query("SELECT log_id FROM step_note")) should have size 1
  }

  test("A later build resumes a Migration after its last saved batch and repeats no finished step") {

    /**
     * Setup:
     *
     * A build with one version after the app's, stopped during the second batch of its data step. Then a build with one version
     * more.
     *
     * Assertions:
     *
     * The stop leaves the script and the first batch done, the version unstamped and the Migration under way. The later build
     * goes on from the second batch, without the script, and then does its own version.
     *
     * Edge cases:
     *
     * The Migration leads to the later build's version from then on, so the stamp of the first version does not end it.
     */
    val stopped = TestMigrations.versions(beforeSave = {
      case ("log-items", Batch("4", _)) => throw new RuntimeException("The server stops")
      case (_, batch) => batch
    })
    intercept[IllegalStateException](buildWith(stopped.take(1)).migrate(Map.empty))

    val beforeStop = List(("add-log", 0, 10, 11), ("log-items", 2, 10, 11))
    stepLog shouldBe beforeStop
    storedVersions shouldBe (10, Some(11))

    buildWith(TestMigrations.versions()).migrate(Map.empty)

    stepLog shouldBe beforeStop ++ WHOLE_LOG.drop(2)
    storedVersions shouldBe (12, None)
  }

  test("A failed step keeps the finished work, leaves the version unstamped and completes on a second try") {

    /**
     * Setup:
     *
     * A Migration of two versions that fails once, in the second batch of the second version's data step: the step throws, a
     * native library that it needs does not load, another server saves a batch of the step first, or the batch ends at the
     * position where it began. Then it is run again. An earlier Migration of one step brought the database to its version.
     *
     * Assertions:
     *
     * Each failure reaches the caller and is logged once, as an error that names the version and the step. The first version and
     * the first batch are kept, the second batch is not, and the Migration is still under way. The second try does what is left.
     *
     * A start after the failure tells the migration page of every step of both versions, in order: those of the first, which is
     * stamped, with their counts and times, the failed one with the items of its first batch, and the last as not begun. On
     * SQLite the copy of the database comes first, as finished.
     *
     * Edge cases:
     *
     * The step of the earlier Migration is not among them.
     */
    val earlier = MigrationVersion(10, List(ScriptStep("earlier", StepMessage("Of an earlier Migration"))))
    val steps = testApp.DAO.migrationStep
    val failures = List[(String, Batch => Batch)](
      "The step throws" -> (_ => throw new RuntimeException("No space left")),
      "A library does not load" -> (_ => throw new UnsatisfiedLinkError("No such library")),
      "Another server is first" -> {
        batch =>
          update("UPDATE migration_step SET position = '5' WHERE key = 'write-files'")
          batch
      },
      "The batch ends where it began" -> (_.copy(position = "2"))
    )

    for ((failure, fail) <- failures) withClue(s"$failure: ") {
      TestDatabase.reset(testApp)
      testApp.txManager.withTransaction {
        steps.begin(earlier.number, "earlier", total = None)
        steps.end(earlier.number, "earlier")
      }
      var hasFailed = false
      val build = buildWith(earlier :: TestMigrations.versions(beforeSave = {
        case ("write-files", batch @ Batch("4", _)) if !hasFailed =>
          hasFailed = true
          fail(batch)
        case (_, batch) => batch
      }))

      val errors = LoggedLine.during(intercept[IllegalStateException](build.migrate(Map.empty))).filter(_.level == Level.ERROR)
      errors should have size 1
      errors.head.message should (include("version 12").and(include("write-files")))
      stepLog shouldBe WHOLE_LOG.take(5)
      storedVersions shouldBe (11, Some(12))

      val status = statusFor(build)
      val (copies, ofVersions) = status.steps.partition(_.version.isEmpty)
      ofVersions.map(step => (step.version.get, step.key, step.state, step.done, step.total)) shouldBe List(
        (11, "add-log", StepState.Finished, 0, None),
        (11, "log-items", StepState.Finished, 5, Some(5)),
        (12, "write-files", StepState.Waiting, 2, Some(5)),
        (12, "finish-log", StepState.Waiting, 0, None)
      )
      ofVersions.map(step => (step.startedAt.isDefined, step.endedAt.isDefined)) shouldBe
        List((true, true), (true, true), (true, false), (false, false))
      val isSqlite = testApp.dataSourceType == Const.DbEngineName.SQLITE
      copies.map(copy => (copy.state, copy.startedAt)) shouldBe (if (isSqlite) List((StepState.Finished, None)) else Nil)
      status.snapshot.isDefined shouldBe isSqlite

      build.migrate(Map.empty)

      stepLog shouldBe WHOLE_LOG
      storedVersions shouldBe (12, None)
    }
  }

  test("A database that a newer version or another server has taken further is refused and left unchanged") {

    /**
     * Setup:
     *
     * A build at version 12, and a database at version 11 or 12 with a Migration to version 13 under way, then one at version 13.
     * Each time the check that a start runs, and a Migration. Then a Migration from version 10, during whose last batch of
     * version 11 another server finishes the Migration to version 12.
     *
     * Assertions:
     *
     * Both refuse the newer database, naming version 13 and the build's, and the stored versions stay as they are. The Migration
     * that was overtaken fails, naming the other server as the reason, and does not put version 11 back.
     */
    val build = buildWith(TestMigrations.versions())

    for ((version, upgradingTo) <- List(11 -> Some(13), 12 -> Some(13), 13 -> None)) withClue(s"$version, $upgradingTo: ") {
      testApp.txManager.withTransaction(store(version, upgradingTo))

      for (attempt <- List(() => build.ensureSchema(), () => build.migrate(Map.empty))) {
        val refusal = intercept[IllegalStateException](attempt()).getMessage
        raw"\d+".r.findAllIn(refusal).toSet shouldBe Set("13", "12")
      }
      storedVersions shouldBe (version, upgradingTo)
    }

    TestDatabase.reset(testApp)
    val overtaken = buildWith(TestMigrations.versions(beforeSave = {
      case ("log-items", batch @ Batch("5", _)) =>
        store(12, upgradingTo = None)
        batch
      case (_, batch) => batch
    }))
    intercept[IllegalStateException](overtaken.migrate(Map.empty)).getMessage should include("Another server")
    storedVersions shouldBe (12, None)
  }

  test("On SQLite a Migration first copies the database, and changes nothing if it cannot") {

    /**
     * Setup:
     *
     * On SQLite alone, with other copies beside the database: one of version 1, whose name has a later time, and an older one of
     * version 10. First a Migration that cannot give its copy of the database a name, as a directory already has it. Then one
     * that can, although a crash left an unfinished copy. It stops during the second batch of its first data step, and is
     * resumed.
     *
     * Assertions:
     *
     * The first Migration fails with an error that tells a failed copy from a failed step. It changes nothing and leaves no
     * unfinished copy. The second one's copy is the only file added beside the database, and the one that the migration page
     * names. Its name has the old version, it holds the rows of the database, and a build of the old version can use it as it is.
     *
     * Edge cases:
     *
     * The resumed Migration makes no new copy, which would hold the steps done before the stop.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.SQLITE)
    val now = Instant.now
    for ((version, days) <- List(1 -> 1, 10 -> -1))
      Files.createFile(database.resolveSibling(DatabaseSnapshot.nameAt(version, now.plus(days, ChronoUnit.DAYS))))
    val before = filesBesideDatabase
    val build = buildWith(TestMigrations.versions())

    // Two names, as the next minute may begin before the copy is made
    val inTheWay = List(now, now.plusSeconds(60)).map(time => database.resolveSibling(DatabaseSnapshot.nameAt(10, time)))
    inTheWay.foreach(Files.createDirectory(_))
    try {
      intercept[SnapshotException](build.migrate(Map.empty))
      filesBesideDatabase shouldBe before ++ inTheWay.map(_.getFileName.toString)
      storedVersions shouldBe (10, None)
    } finally inTheWay.foreach(Files.delete)

    Files.writeString(database.resolveSibling(s"${database.getFileName}.partial"), "Half a database")
    val stopped = TestMigrations.versions(beforeSave = {
      case ("log-items", Batch("4", _)) => throw new RuntimeException("The server stops")
      case (_, batch) => batch
    })
    intercept[IllegalStateException](buildWith(stopped).migrate(Map.empty))
    val snapshot = database.resolveSibling(statusFor(build).snapshot.get)
    build.migrate(Map.empty)

    snapshot.getFileName.toString should fullyMatch.regex("""altitude-v10-\d{4}-\d{2}-\d{2}-\d{4}\.db""")
    filesBesideDatabase shouldBe before + snapshot.getFileName.toString
    val manager = new TransactionManager(Altitude.withSqliteFile(testApp.config, snapshot), None, () => None)
    try {
      MigrationService(testApp.config, manager).state shouldBe DatabaseState.Current
      manager.asReadOnly {
        query("SELECT id FROM account").map(_("id")) should contain(testContext.user.persistedId)
        query("SELECT name FROM sqlite_master WHERE name = 'step_log'") shouldBe empty
      }
    } finally manager.shutdown()
  }

  /** An Admin and a Library with these IDs, as rows that every schema version takes, in the current transaction */
  private def addLibraryOf(account: String, library: String): Unit = {
    update(s"""INSERT INTO account (id, email, email_key, username, username_key, name, account_type, password_hash)
                    VALUES ('$account', 'ann@example.com', 'ann@example.com', 'ann', 'ann', 'Ann', 'Admin', 'none')""")
    update(s"""INSERT INTO repository (id, name, name_key, root_folder_id, file_store_type, file_store_config)
                    VALUES ('$library', 'Family', 'family', '$library', 'fs', '{}')""")
  }

  /** Stores an original for the asset with this ID in the context Library, as the step that makes the Large Previews reads it */
  private def storeOriginal(asset: String, extension: String, content: Array[Byte]): Unit = {
    val name = testContext.storedName(Const.DataStore.FILES, asset, s".$extension")
    FileUtils.writeByteArrayToFile(Path.of(testApp.dataPath, Const.DataStore.REPOSITORIES, name).toFile, content)
  }

  test("After an upgrade from version 1, an asset is found as before and takes a value in a Custom field") {

    /**
     * Setup:
     *
     * A database with the frozen schema of version 1. It has an asset that was last updated in January 2025, with its Search
     * document, its original, and metadata, which version 1 could store but no page let anyone enter. Then the app's own
     * Migration.
     *
     * Assertions:
     *
     * The database is at the app's version. A search for the start of a word of the file name finds the asset, whose Date Updated
     * is as it was. The asset takes a value in a new Custom field, and a search for the value finds it too.
     */
    TestDatabase.wipe(testApp)
    MigrationService(testApp.config, testApp.txManager, versions = Nil, migrationsDir = "/schema-scripts/version-1")
      .ensureSchema()
    val (library, account) = (testContext.repository.persistedId, testContext.user.persistedId)
    val (asset, field) = (BaseDao.genId, BaseDao.genId)
    testApp.txManager.withTransaction {
      addLibraryOf(account, library)
      update(s"""INSERT INTO metadata_field (id, repository_id, name, name_key, field_type)
                      VALUES ('$field', '$library', 'Mood', 'mood', 'KEYWORD')""")
      update(s"""INSERT INTO asset (id, repository_id, owner_user_id, checksum, media_type, media_subtype, mime_type, area_size,
                                    filename, filename_sort, size_bytes, is_pipeline_processed, original_owner, user_metadata,
                                    updated_at)
                      VALUES ('$asset', '$library', '$account', 'checksum', 'image', 'jpeg', 'image/jpeg', 1, 'Beach day.jpg', '1',
                              1, TRUE, '{"id": "$account", "name": "Ann", "username": "ann", "email": "ann@example.com"}',
                              '{"$field": [{"id": "1", "value": "calm"}]}', '2025-01-02 03:04:05.678')""")
      update(s"""INSERT INTO metadata_parameter (repository_id, asset_id, field_id, field_value_kw)
                      VALUES ('$library', '$asset', '$field', 'calm')""")
      update(s"""INSERT INTO search_document (repository_id, asset_id, body)
                      VALUES ('$library', '$asset', 'beach day jpg')""")
    }
    storeOriginal(asset, "jpg", IntegrationTestUtil.generateRandomImagBytesBgr(40))
    def updatedAt: List[AnyRef] = testApp.txManager.asReadOnly(query("SELECT updated_at FROM asset")).map(_("updated_at"))
    def found(text: String): List[String] =
      testApp.service.librarySearch.search(new SearchQuery(rpp = 10, text = Some(text))).records.map(_.persistedId)
    val before = updatedAt

    MigrationService(testApp.config, testApp.txManager).migrate(Map.empty)

    storedVersions shouldBe (testApp.schemaVersion, None)
    found("bea") shouldBe List(asset)
    updatedAt shouldBe before
    val mood = testApp.service.customField.add("Mood", CustomFieldType.Text)
    testApp.service.customFieldValue.add(Set(asset), mood.persistedId, Seq("wild"))
    found("wild") shouldBe List(asset)
  }

  test("An upgrade gives every asset but an External one its version 1") {

    /**
     * Setup:
     *
     * A database with the frozen schema of version 1. It has an asset that Ann imported, one whose importer's account is deleted,
     * and one in an External folder, each with its original. The last two have a saved Edit. Then the app's own Migration.
     *
     * Assertions:
     *
     * Ann's asset and the second one each have one version: the imported file, with the facts, the file name and the import time
     * of the asset, and stored under the plain name of an import. Ann made hers, and nobody is named for the other. All three
     * assets are at version 1 and count the bytes of their file, and their Date Updated is as it was. The two that had an Edit
     * are marked for a cleanup of their files, which deletes its images. All three wait for a check for duplicates.
     *
     * Edge cases:
     *
     * The External asset has no version, and its images keep the name that they have from its content.
     */
    TestDatabase.wipe(testApp)
    MigrationService(testApp.config, testApp.txManager, versions = Nil, migrationsDir = "/schema-scripts/version-1")
      .ensureSchema()
    val (library, account) = (testContext.repository.persistedId, testContext.user.persistedId)
    val (archive, top) = (BaseDao.genId, BaseDao.genId)
    val List(own, orphan, external) = List.fill(3)(BaseDao.genId): @unchecked
    val dir = Files.createDirectories(Path.of(testApp.dataPath, "archive"))
    val file = Files.write(dir.resolve("c.png"), IntegrationTestUtil.generateRandomImagBytesBgr(40))
    def importedBy(id: String) = s"""{"id": "$id", "name": "Ann", "username": "ann", "email": "ann@example.com"}"""
    val List(ownSum, orphanSum) = List.fill(2)(TestContext.randomChecksum): @unchecked
    val externalSum = Sha256.hex(file)
    testApp.txManager.withTransaction {
      addLibraryOf(account, library)
      for ((id, name) <- List(library -> "root", top -> "archive"))
        update(s"""INSERT INTO folder (id, repository_id, name, name_key, parent_id)
                        VALUES ('$id', '$library', '$name', '$name', '$library')""")
      update(s"""INSERT INTO external_folder (id, repository_id, folder_id, path, account_id)
                      VALUES ('$archive', '$library', '$top', '$dir', '$account')""")
      update(
        s"""INSERT INTO asset (id, repository_id, owner_user_id, checksum, media_type, media_subtype, mime_type, width, height,
                                    area_size, external_folder_id, filename, filename_sort, size_bytes, is_pipeline_processed,
                                    edit_rev, original_owner, created_at, updated_at)
                      VALUES ('$own', '$library', '$account', '$ownSum', 'image', 'jpeg', 'image/jpeg', 40, 30, 1200, NULL, 'a.jpg',
                              '1', 101, TRUE, 0, '${importedBy(account)}', '2024-01-02 03:04:05.678', '2025-01-02 03:04:05.678'),
                             ('$orphan', '$library', '$account', '$orphanSum', 'video', 'mp4', 'video/mp4', 80, 60, 4800, NULL,
                              'b.mp4', '1', 102, TRUE, 3, '${importedBy(BaseDao.genId)}', '2024-01-02 03:04:05.678', NULL),
                             ('$external', '$library', '$account', '$externalSum', 'image', 'png', 'image/png', 4, 3, 12,
                              '$archive', 'c.png', '1', 103, TRUE, 0, '${importedBy(account)}', '2024-01-02 03:04:05.678',
                              '2025-01-02 03:04:05.678')""")
      update(s"""INSERT INTO external_file (id, repository_id, external_folder_id, rel_path, size_bytes, modified_at, found_at,
                                            checksum, state, asset_id)
                      VALUES ('${BaseDao.genId}', '$library', '$archive', 'c.png', ${Files.size(file)},
                              ${Files.getLastModifiedTime(file).toMillis}, '2024-01-02 03:04:05.678', '$externalSum', 'indexed',
                              '$external')""")
      for (edited <- List(orphan, external))
        update(s"""INSERT INTO asset_edit (repository_id, asset_id, recipe, edit_version, is_edited, width, height)
                        VALUES ('$library', '$edited', '{}', 1, TRUE, 4, 3)""")
    }
    storeOriginal(own, "jpg", IntegrationTestUtil.generateRandomImagBytesBgr(40))
    storeOriginal(orphan, "mp4", Files.readAllBytes(TestVideos.oneFace))
    def updatedAt = testApp.txManager.asReadOnly(query("SELECT id, updated_at FROM asset ORDER BY id"))
    val before = updatedAt

    MigrationService(testApp.config, testApp.txManager).migrate(Map.empty)

    val assets = testApp.service.asset.query(new Query()).records.map(asset => asset.persistedId -> asset).toMap
    assets.view.mapValues(asset => (asset.version, asset.fileKey, asset.storedBytes)).toMap shouldBe
      Map(own -> (1, "", 101L), orphan -> (1, "", 102L), external -> (1, Asset.fileKeyOf(externalSum), 103L))

    testApp.txManager.asReadOnly(testApp.DAO.assetVersion.query(new Query()).records) should contain theSameElementsAs List(
      AssetVersion(
        own,
        1,
        "",
        ownSum,
        AssetType("image", "jpeg", "image/jpeg"),
        "a.jpg",
        101,
        40,
        30,
        VersionSource.Import,
        createdByAccountId = Some(account),
        createdAt = assets(own).createdAt
      ),
      AssetVersion(
        orphan,
        1,
        "",
        orphanSum,
        AssetType("video", "mp4", "video/mp4"),
        "b.mp4",
        102,
        80,
        60,
        VersionSource.Import,
        createdAt = assets(orphan).createdAt)
    )
    updatedAt shouldBe before
    testApp.txManager.asReadOnly(testApp.DAO.asset.getNeedingCleanup).toSet shouldBe Set(orphan, external)
    testApp.txManager
      .asReadOnly(query("SELECT id FROM asset WHERE needs_duplicate_check = TRUE"))
      .map(_("id")) should contain theSameElementsAs List(own, orphan, external)
  }

  test("An upgrade raises the Describe result limit to its new default unless an Admin has changed it") {

    /**
     * Setup:
     *
     * A database with the frozen schema of version 1, where the limit is still the old default of 1,000, or was set to 250 or
     * 10,000. Then the app's own Migration.
     *
     * Assertions:
     *
     * The untouched limit becomes 15,000 and the others stay as they were set. The default is 15,000 in each.
     */
    for ((stored, upgraded) <- List("1000" -> "15000", "250" -> "250", "10000" -> "10000")) withClue(s"$stored: ") {
      TestDatabase.wipe(testApp)
      MigrationService(testApp.config, testApp.txManager, versions = Nil, migrationsDir = "/schema-scripts/version-1")
        .ensureSchema()
      val limit = Settings.SEARCH_DESCRIBE_MAX_RESULTS
      testApp.txManager.withTransaction(update("UPDATE setting SET value = ? WHERE name = ?", stored, limit))

      MigrationService(testApp.config, testApp.txManager).migrate(Map.empty)

      testApp.txManager.asReadOnly(query("SELECT value, default_value FROM setting WHERE name = ?", limit)) shouldBe
        List(Map("value" -> upgraded, "default_value" -> "15000"))
    }
  }

  test("An upgrade turns on place-name search") {

    /**
     * Setup:
     *
     * A database with the frozen schema of version 1, where the place-name search is off as seeded, or was turned on. Then the
     * app's own Migration.
     *
     * Assertions:
     *
     * The search is on, and on is its default, in each.
     */
    for (stored <- List("false", "true")) withClue(s"$stored: ") {
      TestDatabase.wipe(testApp)
      MigrationService(testApp.config, testApp.txManager, versions = Nil, migrationsDir = "/schema-scripts/version-1")
        .ensureSchema()
      val enabled = Settings.MAP_GEOCODER_ENABLED
      testApp.txManager.withTransaction(update("UPDATE setting SET value = ? WHERE name = ?", stored, enabled))

      MigrationService(testApp.config, testApp.txManager).migrate(Map.empty)

      testApp.txManager.asReadOnly(query("SELECT value, default_value FROM setting WHERE name = ?", enabled)) shouldBe
        List(Map("value" -> "true", "default_value" -> "true"))
    }
  }
}
