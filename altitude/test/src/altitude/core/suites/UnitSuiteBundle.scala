package altitude.core.suites

import org.scalatest.BeforeAndAfterAll

import altitude.core.Altitude
import altitude.core.App

class UnitSuiteBundle extends AllUnitTestSuites with BeforeAndAfterAll {

  private val newInstance: () => Altitude = App.newInstance

  override def beforeAll(): Unit = {
    println("\n@@@@@@@@@@")
    println("UNIT TESTS")
    println("@@@@@@@@@@\n")

    // `App.altitude` starts the server at its first use, on the database that an earlier bundle may have left in this process
    App.newInstance = () => throw IllegalStateException("A unit test asked for App.altitude, which starts the server")
  }

  override def afterAll(): Unit = App.newInstance = newInstance
}
