package altitude.core.dao.sql.search

import java.sql.JDBCType
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.ZoneOffset
import scalasql.Sc
import scalasql.core.Expr
import scalasql.core.SqlStr
import scalasql.core.SqlStr.SqlStringSyntax
import scalasql.core.TypeMapper
import scalasql.core.WithSqlExpr
import scalasql.dialects.Dialect
import scalasql.query.Select

import altitude.core.dao.sql.dialects.AltitudeSqliteDialect
import altitude.core.dao.sql.tables.AssetRow
import altitude.core.dao.sql.tables.SearchDocumentRow
import altitude.core.dao.sqlite.SqliteOverrides
import altitude.core.models.SceneModel
import altitude.core.util.DescribeRanking
import altitude.core.util.SearchGrouping
import altitude.core.util.SearchQuery
import altitude.core.util.SearchSort
import altitude.core.util.SearchTerm
import altitude.core.util.SortDirection
import altitude.core.util.SortValue

object SqliteSearchDialect extends SearchDialect:
  override val dialect: Dialect = AltitudeSqliteDialect

  import dialect.*

  override val dayWrapper: (String, String) = ("date(", ")")

  override def textMatch(document: SearchDocumentRow[Expr], term: SearchTerm): Expr[Boolean] =
    val ftsQuery = term.variants.map(_.mkString("\"", " ", "\"") + (if term.isPhrase then "" else " *")).mkString(" OR ")
    Expr[Boolean](implicit ctx => sql"id IN (SELECT rowid FROM search_document_fts WHERE search_document_fts MATCH $ftsQuery)")

  // Without the unary plus SQLite can choose an index on this term over the day index, and then has to sort every match
  override def secondarySort(column: Expr[?], sort: SearchSort, grouping: SearchGrouping): Expr[?] =
    if grouping.by.dateField.contains(sort.field) then column else Expr[Any](implicit ctx => sql"+$column")

  // SQLite indexes the set of a `NOT IN` once; for a `NOT EXISTS` it would scan the CTE, which has no index, for every asset
  override def excludes(assetId: Expr[String], relation: String): Expr[Boolean] =
    Expr[Boolean](implicit ctx => sql"($assetId NOT IN (SELECT asset_id FROM ${SqlStr.raw(relation)}))")

  override def standsForItself(primaryId: Expr[Option[String]], isFound: Expr[Boolean]): Expr[Boolean] =
    // SQLite looks for the primary as it reads each match; the NULL test avoids that for a match that names none
    primaryId.isEmpty || !isFound

  // SQLite reads all the assets with a pick for the page, for the total and for each day
  override def readsMatchesOnce(query: SearchQuery): Boolean = query.fieldValues.nonEmpty

  override def ranked(matching: Select[AssetRow[Expr], AssetRow[Sc]], ranking: DescribeRanking): RankedRows =
    val rowid = SearchQueries.assetColumn(matching, "rowid")
    val scannedAssets =
      matching.join(ScannedRow)((_, scanned) => Expr[Boolean](implicit ctx => sql"$rowid = ${scanned.assetRowid}"))
    val (asset, scanned) = WithSqlExpr.get(scannedAssets)
    val nearest = SearchQueries.sliced(
      this,
      scannedAssets
        .filter(_ => Expr[Boolean](implicit ctx => sql"${scanned.distance} <= ${ranking.maxDistance}"))
        .map(_ => (asset.id, scanned.distance)),
      sql"${scanned.distance}, ${asset.id}",
      SqlStr.raw(s" LIMIT ${ranking.limit}")
    )
    val vector = scalasql.Bytes(SqliteOverrides.vectorBytes(ranking.embedding.values))
    RankedRows(
      rows = nearest,
      // Without `MATERIALIZED` SQLite can make the scan the inner loop of the join, and read every embedding again for each asset
      sources = Seq(sql"""scanned (asset_rowid, distance) AS MATERIALIZED (
        SELECT rowid, distance FROM vector_full_scan('asset', '${SqlStr.raw(SceneModel.Siglip2.column)}', $vector))""")
    )

  override def pathKey(categorySort: Expr[?], locationSort: Expr[?]): Expr[String] =
    Expr[String](implicit ctx => sql"(COALESCE(hex($categorySort), '') || hex($locationSort))")

  override def nullsFirst(direction: SortDirection): Boolean = direction == SortDirection.ASC

  override protected def readsTimestampAs(field: String, value: SortValue): Boolean = value.isInstanceOf[SortValue.Text]

  override val sortValueMapper: TypeMapper[SortValue] = new TypeMapper[SortValue]:
    def jdbcType: JDBCType = JDBCType.OTHER

    def get(r: ResultSet, idx: Int): SortValue = r.getObject(idx) match
      case null => SortValue.Null
      case text: String => SortValue.Text(text)
      case real: java.lang.Double => SortValue.Real(real)
      case number: java.lang.Number => SortValue.Num(number.longValue)
      case bytes: Array[Byte] => SortValue.Bytes(bytes)
      case other => throw IllegalArgumentException(s"Unsupported sort value: $other")

    def put(r: PreparedStatement, idx: Int, v: SortValue): Unit = v match
      case SortValue.Text(text) => r.setString(idx, text)
      case SortValue.Num(number) => r.setLong(idx, number)
      case SortValue.Real(number) => r.setDouble(idx, number)
      case SortValue.Bytes(bytes) => r.setBytes(idx, bytes)
      case SortValue.LocalTimestamp(dateTime) => r.setString(idx, dateTime.format(SqliteOverrides.DATETIME_FORMATTER))
      case SortValue.UtcInstant(instant) =>
        r.setString(idx, instant.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime.format(SqliteOverrides.DATETIME_FORMATTER))
      case SortValue.Null => throw IllegalStateException("A null sort value is compared with IS NULL, never bound")
