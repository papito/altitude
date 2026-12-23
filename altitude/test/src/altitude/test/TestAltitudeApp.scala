package altitude.test

import altitude.core.Altitude
import altitude.core.service.filestore.ObjectStore

trait TestAltitudeApp {
  val testApp: Altitude
}

object TestAltitudeApp {

  /** A test instance on the engine, its Scene and Describe models off until a suite turns them on */
  def build(dbEngine: String, objectStores: ObjectStore*): Altitude =
    new Altitude(
      dbEngineOverride = Some(dbEngine),
      newSceneEmbedder = SwitchableSceneEmbedder(_),
      newDescribeEmbedder = SwitchableDescribeEmbedder(_),
      objectStoresOf = _ => objectStores.map(store => store.name -> store).toMap
    )
}
