package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.SwitchableDescribeEmbedder
import altitude.test.TestAltitudeApp
import altitude.test.TestFocus
import com.typesafe.config.ConfigValueFactory
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.sql.SQLException
import java.time.Instant
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.OptionValues.*
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.QueryTimeoutException
import altitude.core.models.SceneModel
import altitude.core.models.Settings
import altitude.core.models.StepMessage
import altitude.core.models.WatchFileState
import altitude.core.models.WatchFolderSpec
import altitude.core.service.ContentSigner
import altitude.core.service.backup.BackupService
import altitude.core.service.migration.MigrationService
import altitude.core.service.migration.MigrationVersion
import altitude.core.service.migration.ScriptStep
import altitude.core.service.scan.ScanResult
import altitude.core.suites.TestDatabase
import altitude.core.transactions.TransactionManager
import altitude.core.util.Sha256

/**
 * Startup against the test database: a fresh database gets the schema with its version in one transaction, one holding tables but
 * no Altitude schema is refused, and so is one at another schema version, the Settings load, and the import dispatcher is sized
 * from `import.parallelism` as saved, so a change applies on restart.
 */
@DoNotDiscover class StartupTests(override val testApp: Altitude) extends IntegrationTestCore with TestFocus {

  override def afterEach(): Unit = {
    testApp.settings.save(Map(Settings.IMPORT_PARALLELISM -> "0"))
    super.afterEach()
  }

  /** A second instance against the test database, shut down afterwards; nothing else may run against it meanwhile */
  private def withFreshInstance[T](f: Altitude => T): T = {
    val other = TestAltitudeApp.build(testApp.dataSourceType)
    try f(other)
    finally TestAltitudeApp.shutDown(other)
  }

  test("A started instance has given every service what it needs") {

    /**
     * Setup:
     *
     * The test instance, with all its services built.
     *
     * Assertions:
     *
     * No service holds a null in a field that it never sets again, and neither does a part of the service package that it is made
     * of. One that was built before a service it is given would hold one, and fail only once it is used.
     */
    def finalFieldsOf(owner: AnyRef): List[(String, AnyRef)] =
      Iterator
        .iterate[Class[?]](owner.getClass)(_.getSuperclass)
        .takeWhile(_.getName.startsWith("altitude."))
        .flatMap(_.getDeclaredFields)
        .filter(field => Modifier.isFinal(field.getModifiers) && !Modifier.isStatic(field.getModifiers))
        .map {
          field =>
            field.setAccessible(true)
            (s"${owner.getClass.getSimpleName}.${field.getName}", field.get(owner))
        }
        .toList

    val seen = java.util.IdentityHashMap[AnyRef, Unit]()
    def nullsIn(owner: AnyRef): List[String] =
      if (seen.containsKey(owner)) Nil
      else {
        seen.put(owner, ())
        finalFieldsOf(owner).flatMap {
          case (name, null) => List(name)
          case (_, part) if part.getClass.getName.startsWith("altitude.core.service.") => nullsIn(part)
          case _ => Nil
        }
      }

    nullsIn(testApp.service) shouldBe empty
    List(testApp.service.liveAssets, testApp.service.intake).forall(seen.containsKey) shouldBe true
  }

  test("An instance's cleanup closes its Describe embedder") {

    /**
     * Setup:
     *
     * A second instance with its Describe model on, which has embedded a description and so holds the text tower open.
     *
     * Assertions:
     *
     * After the instance's cleanup its embedder refuses every description, the one it already embedded included.
     */
    val other = TestAltitudeApp.build(testApp.dataSourceType)
    try {
      other.describeEmbedder match {
        case switchable: SwitchableDescribeEmbedder => switchable.turnOn()
        case embedder => fail(s"The test instance's Describe embedder is a ${embedder.getClass.getName}")
      }
      other.describeEmbedder.embed("a cactus").value
    } finally TestAltitudeApp.shutDown(other)

    an[IllegalStateException] should be thrownBy other.describeEmbedder.embed("a man in a suit")
    an[IllegalStateException] should be thrownBy other.describeEmbedder.embed("a cactus")
  }

  test("An instance that has shut down starts no Watch or External folder scans and no backup") {

    /**
     * Setup:
     *
     * A second instance, cleaned up as a stop cleans it up.
     *
     * Assertions:
     *
     * A scan of either kind is not started, though its database is closed: no scan feeds an import queue that is closed. Nor is a
     * backup, which answers that the server is stopping.
     */
    var cleanedUp: Option[Altitude] = None
    withFreshInstance(other => cleanedUp = Some(other))

    val id = java.util.UUID.randomUUID.toString
    val other = cleanedUp.value.service
    Await.result(other.watchFolder.scan(id), 10.seconds) shouldBe ScanResult.NotStarted
    Await.result(other.externalFolder.scan(id), 10.seconds) shouldBe ScanResult.NotStarted
    other.backup.start() shouldBe BackupService.Start.Stopping
  }

  test("Starting with a migrated database preserves the schema version and loads Settings") {

    /**
     * Setup:
     *
     * The test database at the current schema version, with the import parallelism at its seed of 0, and a second instance
     * started against it.
     *
     * Assertions:
     *
     * The new instance finds the same schema version. Its startup Settings are loaded with the import parallelism at 0, so the
     * machine's resources size its import dispatcher, at no fewer than two threads.
     */
    val versionBefore = testApp.service.system.readMetadata.version

    withFreshInstance {
      other =>
        other.service.system.readMetadata.version shouldBe versionBefore
        other.settings.atStartup.server.importParallelism shouldBe 0
        other.importParallelism should be >= 2
    }
  }

  test("Starting with a migrated database uses the stored signing key") {

    /**
     * Setup:
     *
     * The signing key the test database holds, then a second instance started against it. The key is created by asking for it,
     * because the suite bundle resets the database after the running instance has started.
     *
     * Assertions:
     *
     * The new instance reads the same key, and its signer signs a content path as a signer with that key does.
     */
    val key = testApp.service.system.loadOrCreateSigningKey()
    val path = "/content/r/repo/preview/item"
    val expiresAt = Instant.now.plusSeconds(60)

    withFreshInstance {
      other =>
        other.service.system.loadOrCreateSigningKey() shouldBe key
        other.service.contentSigner.sign(path, expiresAt) shouldBe ContentSigner(key).sign(path, expiresAt)
    }
  }

  test("Starting with a fresh database creates the schema and seeds Settings") {

    /**
     * Setup:
     *
     * The test database emptied of every table, then a second instance started against it. The database is reset afterwards for
     * the rest of the suite.
     *
     * Assertions:
     *
     * The new instance creates the schema stamped with the build's schema version, which the script itself does not seed, and
     * seeds the Settings, the import parallelism at its default of 0.
     */
    TestDatabase.wipe(testApp)

    try {
      withFreshInstance {
        other =>
          other.service.system.readMetadata.version shouldBe other.schemaVersion
          other.settings.server.importParallelism shouldBe 0
      }
    } finally {
      TestDatabase.reset(testApp)
    }
  }

  /**
   * The tables and views of the schema that a start creates into, by name, read through other catalogs than the start's own
   * check: none on a database wiped empty
   */
  private def tablesInSchema: List[String] = testApp.txManager.asReadOnly {
    val sql = testApp.dataSourceType match {
      case Const.DbEngineName.POSTGRES =>
        "SELECT table_name AS name FROM information_schema.tables WHERE table_schema = 'public'"
      // sqlite-vector creates a table of its own in every database it is loaded into
      case _ =>
        """SELECT name FROM pragma_table_list
            WHERE schema = 'main' AND name NOT LIKE 'sqlite_%' AND name <> '_sqliteai_vector'"""
    }
    query(sql).map(_("name").toString).sorted
  }

  /**
   * Runs `f` with a transaction manager of its own over the test database, whose connections have `searchPath` as their search
   * path, and shuts it down afterwards
   */
  private def withSearchPath[T](searchPath: String)(f: TransactionManager => T): T = {
    val options = s"${testApp.config.getString(Const.Conf.POSTGRES_OPTIONS)} -c search_path=$searchPath"
    val manager =
      new TransactionManager(
        testApp.config.withValue(Const.Conf.POSTGRES_OPTIONS, ConfigValueFactory.fromAnyRef(options)),
        None,
        () => None)
    try f(manager)
    finally manager.shutdown()
  }

  test("Startup refuses a database with another application's tables and leaves them unchanged") {

    /**
     * Setup:
     *
     * The test database emptied of every table, then given a table of another application's, with one row, and no `system` table:
     * a database URL that names another application's database. Then the check a start runs. The database is reset afterwards for
     * the rest of the suite.
     *
     * Assertions:
     *
     * The start refuses the database, naming its table and saying it holds no Altitude schema. The table and its row are still
     * there, and nothing of Altitude's schema was created beside them.
     */
    TestDatabase.wipe(testApp)

    try {
      testApp.txManager.withTransaction {
        update("CREATE TABLE invoice (id INT PRIMARY KEY, total INT NOT NULL)")
        update("INSERT INTO invoice (id, total) VALUES (1, 4200)")
      }

      val refusal = intercept[IllegalStateException](testApp.migrationService.ensureSchema())
      refusal.getMessage should include("invoice")
      refusal.getMessage should include("no Altitude schema")

      tablesInSchema shouldBe List("invoice")
      testApp.txManager.asReadOnly(query("SELECT total FROM invoice WHERE id = 1")).map(_("total").toString) shouldBe
        List("4200")
    } finally {
      TestDatabase.reset(testApp)
    }
  }

  test("Startup leaves a fresh database empty if saving its schema version fails") {

    /**
     * Setup:
     *
     * The test database emptied of every table, then the check that a start runs, with a schema script whose `system` table has
     * no version column: the script runs, and stamping the version fails. On SQLite the script also creates an FTS5 table and a
     * trigger, on PostgreSQL the vector extension and a column of its type. The database is reset afterwards for the rest of the
     * suite.
     *
     * Assertions:
     *
     * The start fails with the stamp's error, and the database holds none of the script's tables: the script and the stamp are
     * one transaction, so the next start finds a fresh database again rather than a schema with no version.
     */
    TestDatabase.wipe(testApp)

    try {
      val unstamped = MigrationService(testApp.config, testApp.txManager, migrationsDir = "/schema-scripts/unstamped")
      intercept[SQLException](unstamped.ensureSchema())

      tablesInSchema shouldBe List()
    } finally {
      TestDatabase.reset(testApp)
    }
  }

  test("Startup leaves a fresh database empty if the schema does not seed a system row") {

    /**
     * Setup:
     *
     * A SQLite database of its own, in a new file with a transaction manager of its own, then the check that a start runs, with a
     * schema script whose `system` table holds no row, so the version stamp writes none.
     *
     * Assertions:
     *
     * The start fails, and the database holds none of the script's tables: a schema stamped with no version would be taken for a
     * fresh database at the next start, and the schema script run over it.
     *
     * Edge cases:
     *
     * On a database of its own, since the bundle's is shared by every suite after this one; one engine is enough, as the stamp's
     * check is the same on both.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.SQLITE)
    val testDir = Files.createDirectories(java.nio.file.Paths.get(testApp.config.getString(Const.Conf.TEST_DIR)).toAbsolutePath)
    val dbFile = Files.createTempFile(testDir, "unrowed", ".sqlite.db")
    val manager = new TransactionManager(
      testApp.config.withValue(Const.Conf.SQLITE_URL, ConfigValueFactory.fromAnyRef(s"jdbc:sqlite:$dbFile")),
      None,
      () => None)

    try {
      val unrowed = MigrationService(testApp.config, manager, migrationsDir = "/schema-scripts/unrowed")
      intercept[IllegalStateException](unrowed.ensureSchema())

      manager.asReadOnly {
        query("SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('system', 'note')")
      } shouldBe empty
    } finally {
      manager.shutdown()
      List("", "-wal", "-shm").foreach(suffix => Files.deleteIfExists(java.nio.file.Paths.get(s"$dbFile$suffix")))
    }
  }

  test("Startup refuses a database at an older schema version and leaves it unchanged") {

    /**
     * Setup:
     *
     * The test database stamped with the version before this build's, as an older Altitude or a Server restore of its Backup
     * leaves it. Then the check that a start runs. This build's version is stamped again afterwards for the rest of the suite.
     *
     * Assertions:
     *
     * The start is refused with a message that names the database's version and this build's, and the database keeps its version.
     */
    val current = testApp.schemaVersion
    val older = current - 1
    def stamp(version: Int): Unit = testApp.txManager.withTransaction(update("UPDATE system SET version = ?", version))

    try {
      stamp(older)
      val refusal = intercept[IllegalStateException](testApp.migrationService.ensureSchema()).getMessage
      raw"\d+".r.findAllIn(refusal).toSet shouldBe Set(older, current).map(_.toString)
      testApp.service.system.readMetadata.version shouldBe older
    } finally stamp(current)
  }

  test("A missing script or version stops a Migration before any step runs") {

    /**
     * Setup:
     *
     * The test database at the current schema version, and two registries whose first version is the next one, with a script that
     * creates a table. In one the version after it has a step with no script. The other goes on two versions later.
     *
     * Assertions:
     *
     * Both Migrations fail with a message that names the version that the database is at and the one that the registry leads to,
     * the first also with the path of the missing script. The database keeps its version, with no Migration under way, and the
     * first version's table was never created.
     */
    val before = testApp.service.system.readMetadata
    // The resources hold the script of version 11, the one after the current version
    testApp.schemaVersion shouldBe 10
    val next = MigrationVersion(11, List(ScriptStep("add-table", StepMessage("Add a table"))))
    val scripts = "/schema-scripts/one-ahead"

    val incomplete = List(
      MigrationVersion(12, List(ScriptStep("add-index", StepMessage("Add an index")))) ->
        List("version 10", "at 12", s"$scripts/${testApp.dataSourceType}/12/add-index.sql"),
      MigrationVersion(13, List()) -> List("version 10", "needs 13")
    )
    for ((last, named) <- incomplete) withClue(s"Up to version ${last.number}: ") {
      val service = MigrationService(testApp.config, testApp.txManager, List(next, last), scripts)
      val failure = intercept[IllegalStateException](service.migrate(Map.empty)).getMessage
      named.foreach(failure should include(_))

      testApp.service.system.readMetadata shouldBe before
      tablesInSchema should not contain "migrated_ahead"
    }
  }

  test("A fresh PostgreSQL database can get the Altitude schema alongside extension views") {

    /**
     * Setup:
     *
     * On PostgreSQL alone: the test database emptied of every table, then given `pg_stat_statements`, an extension whose views it
     * keeps in `public`, as a database whose administrator installed one before the first start. Then the check a start runs. The
     * database is reset afterwards for the rest of the suite, which drops the extension with `public`.
     *
     * Assertions:
     *
     * The start creates the schema at the current version: an extension's own relations do not count as another application's
     * tables.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val version = testApp.service.system.readMetadata.version
    TestDatabase.wipe(testApp)

    try {
      testApp.txManager.withTransaction(update("CREATE EXTENSION pg_stat_statements"))

      testApp.migrationService.ensureSchema()

      testApp.service.system.readMetadata.version shouldBe version
    } finally {
      TestDatabase.reset(testApp)
    }
  }

  test("Startup reports the PostgreSQL search path when no schema on it exists") {

    /**
     * Setup:
     *
     * On PostgreSQL alone: the test database as the suite left it, and the check that a start runs over connections whose search
     * path names only a schema that does not exist, so they see no `system` table and have no schema to create one in.
     *
     * Assertions:
     *
     * The start is refused, saying no schema of the search path exists, and the database keeps its schema and version.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val version = testApp.service.system.readMetadata.version

    withSearchPath("altitude_nowhere") {
      manager =>
        val refusal = intercept[IllegalStateException](MigrationService(testApp.config, manager).ensureSchema())
        refusal.getMessage should include("search path")
    }

    testApp.service.system.readMetadata.version shouldBe version
  }

  test("Startup refuses a PostgreSQL search path that bypasses the Altitude schema and names its schema") {

    /**
     * Setup:
     *
     * On PostgreSQL alone: the test database as the suite left it, with Altitude's schema in `public`, and an empty schema of
     * another name. Then the check that a start runs over connections whose search path names only the empty schema, as a role
     * whose search path was changed after the first start.
     *
     * Assertions:
     *
     * The start is refused, naming `public` as the schema that holds Altitude's `system` table, and creates nothing in the empty
     * schema.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    testApp.txManager.withTransaction(update("CREATE SCHEMA altitude_elsewhere"))

    try {
      withSearchPath("altitude_elsewhere") {
        manager =>
          val refusal = intercept[IllegalStateException](MigrationService(testApp.config, manager).ensureSchema())
          refusal.getMessage should include("public")
      }

      testApp.txManager.asReadOnly {
        query(
          "SELECT COUNT(*) AS n FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = ?",
          "altitude_elsewhere").head("n").toString
      } shouldBe "0"
    } finally {
      testApp.txManager.withTransaction(update("DROP SCHEMA altitude_elsewhere CASCADE"))
    }
  }

  test("Saving import.parallelism changes the dispatcher size on the next startup") {

    /**
     * Setup:
     *
     * The running instance's import thread count, then the import parallelism saved as 3 and a second instance started after the
     * save.
     *
     * Assertions:
     *
     * The running instance keeps its thread count. The new instance sizes its import dispatcher at 3 from its startup Settings,
     * and gives the Setting as the reason.
     */
    val running = testApp.importParallelism

    testApp.settings.save(Map(Settings.IMPORT_PARALLELISM -> "3"))

    testApp.importParallelism shouldBe running
    withFreshInstance {
      other =>
        other.importParallelism shouldBe 3
        other.importParallelism shouldBe other.settings.atStartup.server.importParallelism
        other.importParallelismResolution.value shouldBe 3
        other.importParallelismResolution.reason shouldBe "the Setting"
    }
  }

  test("A schema version read failure stops startup unless the schema table is missing") {

    /**
     * Setup:
     *
     * On PostgreSQL alone: a read statement timeout of one second, and another connection holding the `system` table under an
     * exclusive lock.
     *
     * Assertions:
     *
     * The start's read of the schema version is cancelled at the time limit, and the start fails with that query timeout rather
     * than taking the database for a fresh one and running the whole schema script over it.
     */
    // Only PostgreSQL cancels a read at its time limit; SQLite has no comparable failure to stage
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)

    // Another transaction holds the table locked, so the version read runs past a one-second time limit and is cancelled
    withSetting(Settings.DB_POSTGRES_READ_STATEMENT_TIMEOUT, "1") {
      testApp.txManager.withConnection(readOnly = false) {
        locking =>
          try {
            val stmt = locking.createStatement()
            try stmt.execute("LOCK TABLE system IN ACCESS EXCLUSIVE MODE")
            finally stmt.close()

            // Taken for a fresh database, the existing one would have all.sql run over it
            intercept[QueryTimeoutException](testApp.migrationService.ensureSchema())
          } finally locking.rollback()
      }
    }
  }
}
