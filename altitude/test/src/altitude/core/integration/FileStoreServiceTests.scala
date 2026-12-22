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

  test("The file store accepts staged files and leaves files from other locations untouched") {

    /**
     * Setup:
     *
     * A staged file, a file in a subdirectory of staging, another asset's stored original, and a file outside the data directory
     * but on the same drive, since Windows has no relative paths between drives.
     *
     * Assertions:
     *
     * The store refuses the outside file (by its direct path or through staging), the other asset's original, and the file in the
     * staging subdirectory. Each file is unchanged, and nothing is stored. Adding the staged file moves it into the store.
     *
     * Edge cases:
     *
     * Staging does not discard the refused files either: it deletes only staged files.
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
}
