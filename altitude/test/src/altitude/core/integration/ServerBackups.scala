package altitude.core.integration

import altitude.test.IntegrationTestUtil
import com.typesafe.config.Config
import com.typesafe.config.ConfigValueFactory
import java.nio.file.Files
import java.nio.file.Path
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.UUID
import org.apache.commons.io.FileUtils
import org.scalatest.matchers.should.Matchers.*

import scala.collection.mutable
import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt
import scala.util.Using

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.BackupFormat
import altitude.core.models.BackupSchedule
import altitude.core.models.BackupScheduleKind
import altitude.core.models.BackupSpec
import altitude.core.models.CustomFieldType
import altitude.core.service.backup.Backup
import altitude.core.service.backup.BackupService
import altitude.core.service.backup.BackupWriter
import altitude.core.transactions.TransactionManager
import altitude.core.util.JsonCodec
import altitude.core.util.Sha256

/** What the suites of the backups and the Server restore share: making and reading a Backup, and a new server to restore into */
trait ServerBackups extends ExternalDirectories {

  protected val isSqlite = testApp.dataSourceType == Const.DbEngineName.SQLITE

  // A backup covers every Library, and the originals of the tests before are gone, so none of their assets may count as complete,
  // or wait for a Preview
  override def beforeEach(): Unit = {
    super.beforeEach()
    testApp.txManager.withTransaction {
      update("UPDATE asset SET is_pipeline_processed = FALSE WHERE is_pipeline_processed = TRUE")
      update("UPDATE asset SET needs_preview = FALSE WHERE needs_preview = TRUE")
      update("""UPDATE backup
              SET destination = NULL, marker_id = NULL, schedule_kind = 'off', schedule_saved_at = NULL, is_restored = FALSE,
                  last_started_at = NULL, last_ended_at = NULL, last_outcome = NULL, last_error = NULL,
                  last_missing_files = NULL""")
    }
  }

  /** [[withNewServerOn]] the test's own database engine */
  protected def withNewServer[T](f: Config => T): T = withNewServerOn(testApp.dataSourceType)(f)

  /**
   * Lends `f` the config of a server that nothing was started on: a Data directory of its own with an empty `repositories`, and
   * an empty database of its own. On PostgreSQL that is on the test server, and is dropped afterwards.
   */
  protected def withNewServerOn[T](engine: String)(f: Config => T): T = {
    val dir = directory("server")
    val config = Altitude.withSqliteUrl(
      testApp.config
        .withValue(Const.Conf.DB_ENGINE, ConfigValueFactory.fromAnyRef(engine))
        .withValue(Const.Conf.TEST_DIR, ConfigValueFactory.fromAnyRef(dir.toString))
        .withValue(Const.Conf.FS_DATA_DIR, ConfigValueFactory.fromAnyRef(dir.resolve("data").toString)))
    Files.createDirectories(storeOf(config))
    if (engine == Const.DbEngineName.SQLITE) f(config)
    else {
      val database = s"restore_${UUID.randomUUID.toString.replace("-", "")}"
      def onServer(sql: String): Unit = testApp.txManager.withConnection(readOnly = false) {
        conn =>
          // Neither statement can run in a transaction
          conn.setAutoCommit(true)
          Using.resource(conn.createStatement())(_.execute(sql)): Unit
      }
      val url = config.getString(Const.Conf.POSTGRES_URL)
      onServer(s"CREATE DATABASE $database")
      try
        f(
          config.withValue(
            Const.Conf.POSTGRES_URL,
            ConfigValueFactory.fromAnyRef(url.substring(0, url.lastIndexOf('/') + 1) + database)))
      finally onServer(s"DROP DATABASE $database WITH (FORCE)")
    }
  }

  /** Where the server of the config has the files of its Libraries */
  protected def storeOf(config: Config): Path = Path.of(Altitude.dataPathOf(config), Const.DataStore.REPOSITORIES)

  /**
   * Runs `f` with a connection to the database of the config as the thread's, so that `query` and a DAO read there. It is opened
   * apart from any instance's, and changes nothing of the database by being opened.
   */
  protected def onDatabaseOf[T](config: Config)(f: => T): T =
    managerOf(config).withSnapshot(conn => RequestContext.conn.withValue(Some(conn))(f))

  /** As [[onDatabaseOf]], for a write. No instance may have the database open. */
  protected def writingTo[T](config: Config)(f: => T): T =
    managerOf(config).withLoading(conn => RequestContext.conn.withValue(Some(conn))(f))

  private def managerOf(config: Config) = new TransactionManager(config, None, () => None)

  /** The IDs of the assets whose Previews are still to be made, in the database that the thread's connection is to */
  protected def needingPreview(): Set[String] =
    query("SELECT id FROM asset WHERE needs_preview = TRUE").map(_("id").toString).toSet

  /** What `read` makes of each table of the database that the thread's connection is to. It gets the SQL `FROM <table>`. */
  protected def eachTable[T](read: String => T): Map[String, T] = {
    val isSqlite = RequestContext.getConn.getMetaData.getDatabaseProductName == "SQLite"
    val tables =
      if (isSqlite) "SELECT name AS name FROM sqlite_master WHERE type = 'table'"
      else
        "SELECT table_name AS name FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE'"
    // A parent table answers for the tables that inherit it too
    val only = if (isSqlite) "" else "ONLY"
    query(tables).map(_("name").toString).map(table => table -> read(s"FROM $only $table")).toMap
  }

  // The columns that a Server restore writes, by table
  private val RESTORED_COLUMNS = Map(
    "backup" -> Set("is_restored", "schedule_kind", "updated_at"),
    "import_watch_folder" -> Set("is_paused", "status_reason", "updated_at"),
    "asset_edit" -> Set("rendered_version", "updated_at"),
    "system" -> Set("server_id", "updated_at")
  )

  /**
   * Every row of each table as text, less the columns that a restore writes. `shown` gets a table, a column and its value, and
   * answers what to show for it.
   */
  protected def rowsIn(
      config: Config,
      shown: (String, String, AnyRef) => Any = (_, _, value) => value): Map[String, List[String]] = onDatabaseOf(config) {
    eachTable(from => query(s"SELECT * $from")).map {
      case (table, rows) =>
        table -> rows.map {
          _.removedAll(RESTORED_COLUMNS.getOrElse(table, Set.empty)).toList
            .sortBy(_._1)
            .map {
              case (column, bytes: Array[Byte]) => s"$column=${Sha256.hex(bytes)}"
              case (column, value) => s"$column=${shown(table, column, value)}"
            }
            .mkString(", ")
        }.sorted
    }
  }

  /** An imported asset with all that the Library can hold for one ([[workOn]]), whose Edit is rendered */
  protected def workedOn(): Asset = {
    val asset = imported()
    workOn(asset)
    eventually {
      testApp.txManager.asReadOnly {
        query("SELECT 1 AS n FROM asset_edit WHERE asset_id = ? AND rendered_version = edit_version", asset.persistedId)
      } should have size 1
    }
    asset
  }

  /**
   * Gives an asset of the context Library a value of its own in a new Custom field of each type, and a Preset in another field of
   * each type that can have them
   */
  protected def giveValues(assetId: String): Unit = {
    val values = testApp.service.customFieldValue
    val ofTypes = List(
      (CustomFieldType.Text, "a\tb\nc\\d", None),
      (CustomFieldType.Keyword, "Calm", Some("Wild 😀")),
      (CustomFieldType.Url, "https://example.com/é", Some("http://example.com")),
      (CustomFieldType.Boolean, "true", None),
      // SQLite reads it as 1.0E-5
      (CustomFieldType.Number, "0.00001", Some("-123456789012345")),
      (CustomFieldType.Date, "0001-01-01", Some("9999-12-31"))
    )
    for ((fieldType, own, preset) <- ofTypes) {
      values.add(Set(assetId), testApp.service.customField.add(fieldType.dbValue, fieldType).persistedId, Seq(own))
      for (text <- preset) {
        val withPresets =
          testContext.addFieldWithPresets(s"${fieldType.dbValue} Presets", fieldType, isMultiple = false, text)
        values.add(Set(assetId), withPresets, Seq(text))
      }
    }
  }

  /** An asset with its original and Preview, and the size that an import stores, where a fixture's is made up */
  protected def imported(
      filename: String = "beach.png",
      data: => Array[Byte] = IntegrationTestUtil.generateRandomImagBytesBgr(150)): Asset = {
    val staged = testApp.service.staging.stage(data)
    testContext.addAsset(testApp.service.intake.fileToAsset(filename, staged))
  }

  protected val NO_SCHEDULE = BackupSchedule(BackupScheduleKind.Off, DayOfWeek.SUNDAY, LocalTime.of(3, 0))

  /** What the Backup page's form sends for these values */
  protected def entered(
      destination: Path,
      format: BackupFormat = BackupFormat.Incremental,
      schedule: BackupSchedule = NO_SCHEDULE,
      keepCount: Int = 7,
      leavesOutPreviews: Boolean = false,
      includesJsonCopy: Boolean = false): BackupSpec =
    BackupSpec(
      destination.toString,
      format.dbValue,
      leavesOutPreviews,
      includesJsonCopy,
      schedule.kind.dbValue,
      schedule.weekday.getValue.toString,
      schedule.time.toString,
      keepCount.toString
    )

  protected def started(start: BackupService.Start): Future[Unit] = start match {
    case BackupService.Start.Started(ended) => ended
    case refused => fail(s"The backup did not start: $refused")
  }

  protected def completed(start: BackupService.Start): Unit = Await.result(started(start), THREAD_WAIT_SECONDS.seconds)

  /** The SHA-256 of each file under the directory, by its path joined with "/" */
  protected def filesOf(dir: Path): Map[String, String] =
    contentsOf(dir).collect { case (path, (_, Some((_, sha256)))) => path -> sha256 }

  /** Makes a Backup that finds every original of `assets`, and answers what it holds of the Libraries' files */
  protected def backedUp(destination: Path, format: BackupFormat, assets: List[Asset]): Map[String, String] = {
    val ids = assets.map(_.persistedId).toSet
    val originals = Map(testContext.repository.persistedId -> testApp.service.asset.getOriginals.filter((id, _) => ids(id)))
    val written = new BackupWriter(testApp, destination).write(BackupWriter.Options(format), originals, (_, _) => ())
    (written.missingFiles, written.manifest.lackedOriginals) shouldBe (0, 0)
    contentOf(written.backup)
  }

  /** Makes a Backup that expects no originals */
  protected def backedUpWithNoOriginals(
      server: Altitude,
      options: BackupWriter.Options,
      destination: Path = directory("backups")): BackupWriter.Written =
    new BackupWriter(server, destination).write(options, mutable.Map(), (_, _) => ())

  /** Copies the destination of an Incremental backup, changes the Backup in the copy, and answers its path */
  protected def changed(backup: Path)(change: Path => Unit): Path = {
    val copy = directory("changed")
    FileUtils.copyDirectory(backup.getParent.toFile, copy.toFile)
    change(copy.resolve(backup.getFileName))
    copy.resolve(backup.getFileName)
  }

  /** Changes the manifest of an Incremental backup */
  protected def withManifest(change: Backup.Manifest => Backup.Manifest)(backup: Path): Unit = {
    val manifest = Backup.read(backup)(_.manifest)
    Files.writeString(backup.resolve(Backup.MANIFEST), JsonCodec.write(change(manifest))): Unit
  }

  /** The SHA-256 of the bytes that a Backup holds of each of the Libraries' files, which is also the one that it lists */
  protected def contentOf(backup: Backup): Map[String, String] = Backup.read(backup.path) {
    contents =>
      contents.manifest.databaseSha256 shouldBe Sha256.hex(contents.database)
      contents.manifest.jsonCopySha256.foreach(_ shouldBe Sha256.hex(contents.jsonCopy))
      contents.manifest.fileListSha256 shouldBe Sha256.hex(contents.fileList)
      contents.files {
        _.map {
          file =>
            Sha256.hex(contents.at(file)) shouldBe file.sha256
            file.path -> file.sha256
        }.toMap
      }
  }
}
