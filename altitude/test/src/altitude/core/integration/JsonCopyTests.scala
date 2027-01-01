package altitude.core.integration

import altitude.test.Archives
import altitude.test.TestAltitudeApp
import altitude.test.TestContext
import com.typesafe.config.Config
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.collection.immutable.ListMap
import scala.util.Using

import altitude.core.Altitude
import altitude.core.BackupException
import altitude.core.Const
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.BackupFormat
import altitude.core.models.Person
import altitude.core.models.SceneEmbedding
import altitude.core.models.SceneEmbeddings
import altitude.core.models.WatchFolderSpec
import altitude.core.routes.ArchiveFormat
import altitude.core.service.backup.Backup
import altitude.core.service.backup.BackupWriter
import altitude.core.service.backup.ServerRestore
import altitude.core.service.migration.MigrationService
import altitude.core.transactions.TransactionManager
import altitude.core.util.SearchQuery
import altitude.core.util.Sha256
import altitude.core.util.Util

/**
 * The JSON copy of a Backup, by which a server moves to the other database engine. The tests need both engines, so they run in
 * the PostgreSQL bundle alone, and make the servers on SQLite themselves.
 */
@DoNotDiscover class JsonCopyTests(override val testApp: Altitude) extends ServerBackups {
  import Const.DbEngineName.POSTGRES
  import Const.DbEngineName.SQLITE

  // What JSON escapes, what ends a line for some readers, and characters of several bytes
  private val TEXT = "a\tb\r\nc\\d\"e\u0001\u007f\u0085\u2028é😀 "

  // Stands for a password hash, which no message of a restore may have
  private val SECRET = "argon2id-of-a-password"

  override def afterEach(): Unit =
    try {
      testApp.txManager.withTransaction(update("DELETE FROM migration_step"))
      deleteOverrides()
    } finally super.afterEach()

  test("A JSON copy restores every row on the other engine") {

    /**
     * Setup:
     *
     * A server on PostgreSQL with rows in every table. Among them are values that are easily changed on the way: text with
     * control characters, whole numbers too large for a `Double`, numbers with many digits, a small decimal, times with and
     * without a fraction, one in the hour that a clock change skips and one before the year 1, the first and the last day that a
     * Custom field takes, vectors with very small and very large numbers, and NULLs. An asset has a value in a Custom field of
     * each type. The server goes to SQLite by a JSON copy, and back to PostgreSQL. Then the server on SQLite is changed, goes to
     * PostgreSQL and comes back.
     *
     * Assertions:
     *
     * Each of the two has every row again on the engine that it came from, whatever tables and columns there are. Only the
     * columns that the restore writes on purpose are left out. Both engines write a value in the same form.
     *
     * Edge cases:
     *
     * An error made in both directions would cancel out. So the services of each server in the middle are asked for times, a flag
     * and a vector, and a text search and a search for a Face find there what they find on the server before it. The next unnamed
     * Person gets the next number. A short text in a CHAR column does not keep the spaces that PostgreSQL adds.
     */
    assume(testApp.dataSourceType == POSTGRES)

    val asset = workedOn()
    testApp.service.triage.sortAssets(Set(asset.persistedId))
    fillTables()
    val List(early, extreme) = List.fill(2)(insertTriaged()): @unchecked
    setExtremes(early, extreme)

    def seenOn(server: Altitude) = {
      val services = server.service
      val faces =
        services.person.getAssetFacesWithPeople(asset.persistedId).map((face, person) => (face.persistedId, person.name))
      val vectors = server.txManager.asReadOnly(faces.map((id, name) => (name, server.DAO.face.getFeatures(id).get.toSeq)))
      (
        List(early, extreme, asset).map(asset => services.asset.getById(asset.persistedId)).map {
          asset => (asset.originalCreatedAt, asset.isTriaged, asset.createdAt)
        },
        vectors.toMap,
        services.librarySearch.search(SearchQuery(rpp = 10, text = Some("beach"))).records.map(_.persistedId).toSet,
        server.txManager.withFaceVectorReadOnly {
          vectors.map((name, vector) => name -> server.DAO.face.searchClosestFaceMatches(vector.toArray, 1, 0.1).map(_.personId))
        }.toMap
      )
    }
    val (assets, vectors, found, nearest) = seenOn(testApp)
    assets.map((time, isTriaged, _) => (time.map(_.toString), isTriaged)) shouldBe
      List((Some("0000-01-01T00:00"), true), (Some("2024-03-31T02:30:00.000001"), true), (None, false))
    (vectors.size, nearest.values.flatten.toSet.size) shouldBe (2, 2)
    found should contain(asset.persistedId)

    def nextNumber(server: Altitude): Int = server.service.person.addPerson(Person()).name.value.filter(_.isDigit).toInt

    def onOtherEngine[T](server: Altitude, format: BackupFormat)(f: Config => T): T = {
      val backup = backupOf(server, format)
      val entries = entriesOf(backup)
      val row = entries("asset.jsonl").split('\n').find(_.contains(extreme.persistedId)).get
      withClue(s"${server.dataSourceType}: ") {
        FORMS_OF_EXTREME.filterNot(row.contains(_)) shouldBe empty
        FORMS_OF_VALUES.filterNot(entries("custom_field_value.jsonl").contains(_)) shouldBe empty
      }
      withNewServerOn(if (server.dataSourceType == SQLITE) POSTGRES else SQLITE) {
        restored =>
          ServerRestore(restored, backup).run()
          f(restored)
      }
    }

    val rows = rowsOf(testApp.config)
    rows.filter(_._2.isEmpty).keySet shouldBe Set("account_session")

    val numbers = onOtherEngine(testApp, BackupFormat.Archive) {
      sqlite =>
        running(sqlite) {
          first =>
            seenOn(first) shouldBe seenOn(testApp)
            onOtherEngine(first, BackupFormat.Incremental)(back => different(rowsOf(back), rows) shouldBe empty)

            val number = nextNumber(first)
            first.txManager.withTransaction {
              query("SELECT last_active_repo_id AS id FROM account WHERE id = ?", admin.persistedId).map(_("id")) shouldBe
                List("short")
              // As the app writes JSON on SQLite. PostgreSQL has the keys in another order, and spaces between them.
              update("UPDATE audit_event SET detail = ?", """{"longer":1e3,"b":{"n":12345678901234567890}}""")
            }
            val changed = rowsOf(sqlite)
            onOtherEngine(first, BackupFormat.Archive) {
              postgres =>
                running(postgres) {
                  second =>
                    seenOn(second) shouldBe seenOn(first)
                    onOtherEngine(second, BackupFormat.Incremental)(back => different(rowsOf(back), changed) shouldBe empty)
                    List(number, nextNumber(second))
                }
            }
        }
    }
    val number = nextNumber(testApp)
    numbers shouldBe List(number, number + 1)
  }

  test("Only a server with the other engine reads the JSON copy") {

    /**
     * Setup:
     *
     * A Backup of a server on PostgreSQL that has a JSON copy. Either of its two copies of the database is damaged, one at a
     * time.
     *
     * Assertions:
     *
     * A server on PostgreSQL takes the Backup with the damaged JSON copy. A server on SQLite refuses it and is still empty. It
     * then takes the Backup with the damaged copy of PostgreSQL's own.
     */
    assume(testApp.dataSourceType == POSTGRES)

    val whole = backupOf(testApp, BackupFormat.Incremental)
    def damaged(name: String): Path = changed(whole)(backup => Files.writeString(backup.resolve(name), "damaged"): Unit)

    withNewServerOn(POSTGRES) {
      server =>
        ServerRestore(server, damaged(Backup.JSON_COPY)).run()
        different(rowsOf(server), rowsOf(testApp.config)) shouldBe empty
    }
    withNewServerOn(SQLITE) {
      server =>
        refusedBy(server, damaged(Backup.JSON_COPY)) should include(Backup.JSON_COPY)
        ServerRestore(server, damaged(Backup.DATABASE)).run()
        rowsOf(server).map((table, rows) => table -> rows.size) shouldBe
          rowsOf(testApp.config).map((table, rows) => table -> rows.size)
    }
  }

  test("A copy of the database that does not fit is refused, and the message names the table but no value of a row") {

    /**
     * Setup:
     *
     * A new server on each engine, and Backups of it whose JSON copies are changed one thing at a time, each with a manifest that
     * vouches for it: a line that is cut short, a table and a column that no server has, a table that is missing, a number that
     * is no whole one, one that is no number, a row that refers to an account that is not there, and an account with nothing but
     * a password hash. PostgreSQL's own copy gets such an account too.
     *
     * Assertions:
     *
     * A server on the other engine refuses each with a message that names the table, or the column of a value that no table
     * takes, and is still empty. After all that it takes the Backup as it was made. A server on PostgreSQL refuses the changed
     * copy of its own engine as well.
     *
     * Edge cases:
     *
     * Neither a message nor any of its causes, which the log would have too, holds the password hash.
     */
    assume(testApp.dataSourceType == POSTGRES)

    def rowOf(table: String, column: String, value: String): String =
      columns
        .collect { case (`table`, name, _) => s""""$name":${if (name == column) s"\"$value\"" else "null"}""" }
        .mkString("{", ",", "}\n")
    def replacing(table: String, from: String, to: String)(entries: Entries): Entries = {
      val (name, text) = (s"$table.jsonl", entries(s"$table.jsonl"))
      text should include(from)
      entries.updated(name, text.replace(from, to))
    }
    val faults = List[(String, Entries => Entries)](
      "setting" -> (entries => entries.updated("setting.jsonl", entries("setting.jsonl").dropRight(3))),
      "albun" -> (entries => entries + ("albun.jsonl" -> "")),
      "album" -> (_ - "album.jsonl"),
      "setting" -> replacing("setting", "\"default_value\"", "\"default\""),
      "system" -> replacing("system", s"\"version\":${testApp.schemaVersion}", "\"version\":1.5"),
      "sharpness" -> (_ + ("asset.jsonl" -> rowOf("asset", "sharpness", "NaN"))),
      "account" -> (_ + ("account.jsonl" -> rowOf("account", "password_hash", SECRET))),
      "repository_grant" ->
        (_ + ("repository_grant.jsonl" -> """{"account_id":"a","repository_id":"b","permissions":0,"updated_at":null}"""))
    )

    for ((from, to) <- List(SQLITE -> POSTGRES, POSTGRES -> SQLITE)) {
      val whole = withNewServerOn(from)(running(_)(backupOf(_, BackupFormat.Incremental)))
      withNewServerOn(to) {
        server =>
          for ((name, fault) <- faults) withClue(s"$name on $to: ") {
            refusedBy(server, withEntries(whole)(fault)) should include(name)
          }
          ServerRestore(server, whole).run()
          rowsOf(server)("setting") should not be empty
      }
      if (from == POSTGRES) withNewServerOn(POSTGRES) {
        server =>
          val own = withEntries(whole, name = Backup.DATABASE) {
            entries =>
              val target = entries("account.copy").trim
              val names = target.substring(target.indexOf('(') + 1, target.indexOf(')')).split(", ")
              val row = names.map(name => if (name == "password_hash") SECRET else "\\N").mkString("\t")
              entries.updated("account.copy", s"$target\n$row\n")
          }
          refusedBy(server, own) should include("account")
      }
    }
  }

  test("A JSON copy is loaded into the schema that it carries") {

    /**
     * Setup:
     *
     * A Backup of a new server on each engine, on which no unnamed Person has got a number yet. The server has two more tables
     * with a row each, of which one inherits the other on PostgreSQL. The JSON copy is changed to that of an older schema
     * version, whose scripts have these tables and one more sequence, with a name that SQL has to quote.
     *
     * Assertions:
     *
     * A server on the other engine has the older schema version, that sequence with its number, and each of the two tables with
     * its own row alone. The current build does not start on it before it is upgraded. The first unnamed Person would get the
     * number 1.
     */
    assume(testApp.dataSourceType == POSTGRES)

    val olderVersion = testApp.schemaVersion - 1

    // The table that inherits comes first by name, so the load of the other one could delete its row
    def moreTables(engine: String): List[String] = List(
      "CREATE TABLE note (body TEXT)",
      if (engine == POSTGRES) "CREATE TABLE memo () INHERITS (note)" else "CREATE TABLE memo (body TEXT)")

    for ((from, to) <- List(SQLITE -> POSTGRES, POSTGRES -> SQLITE)) withClue(s"$to: ") {
      val current = withNewServerOn(from)(running(_) {
        server =>
          server.txManager.withTransaction {
            (moreTables(from) ::: List("INSERT INTO note VALUES ('a note')", "INSERT INTO memo VALUES ('a memo')"))
              .foreach(update(_))
          }
          backupOf(server, BackupFormat.Incremental)
      })
      val older = withEntries(current, _.copy(schemaVersion = olderVersion)) {
        entries =>
          entries.map {
            case (name @ "schema/postgres.sql", script) =>
              name -> (script :: "CREATE SEQUENCE \"it's\"" :: moreTables(POSTGRES)).mkString("", ";\n", ";")
            case (name @ "schema/sqlite.sql", script) =>
              name ->
                (script :: "CREATE TABLE \"it's\" (last_value INTEGER PRIMARY KEY AUTOINCREMENT)" :: moreTables(SQLITE))
                  .mkString("", ";\n", ";")
            case (name @ "system.jsonl", row) =>
              name -> row.replace(s"\"version\":${testApp.schemaVersion}", s"\"version\":$olderVersion")
            case (name @ "counters.json", numbers) => name -> numbers.replace("}", ",\"it's\":7}")
            case other => other
          }
      }
      withNewServerOn(to) {
        server =>
          ServerRestore(server, older).run()
          onDatabaseOf(server) {
            query("SELECT version, last_value FROM system, \"it's\"").map(
              _.map((column, value) => column -> value.toString)) shouldBe
              List(Map("version" -> olderVersion.toString, "last_value" -> "7"))
            val only = if (to == POSTGRES) "ONLY " else ""
            for (table <- List("note", "memo")) query(s"SELECT body FROM $only$table").map(_("body")) shouldBe List(s"a $table")
          }
          writingTo(server) {
            query(if (to == SQLITE) "INSERT INTO person_label DEFAULT VALUES RETURNING id AS n"
            else "SELECT nextval('person_label') AS n")
          }.map(_("n").toString) shouldBe List("1")
          // Not TestAltitudeApp.build: a build that throws leaves its database open, and Windows cannot delete an open file
          val manager = TransactionManager(server, None, () => None)
          try
            intercept[IllegalStateException](MigrationService(server, manager).ensureSchema()).getMessage should include(
              s"version $olderVersion")
          finally manager.shutdown()
      }
    }
  }

  test("What the load of a JSON copy would refuse fails the backup, and the message names the column") {

    /**
     * Setup:
     *
     * A new server on each engine, to which one more column is added at a time: of a type that no table has, or with a number or
     * a day that the other engine cannot store. On SQLite, which stores any value in any column, also with a flag that is neither
     * true nor false, a fraction among whole numbers, a time in another form than the app's, and a day that no calendar has.
     *
     * Assertions:
     *
     * With each, a backup with the JSON copy fails, with a message that names the table and the column. It leaves nothing in
     * staging nor in its destination. A backup without the JSON copy succeeds.
     */
    assume(testApp.dataSourceType == POSTGRES)

    val additions = Map(
      SQLITE -> List(
        "POINT",
        "BOOLEAN DEFAULT 2",
        "INTEGER DEFAULT 1.5",
        "DECIMAL DEFAULT 9e999",
        "DATETIME DEFAULT '2026-12-24T03:00:00'",
        "DATE DEFAULT '2026-02-30'"),
      POSTGRES -> List(
        "POINT",
        "NUMERIC DEFAULT 'NaN'",
        "NUMERIC DEFAULT 'Infinity'",
        "DOUBLE PRECISION DEFAULT 'NaN'",
        "DATE DEFAULT 'infinity'")
    )
    for ((engine, columns) <- additions) withNewServerOn(engine)(running(_) {
      server =>
        for (column <- columns) withClue(s"$column on $engine: ") {
          server.txManager.withTransaction(update(s"ALTER TABLE system ADD COLUMN extra $column"))
          val destination = directory("backups")
          def backup(includesJsonCopy: Boolean) = backedUpWithNoOriginals(
            server,
            BackupWriter.Options(BackupFormat.Archive, includesJsonCopy = includesJsonCopy),
            destination)
          intercept[BackupException](backup(includesJsonCopy = true)).getMessage should include("system.extra")
          server.service.staging.dir.toFile.list() shouldBe empty
          destination.toFile.list() shouldBe empty
          backup(includesJsonCopy = false).manifest.jsonCopySha256 shouldBe None
          server.txManager.withTransaction(update("ALTER TABLE system DROP COLUMN extra"))
        }
    })
  }

  /** The text of each entry of a JSON copy, by its name */
  private type Entries = ListMap[String, String]

  /** Makes a Backup with a JSON copy, which expects no originals, and answers its path */
  private def backupOf(server: Altitude, format: BackupFormat): Path = {
    val backup = backedUpWithNoOriginals(server, BackupWriter.Options(format, includesJsonCopy = true)).backup
    contentOf(backup)
    backup.path
  }

  private def running[T](config: Config)(f: Altitude => T): T = {
    val server = TestAltitudeApp.build(config)
    try f(server)
    finally TestAltitudeApp.shutDown(server)
  }

  /** The message that the restore is refused with. The server is as empty afterwards as it was before, and [[SECRET]] is not told. */
  private def refusedBy(server: Config, backup: Path): String = {
    val refusal = intercept[BackupException](ServerRestore(server, backup).run())
    val message = refusal.getMessage
    withClue(s"$message: ") {
      Iterator.iterate[Throwable](refusal)(_.getCause).takeWhile(_ != null).map(_.toString).mkString("\n") shouldNot
        include(SECRET)
      filesOf(Path.of(server.getString(Const.Conf.TEST_DIR))) shouldBe empty
      if (server.getString(Const.Conf.DB_ENGINE) == POSTGRES) onDatabaseOf(server)(eachTable(identity)) shouldBe empty
    }
    message
  }

  private def entriesOf(backup: Path): Entries = Backup.read(backup)(contents => entriesIn(contents.jsonCopy))

  private def entriesIn(file: Path): Entries =
    ListMap.from(
      Archives.unpacked(ArchiveFormat.Zip, Files.readAllBytes(file)).map((name, bytes) => name -> String(bytes.toArray, UTF_8)))

  /** The same with another JSON copy, or another PostgreSQL copy by its `name`, for which the manifest vouches */
  private def withEntries(backup: Path, manifest: Backup.Manifest => Backup.Manifest = identity, name: String = Backup.JSON_COPY)(
      change: Entries => Entries): Path =
    changed(backup) {
      copy =>
        val file = copy.resolve(name)
        val entries = entriesIn(file)
        Using.resource(ZipOutputStream(Files.newOutputStream(file))) {
          zip =>
            for ((name, text) <- change(entries)) {
              zip.putNextEntry(ZipEntry(name))
              zip.write(text.getBytes(UTF_8))
            }
        }
        withManifest(
          manifest(_).copy(
            databaseSha256 = Sha256.hex(copy.resolve(Backup.DATABASE)),
            jsonCopySha256 = Some(Sha256.hex(copy.resolve(Backup.JSON_COPY)))))(copy)
    }

  private lazy val columns: List[(String, String, String)] = testApp.txManager.asReadOnly {
    query("SELECT table_name, column_name, data_type FROM information_schema.columns WHERE table_schema = 'public'")
      .map(row => (row("table_name").toString, row("column_name").toString, row("data_type").toString))
  }

  /**
   * Every row of each table that both engines have ([[rowsIn]]), but for the sessions, which no restore keeps. JSON is shown by
   * what it says, as PostgreSQL does not keep its text.
   */
  private def rowsOf(config: Config): Map[String, List[String]] = {
    val tables = columns.map(_._1).toSet - "_core"
    val json = columns.collect { case (table, column, "jsonb") => (table, column) }.toSet
    rowsIn(
      config,
      {
        case (_, _, null) => null
        case ("search_document", "id", _) => "numbered by SQLite"
        case (table, column, text) if json((table, column)) => sorted(ujson.read(text.toString))
        case (_, _, value) => value
      }
    ).filter((table, _) => tables(table)).updated("account_session", Nil)
  }

  private def sorted(json: ujson.Value): ujson.Value = json match {
    case ujson.Obj(values) => ujson.Obj.from(values.toList.sortBy(_._1).map((key, value) => key -> sorted(value)))
    case ujson.Arr(values) => ujson.Arr.from(values.map(sorted))
    case other => other
  }

  /** The tables whose rows differ, each with a few of the rows that only one of the two has */
  private def different(one: Map[String, List[String]], other: Map[String, List[String]]): List[(String, List[String])] =
    (one.keySet ++ other.keySet).toList
      .map {
        table =>
          val (left, right) = (one.getOrElse(table, Nil), other.getOrElse(table, Nil))
          table -> (left.diff(right).take(2) ::: right.diff(left).take(2))
      }
      .filter(_._2.nonEmpty)

  // What the line of the asset has that [[setExtremes]] changes, whichever engine wrote it
  private val FORMS_OF_EXTREME = List(
    """"is_triaged":true""",
    """"is_recycled":false""",
    """"recycled_at":null""",
    """"original_created_at":"2024-03-31 02:30:00.000001"""",
    """"perceptual_hash":-9223372036854775808""",
    """"size_bytes":9007199254740993""",
    """"latitude":0.30000000000000004""",
    """"sharpness":"Infinity"""",
    """"histogram":"AAECAwQF""",
    // 0, -0 and a third
    """"dinov2_embedding":"AAAAAAAAAICrqqo+"""
  )

  // What the JSON lines of the values from [[giveValues]] contain, whichever engine wrote them
  private val FORMS_OF_VALUES = List(""""value_date":"0001-01-01"""", """"value_number":0.00001""", """"value_boolean":true""")

  private def insertTriaged(): Asset = {
    val extremes = List(0f, -0f, 1f / 3, Float.MinPositiveValue, Float.MaxValue, -1e-10f)
    val dinov2 = SceneEmbedding(IArray.tabulate(768)(n => extremes(n % extremes.size)))
    val siglip2 = SceneEmbedding(IArray.tabulate(768)(n => 1f / (n + 3)))
    testContext.insertAsset(
      testContext
        .makeAsset(user = Some(admin), isTriaged = true)
        .copy(sceneEmbeddings = SceneEmbeddings(Some(dinov2), Some(siglip2))))
  }

  private def setExtremes(early: Asset, extreme: Asset): Unit = testApp.txManager.withTransaction {
    update(
      """UPDATE asset SET original_created_at = TIMESTAMP '0001-01-01 00:00:00 BC', perceptual_hash = 9223372036854775807,
                          sequence_id = 'short', filename_sort = ''
          WHERE id = ?""",
      early.persistedId
    )
    update(
      """UPDATE asset SET original_created_at = TIMESTAMP '2024-03-31 02:30:00.000001', perceptual_hash = -9223372036854775808,
                          size_bytes = 9007199254740993, latitude = 0.30000000000000004, longitude = -1e-5,
                          sharpness = 'Infinity', luminance = 1.7976931348623157e308, clipped_highlights = 5e-324,
                          crushed_shadows = 0.1, image_quality = 1, histogram = ?
          WHERE id = ?""",
      Array.tabulate(256)(_.toByte),
      extreme.persistedId
    )
    update("UPDATE search_document SET body = body || ? WHERE asset_id = ?", TEXT, extreme.persistedId)
    update("UPDATE asset_version SET comment = ? WHERE asset_id = ?", TEXT, extreme.persistedId)
    update(
      """UPDATE account SET name = ?, last_login_at = TIMESTAMPTZ '2026-12-24 05:00:00.1234+02', last_active_repo_id = 'short'
          WHERE id = ?""",
      TEXT,
      admin.persistedId
    )
    update("UPDATE repository SET description = '' WHERE id = ?", testContext.repository.persistedId)
  }

  /** Rows in the tables that [[workedOn]] leaves empty */
  private def fillTables(): Unit = {
    val archive = withImages(directory("photos"), Seq("beach.png", "dunes.png"))
    val watched = testApp.service.watchFolder.add(WatchFolderSpec("Phone", directory("phone").toString))
    testContext.grant(testContext.persistUser(), testContext.repository)
    testApp.service.user.loginAndSetUser(admin.username, TestContext.USER_PASSWORD) should not be empty
    // A server makes its key as it is built, but the bundle has emptied the database since
    testApp.service.system.loadOrCreateSigningKey()
    testApp.settings.saveOverrides(Map("sequence.max_gap_ms" -> Some("1000")))
    backUpTo(directory("destination"))

    val (library, folder) = (testContext.repository.persistedId, archive.persistedId)
    val (gone, entry) = (assetAt(archive, "dunes.png").persistedId, BaseDao.genId)
    testApp.txManager.withTransaction {
      update(
        """INSERT INTO migration_step (version, key, position, done, total, started_at)
             VALUES (1, 'faces', ?, 1, 2, TIMESTAMPTZ '2026-12-24 03:00:00Z')""",
        TEXT
      )
      update(
        """INSERT INTO person_distinct (repository_id, person_id, other_person_id)
             SELECT repository_id, min(id), max(id) FROM person WHERE repository_id = ? GROUP BY repository_id""",
        library
      )
      update(
        """INSERT INTO near_duplicate_pair (repository_id, asset_id, other_asset_id, score, is_dismissed)
             SELECT repository_id, min(id), max(id), 0.1, TRUE FROM asset WHERE repository_id = ? GROUP BY repository_id""",
        library
      )
      update(
        """INSERT INTO watch_folder_file (id, repository_id, watch_folder_id, rel_path, size_bytes, modified_at, last_seen_at)
             VALUES (?, ?, ?, ?, 1, 1766530800123, now())""",
        BaseDao.genId,
        library,
        watched.persistedId,
        TEXT
      )
      update(
        """INSERT INTO external_closed_directory (repository_id, external_folder_id, rel_path, look, found_at)
             VALUES (?, ?, ?, 1766530800123456789, now())""",
        library,
        folder,
        TEXT
      )
      update(
        """INSERT INTO external_removal (repository_id, external_folder_id, removed_at, lost_at, assets, files)
             VALUES (?, ?, now(), now(), 1, 2)""",
        library,
        folder
      )
      update(
        """INSERT INTO external_history (id, repository_id, external_folder_id, name, path, kind, reason, params)
             VALUES (?, ?, ?, 'Archive', ?, 'removed', 'gone', '{"b": [1, null, true], "aa": "é😀"}')""",
        entry,
        library,
        folder,
        TEXT
      )
      update(
        "INSERT INTO external_history_file (id, repository_id, entry_id, rel_path) VALUES (?, ?, ?, '')",
        BaseDao.genId,
        library,
        entry)
      val change = BaseDao.genId
      update(
        """INSERT INTO library_history (id, repository_id, action, actor_id, actor, assets, names, detail)
             VALUES (?, ?, 'asset_moved', ?, '{"name": "Ann"}', 2, ?, '{"b": [1, null, true], "aa": "é😀"}')""",
        change,
        library,
        admin.persistedId,
        TEXT
      )
      update(
        """INSERT INTO library_history (id, repository_id, action, names, detail, undoes_id)
             VALUES (?, ?, 'asset_moved', '', '{}', ?)""",
        BaseDao.genId,
        library,
        change
      )
      giveValues(gone)
      testApp.DAO.asset.setRemoved(Set(gone), Util.utcNow)
      update(
        """INSERT INTO recoverable_asset (repository_id, asset_id, external_folder_id, rel_path, size_bytes)
             VALUES (?, ?, ?, 'dunes.png', 1)""",
        library,
        gone,
        folder
      )
      update(
        "INSERT INTO recoverable_membership (repository_id, asset_id, album_id) SELECT repository_id, ?, id FROM album WHERE repository_id = ?",
        gone,
        library
      )
      update(
        "INSERT INTO recoverable_cover (repository_id, person_id, face_id) SELECT repository_id, person_id, id FROM face WHERE repository_id = ?",
        library)
    }
  }
}
