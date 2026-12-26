package altitude.core.dao

import java.time.OffsetDateTime

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Import
import altitude.core.models.ImportOutcome
import altitude.core.util.QueryResult

trait ImportDao extends BaseDao[Import]:
  def list(shown: Int): QueryResult[Import]

  def addPending(importId: String): Int

  def fileSettled(importId: String, outcome: ImportOutcome): Int

  def addSettled(importId: String, outcome: ImportOutcome): Int

  def markComplete(importId: String): Int

  def closeInterrupted(): Int

  def releaseDestinations(paths: Map[String, String]): Int

  def lockDeliveredBy(accountId: String): Unit

  def lockOfWatchFolder(watchFolderId: String): Unit

  /** The number of imported files, then of failed ones, by Watch folder ID */
  def countsByWatchFolder(): Map[String, (Int, Int)]

  def deleteClosedBefore(cutoff: OffsetDateTime): Int
