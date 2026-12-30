package altitude.core.service

import altitude.core.RequestContext
import altitude.core.ThreadVariable
import altitude.core.dao.LibraryHistoryDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.HistoryDetail
import altitude.core.models.LibraryHistoryEntry
import altitude.core.transactions.TransactionManager

class LibraryHistoryService(
    txManager: TransactionManager,
    settings: SettingsService,
    dao: LibraryHistoryDao,
    repositoryService: RepositoryService):
  private val isRecording = new ThreadVariable(false)

  def recording[A](describe: A => Option[LibraryHistoryEntry])(change: => A): A =
    if isRecording.value then change
    else
      txManager.withTransaction {
        val result = isRecording.withValue(true)(change)
        describe(result).foreach(write)
        result
      }

  def prune(): Unit =
    repositoryService.pruneHistoryOrLog("Library history", settings.server.libraryHistoryDays)(dao.prune)

  private def write(entry: LibraryHistoryEntry): Unit =
    val stored = dao.add(
      entry.copy(
        actor = Some(AccountSnapshot.of(RequestContext.getAccount)),
        detail = entry.detail.copy(files = entry.detail.files.take(HistoryDetail.MAX_FILES))))
    txManager.afterCommit {
      RequestContext.libraryHistoryEntryId.value = stored.id
    }
