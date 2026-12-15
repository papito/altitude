package altitude.core.integration

import java.nio.file.Files
import java.nio.file.Path
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.NotFoundException
import altitude.core.StorageException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AssetWithData
import altitude.core.models.MimedPreviewData

@DoNotDiscover class FileStoreServiceTests(override val testApp: Altitude) extends IntegrationTestCore {

  test("Imported asset has binary preview and data stored on the file system") {

    /**
     * Setup:
     *
     * One asset over a random image, imported through the pipeline.
     *
     * Assertions:
     *
     * The file store holds a non-empty WebP preview and a non-empty file for it.
     */
    val asset = testContext.persistAsset()

    val assetPreview = testApp.service.fileStore.getPreviewById(asset.persistedId)
    assetPreview.data.length should be > 0
    assetPreview.mimeType shouldBe MimedPreviewData.MIME_TYPE

    val assetData = testApp.service.fileStore.getAssetById(asset.persistedId)
    assetData.data.length should be > 0
  }

  test("The file store takes a file of staging alone, and leaves any other where it is") {

    /**
     * Setup:
     *
     * A staged file, a file in a directory outside the app's data, beside the data directory so that a path through staging
     * reaches it on Windows too, where no relative path leads to another drive, and the stored original of an asset.
     *
     * Assertions:
     *
     * An asset over the file outside is refused, whether the file is named by its path or by one that leads there through
     * staging, and so is one over the other asset's original, and one over a file in a directory of staging. Each file stays as
     * it was and nothing is stored for the asset. Over the staged file, the store has the file and staging no longer does.
     *
     * Edge cases:
     *
     * Staging discards none of them either: it deletes a staged file alone.
     */
    val store = testApp.service.fileStore
    val staging = testApp.service.staging
    val staged = staging.stage(Array[Byte](1, 2, 3))
    val besideData = Path.of(testApp.dataPath).toAbsolutePath.getParent
    val outside = Files.write(Files.createTempDirectory(besideData, "altitude-outside").resolve("photo.png"), Array[Byte](4, 5))
    val kept = store.assetFile(testContext.persistAsset().persistedId)
    val below = Files.write(Files.createDirectories(staging.dir.resolve("below")).resolve("photo.png"), Array[Byte](6))
    val throughStaging = staging.dir.resolve(staging.dir.toAbsolutePath.relativize(outside.toAbsolutePath))
    val asset = testContext.makeAsset().copy(id = Some(BaseDao.genId))

    try {
      for (path <- List(outside, throughStaging, kept, below)) withClue(s"$path: ") {
        val before = Files.readAllBytes(path).toSeq
        intercept[StorageException](store.addAsset(AssetWithData(asset, path)))
        staging.discard(path)
        Files.readAllBytes(path).toSeq shouldBe before
        Files.exists(store.assetFile(asset.persistedId)) shouldBe false
      }

      store.addAsset(AssetWithData(asset, staged))
      Files.readAllBytes(store.assetFile(asset.persistedId)).toSeq shouldBe Seq[Byte](1, 2, 3)
      Files.exists(staged) shouldBe false
    } finally {
      FileUtils.deleteDirectory(outside.getParent.toFile)
      FileUtils.deleteDirectory(below.getParent.toFile)
    }
  }

  test("Purging an asset removes preview and file from file store") {

    /**
     * Setup:
     *
     * One imported asset whose files are then purged from the file store directly.
     *
     * Assertions:
     *
     * Its preview and its file are both gone.
     */
    val asset = testContext.persistAsset()

    testApp.service.fileStore.purgeAssetById(asset.persistedId)

    intercept[NotFoundException] {
      testApp.service.fileStore.getPreviewById(asset.persistedId)
    }
    intercept[NotFoundException] {
      testApp.service.fileStore.getAssetById(asset.persistedId)
    }
  }
}
