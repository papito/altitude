package altitude.core.service

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.apache.pekko.actor.typed.ActorSystem
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec
import scala.concurrent.duration.DurationInt
import scala.util.control.NonFatal

import altitude.core.RequestContext
import altitude.core.dao.AssetDao
import altitude.core.dao.RepositoryDao
import altitude.core.dao.WatchFolderDao
import altitude.core.models.Repository
import altitude.core.service.filestore.FileStores
import altitude.core.transactions.TransactionManager
import altitude.core.util.DaemonThreads

object LibraryRemovalService:
  private val ASSETS_AT_ONCE = 500
  private val RETRY_AFTER = 10.minutes
  private val STOP_SECONDS = 5L

class LibraryRemovalService(
    txManager: TransactionManager,
    dao: RepositoryDao,
    assetDao: AssetDao,
    watchFolderDao: WatchFolderDao,
    fileStores: FileStores,
    purgePipeline: PurgePipelineService,
    actorSystem: ActorSystem[?]):
  import LibraryRemovalService.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val removing = ConcurrentHashMap.newKeySet[String]()
  private val worker = Executors.newSingleThreadExecutor(DaemonThreads.named("library-removal"))

  def resume(): Unit = txManager.asReadOnly(dao.getDeleted).foreach(begin)

  def begin(library: Repository): Unit =
    if !worker.isShutdown && removing.add(library.persistedId) then
      RequestContext.repository.withValue(Some(library)) {
        // Not in the transaction of the delete: an import can hold these rows and the Library's in either order, and deadlock
        try txManager.withTransactionWithin(RepositoryService.WRITE_LIMIT)(watchFolderDao.freePaths()): Unit
        catch
          case NonFatal(e) =>
            logger.warn(
              "Could not free the deleted Library’s Watch folder paths. They stay reserved until its removal finishes",
              e)
        purgePipeline.onceReleased(worker.execute(() => removeOrRetry(library)))
      }

  private def removeOrRetry(library: Repository): Unit =
    val id = library.persistedId
    try RequestContext.repository.withValue(Some(library))(remove(library))
    catch
      case _: Exception if worker.isShutdown =>
        logger.info(s"Removal of the deleted Library [$id] was interrupted. It will resume at the next start")
      case e: Exception =>
        logger.error(s"Could not finish removing the deleted Library [$id]. Will retry in $RETRY_AFTER, or at the next start", e)
        actorSystem.scheduler.scheduleOnce(RETRY_AFTER, () => begin(library))(actorSystem.executionContext): Unit
    finally removing.remove(id): Unit

  private def remove(library: Repository): Unit =
    val id = library.persistedId
    logger.info(s"Removing the files and records of the deleted Library [$id]")
    fileStores.deleteAll(library)
    // A primary cannot go before the assets that name it
    deleteAssets(hiddenInStacks = true)
    deleteAssets(hiddenInStacks = false)
    // Work that was under way when the Library was deleted may have stored files since
    fileStores.deleteAll(library)
    txManager.withTransaction(dao.deleteById(id)): Unit
    fileStores.discard(library)
    logger.info(s"The deleted Library [$id] is removed")

  @tailrec private def deleteAssets(hiddenInStacks: Boolean, after: String = ""): Unit =
    if worker.isShutdown then throw InterruptedException("The server is stopping")
    txManager.withTransaction(assetDao.deleteNext(after, ASSETS_AT_ONCE, hiddenInStacks)) match
      case Some(last) => deleteAssets(hiddenInStacks, last)
      case None => ()

  def shutdown(): Unit =
    worker.shutdownNow()
    if !worker.awaitTermination(STOP_SECONDS, TimeUnit.SECONDS) then
      logger.info("A deleted Library is still being removed. Removal will resume at the next start")
