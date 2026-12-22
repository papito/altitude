package altitude.core.unit

import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.service.FaceDetectionService
import altitude.core.service.FaceRecognitionService
import altitude.core.service.FaceRecognitionService.MergeCandidate

/** Who a merge suggestion names, on average faces in a plane of the embedding space, `degrees` away from the viewed person's */
@DoNotDiscover class MergeSuggestionRuleTests extends AnyFunSuite {

  private def averageFace(degrees: Double): Array[Float] =
    val v = new Array[Float](FaceDetectionService.EMBEDDING_DIMENSIONS)
    v(0) = Math.cos(Math.toRadians(degrees)).toFloat
    v(1) = Math.sin(Math.toRadians(degrees)).toFloat
    v

  private def candidate(id: String, degrees: Double, isNamed: Boolean = false): MergeCandidate =
    MergeCandidate(id, isNamed, averageFace(degrees))

  /** The suggestions at a threshold of 0.6, a turn of 66.4 degrees, for a person whose average face is at 0 degrees */
  private def suggested(
      candidates: List[MergeCandidate],
      isNamed: Boolean = false,
      ruledOut: Set[String] = Set.empty): List[String] =
    FaceRecognitionService.mergeSuggestions(averageFace(0), isNamed, candidates, distanceThreshold = 0.6, limit = 5)(
      _.intersect(ruledOut))

  test("People within the distance threshold are suggested, closest first") {

    /**
     * Setup:
     *
     * Candidates at 66, 67, 10 and 40 degrees, in that order: distances of 0.593, 0.609, 0.015 and 0.234.
     *
     * Assertions:
     *
     * The suggestions run from the closest, at 10 degrees, to the one just inside the threshold, at 66.
     *
     * Edge cases:
     *
     * The candidate just outside the threshold, at 67 degrees, is not suggested.
     */
    suggested(List(candidate("inside", 66), candidate("outside", 67), candidate("closest", 10), candidate("near", 40))) shouldBe
      List("closest", "near", "inside")
  }

  test("Two named people are never suggested to each other") {

    /**
     * Setup:
     *
     * A named and an unnamed candidate, both within the threshold.
     *
     * Assertions:
     *
     * A named person is suggested the unnamed candidate alone, and an unnamed person both.
     */
    val candidates = List(candidate("named", 10, isNamed = true), candidate("unnamed", 20))
    suggested(candidates, isNamed = true) shouldBe List("unnamed")
    suggested(candidates) shouldBe List("named", "unnamed")
  }

  test("The next closest take the place of the people ruled out, up to five suggestions") {

    /**
     * Setup:
     *
     * Seven candidates within the threshold, ten degrees and less apart, of whom the closest is ruled out.
     *
     * Assertions:
     *
     * The suggestions are the five closest of the rest, and the seventh is left out.
     */
    val ids = (1 to 7).map(_.toString).toList
    suggested(ids.map(id => candidate(id, id.toDouble * 8)), ruledOut = Set("1")) shouldBe List("2", "3", "4", "5", "6")
  }
}
