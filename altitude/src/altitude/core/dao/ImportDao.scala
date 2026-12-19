package altitude.core.dao

import java.time.OffsetDateTime

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Import
import altitude.core.models.ImportOutcome
import altitude.core.util.QueryResult

/**
 * Counters and closing are single statements that read the row as they change it, so files settling at once add up. A write of
 * more than one Import locks them in ID order first (**Lock order**); [[closeInterrupted]] runs before there is another writer.
 *
 * Scoped to the context repository, except [[lockDeliveredBy]], which serves an account's delete.
 */
trait ImportDao extends BaseDao[Import]:
  /** The first `shown` Imports and the total: in progress first, then closed, each newest first */
  def list(shown: Int): QueryResult[Import]

  /** One more pending file; 0 for an Import marked complete or not there */
  def addPending(importId: String): Int

  /** Moves one file from pending to `outcome`, closing an Import marked complete when it was the last pending one */
  def fileSettled(importId: String, outcome: ImportOutcome): Int

  /**
   * One more file, of `outcome` already, in one write of the row where [[addPending]] and then [[fileSettled]] would write it
   * twice; 0 for an Import marked complete or not there
   */
  def addSettled(importId: String, outcome: ImportOutcome): Int

  /** Also closes the Import when none of its files is pending */
  def markComplete(importId: String): Int

  /** Closes every Import still in progress, counting its pending files as failed; how many it closed */
  def closeInterrupted(): Int

  /**
   * Stores each folder's path, given by its ID, on the closed Imports whose destination it is, and clears the destination, so the
   * folder can be deleted and the Import history still says where the files went; how many it wrote. An Import in progress keeps
   * its destination: without one its remaining files would go to Triage.
   */
  def releaseDestinations(paths: Map[String, String]): Int

  /**
   * Locks the account's Imports, in every Library, in ID order, before its row is deleted: the key clears the account from each
   * (`ON DELETE SET NULL`) in an order of the database's own. The caller holds the account's row for its delete, so no Import of
   * it is opened meanwhile.
   */
  def lockDeliveredBy(accountId: String): Unit

  /** [[lockDeliveredBy]] for the Imports of a Watch folder about to be removed, whose row the caller holds for its delete */
  def lockOfWatchFolder(watchFolderId: String): Unit

  /** Watch folder ID to the imported and failed file counts of its Imports */
  def countsByWatchFolder(): Map[String, (Int, Int)]

  /** With their Import files; returns how many Imports */
  def deleteClosedBefore(cutoff: OffsetDateTime): Int
