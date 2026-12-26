package altitude.core.transactions

import java.io.File
import java.nio.file.Files
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.collection.mutable
import scala.jdk.CollectionConverters._
import scala.util.control.NonFatal
import scala.util.matching.Regex

import altitude.core.Const

object SqlExplainer:
  val FILE_NAME = "sql-debug.log"

  case class Bind(value: Any, replay: PreparedStatement => Unit)

  case class Frame(className: String, file: String, line: Int, method: String):

    def sourceMethod: Option[String] =
      method.split('$').find(part => part.nonEmpty && part != "anonfun" && !part.forall(_.isDigit))

    override def toString: String = s"$file:$line (${sourceMethod.getOrElse(method)})"

  private val EXPLAINABLE: Regex = """(?i)^\s*(SELECT|WITH|INSERT|UPDATE|DELETE)\b""".r
  private val WRITING: Regex = """(?i)\b(INSERT|UPDATE|DELETE)\b""".r

  private val QUOTED: Regex = """'(?:[^']|'')*'|"(?:[^"]|"")*"""".r
  private val PLACEHOLDER: Regex = """\?""".r

  private val SECRET_COLUMN: Regex = """(?i)\b(password_hash|signing_key)\b""".r

  private val MASKED = "'…'"
  private val PLACEHOLDER_LIST: Regex = """\(\s*\?(?:\s*,\s*\?)*\s*\)""".r
  private val NUMBER: Regex = """(?<![\w.$])\d+(?:\.\d+)?(?!\w)""".r

  private val APP_PACKAGE = "altitude."
  private val DAO_PACKAGE = "altitude.core.dao."
  private val OWN_PACKAGE = "altitude.core.transactions."

  private val ENTRY_RULE = "=" * 80
  private val SECTION_RULE = "-" * 80
  private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

  def isExplainable(sql: String): Boolean = EXPLAINABLE.findPrefixOf(sql).isDefined

  def isWrite(sql: String): Boolean = WRITING.findFirstIn(sql).isDefined

  def shapeKey(sql: String): String =
    mapUnquoted(sql) {
      unquoted =>
        val collapsed = PLACEHOLDER_LIST.replaceAllIn(unquoted.replaceAll("\\s+", " "), "(?)")
        NUMBER.replaceAllIn(collapsed, "N")
    }.trim

  def literal(value: Any): String = value match
    case null => "NULL"
    case v: (java.lang.Number | java.lang.Boolean) => v.toString
    case v: java.sql.Array => v.getArray.asInstanceOf[Array[?]].map(literal).mkString("ARRAY[", ", ", "]")
    case v => s"'${v.toString.replace("'", "''")}'"

  def runnable(sql: String, values: Map[Int, Any]): String =
    val namesSecret = SECRET_COLUMN.findFirstIn(sql).isDefined
    def shown(value: Any): String = value match
      case _: String if namesSecret => MASKED
      case other => literal(other)

    var index = 0
    mapUnquoted(sql) {
      PLACEHOLDER.replaceAllIn(
        _,
        _ =>
          index += 1
          values.get(index).fold("?")(value => Regex.quoteReplacement(shown(value))))
    }

  def origin(stack: Seq[Frame]): (Option[Frame], Option[Frame]) =
    val frames = stack.filter(frame => frame.className.startsWith(APP_PACKAGE) && !frame.className.startsWith(OWN_PACKAGE))

    def named(frame: Frame): Frame =
      if frame.sourceMethod.isDefined then frame
      else
        frames
          .dropWhile(_ ne frame)
          .find(above => above.className == frame.className && above.sourceMethod.isDefined)
          .fold(frame)(above => frame.copy(method = above.method))

    frames.headOption match
      case Some(origin) if origin.className.startsWith(DAO_PACKAGE) =>
        (Some(named(origin)), frames.find(!_.className.startsWith(DAO_PACKAGE)).map(named))
      case origin => (origin.map(named), None)

  def entry(
      number: Int,
      time: LocalTime,
      origin: Option[Frame],
      caller: Option[Frame],
      sql: String,
      values: Map[Int, Any],
      plan: String): String =
    val statement = dedent(sql)
    val runnableStatement = dedent(runnable(sql, values))

    List(
      Some(ENTRY_RULE),
      Some(s"#$number  ${if isWrite(sql) then "WRITE" else "READ"}  ${time.format(TIME_FORMAT)}"),
      origin.map(frame => s"Origin:      $frame"),
      caller.map(frame => s"Called from: $frame"),
      Some(SECTION_RULE),
      Some(statement),
      Option.when(runnableStatement != statement)(s"\nRunnable:\n$runnableStatement"),
      Some(SECTION_RULE),
      Some(plan)
    ).flatten.mkString("", "\n", "\n")

  private def dedent(sql: String): String = sql.replaceFirst("^\\s*\\n", "").stripTrailing.stripIndent

  private def mapUnquoted(sql: String)(f: String => String): String =
    val result = new StringBuilder
    var end = 0
    for quoted <- QUOTED.findAllMatchIn(sql) do
      result ++= f(sql.substring(end, quoted.start)) ++= quoted.matched
      end = quoted.end
    (result ++= f(sql.substring(end))).toString

class SqlExplainer(engine: String, file: File) extends AutoCloseable:
  import SqlExplainer.*

  final private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val seenShapes = ConcurrentHashMap.newKeySet[String]()

  private val writer = Files.newBufferedWriter(file.toPath)

  private var entryCount = 0

  def offer(conn: Connection, sql: String, binds: Map[Int, Bind]): Unit =
    if !seenShapes.add(shapeKey(sql)) then return

    try
      val (origin, caller) = SqlExplainer.origin(stack())
      val plan =
        try explain(conn, sql, binds)
        catch
          case NonFatal(ex) =>
            logger.debug(s"Could not explain [$sql]: ${ex.getMessage}")
            s"Could not explain: ${ex.getMessage}"

      val values = binds.view.mapValues(_.value).toMap
      append(number => entry(number, LocalTime.now, origin, caller, sql, values, plan))
    catch case NonFatal(ex) => logger.warn(s"Could not write to the SQL explain log: ${ex.getMessage}")

  def close(): Unit = synchronized(writer.close())

  private def stack(): Seq[Frame] =
    StackWalker.getInstance.walk {
      _.map(
        frame =>
          Frame(
            frame.getClassName,
            Option(frame.getFileName).getOrElse(frame.getClassName),
            frame.getLineNumber,
            frame.getMethodName)).toList.asScala.toList
    }

  private def explain(conn: Connection, sql: String, binds: Map[Int, Bind]): String =
    val lines = engine match
      case Const.DbEngineName.POSTGRES =>
        val options = if isWrite(sql) then "SETTINGS" else "ANALYZE, BUFFERS, SETTINGS"
        inSavepoint(conn)(rows(conn, s"EXPLAIN ($options) $sql", binds)(_.getString(1)))

      case Const.DbEngineName.SQLITE =>
        val depths = mutable.Map(0 -> 0)
        rows(conn, s"EXPLAIN QUERY PLAN $sql", binds)(row => (row.getInt("id"), row.getInt("parent"), row.getString("detail")))
          .map {
            (id, parent, detail) =>
              val depth = depths.getOrElse(parent, 0)
              depths(id) = depth + 1
              "  " * depth + detail
          }

    lines.mkString("\n")

  // A failed statement aborts the whole PostgreSQL transaction, so a refused explain would break the one it runs in.
  private def inSavepoint[A](conn: Connection)(f: => A): A =
    val savepoint = conn.setSavepoint()
    try f
    finally
      conn.rollback(savepoint)
      conn.releaseSavepoint(savepoint)

  private def rows[A](conn: Connection, sql: String, binds: Map[Int, Bind])(read: ResultSet => A): List[A] =
    val statement = conn.prepareStatement(sql)
    try
      binds.values.foreach(_.replay(statement))
      val resultSet = statement.executeQuery()
      Iterator.continually(resultSet).takeWhile(_.next()).map(read).toList
    finally statement.close()

  private def append(entry: Int => String): Unit = synchronized {
    entryCount += 1
    writer.write(entry(entryCount))
    writer.flush()
    logger.debug(s"Explained query #$entryCount")
  }
