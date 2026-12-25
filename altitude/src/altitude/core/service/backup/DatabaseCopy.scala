package altitude.core.service.backup

import java.io.BufferedOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.postgresql.PGConnection
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.Using

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.service.migration.MigrationService.IS_OURS
import altitude.core.transactions.TransactionManager
import altitude.core.transactions.TransactionManager.rowsOf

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

  /**
   * The columns `a` of the PostgreSQL tables `c` that a copy has, as a `FROM` and its `WHERE`. `_core` never holds a row. Another
   * parent table might, so none is left out for being one: a `COPY` of a parent does not read the tables that inherit it.
   */
  private[backup] val STORED_COLUMNS =
    s"""pg_class c JOIN pg_attribute a ON a.attrelid = c.oid
        WHERE $IS_OURS AND c.relkind = 'r' AND c.relname <> '_core'
          AND a.attnum > 0 AND NOT a.attisdropped AND a.attgenerated = ''"""

  /** The PostgreSQL sequences `s`, each with its relation `c`, in the same form */
  private[backup] val STORED_SEQUENCES = s"pg_sequence s JOIN pg_class c ON c.oid = s.seqrelid WHERE $IS_OURS"

  private val TABLES =
    s"""SELECT c.relname, format('%I (%s)', c.relname, string_agg(quote_ident(a.attname), ', ' ORDER BY a.attnum))
         FROM $STORED_COLUMNS
        GROUP BY c.relname
        ORDER BY c.relname"""

  private val SEQUENCE_VALUES =
    s"""SELECT format('SELECT setval(%L, %s);', quote_ident(c.relname), pg_sequence_last_value(s.seqrelid))
         FROM $STORED_SEQUENCES
          AND pg_sequence_last_value(s.seqrelid) IS NOT NULL
        ORDER BY c.relname"""

  /**
   * Writes the database of a SQLite connection into `file`, which must not exist yet. The free space is checked first, as a copy
   * that does not fit would fill a disk that the server also writes to: there must be room for `copies` of this size. `work`
   * names the copy in the error.
   */
  private[service] def writeSqlite(conn: Connection, file: Path, work: String, copies: Int = 1): Unit =
    val size = rowsOf(conn, "SELECT page_count * page_size FROM pragma_page_count, pragma_page_size")(_.getLong(1)).head
    Backup.requireSpace(size * copies, file.getParent, "the Data directory", work)
    Using.resource(conn.prepareStatement("VACUUM INTO ?")) {
      statement =>
        statement.setString(1, file.toString)
        statement.execute()
    }: Unit

  /** What [[DatabaseCopy.staged]] lends. `size` is the most bytes that the streams will take, both together. */
  final class Staged private[DatabaseCopy] (
      val size: Long,
      val writeDatabase: OutputStream => Unit,
      val writeJsonCopy: Option[OutputStream => Unit])

/** Copies the whole database, as of one moment, into a zip whose entries are in the order a restore reads them */
class DatabaseCopy(app: Altitude):
  import DatabaseCopy.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  /**
   * Lends `f` the copy, with a JSON copy of the same moment if that is included. Both are in staging by then, a local disk, so
   * that a stream they are written to never holds the snapshot up however slow it is; SQLite needs a local disk too. The streams
   * stay open.
   *
   * `carryOn` is called between the steps, and fails to end the copy. A stop that first has it fail, and every write to a stream,
   * and then calls `TransactionManager.endSnapshots`, ends the copy wherever it is.
   */
  def staged[A](includesJsonCopy: Boolean, carryOn: () => Unit = () => ())(f: Staged => A): A =
    val isPostgres = app.dataSourceType == Const.DbEngineName.POSTGRES
    // The JSON copy is compressed, and so smaller than the database
    val copies = if includesJsonCopy then 2 else 1
    def zipTo(file: StagedFile)(write: ZipOutputStream => Unit): Unit =
      Using.resource(ZipOutputStream(BufferedOutputStream(file.newOutputStream())))(write)

    StagedFile.lend(app) {
      database =>
        StagedFile.lend(app) {
          json =>
            def writeJson(conn: Connection): Unit =
              zipTo(json)(JsonCopy(conn, app.dataSourceType).write(_, app.migrationService.schemaOf, carryOn))

            app.txManager.withSnapshot {
              conn =>
                carryOn()
                if isPostgres then
                  // An estimate, on the high side: the indexes are counted, and the copy is compressed
                  val size = rowsOf(conn, "SELECT pg_database_size(current_database())")(_.getLong(1)).head
                  Backup.requireSpace(size * copies, database.path.getParent, "the Data directory")
                  zipTo(database)(writePostgres(conn, _, carryOn))
                  if includesJsonCopy then writeJson(conn)
                else writeSqlite(conn, database.path, "The backup", copies)
            }
            // SQLite's snapshot ends with `VACUUM INTO`, so the rows are read from the file that it wrote
            if !isPostgres && includesJsonCopy then
              TransactionManager(Altitude.withSqliteFile(app.config, database.path), None, () => None).withSnapshot(writeJson)

            val (size, jsonSize) = (Files.size(database.path), if includesJsonCopy then Files.size(json.path) else 0L)
            logger.debug(s"Copied the database into a file of $size bytes, and as JSON into one of $jsonSize")
            def writeDatabase(out: OutputStream): Unit =
              if isPostgres then database.copyTo(out)
              else
                val zip = ZipOutputStream(out)
                zip.putNextEntry(ZipEntry(SQLITE_FILE))
                database.copyTo(zip)
                zip.finish()
            f(Staged(size + jsonSize, writeDatabase, Option.when(includesJsonCopy)(json.copyTo)))
        }
    }

  private def writePostgres(conn: Connection, zip: ZipOutputStream, carryOn: () => Unit): Unit =
    def entry[A](name: String)(content: => A): A =
      carryOn()
      zip.putNextEntry(ZipEntry(name))
      val written = content
      zip.closeEntry()
      written

    entry(SCHEMA)(zip.write(app.migrationService.schemaOf(Const.DbEngineName.POSTGRES).getBytes(UTF_8)))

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
