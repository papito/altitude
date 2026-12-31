package altitude.core.integration

import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.RequestContext
import altitude.core.dao.NearDuplicateDao
import altitude.core.models.Asset
import altitude.core.models.ExtractedMetadata
import altitude.core.models.Picture
import altitude.core.models.SceneEmbeddings

@DoNotDiscover class NearDuplicateDaoTests(override val testApp: Altitude) extends IntegrationTestCore with NearDuplicatePhotos {

  private def checkedPhoto(): Asset = {
    val asset = photo()
    write(dao.clearWaiting(asset.persistedId)) shouldBe 1
    asset
  }

  private def makeExternal(asset: Asset): Unit =
    set(asset, "external_folder_id = ?", testContext.insertExternalFolder("Archive").persistedId)

  private def turned(orientation: String): Asset => Asset =
    _.copy(extractedMetadata = ExtractedMetadata(Map("Exif IFD0" -> Map("Orientation" -> orientation))))

  /** Stores the pair, with nothing else of the first asset's pairs that is not dismissed */
  private def pair(asset: Asset, others: (Asset, Double)*): Unit =
    write(dao.replacePairs(asset.persistedId, others.map((other, score) => other.persistedId -> score).toMap))

  test("The candidates are the photos of the Library that can be compared, at their upright size") {

    /**
     * Setup:
     *
     * A photo stored upright, one stored on its side by its EXIF Orientation, one stored upside down, and one in the Trash.
     * Beside them, one asset for each reason to be left out: no hash, no DINOv2 embedding, a video, purged, External, not
     * completed, and in another Library. The one in the Trash is the largest, and each of the others is larger than the one
     * before.
     *
     * Assertions:
     *
     * Only the four are candidates, with their hash. The one on its side has its width and height swapped. The largest comes
     * first, but the one in the Trash last.
     *
     * Edge cases:
     *
     * The photo in the Trash is a candidate, or a copy that is checked before its restore would never be paired with it.
     */
    val upright = photo()
    val onItsSide = photo(turned("Right side, top (Rotate 90 CW)").andThen(_.copy(width = 500)))
    val upsideDown = photo(turned("Bottom, right side (Rotate 180)").andThen(_.copy(width = 600)))
    val trashed = photo(_.copy(width = 700))
    set(trashed, "is_recycled = TRUE")
    photo(_.copy(perceptualHash = None))
    photo(_.copy(sceneEmbeddings = SceneEmbeddings()))
    photo(_.copy(durationMs = Some(1000)))
    set(photo(), "is_recycled = TRUE, is_purged = TRUE")
    makeExternal(photo())
    set(photo(), "is_pipeline_processed = FALSE")
    val library = RequestContext.getRepository
    switchContextRepo(testContext.persistRepository())
    photo()
    switchContextRepo(library)

    def picture(asset: Asset, width: Int, height: Int) = Picture(asset.persistedId, "image", width, height, None, hash)
    read(dao.getCandidates) shouldBe List(
      picture(upsideDown, 600, 300),
      picture(onItsSide, 300, 500),
      picture(upright, 400, 300),
      picture(trashed, 700, 300)
    )
  }

  test("An asset waits for its check until its flag is cleared") {

    /**
     * Setup:
     *
     * Two new photos, one with no hash, one in the Trash, one that is not completed, and one in another Library. Each of the
     * first four is larger than the one before.
     *
     * Assertions:
     *
     * The two photos and the one with no hash wait, the largest first. Once the flag of one is cleared, only the others do.
     *
     * Edge cases:
     *
     * The asset in the Trash keeps its flag, and waits again once it is live.
     */
    val library = RequestContext.getRepository
    val (first, second, unhashed, trashed, unfinished) =
      (
        photo(),
        photo(_.copy(width = 500)),
        photo(_.copy(width = 600, perceptualHash = None)),
        photo(_.copy(width = 700)),
        photo())
    set(trashed, "is_recycled = TRUE")
    set(unfinished, "is_pipeline_processed = FALSE")
    switchContextRepo(testContext.persistRepository())
    val elsewhere = photo()
    switchContextRepo(library)

    read(dao.getWaiting) shouldBe List(unhashed, second, first).map(_.persistedId)

    write(dao.clearWaiting(first.persistedId)) shouldBe 1
    write(dao.clearWaiting(elsewhere.persistedId)) shouldBe 0
    set(trashed, "is_recycled = FALSE")
    read(dao.getWaiting) shouldBe List(trashed, unhashed, second).map(_.persistedId)
  }

  test("Embeddings are read for the assets asked for that have one") {

    /**
     * Setup:
     *
     * Two photos with a DINOv2 embedding, and one without.
     *
     * Assertions:
     *
     * A read of one of the two and the one without returns the first alone, with its embedding.
     */
    val (asked, bare) = (photo(), photo(_.copy(sceneEmbeddings = SceneEmbeddings())))
    photo()

    read(dao.getEmbeddings(ids(asked, bare))) shouldBe Map(asked.persistedId -> embedding)
  }

  test("A new check replaces an asset's pairs, except the dismissed ones") {

    /**
     * Setup:
     *
     * Four photos. The first is paired with the second and the third, and the third with the fourth. The set of the first and the
     * second is dismissed, then the first is checked again and now matches the second and the fourth.
     *
     * Assertions:
     *
     * The dismissed pair keeps its score and stays dismissed, and is known from either of its assets. The pair with the third is
     * gone, the one with the fourth is new, and the pair of the third and fourth is as it was.
     *
     * Edge cases:
     *
     * A dismissal marks only pairs with both assets in the set.
     */
    val List(a, b, c, d) = List.fill(4)(photo()): @unchecked
    pair(a, b -> 1.5, c -> 2.5)
    pair(d, c -> 3.5)
    write(dao.dismiss(ids(a, b))) shouldBe 1

    pair(a, b -> 9, d -> 4.5)

    stored shouldBe Set((ids(a, b), 1.5, true), (ids(a, d), 4.5, false), (ids(c, d), 3.5, false))
    read(dao.getDismissed(a.persistedId)) shouldBe ids(b)
    read(dao.getDismissed(b.persistedId)) shouldBe ids(a)
    read(dao.getDismissed(c.persistedId)) shouldBe empty
  }

  test("The pairs to show leave out dismissed, less alike and unavailable copies") {

    /**
     * Setup:
     *
     * A checked photo paired with others: one at the highest score to show, one above it, one dismissed, one waiting for a check,
     * one in the Trash, one External and one in its Stack. Another Library has a pair of its own.
     *
     * Assertions:
     *
     * Only the pair at the highest score is shown, with the owner, the Triage state and the type of each copy.
     *
     * Edge cases:
     *
     * Two photos that one other hides in its Stack are not shown either, though neither names the other.
     */
    val library = RequestContext.getRepository
    switchContextRepo(testContext.persistRepository())
    pair(checkedPhoto(), checkedPhoto() -> 1)
    switchContextRepo(library)
    val List(kept, alike, unlike, dismissed, waiting, trashed, external, hidden, alsoHidden) =
      List.fill(9)(checkedPhoto()): @unchecked
    pair(kept, List(alike -> 4.0, unlike -> 4.1) ++ List(dismissed, waiting, trashed, external, hidden).map(_ -> 1.0)*)
    pair(alsoHidden, hidden -> 1)
    write(dao.dismiss(ids(kept, dismissed))) shouldBe 1
    set(waiting, "needs_duplicate_check = TRUE")
    set(trashed, "is_recycled = TRUE")
    makeExternal(external)
    List(hidden, alsoHidden).foreach(set(_, "stack_primary_id = ?", kept.persistedId))

    val shown = read(dao.getShown(maxScore = 4))

    def copyOf(asset: Asset) =
      NearDuplicateDao.Copy(asset.persistedId, asset.ownerUserId, isTriaged = false, asset.assetType)
    shown.map(pair => Set(pair.copy, pair.other)) shouldBe List(Set(copyOf(kept), copyOf(alike)))
  }
}
