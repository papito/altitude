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
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineUtils
import altitude.core.service.ImportPipelineService
import altitude.core.service.scan.DirectoryWalk.Found

object ScanRun:
  /** What taking one file to hand it to the pipeline came to */
  enum Taken:
    /** Described and added to the scan's Import as the file `importFileId`, to offer to the queue */
    case Described(dataAsset: AssetWithData, importFileId: String)

    /** Left for a later scan, or recorded as failed: the scan goes on */
    case Skipped

    /** The directory's configuration changed or the server is stopping: the scan ends */
    case Stop

/**
 * A scan past its walk, as it hands files to the import queue. Its work is the directory's owner's, with an Admin's Permissions.
 * The files are one Import, which `open` opens for the first of them that needs it, so a scan that hands over nothing leaves
 * none. `named` is the directory as the log calls it.
 */
class ScanRun(app: Altitude, val repository: Repository, val owner: User, pipeline: ImportPipelineService, named: String)(
    open: => Import):
  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val opened = AtomicReference[Option[Import]](None)

  /** What the pipeline's work on its files runs in */
  val context: PipelineContext = PipelineContext(repository, Some(owner), Permissions.all)

  def asOwner[A](work: => A): A = PipelineUtils.withContext(context)(work)

  /**
   * Does the work for one item after another, each as a task of its own, as the owner. The import dispatcher has few threads, and
   * the stages of every import are to get one between two of these, however many they are and however long each takes. The first
   * that fails ends it.
   */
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
   * Offers the files one after another, each once `take` has described it, then marks the scan's Import complete, if it opened
   * one; that closes once its last file settles. Offers wait for the queue without holding a thread of the import dispatcher,
   * which the pipeline's stages need to make room.
   *
   * A file the queue refuses ends the scan: the queue is closed or down, which is no fault of the file. Its Import file is
   * failed, since nothing else would settle it, after `refused` is told of it. What is remembered of it is not touched, so a
   * later scan reads it with no attempt counted.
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
                      val reason = PipelineUtils.dropReason(Some(refusal))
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
   * Records a file that never gets to the pipeline as failed in the scan's Import, for the reason, in the caller's transaction,
   * beside what is remembered of it. The caller has asked for the Import before ([[importOfScan]]), as it is opened under a turn
   * that comes before any row (**Lock order** in `altitude/AGENTS.md`). As the owner
   */
  def failUnread(file: Found, reason: String): Unit =
    val importFile = app.service.imports.addFile(importOfScan.persistedId, file.relPath, file.sizeBytes)
    app.service.imports.settle(importFile.persistedId, ImportOutcome.Failed, reason = Some(reason))
