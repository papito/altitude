package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.ImportFile
import altitude.core.models.ImportOutcome

trait ImportFileDao extends BaseDao[ImportFile]:
  def ofImport(importId: String, outcome: Option[ImportOutcome], limit: Int): List[ImportFile]

  def havingReason(importIds: Set[String], outcome: ImportOutcome, reason: String): Set[String]

  def settle(fileId: String, outcome: ImportOutcome, reason: Option[String], assetId: Option[String]): Int

  def failPending(reason: String): Int
