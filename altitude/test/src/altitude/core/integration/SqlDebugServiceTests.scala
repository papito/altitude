package altitude.core.integration

import altitude.test.LoggedLine
import ch.qos.logback.classic.Level
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.sql.SQLException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.util.Using

import altitude.core.Altitude
import altitude.core.RequestContext
import altitude.core.models.SqlDebugEntry
import altitude.core.service.SqlDebugService
import altitude.core.service.backup.JsonCopy
import altitude.core.transactions.SqlExplainer
import altitude.core.transactions.TransactionManager

/** The table of the SQL explain log: what is saved in it, when it is created and dropped, and that Backups leave it out */
@DoNotDiscover class SqlDebugServiceTests(override val testApp: Altitude) extends ExplainedQueries with Eventually {

  implicit override val patienceConfig: PatienceConfig =
    PatienceConfig(timeout = Span(30, Seconds), interval = Span(50, Millis))

  // A start with the log off, as the test instance has it, drops the table
  override def afterEach(): Unit =
    try testApp.service.sqlDebug.start()
    finally super.afterEach()

  /** Runs `f` with a new log, not yet started, and the manager whose queries it explains, then stops the log */
  private def withLog[A](f: (SqlDebugService, TransactionManager) => A): A = withLogAt(Clock.systemUTC)(f)

  /** As `withLog`, with a log that reads the time of each run from `clock` */
  private def withLogAt[A](clock: Clock)(f: (SqlDebugService, TransactionManager) => A): A = {
    val explainer = SqlExplainer(testApp.dataSourceType, clock)
    withExplainingManager(explainer) {
      manager =>
        val log = SqlDebugService(manager, testApp.DAO.sqlDebug, Some(explainer))
        try f(log, manager)
        finally log.stop()
    }
  }

  /** The saved entries that the log lists, in its order */
  private def listed(log: SqlDebugService): List[SqlDebugEntry] = log.queries().value.map(_.entry)

  private def countOf(table: String): String = s"SELECT count(*) AS n FROM $table WHERE repository_id = ?"

  /** Counts the test Library's rows of the table, in a read transaction of the manager */
  private def count(manager: TransactionManager, table: String): Unit =
    manager.asReadOnly(query(countOf(table), testContext.repository.persistedId)): Unit

  test("Each new query is saved with its origin, runnable form and plan, and the latest is listed first") {

    /**
     * Setup:
     *
     * A read transaction before the log is started and one after it, each with a query of its own, then a stop.
     *
     * Assertions:
     *
     * Both queries are saved by the time the stop returns, though their own transactions are read-only. The later one comes
     * first. Each has its statement, the statement with its value in place, where it came from, and a plan.
     */
    withLog {
      (log, manager) =>
        count(manager, "asset")
        log.start()
        count(manager, "folder")
        log.stop()

        val entries = listed(log)
        entries.map(entry => (entry.number, entry.statement)) shouldBe List(2 -> countOf("folder"), 1 -> countOf("asset"))
        entries.map(_.runnable.value) shouldBe
          List("folder", "asset").map(countOf(_).replace("?", s"'${testContext.repository.persistedId}'"))
        entries.foreach {
          entry =>
            entry.origin.value should startWith("IntegrationTestCore.scala:")
            entry.plan should not be empty
        }
    }
  }

  test("The log lists the queries that ran last, and can be narrowed by type and time") {

    /**
     * Setup:
     *
     * A started log and three queries: a count of assets, a write and a count of folders. Then the count of assets runs again.
     *
     * Assertions:
     *
     * The count of assets comes first, as it ran last, and is listed once with the time of its second run. Reads and writes can
     * be listed alone. A start time leaves out what has not run since, and a limit what ran longest ago.
     *
     * Edge cases:
     *
     * Type and time narrow the log together: no write has run since the start time.
     */
    withLog {
      (log, manager) =>
        val write = "UPDATE stats SET dim_val = dim_val + 1 WHERE repository_id = ?"
        log.start()
        count(manager, "asset")
        manager.withTransaction(update(write, testContext.repository.persistedId))
        count(manager, "folder")
        val since = Instant.now
        count(manager, "asset")
        log.stop()

        def statements(isWrite: Option[Boolean] = None, since: Option[Instant] = None, limit: Int = 10): List[String] =
          log.queries(isWrite, since, limit).value.map(_.entry.statement)

        statements() shouldBe List(countOf("asset"), countOf("folder"), write)
        log.queries().value.head.lastRanAt should be >= since

        statements(isWrite = Some(true)) shouldBe List(write)
        statements(isWrite = Some(false)) shouldBe List(countOf("asset"), countOf("folder"))
        statements(since = Some(since)) shouldBe List(countOf("asset"))
        statements(isWrite = Some(true), since = Some(since)) shouldBe empty
        statements(limit = 2) shouldBe List(countOf("asset"), countOf("folder"))
    }
  }

  test("Queries that ran at the same instant are listed latest first") {

    /**
     * Setup:
     *
     * A started log whose clock stands still, as a coarse system clock does between two queries. A count of assets, a count of
     * folders, and the count of assets again. Then the count of folders runs again.
     *
     * Assertions:
     *
     * Each time, the query that ran last is listed first.
     */
    withLogAt(Clock.fixed(Instant.now, ZoneOffset.UTC)) {
      (log, manager) =>
        log.start()
        count(manager, "asset")
        count(manager, "folder")
        count(manager, "asset")
        eventually(listed(log).map(_.statement) shouldBe List(countOf("asset"), countOf("folder")))

        count(manager, "folder")
        listed(log).map(_.statement) shouldBe List(countOf("folder"), countOf("asset"))
    }
  }

  test("A start empties the table, or drops it if the log is off") {

    /**
     * Setup:
     *
     * A log that saved a query, then a second one that is started, as after a restart. Then the test instance, whose log is off,
     * is started.
     *
     * Assertions:
     *
     * The table is empty after the second start. With the log off there are none to show, and the table is gone.
     *
     * Edge cases:
     *
     * A log that never started can be stopped.
     */
    withLog {
      (log, manager) =>
        log.start()
        count(manager, "asset")
        log.stop()
        listed(log).size shouldBe 1
    }

    withLog {
      (log, _) =>
        log.start()
        testApp.txManager.asReadOnly(query("SELECT number FROM dev_sql_debug")) shouldBe empty
    }

    testApp.service.sqlDebug.start()
    testApp.service.sqlDebug.queries() shouldBe None
    intercept[SQLException](testApp.txManager.asReadOnly(query("SELECT number FROM dev_sql_debug")))

    withLog((log, _) => log.stop())
  }

  test("Statements on the log's own table are not explained") {

    /**
     * Setup:
     *
     * A started log and a query. The log is read until the query's entry appears.
     *
     * Assertions:
     *
     * After the stop, the query is the only entry: saving it and reading the table added none.
     */
    withLog {
      (log, manager) =>
        log.start()
        count(manager, "asset")
        eventually(listed(log) should not be empty)
        log.stop()

        listed(log).map(_.statement) shouldBe List(countOf("asset"))
    }
  }

  test("Clearing the log empties the table, and a query that runs again is logged as new") {

    /**
     * Setup:
     *
     * A started log with a saved query, which is cleared. Then the query runs again.
     *
     * Assertions:
     *
     * After the clearing nothing is listed and the table is empty. The query's next run is explained and saved again, as a new
     * entry.
     *
     * Edge cases:
     *
     * With the log off there is no table, and clearing does nothing.
     */
    withLog {
      (log, manager) =>
        log.start()
        count(manager, "asset")
        eventually(listed(log) should not be empty)

        log.clear()
        listed(log) shouldBe empty
        testApp.txManager.asReadOnly(query("SELECT number FROM dev_sql_debug")) shouldBe empty

        count(manager, "asset")
        log.stop()
        listed(log).map(entry => (entry.number, entry.statement)) shouldBe List(2 -> countOf("asset"))
    }

    testApp.service.sqlDebug.start()
    noException should be thrownBy testApp.service.sqlDebug.clear()
  }

  test("Queries that the SQL Debug page runs are not logged") {

    /**
     * Setup:
     *
     * A started log and two queries, a count of assets and a count of folders. Then the count of assets runs again and a write
     * runs for the first time, both for a request of the SQL Debug page.
     *
     * Assertions:
     *
     * The count of folders still comes first, as the page's repeat does not count as a run, and the write is not listed.
     *
     * Edge cases:
     *
     * The write is logged once something other than the page runs it.
     */
    withLog {
      (log, manager) =>
        val write = "UPDATE stats SET dim_val = dim_val + 1 WHERE repository_id = ?"
        def runWrite(): Unit = manager.withTransaction(update(write, testContext.repository.persistedId)): Unit

        log.start()
        count(manager, "asset")
        count(manager, "folder")
        RequestContext.isForSqlDebug.withValue(true) {
          count(manager, "asset")
          runWrite()
        }
        eventually(listed(log).map(_.statement) shouldBe List(countOf("folder"), countOf("asset")))

        runWrite()
        log.stop()
        listed(log).map(_.statement) shouldBe List(write, countOf("folder"), countOf("asset"))
    }
  }

  test("An entry that cannot be saved is logged, and the next one is saved") {

    /**
     * Setup:
     *
     * A started log whose table already has a row with the number of the first entry, then two queries.
     *
     * Assertions:
     *
     * One warning is logged, and the second query is saved.
     */
    withLog {
      (log, manager) =>
        log.start()
        testApp.txManager.withTransaction {
          update("INSERT INTO dev_sql_debug (number, explained_at, statement, plan) VALUES (1, '2026-01-01T00:00', 'taken', '')")
        }

        val lines = LoggedLine.during {
          count(manager, "asset")
          count(manager, "folder")
          log.stop()
        }

        lines.count(_.level == Level.WARN) shouldBe 1
        listed(log).map(_.statement) shouldBe List(countOf("folder"), "taken")
    }
  }

  test("A Backup leaves the table out") {

    /**
     * Setup:
     *
     * A started log, and a JSON copy of the database, which finds the tables the way a PostgreSQL Backup does.
     *
     * Assertions:
     *
     * The copy has the Settings table but not the log's.
     */
    withLog((log, _) => log.start())

    val copy = ByteArrayOutputStream()
    testApp.txManager.withSnapshot {
      conn => Using.resource(ZipOutputStream(copy))(JsonCopy(conn, testApp.dataSourceType).write(_, _ => "", () => ()))
    }
    val names = Using.resource(ZipInputStream(ByteArrayInputStream(copy.toByteArray))) {
      zip => Iterator.continually(zip.getNextEntry).takeWhile(_ != null).map(_.getName).toList
    }

    names should contain("setting.jsonl")
    (names should not).contain("dev_sql_debug.jsonl")
  }
}
