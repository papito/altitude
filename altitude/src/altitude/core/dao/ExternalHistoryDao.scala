package altitude.core.dao

import java.time.LocalDateTime
import java.time.OffsetDateTime

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.ExternalHistoryEntry
import altitude.core.models.ExternalHistoryFile
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.ExternalHistoryReason
import altitude.core.models.ExternalHistorySearch
import altitude.core.models.HistoryPosition

trait ExternalHistoryDao extends BaseDao[ExternalHistoryEntry]:
  override def add(entry: ExternalHistoryEntry): ExternalHistoryEntry

  def addOf(
      externalFolderId: String,
      kind: ExternalHistoryKind,
      actor: Option[AccountSnapshot],
      reason: Option[ExternalHistoryReason],
      assets: Option[Int]): Option[String]

  /** Call it before the pause: it records only the folders that the pause is about to change, so afterwards it finds none */
  def addPausedFor(accountId: String, statusReason: String, actor: Option[AccountSnapshot], reason: ExternalHistoryReason): Int

  def addFiles(files: Seq[ExternalHistoryFile]): Unit

  def page(search: ExternalHistorySearch, before: Option[HistoryPosition], limit: Int): List[ExternalHistoryEntry]

  def through(search: ExternalHistorySearch, to: HistoryPosition): List[ExternalHistoryEntry]

  /** Each different snapshot of an account, with the time of its last entry. It reads every entry of the Library. */
  def actors: List[(AccountSnapshot, LocalDateTime)]

  def lastOf(externalFolderId: String, kind: ExternalHistoryKind): Option[String]

  def countsOf(entryIds: Set[String]): Map[String, Map[Option[String], Int]]

  def filesOf(entryId: String, after: Option[(String, String)], limit: Int): List[ExternalHistoryFile]

  def recoverableFilesOf(entryId: String): List[ExternalHistoryFile]

  def naming(assetIds: Set[String], besides: String): List[(ExternalHistoryFile, ExternalHistoryEntry)]

  def prune(before: OffsetDateTime): Int
