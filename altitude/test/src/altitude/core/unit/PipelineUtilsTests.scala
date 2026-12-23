package altitude.core.unit

import altitude.test.TestFocus
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.a
import org.scalatest.matchers.should.Matchers.include
import org.scalatest.matchers.should.Matchers.should
import org.scalatest.matchers.should.Matchers.shouldBe

import altitude.core.ImageException
import altitude.core.QueryTimeoutException
import altitude.core.RequestContext
import altitude.core.VideoException
import altitude.core.models.AccountSnapshot
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.AssetWithData
import altitude.core.models.ImportOrigin
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.models.User
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineUtils
import altitude.core.util.Sha256

@DoNotDiscover class PipelineUtilsTests extends funsuite.AnyFunSuite with TestFocus {

  private val repository = Repository(id = Some("repository"), name = "Library", rootFolderId = "root", fileStoreType = "fs")
  private val account =
    User(id = Some("account"), email = "jane@example.com", username = "jane", name = "Jane", accountType = AccountType.User)

  test("A PostgreSQL read timeout is classified as a database failure") {

    /**
     * Setup:
     *
     * The failure of a read that PostgreSQL ended at its time limit.
     *
     * Assertions:
     *
     * It is the database's failure, not the file's.
     */
    PipelineUtils.isStoreFailing(QueryTimeoutException("The read ran out of its time limit")) shouldBe true
  }

  test("A pipeline stage runs with the Permissions from its supplied context") {

    /**
     * Setup:
     *
     * A thread whose request context holds every Permission, and pipeline contexts of an account holding Import and of no
     * account.
     *
     * Assertions:
     *
     * The work run in the account's context sees Import alone, and in the context of no account no Permission; the thread's own
     * Permissions are back once the work ends.
     */
    RequestContext.permissions.withValue(Permissions.all) {
      val importOnly = Permissions.of(Permission.Import)
      PipelineUtils.withContext(PipelineContext(repository, Some(account), importOnly))(RequestContext.permissions.value) shouldBe
        importOnly
      PipelineUtils.withContext(PipelineContext(repository, None))(RequestContext.permissions.value) shouldBe Permissions.none
      RequestContext.permissions.value shouldBe Permissions.all
    }
  }

  test("A pipeline stage runs with the grants from its supplied context") {

    /**
     * Setup:
     *
     * A thread whose request context holds a grant in another Library, and pipeline contexts of a User holding Import, of an
     * Admin, and of no account.
     *
     * Assertions:
     *
     * The User's work sees one grant, Import in the context's Library; the Admin's and the account-less work see none, an Admin
     * holding every Permission by type. The thread's own grants are back once the work ends.
     */
    val elsewhere = Map("another-library" -> Permissions.all)
    RequestContext.grants.withValue(elsewhere) {
      val importOnly = Permissions.of(Permission.Import)
      val admin = account.copy(accountType = AccountType.Admin)
      def grantsIn(ctx: PipelineContext) = PipelineUtils.withContext(ctx)(RequestContext.grants.value)

      grantsIn(PipelineContext(repository, Some(account), importOnly)) shouldBe Map("repository" -> importOnly)
      grantsIn(PipelineContext(repository, Some(admin), Permissions.all)) shouldBe Map.empty
      grantsIn(PipelineContext(repository, None)) shouldBe Map.empty
      RequestContext.grants.value shouldBe elsewhere
    }
  }

  test("An External file is classified as undecodable only after two failed attempts on unchanged content") {

    /**
     * Setup:
     *
     * A file of an External folder, described with its checksum, size and modified time, and an upload's staged file. Each goes
     * through a stage whose work finds it undecodable, as an image or as a video.
     *
     * Assertions:
     *
     * An External file that still reads as described is dropped as undecodable once the work has found it so a second time. One
     * whose content differs, with the same size and modified time, is dropped as unreadable, as is one the server may not read,
     * where the system has permissions. Unreadable counts as an attempt; undecodable is final.
     *
     * Edge cases:
     *
     * Work that succeeds the second time goes on, as after a read that failed for a moment. The staged file's work is done once,
     * and its cause stands. A failure of any other kind is not retried.
     */
    val file = Files.createTempFile("external", ".png")
    try {
      Files.write(file, "as described".getBytes)
      val modifiedAt = Files.getLastModifiedTime(file)
      val asset = Asset(
        ownerUserId = "account",
        originalOwner = AccountSnapshot.of(account),
        assetType = AssetType("image", "png", "image/png"),
        fileName = "a.png",
        checksum = Sha256.hex(file),
        sizeBytes = Files.size(file),
        folderId = ""
      )
      val source =
        ImportOrigin.Source.External("external-folder", file.getParent.toString, "a.png", file, Files.size(file), modifiedAt)
      val external = AssetWithData(asset, file, origin = Some(ImportOrigin("import-file", source = source)))
      val staged = AssetWithData(asset, file, origin = Some(ImportOrigin("import-file")))

      /**
       * What drops the asset, if anything, and how often the work was done, which fails with each of `failures` in turn and then
       * succeeds
       */
      def dropped(dataAsset: AssetWithData, failures: Throwable*): (Option[Throwable], Int) = {
        var times = 0
        val (result, _) = PipelineUtils.guarded("Test", dataAsset, PipelineContext(repository, None)) {
          times += 1
          failures.lift(times - 1).foreach(throw _)
          Left(dataAsset)
        }
        (result.toOption.flatMap(_.cause), times)
      }

      for (undecodable <- List(ImageException("no image"), VideoException("no video"))) {
        dropped(external, undecodable, undecodable) shouldBe (Some(undecodable), 2)
        dropped(external, undecodable) shouldBe (None, 2)
        dropped(staged, undecodable) shouldBe (Some(undecodable), 1)
      }
      val other = IllegalStateException("no decoder's")
      dropped(external, other) shouldBe (Some(other), 1)

      Files.write(file, "read else ...".getBytes.take(12))
      Files.setLastModifiedTime(file, modifiedAt)
      dropped(external, ImageException("no image"))._1.get shouldBe a[IOException]

      if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
        Files.write(file, "as described".getBytes)
        Files.setLastModifiedTime(file, modifiedAt)
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("---------"))
        // Root reads whatever the permissions say
        if (!Files.isReadable(file)) dropped(external, ImageException("no image"))._1.get shouldBe a[IOException]
      }
    } finally Files.delete(file)
  }

  test("A pooled worker does not inherit the request context of the thread that started it") {

    /**
     * Setup:
     *
     * A thread whose request context holds a Library, an account, every Permission and a grant, and a pool of one thread, started
     * by work handed to it from there.
     *
     * Assertions:
     *
     * Work on the pool's thread that binds nothing sees no Library, no account, no Permission and no grant: reading the Library
     * throws instead of answering the request's, so work that forgets to bind its context fails loudly rather than reach a
     * Library the request left behind.
     */
    val pool = Executors.newFixedThreadPool(1)
    try {
      val seen =
        RequestContext.repository.withValue(Some(repository)) {
          RequestContext.account.withValue(Some(account)) {
            RequestContext.permissions.withValue(Permissions.all) {
              RequestContext.grants.withValue(Map("repository" -> Permissions.all)) {
                // The pool starts its thread here, for this first task
                pool
                  .submit(new Callable[(Any, Any, Any, Any, String)] {
                    def call() = (
                      RequestContext.repository.value,
                      RequestContext.account.value,
                      RequestContext.permissions.value,
                      RequestContext.grants.value,
                      scala.util.Try(RequestContext.getRepository).failed.map(_.getMessage).getOrElse(""))
                  })
                  .get(10, TimeUnit.SECONDS)
              }
            }
          }
        }

      val (seenRepository, seenAccount, seenPermissions, seenGrants, refusal) = seen
      (seenRepository, seenAccount, seenPermissions, seenGrants) shouldBe (None, None, Permissions.none, Map.empty)
      refusal should include("No repository in context")
    } finally pool.shutdownNow(): Unit
  }
}
