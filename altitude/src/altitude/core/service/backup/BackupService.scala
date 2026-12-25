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
  /** What became of a request for a backup */
  enum Start:
    /** `ended` completes once the run is over, whatever its outcome */
    case Started(ended: Future[Unit])

    /** No Admin has saved the Backup page yet */
    case NoDestination
    case UnderWay

    /** The server is stopping */
    case Stopping

    /** No Admin has saved the Backup page since a Server restore, so the destination is still the original server's */
    case Restored

  /** The files done and all there are, both 0 until the database is copied */
  final case class Progress(done: Int, total: Int)

  /** Why the backups need an Admin's attention */
  enum Attention:
    /** The run under way has neither read nor written for [[STALL_LIMIT]], as with a drive that does not answer */
    case Stalled

    /** No Admin has saved the Backup page since a Server restore */
    case Restored

    /** The last run that ended failed */
    case Failed

    /** The last run that ended succeeded, but missed originals */
    case MissedOriginals

  /** `underWay` is there until the old Backups are deleted too, so `lastEnded` may be that same run by then */
  final case class Status(underWay: Option[Progress], lastEnded: Option[BackupRun], attention: Option[Attention])

  val STALL_LIMIT: FiniteDuration = 1.hour

  /** How long a stop waits for the run under way: with [[STOP_WRITE_LIMIT]], a part of the 30 s it has beside the queues' drains */
  val STOP_LIMIT: FiniteDuration = 5.seconds

  /** How long a form waits for a destination. Longer than a disk needs that has to spin up */
  val DESTINATION_LIMIT: FiniteDuration = 15.seconds

  private val TICK: FiniteDuration = 1.minute

  private val STOP_WRITE_LIMIT = Duration.ofSeconds(2)

  private val STOPPED = "The server stopped before the backup was complete."

  private val MISSING_IDS_LOGGED = 10

/**
 * Runs the server's backups, by hand and by the schedule, one at a time, each on a thread of its own. What a page shows of them
 * is kept in memory, so [[status]] makes no query.
 */
class BackupService(
    app: Altitude,
    stopLimit: FiniteDuration = BackupService.STOP_LIMIT,
    stallLimit: FiniteDuration = BackupService.STALL_LIMIT,
    destinationLimit: FiniteDuration = BackupService.DESTINATION_LIMIT):
  import BackupService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  private val dao = app.DAO.backup
  private val txManager = app.txManager

  /** Where the directories a destination may not overlap really are */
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

    /** Called as the run reads or writes */
    def markActive(): Unit = lastActivity = System.nanoTime

    def isStalled: Boolean = System.nanoTime - lastActivity > stallLimit.toNanos

  // A run and a stop begin under this object's lock, so that no run starts once a stop has begun
  @volatile private var current: Option[Run] = None
  @volatile private var isStopping = false

  @volatile private var lastEnded: Option[BackupRun] = None
  @volatile private var isRestored = false

  private var ticks: Option[Cancellable] = None

  // The schedule is dealt with up to this moment. The row tells neither of a skipped backup nor of a run it could not record
  @volatile private var passedOver: Option[Instant] = None

  def status: Status =
    val (run, last) = (current, lastEnded)
    val attention =
      if run.exists(_.isStalled) then Some(Attention.Stalled)
      else if isRestored then Some(Attention.Restored)
      else if last.exists(_.outcome.contains(BackupOutcome.Failed)) then Some(Attention.Failed)
      else Option.when(last.exists(_.missingFiles.exists(_ > 0)))(Attention.MissedOriginals)
    Status(run.map(_.progress), last, attention)

  /** What an Admin saved on the Backup page. For how the last run ended ask [[status]]. */
  def saved: BackupState = txManager.asReadOnly(dao.get)

  /** The directory that the Backups go to; none until an Admin has saved the Backup page */
  def destination: Option[Path] = saved.destination.map(Path.of(_))

  /**
   * Checks and stores what an Admin entered ([[BackupForm.save]]). A `ValidationException` names every refused field by its
   * column. A backup under way goes on as it started.
   */
  def save(spec: BackupSpec): Unit =
    form.save(spec)
    isRestored = false

  /** The complete Backups in the directory, or in words for the page why they cannot be listed */
  def backupsIn(destination: Path): Either[String, DestinationCheck.Listing] = destinations.backupsIn(destination)

  /** For the server's start, before anything can start a backup: marks a run that was cut off as failed */
  def startup(): Unit =
    val (wasCutOff, state) = txManager.withTransaction((dao.failRun(STOPPED), dao.get))
    if wasCutOff then logger.warn("The last backup did not end before the server stopped, so it failed")
    lastEnded = state.lastRun
    isRestored = state.isRestored

  /**
   * Checks the schedule once a minute from here on, until [[stop]]. For once the app is served: the first check, which starts a
   * backup that was missed, comes a minute later.
   */
  def startSchedule(): Unit = synchronized {
    if !isStopping then
      val system = app.actorSystem
      // With a fixed rate, a computer that wakes up would catch up on every tick it slept through
      ticks = Some(system.scheduler.scheduleWithFixedDelay(TICK, TICK)(() => tick())(system.executionContext))
  }

  /**
   * Starts a backup if one is due. One that falls due while another runs is skipped. Never throws, as the scheduler would not run
   * it again.
   */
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
    catch case NonFatal(e) => logger.error("The backup schedule could not be checked. The next check is in a minute", e)

  /**
   * When the schedule starts the next backup: none if it is off, as it is after a Server restore. A moment that has passed is one
   * that the next [[tick]] deals with.
   */
  def nextRun(state: BackupState = saved, now: Instant = now()): Option[Instant] =
    state.nextRun(now, ZoneId.systemDefault, passedOver)

  /** Starts a backup, unless one is under way, and does not wait for it */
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

  /**
   * Ends the run under way, for the server's stop, and lets no other start. A run whose drive does not answer is waited for no
   * longer than the limit. Its outcome is stored here then, as the database may be closed by the time it goes on.
   */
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

  /** Called on the run's thread, as `BackupWriter.write` tells of its progress */
  protected def onProgress(done: Int, total: Int): Unit =
    current.foreach(_.progress = Progress(done, total))

  private def perform(run: Run, state: BackupState): Unit =
    logger.info(s"A backup starts: ${state.format} into ${run.destination}")
    try
      app.service.progress.track(TaskOf(TaskClass.Backup, TaskPhase.BackingUp, TaskScope.Server, label = None)) {
        task =>
          // Before the marker is read, which a drive that does not answer can hold up for good
          txManager.withTransaction(dao.startRun())
          BackupMarker.check(run.destination, run.markerId)
          if isStopping then throw BackupException(STOPPED)

          val made = app.service.purgePipeline.holding {
            val originals = originalsByLibrary()
            val written = run.writer.write(
              BackupWriter.Options(state.format, state.leavesOutPreviews, state.includesJsonCopy),
              originals,
              (done, total) =>
                // The total first, so that no report has more done than there is
                task.expect(total - run.progress.total)
                task.advance(done - run.progress.done)
                onProgress(done, total)
            )
            // Within the hold, as its end first deletes the files that waited, which may be many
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

  /** Of the Libraries on This server alone, as a Backup has no file of the others */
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
        s"${manifest.leftOutPreviews} Previews left out, ${took.toSeconds} s")
    if written.missingFiles > 0 then
      logger.warn(
        s"The originals of ${written.missingFiles} assets are missing in the Data directory, cannot be read or are not whole. " +
          s"The Backup ${written.backup.name} lacks ${manifest.lackedOriginals} of them. " +
          s"Among the assets: ${missing.take(MISSING_IDS_LOGGED).mkString(", ")}")

  /** Records how the run ended, with an error or a number of missing originals. Only the first call for a run does anything. */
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
