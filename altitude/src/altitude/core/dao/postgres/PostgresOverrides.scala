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

  /** Floats as a pgvector literal ("[0.1,0.2,...]"), bound with `?::vector` or `?::halfvec`; also how a `vector` column reads back */
  def vectorLiteral(values: Iterable[Float]): String = values.mkString("[", ",", "]")

  /** The floats of a pgvector literal */
  def floatsOf(literal: String): IArray[Float] =
    IArray.unsafeFromArray(literal.stripPrefix("[").stripSuffix("]").split(',').map(_.trim.toFloat))

trait PostgresOverrides:
  this: BaseDao[?] =>

  override protected val dialect: Dialect = AltitudePostgresDialect

  override protected def jsonFunc = "CAST(? as jsonb)"

  // Under the index's collation: a JSON key's text is of the database's collation, which no index of the schema compares by
  override protected def jsonText(column: String, key: String): String = s"(($column->>'$key') COLLATE \"C\")"

  override protected def nativeBool(value: Boolean): Any = value

  override protected val vectorPlaceholder: String = "?::vector"

  // Bound as text and cast by the placeholder
  override protected def vectorBind(values: IArray[Float]): Any = PostgresOverrides.vectorLiteral(values)

  // pgJDBC hands a `vector` column out as a PGobject whose value is the literal `vectorLiteral` writes
  override protected def getVectorField(value: AnyRef): Option[SceneEmbedding] = Option(value).map {
    case vector: PGobject => SceneEmbedding(PostgresOverrides.floatsOf(vector.getValue))
    case other => throw IllegalArgumentException(s"Invalid type for vector field: $other")
  }

  override protected def nativeLocalDateTime(value: LocalDateTime): Any = value

  override protected def nativeUtcTimestamp(value: OffsetDateTime): Any = value

  override protected def nativeLocalDate(value: LocalDate): Any = value

  override protected def dayOf(column: String): String = PostgresSearchDialect.dayOf(column)

  override protected def plusMinutes(column: String): String = s"$column + ? * INTERVAL '1 minute'"

  /**
   * pgJDBC hands temporal columns out as java.sql types by default, which represent instants in the JVM zone: a wall-clock
   * `timestamp` inside the server's DST gap would come back shifted. Read them as the java.time types that carry exactly what the
   * column stores instead.
   */
  override protected def columnValue(rs: ResultSet, column: Int): AnyRef = rs.getMetaData.getColumnTypeName(column) match
    case "timestamp" => rs.getObject(column, classOf[LocalDateTime])
    case "timestamptz" => rs.getObject(column, classOf[OffsetDateTime])
    case "date" => rs.getObject(column, classOf[LocalDate])
    case _ => rs.getObject(column)

  // A wall-clock `timestamp` is returned as-is; an instant (`timestamptz`) as its UTC wall clock, as `toLocalDateTime` gives it
  override protected def getDateTimeField(value: Option[AnyRef]): Option[LocalDateTime] =
    if value.isEmpty || value.get == null then return None

    value.get match
      case dateTime: LocalDateTime => Some(dateTime)
      case instant: OffsetDateTime => Some(toLocalDateTime(instant))
      case other => throw IllegalArgumentException(s"Invalid type for date/time field: $other")

  // A hand-written read's flag (`makeModel`): anything but a boolean fails the read, a NULL included, which `asInstanceOf` would
  // read as false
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

  // varchar[] rather than text[]: against a CHAR(36) column it is the array that is cast, and the column's index is used
  override protected def idSet(ids: Set[String]): Any =
    RequestContext.getConn.createArrayOf("varchar", ids.toArray[AnyRef])

  override protected def jsonRows(alias: String, columns: List[String], json: Set[String]): String =
    val typed = columns.map(column => s"$column ${if json.contains(column) then "jsonb" else "text"}")
    s"jsonb_to_recordset(CAST(? AS jsonb)) AS $alias(${typed.mkString(", ")})"

  override protected def jsonRowColumn(alias: String, column: String): String = s"$alias.$column"

  override protected def jsonRowInstant(alias: String, column: String): String =
    s"CAST(${jsonRowColumn(alias, column)} AS TIMESTAMP WITH TIME ZONE)"

  override protected def newId: String = "CAST(gen_random_uuid() AS TEXT)"
