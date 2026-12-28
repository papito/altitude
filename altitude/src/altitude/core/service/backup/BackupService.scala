package altitude.core.service.backup

import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import org.apache.pekko.actor.Cancellable
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.collection.mutable
import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.BackupException
import altitude.core.dao.AssetDao
import altitude.core.models.BackupOutcome
import altitude.core.models.BackupRun
import altitude.core.models.BackupSpec
import altitude.core.models.BackupState
import altitude.core.models.Storage
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.service.TaskOf
import altitude.core.service.scan.RealPaths
import altitude.core.util.DaemonThreads
import altitude.core.util.Util

object BackupService:
  enum Start:
    case Started(ended: Future[Unit])

    case NoDestination
    case UnderWay

    case Stopping

    case Restored

  final case class Progress(done: Int, total: Int)

  enum Attention:
    case Stalled

    case Restored

    case Failed

    case MissedOriginals

  final case class Status(underWay: Option[Progress], lastEnded: Option[BackupRun], attention: Option[Attention])

  val STALL_LIMIT: FiniteDuration = 1.hour

  val STOP_LIMIT: FiniteDuration = 5.seconds

  val DESTINATION_LIMIT: FiniteDuration = 15.seconds

  private val TICK: FiniteDuration = 1.minute

  private val STOP_WRITE_LIMIT = Duration.ofSeconds(2)

  private val STOPPED = "The server stopped before the backup was complete."

  private val MISSING_IDS_LOGGED = 10

class BackupService(
    app: Altitude,
    stopLimit: FiniteDuration = BackupService.STOP_LIMIT,
    stallLimit: FiniteDuration = BackupService.STALL_LIMIT,
    destinationLimit: FiniteDuration = BackupService.DESTINATION_LIMIT):
  import BackupService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  private val dao = app.DAO.backup
  private val txManager = app.txManager

  protected def realPaths: RealPaths = app.realPaths

  protected def now(): Instant = Instant.now

  private val destinations = DestinationCheck(app, destinationLimit, realPaths)
  private val form = BackupForm(app, destinations)

  final private class Run(val destination: Path, val markerId: String):
    @volatile private var lastActivity = System.nanoTime
    val writer: BackupWriter = BackupWriter(app, destination, () => markActive())
    val startedAt: LocalDateTime = Util.utcNow.toLocalDateTime
    val isRecorded: AtomicBoolean = AtomicBoolean(false)
    val ended: Promise[Unit] = Promise()
    @volatile var progress: Progress = Progress(0, 0)

    def markActive(): Unit = lastActivity = System.nanoTime

    def isStalled: Boolean = System.nanoTime - lastActivity > stallLimit.toNanos

  @volatile private var current: Option[Run] = None
  @volatile private var isStopping = false

  @volatile private var lastEnded: Option[BackupRun] = None
  @volatile private var isRestored = false

  private var ticks: Option[Cancellable] = None

  @volatile private var passedOver: Option[Instant] = None

  def status: Status =
    val (run, last) = (current, lastEnded)
    val attention =
      if run.exists(_.isStalled) then Some(Attention.Stalled)
      else if isRestored then Some(Attention.Restored)
      else if last.exists(_.outcome.contains(BackupOutcome.Failed)) then Some(Attention.Failed)
      else Option.when(last.exists(_.missingFiles.exists(_ > 0)))(Attention.MissedOriginals)
    Status(run.map(_.progress), last, attention)

  def saved: BackupState = txManager.asReadOnly(dao.get)

  def destination: Option[Path] = saved.destination.map(Path.of(_))

  def save(spec: BackupSpec): Unit =
    form.save(spec)
    isRestored = false

  def backupsIn(destination: Path): Either[String, DestinationCheck.Listing] = destinations.backupsIn(destination)

  def startup(): Unit =
    val (wasCutOff, state) = txManager.withTransaction((dao.failRun(STOPPED), dao.get))
    if wasCutOff then logger.warn("The last backup did not end before the server stopped, so it failed")
    lastEnded = state.lastRun
    isRestored = state.isRestored

  def startSchedule(): Unit = synchronized {
    if !isStopping then
      val system = app.actorSystem
      // At a fixed rate, Pekko would catch up on every tick that a sleeping computer missed
      ticks = Some(system.scheduler.scheduleWithFixedDelay(TICK, TICK)(() => tick())(system.executionContext))
  }

  def tick(): Unit =
    try
      val now = this.now()
      if !isStopping then
        val state = saved
        passedOver = state.passedOverAt(now, passedOver)
        nextRun(state, now).filterNot(_.isAfter(now)).foreach {
          due =>
            start() match
              case Start.Started(_) => logger.info(s"Started the backup that was scheduled for $due")
              case Start.UnderWay => logger.info(s"The backup scheduled for $due is skipped, as another is under way")
              case Start.Stopping => logger.info(s"The backup scheduled for $due does not start, as the server is stopping")
              case refused @ (Start.NoDestination | Start.Restored) =>
                logger.warn(s"The backup scheduled for $due does not start: $refused")
            passedOver = Some(now)
        }
    // Pekko never runs a repeated task again once it has thrown
    catch case NonFatal(e) => logger.error("The backup schedule could not be checked. The next check is in a minute", e)

  def nextRun(state: BackupState = saved, now: Instant = now()): Option[Instant] =
    state.nextRun(now, ZoneId.systemDefault, passedOver)

  def start(): Start =
    refusal.getOrElse {
      val state = saved
      if state.isRestored then Start.Restored
      else
        state.destination.zip(state.markerId).fold(Start.NoDestination) {
          (destination, markerId) =>
            synchronized {
              refusal.getOrElse {
                val run = Run(Path.of(destination), markerId)
                current = Some(run)
                try DaemonThreads.named("altitude-backup").newThread(() => perform(run, state)).start()
                catch
                  case e: Throwable =>
                    current = None
                    throw e
                Start.Started(run.ended.future)
              }
            }
        }
    }

  private def refusal: Option[Start] =
    if isStopping then Some(Start.Stopping)
    else Option.when(current.isDefined)(Start.UnderWay)

  def stop(): Unit =
    val running = synchronized {
      isStopping = true
      ticks.foreach(_.cancel())
      current
    }
    running.foreach {
      run =>
        logger.info("Stopping the backup that is under way")
        try run.writer.stop()
        catch case NonFatal(e) => logger.warn("The copy of the database could not be ended", e)

        try Await.ready(run.ended.future, stopLimit): Unit
        catch
          case _: TimeoutException =>
            logger.warn(s"The backup did not end within $stopLimit of the stop, and is not waited for")
            record(run, Left(STOPPED))
    }

  protected def onProgress(done: Int, total: Int): Unit =
    current.foreach(_.progress = Progress(done, total))

  private def perform(run: Run, state: BackupState): Unit =
    logger.info(s"A backup starts: ${state.format} into ${run.destination}")
    try
      app.service.progress.track(TaskOf(TaskClass.Backup, TaskPhase.BackingUp, TaskScope.Server, label = None)) {
        task =>
          txManager.withTransaction(dao.startRun())
          BackupMarker.check(run.destination, run.markerId)
          if isStopping then throw BackupException(STOPPED)

          val made = app.service.purgePipeline.holding {
            val originals = originalsByLibrary()
            val written = run.writer.write(
              BackupWriter.Options(state.format, state.leavesOutPreviews, state.includesJsonCopy),
              originals,
              (done, total) =>
                task.expect(total - run.progress.total)
                task.advance(done - run.progress.done)
                onProgress(done, total)
            )
            record(run, Right(written.missingFiles))
            logCompleted(run, written, originals.values.flatMap(_.keys))
            written.backup
          }
          BackupRetention.run(
            run.destination,
            made,
            state.keepCount,
            isStopped = () =>
              run.markActive()
              isStopping
          )
      }
    catch
      case e: Throwable =>
        if isStopping then logger.info("The backup ended early, as the server is stopping", e)
        else logger.error("The backup failed", e)
        val error = e match
          case _ if isStopping => STOPPED
          case BackupException(message, _) => message
          case _ => "The backup failed for an unexpected reason. See the server's log."
        record(run, Left(error))
    finally
      current = None
      run.ended.success(()): Unit

  private def originalsByLibrary(): BackupWriter.Originals =
    val originals = mutable.Map[String, mutable.Map[String, AssetDao.Original]]()
    app.service.repository.forEachRepository {
      library =>
        if library.storage.contains(Storage.ThisServer) then originals(library.persistedId) = app.service.asset.getOriginals
    }
    originals

  private def logCompleted(run: Run, written: BackupWriter.Written, missing: Iterable[String]): Unit =
    val manifest = written.manifest
    val took = Duration.between(run.startedAt, Util.utcNow.toLocalDateTime)
    logger.info(
      s"The Backup ${written.backup.name} is complete: ${manifest.files} files, ${manifest.bytes} bytes, " +
        s"${manifest.leftOutPreviews} Previews and Camera pictures left out, ${took.toSeconds} s")
    if written.missingFiles > 0 then
      logger.warn(
        s"The originals of ${written.missingFiles} assets are missing in the Data directory, cannot be read or are not whole. " +
          s"The Backup ${written.backup.name} lacks ${manifest.lackedOriginals} of them. " +
          s"Among the assets: ${missing.take(MISSING_IDS_LOGGED).mkString(", ")}")

  private def record(run: Run, outcome: Either[String, Int]): Unit =
    if run.isRecorded.compareAndSet(false, true) then
      lastEnded = Some(
        BackupRun(
          startedAt = run.startedAt,
          endedAt = Some(Util.utcNow.toLocalDateTime),
          outcome = Some(if outcome.isRight then BackupOutcome.Succeeded else BackupOutcome.Failed),
          error = outcome.left.toOption,
          missingFiles = outcome.toOption
        ))

      def store(): Boolean = outcome.fold(dao.failRun, dao.finishRun)
      val unsaved = s"The outcome of the backup could not be saved, and is known only until the server stops: $outcome"
      try
        val isSaved =
          if isStopping then txManager.withTransactionWithin(STOP_WRITE_LIMIT)(store()) else txManager.withTransaction(store())
        if !isSaved then logger.error(unsaved)
      catch case NonFatal(e) => logger.error(unsaved, e)
