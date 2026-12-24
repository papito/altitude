package altitude.test

import altitude.core.Altitude
import altitude.core.service.filestore.ObjectStore

trait TestAltitudeApp {
  val testApp: Altitude
}

object TestAltitudeApp {

  /**
   * A test instance on the engine, its Scene and Describe models off until a suite turns them on. A test cuts its Object stores
   * off by [[fileStoresOf]].
   */
  def build(dbEngine: String, objectStores: ObjectStore*): Altitude =
    new Altitude(
      dbEngineOverride = Some(dbEngine),
      newSceneEmbedder = SwitchableSceneEmbedder(_),
      newDescribeEmbedder = SwitchableDescribeEmbedder(_),
      objectStoresOf = _ => objectStores.map(store => store.name -> store).toMap,
      newFileStores = SwitchableFileStores(_)
    )

  /** The instance that `App` serves in the controller tests: the server's own, but with an Object store where nothing listens */
  def buildServed(): Altitude =
    new Altitude(
      objectStoresOf = _ => Map(TestObjectStore.NAME -> TestObjectStore.closed),
      newFileStores = SwitchableFileStores(_)
    )

  def fileStoresOf(testApp: Altitude): SwitchableFileStores = testApp.service.fileStores match {
    case switchable: SwitchableFileStores => switchable
    case other => throw new IllegalStateException(s"${other.getClass.getName} cannot be cut off: use TestAltitudeApp.build")
  }
}
