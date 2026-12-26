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
  private val READ_AT_ONCE = 500

class PurgePipelineService(app: Altitude):
  val logger: Logger = LoggerFactory.getLogger(getClass)

  implicit val system: ActorSystem[AltitudeActorSystem.Command] = app.actorSystem

  private given ExecutionContext = system.executionContext

  private lazy val tally = QueueTally(app.service.progress, TaskClass.Purge, TaskPhase.Purging)

  private val queued = ConcurrentHashMap.newKeySet[String]()

  private def stages(settled: TAssetWithContext => Unit): Flow[TAssetWithContext, TAssetWithContext, NotUsed] =
    Flow[TAssetWithContext]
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

  private var held: Option[Vector[() => Unit]] = None

  def run(
      source: Source[TAssetWithContext, NotUsed],
      outputSink: Sink[TAssetWithContext, Future[Seq[TAssetWithContext]]]): Future[Seq[TAssetWithContext]] =
    source
      .via(stages(_ => ()))
      .runWith(outputSink)

  def enqueue(assets: Seq[TAssetWithContext]): Int =
    val added = assets.filter((asset, _) => queued.add(asset.persistedId))
    val (backedUp, others) = added.partition((_, context) => isBackedUp(context.repository))
    def offerLater =
      val ids = backedUp.groupMap(_._2)(_._1.persistedId)
      () => ids.foreach((context, ids) => offerAgain(context, ids.grouped(PurgePipelineService.READ_AT_ONCE).toList))
    val isWaiting = backedUp.nonEmpty && waits(offerLater)
    offer(if isWaiting then others else added): Unit
    added.size

  private def isBackedUp(library: Repository): Boolean = library.storage.contains(Storage.ThisServer)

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

  def onceReleased(work: => Unit): Unit =
    val library = RequestContext.repository.value
    val isWaiting = library.forall(isBackedUp) && waits(() => RequestContext.repository.withValue(library)(work))
    if !isWaiting then work

  def holdsFilesOf(library: Repository): Boolean = isBackedUp(library) && synchronized(held.isDefined)

  private def waits(work: => () => Unit): Boolean = synchronized {
    held = held.map(_ :+ work)
    if held.isDefined then logger.debug("A purge or file deletion waits until the purge queue is no longer held")
    held.isDefined
  }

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
