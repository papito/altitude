package altitude.core.integration

import altitude.test.TestContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.apache.commons.io.FileUtils
import org.scalatest.Assertions.intercept

import scala.concurrent.duration.FiniteDuration

import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.ValidationException
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.models.User
import altitude.core.service.scan.RealPaths

/**
 * What the suites of the features that scan directories on the server share (Watch folders, External folders): fresh directories
 * under a temporary one of the suite's own, and an Admin whom every test acts as.
 */
trait ServerDirectories extends IntegrationTestCore {

  /** The suite's temporary directory, deleted with the suite */
  protected var tempRoot: Path = scala.compiletime.uninitialized

  /** The Admin every test acts as */
  protected var admin: User = scala.compiletime.uninitialized

  override def beforeAll(): Unit = {
    super.beforeAll()
    tempRoot = Files.createTempDirectory("altitude-directories")
  }

  override def afterAll(): Unit =
    try FileUtils.deleteDirectory(tempRoot.toFile)
    finally super.afterAll()

  override def beforeEach(): Unit = {
    super.beforeEach()
    admin = testContext.persistAdmin()
    switchContextUser(admin)
  }

  // A bundle's database keeps every test's Libraries, so no Watch folder and no External folder outlives its test: a scan of all
  // of a kind then reads the test's own alone. The folders of an External folder stay, as folders of their Library's own
  override def afterEach(): Unit =
    try
      testApp.txManager.withTransaction {
        update("DELETE FROM import_watch_folder")
        update("UPDATE folder SET external_folder_id = NULL WHERE external_folder_id IS NOT NULL")
        update("DELETE FROM external_folder")
      }
    finally super.afterEach()

  /** A fresh, empty directory under the suite's temporary directory */
  protected def directory(prefix: String = "directory"): Path = Files.createTempDirectory(tempRoot, prefix).toRealPath()

  /** The errors a refused add or edit names, by field */
  protected def refusal(write: => Any): Map[String, String] =
    intercept[ValidationException](write).errors.toMap

  /** Runs the work in the repository as the test's Admin, on whatever thread calls it */
  protected def asAdmin[T](repository: Repository)(work: => T): T =
    RequestContext.repository.withValue(Some(repository)) {
      RequestContext.account.withValue(Some(admin)) {
        RequestContext.permissions.withValue(Permissions.all)(work)
      }
    }

  /**
   * Real paths in which the directory never answers until `release` is counted down, and every other is where it is on the disk.
   * `asked` runs first, on the thread that asks the directory, each time one does.
   */
  protected def hangingAt(hung: Path, release: CountDownLatch, limit: FiniteDuration)(asked: => Unit): RealPaths =
    RealPaths(
      directory => {
        if (directory == hung) {
          asked
          // A test that fails before it lets go leaves the thread to end by itself
          release.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS): Unit
        }
        directory.toRealPath()
      },
      limit
    )

  protected def addLibrary(): Repository =
    testApp.service.repository.addRepository(name = TestContext.nextRepositoryName(), fileStoreType = Const.StorageEngineName.FS)
}
