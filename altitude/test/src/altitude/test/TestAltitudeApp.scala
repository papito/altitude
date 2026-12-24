package altitude.test

import com.typesafe.config.Config

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

import altitude.core.Altitude

trait TestAltitudeApp {
  val testApp: Altitude
}

object TestAltitudeApp {

  /** A test instance on the engine, its Scene and Describe models off until a suite turns them on */
  def build(dbEngine: String): Altitude = build(Altitude.testConfig(Some(dbEngine)))

  /** The same on the config, which may name a Data directory and a database of its own */
  def build(config: Config): Altitude =
    new Altitude(config, newSceneEmbedder = SwitchableSceneEmbedder(_), newDescribeEmbedder = SwitchableDescribeEmbedder(_))

  /** Shuts down an instance that a test built for itself, and waits for its end */
  def shutDown(instance: Altitude): Unit = {
    instance.cleanup()
    instance.actorSystem.terminate()
    Await.ready(instance.actorSystem.whenTerminated, 10.seconds): Unit
  }
}
