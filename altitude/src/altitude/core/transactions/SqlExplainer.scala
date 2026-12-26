package altitude.core.transactions

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.Instant
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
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

/** The rules of the SQL explain log: which statements it explains, which of them are one query, and what an entry holds */
object SqlExplainer:

  /** A value bound to a placeholder, and how to bind it again to another statement */
  case class Bind(value: Any, replay: PreparedStatement => Unit)

  /** A stack frame, printed as `File.scala:line (method)` */
  case class Frame(className: String, file: String, line: Int, method: String):

    /** The method as written in the source (a lambda's frame can be `getTree$$anonfun$1`), if the frame names one */
    def sourceMethod: Option[String] =
      method.split('$').find(part => part.nonEmpty && part != "anonfun" && !part.forall(_.isDigit))

    override def toString: String = s"$file:$line (${sourceMethod.getOrElse(method)})"

  private val EXPLAINABLE: Regex = """(?i)^\s*(SELECT|WITH|INSERT|UPDATE|DELETE)\b""".r
  private val WRITING: Regex = """(?i)\b(INSERT|UPDATE|DELETE)\b""".r

  // A quoted string or identifier, with its doubled quotes
  private val QUOTED: Regex = """'(?:[^']|'')*'|"(?:[^"]|"")*"""".r
  private val PLACEHOLDER: Regex = """\?""".r

  /** The columns whose values the log never writes: a statement naming one shows each of its text values masked */
  private val SECRET_COLUMN: Regex = """(?i)\b(password_hash|signing_key)\b""".r

  private val MASKED = "'…'"
  private val PLACEHOLDER_LIST: Regex = """\(\s*\?(?:\s*,\s*\?)*\s*\)""".r
  // Digits that are not part of an identifier, a numbered parameter or another number
  private val NUMBER: Regex = """(?<![\w.$])\d+(?:\.\d+)?(?!\w)""".r

  private val APP_PACKAGE = "altitude."
  private val DAO_PACKAGE = "altitude.core.dao."
  // Where the explainer and its proxies are: never where a statement comes from
  private val OWN_PACKAGE = "altitude.core.transactions."

  /** Whether the statement is DML, going by its first keyword: housekeeping and DDL are not explained */
  def isExplainable(sql: String): Boolean = EXPLAINABLE.findPrefixOf(sql).isDefined

  /**
   * Whether the statement may write: a writing keyword appears anywhere in it. This errs toward "write" (a
   * `SELECT ... FOR UPDATE`, a data-modifying `WITH`), which is explained without being executed.
   */
  def isWrite(sql: String): Boolean = WRITING.findFirstIn(sql).isDefined

  /**
   * What makes two statements the same query: the SQL with whitespace collapsed, a list of placeholders reduced to one and
   * numeric literals replaced by a marker. Quoted strings are part of the shape as they are.
   */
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

  /**
   * The statement with each placeholder replaced by the literal of the value bound to it, by position. A question mark inside a
   * quoted string is not a placeholder, and a placeholder with no value stays one. A statement that names a secret column
   * (`password_hash`, `signing_key`) shows each text value as `'…'`, so the log never holds a password hash or the signing key.
   */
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

  /**
   * Where a statement comes from, innermost frame first: the innermost application frame and, when that is a DAO's, the nearest
   * non-DAO application frame above it, so a generic `BaseDao` statement is traced to its caller. A lambda frame naming no method
   * (`$anonfun$1`) borrows the method of the nearest frame of its class above it.
   */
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

  /** The statement without the indentation of the source it was written in, and without the blank lines around it */
  private def dedent(sql: String): String = sql.replaceFirst("^\\s*\\n", "").stripTrailing.stripIndent

  /** Applies `f` to the stretches of the statement outside quoted strings and identifiers, which are kept as they are */
  private def mapUnquoted(sql: String)(f: String => String): String =
    val result = new StringBuilder
    var end = 0
    for quoted <- QUOTED.findAllMatchIn(sql) do
      result ++= f(sql.substring(end, quoted.start)) ++= quoted.matched
      end = quoted.end
    (result ++= f(sql.substring(end))).toString

/**
 * The SQL explain log, a development aid: the first time a query of a new shape ([[SqlExplainer.shapeKey]]) is about to run, it
 * is explained on the connection it runs on, and an entry with the plan and the statement's origin is queued in memory until
 * [[entries]] is read.
 *
 * PostgreSQL explains a read with `ANALYZE`, which runs it one extra time, and a write without, so nothing is written twice.
 * SQLite's `EXPLAIN QUERY PLAN` runs nothing.
 */
class SqlExplainer(engine: String) extends AutoCloseable:
  import SqlExplainer.*

  final private val logger: Logger = LoggerFactory.getLogger(getClass)

  /** A query offered since the explainer was created or last told to forget, explained or not, by the number of its entry */
  private class Offered(val number: Int, val isWrite: Boolean):
    @volatile var lastRanAt: Instant = Instant.now

  private val offeredByShape = ConcurrentHashMap[String, Offered]()

  private val entryCount = AtomicInteger()

  // A None ends the log
  private val queue = LinkedBlockingQueue[Option[SqlDebugEntry]]()

  /** Removes and returns the entries as they are logged, blocking until the next one, and ends when the log is closed */
  def entries: Iterator[SqlDebugEntry] = Iterator.continually(queue.take()).takeWhile(_.isDefined).flatten

  def close(): Unit = queue.add(None): Unit

  /** Forgets the queries offered so far, so that the next run of each is explained. The numbering goes on. */
  def forget(): Unit = offeredByShape.clear()

  /** The numbers of the queries that ran last, latest first, each with its last run: of all, or of the writes or reads alone */
  def lastRuns(isWrite: Option[Boolean], since: Option[Instant], limit: Int): List[(Int, Instant)] =
    offeredByShape.values.asScala.toList
      .filter(query => isWrite.forall(_ == query.isWrite))
      // Read once, as a run on another thread may change it while the list is sorted
      .map(query => (query.number, query.lastRanAt))
      .filter((_, ranAt) => since.forall(!ranAt.isBefore(_)))
      .sortBy((_, ranAt) => ranAt)
      .reverse
      .take(limit)

  /**
   * Logs the statement if its shape is new, and otherwise only notes that it ran. Skips one on the log's own table or for a
   * request of the SQL Debug page. Explaining on `conn`, the statement's own connection, sees what the statement will: the
   * transaction's snapshot, uncommitted rows and settings. Never throws: a failed explain is logged in place of the plan.
   */
  def offer(conn: Connection, sql: String, binds: Map[Int, Bind]): Unit =
    if sql.contains(SqlDebugDao.TABLE) || RequestContext.isForSqlDebug.value then return

    var isNew = false
    // Admits a shape once, also when two threads meet it at the same time
    val query = offeredByShape.computeIfAbsent(
      shapeKey(sql),
      _ =>
        isNew = true
        Offered(entryCount.incrementAndGet(), isWrite(sql)))
    if !isNew then
      query.lastRanAt = Instant.now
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

  /** The stack of the calling thread, innermost frame first */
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

  /** The engine's query plan for the statement, with its values bound */
  private def explain(conn: Connection, sql: String, binds: Map[Int, Bind]): String =
    val lines = engine match
      case Const.DbEngineName.POSTGRES =>
        val options = if isWrite(sql) then "SETTINGS" else "ANALYZE, BUFFERS, SETTINGS"
        inSavepoint(conn)(rows(conn, s"EXPLAIN ($options) $sql", binds)(_.getString(1)))

      case Const.DbEngineName.SQLITE =>
        // A row names its parent, which comes before it; the top rows have parent 0
        val depths = mutable.Map(0 -> 0)
        rows(conn, s"EXPLAIN QUERY PLAN $sql", binds)(row => (row.getInt("id"), row.getInt("parent"), row.getString("detail")))
          .map {
            (id, parent, detail) =>
              val depth = depths.getOrElse(parent, 0)
              depths(id) = depth + 1
              "  " * depth + detail
          }

    lines.mkString("\n")

  /**
   * Runs `f` and takes back whatever it did to the transaction. An explain the engine refuses, or cancels at the time limit for
   * reads, would otherwise leave a PostgreSQL transaction aborted.
   */
  private def inSavepoint[A](conn: Connection)(f: => A): A =
    val savepoint = conn.setSavepoint()
    try f
    finally
      conn.rollback(savepoint)
      conn.releaseSavepoint(savepoint)

  /** The rows of a statement run with the recorded values bound to it */
  private def rows[A](conn: Connection, sql: String, binds: Map[Int, Bind])(read: ResultSet => A): List[A] =
    val statement = conn.prepareStatement(sql)
    try
      binds.values.foreach(_.replay(statement))
      val resultSet = statement.executeQuery()
      Iterator.continually(resultSet).takeWhile(_.next()).map(read).toList
    finally statement.close()
