package altitude.core.transactions

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.collection.mutable
import scala.jdk.CollectionConverters._
import scala.util.control.NonFatal
import scala.util.matching.Regex

import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.dao.SqlDebugDao
import altitude.core.models.SqlDebugEntry

object SqlExplainer:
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
      explainedAt: LocalDateTime,
      origin: Option[Frame],
      caller: Option[Frame],
      sql: String,
      values: Map[Int, Any],
      plan: String): SqlDebugEntry =
    val statement = dedent(sql)
    SqlDebugEntry(
      number,
      explainedAt,
      origin.map(_.toString),
      caller.map(_.toString),
      statement,
      Some(dedent(runnable(sql, values))).filter(_ != statement),
      plan)

  private def dedent(sql: String): String = sql.replaceFirst("^\\s*\\n", "").stripTrailing.stripIndent

  private def mapUnquoted(sql: String)(f: String => String): String =
    val result = new StringBuilder
    var end = 0
    for quoted <- QUOTED.findAllMatchIn(sql) do
      result ++= f(sql.substring(end, quoted.start)) ++= quoted.matched
      end = quoted.end
    (result ++= f(sql.substring(end))).toString

class SqlExplainer(engine: String, clock: Clock = Clock.systemUTC) extends AutoCloseable:
  import SqlExplainer.*

  final private val logger: Logger = LoggerFactory.getLogger(getClass)

  private class Offered(val number: Int, val isWrite: Boolean):
    @volatile var lastRun: (Long, Instant) = nextRun()

  private val offeredByShape = ConcurrentHashMap[String, Offered]()

  private val entryCount = AtomicInteger()

  // Orders the runs: a system clock, as on Windows, can give two of them the same instant
  private val runCount = AtomicLong()

  private def nextRun(): (Long, Instant) = (runCount.incrementAndGet(), clock.instant)

  private val queue = LinkedBlockingQueue[Option[SqlDebugEntry]]()

  def entries: Iterator[SqlDebugEntry] = Iterator.continually(queue.take()).takeWhile(_.isDefined).flatten

  def close(): Unit = queue.add(None): Unit

  def forget(): Unit = offeredByShape.clear()

  def lastRuns(isWrite: Option[Boolean], since: Option[Instant], limit: Int): List[(Int, Instant)] =
    offeredByShape.values.asScala.toList
      .filter(query => isWrite.forall(_ == query.isWrite))
      // Read once, as a run on another thread may change it while the list is sorted
      .map(query => (query.number, query.lastRun))
      .filter { case (_, (_, ranAt)) => since.forall(!ranAt.isBefore(_)) }
      .sortBy { case (_, (run, _)) => -run }
      .take(limit)
      .map { case (number, (_, ranAt)) => (number, ranAt) }

  def offer(conn: Connection, sql: String, binds: Map[Int, Bind]): Unit =
    if sql.contains(SqlDebugDao.TABLE) || RequestContext.isForSqlDebug.value then return

    var isNew = false
    val query = offeredByShape.computeIfAbsent(
      shapeKey(sql),
      _ =>
        isNew = true
        Offered(entryCount.incrementAndGet(), isWrite(sql)))
    if !isNew then
      query.lastRun = nextRun()
      return

    try
      val (origin, caller) = SqlExplainer.origin(stack())
      val plan =
        try explain(conn, sql, binds)
        catch
          case NonFatal(ex) =>
            logger.debug(s"Could not explain [$sql]: ${ex.getMessage}")
            s"Could not explain: ${ex.getMessage}"

      val values = binds.view.mapValues(_.value).toMap
      queue.add(Some(entry(query.number, LocalDateTime.now, origin, caller, sql, values, plan)))
      logger.debug(s"Explained query #${query.number}")
    catch case NonFatal(ex) => logger.warn(s"Could not add to the SQL explain log: ${ex.getMessage}")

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
