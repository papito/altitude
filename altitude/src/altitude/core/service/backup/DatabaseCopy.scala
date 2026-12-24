package altitude.core.service.backup

import java.io.BufferedOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.sql.Connection
import java.sql.ResultSet
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.postgresql.PGConnection
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.Using

import altitude.core.Altitude
import altitude.core.Const

object DatabaseCopy:

  /** SQLite's one entry, the database file */
  val SQLITE_FILE = "altitude.db"

  /** PostgreSQL's first entry, the `all.sql` of the build that made the copy */
  val SCHEMA = "schema.sql"

  /**
   * What the name of a table's entry ends in. The entry's first line is the target of a `COPY`, the table and its columns; the
   * rest is the data, in `COPY`'s text format.
   */
  val TABLE_SUFFIX = ".copy"

  /** PostgreSQL's last entry, a statement for each sequence that has been used */
  val SEQUENCES = "sequences.sql"

  // The relations of the current schema, but for an extension's own
  private val IS_OURS =
    """c.relnamespace = current_schema()::regnamespace AND NOT EXISTS (
          SELECT 1 FROM pg_depend d WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'e')"""

  // `_core` never holds a row. Another parent table might, so none is left out for being one: a `COPY` of a parent does not
  // read the tables that inherit it.
  private val TABLES =
    s"""SELECT c.relname, format('%I (%s)', c.relname, string_agg(quote_ident(a.attname), ', ' ORDER BY a.attnum))
         FROM pg_class c JOIN pg_attribute a ON a.attrelid = c.oid
        WHERE $IS_OURS AND c.relkind = 'r' AND c.relname <> '_core'
          AND a.attnum > 0 AND NOT a.attisdropped AND a.attgenerated = ''
        GROUP BY c.relname
        ORDER BY c.relname"""

  private val SEQUENCE_VALUES =
    s"""SELECT format('SELECT setval(%L, %s);', quote_ident(c.relname), pg_sequence_last_value(s.seqrelid))
         FROM pg_sequence s JOIN pg_class c ON c.oid = s.seqrelid
        WHERE $IS_OURS
          AND pg_sequence_last_value(s.seqrelid) IS NOT NULL
        ORDER BY c.relname"""

/** Writes the whole database, as of one moment, as a zip whose entries are in the order a restore reads them */
class DatabaseCopy(app: Altitude):
  import DatabaseCopy.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  /**
   * Writes the zip to `out`, which stays open. The copy goes to staging first, a local disk, so that `out` never holds the
   * snapshot up however slow it is; SQLite needs a local disk too. `requireRoom` gets the most bytes that `out` will take, before
   * the first of them.
   *
   * `carryOn` is called between the steps, and fails to end the copy. A stop that first has it fail, and every write to `out`,
   * and then calls `TransactionManager.endSnapshots`, ends the copy wherever it is.
   */
  def write(out: OutputStream, requireRoom: Long => Unit = _ => (), carryOn: () => Unit = () => ()): Unit =
    val isPostgres = app.dataSourceType == Const.DbEngineName.POSTGRES
    StagedFile.lend(app) {
      staged =>
        app.txManager.withSnapshot {
          conn =>
            carryOn()
            // Asked first, as a copy that does not fit would fail only once the disk is full, which the server writes to as well.
            // On PostgreSQL it is an estimate, on the high side: the indexes are counted, and the copy is compressed.
            val databaseSize =
              if isPostgres then "SELECT pg_database_size(current_database())"
              else "SELECT page_count * page_size FROM pragma_page_count, pragma_page_size"
            Backup.requireSpace(rowsOf(conn, databaseSize)(_.getLong(1)).head, staged.path.getParent, "the Data directory")
            if isPostgres then
              Using.resource(ZipOutputStream(BufferedOutputStream(staged.newOutputStream())))(writePostgres(conn, _, carryOn))
            else
              Using.resource(conn.prepareStatement("VACUUM INTO ?")) {
                statement =>
                  statement.setString(1, staged.path.toString)
                  statement.execute()
              }: Unit
        }
        val size = Files.size(staged.path)
        logger.debug(s"Copied the database into a file of $size bytes")
        requireRoom(size)
        if isPostgres then staged.copyTo(out)
        else
          val zip = ZipOutputStream(out)
          zip.putNextEntry(ZipEntry(SQLITE_FILE))
          staged.copyTo(zip)
          zip.finish()
    }

  private def writePostgres(conn: Connection, zip: ZipOutputStream, carryOn: () => Unit): Unit =
    def entry[A](name: String)(content: => A): A =
      carryOn()
      zip.putNextEntry(ZipEntry(name))
      val written = content
      zip.closeEntry()
      written

    entry(SCHEMA)(zip.write(app.migrationService.schema.getBytes(UTF_8)))

    val copyApi = conn.unwrap(classOf[PGConnection]).getCopyAPI
    val rowCounts = rowsOf(conn, TABLES)(row => (row.getString(1), row.getString(2))).map {
      (table, target) =>
        entry(table + TABLE_SUFFIX) {
          zip.write(s"$target\n".getBytes(UTF_8))
          copyApi.copyOut(s"COPY $target TO STDOUT", zip)
        }
    }
    entry(SEQUENCES)(zip.write(rowsOf(conn, SEQUENCE_VALUES)(_.getString(1)).mkString("\n").getBytes(UTF_8)))
    logger.debug(s"Copied the database: ${rowCounts.size} tables, ${rowCounts.sum} rows")

  private def rowsOf[A](conn: Connection, sql: String)(read: ResultSet => A): List[A] =
    Using.resource(conn.createStatement()) {
      statement =>
        val rows = statement.executeQuery(sql)
        Iterator.continually(rows).takeWhile(_.next()).map(read).toList
    }
