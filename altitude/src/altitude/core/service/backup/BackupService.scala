package altitude.core.service.backup

import java.nio.file.Path
import java.time.Duration
import java.time.LocalDateTime
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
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
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.BackupFormat
import altitude.core.models.BackupOutcome
import altitude.core.models.BackupRun
import altitude.core.models.BackupSchedule
import altitude.core.models.BackupState
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.service.TaskOf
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

  /**
   * `underWay` is there until the old Backups are deleted too, so `lastEnded` may be that same run by then. `needsAttention` is
   * whether the last run that ended failed or missed originals, the schedule was not saved since a Server restore, or the run
   * under way `isStalled`: it has neither read nor written for [[STALL_LIMIT]], as with a drive that does not answer.
   */
  final case class Status(underWay: Option[Progress], lastEnded: Option[BackupRun], isStalled: Boolean, needsAttention: Boolean)

  val STALL_LIMIT: FiniteDuration = 1.hour

  /** How long a stop waits for the run under way: with [[STOP_WRITE_LIMIT]], a part of the 30 s it has beside the queues' drains */
  val STOP_LIMIT: FiniteDuration = 5.seconds

  private val STOP_WRITE_LIMIT = Duration.ofSeconds(2)

  private val STOPPED = "The server stopped before the backup was complete."

  private val MISSING_IDS_LOGGED = 10

/**
 * Runs the server's backups, one at a time, each on a thread of its own. What a page shows of them is kept in memory, so
 * [[status]] makes no query.
 */
class BackupService(
    app: Altitude,
    stopLimit: FiniteDuration = BackupService.STOP_LIMIT,
    stallLimit: FiniteDuration = BackupService.STALL_LIMIT):
  import BackupService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  private val dao = app.DAO.backup
  private val txManager = app.txManager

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

  // One for the process, so that two first saves at once do not each take the other for another server's
  private lazy val newMarkerId = BaseDao.genId

  def status: Status =
    val (run, last) = (current, lastEnded)
    val isStalled = run.exists(_.isStalled)
    val isAmiss = last.exists(run => run.outcome.contains(BackupOutcome.Failed) || run.missingFiles.exists(_ > 0))
    Status(run.map(_.progress), last, isStalled, needsAttention = isAmiss || isRestored || isStalled)

  /**
   * Stores what an Admin saved and has the marker of `destination` name this server. A directory of another server's, or one that
   * the marker cannot be read from or written to, is a [[BackupException]], and nothing is stored.
   *
   * After a Server restore the ID in the database is that of the original server, which may still run, so this one gets its own.
   */
  def save(destination: Path, format: BackupFormat, schedule: BackupSchedule, keepCount: Int): Unit =
    val state = txManager.asReadOnly(dao.get)
    val markerId = state.markerId.filterNot(_ => state.isRestored).getOrElse(newMarkerId)
    BackupMarker.write(destination, markerId)
    txManager.withTransaction(dao.save(destination.toString, markerId, format, schedule, keepCount))
    isRestored = false

  /** For the server's start, before anything can start a backup: marks a run that was cut off as failed */
  def startup(): Unit =
    val (wasCutOff, state) = txManager.withTransaction((dao.failRun(STOPPED), dao.get))
    if wasCutOff then logger.warn("The last backup did not end before the server stopped, so it failed")
    lastEnded = state.lastRun
    isRestored = state.isRestored

  /** Starts a backup, unless one is under way, and does not wait for it */
  def start(): Start =
    refusal.getOrElse {
      val state = txManager.asReadOnly(dao.get)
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
              state.format,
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

  private def originalsByLibrary(): BackupWriter.Originals =
    val originals = mutable.Map[String, mutable.Map[String, Long]]()
    app.service.library.forEachRepository { repository => originals(repository.persistedId) = app.service.asset.getOriginalSizes }
    originals

  private def logCompleted(run: Run, written: BackupWriter.Written, missing: Iterable[String]): Unit =
    val manifest = written.manifest
    val took = Duration.between(run.startedAt, Util.utcNow.toLocalDateTime)
    logger.info(
      s"The Backup ${written.backup.name} is complete: ${manifest.files} files, ${manifest.bytes} bytes, ${took.toSeconds} s")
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
