package altitude.core.suites

import altitude.test.TestAltitudeApp
import altitude.test.TestObjectStore
import org.scalatest.BeforeAndAfterAll
import org.scalatest.Suites

import altitude.core.Altitude
import altitude.core.Const as C
import altitude.core.integration.ObjectStoreExportTests
import altitude.core.integration.ObjectStoreLibraryTests
import altitude.core.integration.ObjectStoreMigrationTests
import altitude.core.integration.ObjectStoreRestoreTests
import altitude.core.integration.ObjectStoreScanTests
import altitude.core.integration.ObjectStoreServiceTests
import altitude.core.integration.ObjectStoreStateTests

object ObjectStoreSuiteBundle {
  val testApp: Altitude = TestAltitudeApp.build(C.DbEngineName.SQLITE, TestObjectStore.fromEnvironment())
}

class ObjectStoreSuiteBundle
  extends Suites(
    new ObjectStoreServiceTests(ObjectStoreSuiteBundle.testApp),
    new ObjectStoreLibraryTests(ObjectStoreSuiteBundle.testApp),
    new ObjectStoreExportTests(ObjectStoreSuiteBundle.testApp),
    new ObjectStoreScanTests(ObjectStoreSuiteBundle.testApp),
    new ObjectStoreStateTests(ObjectStoreSuiteBundle.testApp),
    new ObjectStoreRestoreTests(ObjectStoreSuiteBundle.testApp),
    new ObjectStoreMigrationTests(ObjectStoreSuiteBundle.testApp)
  )
  with BeforeAndAfterAll {

  override def beforeAll(): Unit = {
    println("\n@@@@@@@@@@@@@@@@@@")
    println("OBJECT STORE TESTS")
    println("@@@@@@@@@@@@@@@@@@\n")

    TestDatabase.reset(ObjectStoreSuiteBundle.testApp)
  }

  override def afterAll(): Unit = ObjectStoreSuiteBundle.testApp.cleanup()
}
