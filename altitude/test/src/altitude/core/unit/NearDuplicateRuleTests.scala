package altitude.core.unit

import altitude.test.TestContext
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.models.PerceptualHash
import altitude.core.models.Picture
import altitude.core.models.SceneEmbedding
import altitude.core.models.SceneModel
import altitude.core.util.NearDuplicateRule

@DoNotDiscover class NearDuplicateRuleTests extends AnyFunSuite {

  private val hash = PerceptualHash(0x5a5a_f00f_1234_abcdL)

  private val picture = Picture("asset-1", "image", 4000, 3000, durationMs = None, perceptualHash = Some(hash))

  private val embedding = SceneEmbedding(IArray.tabulate(SceneModel.Dinov2.dimensions)(i => if i == 0 then 1f else 0f))

  private def flipped(mask: Long): Option[PerceptualHash] = Some(PerceptualHash(hash.bits ^ mask))

  test("Pictures are candidates when their shapes are within 1% and their hashes at most 4 bits apart") {

    /**
     * Setup:
     *
     * A 4000x3000 picture, and others that differ from it in size or hash, on each side of the two limits.
     *
     * Assertions:
     *
     * Another size of the same shape is a candidate, and so is a shape or a hash just inside its limit. One just outside is not.
     * The order of the two pictures does not matter.
     *
     * Edge cases:
     *
     * The picture turned on its side is another shape. The highest bit of a hash, its sign, counts as any other.
     */
    val cases = List(
      ("same", picture, true),
      ("smaller", picture.copy(width = 400, height = 300), true),
      ("wider, inside", picture.copy(width = 4040), true),
      ("wider, outside", picture.copy(width = 4041), false),
      ("taller, inside", picture.copy(height = 3030), true),
      ("taller, outside", picture.copy(height = 3031), false),
      ("turned", picture.copy(width = 3000, height = 4000), false),
      ("4 bits", picture.copy(perceptualHash = flipped(0x8000_0000_0000_0007L)), true),
      ("5 bits", picture.copy(perceptualHash = flipped(0x8000_0000_0000_000fL)), false)
    )
    cases.foreach {
      (name, other, expected) =>
        withClue(name) {
          NearDuplicateRule.isCandidate(picture, other) shouldBe expected
          NearDuplicateRule.isCandidate(other, picture) shouldBe expected
        }
    }
  }

  test("Pictures have similar content from a DINOv2 similarity of 0.96") {

    /**
     * Setup:
     *
     * An embedding, and others at a similarity to it just above and just below 0.96.
     *
     * Assertions:
     *
     * Only the one above is similar, in either order.
     */
    List(0.961 -> true, 0.959 -> false).foreach {
      (cosine, expected) =>
        val other = TestContext.atCosine(embedding, cosine, seed = 1)
        withClue(cosine) {
          NearDuplicateRule.isSimilar(Some(embedding), Some(other)) shouldBe expected
          NearDuplicateRule.isSimilar(Some(other), Some(embedding)) shouldBe expected
        }
    }
  }

  test("A picture without dimensions, a hash or an embedding matches nothing") {

    /**
     * Setup:
     *
     * Pictures with no width, no height, neither, or no hash, and a missing embedding.
     *
     * Assertions:
     *
     * None matches a complete picture, in either order.
     *
     * Edge cases:
     *
     * Two pictures that lack the same thing do not match each other either.
     */
    val incomplete = List(
      picture.copy(width = 0),
      picture.copy(height = 0),
      picture.copy(width = 0, height = 0),
      picture.copy(perceptualHash = None)
    )
    incomplete.foreach {
      other =>
        withClue(other) {
          NearDuplicateRule.isCandidate(picture, other) shouldBe false
          NearDuplicateRule.isCandidate(other, picture) shouldBe false
          NearDuplicateRule.isCandidate(other, other) shouldBe false
        }
    }
    NearDuplicateRule.isSimilar(Some(embedding), None) shouldBe false
    NearDuplicateRule.isSimilar(None, Some(embedding)) shouldBe false
    NearDuplicateRule.isSimilar(None, None) shouldBe false
  }
}
