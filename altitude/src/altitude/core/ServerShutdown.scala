package altitude.core

import com.typesafe.config.Config
import com.typesafe.config.ConfigFactory
import io.undertow.server.handlers.GracefulShutdownHandler
import org.apache.pekko.Done
import org.apache.pekko.actor.CoordinatedShutdown
import org.apache.pekko.actor.typed.ActorSystem
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

object ServerShutdown:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  val REQUESTS_GRACE: FiniteDuration = 10.seconds

  val REQUESTS_PHASE_TIMEOUT: FiniteDuration = 15.seconds

  val STOP_PHASE_TIMEOUT: FiniteDuration = 10.minutes

  val MIGRATION_GRACE: FiniteDuration = 90.seconds

  val SERVER_STOP_TIMEOUT: FiniteDuration = 5.seconds

  private case object MigrationHasEnded extends CoordinatedShutdown.Reason

  // Pekko's default of 5 seconds would cut these phases short. Not in `reference.conf`: whether Altitude's or Pekko's would win
  // there is undefined.
  def withPhaseTimeouts(config: Config): Config =
    ConfigFactory
      .parseString(s"""
        pekko.coordinated-shutdown.phases {
          service-requests-done.timeout = ${REQUESTS_PHASE_TIMEOUT.toSeconds} s
          service-stop.timeout = ${STOP_PHASE_TIMEOUT.toSeconds} s
        }
      """)
      .withFallback(config)

  def registerCleanup(system: ActorSystem[?], cleanup: () => Unit, stopServer: () => Boolean): Unit =
    CoordinatedShutdown(system).addTask(CoordinatedShutdown.PhaseServiceStop, "cleanup-then-stop-server") {
      () =>
        onOwnThread("altitude-stop") {
          try cleanup()
          catch case e: Throwable => logger.error("The cleanup failed; the HTTP server is stopped all the same", e)
          finally
            if stopServer() then logger.info("The HTTP server has stopped")
            else logger.info("The stop came before the HTTP server was started: there is none to stop")
        }
    }

  def registerRequests(
      system: ActorSystem[?],
      requests: GracefulShutdownHandler,
      requestsGrace: FiniteDuration = REQUESTS_GRACE): Unit =
    val shutdown = CoordinatedShutdown(system)

    shutdown.addTask(CoordinatedShutdown.PhaseServiceUnbind, "refuse-new-requests") {
      () =>
        logger.info("Stopping: new requests are answered 503")
        requests.shutdown()
        Future.successful(Done)
    }

    shutdown.addTask(CoordinatedShutdown.PhaseServiceRequestsDone, "await-requests-under-way") {
      () =>
        onOwnThread("altitude-stop-requests") {
          if requests.awaitShutdown(requestsGrace.toMillis) then logger.info("The requests under way have finished")
          else logger.warn(s"Requests are still under way after $requestsGrace: stopping without waiting for them")
        }
    }

  def hasBegun(system: ActorSystem[?]): Boolean = CoordinatedShutdown(system).shutdownReason().exists(_ != MigrationHasEnded)

  def endWithoutStop(system: ActorSystem[?]): Unit =
    val ended = CoordinatedShutdown(system).run(MigrationHasEnded, Some(CoordinatedShutdown.PhaseActorSystemTerminate))
    // Pekko runs a coordinated shutdown only once: if a stop began first, the run above did nothing.
    if hasBegun(system) then throw IllegalStateException("The server is stopping")
    Await.ready(ended, 30.seconds): Unit

  // Pekko calls a shutdown task on its internal dispatcher, which a drain of minutes would block.
  private def onOwnThread(name: String)(work: => Unit): Future[Done] =
    val done = Promise[Done]()
    val run: Runnable = () =>
      try
        work
        done.success(Done): Unit
      // Errors too: Pekko would wait out the phase's whole timeout for a future left incomplete.
      catch case e: Throwable => done.failure(e): Unit
    val thread = Thread(run, name)
    thread.setDaemon(true)
    thread.start()
    done.future
