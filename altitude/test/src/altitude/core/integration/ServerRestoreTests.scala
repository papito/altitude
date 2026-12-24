package altitude.core.integration

import altitude.test.LoggedLine
import altitude.test.TestAltitudeApp
import altitude.test.TestContext
import ch.qos.logback.classic.Level
import com.typesafe.config.Config
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.LoneElement.*
import org.scalatest.matchers.should.Matchers.*

import scala.collection.mutable
import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.NotFoundException
import altitude.core.models.Asset
import altitude.core.models.BackupFormat
import altitude.core.models.BackupSchedule
import altitude.core.models.BackupScheduleKind
import altitude.core.models.Person
import altitude.core.models.WatchFolderSpec
import altitude.core.models.WatchFolderStatus
import altitude.core.service.backup.Backup
import altitude.core.service.backup.BackupService
import altitude.core.service.backup.BackupWriter
import altitude.core.service.backup.ServerRestore
import altitude.core.service.scan.ScanResult
import altitude.core.util.Sha256

/** The Server restore: what it gives back of a server, when it refuses, and what differs on the restored server */
@DoNotDiscover class ServerRestoreTests(override val testApp: Altitude) extends ServerBackups {

  // The columns that a Server restore writes, by table
  private val RESTORED_COLUMNS = Map(
    "backup" -> Set("is_restored", "schedule_kind", "updated_at"),
    "import_watch_folder" -> Set("is_paused", "status_reason", "updated_at"),
    "asset_edit" -> Set("rendered_version", "updated_at"),
    "system" -> Set("server_id", "updated_at")
  )

  test("A Backup restored into an empty server gives back every row and every file") {

    /**
     * Setup:
     *
     * An imported asset with an album, a Location, a metadata value, a rendered Edit and Faces of two people, an External folder
     * with an asset, and a Watch folder. The name of an account holds a tab, a line break and a backslash. A Backup of each
     * format is restored into a new server.
     *
     * Assertions:
     *
     * Each new server has the rows of every table, whatever tables there are, and every file with its bytes and its modified
     * time. Only the columns that the restore writes on purpose are left out. Its next unnamed Person gets the number that the
     * original server's gets.
     *
     * Edge cases:
     *
     * On PostgreSQL the indexes and the constraints are the same, though the restore drops some of them for the load.
     */
    val asset = workedOn()
    withImages(directory("photos"), Seq("beach.png"))
    testApp.service.watchFolder.add(WatchFolderSpec("Phone", directory("phone").toString))
    testApp.txManager.withTransaction {
      update("UPDATE account SET name = ? WHERE id = ?", "a\tb\nc\\d", admin.persistedId)
    }

    val destination = directory("backups")
    val (rows, schema) = (rowsIn(testApp.config), schemaOf(testApp.config))
    List("person", "face", "asset_edit", "external_file", "import_watch_folder").filter(rows(_).isEmpty) shouldBe empty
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
    val library = testApp.service.library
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
    ofPurged should have size 2
    val ended = started(backups.start())
    val arrived =
      try {
        reached.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS) shouldBe true
        library.recycleAssets(Set(purged))
        library.purgeSelectedAssets(Set(purged)) shouldBe 1
        library.idsInTrash(Set(purged)) shouldBe empty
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

  test("A Server restore can leave out the damaged files of a Backup, and lists them") {

    /**
     * Setup:
     *
     * An Incremental backup of three assets: the original of one is damaged there, that of another is missing, and the Preview of
     * the third is damaged. It is restored into a new server with the option to skip damaged files.
     *
     * Assertions:
     *
     * The new server has every other file, and nothing of those three. A list in the Data directory has the two originals by file
     * name, Library, ID and place, and the Preview by its path. The log warns of both numbers, and says where the list is.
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
    val preview = pathOf(Const.DataStore.PREVIEW, whole)
    damage(shared(originals.head))
    Files.delete(shared(originals.last))
    damage(shared(preview))

    withNewServer {
      server =>
        val restore = new ServerRestore(server, backup, skipDamaged = true) {
          override protected def awaitDrive(): Unit = ()
        }
        val warnings = LoggedLine
          .during(restore.run())
          .filter(_.level == Level.WARN)
          .map(_.message)

        filesOf(storeOf(server)) shouldBe files -- originals - preview
        val list = Path.of(Altitude.dataPathOf(server), ServerRestore.LEFT_OUT)
        val lines = Files.readString(list).linesIterator.toList
        for ((asset, path) <- List(damaged, missing).zip(originals))
          lines.filter(_.contains(asset.persistedId)).loneElement should
            (include(asset.fileName)
              .and(include(testContext.repository.name))
              .and(include(s"${Const.DataStore.REPOSITORIES}/$path")))
        lines.filter(_.contains(whole.persistedId)).loneElement should include(preview)
        List("2", "1", list.toString).filterNot(expected => warnings.exists(_.contains(expected))) shouldBe empty
    }
  }

  test("A restored server leaves the original's directories alone until an Admin says otherwise") {

    /**
     * Setup:
     *
     * An asset with a rendered Edit, another whose original is lost, and a third in an External folder. Two Watch folders, one of
     * them paused by an Admin. The backups have a daily schedule, and one is made by hand and restored into a new server, on
     * which an instance is then started. The directory of the External folder is gone by then, as on another computer.
     *
     * Assertions:
     *
     * The log tells of the one original that the Backup lacks. The Edit waits to be rendered. The instance migrates nothing. Its
     * Watch folders are paused, the one that no Admin paused with a reason, and can be resumed. The schedule is off, no backup
     * starts, and there is no last run. An account logs in with its password, and a login token of the original server is worth
     * nothing.
     *
     * Edge cases:
     *
     * The External folder is unavailable, and keeps its asset. A Library with no file is no reason to lack the store.
     */
    val (_, lost) = (workedOn(), imported())
    Files.delete(testContext.storedFile(lost.persistedId))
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
        val waiting = onDatabaseOf(server)(query("SELECT edit_version, rendered_version FROM asset_edit"))
        waiting should not be empty
        waiting.map(_("rendered_version")).distinct shouldBe List(null)

        val restored = TestAltitudeApp.build(server)
        try {
          val migrated = LoggedLine.during(restored.migrationService.migrate()).filter(_.level.isGreaterOrEqual(Level.INFO))
          migrated shouldBe empty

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
          testApp.service.paseto.readToken(token) should not be empty
          services.paseto.readToken(token) shouldBe None

          Await.result(services.externalFolder.scan(archive.persistedId), THREAD_WAIT_SECONDS.seconds) should
            matchPattern { case ScanResult.Blocked(_) => }
          services.asset.getById(external.persistedId).isRecycled shouldBe false
        } finally TestAltitudeApp.shutDown(restored)
    }

    val another = directory("another")
    FileUtils.cleanDirectory(storeOf(testApp.config).toFile)
    val noOriginals = mutable.Map[String, mutable.Map[String, Long]]()
    val written = new BackupWriter(testApp, another).write(BackupFormat.Incremental, noOriginals, (_, _) => ())
    withNewServer {
      server =>
        Files.delete(storeOf(server))
        ServerRestore(server, written.backup.path).run()
        Files.isDirectory(storeOf(server)) shouldBe true
    }
  }

  private def damage(file: Path): Unit = {
    val bytes = Files.readAllBytes(file)
    bytes(bytes.length / 2) = (bytes(bytes.length / 2) ^ 1).toByte
    Files.write(file, bytes): Unit
  }

  /** An imported asset with all that the Library can hold for one ([[workOn]]), whose Edit is rendered */
  private def workedOn(): Asset = {
    val asset = imported()
    workOn(asset)
    eventually {
      testApp.txManager.asReadOnly {
        query("SELECT 1 AS n FROM asset_edit WHERE asset_id = ? AND rendered_version = edit_version", asset.persistedId)
      } should have size 1
    }
    asset
  }

  /** Every row of each table as text, less the columns that a restore writes */
  private def rowsIn(config: Config): Map[String, List[String]] = onDatabaseOf(config) {
    eachTable(from => query(s"SELECT * $from")).map {
      case (table, rows) =>
        table -> rows.map {
          _.removedAll(RESTORED_COLUMNS.getOrElse(table, Set.empty)).toList
            .sortBy(_._1)
            .map {
              case (column, bytes: Array[Byte]) => s"$column=${Sha256.hex(bytes)}"
              case (column, value) => s"$column=$value"
            }
            .mkString(", ")
        }.sorted
    }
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
