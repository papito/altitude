package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.TestContext
import java.nio.file.Files
import java.nio.file.FileSystems
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.apache.commons.io.FileUtils
import org.scalatest.Assertions.intercept

import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*
import scala.util.Using

import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.ValidationException
import altitude.core.models.AccountType
import altitude.core.models.BackupSpec
import altitude.core.models.Feature
import altitude.core.models.Permissions
import altitude.core.models.PurgeNowTarget
import altitude.core.models.Repository
import altitude.core.models.Storage
import altitude.core.models.User
import altitude.core.service.scan.Place
import altitude.core.service.scan.RealPaths
import altitude.core.util.Sha256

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

  // A bundle's database keeps every test's Libraries, so no Watch folder and no External folder outlives its test: a scan of
  // all of either kind then reads only the test's own. The folders and the assets of an External folder stay, as their
  // Library's own
  override def afterEach(): Unit =
    try
      testApp.txManager.withTransaction {
        update("DELETE FROM import_watch_folder")
        forgetExternalFolders()
      }
    finally super.afterEach()

  /**
   * Deletes the row of every External folder there is, while its folders and its assets stay as their Library's own: a
   * Recoverable asset as one marked for purging, with no row of where its file was, as only an External asset is recoverable. The
   * rows are written before those of the folders, as when the app deletes a removed one (**Lock order** in
   * `docs/concurrency.md`): a test that removes one may leave the purge queue about to do that.
   */
  protected def forgetExternalFolders(): Unit = testApp.txManager.withTransaction {
    update("UPDATE external_folder SET is_paused = is_paused")
    update("UPDATE folder SET external_folder_id = NULL WHERE external_folder_id IS NOT NULL")
    update("UPDATE asset SET external_folder_id = NULL, is_recoverable = FALSE WHERE external_folder_id IS NOT NULL")
    update("DELETE FROM recoverable_asset")
    update("DELETE FROM external_folder")
  }

  /** A fresh, empty directory under the suite's temporary directory */
  protected def directory(prefix: String = "directory"): Path = Files.createTempDirectory(tempRoot, prefix).toRealPath()

  /** A random image written at the path under the directory; `size` is its side in pixels */
  protected def image(dir: Path, relPath: String, size: Int = 40): Path =
    written(dir, relPath, IntegrationTestUtil.generateRandomImagBytesBgr(size))

  /** A file no import supports, written at the path under the directory, its content unique and ending in `text` */
  protected def textFile(dir: Path, relPath: String, text: String = ""): Path =
    written(dir, relPath, s"not an image ${java.util.UUID.randomUUID} $text".getBytes)

  /**
   * A second path to the directory that no symbolic link explains, as a volume mounted twice gives one. macOS has one for each
   * directory of its data volume, below that volume's own mount point, which the system reaches by a firmlink: one directory, by
   * its file key, with two real paths. Elsewhere only root can make one, so the test is cancelled.
   */
  protected def secondPathOf(dir: Path): Path = {
    assume(System.getProperty("os.name").startsWith("Mac"))
    val second = Path.of("/System/Volumes/Data", dir.toString)
    assume(Files.isDirectory(second) && Files.isSameFile(second, dir) && second.toRealPath() == second)
    second
  }

  /** Has the Backups go to the directory, with no schedule */
  protected def backUpTo(directory: Path): Unit =
    testApp.service.backup.save(BackupSpec(directory.toString, "incremental", "off", weekday = "", time = "", keepCount = "7"))

  /** A symbolic link, or the test cancelled where the system makes none (`IntegrationTestUtil.symbolicLink`) */
  protected def symbolicLink(link: Path, target: Path): Path = IntegrationTestUtil.symbolicLink(link, target)

  /** A file of those bytes at the path under the directory, in directories made for it */
  protected def written(dir: Path, relPath: String, bytes: Array[Byte]): Path = {
    val path = dir.resolve(relPath)
    Files.createDirectories(path.getParent)
    Files.write(path, bytes)
  }

  /**
   * Everything in the directory, by path joined with "/": each file's modified time, size and content, and each directory's
   * modified time, which adding, renaming or removing a file in it changes. A symbolic link is listed as one, and is not
   * followed.
   */
  protected def contentsOf(dir: Path): Map[String, (FileTime, Option[(Long, String)])] =
    Using.resource(Files.walk(dir)) {
      _.iterator.asScala
        .map {
          path =>
            val file = Option.when(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))((Files.size(path), Sha256.hex(path)))
            // Joined with "/" as relative paths are stored, whatever the system's separator
            val relPath = dir.relativize(path).iterator.asScala.mkString("/")
            relPath -> (Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS), file)
        }
        .toMap
    }

  /** Sets every file and directory of the directory back to an hour ago, so that any write to it shows in its modified time */
  protected def aged(dir: Path): Map[String, (FileTime, Option[(Long, String)])] = {
    val anHourAgo = FileTime.from(Instant.now().minusSeconds(3600))
    val paths = Using.resource(Files.walk(dir))(_.iterator.asScala.filterNot(Files.isSymbolicLink).toList)
    paths.foreach(Files.setLastModifiedTime(_, anHourAgo))
    contentsOf(dir)
  }

  /**
   * Whether the file system takes POSIX permissions, which the tests of an unreadable or unwritable directory set. Windows' does
   * not, and its read-only attribute means nothing on a folder, so those tests are cancelled there.
   */
  protected val posixPermissions: Boolean = FileSystems.getDefault.supportedFileAttributeViews.contains("posix")

  /**
   * Whether the server can be kept from reading a file: the file system takes POSIX permissions and the server is not root, which
   * reads whatever they say. Checked with a file made unreadable under the suite's own directory.
   */
  protected lazy val unreadableFiles: Boolean = posixPermissions && {
    val probe = Files.createTempFile(tempRoot, "unreadable", "")
    try {
      Files.setPosixFilePermissions(probe, PosixFilePermissions.fromString("---------"))
      !Files.isReadable(probe)
    } finally Files.delete(probe)
  }

  /**
   * Runs the work with the permissions set on the paths, then gives their owner full access. The test is cancelled where the
   * server can still read one of them, so this is not for a directory it may read and not write.
   */
  protected def withPermissions[T](permissions: String, paths: Path*)(work: => T): T = {
    assume(posixPermissions)
    try {
      paths.foreach(Files.setPosixFilePermissions(_, PosixFilePermissions.fromString(permissions)))
      // Root reads whatever the permissions say
      assume(paths.forall(path => !Files.isReadable(path)))
      work
    } finally paths.foreach(Files.setPosixFilePermissions(_, PosixFilePermissions.fromString("rwxr-xr-x")))
  }

  /** The errors a refused add or edit names, by field */
  protected def refusal(write: => Any): Map[String, String] =
    intercept[ValidationException](write).errors.toMap

  /** Makes the Admin a User of the context Library, renamed as `owner` has it, as the Admin `actor` does on the Users page */
  protected def demote(actor: User, owner: User): Unit = {
    val users = testApp.service.user
    users.update(
      actor.persistedId,
      owner.copy(accountType = AccountType.User),
      Map(testContext.repository.persistedId -> Permissions.all),
      users.openForEdit(owner.persistedId).state
    ): Unit
  }

  /** Runs the work in the repository as the test's Admin, on whatever thread calls it */
  protected def asAdmin[T](repository: Repository)(work: => T): T =
    RequestContext.repository.withValue(Some(repository)) {
      RequestContext.account.withValue(Some(admin)) {
        RequestContext.permissions.withValue(Permissions.all)(work)
      }
    }

  /**
   * Real paths in which the directory never answers until `release` is counted down, and every other is where it is on the disk.
   * `asked` runs first, on the asking thread, each time the directory is asked. A service of the test's own takes them as its
   * `realPaths`.
   */
  protected def hangingAt(hung: Path, release: CountDownLatch, limit: FiniteDuration)(asked: => Unit): RealPaths =
    RealPaths(
      directory => {
        if (directory == hung) {
          asked
          // A test that fails before it lets go leaves the thread to end by itself
          release.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS): Unit
        }
        Place.of(directory)
      },
      limit
    )

  /** Real paths that run `once`, on a thread of their own, as the directory is first asked where it is */
  protected def askedFirst(directory: Path)(once: => Unit): RealPaths = {
    val isAsked = new AtomicBoolean(false)
    RealPaths(
      asked => {
        if (asked == directory && isAsked.compareAndSet(false, true)) once
        Place.of(asked)
      },
      limit = FiniteDuration(THREAD_WAIT_SECONDS, TimeUnit.SECONDS)
    )
  }

  /** Turns the context Library's Import on or off, as an Admin does in its Library overrides */
  protected def turnImport(isOn: Boolean): Unit =
    testApp.settings.saveOverrides(Map(Feature.Import.setting -> Some(isOn.toString)))

  protected def addLibrary(): Repository =
    testApp.service.repository.addRepository(name = TestContext.nextRepositoryName(), storage = Storage.ThisServer)

  protected val Day: Long = 24 * 60 * 60L

  /** The column set to its value moved by `seconds`, later where positive, as the engine writes a time */
  protected def shifted(column: String, seconds: Long): String = testApp.dataSourceType match {
    case Const.DbEngineName.SQLITE =>
      s"$column = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', $column, '$seconds seconds'), '0'), '.')"
    case _ => s"$column = $column + INTERVAL '$seconds seconds'"
  }

  /**
   * Lets `days` pass for what the Library keeps of its Recoverable assets and its deleted External folders, and what its External
   * folders remember: the removal of each asset, the deletion of each External folder and all that the scans have stamped move
   * that far back, except when each last walked the directory. So a shorter window has ended, and a scan has walked since.
   * `ExternalFolderService.endRecoveryWindows` then purges what that window kept.
   */
  protected def letDaysPass(days: Int): Unit = {
    testApp.txManager.withTransaction {
      val repositoryId = testContext.repository.persistedId
      update(
        s"UPDATE asset SET ${shifted("recycled_at", -days * Day)} WHERE repository_id = ? AND is_recoverable = TRUE",
        repositoryId)
      update(
        s"UPDATE external_folder SET ${shifted("removed_at", -days * Day)} WHERE repository_id = ? AND is_removed = TRUE",
        repositoryId)
    }
    testContext.letExternalFilesRest(java.time.Duration.ofDays(days))
  }

  /** Purge now of the target, confirmed by an Admin as it is now: the IDs of the assets it purged */
  protected def confirmedPurge(target: PurgeNowTarget): Set[String] = {
    val externalFolders = testApp.service.externalFolder
    externalFolders.purgeNow(target, externalFolders.toPurgeNow(target).bound)
  }
}
