package altitude.core.service.backup

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.BatchUpdateException
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.collection.mutable
import scala.util.Using
import scala.util.control.NonFatal

import altitude.core.BackupException
import altitude.core.Const.DbEngineName.POSTGRES
import altitude.core.Const.DbEngineName.SQLITE
import altitude.core.dao.postgres.PostgresOverrides
import altitude.core.dao.sqlite.SqliteOverrides
import altitude.core.dao.sqlite.SqliteOverrides.DATETIME_FORMATTER
import altitude.core.models.SettingType
import altitude.core.service.migration.MigrationService
import altitude.core.transactions.TransactionManager.execute
import altitude.core.transactions.TransactionManager.rowsOf
import altitude.core.util.DateRange.ISO_DAY

object JsonCopy:

  /** The entry with the `all.sql` of an engine, a `Const.DbEngineName`. Those of both come first. */
  def schemaEntry(engine: String): String = s"schema/$engine.sql"

  /** What the name of a table's entry ends in. It has a JSON object on each line, which is a row with all of its columns. */
  val TABLE_SUFFIX = ".jsonl"

  /** The last entry: the last number that each sequence gave, or null if it gave none */
  val COUNTERS = "counters.json"

  // Few enough for the memory: a row of `asset` has two vectors and all metadata of the file
  private val ROWS_AT_ONCE = 200

  // Each column with its type, and whether SQLite numbers it by itself, as it does a key that is a single INTEGER
  private val COLUMNS = Map(
    POSTGRES ->
      s"""SELECT c.relname, a.attname, (SELECT typname FROM pg_type WHERE oid = a.atttypid), FALSE
            FROM ${DatabaseCopy.STORED_COLUMNS}
           ORDER BY c.relname, a.attnum""",
    SQLITE ->
      s"""SELECT t.name, c.name, lower(c.type),
                 c.pk = 1 AND lower(c.type) = 'integer' AND t.wr = 0
                   AND NOT EXISTS (SELECT 1 FROM pragma_table_info(t.name) WHERE pk = 2)
            FROM (SELECT name, wr FROM pragma_table_list
                   WHERE schema = 'main' AND type = 'table' AND ${MigrationService.IS_OURS_ON_SQLITE}) t
            JOIN pragma_table_xinfo(t.name) c
           WHERE c.hidden = 0
           ORDER BY t.name, c.cid"""
  )

  private val POSTGRES_COUNTERS =
    s"SELECT c.relname, pg_sequence_last_value(s.seqrelid) FROM ${DatabaseCopy.STORED_SEQUENCES} ORDER BY c.relname"

  /** How the values of a column are written in JSON and read back, by its type */
  private enum Form:
    case Flag, Whole, Fraction, Decimal, Text, PaddedText, Bytes, Instant, WallTime, TimeText, Day, Json, Vector

  private val FORMS = Map(
    POSTGRES -> Map(
      "bool" -> Form.Flag,
      "int4" -> Form.Whole,
      "int8" -> Form.Whole,
      "float8" -> Form.Fraction,
      "numeric" -> Form.Decimal,
      "text" -> Form.Text,
      "varchar" -> Form.Text,
      "bpchar" -> Form.PaddedText,
      "bytea" -> Form.Bytes,
      "timestamptz" -> Form.Instant,
      "timestamp" -> Form.WallTime,
      "date" -> Form.Day,
      "jsonb" -> Form.Json,
      "vector" -> Form.Vector
    ),
    // It stores a time, a day and a vector in the very form that they have in the JSON
    SQLITE -> Map(
      "boolean" -> Form.Flag,
      "tinyint" -> Form.Flag,
      "int" -> Form.Whole,
      "integer" -> Form.Whole,
      "bigint" -> Form.Whole,
      "real" -> Form.Fraction,
      "float" -> Form.Fraction,
      "decimal" -> Form.Decimal,
      "text" -> Form.Text,
      "char" -> Form.Text,
      "varchar" -> Form.Text,
      "date" -> Form.Day,
      "datetime" -> Form.TimeText,
      "blob" -> Form.Bytes
    )
  )

  final private case class Column(name: String, form: Form):

    /** The value at `at` as JSON */
    def toJson(rows: ResultSet, at: Int): String =
      def inBase64(bytes: Array[Byte]): String = quoted(Base64.getEncoder.encodeToString(bytes))
      def ofTime(time: LocalDateTime): String = quoted(time.format(DATETIME_FORMATTER))
      def parsed[T](expected: String)(parse: => T): T =
        try parse
        catch case _: DateTimeParseException => throw IllegalArgumentException(s"expected $expected")

      // SQLite stores any value in any column, and PostgreSQL some that SQLite cannot. What the load would refuse is refused here,
      // while the original server is still there.
      val json = form match
        case Form.Flag =>
          Option[Any](rows.getObject(at)).map {
            case true | 1 => "true"
            case false | 0 => "false"
            case _ => throw IllegalArgumentException("expected true or false")
          }
        case Form.Whole =>
          Option[Any](rows.getObject(at)).map {
            case number: (Int | Long) => number.toString
            case _ => throw IllegalArgumentException("expected a whole number")
          }
        case Form.Fraction | Form.Decimal =>
          Option(rows.getObject(at)).map {
            // JSON has no such number
            case number: java.lang.Double if number.isInfinite && form == Form.Fraction => quoted(number.toString)
            case number: java.lang.Double if number.isInfinite || number.isNaN =>
              throw IllegalArgumentException("expected a finite number")
            // PostgreSQL keeps the zeros at the end, and SQLite reads 0.00001 as 1.0E-5, which would load as 0.000010
            case number: java.lang.Number if form == Form.Decimal => SettingType.plain(BigDecimal(number.toString))
            case number: java.lang.Number => number.toString
            case _ => throw IllegalArgumentException("expected a number")
          }
        case Form.Text | Form.Json => Option(rows.getString(at)).map(quoted)
        // PostgreSQL fills a CHAR up with spaces that are no part of the value
        case Form.PaddedText => Option(rows.getString(at)).map(text => quoted(text.take(text.lastIndexWhere(_ != ' ') + 1)))
        case Form.Bytes => Option(rows.getBytes(at)).map(inBase64)
        case Form.Instant =>
          Option(rows.getObject(at, classOf[OffsetDateTime]))
            .map(time => ofTime(time.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime))
        case Form.WallTime => Option(rows.getObject(at, classOf[LocalDateTime])).map(ofTime)
        case Form.TimeText =>
          Option(rows.getString(at)).map {
            text => ofTime(parsed("a time such as 2026-12-24 03:00:00.1234")(LocalDateTime.parse(text, DATETIME_FORMATTER)))
          }
        case Form.Day =>
          Option(rows.getString(at)).map {
            text => quoted(parsed("a day such as 2026-12-24")(LocalDate.parse(text, ISO_DAY)).toString)
          }
        case Form.Vector =>
          Option(rows.getString(at)).map(literal => inBase64(SqliteOverrides.vectorBytes(PostgresOverrides.floatsOf(literal))))
      json.getOrElse("null")

    /** Binds a value that [[toJson]] wrote, less the quotes of a string */
    def bind(statement: PreparedStatement, at: Int, value: String): Unit =
      def bytes: Array[Byte] = Base64.getDecoder.decode(value)
      def time: LocalDateTime = LocalDateTime.parse(value, DATETIME_FORMATTER)

      form match
        case Form.Flag => statement.setBoolean(at, value.toBoolean)
        case Form.Whole => statement.setLong(at, value.toLong)
        case Form.Fraction =>
          val number = value.toDouble
          // PostgreSQL can hold it, and SQLite would store a NULL in its place
          if number.isNaN then throw IllegalArgumentException("not a number")
          statement.setDouble(at, number)
        case Form.Decimal => statement.setBigDecimal(at, java.math.BigDecimal(value))
        case Form.Text | Form.PaddedText | Form.TimeText => statement.setString(at, value)
        case Form.Bytes => statement.setBytes(at, bytes)
        case Form.Instant => statement.setObject(at, time.atOffset(ZoneOffset.UTC))
        case Form.WallTime => statement.setObject(at, time)
        // SQLite's driver stores its ISO text
        case Form.Day => statement.setObject(at, LocalDate.parse(value, ISO_DAY))
        // Untyped, so that PostgreSQL takes the text for the column's own type
        case Form.Json => statement.setObject(at, value, Types.OTHER)
        case Form.Vector =>
          statement.setObject(at, PostgresOverrides.vectorLiteral(SqliteOverrides.floatsOf(bytes)), Types.OTHER)

  final private case class Table(name: String, columns: List[Column]):
    val columnNames: String = columns.map(column => identifier(column.name)).mkString(", ")

  private def quoted(text: String): String = upickle.default.write(text)

  private def identifier(name: String): String = s"\"${name.replace("\"", "\"\"")}\""

/**
 * The JSON copy of a database, from which either engine can be loaded: the schema scripts of both, the rows of each table, and
 * the last numbers of the sequences, in a zip. `conn` is to a database of `engine`, a `Const.DbEngineName`.
 *
 * The tables and columns are those of the catalog, less what a database makes by itself: a generated column, a key that SQLite
 * numbers, and the tables of its full-text index. A table that has nothing but such a key is SQLite's stand-in for a sequence.
 */
class JsonCopy(conn: Connection, engine: String):
  import JsonCopy.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  private val (sequences, tables) =
    val columns = rowsOf(conn, COLUMNS(engine))(row => (row.getString(1), row.getString(2), row.getString(3), row.getBoolean(4)))
    val (numbered, others) = columns.groupBy(_._1).toList.sortBy(_._1).partition((_, columns) => columns.forall(_._4))
    (
      numbered.map(_._1),
      others.map {
        (table, columns) =>
          Table(table, columns.collect { case (_, column, typeName, false) => Column(column, formOf(table, column, typeName)) })
      })

  /** The table's own rows: a parent table on PostgreSQL would answer for the tables that inherit it too */
  private def ownRowsOf(table: Table): String =
    val only = if engine == POSTGRES then "ONLY " else ""
    s"$only${identifier(table.name)}"

  private def formOf(table: String, column: String, typeName: String): Form =
    FORMS(engine).getOrElse(
      typeName.takeWhile(_ != '('),
      throw BackupException(s"The JSON copy can’t include $table.$column: columns of type $typeName are not supported."))

  /**
   * Writes the entries of the zip. `schemaScript` answers the script of an engine. `carryOn` is called before each row, and fails
   * to end the copy.
   */
  def write(zip: ZipOutputStream, schemaScript: String => String, carryOn: () => Unit): Unit =
    val writer = OutputStreamWriter(zip, UTF_8)
    def entry(name: String)(content: => Unit): Unit =
      zip.putNextEntry(ZipEntry(name))
      content
      writer.flush()
      zip.closeEntry()

    for either <- List(POSTGRES, SQLITE) do entry(schemaEntry(either))(writer.write(schemaScript(either)))
    for table <- tables do entry(table.name + TABLE_SUFFIX)(writeRows(table, writer, carryOn))
    entry(COUNTERS) {
      writer.write(lastNumbers.map((name, last) => s"${quoted(name)}:${last.getOrElse("null")}").mkString("{", ",", "}"))
    }

  private def writeRows(table: Table, writer: OutputStreamWriter, carryOn: () => Unit): Unit =
    val keys = table.columns.map(column => quoted(column.name))
    Using.resource(conn.createStatement()) {
      statement =>
        // PostgreSQL's driver would read the whole table into memory otherwise
        statement.setFetchSize(ROWS_AT_ONCE)
        val rows = statement.executeQuery(s"SELECT ${table.columnNames} FROM ${ownRowsOf(table)}")
        while rows.next() do
          carryOn()
          val values = table.columns.zipWithIndex.map {
            (column, index) =>
              try column.toJson(rows, index + 1)
              catch
                // The value is at fault: a failure of the database is a SQLException
                case e: RuntimeException =>
                  throw BackupException(
                    s"The JSON copy can’t include a value in ${table.name}.${column.name}: ${e.getMessage}.",
                    Some(e))
          }
          writer.write(keys.zip(values).map((key, value) => s"$key:$value").mkString("{", ",", "}\n"))
    }

  /** The last number that each sequence gave, by its name */
  private def lastNumbers: List[(String, Option[Long])] =
    if engine == POSTGRES then
      rowsOf(conn, POSTGRES_COUNTERS)(row => (row.getString(1), Option(row.getObject(2)).map(_ => row.getLong(2))))
    else
      val used = rowsOf(conn, "SELECT name, seq FROM sqlite_sequence")(row => row.getString(1) -> row.getLong(2)).toMap
      sequences.map(name => name -> used.get(name))

  /**
   * Loads the rows and the numbers of the sequences into the tables, which must have their schema and no references that are
   * checked at once. `zip` is past the script of the schema. What does not fit is a [[BackupException]] that names the table.
   */
  def load(zip: ZipInputStream): Unit =
    val left = mutable.Map.from(tables.map(table => table.name + TABLE_SUFFIX -> table))
    Backup.entriesOf(zip).foreach {
      case name if name.endsWith(TABLE_SUFFIX) =>
        loading(name) {
          val table = left.remove(name).getOrElse(throw IllegalArgumentException("this server has no such table"))
          val rows = loadRows(table, zip)
          logger.debug(s"Loaded $name: $rows rows")
        }
      case COUNTERS =>
        loading(COUNTERS)(upickle.default.read[Map[String, String]](zip.readAllBytes()).foreach(setLastNumber))
      // The script of the other engine
      case _ => ()
    }
    left.keys.foreach(loading(_)(throw IllegalArgumentException("the file is missing")))

  private def loadRows(table: Table, zip: ZipInputStream): Int =
    val names = table.columns.map(_.name).toSet
    val marks = table.columns.map(_ => "?").mkString(", ")
    // The schema's script seeds some tables
    execute(conn, s"DELETE FROM ${ownRowsOf(table)}")
    Using.resource(conn.prepareStatement(s"INSERT INTO ${identifier(table.name)} (${table.columnNames}) VALUES ($marks)")) {
      statement =>
        val lines = BufferedReader(InputStreamReader(zip, UTF_8))
        Iterator
          .continually(lines.readLine())
          .takeWhile(_ != null)
          .grouped(ROWS_AT_ONCE)
          .map {
            rows =>
              rows.foreach {
                line =>
                  // As text, whatever the value is: a JSON number would else be read as a `Double`, which cannot hold every Long
                  val row = upickle.default.read[Map[String, String]](line)
                  if row.keySet != names then
                    val others = row.keySet.diff(names) ++ names.diff(row.keySet)
                    throw IllegalArgumentException(s"the columns don’t match this server’s table: ${others.mkString(", ")}")
                  for (column, index) <- table.columns.zipWithIndex do
                    try
                      Option(row(column.name))
                        .fold(statement.setNull(index + 1, Types.NULL))(column.bind(statement, index + 1, _))
                    catch
                      case e: RuntimeException =>
                        throw IllegalArgumentException(s"the value of ${column.name} can’t be read (${e.getMessage})", e)
                  statement.addBatch()
              }
              statement.executeBatch()
              rows.size
          }
          .sum
    }

  /** `last` is null for a sequence that gave no number */
  private def setLastNumber(name: String, last: String): Unit =
    if last != null then
      val number = last.toLong
      execute(
        conn,
        if engine == POSTGRES then s"SELECT setval('${identifier(name).replace("'", "''")}', $number)"
        else s"INSERT INTO ${identifier(name)} VALUES ($number)"
      )

  /** Does the part of the load that is of the entry, whose name is in the message of a failure */
  private def loading[A](entry: String)(work: => A): A =
    try work
    catch
      // The Backup's drive failed
      case e: BackupException => throw e
      case NonFatal(e) =>
        val failure = e match
          // Its own message is of the batch, and says less
          case batch: BatchUpdateException if batch.getCause != null => batch.getCause
          case _ => e
        val reason = Option(failure.getMessage).getOrElse(failure.toString)
        throw BackupException(s"Couldn’t load $entry from the JSON copy: $reason. The server is still empty.", Some(failure))
