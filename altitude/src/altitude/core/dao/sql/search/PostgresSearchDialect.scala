package altitude.core.dao.sql.search

import java.sql.JDBCType
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.LocalDateTime
import java.time.OffsetDateTime
import scalasql.Sc
import scalasql.core.Context
import scalasql.core.Expr
import scalasql.core.SqlStr
import scalasql.core.SqlStr.SqlStringSyntax
import scalasql.core.TypeMapper
import scalasql.dialects.Dialect
import scalasql.query.Select

import altitude.core.FieldConst
import altitude.core.dao.postgres.PostgresOverrides
import altitude.core.dao.sql.Db
import altitude.core.dao.sql.dialects.AltitudePostgresDialect
import altitude.core.dao.sql.tables.AssetRow
import altitude.core.dao.sql.tables.SearchDocumentRow
import altitude.core.models.SceneModel
import altitude.core.util.DescribeRanking
import altitude.core.util.SearchGrouping
import altitude.core.util.SearchQuery
import altitude.core.util.SearchSort
import altitude.core.util.SearchTerm
import altitude.core.util.SortDirection
import altitude.core.util.SortValue

object PostgresSearchDialect extends SearchDialect:
  override val dialect: Dialect = AltitudePostgresDialect

  import dialect.*

  override val dayWrapper: (String, String) = ("", "::date")

  override def textMatch(document: SearchDocumentRow[Expr], term: SearchTerm): Expr[Boolean] =
    val tsQuery = term.variants.map(_.mkString(" <-> ") + (if term.isPhrase then "" else ":*")).mkString(" | ")
    Expr[Boolean](implicit ctx => sql"tsv @@ to_tsquery('simple', $tsQuery)")

  override def secondarySort(column: Expr[?], sort: SearchSort, grouping: SearchGrouping): Expr[?] = column

  // PostgreSQL plans `NOT EXISTS` as a hash anti-join, but `NOT IN` over a subquery as a SubPlan probed for every asset
  override def excludes(assetId: Expr[String], relation: String): Expr[Boolean] =
    val cte = SqlStr.raw(relation)
    Expr[Boolean](implicit ctx => sql"(NOT EXISTS (SELECT 1 FROM $cte WHERE $cte.asset_id = $assetId))")

  // This holds for a NULL `primaryId` too. In an OR with a test for it, PostgreSQL plans no anti-join, and every page would run
  // the whole search a second time.
  override def standsForItself(primaryId: Expr[Option[String]], isFound: Expr[Boolean]): Expr[Boolean] = !isFound

  // With picks in one field, PostgreSQL can read the page in the order of the sort's index and stop the count at its cap
  override def readsMatchesOnce(query: SearchQuery): Boolean = query.fieldValues.size > 1

  override def ranked(matching: Select[AssetRow[Expr], AssetRow[Sc]], ranking: DescribeRanking): RankedRows =
    if ranking.throughIndex then rankedByIndex(matching, ranking) else rankedExactly(matching, ranking)

  private val HALF_PRECISION: SqlStr = SqlStr.raw(s"halfvec(${SceneModel.Siglip2.dimensions})")

  private def distances(
      matches: Select[AssetRow[Expr], AssetRow[Sc]],
      literal: String): Select[(Expr[String], Expr[Double]), (String, Double)] =
    val column = SearchQueries.assetColumn(matches, SceneModel.Siglip2.column)
    matches.map(asset => (asset.id, Expr[Double](implicit ctx => sql"$column <=> $literal::vector")))

  def rankedExactly(matching: Select[AssetRow[Expr], AssetRow[Sc]], ranking: DescribeRanking): RankedRows =
    val embedded = distances(SearchQueries.embedded(matching), PostgresOverrides.vectorLiteral(ranking.embedding.values))
    // `OFFSET 0` keeps PostgreSQL from flattening the inner select, which would compute each distance twice
    RankedRows(sql"""
      SELECT embedded.id, embedded.distance
        FROM (${Db.render(embedded, dialect).withCompleteQuery(false)} OFFSET 0) AS embedded (id, distance)
       WHERE embedded.distance <= ${ranking.maxDistance}
       ORDER BY embedded.distance, embedded.id
       LIMIT ${SqlStr.raw(ranking.limit.toString)}""")

  def rankedByIndex(matching: Select[AssetRow[Expr], AssetRow[Sc]], ranking: DescribeRanking): RankedRows =
    val literal = PostgresOverrides.vectorLiteral(ranking.embedding.values)
    val column = SearchQueries.assetColumn(matching, SceneModel.Siglip2.column)
    def byHalfPrecision(using Context): SqlStr = sql"$column::$HALF_PRECISION <=> $literal::$HALF_PRECISION"
    val nearest =
      SearchQueries.sliced(this, distances(matching, literal), byHalfPrecision, SqlStr.raw(s" LIMIT ${ranking.limit}"))
    // With the cutoff inside, a description with nothing near enough would make pgvector read on through the index in vain
    RankedRows(sql"""
      SELECT nearest.id, nearest.distance
        FROM ($nearest) AS nearest (id, distance)
       WHERE nearest.distance <= ${ranking.maxDistance}""")

  override def pathKey(categorySort: Expr[?], locationSort: Expr[?]): Expr[String] =
    // `encode` gives text of the database's collation, which need not order by the bytes
    Expr[String](
      implicit ctx => sql"""((COALESCE(encode($categorySort, 'hex'), '') || encode($locationSort, 'hex')) COLLATE "C")""")

  override def nullsFirst(direction: SortDirection): Boolean = direction == SortDirection.DESC

  override protected def readsTimestampAs(field: String, value: SortValue): Boolean = value match
    case SortValue.LocalTimestamp(_) => field == FieldConst.Asset.ORIGINAL_CREATED_AT
    case SortValue.UtcInstant(_) => field == FieldConst.CREATED_AT || field == FieldConst.UPDATED_AT
    case _ => false

  override val sortValueMapper: TypeMapper[SortValue] = new TypeMapper[SortValue]:
    def jdbcType: JDBCType = JDBCType.OTHER

    def get(r: ResultSet, idx: Int): SortValue =
      // By default pgJDBC returns `java.sql` types, instants in the JVM's zone, which shift a wall-clock time in a DST gap
      r.getMetaData.getColumnTypeName(idx) match
        case "timestamp" => wrap(r.getObject(idx, classOf[LocalDateTime]))(SortValue.LocalTimestamp.apply)
        case "timestamptz" => wrap(r.getObject(idx, classOf[OffsetDateTime]))(SortValue.UtcInstant.apply)
        case "bytea" => wrap(r.getBytes(idx))(SortValue.Bytes.apply)
        case _ =>
          r.getObject(idx) match
            case null => SortValue.Null
            case text: String => SortValue.Text(text)
            case real: java.lang.Double => SortValue.Real(real)
            case number: java.lang.Number => SortValue.Num(number.longValue)
            case other => throw IllegalArgumentException(s"Unsupported sort value: $other")

    def put(r: PreparedStatement, idx: Int, v: SortValue): Unit = v match
      case SortValue.Text(text) => r.setString(idx, text)
      case SortValue.Num(number) => r.setLong(idx, number)
      case SortValue.Real(number) => r.setDouble(idx, number)
      case SortValue.LocalTimestamp(dateTime) => r.setObject(idx, dateTime)
      case SortValue.UtcInstant(instant) => r.setObject(idx, instant)
      case SortValue.Bytes(bytes) => r.setBytes(idx, bytes)
      case SortValue.Null => throw IllegalStateException("A null sort value is compared with IS NULL, never bound")

    private def wrap[T](value: T)(f: T => SortValue): SortValue = if value == null then SortValue.Null else f(value)
