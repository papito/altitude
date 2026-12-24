package altitude.core.integration

import altitude.test.LoggedLine
import altitude.test.TestAltitudeApp
import ch.qos.logback.classic.Level
import java.nio.file.Files
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.ObjectStoreException
import altitude.core.ObjectStoreException.Reason
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.BackupOutcome
import altitude.core.models.EditRecipe
import altitude.core.service.backup.Backup
import altitude.core.service.backup.BackupService
import altitude.core.service.backup.ServerRestore
import altitude.core.service.filestore.StorageState
import altitude.core.util.Query

/** The Server restore of a server that has a Library on an Object store, whose bucket both servers then reach */
@DoNotDiscover class ObjectStoreRestoreTests(override val testApp: Altitude) extends ServerBackups with OnObjectStore {

  test(
    "A restored server leaves the bucket as it is until it takes the Library over, and the original server then loses access") {

    /**
     * Setup:
     *
     * A Library on the Object store with four assets as a backup runs: one with a rendered Edit, one marked for purging, one
     * whose import is unfinished, and one with nothing special. The original server completes that import after the backup. The
     * Backup is restored into a new server with the same Object store, on which the startup tasks that use files run.
     *
     * Assertions:
     *
     * The Backup misses no original, and the restore names the Library in the log. The restored server has an ID of its own. It
     * finds the Library Unreachable, as another server uses its files, and the bucket stays as it was, while the original server
     * still reads from it. Once the restored server takes the Library over, it renders the Edit again and purges the marked
     * asset. The original server finds that at its next check, and uses the files no more, until it takes the Library over in
     * turn: it then renders its Edit again too, as the restored server has replaced the edited images.
     *
     * Edge cases:
     *
     * The asset of the unfinished import is gone from the restored server, but its files stay in the bucket: the original server
     * may have no other copy of the photo. An import that the restored server itself leaves unfinished after the takeover is
     * discarded with its files.
     */
    val library = testContext.repository
    val List(edited, marked, unfinished, plain) = List.fill(4)(imported()): @unchecked
    testApp.service.assetEdit.save(edited.persistedId, 0, EditRecipe.Identity.copy(exposure = 0.4), admin)
    soon(testContext.storedAsset(edited.persistedId).map(_.editRev) shouldBe Some(1))
    def set(asset: Asset, columns: String): Unit =
      testApp.txManager.withTransaction(update(s"UPDATE asset SET $columns WHERE id = ?", asset.persistedId))
    set(marked, "is_recycled = TRUE, is_purged = TRUE")
    set(unfinished, "is_pipeline_processed = FALSE")

    // Libraries of other suites are on This server, whose directory is deleted between the tests
    Files.createDirectories(storeOf(testApp.config))
    val destination = directory("backups")
    val backups = new BackupService(testApp)
    backups.save(entered(destination))
    completed(backups.start())
    backups.status.lastEnded.map(run => (run.outcome, run.missingFiles)) shouldBe
      Some((Some(BackupOutcome.Succeeded), Some(0)))
    set(unfinished, "is_pipeline_processed = TRUE")

    val before = allOf(library.persistedId).toSet
    def filesOf(asset: Asset): Set[String] = before.filter(_.contains(asset.persistedId))
    def editedImages(rev: Int): Set[String] =
      AssetImage.editedAt(rev).map(image => testContext.storedName(image.kind, edited.persistedId, image.suffix)).toSet
    editedImages(1).subsetOf(before) shouldBe true

    withNewServer {
      server =>
        val warnings =
          LoggedLine.during(ServerRestore(server, Backup.allIn(destination).head.path).run()).filter(_.level == Level.WARN)
        warnings.count(_.message.contains(library.name)) shouldBe 1

        val restored = TestAltitudeApp.build(server, objectStore)
        try {
          val restoredStores = TestAltitudeApp.fileStoresOf(restored)
          restoredStores.start()
          restored.service.library.pruneDanglingAssets()
          restored.service.library.requeuePurgePending()
          restored.service.editRender.requeuePendingRenders()

          soon(restoredStores.stateOf(library) should not be StorageState.NotChecked)
          // Nothing signals that a delete does not happen; one that is due is over well within this
          Thread.sleep(1000)
          allOf(library.persistedId).toSet shouldBe before
          restoredStores.stateOf(library) should matchPattern { case StorageState.Unreachable(Reason.OtherServer, _) => }
          restored.service.system.serverId should not be testApp.service.system.serverId
          testApp.service.fileStore.getImage(edited.persistedId, AssetImage.editedAt(1).head)
          restored.service.asset.queryAll(new Query()).records.map(_.persistedId) should not contain unfinished.persistedId
          restored.service.asset.getPurgePending().map(_.persistedId) shouldBe List(marked.persistedId)

          restoredStores.takeOver(library)
          soon(allOf(library.persistedId).toSet shouldBe before -- editedImages(1) -- filesOf(marked) ++ editedImages(2))
          filesOf(unfinished) should not be empty

          restored.txManager.withTransaction(
            update("UPDATE asset SET is_pipeline_processed = FALSE WHERE id = ?", plain.persistedId))
          restored.service.library.pruneDanglingAssets()
          allOf(library.persistedId).filter(_.contains(plain.persistedId)) shouldBe empty

          fileStores.whileOut {
            intercept[ObjectStoreException](testApp.service.fileStore.openOriginal(edited.persistedId))
            soon(isUnreachable() shouldBe true)
          }
          soon {
            fileStores.checkAgain()
            fileStores.stateOf(library) should matchPattern { case StorageState.Unreachable(Reason.OtherServer, _) => }
          }
        } finally TestAltitudeApp.shutDown(restored)
    }

    fileStores.takeOver(library)
    soon {
      val rev = testContext.storedAsset(edited.persistedId).map(_.editRev).get
      allOf(library.persistedId)
        .filter(name => List("/preview/", "/display/").exists(name.contains) && name.contains("-r"))
        .toSet shouldBe
        editedImages(rev)
    }
  }
}
