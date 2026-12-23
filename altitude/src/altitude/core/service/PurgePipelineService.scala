package altitude.core.service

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

import altitude.core.Altitude
import altitude.core.AltitudeActorSystem
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineTypes.TAssetWithContext
import altitude.core.pipeline.QueuedPipeline
import altitude.core.pipeline.QueueTally
import altitude.core.pipeline.flows._

class PurgePipelineService(app: Altitude):
  val logger: Logger = LoggerFactory.getLogger(getClass)

  implicit val system: ActorSystem[AltitudeActorSystem.Command] = app.actorSystem

  private given ExecutionContext = system.executionContext

  // Keyed by Library ID (**A purge**, `docs/progress.md`). Lazy: `app.service` cannot be read while it is being built.
  private lazy val tally = QueueTally(app.service.progress, TaskClass.Purge, TaskPhase.Purging)

  /** The purge's stages. `settled` is called for each asset that the first stage drops or the last one finishes with. */
  private def stages(settled: PipelineContext => Unit): Flow[TAssetWithContext, TAssetWithContext, NotUsed] =
    Flow[TAssetWithContext]
      // One substream per repository, run in parallel
      .groupBy(Int.MaxValue, _._2.repository.id)
      .via(DeletePersonFilesFlow(app, settled))
      .via(DeleteAssetFilesFlow(app))
      .via(DeletePurgedFromDBFlow(app, settled))
      .mergeSubstreams

  private val queue = QueuedPipeline[TAssetWithContext](
    "purge",
    stages(context => tally.settled(context.repository.persistedId)),
    describe = asset => s"asset [${asset._1.persistedId}]",
    bufferSize = app.parallelism * 2,
    shutdownTimeout = () => app.settings.server.pipelineShutdownTimeout.seconds,
    restartOnFailure = app.isPipelineRestartEnabled,
    whenFailed = () => tally.failAll()
  )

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
   * Each Library's assets join its purge's Background task before they are offered to the queue. Any not queued are taken off it.
   */
  def enqueue(assets: Seq[TAssetWithContext]): Unit =
    for (repositoryId, count) <- perRepository(assets) do
      tally.taken(repositoryId, TaskScope.Library(repositoryId), label = None, items = count)
    queue
      .offerAll(assets, left = "they stay marked for purging, and the next start queues them")
      .foreach(unqueued => perRepository(assets.takeRight(unqueued)).foreach(tally.lost(_, _)))

  private def perRepository(assets: Seq[TAssetWithContext]): Map[String, Int] =
    assets.groupMapReduce(_._2.repository.persistedId)(_ => 1)(_ + _)

  def shutdown(): Unit = queue.shutdown()
