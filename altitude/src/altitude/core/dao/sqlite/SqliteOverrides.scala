package altitude.core.dao.sqlite

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField
import scalasql.dialects.Dialect

import altitude.core.dao.jdbc.BaseDao
import altitude.core.dao.sql.dialects.AltitudeSqliteDialect
import altitude.core.dao.sql.search.SqliteSearchDialect
import altitude.core.models.SceneEmbedding

object SqliteOverrides:
  // SQLite compares these times as text, so one time must have one spelling: a `.0` or a trailing zero would make it another time
  val DATETIME_FORMATTER: DateTimeFormatter = new DateTimeFormatterBuilder()
    .appendPattern("uuuu-MM-dd HH:mm:ss")
    .optionalStart()
    .appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
    .optionalEnd()
    .toFormatter

  def vectorBytes(values: IArray[Float]): Array[Byte] =
    val buffer = ByteBuffer.allocate(values.length * java.lang.Float.BYTES).order(ByteOrder.LITTLE_ENDIAN)
    val floats = buffer.asFloatBuffer
    values.foreach(floats.put)
    buffer.array

  def floatsOf(bytes: Array[Byte]): IArray[Float] =
    val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer
    val values = new Array[Float](floats.remaining)
    floats.get(values)
    IArray.unsafeFromArray(values)

trait SqliteOverrides:
  this: BaseDao[?] =>

  override protected val dialect: Dialect = AltitudeSqliteDialect

  override protected def jsonFunc = "?"

  override protected def jsonText(column: String, key: String): String = s"json_extract($column, '$$.$key')"

  override protected def containsText(column: String): String = s"instr($column, ?) > 0"

  override protected def nativeBool(value: Boolean): Any =
    if value then 1 else 0

  override protected val vectorPlaceholder: String = "?"

  override protected def vectorBind(values: IArray[Float]): Any = SqliteOverrides.vectorBytes(values)

  override protected def getVectorField(value: AnyRef): Option[SceneEmbedding] = Option(value).map {
    case bytes: Array[Byte] => SceneEmbedding(SqliteOverrides.floatsOf(bytes))
    case other => throw IllegalArgumentException(s"Invalid type for vector field: $other")
  }

  override protected def nativeLocalDateTime(value: LocalDateTime): Any =
    value.format(SqliteOverrides.DATETIME_FORMATTER)

  override protected def nativeUtcTimestamp(value: OffsetDateTime): Any =
    value.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime.format(SqliteOverrides.DATETIME_FORMATTER)

  override protected def nativeLocalDate(value: LocalDate): Any = value.toString

  override protected def dayOf(column: String): String = SqliteSearchDialect.dayOf(column)

  // The seconds are copied as text because `strftime` rounds them to the millisecond
  override protected def plusMinutes(column: String): String =
    s"strftime('%Y-%m-%d %H:%M', substr($column, 1, 16), ? || ' minutes') || substr($column, 17)"

  override protected def getDateTimeField(value: Option[AnyRef]): Option[LocalDateTime] =
    if value.isEmpty || value.get == null then return None

    Some(LocalDateTime.parse(value.get.asInstanceOf[String], SqliteOverrides.DATETIME_FORMATTER))

  override protected def getBooleanField(value: AnyRef): Boolean = value match
    case b: java.lang.Boolean => b.booleanValue
    case i: java.lang.Integer if i.intValue == 0 || i.intValue == 1 => i.intValue == 1
    case other => throw IllegalArgumentException(s"Invalid value for a boolean field: $other")

  override protected def getNextVal(tableName: String): AnyRef =
    val sql = s"INSERT INTO $tableName DEFAULT VALUES RETURNING id"
    val res = executeAndGetOne(sql, List())
    res("id")

  override val forUpdate: String = ""

  override val forKeyShare: String = ""

  override val forNoKeyUpdate: String = ""

  override protected def advisoryLock(key: String): Unit = ()

  override protected def gatherStatistics(table: String): Unit = ()

  override protected val inIdSet: String = "IN (SELECT value FROM json_each(?))"

  override protected def idSet(ids: Set[String]): Any = ujson.write(ids)

  override protected def jsonRows(alias: String, columns: List[String], json: Set[String]): String = s"json_each(?) AS $alias"

  override protected def jsonRowColumn(alias: String, column: String): String = s"json_extract($alias.value, '$$.$column')"

  override protected def jsonRowInstant(alias: String, column: String): String = jsonRowColumn(alias, column)

  override protected def jsonRowDateTime(alias: String, column: String): String = jsonRowColumn(alias, column)

  override protected def newId: String =
    List(4, 2, 2, 2, 6).map(bytes => s"hex(randomblob($bytes))").mkString("lower(", " || '-' || ", ")")
