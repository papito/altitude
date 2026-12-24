package altitude.core.service

import java.util.concurrent.ConcurrentHashMap
import org.apache.pekko.NotUsed
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.stream.scaladsl.Flow
import org.apache.pekko.stream.scaladsl.Sink
import org.apache.pekko.stream.scaladsl.Source
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt
import scala.util.Failure
import scala.util.Success
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.AltitudeActorSystem
import altitude.core.RequestContext
import altitude.core.models.Repository
import altitude.core.models.Storage
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineTypes.TAssetWithContext
import altitude.core.pipeline.PipelineUtils
import altitude.core.pipeline.QueuedPipeline
import altitude.core.pipeline.QueueTally
import altitude.core.pipeline.flows._

object PurgePipelineService:
  /** How many of the assets that waited for the end of a hold are read, and kept in memory, at once */
  private val READ_AT_ONCE = 500

class PurgePipelineService(app: Altitude):
  val logger: Logger = LoggerFactory.getLogger(getClass)

  implicit val system: ActorSystem[AltitudeActorSystem.Command] = app.actorSystem

  private given ExecutionContext = system.executionContext

  // Keyed by Library ID (**A purge**, `docs/progress.md`). Lazy: `app.service` cannot be read while it is being built.
  private lazy val tally = QueueTally(app.service.progress, TaskClass.Purge, TaskPhase.Purging)

  // The IDs of the assets that were handed to the queue and have not left it, so that the daily job hands over none of them again
  private val queued = ConcurrentHashMap.newKeySet[String]()

  /** The purge's stages. `settled` is called once for each asset, by the stage that drops it or by the last one. */
  private def stages(settled: TAssetWithContext => Unit): Flow[TAssetWithContext, TAssetWithContext, NotUsed] =
    Flow[TAssetWithContext]
      // One substream per repository, which take turns: the stages that delete files run in one actor
      .groupBy(Int.MaxValue, _._2.repository.id)
      .via(DeletePersonFilesFlow(app, settled))
      .via(DeleteAssetFilesFlow(app, settled))
      .via(DeletePurgedFromDBFlow(app, settled))
      .mergeSubstreams

  private val queue = QueuedPipeline[TAssetWithContext](
    "purge",
    stages {
      (asset, context) =>
        queued.remove(asset.persistedId)
        tally.settled(context.repository.persistedId)
    },
    describe = asset => s"asset [${asset._1.persistedId}]",
    bufferSize = app.parallelism * 2,
    shutdownTimeout = () => app.settings.server.pipelineShutdownTimeout.seconds,
    restartOnFailure = app.isPipelineRestartEnabled,
    whenFailed = () => {
      queued.clear()
      tally.failAll()
    }
  )

  // What waits for the end of a hold; None without one. Under this object's lock, so what comes as the hold ends either is among
  // what the end runs, or runs at once.
  private var held: Option[Vector[() => Unit]] = None

  /** Runs the assets through the stages without the queue. They were never counted, so no Background task changes. */
  def run(
      source: Source[TAssetWithContext, NotUsed],
      outputSink: Sink[TAssetWithContext, Future[Seq[TAssetWithContext]]]): Future[Seq[TAssetWithContext]] =
    source
      .via(stages(_ => ()))
      .runWith(outputSink)

  /**
   * Offers the assets one at a time, each once the queue took the one before, so a recycle bin of any size queues under
   * backpressure while the caller goes on (`QueuedPipeline.offerAll`). The first that the queue refuses ends it, as the server is
   * stopping then: that one and the rest stay marked for purging, for the next start to queue.
   *
   * An asset that is still in the queue is passed over. Answers how many are not.
   *
   * Each Library's assets join its purge's Background task before they are offered to the queue. Any not queued are taken off it.
   *
   * While the queue is held ([[holding]]), the assets of Libraries on This server wait for the end of the hold, by their IDs
   * alone, as a hold can be long and a Trash large. They join no task before they are read again.
   */
  def enqueue(assets: Seq[TAssetWithContext]): Int =
    val added = assets.filter((asset, _) => queued.add(asset.persistedId))
    val (backedUp, others) = added.partition((_, context) => isBackedUp(context.repository))
    def offerLater =
      val ids = backedUp.groupMap(_._2)(_._1.persistedId)
      () => ids.foreach((context, ids) => offerAgain(context, ids.grouped(PurgePipelineService.READ_AT_ONCE).toList))
    val isWaiting = backedUp.nonEmpty && waits(offerLater)
    offer(if isWaiting then others else added): Unit
    added.size

  /** A Backup has no file of a Library on an Object store, so a hold does not apply to it */
  private def isBackedUp(library: Repository): Boolean = library.storage.contains(Storage.ThisServer)

  /**
   * Runs `f` while the queue takes nothing new of Libraries on This server, then runs what waited for that ([[onceReleased]]),
   * even if `f` fails. A server that stops during the hold leaves the assets handed over marked for purging, for the next start
   * to queue. Only one hold may run at a time.
   *
   * So an asset that is not marked for purging in a database snapshot taken within `f` keeps its original, its images and those
   * of its Faces until `f` ends. One that was queued before the hold may still be purged during it: its marking had committed by
   * then, so the snapshot has it.
   */
  def holding[A](f: => A): A =
    synchronized {
      if held.isDefined then throw IllegalStateException("The purge queue is held already")
      held = Some(Vector.empty)
    }
    logger.info("The purge queue is held")
    try f
    finally
      val waiting = synchronized {
        val waiting = held.toList.flatten
        held = None
        waiting
      }
      logger.info(s"The purge queue is no longer held; purges and file deletions that waited: ${waiting.size}")
      waiting.foreach {
        work =>
          try work()
          catch case NonFatal(e) => logger.error("A purge or file deletion that waited for the purge queue failed", e)
      }

  /**
   * Runs `work`, which deletes files or has them deleted, at once, or at the end of the hold if the queue is held. Call it only
   * once the change that leaves the files unused has committed. At the end of a hold it runs on the hold's thread, with the
   * caller's Library alone in the context.
   */
  def onceReleased(work: => Unit): Unit =
    val library = RequestContext.repository.value
    val isWaiting = library.forall(isBackedUp) && waits(() => RequestContext.repository.withValue(library)(work))
    if !isWaiting then work

  /** Whether files of the Library have to stay for now ([[holding]]) */
  def holdsFilesOf(library: Repository): Boolean = isBackedUp(library) && synchronized(held.isDefined)

  /** Has `work` wait for the end of the hold; false if there is none, and then `work` is not even made */
  private def waits(work: => () => Unit): Boolean = synchronized {
    held = held.map(_ :+ work)
    if held.isDefined then logger.debug("A purge or file deletion waits until the purge queue is no longer held")
    held.isDefined
  }

  /**
   * Offers assets that waited, reading each chunk once the queue took the one before. One that is gone by then is passed over.
   * The first chunk that cannot be read or is not taken whole ends it, and the rest stay marked, for the daily job or the next
   * start to queue.
   */
  private def offerAgain(context: PipelineContext, chunks: List[Seq[String]]): Future[Unit] = chunks match
    case Nil => Future.unit
    case chunk :: others =>
      Future(PipelineUtils.withContext(context)(app.service.asset.getPurgePending(Some(chunk.toSet))))
        .flatMap {
          assets =>
            chunk.diff(assets.map(_.persistedId)).foreach(queued.remove)
            offer(assets.map((_, context)))
        }
        .transformWith {
          case Success(0) => offerAgain(context, others)
          case Success(_) =>
            others.flatten.foreach(queued.remove)
            Future.unit
          case Failure(e) =>
            chunks.flatten.foreach(queued.remove)
            logger.error(
              "Assets that waited for the purge queue could not be read. They are queued daily and at the next start",
              e)
            Future.unit
        }

  /** Answers how many of the assets were not queued */
  private def offer(assets: Seq[TAssetWithContext]): Future[Int] =
    for (repositoryId, count) <- perRepository(assets) do
      tally.taken(repositoryId, TaskScope.Library(repositoryId), label = None, items = count)
    val offered = queue.offerAll(assets, left = "they stay marked for purging, and the next start queues them")
    offered.foreach {
      unqueued =>
        val refused = assets.takeRight(unqueued)
        refused.foreach((asset, _) => queued.remove(asset.persistedId))
        perRepository(refused).foreach(tally.lost(_, _))
    }
    offered

  private def perRepository(assets: Seq[TAssetWithContext]): Map[String, Int] =
    assets.groupMapReduce(_._2.repository.persistedId)(_ => 1)(_ + _)

  def shutdown(): Unit = queue.shutdown()
