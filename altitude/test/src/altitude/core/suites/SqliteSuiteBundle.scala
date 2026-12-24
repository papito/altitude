package altitude.core.suites

import altitude.test.TestAltitudeApp
import altitude.test.TestObjectStore
import org.scalatest.BeforeAndAfterAll

import altitude.core.Altitude
import altitude.core.Const as C

object SqliteSuiteBundle {
  val testApp: Altitude = TestAltitudeApp.build(C.DbEngineName.SQLITE, TestObjectStore.closed)

  def setup(): Unit = {
    TestDatabase.reset(testApp)

    testApp.txManager.withTransaction {
      testApp.DAO.systemMetadata.setInitialized(): Unit
    }

    testApp.isInitialized = true
  }
}

class SqliteSuiteBundle
  extends AllIntegrationTestSuites(testApp = SqliteSuiteBundle.testApp)
  with TestAltitudeApp
  with BeforeAndAfterAll {

  override def beforeAll(): Unit = {
    println("\n@@@@@@@@@@@@@@@@@@@@@@@@")
    println("SQLITE INTEGRATION TESTS")
    println("@@@@@@@@@@@@@@@@@@@@@@@@\n")

    SqliteSuiteBundle.setup()
  }

  override def afterAll(): Unit = {
    testApp.cleanup()
  }
}
