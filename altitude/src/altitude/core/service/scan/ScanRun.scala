package altitude.core.service.scan

import java.util.concurrent.atomic.AtomicReference
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Failure
import scala.util.Success
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.models.AssetWithData
import altitude.core.models.Import
import altitude.core.models.ImportOutcome
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.models.User
import altitude.core.pipeline.DropCause
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineUtils
import altitude.core.service.ImportPipelineService
import altitude.core.service.scan.DirectoryWalk.Found

object ScanRun:
  enum Taken:
    /** Already recorded in the scan's Import, ready for the queue. */
    case Described(dataAsset: AssetWithData, importFileId: String)

    /** Left for a later scan, or recorded as failed: the scan goes on */
    case Skipped

    /** The directory's configuration changed or the server is stopping: the scan ends */
    case Stop

/**
 * Queues files as the directory's owner with Admin Permissions. The scan opens one Import on demand, including when a file fails
 * before it can be queued.
 */
class ScanRun(app: Altitude, val repository: Repository, val owner: User, pipeline: ImportPipelineService, named: String)(
    open: => Import):
  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val opened = AtomicReference[Option[Import]](None)

  val context: PipelineContext = PipelineContext(repository, Some(owner), Permissions.all)

  def asOwner[A](work: => A): A = PipelineUtils.withContext(context)(work)

  /** Schedules each item separately so import stages can run between items on the shared dispatcher. */
  def oneByOne[A](items: List[A])(work: A => Unit)(using ExecutionContext): Future[Unit] =
    items match
      case Nil => Future.unit
      case item :: rest => Future(asOwner(work(item))).flatMap(_ => oneByOne(rest)(work))

  /** The scan's Import, opened by the first call. As the owner */
  def importOfScan: Import =
    opened.get.getOrElse {
      val anImport = open
      opened.set(Some(anImport))
      anImport
    }

  /**
   * Waits for queue space without holding the dispatcher threads that the pipeline needs to make room. A refusal stops further
   * offers and settles that Import file as failed. Its attempt count stays unchanged because the queue refused the work.
   */
  def offerAll(files: List[Found])(take: Found => ScanRun.Taken)(refused: String => Unit)(using
      ExecutionContext): Future[ScanResult] =
    def next(remaining: List[Found], offered: Int): Future[Int] =
      remaining match
        case Nil => Future.successful(offered)
        case file :: rest =>
          Future(asOwner(take(file))).flatMap {
            case ScanRun.Taken.Stop => Future.successful(offered)
            case ScanRun.Taken.Skipped => next(rest, offered)
            case ScanRun.Taken.Described(dataAsset, importFileId) =>
              pipeline.addToQueue((dataAsset, context)).transformWith {
                case Success(_) => next(rest, offered + 1)
                case Failure(refusal) =>
                  Future {
                    refused(importFileId)
                    logger.warn(s"The scan of $named ends at ${file.logged}: the import queue refused it")
                    asOwner {
                      val reason = DropCause.of(refusal).reason
                      app.service.imports.settle(importFileId, ImportOutcome.Failed, reason = Some(reason))
                    }
                    offered
                  }
              }
          }

    next(files, offered = 0).transform {
      result =>
        try opened.get.foreach(anImport => asOwner(app.service.imports.close(anImport.persistedId)))
        catch case NonFatal(e) => logger.error(s"Closing the Import of a scan of $named failed", e)
        result.map(ScanResult.Scanned(_))
    }

  /**
   * The caller opens the Import first as the directory's owner. Opening it takes a turn before any row lock (**Lock order** in
   * `docs/concurrency.md`).
   */
  def failUnread(file: Found, reason: String): Unit =
    app.service.imports.addFailed(importOfScan.persistedId, file.relPath, file.sizeBytes, reason): Unit
