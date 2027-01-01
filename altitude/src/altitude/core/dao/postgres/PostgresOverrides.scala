package altitude.core.dao.postgres

import java.sql.ResultSet
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import org.postgresql.util.PGobject
import scalasql.dialects.Dialect

import altitude.core.RequestContext
import altitude.core.dao.jdbc.BaseDao
import altitude.core.dao.sql.dialects.AltitudePostgresDialect
import altitude.core.dao.sql.search.PostgresSearchDialect
import altitude.core.models.SceneEmbedding

object PostgresOverrides:

  def vectorLiteral(values: Iterable[Float]): String = values.mkString("[", ",", "]")

  def floatsOf(literal: String): IArray[Float] =
    IArray.unsafeFromArray(literal.stripPrefix("[").stripSuffix("]").split(',').map(_.trim.toFloat))

trait PostgresOverrides:
  this: BaseDao[?] =>

  override protected val dialect: Dialect = AltitudePostgresDialect

  override protected def jsonFunc = "CAST(? as jsonb)"

  // `->>` gives text of the database's collation, and PostgreSQL uses an index only under the collation it was built with
  override protected def jsonText(column: String, key: String): String = s"(($column->>'$key') COLLATE \"C\")"

  override protected def containsText(column: String): String = s"strpos($column, ?) > 0"

  override protected def nativeBool(value: Boolean): Any = value

  override protected val vectorPlaceholder: String = "?::vector"

  override protected def vectorBind(values: IArray[Float]): Any = PostgresOverrides.vectorLiteral(values)

  override protected def getVectorField(value: AnyRef): Option[SceneEmbedding] = Option(value).map {
    case vector: PGobject => SceneEmbedding(PostgresOverrides.floatsOf(vector.getValue))
    case other => throw IllegalArgumentException(s"Invalid type for vector field: $other")
  }

  override protected def nativeLocalDateTime(value: LocalDateTime): Any = value

  override protected def nativeUtcTimestamp(value: OffsetDateTime): Any = value

  override protected def nativeLocalDate(value: LocalDate): Any = value

  override protected def dayOf(column: String): String = PostgresSearchDialect.dayOf(column)

  override protected def plusMinutes(column: String): String = s"$column + ? * INTERVAL '1 minute'"

  // By default pgJDBC returns `java.sql` types, instants in the JVM's zone, which shift a wall-clock time in a DST gap
  override protected def columnValue(rs: ResultSet, column: Int): AnyRef = rs.getMetaData.getColumnTypeName(column) match
    case "timestamp" => rs.getObject(column, classOf[LocalDateTime])
    case "timestamptz" => rs.getObject(column, classOf[OffsetDateTime])
    case "date" => rs.getObject(column, classOf[LocalDate])
    case _ => rs.getObject(column)

  override protected def getDateTimeField(value: Option[AnyRef]): Option[LocalDateTime] =
    if value.isEmpty || value.get == null then return None

    value.get match
      case dateTime: LocalDateTime => Some(dateTime)
      case instant: OffsetDateTime => Some(toLocalDateTime(instant))
      case other => throw IllegalArgumentException(s"Invalid type for date/time field: $other")

  override protected def getBooleanField(value: AnyRef): Boolean = value match
    case b: java.lang.Boolean => b.booleanValue
    case other => throw IllegalArgumentException(s"Invalid value for a boolean field: $other")

  override protected def getNextVal(tableName: String): AnyRef =
    val labelSql = f"SELECT nextval('$tableName')"
    val labelRes = executeAndGetOne(labelSql, List())
    labelRes("nextval")

  override val forUpdate: String = "FOR UPDATE"

  override val forKeyShare: String = "FOR KEY SHARE"

  override val forNoKeyUpdate: String = "FOR NO KEY UPDATE"

  override protected def advisoryLock(key: String): Unit =
    manyBySqlQuery("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", List(key)): Unit

  override protected def gatherStatistics(table: String): Unit = updateByBySql(s"ANALYZE $table", Nil): Unit

  override protected val inIdSet: String = "= ANY(?)"

  override protected def idSet(ids: Set[String]): Any =
    // With a `text[]` PostgreSQL casts the CHAR(36) column instead of the array, and cannot use the column's index
    RequestContext.getConn.createArrayOf("varchar", ids.toArray[AnyRef])

  override protected def jsonRows(alias: String, columns: List[String], json: Set[String]): String =
    val typed = columns.map(column => s"$column ${if json.contains(column) then "jsonb" else "text"}")
    s"jsonb_to_recordset(CAST(? AS jsonb)) AS $alias(${typed.mkString(", ")})"

  override protected def jsonRowColumn(alias: String, column: String): String = s"$alias.$column"

  override protected def jsonRowInstant(alias: String, column: String): String =
    s"CAST(${jsonRowColumn(alias, column)} AS TIMESTAMP WITH TIME ZONE)"

  override protected def jsonRowDateTime(alias: String, column: String): String =
    s"CAST(${jsonRowColumn(alias, column)} AS TIMESTAMP WITHOUT TIME ZONE)"

  override protected def newId: String = "CAST(gen_random_uuid() AS TEXT)"
