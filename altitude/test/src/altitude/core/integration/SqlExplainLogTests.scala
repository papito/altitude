package altitude.core.integration

import java.lang.reflect.Proxy
import java.sql.PreparedStatement
import java.sql.SQLException
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.models.SqlDebugEntry
import altitude.core.transactions.SqlExplainer
import altitude.core.transactions.SqlExplainer.Bind
import altitude.core.transactions.TransactionManager

/** The SQL explain log: each new query a transaction sends is explained once, on the transaction's own connection, with its origin */
@DoNotDiscover class SqlExplainLogTests(override val testApp: Altitude) extends ExplainedQueries {

  private val isSqlite = testApp.dataSourceType == Const.DbEngineName.SQLITE

  /** What an explainer logs while `f` runs with it */
  private def loggedWith(f: SqlExplainer => Any): List[SqlDebugEntry] = {
    val explainer = SqlExplainer(testApp.dataSourceType)
    f(explainer)
    explainer.close()
    explainer.entries.toList
  }

  /** What is logged while `f` runs with a manager that explains what its transactions send */
  private def loggedWithManager(f: TransactionManager => Any): List[SqlDebugEntry] = loggedWith(withExplainingManager(_)(f))

  private def execute(statement: PreparedStatement): Unit =
    try statement.execute()
    finally statement.close()

  /** String values bound in order, as a prepared statement's proxy records them */
  private def binds(values: String*): Map[Int, Bind] =
    values.zipWithIndex.map((value, i) => (i + 1) -> Bind(value, _.setString(i + 1, value))).toMap

  /** The assets of the test's repository: the suites share a database */
  private def countAssets: Int =
    query("SELECT count(*) AS n FROM asset WHERE repository_id = ?", testContext.repository.persistedId)
      .head("n")
      .toString
      .toInt

  test("A new query is logged once, with its plan, its origin and its runnable form") {

    /**
     * Setup:
     *
     * One asset, and a read transaction that offers the explainer a statement, the same statement with other values, and the same
     * statement with a longer IN list.
     *
     * Assertions:
     *
     * The log has one entry, numbered 1, with this test's line as its origin and no caller, the statement with its first values
     * inlined, and the engine's plan, an executed one on PostgreSQL.
     *
     * Edge cases:
     *
     * Other values and a longer IN list count as the same query.
     */
    val asset = testContext.persistAsset()
    val repoId = testContext.repository.persistedId

    val entries = loggedWith {
      explainer =>
        testApp.txManager.asReadOnly {
          val sql = "SELECT id FROM asset WHERE repository_id = ? AND id IN (?, ?)"
          explainer.offer(RequestContext.getConn, sql, binds(repoId, asset.persistedId, "none"))
          explainer.offer(RequestContext.getConn, sql, binds("other", "a", "b"))
          explainer.offer(
            RequestContext.getConn,
            "SELECT id FROM asset WHERE repository_id = ? AND id IN (?, ?, ?)",
            binds(repoId, "a", "b", "c"))
        }
    }

    val List(entry) = entries: @unchecked
    entry.number shouldBe 1
    entry.origin.value should startWith("SqlExplainLogTests.scala:")
    entry.caller shouldBe None
    entry.runnable.value should endWith(s"WHERE repository_id = '$repoId' AND id IN ('${asset.persistedId}', 'none')")
    (entry.plan should include).regex(if (isSqlite) "(SEARCH|SCAN) asset" else "Execution Time:")
  }

  test("A write is explained without being executed") {

    /**
     * Setup:
     *
     * One asset, and a write transaction that offers the explainer a statement deleting the repository's assets.
     *
     * Assertions:
     *
     * The asset is still there, and the entry has a plan that was not executed.
     */
    testContext.persistAsset()

    val entries = loggedWith {
      explainer =>
        testApp.txManager.withTransaction {
          explainer.offer(
            RequestContext.getConn,
            "DELETE FROM asset WHERE repository_id = ?",
            binds(testContext.repository.persistedId))
          countAssets shouldBe 1
        }
    }

    val List(entry) = entries: @unchecked
    (entry.plan should include).regex(if (isSqlite) "(SEARCH|SCAN) asset" else "Delete on asset")
    (entry.plan should not).include("Execution Time:")
  }

  test("A statement that cannot be explained logs the error and leaves the transaction running") {

    /**
     * Setup:
     *
     * A read transaction that twice offers the explainer a statement selecting a missing column, then counts the assets.
     *
     * Assertions:
     *
     * Nothing is thrown, the transaction still runs statements, and the log has one entry, with the engine's error in place of
     * the plan.
     */
    val entries = loggedWith {
      explainer =>
        testApp.txManager.asReadOnly {
          val sql = "SELECT no_such_column FROM asset WHERE id = ?"
          explainer.offer(RequestContext.getConn, sql, binds("a"))
          explainer.offer(RequestContext.getConn, sql, binds("b"))
          countAssets shouldBe 0
        }
    }

    val List(entry) = entries: @unchecked
    (entry.plan should include).regex("does not exist|no such column")
  }

  test("A typed query, a query runner statement and a raw batch are each explained once") {

    /**
     * Setup:
     *
     * One asset, and a write transaction of an explaining manager that reads the asset through its service (a typed query in the
     * base DAO), updates a statistic through a query runner, and inserts two statistics as one raw batch.
     *
     * Assertions:
     *
     * Each of the three statements is logged, and so is the count that checks the batch. The DAO's read names the DAO line as its
     * origin and the service as its caller. The batch is explained once, with its first row's values, and both rows are inserted.
     */
    val asset = testContext.persistAsset()
    val repoId = testContext.repository.persistedId

    val entries = loggedWithManager {
      manager =>
        manager.withTransaction {
          testApp.service.asset.getById(asset.persistedId)

          update("UPDATE stats SET dim_val = dim_val + 1 WHERE repository_id = ? AND dimension = ?", repoId, "none")

          val batch =
            RequestContext.getConn.prepareStatement("INSERT INTO stats (repository_id, dimension, dim_val) VALUES (?, ?, ?)")
          try {
            List("explain_a", "explain_b").foreach {
              dimension =>
                batch.clearParameters()
                batch.setString(1, repoId)
                batch.setString(2, dimension)
                batch.setInt(3, 7)
                batch.addBatch()
            }
            batch.executeBatch()
          } finally batch.close()

          query("SELECT dimension FROM stats WHERE repository_id = ? AND dim_val = 7", repoId).length shouldBe 2
        }
    }

    // The last one is the count that checks the batch
    val List(read, statistic, batch, _) = entries: @unchecked
    (read.origin.value should fullyMatch).regex("""\w+Dao\.scala:\d+ \(\w+\)""")
    (read.caller.value should fullyMatch).regex("""\w+Service\.scala:\d+ \(\w+\)""")
    statistic.statement shouldBe "UPDATE stats SET dim_val = dim_val + 1 WHERE repository_id = ? AND dimension = ?"
    batch.runnable.value should endWith(s"VALUES ('$repoId', 'explain_a', 7)")
  }

  test("SQL explain logs only prepared DML statements") {

    /**
     * Setup:
     *
     * A write transaction of an explaining manager that runs a query through a plain statement and one through a raw helper with
     * no values, and creates and drops a temporary table through prepared statements.
     *
     * Assertions:
     *
     * The log stays empty: neither the plain statement, the raw helper's (which sends a statement with no values as a plain one,
     * as it does a `SELECT nextval(...)` that an explain running it would advance), the DDL nor the manager's housekeeping at a
     * transaction's start is explained.
     */
    val entries = loggedWithManager {
      manager =>
        manager.withTransaction {
          val conn = RequestContext.getConn
          val statement = conn.createStatement()
          try statement.execute("SELECT 1")
          finally statement.close()

          testApp.DAO.user.manyBySqlQuery("SELECT 2 AS n")

          execute(conn.prepareStatement("CREATE TEMPORARY TABLE explain_probe (id INT)"))
          execute(conn.prepareStatement("DROP TABLE explain_probe"))
        }
        manager.asReadOnly(())
    }

    entries shouldBe empty
  }

  test("A typed read that binds no value is explained") {

    /**
     * Setup:
     *
     * A read of every Setting through the typed path, in a read transaction of an explaining manager. The statement binds no
     * value.
     *
     * Assertions:
     *
     * It is explained: ScalaSql prepares it.
     */
    val entries = loggedWithManager(_.asReadOnly(testApp.DAO.setting.getAll))

    entries.map(_.statement).mkString should include("FROM setting")
  }

  test("An explained query is counted once") {

    /**
     * Setup:
     *
     * One asset, read through its service in a transaction of the test application's manager and then in one of an explaining
     * manager.
     *
     * Assertions:
     *
     * Both reads add the same number to the read query count, although the second one is also explained.
     */
    val asset = testContext.persistAsset()

    def countedReads(manager: TransactionManager): Int = {
      val before = RequestContext.readQueryCount.value
      manager.asReadOnly(testApp.service.asset.getById(asset.persistedId))
      RequestContext.readQueryCount.value - before
    }

    val plainReads = countedReads(testApp.txManager)

    val entries = loggedWithManager(countedReads(_) shouldBe plainReads)
    entries should not be empty
  }

  test("Only an explain-enabled manager wraps connections, and wrapped statements preserve their exceptions") {

    /**
     * Setup:
     *
     * A connection of the test application's manager and one of an explaining manager, then a statement on the latter that
     * selects from a table that does not exist.
     *
     * Assertions:
     *
     * The test application's connection is not a proxy, the explaining manager's is, and the failing statement throws the
     * driver's SQL exception rather than the proxy's wrapper.
     */
    def isProxied(manager: TransactionManager): Boolean = manager.withConnection(readOnly = true) {
      conn =>
        try Proxy.isProxyClass(conn.getClass)
        finally conn.rollback()
    }

    isProxied(testApp.txManager) shouldBe false

    withExplainingManager(SqlExplainer(testApp.dataSourceType)) {
      manager =>
        isProxied(manager) shouldBe true

        intercept[SQLException] {
          manager.asReadOnly(execute(RequestContext.getConn.prepareStatement("SELECT id FROM no_such_table WHERE id = ?")))
        }
    }
  }
}
