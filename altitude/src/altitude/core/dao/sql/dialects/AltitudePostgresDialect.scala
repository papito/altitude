package altitude.core.dao.sql.dialects

import java.sql.JDBCType
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.OffsetDateTime
import scalasql.core.TypeMapper
import scalasql.dialects.PostgresDialect

object AltitudePostgresDialect extends PostgresDialect:

  implicit override def OffsetDateTimeType: TypeMapper[OffsetDateTime] = offsetDateTimeType

  private val offsetDateTimeType: TypeMapper[OffsetDateTime] = new TypeMapper[OffsetDateTime]:
    def jdbcType: JDBCType = JDBCType.TIMESTAMP_WITH_TIMEZONE
    override def castTypeString: String = "TIMESTAMP WITH TIME ZONE"

    def get(r: ResultSet, idx: Int): OffsetDateTime = r.getObject(idx, classOf[OffsetDateTime])

    def put(r: PreparedStatement, idx: Int, v: OffsetDateTime): Unit = r.setObject(idx, v)
