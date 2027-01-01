package altitude.core.integration

import org.scalatest.matchers.should.Matchers.*

import altitude.core.RequestContext
import altitude.core.dao.NearDuplicateDao
import altitude.core.models.Asset
import altitude.core.models.ExtractedMetadata
import altitude.core.models.NearDuplicateChoice
import altitude.core.models.NearDuplicatePair
import altitude.core.models.PerceptualHash
import altitude.core.models.SceneEmbedding
import altitude.core.models.SceneEmbeddings
import altitude.core.models.SceneModel
import altitude.core.util.Query

/** Photos that match each other by their hash, shape and content, with no import, and the pairs stored of them */
trait NearDuplicatePhotos extends Stacks {

  protected val hash: Option[PerceptualHash] = Some(PerceptualHash(Long.MinValue + 5))

  protected val embedding: SceneEmbedding = SceneEmbedding(IArray.fill(SceneModel.Dinov2.dimensions)(0.5f))

  protected def dao: NearDuplicateDao = testApp.DAO.nearDuplicate

  protected def read[A](f: => A): A = testApp.txManager.asReadOnly(f)

  protected def write[A](f: => A): A = testApp.txManager.withTransaction(f)

  /**
   * A 400x300 photo of the context Library with a hash and a DINOv2 embedding, waiting for its check. It has no file. It gets its
   * hash only once it is imported, as the import would start the check otherwise.
   */
  protected def photo(change: Asset => Asset = identity): Asset = {
    val asset = change(
      testContext
        .makeAsset(repository = Some(RequestContext.getRepository))
        .copy(width = 400, height = 300, perceptualHash = hash, sceneEmbeddings = SceneEmbeddings(dinov2 = Some(embedding))))
    val imported = testContext.insertAsset(asset.copy(perceptualHash = None))
    asset.perceptualHash.foreach(hash => set(imported, "perceptual_hash = ?", hash.bits))
    imported.copy(perceptualHash = asset.perceptualHash)
  }

  /** A [[photo]] that has had its check, so that its pairs are shown */
  protected def checkedPhoto(change: Asset => Asset = identity): Asset = {
    val asset = photo(change)
    write(dao.clearWaiting(asset.persistedId)) shouldBe 1
    asset
  }

  /** A [[checkedPhoto]] in Triage, in no folder */
  protected def triaged(change: Asset => Asset = identity): Asset =
    checkedPhoto(asset => change(asset.copy(isTriaged = true, folderId = "")))

  protected def turned(orientation: String): Asset => Asset =
    _.copy(extractedMetadata = ExtractedMetadata(Map("Exif IFD0" -> Map("Orientation" -> orientation))))

  protected def makeExternal(asset: Asset): Unit =
    set(asset, "external_folder_id = ?", testContext.insertExternalFolder("Archive").persistedId)

  /** Stores the pairs, with nothing else of the first asset's pairs that is not dismissed */
  protected def pair(asset: Asset, others: (Asset, Double)*): Unit =
    write(dao.replacePairs(asset.persistedId, others.map((other, score) => other.persistedId -> score).toMap))

  protected def set(asset: Asset, assignment: String, values: Any*): Unit =
    write(update(s"UPDATE asset SET $assignment WHERE id = ?", values :+ asset.persistedId*))

  /** Every pair of the context Library, with its score and whether it is dismissed */
  protected def stored: Set[(Set[String], Double, Boolean)] =
    read(dao.query(new Query())).records.map {
      case NearDuplicatePair(assetId, otherAssetId, score, isDismissed) => (Set(assetId, otherAssetId), score, isDismissed)
    }.toSet

  protected def choice(keep: Asset, trash: Asset*): NearDuplicateChoice = NearDuplicateChoice(keep.persistedId, ids(trash*))
}
