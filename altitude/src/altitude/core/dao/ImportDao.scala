package altitude.core.dao

import java.time.OffsetDateTime

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Import
import altitude.core.models.ImportOutcome
import altitude.core.util.QueryResult

trait ImportDao extends BaseDao[Import]:
  def list(shown: Int): QueryResult[Import]

  def addPending(importId: String): Int

  /** The Import with the file counted, which this closed if it is not in progress. None if it does not exist */
  def fileSettled(importId: String, outcome: ImportOutcome): Option[Import]

  def addSettled(importId: String, outcome: ImportOutcome): Int

  /** The Import, which this closed if it is not in progress. None if it does not exist or was marked complete before */
  def markComplete(importId: String): Option[Import]

  /** The Imports that this closed */
  def closeInterrupted(): List[Import]

  def releaseDestinations(paths: Map[String, String]): Int

  def lockDeliveredBy(accountId: String): Unit

  def lockOfWatchFolder(watchFolderId: String): Unit

  /** The number of imported files, then of failed ones, by Watch folder ID */
  def countsByWatchFolder(): Map[String, (Int, Int)]

  def deleteClosedBefore(cutoff: OffsetDateTime): Int
