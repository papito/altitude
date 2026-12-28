package altitude.core.integration

import scalasql.core.SqlStr
import scalasql.core.SqlStr.SqlStringSyntax

import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.dao.sql.Db
import altitude.core.dao.sql.search.PostgresSearchDialect
import altitude.core.dao.sql.search.SearchDialect
import altitude.core.dao.sql.search.SqliteSearchDialect

/**
 * What the suites need of the engine's planner: its plan for a statement, a library's worth of rows that are removed again
 * ([[atScale]]), and misleading statistics ([[withStatisticsOfOneRow]]).
 */
trait SearchPlans { self: IntegrationTestCore =>

  protected def isPostgres: Boolean = testApp.dataSourceType == Const.DbEngineName.POSTGRES

  protected def searchDialect: SearchDialect = if (isPostgres) PostgresSearchDialect else SqliteSearchDialect

  /** The engine's plan for `statement` as text: the lines of Postgres' EXPLAIN, or the details of SQLite's EXPLAIN QUERY PLAN */
  protected def planOf(statement: SqlStr): String = {
    val engine = searchDialect
    import engine.dialect.*

    testApp.txManager.asReadOnly {
      if (isPostgres) Db.read(engine.dialect)(_.runSql[String](sql"EXPLAIN $statement")).mkString("\n")
      else Db.read(engine.dialect)(_.runSql[(Int, Int, Int, String)](sql"EXPLAIN QUERY PLAN $statement")).map(_._4).mkString("\n")
    }
  }

  /**
   * Runs `read` over the rows `seed` adds, with the tables analyzed, in one transaction that is rolled back: later suites share
   * the schema, so neither the rows nor their statistics may outlive the test. A rollback keeps PostgreSQL's in-place row-count
   * estimates, so its tables are analyzed again afterwards.
   */
  protected def atScale[T](seed: => Unit)(read: => T): T =
    try
      testApp.txManager.withTransaction {
        seed
        update("ANALYZE")
        try read
        finally RequestContext.getConn.rollback()
      }
    finally if (isPostgres) testApp.txManager.withTransaction(update("ANALYZE"))

  /**
   * Runs `read` on SQLite with statistics as they are gathered while the table has one row, in a transaction that is rolled back.
   * The connection keeps those statistics in memory past a rollback, so it reads the stored ones again.
   */
  protected def withStatisticsOfOneRow[T](table: String)(read: => T): T =
    testApp.txManager.withTransaction {
      update("ANALYZE")
      update("UPDATE sqlite_stat1 SET stat = '1 1' WHERE tbl = ?", table)
      // Has the connection read them
      update("ANALYZE sqlite_schema")
      try read
      finally {
        RequestContext.getConn.rollback()
        update("ANALYZE sqlite_schema")
      }
    }

  /**
   * Adds `copies` copies of the asset, spread over `folders` new folders under the repository's root, each created a minute
   * before the last. Each copy has its own `id`, `checksum`, `folder_id` and `created_at`.
   */
  protected def seedCopies(templateId: String, copies: Int, folders: Int): Unit = {
    val (copyId, checksum, createdAt) =
      if (isPostgres)
        ("lpad(g.n::text, 36, '0')", "lpad((1000000 + g.n)::text, 64, '0')", "created_at - g.n * interval '1 minute'")
      else
        ("printf('%036d', g.n)", "printf('%064d', 1000000 + g.n)", "datetime(created_at, '-' || g.n || ' minutes')")
    // Padded to 36 characters, as every ID is
    def folderId(n: String): String =
      if (isPostgres) s"'seeded-folder-' || lpad(($n)::text, 22, '0')"
      else s"'seeded-folder-' || printf('%022d', $n)"

    update(
      s"""WITH RECURSIVE g (n) AS (SELECT 0 UNION ALL SELECT n + 1 FROM g WHERE n < ${folders - 1})
         |INSERT INTO folder (id, repository_id, name, name_key, parent_id)
         |SELECT ${folderId("g.n")}, asset.repository_id, 'seeded ' || g.n, 'seeded ' || g.n, repository.root_folder_id
         |  FROM asset JOIN repository ON repository.id = asset.repository_id CROSS JOIN g
         | WHERE asset.id = ?""".stripMargin,
      templateId
    )

    update(
      s"""WITH RECURSIVE g (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM g WHERE n < $copies)
         |INSERT INTO asset (id, repository_id, owner_user_id, original_owner, checksum, media_type, media_subtype, mime_type,
         |                   width, height, area_size,
         |                   folder_id, filename, filename_sort, size_bytes, is_triaged, is_recycled, is_purged,
         |                   is_pipeline_processed, original_created_at, created_at)
         |SELECT $copyId, repository_id, owner_user_id, original_owner, $checksum, media_type, media_subtype, mime_type,
         |       width, height, area_size,
         |       ${folderId(s"g.n % $folders")}, filename, filename_sort, size_bytes, is_triaged, is_recycled, is_purged,
         |       is_pipeline_processed, original_created_at, $createdAt
         |  FROM asset CROSS JOIN g
         | WHERE asset.id = ?""".stripMargin,
      templateId
    )
  }
}
