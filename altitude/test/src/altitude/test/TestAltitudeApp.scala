package altitude.test

import com.typesafe.config.Config

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.service.filestore.ObjectStore

trait TestAltitudeApp {
  val testApp: Altitude
}

object TestAltitudeApp {

  /**
   * A test instance on the engine, its Scene and Describe models off until a suite turns them on. A test cuts its Object stores
   * off by [[fileStoresOf]].
   */
  def build(dbEngine: String, objectStores: ObjectStore*): Altitude = {
    val config = Altitude.testConfig(Some(dbEngine))
    build(if (dbEngine == Const.DbEngineName.POSTGRES) TestPostgres.configured(config) else config, objectStores*)
  }

  /** The same on the config, which may name a Data directory and a database of its own */
  def build(config: Config, objectStores: ObjectStore*): Altitude =
    new Altitude(
      Altitude.prepareConfig(config),
      objectStores.map(store => store.name -> store).toMap,
      newSceneEmbedder = SwitchableSceneEmbedder(_),
      newDescribeEmbedder = SwitchableDescribeEmbedder(_),
      newFileStores = SwitchableFileStores(_)
    )

  /** The instance that `App` serves in the controller tests: the server's own, but with an Object store where nothing listens */
  def buildServed(config: Config): Altitude =
    new Altitude(config, Map(TestObjectStore.NAME -> TestObjectStore.closed), newFileStores = SwitchableFileStores(_))

  /** Shuts down an instance that a test built for itself, and waits for its end */
  def shutDown(instance: Altitude): Unit = {
    instance.cleanup()
    instance.actorSystem.terminate()
    Await.ready(instance.actorSystem.whenTerminated, 10.seconds): Unit
  }

  def fileStoresOf(testApp: Altitude): SwitchableFileStores = testApp.service.fileStores match {
    case switchable: SwitchableFileStores => switchable
    case other => throw new IllegalStateException(s"${other.getClass.getName} cannot be cut off: use TestAltitudeApp.build")
  }
}
