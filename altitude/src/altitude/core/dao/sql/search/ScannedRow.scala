package altitude.core.dao.sql.search

import scalasql.Table

private[search] case class ScannedRow[T[_]](assetRowid: T[Long], distance: T[Double])

private[search] object ScannedRow extends Table[ScannedRow]:
  override def tableName: String = "scanned"
