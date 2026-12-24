package altitude.core.integration

import altitude.test.TestFocus
import java.sql.SQLException
import java.util.Base64
import org.apache.commons.dbutils.QueryRunner
import org.apache.commons.dbutils.handlers.ScalarHandler
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ an, shouldBe }

import scala.util.Success
import scala.util.Try

import altitude.core.AlreadyInitializedException
import altitude.core.Altitude
import altitude.core.RequestContext
import altitude.core.models.AccountType
import altitude.core.models.Storage
import altitude.core.util.Util

@DoNotDiscover class SystemServiceTests(override val testApp: Altitude) extends IntegrationTestCore with TestFocus {

  test("Setup creates a Library and an Admin and marks the system initialized") {

    /**
     * Setup:
     *
     * The common setup's repository and user, with the request context cleared, then a system initialization with a new admin.
     *
     * Assertions:
     *
     * The system metadata and the app both report the system initialized, initialization adds exactly one repository and one user
     * to those that the database holds, and the new admin becomes the request context's account.
     */
    RequestContext.clear()
    RequestContext.account.value shouldBe None

    val userModel = testContext.makeAdminUser()
    val (accountsBefore, librariesBefore) = accountsAndLibraries

    testApp.service.system.initializeSystem(
      repositoryName = "My Repository",
      storage = Storage.ThisServer,
      adminModel = userModel,
      password = "password3000")

    val systemMetadata = testApp.service.system.readMetadata

    systemMetadata.isInitialized shouldBe true
    testApp.isInitialized shouldBe true

    accountsAndLibraries shouldBe (accountsBefore + 1, librariesBefore + 1)

    val adminUser = RequestContext.account.value
    adminUser.get.email shouldBe userModel.email
    adminUser.get.accountType shouldBe AccountType.Admin
  }

  /** The number of accounts and of Libraries the database holds */
  private def accountsAndLibraries: (Int, Int) = testApp.txManager.asReadOnly {
    def count(table: String) = query(s"SELECT COUNT(*) AS n FROM $table").head("n").toString.toInt
    (count("account"), count("repository"))
  }

  /** Sets the instance up with an Admin and a Library of random names */
  private def setUp(): Unit =
    testApp.service.system.initializeSystem(
      repositoryName = s"Set up ${Util.randomStr()}",
      storage = Storage.ThisServer,
      adminModel = testContext.makeAdminUser(),
      password = "password3000"): Unit

  test("A second setup is refused and adds nothing") {

    /**
     * Setup:
     *
     * An instance set up once, then set up again with another Admin and Library, as a second submission of the Setup form would.
     *
     * Assertions:
     *
     * The second setup is refused as already set up, and adds no account and no Library. The instance stays set up.
     */
    RequestContext.clear()
    setUp()
    val before = accountsAndLibraries

    intercept[AlreadyInitializedException](setUp())

    accountsAndLibraries shouldBe before
    testApp.service.system.readMetadata.isInitialized shouldBe true
    testApp.isInitialized shouldBe true
  }

  test("Of two concurrent setup requests, one initializes the system and the other is refused") {

    /**
     * Setup:
     *
     * An instance not yet set up. One setup holds its transaction open until a second, with another Admin and Library, waits on
     * it: on PostgreSQL for the system row, on SQLite for the write connection.
     *
     * Assertions:
     *
     * The second setup is refused as already set up once the first commits. Only the first adds an account and a Library, and the
     * instance is set up.
     */
    RequestContext.clear()
    val before = accountsAndLibraries
    var second: Try[Unit] = Success(())

    contend(setUp(), { second = Try(setUp()) })

    second.failed.get shouldBe an[AlreadyInitializedException]
    accountsAndLibraries shouldBe (before._1 + 1, before._2 + 1)
    testApp.service.system.readMetadata.isInitialized shouldBe true
    testApp.isInitialized shouldBe true
  }

  test("A failed setup transaction leaves the system uninitialized") {

    /**
     * Setup:
     *
     * An instance not yet set up, and a setup inside a transaction that fails after it.
     *
     * Assertions:
     *
     * Neither the database nor the instance's flag says the instance is set up, so Setup can run again, and does.
     */
    RequestContext.clear()

    intercept[IllegalStateException] {
      testApp.txManager.withTransaction {
        setUp()
        throw IllegalStateException("The commit fails")
      }
    }

    testApp.service.system.readMetadata.isInitialized shouldBe false
    testApp.isInitialized shouldBe false

    setUp()
    testApp.isInitialized shouldBe true
  }

  test("The system table holds exactly one row and rejects a second") {

    /**
     * Setup:
     *
     * The seeded system row, then a second row inserted with the default id and with the only id the table allows.
     *
     * Assertions:
     *
     * Both inserts fail on the primary key, and the table still holds one row.
     */
    intercept[SQLException] {
      testApp.txManager.withTransaction(update("INSERT INTO system (version, is_initialized) VALUES (1, false)"))
    }
    intercept[SQLException] {
      testApp.txManager.withTransaction(update("INSERT INTO system (id, version, is_initialized) VALUES (1, 1, false)"))
    }

    testApp.txManager.asReadOnly {
      new QueryRunner().query(RequestContext.getConn, "SELECT COUNT(*) AS c FROM system", new ScalarHandler[Number]()).intValue
    } shouldBe 1
  }

  /** The signing key the system row holds, decoded, if it holds one */
  private def storedSigningKey: Option[Array[Byte]] =
    testApp.txManager.asReadOnly(testApp.DAO.systemMetadata.getSigningKey).map(Base64.getDecoder.decode)

  test("The first key request creates and stores a signing key if the database has none") {

    /**
     * Setup:
     *
     * The system row with its signing key cleared, as before a database's first start with this column, then the key asked for.
     *
     * Assertions:
     *
     * The key is 32 bytes, and the system row now holds it.
     */
    testApp.txManager.withTransaction(update("UPDATE system SET signing_key = NULL WHERE id = 1"))
    storedSigningKey shouldBe None

    val key = testApp.service.system.loadOrCreateSigningKey()

    key.length shouldBe 32
    storedSigningKey.value shouldBe key
  }

  test("A stored signing key is never replaced") {

    /**
     * Setup:
     *
     * A stored signing key, then another written over it through the DAO, as a second instance that lost the race to create the
     * key would.
     *
     * Assertions:
     *
     * The write reports that it wrote nothing, and the system row still holds the first key.
     */
    val key = testApp.service.system.loadOrCreateSigningKey()
    val other = Base64.getEncoder.encodeToString(Array.fill[Byte](32)(7))

    testApp.txManager.withTransaction(testApp.DAO.systemMetadata.setSigningKey(other)) shouldBe false
    storedSigningKey.value shouldBe key
  }

  test("An instance that finds no signing key while another stores one adopts the stored key") {

    /**
     * Setup:
     *
     * The system row with its signing key cleared. One transaction stores a key and holds the row until another, asking for the
     * key, waits: on PostgreSQL it has found no key and waits to store its own, on SQLite it waits for the write connection.
     *
     * Assertions:
     *
     * The waiting transaction gets the key the first one stored, which the system row still holds.
     */
    testApp.txManager.withTransaction(update("UPDATE system SET signing_key = NULL WHERE id = 1"))
    val stored = Array.fill[Byte](32)(7)
    var adopted = Array.emptyByteArray

    contend(
      testApp.DAO.systemMetadata.setSigningKey(Base64.getEncoder.encodeToString(stored)): Unit,
      { adopted = testApp.service.system.loadOrCreateSigningKey() })

    adopted shouldBe stored
    storedSigningKey.value shouldBe stored
  }
}
