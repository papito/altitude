package altitude.core.service.filestore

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
import scala.util.control.NonFatal

import altitude.core.{ Const => C }
import altitude.core.Altitude
import altitude.core.FieldConst
import altitude.core.ObjectStoreException
import altitude.core.ObjectStoreException.Reason
import altitude.core.models.Repository
import altitude.core.service.scan.ScanRounds

/**
 * The store on the server's disk, and one for each Object store of the config with the state of each Library on it
 * ([[Reachability]]). A Library on This server has no state: it is always Reachable.
 */
class FileStores(app: Altitude) extends AutoCloseable:
  private val logger: Logger = LoggerFactory.getLogger(classOf[FileStores])

  /** What puts the next check of an Unreachable Library off, and the time it goes by, for a test to have its own */
  protected def schedule: ScanRounds.Schedule = ScanRounds.onActorSystem(app.actorSystem)(using app.actorSystem.executionContext)
  protected def now(): Deadline = Deadline.now

  /** Between two tries of what an Object store that answers has failed, as one that asks for fewer requests */
  protected def retryPause: FiniteDuration = 5.seconds

  protected def http(connections: Int): SdkHttpClient = ObjectStoreService.http(connections)

  private val disk = FileSystemStoreService(app)

  // Each thread uses one connection at a time: Undertow's request threads, 8 a core, then the import's threads with those that
  // store Face images for an import and a refresh, the checks, and 4 a core for purges, Edit renders, scans and after-commit
  // actions
  private val connections =
    12 * Math.max(2, Runtime.getRuntime.availableProcessors) + app.importParallelism + 2 * ObjectStoreService.FACE_IMAGE_WRITERS +
      Reachability.CHECKS_AT_ONCE

  private class OnObjectStore(store: ObjectStore):
    val reachability: Reachability = Reachability(store.name, id => files.requireMarker(id), tell, schedule, () => now())
    val files: ObjectStoreService = ObjectStoreService(app, store, http(connections), reachability)

  private val objectStores: Map[String, OnObjectStore] = app.objectStores.map((name, store) => name -> OnObjectStore(store))

  private val started: Deadline = now()

  private val listeners = CopyOnWriteArrayList[(String, StorageState) => Unit]()

  /** For the waits between the tries of [[retrying]]: a virtual thread for each, as many files may wait at once */
  private given waits: ExecutionContext = ExecutionContext.fromExecutor(Executors.newVirtualThreadPerTaskExecutor())
  private val stopping = CountDownLatch(1)

  /** The store that has the Library's files. An `ObjectStoreException`, and never another store, when its Storage names none. */
  def of(library: Repository): FileStoreService =
    if isOnDisk(library) then disk else onObjectStore(library)

  /** The first question about a Library on an Object store has it checked, in the background */
  def stateOf(library: Repository): StorageState =
    if isOnDisk(library) then StorageState.Reachable
    else
      objectStoreOf(library) match
        case Some(on) => on.reachability.stateOf(library.persistedId)
        case None => StorageState.Unreachable(Reason.NotConfigured, started)

  def isReachable(library: Repository): Boolean = stateOf(library) == StorageState.Reachable

  /**
   * Runs work that stores files of the Library, and runs it again from its start where the Object store fails it, for as long as
   * [[Reachability.awaitReachable]] has it, up to [[Reachability.WRITE_PATIENCE]] from the first failure on. The work's own
   * threads are free between the tries, for the work of other Libraries. Any other failure is the answer at once.
   */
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

  /**
   * Calls the listener with the Library's ID and its new state after each change, those of one Library in order. It runs on the
   * thread of the check, which it holds up, and must not use the Library's files.
   */
  def onChange(listener: (String, StorageState) => Unit): Unit = listeners.add(listener): Unit

  /** Marks the bucket as the one that has the Library's files, as the Library is created. Nothing for one on This server. */
  def addMarker(library: Repository): Unit =
    if !isOnDisk(library) then onObjectStore(library).addMarker(library.persistedId)

  /** Has every Library on an Object store checked, in the background */
  def start(): Unit =
    for library <- app.service.repository.getAll do
      stateOf(library) match
        case StorageState.Unreachable(Reason.NotConfigured, _) => logger.warn(notConfigured(library).msg)
        case _ => ()

  /** No check begins from here on, one under way is ended, and nothing waits for one any more */
  def stopChecks(): Unit =
    stopping.countDown()
    objectStores.values.foreach(_.reachability.stop())

  override def close(): Unit =
    stopChecks()
    objectStores.values.foreach(_.files.close())

  private def isOnDisk(library: Repository): Boolean = library.fileStoreType == C.StorageEngineName.FS

  private def objectStoreOf(library: Repository): Option[OnObjectStore] =
    for
      name <- library.fileStoreConfig.get(FieldConst.Repository.OBJECT_STORE) if library.fileStoreType == C.StorageEngineName.S3
      on <- objectStores.get(name)
    yield on

  private def onObjectStore(library: Repository): ObjectStoreService =
    objectStoreOf(library).getOrElse(throw notConfigured(library)).files

  private def notConfigured(library: Repository): ObjectStoreException =
    ObjectStoreException(
      Reason.NotConfigured,
      s"Library [${library.persistedId}] keeps its files where the config file has no Object store: " +
        s"[${library.fileStoreType}] ${library.fileStoreConfig}"
    )

  private def tell(libraryId: String, state: StorageState): Unit =
    listeners.asScala.foreach {
      listener =>
        try listener(libraryId, state)
        catch case NonFatal(e) => logger.warn(s"A listener failed on Library [$libraryId] becoming $state", e)
    }
