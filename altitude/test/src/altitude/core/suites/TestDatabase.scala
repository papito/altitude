package altitude.core.suites

import altitude.core.Altitude
import altitude.core.Const as C

/** The test database of an app under test: wiped to nothing, or reset to the current schema with the Settings seeded */
object TestDatabase {

  /** Drops every table, index and trigger, so the database is as a fresh install finds it */
  def wipe(testApp: Altitude): Unit = testApp.dataSourceType match {
    case C.DbEngineName.SQLITE =>
      // sqlite-vector's table stays: it is made only when a connection opens, and an open one cannot register a column without it
      val sql =
        """
          PRAGMA writable_schema = 1;
          delete from sqlite_master where type in ('table', 'index', 'trigger') and tbl_name <> '_sqliteai_vector';
          PRAGMA writable_schema = 0;
          VACUUM;
          PRAGMA INTEGRITY_CHECK;
        """.stripMargin

      testApp.txManager.withConnection(readOnly = false) {
        conn =>
          // Autocommit, since VACUUM cannot run in a transaction
          conn.setAutoCommit(true)

          val stmt = conn.createStatement()
          try stmt.executeUpdate(sql)
          finally stmt.close()
      }

    case C.DbEngineName.POSTGRES =>
      testApp.txManager.withConnection(readOnly = false) {
        conn =>
          val stmt = conn.createStatement()
          try {
            stmt.executeUpdate("DROP SCHEMA IF EXISTS \"public\" CASCADE; CREATE SCHEMA \"public\";")
            conn.commit()
          } finally stmt.close()
      }
  }

  /** Wipes the database, creates the schema and reloads the Settings, so what follows sees the current schema and the seeds */
  def reset(testApp: Altitude): Unit = {
    wipe(testApp)
    testApp.migrationService.ensureSchema()
    testApp.settings.load()
  }
}
