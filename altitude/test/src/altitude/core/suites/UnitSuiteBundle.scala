package altitude.core.suites

import org.scalatest.BeforeAndAfterAll

import altitude.core.App

class UnitSuiteBundle extends AllUnitTestSuites with BeforeAndAfterAll {

  private val newMigrationService = App.newMigrationService

  override def beforeAll(): Unit = {
    println("\n@@@@@@@@@@")
    println("UNIT TESTS")
    println("@@@@@@@@@@\n")

    // `App.altitude` starts the server at its first use, on the database that an earlier bundle may have left in this process
    App.newMigrationService = (_, _) => throw IllegalStateException("A unit test asked for App.altitude, which starts the server")
  }

  override def afterAll(): Unit = App.newMigrationService = newMigrationService
}
