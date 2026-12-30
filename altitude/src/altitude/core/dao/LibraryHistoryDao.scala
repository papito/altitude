package altitude.core.dao

import java.time.OffsetDateTime

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.LibraryHistoryEntry

trait LibraryHistoryDao extends BaseDao[LibraryHistoryEntry]:
  override def add(entry: LibraryHistoryEntry): LibraryHistoryEntry

  def prune(before: OffsetDateTime): Int
