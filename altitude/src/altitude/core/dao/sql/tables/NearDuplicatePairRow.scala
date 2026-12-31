package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class NearDuplicatePairRow[T[_]](
    repositoryId: T[String],
    assetId: T[String],
    otherAssetId: T[String],
    score: T[Double],
    isDismissed: T[Boolean],
    createdAt: T[Option[OffsetDateTime]])

object NearDuplicatePairRow extends Table[NearDuplicatePairRow]:
  override def tableName: String = "near_duplicate_pair"
