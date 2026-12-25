package altitude.core.actors

import java.nio.file.Path
import java.time.Instant
import org.apache.pekko.Done
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.actor.typed.scaladsl.AskPattern._
import org.apache.pekko.util.Timeout

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

import altitude.core.models.MigrationStatus
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.service.ProgressService
import altitude.core.service.TaskHandle
import altitude.core.service.TaskOf
import altitude.core.service.migration.Migrations
import altitude.core.service.migration.StepReporter

/** Tells the actor of the migration feed how the steps go. `system` is the Migration's own, with that actor alone. */
class MigrationFeed(system: ActorSystem[MigrationWsActor.Command]) extends StepReporter:
  import MigrationWsActor.*

  private val progress = ProgressService(system)
  progress.onReport {
    report =>
      // `MigrationService` sets the total last, so only a report with a total has all the counts
      report.total.foreach(total => tell((status, _) => status.counted(report.done.toInt, total.toInt)))
  }

  override def snapshot(take: => Path): Unit =
    tell(_.started(version = None, Migrations.SNAPSHOT_KEY, _))
    val copy = take
    tell(_.finished(snapshot = Some(copy.getFileName.toString), _))

  override def step(version: Int, key: String)(run: TaskHandle => Unit): Unit =
    tell(_.started(Some(version), key, _))
    progress.track(TaskOf(TaskClass.Migration, TaskPhase.Migrating, TaskScope.Server, label = None))(run)
    tell(_.finished(snapshot = None, _))

  /** Sends every page the last status and closes its socket. Returns once that is handed to the HTTP server. */
  def close(): Unit =
    given ActorSystem[?] = system
    given Timeout = 5.seconds
    Await.ready(system.ask[Done](CloseAll(_)), 10.seconds): Unit

  private def tell(change: (MigrationStatus, Instant) => MigrationStatus): Unit = system ! Changed(change)
