package altitude.core.dao

import java.time.LocalDateTime
import java.time.OffsetDateTime

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.HistoryPosition
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.LibraryHistoryFilter

trait LibraryHistoryDao extends BaseDao[LibraryHistoryEntry]:
  override def add(entry: LibraryHistoryEntry): LibraryHistoryEntry

  def page(filter: LibraryHistoryFilter, before: Option[HistoryPosition], limit: Int): List[LibraryHistoryEntry]

  def through(filter: LibraryHistoryFilter, to: HistoryPosition): List[LibraryHistoryEntry]

  def undosOf(ids: Set[String]): List[LibraryHistoryEntry]

  /** The latest snapshot of each account, with the time of its last entry */
  def actors: List[(AccountSnapshot, LocalDateTime)]

  def prune(before: OffsetDateTime): Int
