package altitude.core.service.filestore

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import software.amazon.awssdk.http.SdkHttpClient

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.Deadline
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters._
import scala.util.Failure
import scala.util.Try
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.ObjectStoreException
import altitude.core.ObjectStoreException.Reason
import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.models.HistoryAction
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.Repository
import altitude.core.models.Storage
import altitude.core.service.scan.ScanRounds

class FileStores(app: Altitude) extends AutoCloseable:
  private val logger: Logger = LoggerFactory.getLogger(classOf[FileStores])

  protected def schedule: ScanRounds.Schedule = ScanRounds.onActorSystem(app.actorSystem)(using app.actorSystem.executionContext)
  protected def now(): Deadline = Deadline.now

  protected def retryPause: FiniteDuration = 5.seconds

  protected def http(connections: Int): SdkHttpClient = ObjectStoreService.http(connections)

  val disk: FileSystemStoreService = FileSystemStoreService(app)

  private val connections =
    12 * Math.max(2, Runtime.getRuntime.availableProcessors) +
      (app.importParallelism + 1) * (1 + ObjectStoreService.REQUESTS_AT_ONCE) + Reachability.CHECKS_AT_ONCE

  private class OnObjectStore(store: ObjectStore):
    val reachability: Reachability = Reachability(store.name, id => files.requireMarker(id), tell, schedule, () => now())
    val files: ObjectStoreService = ObjectStoreService(app, store, http(connections), reachability)

  private val objectStores: Map[String, OnObjectStore] = app.objectStores.map((name, store) => name -> OnObjectStore(store))

  private val started: Deadline = now()

  private val listeners = CopyOnWriteArrayList[(String, StorageState) => Unit]()

  private given waits: ExecutionContext = ExecutionContext.fromExecutor(Executors.newVirtualThreadPerTaskExecutor())
  private val stopping = CountDownLatch(1)

  private val refused = ConcurrentHashMap.newKeySet[String]()

  def of(library: Repository): FileStoreService =
    if refused.contains(library.persistedId) then
      throw StorageException(s"Library [${library.persistedId}] has been deleted, so its files are no longer available")
    if isOnDisk(library) then disk else onObjectStore(library).files

  def stateOf(library: Repository): StorageState =
    if isOnDisk(library) then StorageState.Reachable
    else
      objectStoreOf(library) match
        case Some(on) => on.reachability.stateOf(library.persistedId)
        case None => StorageState.Unreachable(Reason.NotConfigured, started)

  def isReachable(library: Repository): Boolean = stateOf(library) == StorageState.Reachable

  def isReachableOnceChecked(library: Repository): Boolean =
    Try(requireStillReachable(library)).isSuccess && isReachable(library)

  def refuseUnreachable(library: Repository): Unit =
    stateOf(library).whyUnreachable.foreach {
      why => throw ObjectStoreException(why, s"Library [${library.persistedId}] is Unreachable: ${why.cause}")
    }

  def requireStillReachable(library: Repository): Unit =
    objectStoreOf(library).foreach(_.reachability.requireStillReachable(library.persistedId))

  def retrying[A](library: Repository)(work: => Future[A]): Future[A] =
    def attempt(firstFailure: Option[Deadline]): Future[A] =
      work.transformWith {
        case Failure(failure: ObjectStoreException) if !failure.reason.needsAdmin =>
          val failedAt = firstFailure.getOrElse(now())
          Future(isToTryAgain(library, failedAt + Reachability.WRITE_PATIENCE)).flatMap {
            case true =>
              logger.debug(s"Trying again what the Object store of Library [${library.persistedId}] failed: ${failure.msg}")
              attempt(Some(failedAt))
            case false => Future.failed(failure)
          }
        case done => Future.fromTry(done)
      }
    attempt(firstFailure = None)

  private def isToTryAgain(library: Repository, end: Deadline): Boolean =
    objectStoreOf(library).exists(_.reachability.awaitReachable(library.persistedId, end)) &&
      !stopping.await(retryPause.toMillis, TimeUnit.MILLISECONDS)

  def onChange(listener: (String, StorageState) => Unit): Unit = listeners.add(listener): Unit

  def prepare(library: Repository): Unit =
    if isOnDisk(library) then disk.prepare(library.persistedId) else onObjectStore(library).files.prepare(library.persistedId)

  def discard(library: Repository): Unit =
    if isOnDisk(library) then disk.discard(library.persistedId) else onObjectStore(library).files.discard(library.persistedId)

  def refuse(library: Repository): Unit = refused.add(library.persistedId): Unit

  def deleteAll(library: Repository): Unit =
    if isOnDisk(library) then disk.deleteAll(library.persistedId) else onObjectStore(library).files.deleteAll(library.persistedId)

  def takeOver(library: Repository): Unit =
    if !isOnDisk(library) then
      val (id, on) = (library.persistedId, onObjectStore(library))
      if on.files.takeOver(id) then
        RequestContext.repository.withValue(Some(library)) {
          app.service.libraryHistory.record(LibraryHistoryEntry(action = HistoryAction.FilesTakenOver))
        }
      on.reachability.checkAgain(id)

  def start(): Unit =
    for library <- app.service.repository.getAll do
      stateOf(library) match
        case StorageState.Unreachable(Reason.NotConfigured, _) => logger.warn(notConfigured(library).msg)
        case _ => ()

  def stopChecks(): Unit =
    stopping.countDown()
    objectStores.values.foreach(_.reachability.stop())

  override def close(): Unit =
    stopChecks()
    objectStores.values.foreach(_.files.close())

  private def isOnDisk(library: Repository): Boolean = library.storage.contains(Storage.ThisServer)

  private def objectStoreOf(library: Repository): Option[OnObjectStore] =
    library.storage.flatMap(storage => objectStores.get(storage.name))

  private def onObjectStore(library: Repository): OnObjectStore =
    objectStoreOf(library).getOrElse(throw notConfigured(library))

  private def notConfigured(library: Repository): ObjectStoreException =
    ObjectStoreException(
      Reason.NotConfigured,
      s"Library [${library.persistedId}] keeps its files on an Object store that is not in the config file: " +
        s"[${library.fileStoreType}] ${library.fileStoreConfig}"
    )

  private def tell(libraryId: String, state: StorageState): Unit =
    listeners.asScala.foreach {
      listener =>
        try listener(libraryId, state)
        catch case NonFatal(e) => logger.warn(s"A listener failed on Library [$libraryId] becoming $state", e)
    }
