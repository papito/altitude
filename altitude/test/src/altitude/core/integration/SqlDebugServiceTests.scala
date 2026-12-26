package altitude.core.integration

import altitude.test.LoggedLine
import ch.qos.logback.classic.Level
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.sql.SQLException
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
  private def withLog[A](f: (SqlDebugService, TransactionManager) => A): A = {
    val explainer = SqlExplainer(testApp.dataSourceType)
    withExplainingManager(explainer) {
      manager =>
        val log = SqlDebugService(manager, testApp.DAO.sqlDebug, Some(explainer))
        try f(log, manager)
        finally log.stop()
    }
  }

  private def countOf(table: String): String = s"SELECT count(*) AS n FROM $table WHERE repository_id = ?"

  /** Counts the test Library's rows of the table, in a read transaction of the manager */
  private def count(manager: TransactionManager, table: String): Unit =
    manager.asReadOnly(query(countOf(table), testContext.repository.persistedId)): Unit

  test("Each new query is saved with its origin, runnable form and plan, and listed newest first") {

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

        val entries = log.entries.value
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

  test("A start empties the table, or drops it if the log is off") {

    /**
     * Setup:
     *
     * A log that saved a query, then a second one that is started, as after a restart. Then the test instance, whose log is off,
     * is started.
     *
     * Assertions:
     *
     * The second log has no entries. With the log off there are none to show, and the table is gone.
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
        log.entries.value.size shouldBe 1
    }

    withLog {
      (log, _) =>
        log.start()
        log.entries.value shouldBe empty
    }

    testApp.service.sqlDebug.start()
    testApp.service.sqlDebug.entries shouldBe None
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
        eventually(log.entries.value should not be empty)
        log.stop()

        log.entries.value.map(_.statement) shouldBe List(countOf("asset"))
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
        log.entries.value.map(_.statement) shouldBe List(countOf("folder"), "taken")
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
