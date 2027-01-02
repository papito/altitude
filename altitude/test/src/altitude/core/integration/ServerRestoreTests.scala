package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import altitude.test.TestAltitudeApp
import altitude.test.TestContext
import altitude.test.TestRawFiles
import ch.qos.logback.classic.Level
import com.typesafe.config.Config
import com.typesafe.config.ConfigValueFactory
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.LoneElement.*
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt
import scala.util.Using

import altitude.core.Altitude
import altitude.core.BackupException
import altitude.core.Const
import altitude.core.NotFoundException
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.BackupFormat
import altitude.core.models.BackupSchedule
import altitude.core.models.BackupScheduleKind
import altitude.core.models.Person
import altitude.core.models.WatchFolderSpec
import altitude.core.models.WatchFolderStatus
import altitude.core.service.backup.Backup
import altitude.core.service.backup.BackupService
import altitude.core.service.backup.BackupWriter
import altitude.core.service.backup.DatabaseCopy
import altitude.core.service.backup.ServerRestore
import altitude.core.service.migration.Migrations
import altitude.core.service.migration.MigrationVersion
import altitude.core.service.migration.ScriptStep
import altitude.core.service.scan.ScanResult
import altitude.core.transactions.TransactionManager
import altitude.core.util.JsonCodec
import altitude.core.util.Sha256

/** The Server restore: what it gives back of a server, when it refuses, and what differs on the restored server */
@DoNotDiscover class ServerRestoreTests(override val testApp: Altitude) extends ServerBackups {

  test("A Backup restored into an empty server gives back every row and every file") {

    /**
     * Setup:
     *
     * An imported asset with an album, a Location, Faces of two people and a value in a Custom field of each type, an External
     * folder with an asset, and a Watch folder. The name of an account holds a tab, a line break and a backslash. A Backup of
     * each format is restored into a new server.
     *
     * Assertions:
     *
     * Each new server has the rows of every table, whatever tables there are, and every file with its bytes and its modified
     * time, but no session of an account. Only the columns that the restore writes on purpose are left out. Its next unnamed
     * Person gets the number that the original server's gets.
     *
     * Edge cases:
     *
     * On PostgreSQL the indexes and the constraints are the same, though the restore drops some of them for the load.
     */
    val asset = workedOn()
    giveValues(asset.persistedId)
    withImages(directory("photos"), Seq("beach.png"))
    testApp.service.watchFolder.add(WatchFolderSpec("Phone", directory("phone").toString))
    testApp.txManager.withTransaction {
      update("UPDATE account SET name = ? WHERE id = ?", "a\tb\nc\\d", admin.persistedId)
    }

    val destination = directory("backups")
    // The sessions are not restored
    val rows = rowsIn(testApp.config).updated("account_session", Nil)
    val schema = schemaOf(testApp.config)
    List("person", "face", "external_file", "import_watch_folder", "custom_field_value")
      .filter(rows(_).isEmpty) shouldBe empty
    val files = contentsOf(storeOf(testApp.config)).filter(_._2._2.isDefined)

    val nextPeople = for (format <- BackupFormat.values.toList) yield {
      backedUp(destination, format, List(asset))
      withNewServer {
        server =>
          ServerRestore(server, Backup.allIn(destination).head.path).run()

          val restored = rowsIn(server)
          restored.keySet shouldBe rows.keySet
          rows.keys.filter(table => restored(table) != rows(table)) shouldBe empty
          schemaOf(server) shouldBe schema
          contentsOf(storeOf(server)).filter(_._2._2.isDefined) shouldBe files
          writingTo(server)(testApp.DAO.person.add(Person())).name
      }
    }
    nextPeople.distinct shouldBe List(testApp.service.person.addPerson(Person()).name)
  }

  test("A backup holds a photo that is purged while it runs, and an import goes on") {

    /**
     * Setup:
     *
     * Two imported assets and a backup that waits once the database is copied, before any file is. Meanwhile one of the assets is
     * recycled and purged, and a third is imported. Then the backup goes on, and is restored into a new server.
     *
     * Assertions:
     *
     * While the backup waits, the purged asset is out of the Trash and the import is complete. The new server has the purged
     * asset with its original and Preview, but no row of the third. The purge ends on the original server once the backup has.
     */
    val (kept, purged) = (imported().persistedId, imported().persistedId)
    val destination = directory("backups")
    val (reached, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val backups = new BackupService(testApp) {
      override protected def onProgress(done: Int, total: Int): Unit = {
        super.onProgress(done, total)
        if (done == 0) {
          reached.countDown()
          release.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS): Unit
        }
      }
    }
    backups.save(entered(destination))

    val ofPurged = filesOf(storeOf(testApp.config)).filter(_._1.contains(purged))
    ofPurged should have size 3
    val ended = started(backups.start())
    val arrived =
      try {
        reached.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS) shouldBe true
        testApp.service.library.recycleAssets(Set(purged))
        testApp.service.purge.purgeSelectedAssets(Set(purged)) shouldBe 1
        testApp.service.asset.getIdsInTrash(Set(purged)) shouldBe empty
        val arrived = imported().persistedId
        testApp.service.asset.getById(arrived).isPipelineProcessed shouldBe true
        arrived
      } finally release.countDown()
    Await.result(ended, THREAD_WAIT_SECONDS.seconds)

    withNewServer {
      server =>
        ServerRestore(server, Backup.allIn(destination).head.path).run()
        def isLive(id: String): Boolean =
          query("SELECT 1 AS n FROM asset WHERE id = ? AND is_recycled = FALSE AND is_purged = FALSE", id).nonEmpty
        onDatabaseOf(server)(List(kept, purged, arrived).map(isLive)) shouldBe List(true, true, false)
        filesOf(storeOf(server)).filter(_._1.contains(purged)) shouldBe ofPurged
    }

    eventually {
      intercept[NotFoundException](testApp.service.asset.getById(purged))
      filesOf(storeOf(testApp.config)).filter(_._1.contains(purged)) shouldBe empty
    }
  }

  // On Windows the lock file cannot be read while it is locked, and the comparison reads every file
  test("A Server restore that is refused leaves the server as it was", Flaky) {

    /**
     * Setup:
     *
     * Two Incremental backups and an Archive of two assets. New servers, some of them with a table or a file of their own, and
     * Backups that are changed one thing at a time: made with the other database engine and without a JSON copy, by a newer
     * Altitude, damaged, or unfinished. All but those with a few damaged files are restored with the option that leaves such
     * files out. Then paths that lead to no Backup.
     *
     * Assertions:
     *
     * Each is refused with a message that has what is wrong, or the path to give instead, and the server has the same files and
     * tables as before.
     *
     * Edge cases:
     *
     * Only the refusal of a few damaged files offers the option, and it counts them all, the originals apart. The option does not
     * help if every file is gone. No Backup is named that lists the same damaged shared file. A list that names a path twice, or
     * one outside the store, is refused though its SHA-256 is right. Many unreadable files in a row are refused even with the
     * option. On PostgreSQL a function that is in the way of the schema is found before any file is copied, and the trial of the
     * schema leaves nothing there. Nothing is deleted while another restore has the server locked, but what a cut-off restore
     * left is deleted before the free space is checked. After all that the same server takes a good Backup, by a link to it and
     * with a file that can be read only at the second try, and then no second Backup.
     */
    val assets = List(imported(), imported())
    val destination = directory("backups")
    for (format <- List(BackupFormat.Archive, BackupFormat.Incremental, BackupFormat.Incremental))
      backedUp(destination, format, assets)
    val List(latest, earlier, archive) = Backup.allIn(destination).map(_.name): @unchecked

    def stateOf(server: Config) =
      (
        filesOf(Path.of(server.getString(Const.Conf.TEST_DIR))),
        Files.isDirectory(storeOf(server)),
        // SQLite's is among the files
        if (isSqlite) Map.empty else rowsIn(server),
        if (isSqlite) Nil else objectsIn(server)
      )

    def refusal(server: Config, backup: Path, skipDamaged: Boolean = false): String = {
      val before = stateOf(server)
      val message = intercept[BackupException](restoring(server, backup, skipDamaged)().run()).getMessage
      withClue(s"$message: ")(stateOf(server) shouldBe before)
      message
    }

    val good = destination.resolve(latest)
    def withList(change: List[Backup.StoredFile] => List[Backup.StoredFile])(backup: Path): Unit = {
      val files = change(Backup.read(backup)(_.files(_.toList)))
      val list = backup.resolve(Backup.FILE_LIST)
      Using.resource(GZIPOutputStream(Files.newOutputStream(list)))(
        _.write(files.map(JsonCodec.write(_)).mkString("\n").getBytes(UTF_8)))
      withManifest(_.copy(fileListSha256 = Sha256.hex(list), files = files.size))(backup)
    }
    val (originals, others) =
      Backup.read(good)(_.files(_.toList)).partition(_.path.contains(s"/${Const.DataStore.FILES}/"))
    val (listed, original) = (others.last, originals.head)
    def shared(backup: Path, file: Backup.StoredFile = listed): Path = backup.resolve(file.storedAt).normalize
    val another = if (isSqlite) Const.DbEngineName.POSTGRES else Const.DbEngineName.SQLITE

    val changes = List[(Path => Unit, List[String])](
      withManifest(_.copy(engine = another)) -> List(another),
      withManifest(manifest => manifest.copy(schemaVersion = manifest.schemaVersion + 1)) -> List("newer"),
      withManifest(_.copy(formatVersion = Backup.FORMAT_VERSION + 1)) -> List("newer"),
      ((backup: Path) => damage(backup.resolve(Backup.DATABASE))) -> List(Backup.DATABASE, earlier, archive),
      ((backup: Path) => damage(backup.resolve(Backup.FILE_LIST))) -> List(Backup.FILE_LIST, earlier, archive),
      ((backup: Path) => Files.writeString(backup.resolve(Backup.MANIFEST), "{"): Unit) ->
        List(Backup.MANIFEST, earlier, archive),
      ((backup: Path) => damage(shared(backup))) -> List(listed.path, ": 0.", ": 1.", archive),
      ((backup: Path) => (original :: others).foreach(file => damage(shared(backup, file)))) ->
        List(listed.path, original.path, ": 1.", ": 2.", archive),
      ((backup: Path) => Files.delete(shared(backup))) -> List(listed.path, archive),
      ((backup: Path) => FileUtils.cleanDirectory(backup.resolveSibling(Backup.SHARED).toFile)) -> List(archive),
      withList(files => files :+ files.head) -> List(Backup.FILE_LIST),
      withList(files => files :+ files.head.copy(path = "../outside")) -> List("../outside"),
      withList(files => files :+ files.head.copy(path = "a/b", storedAt = "../../outside")) -> List("a/b"),
      withList {
        files =>
          val gone = files.head.copy(sha256 = "0" * 64, storedAt = s"../${Backup.SHARED}/00/${"0" * 64}")
          files ++ List.tabulate(ServerRestore.UNREADABLE_IN_A_ROW)(n => gone.copy(path = s"a/$n"))
      } -> List(earlier, archive),
      // Its database is of another version than it says
      withManifest(manifest => manifest.copy(schemaVersion = manifest.schemaVersion - 1)) -> List(Backup.DATABASE),
      ((backup: Path) => Files.delete(backup.resolve(Backup.MANIFEST))) -> List("unfinished", earlier, archive)
    )

    withNewServer {
      server =>
        for (((change, expected), n) <- changes.zipWithIndex) withClue(s"Change $n: ") {
          val backup = changed(good)(change)
          val isInPart = expected.contains(listed.path)
          val message = refusal(server, backup, skipDamaged = !isInPart)
          expected.filterNot(message.contains(_)) shouldBe empty
          message.contains(s"with ${ServerRestore.SKIP_DAMAGED}") shouldBe isInPart
          if (isInPart) (message should not).include(earlier)
        }

        val file = Files.writeString(directory("elsewhere").resolve("notes.zip"), "no zip")
        refusal(server, file) should include(file.toString)
        refusal(server, file.resolveSibling("nothing")) should include("nothing")
        refusal(server, file.getParent) should include(file.getParent.toString)
        val message = refusal(server, destination)
        List(latest, earlier, archive).map(destination.resolve(_).toString).filterNot(message.contains(_)) shouldBe empty

        val store = storeOf(server)
        written(store, "library/files/ab/abc", "a photo".getBytes)
        refusal(server, good) should include(store.toString)
        FileUtils.deleteDirectory(store.toFile)
        symbolicLink(store, directory("photos"))
        refusal(server, good) should include(store.toString)
        Files.delete(store)

        if (isSqlite) {
          val database = Altitude.sqliteFileOf(server)
          Files.createDirectories(database.getParent)
          for (suffix <- List("", "-wal")) {
            val file = Files.writeString(database.resolveSibling(s"${database.getFileName}$suffix"), "")
            refusal(server, good) should include(database.toString)
            Files.delete(file)
          }
          Files.writeString(database.resolveSibling(s"${database.getFileName}${ServerRestore.UNFINISHED}"), "cut off")
        } else {
          writingTo(server)(update("CREATE TABLE invoice (id INT PRIMARY KEY)"))
          refusal(server, good) should include("invoice")
          writingTo(server)(update("DROP TABLE invoice"))
          // Left where only the tables of an earlier server were dropped. The damaged file shows that no file is copied before.
          writingTo(server)(
            update("CREATE FUNCTION set_updated_at() RETURNS TRIGGER LANGUAGE plpgsql AS 'BEGIN RETURN NEW; END'"))
          refusal(server, changed(good)(backup => damage(shared(backup)))) should include("set_updated_at")
          writingTo(server)(update("DROP FUNCTION set_updated_at"))
        }
        val unfinishedStore = store.resolveSibling(store.getFileName.toString + ServerRestore.UNFINISHED)
        written(unfinishedStore, "library/files/ab/abc", "cut off".getBytes)
        val lock = store.resolveSibling(store.getFileName.toString + ServerRestore.LOCK)
        Using.resource(FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
          channel =>
            channel.lock()
            val before = stateOf(server)
            intercept[OverlappingFileLockException](ServerRestore(server, good).run())
            stateOf(server) shouldBe before
        }

        val tooLarge = changed(good)(withManifest(_.copy(bytes = 1L << 60)))
        intercept[BackupException](restoring(server, tooLarge)().run()).getMessage should include("space")
        Files.exists(unfinishedStore) shouldBe false

        val aside = Files.move(shared(good), directory("aside").resolve("photo"))
        val link = symbolicLink(directory("links").resolve("latest"), good)
        restoring(server, link)(Files.move(aside, shared(good)): Unit).run()
        filesOf(store) shouldBe contentOf(Backup.allIn(destination).head)
        filesOf(Path.of(server.getString(Const.Conf.TEST_DIR))).keySet.filter(_.contains(ServerRestore.UNFINISHED)) shouldBe empty
        refusal(server, good)
    }
  }

  test("A Server restore can leave out the damaged files of a Backup, and lists them") {

    /**
     * Setup:
     *
     * An Incremental backup of three assets, whose Previews are all damaged there. The original of one is damaged too, and that
     * of another is missing. It is restored into a new server with the option to skip damaged files. The damaged original is then
     * copied back, and the server is started.
     *
     * Assertions:
     *
     * The new server has every other file, and none of those five. A list in the Data directory has the two originals by file
     * name, Library, ID and place, and the Previews by their paths. The log warns of both numbers, and says where the list is.
     *
     * All three assets wait for their Previews. The start makes the two whose originals are there, with the bytes that they had.
     */
    val List(damaged, missing, whole) = List("beach.png", "dunes.png", "cliffs.png").map(imported(_)): @unchecked
    val destination = directory("backups")
    val files = backedUp(destination, BackupFormat.Incremental, List(damaged, missing, whole))
    val backup = Backup.allIn(destination).head.path
    val listed = Backup.read(backup)(_.files(_.toList))
    def pathOf(kind: String, asset: Asset): String =
      listed.map(_.path).filter(path => path.contains(s"/$kind/") && path.contains(asset.persistedId)).loneElement
    def shared(path: String): Path = backup.resolve(listed.find(_.path == path).get.storedAt).normalize

    val originals = List(damaged, missing).map(pathOf(Const.DataStore.FILES, _))
    val previews = List(damaged, missing, whole).map(pathOf(Const.DataStore.PREVIEW, _))
    val original = Files.readAllBytes(shared(originals.head))
    (originals.head :: previews).foreach(path => damage(shared(path)))
    Files.delete(shared(originals.last))

    withNewServer {
      server =>
        val warnings = LoggedLine
          .during(restoring(server, backup, skipDamaged = true)().run())
          .filter(_.level == Level.WARN)
          .map(_.message)

        filesOf(storeOf(server)) shouldBe files -- originals -- previews
        val list = Path.of(Altitude.dataPathOf(server), ServerRestore.LEFT_OUT)
        val lines = Files.readString(list).linesIterator.toList
        for ((asset, path) <- List(damaged, missing).zip(originals))
          lines.filter(_.contains(s"${Const.DataStore.REPOSITORIES}/$path")).loneElement should
            (include(asset.fileName).and(include(testContext.repository.name)))
        lines should contain allElementsOf previews
        List("2", "3", list.toString).filterNot(expected => warnings.exists(_.contains(expected))) shouldBe empty

        onDatabaseOf(server)(needingPreview()) shouldBe Set(damaged, missing, whole).map(_.persistedId)
        Files.write(storeOf(server).resolve(originals.head), original)
        val restored = TestAltitudeApp.build(server)
        try {
          restored.service.preview.queueMissing()
          eventually(filesOf(storeOf(server)) shouldBe files - originals.last - pathOf(Const.DataStore.PREVIEW, missing))
        } finally TestAltitudeApp.shutDown(restored)
    }
  }

  test("A Camera picture that a Server restore did not bring back is made again") {

    /**
     * Setup:
     *
     * An Incremental backup of a photo and two raw files. The Camera picture of one raw file is damaged there. The Backup is
     * restored into a new server with the option to skip damaged files, and the server is started.
     *
     * Assertions:
     *
     * The new server has every file except that Camera picture. Only the asset of that picture is marked as waiting for a
     * Preview, although it has one. The start makes the Camera picture again, with the bytes that it had.
     *
     * Edge cases:
     *
     * The damaged Camera picture is that of a later version, and the one of the imported file is there.
     */
    val first = imported("dunes.nef", TestRawFiles.nef(1400))
    val (whole, photo) = (imported("cliffs.nef", TestRawFiles.nef(1500)), imported())
    val damaged = testContext.addVersion(first, TestRawFiles.nef(1600))
    val destination = directory("backups")
    val files = backedUp(destination, BackupFormat.Incremental, List(damaged, whole, photo))
    files shouldBe filesOf(storeOf(testApp.config))

    val backup = Backup.allIn(destination).head.path
    val picture = testContext.storedName(Const.DataStore.CAMERA, damaged.persistedId, s"${testContext.keyed(damaged)}.jpg")
    damage(backup.resolve(Backup.read(backup)(_.files(_.find(_.path == picture))).get.storedAt).normalize)

    withNewServer {
      server =>
        restoring(server, backup, skipDamaged = true)().run()
        filesOf(storeOf(server)) shouldBe files - picture
        onDatabaseOf(server)(needingPreview()) shouldBe Set(damaged.persistedId)

        val restored = TestAltitudeApp.build(server)
        try {
          restored.service.preview.queueMissing()
          eventually {
            filesOf(storeOf(server)) shouldBe files
            restored.txManager.asReadOnly(needingPreview()) shouldBe empty
          }
        } finally TestAltitudeApp.shutDown(restored)
    }
  }

  test("All versions and their Previews are there after a restore") {

    /**
     * Setup:
     *
     * A raw file with two later versions, a finished JPEG and then a PNG, and a photo with one version. An Incremental backup
     * leaves out Previews. The original of the raw file is damaged there. The Backup is restored into a new server with the
     * option to skip damaged files, and the server is started. Later the damaged original is copied back, and the Previews are
     * queued again, as at the next start.
     *
     * Assertions:
     *
     * The new server has the rows of all versions, and all their originals but the damaged one. The list of the files left out
     * names that version, and by the name that the asset had with it. Both assets wait for their Previews. The first start makes
     * the images of every version whose original is there, with the bytes that they had, and only the raw file's asset goes on
     * waiting. The second start makes the images of its first version too, and no asset waits.
     */
    val first = imported("dunes.nef", TestRawFiles.nef(1400))
    val finished = testContext.addVersion(first, TestRawFiles.jpeg(700, 500))
    val latest = testContext.addVersion(finished, IntegrationTestUtil.generateRandomImagBytesBgr(120))
    val photo = imported()
    val destination = directory("backups")
    val held = backedUp(destination, BackupFormat.Incremental, List(latest, photo), leavesOutPreviews = true)
    val files = filesOf(storeOf(testApp.config))
    held shouldBe files.filter(_._1.contains(s"/${Const.DataStore.FILES}/"))
    held should have size 4

    val backup = Backup.allIn(destination).head.path
    val lost = testContext.storedOriginal(first)
    damage(backup.resolve(Backup.read(backup)(_.files(_.find(_.path == lost))).get.storedAt).normalize)

    withNewServer {
      server =>
        restoring(server, backup, skipDamaged = true)().run()
        filesOf(storeOf(server)) shouldBe held - lost
        rowsIn(server)("asset_version") shouldBe rowsIn(testApp.config)("asset_version")
        Files
          .readString(Path.of(Altitude.dataPathOf(server), ServerRestore.LEFT_OUT))
          .linesIterator
          .filter(_.contains(lost))
          .toList
          .loneElement should include("dunes.nef (version 1")
        onDatabaseOf(server)(needingPreview()) shouldBe Set(latest, photo).map(_.persistedId)

        val restored = TestAltitudeApp.build(server)
        try {
          restored.service.preview.queueMissing()
          val imagesOfFirst =
            AssetImage.allOf("").map(image => testContext.storedName(image.kind, first.persistedId, image.suffix))
          eventually {
            filesOf(storeOf(server)) shouldBe files - lost -- imagesOfFirst
            restored.txManager.asReadOnly(needingPreview()) shouldBe Set(latest.persistedId)
          }

          Files.copy(testContext.storedFile(first), storeOf(server).resolve(lost))
          restored.service.preview.queueMissing()
          eventually {
            filesOf(storeOf(server)) shouldBe files
            restored.txManager.asReadOnly(needingPreview()) shouldBe empty
          }
        } finally TestAltitudeApp.shutDown(restored)
    }
  }

  test("A Backup of an older schema version is restored") {

    /**
     * Setup:
     *
     * An Incremental backup of two assets. The original of one is damaged there, and the Preview of the other, which also has the
     * edited Preview of an Edit saved before schema version 8. Neither has a Large Preview, as none was made before schema
     * version 10. Its database is exchanged for one with the same assets and an older schema: that of version 1, with the Edit,
     * and that of the version before this build's, with the assets' versions. Each is restored into a new server with the option
     * to skip damaged files.
     *
     * Assertions:
     *
     * The new server is at the older version, for its first start to upgrade, and has every other file. The list of the files
     * left out names the damaged original. Only the asset without its Preview waits for one, though its edited Preview is there.
     */
    val List(damaged, unseen) = List("beach.png", "dunes.png").map(imported(_)): @unchecked
    Files.write(
      testContext.storedImage(unseen.persistedId, AssetImage.Preview("")).resolveSibling(s"${unseen.persistedId}-r1.webp"),
      Array[Byte](1))
    for (asset <- List(damaged, unseen)) testApp.service.fileStore.deleteImage(asset.persistedId, AssetImage.LargePreview(""))
    val destination = directory("backups")
    val files = backedUp(destination, BackupFormat.Incremental, List(damaged, unseen))
    val backup = Backup.allIn(destination).head.path
    val original = testContext.storedOriginal(damaged)
    val preview = testContext.storedName(Const.DataStore.PREVIEW, unseen.persistedId, ".webp")
    for (file <- Backup.read(backup)(_.files(_.toList)) if Set(original, preview)(file.path))
      damage(backup.resolve(file.storedAt).normalize)

    for (version <- List(1, testApp.schemaVersion - 1)) withClue(s"Schema version $version: ") {
      val older = changed(backup)(putOlderDatabase(_, version, List(damaged, unseen), edited = unseen))
      withNewServer {
        server =>
          restoring(server, older, skipDamaged = true)().run()
          filesOf(storeOf(server)) shouldBe files - original - preview
          onDatabaseOf(server) {
            query("SELECT version FROM system").map(_("version")) shouldBe List(version)
            needingPreview() shouldBe Set(unseen.persistedId)
          }
          Files.readString(Path.of(Altitude.dataPathOf(server), ServerRestore.LEFT_OUT)) should include(damaged.fileName)
      }
    }
  }

  test("A restored server leaves the original's directories alone until an Admin says otherwise") {

    /**
     * Setup:
     *
     * An asset with work done on it, another whose original is lost, and a third in an External folder. Two Watch folders, one of
     * them paused by an Admin. The backups have a daily schedule, and one is made by hand and restored into a new server, on
     * which an instance is then started. The directory of the External folder is gone by then, as on another computer.
     *
     * Assertions:
     *
     * The log tells of the one original that the Backup lacks. The instance's Watch folders are paused, the one that no Admin
     * paused with a reason, and can be resumed. The schedule is off, no backup starts, and there is no last run. An account logs
     * in with its password, and the token of a session on the original server is worth nothing.
     *
     * Edge cases:
     *
     * The External folder is unavailable, and keeps its asset. A Library with no file is no reason to lack the store.
     */
    val (_, lost) = (workedOn(), imported())
    Files.delete(testContext.storedFile(lost))
    val photos = directory("photos")
    val archive = withImages(photos, Seq("beach.png"))
    val external = assetAt(archive, "beach.png")
    val watched = testApp.service.watchFolder.add(WatchFolderSpec("Phone", directory("phone").toString))
    val paused = testApp.service.watchFolder.add(WatchFolderSpec("Scanner", directory("scanner").toString))
    testApp.service.watchFolder.pause(paused.persistedId)
    val (_, token, _) =
      testApp.service.user.loginAndSetUser(admin.username, TestContext.USER_PASSWORD).value

    val destination = directory("backups")
    val daily = BackupSchedule(BackupScheduleKind.Daily, NO_SCHEDULE.weekday, NO_SCHEDULE.time)
    val backups = new BackupService(testApp)
    backups.save(entered(destination, BackupFormat.Archive, daily))
    completed(backups.start())
    FileUtils.deleteDirectory(photos.toFile)

    withNewServer {
      server =>
        val warnings = LoggedLine
          .during(ServerRestore(server, Backup.allIn(destination).head.path).run())
          .filter(_.level == Level.WARN)
          .map(_.message)
        warnings.count(_.startsWith("1 original")) shouldBe 1

        val restored = TestAltitudeApp.build(server)
        try {
          val services = restored.service
          services.watchFolder.cards().map(card => (card.watchFolder.id, card.status, card.reason)) shouldBe
            List(
              (watched.id, WatchFolderStatus.Paused, Some(Const.WatchFolder.SERVER_RESTORED)),
              (paused.id, WatchFolderStatus.Paused, None))
          services.watchFolder.resume(watched.persistedId)
          services.watchFolder.getById(watched.persistedId).isPaused shouldBe false

          val state = restored.txManager.asReadOnly(restored.DAO.backup.get)
          (state.schedule.kind, state.isRestored, state.lastRun) shouldBe (BackupScheduleKind.Off, true, None)
          services.backup.startup()
          services.backup.status.attention shouldBe Some(BackupService.Attention.Restored)
          services.backup.start() shouldBe BackupService.Start.Restored

          services.user.loginAndSetUser(admin.username, TestContext.USER_PASSWORD).map(_._1.id) shouldBe Some(admin.id)
          testApp.service.user.checkToken(token) should not be empty
          services.user.checkToken(token) shouldBe None

          Await.result(services.externalFolder.scan(archive.persistedId), THREAD_WAIT_SECONDS.seconds) should
            matchPattern { case ScanResult.Blocked(_) => }
          services.asset.getById(external.persistedId).isRecycled shouldBe false
        } finally TestAltitudeApp.shutDown(restored)
    }

    FileUtils.cleanDirectory(storeOf(testApp.config).toFile)
    val rowsAlone = backedUpWithNoOriginals(testApp, BackupWriter.Options(BackupFormat.Incremental)).backup.path
    withNewServer {
      server =>
        Files.delete(storeOf(server))
        ServerRestore(server, rowsAlone).run()
        Files.isDirectory(storeOf(server)) shouldBe true
    }
  }

  test("A Server restore says what to do if its PostgreSQL user cannot create the vector extension") {

    /**
     * Setup:
     *
     * A Backup, and a new server whose PostgreSQL user owns the empty database but is no superuser.
     *
     * Assertions:
     *
     * The restore is refused with the statement that a superuser has to run, and with no cause, whose stack trace the log would
     * have. Once a superuser has run it, the restore succeeds.
     */
    assume(!isSqlite)

    val backup = backedUpWithNoOriginals(testApp, BackupWriter.Options(BackupFormat.Incremental)).backup.path
    val role = s"restore_${UUID.randomUUID.toString.replace("-", "")}"
    def asSuperuser(sql: String): Unit = testApp.txManager.withTransaction(update(sql))

    asSuperuser(s"CREATE ROLE $role LOGIN PASSWORD '$role'")
    try
      withNewServer {
        server =>
          val url = server.getString(Const.Conf.POSTGRES_URL)
          asSuperuser(s"ALTER DATABASE ${url.substring(url.lastIndexOf('/') + 1)} OWNER TO $role")
          val owned = List(Const.Conf.POSTGRES_USER, Const.Conf.POSTGRES_PASSWORD)
            .foldLeft(server)((config, key) => config.withValue(key, ConfigValueFactory.fromAnyRef(role)))

          val refusal = intercept[BackupException](ServerRestore(owned, backup).run())
          refusal.getMessage should include("CREATE EXTENSION vector")
          refusal.getCause shouldBe null

          writingTo(server)(update("CREATE EXTENSION vector"))
          ServerRestore(owned, backup).run()
          rowsIn(owned)("system") should have size 1
      }
    finally asSuperuser(s"DROP ROLE $role")
  }

  /** A Server restore that does `meanwhile` where it would wait for a file that cannot be read */
  private def restoring(server: Config, backup: Path, skipDamaged: Boolean = false)(meanwhile: => Unit = ()): ServerRestore =
    new ServerRestore(server, backup, skipDamaged) {
      override protected def awaitDrive(): Unit = meanwhile
    }

  /**
   * Exchanges the database of an Incremental backup for one of an older schema version that has these assets and little else:
   * before version 8 a saved Edit, and from then on the first version of each asset
   */
  private def putOlderDatabase(backup: Path, version: Int, assets: List[Asset], edited: Asset): Unit = {
    val engine = testApp.dataSourceType
    def script(path: String): String = new String(getClass.getResourceAsStream(path).readAllBytes(), UTF_8)
    val steps =
      for {
        MigrationVersion(number, steps) <- Migrations.VERSIONS.filter(_.number <= version)
        case ScriptStep(key, _) <- steps
      } yield script(s"/migrations/$engine/$number/$key.sql")
    val schema = (script(s"/schema-scripts/version-1/$engine/all.sql") :: steps).mkString("\n")

    val library = testContext.repository
    val hasVersions = version >= 8
    val rows = List[(String, List[(String, Any)])](
      "system" -> List("version" -> version),
      "account" -> List(
        "id" -> admin.persistedId,
        "email" -> "ann@example.com",
        "email_key" -> "ann@example.com",
        "username" -> "ann",
        "username_key" -> "ann",
        "name" -> "Ann",
        "account_type" -> "Admin",
        "password_hash" -> "none"
      ),
      "repository" -> List(
        "id" -> library.persistedId,
        "name" -> library.name,
        "name_key" -> library.name,
        "root_folder_id" -> library.persistedId,
        "file_store_type" -> "FS",
        "file_store_config" -> "{}"
      )
    ) ++ assets.map(
      asset =>
        "asset" -> List[(String, Any)](
          "id" -> asset.persistedId,
          "repository_id" -> library.persistedId,
          "owner_user_id" -> admin.persistedId,
          "checksum" -> asset.checksum,
          "media_type" -> asset.assetType.mediaType,
          "media_subtype" -> asset.assetType.mediaSubtype,
          "mime_type" -> asset.assetType.mime,
          "area_size" -> 1,
          "filename" -> asset.fileName,
          "filename_sort" -> "1",
          "size_bytes" -> asset.sizeBytes,
          "is_pipeline_processed" -> 1,
          "original_owner" -> "{}"
        ).++(Option.when(hasVersions)("stored_bytes" -> asset.sizeBytes))) ++ (
      if (hasVersions)
        assets.map(
          asset =>
            "asset_version" -> List(
              "repository_id" -> library.persistedId,
              "asset_id" -> asset.persistedId,
              "version" -> 1,
              "file_key" -> "",
              "checksum" -> asset.checksum,
              "media_type" -> asset.assetType.mediaType,
              "media_subtype" -> asset.assetType.mediaSubtype,
              "mime_type" -> asset.assetType.mime,
              "filename" -> asset.fileName,
              "size_bytes" -> asset.sizeBytes,
              "width" -> 1,
              "height" -> 1,
              "source" -> "import"
            ))
      else
        List(
          "asset_edit" -> List(
            "repository_id" -> library.persistedId,
            "asset_id" -> edited.persistedId,
            "recipe" -> "{}",
            "edit_version" -> 1,
            "rendered_version" -> 1,
            "last_rev" -> 1,
            "is_edited" -> 1,
            "width" -> 1,
            "height" -> 1
          ))
    )
    def columnsOf(row: List[(String, Any)]): String = row.map(_._1).mkString("(", ", ", ")")

    val entries: List[(String, Array[Byte])] =
      if (isSqlite) {
        val file = directory("older").resolve(DatabaseCopy.SQLITE_FILE)
        val inserts =
          for ((table, row) <- rows)
            yield s"INSERT INTO $table ${columnsOf(row)} VALUES ${row.map((_, value) => s"'$value'").mkString("(", ", ", ")")};"
        new TransactionManager(Altitude.withSqliteFile(testApp.config, file), None, () => None).withLoading {
          conn =>
            Using.resource(conn.createStatement()) {
              _.executeUpdate((schema :: "DELETE FROM system;" :: inserts).mkString("\n"))
            }
        }
        List(DatabaseCopy.SQLITE_FILE -> Files.readAllBytes(file))
      } else
        (DatabaseCopy.SCHEMA -> schema.getBytes(UTF_8)) :: rows.groupMap(_._1)(_._2).toList.map {
          (table, ofTable) =>
            val lines = s"$table ${columnsOf(ofTable.head)}" :: ofTable.map(_.map(_._2).mkString("\t"))
            (table + DatabaseCopy.TABLE_SUFFIX) -> lines.mkString("", "\n", "\n").getBytes(UTF_8)
        }

    val database = backup.resolve(Backup.DATABASE)
    Using.resource(new ZipOutputStream(Files.newOutputStream(database))) {
      zip =>
        for ((name, bytes) <- entries) {
          zip.putNextEntry(new ZipEntry(name))
          zip.write(bytes)
        }
    }
    withManifest(_.copy(schemaVersion = version, databaseSha256 = Sha256.hex(database)))(backup)
  }

  private def damage(file: Path): Unit = {
    val bytes = Files.readAllBytes(file)
    bytes(bytes.length / 2) = (bytes(bytes.length / 2) ^ 1).toByte
    Files.write(file, bytes): Unit
  }

  /** The names of all that a PostgreSQL database holds beside the system's own */
  private def objectsIn(config: Config): List[String] = onDatabaseOf(config) {
    query("""SELECT extname AS name FROM pg_extension
             UNION ALL SELECT relname FROM pg_class WHERE relnamespace = 'public'::regnamespace
             UNION ALL SELECT proname FROM pg_proc WHERE pronamespace = 'public'::regnamespace
             UNION ALL SELECT typname FROM pg_type WHERE typnamespace = 'public'::regnamespace""").map(_("name").toString).sorted
  }

  /** The definitions of the indexes, the constraints and the triggers */
  private def schemaOf(config: Config): List[String] = onDatabaseOf(config) {
    val sql =
      if (isSqlite) "SELECT name || ': ' || coalesce(sql, '') AS name FROM sqlite_master"
      else
        """SELECT pg_get_indexdef(indexrelid) AS name FROM pg_index WHERE indrelid::regclass::text !~ '\.'
           UNION ALL SELECT conrelid::regclass || ' ' || conname || ' ' || pg_get_constraintdef(oid) FROM pg_constraint
            WHERE connamespace = 'public'::regnamespace
           UNION ALL SELECT pg_get_triggerdef(oid) FROM pg_trigger WHERE NOT tgisinternal"""
    query(sql).map(_("name").toString).sorted
  }
}
