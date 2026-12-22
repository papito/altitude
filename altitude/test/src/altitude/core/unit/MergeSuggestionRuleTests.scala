package altitude.core.unit

import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.service.FaceDetectionService
import altitude.core.service.FaceRecognitionService

/** Who is suggested for a merge, with average faces placed `degrees` from the viewed person's */
@DoNotDiscover class MergeSuggestionRuleTests extends AnyFunSuite {

  private def averageFace(degrees: Double): Array[Float] =
    val v = new Array[Float](FaceDetectionService.EMBEDDING_DIMENSIONS)
    v(0) = Math.cos(Math.toRadians(degrees)).toFloat
    v(1) = Math.sin(Math.toRadians(degrees)).toFloat
    v

  /** Of candidates at these degrees, those suggested at a threshold of 0.6, a turn of 66.4 degrees */
  private def suggested(degrees: Double*): List[Double] =
    FaceRecognitionService
      .mergeSuggestions(
        averageFace(0),
        candidates = degrees.map(d => d.toString -> averageFace(d)).toMap,
        distanceThreshold = 0.6,
        limit = 5)
      .map(_.toDouble)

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
    suggested(66, 67, 10, 40) shouldBe List(10, 40, 66)
  }

  test("The five closest are suggested") {

    /**
     * Setup:
     *
     * Seven candidates within the threshold, from the farthest to the closest.
     *
     * Assertions:
     *
     * The suggestions are the five closest, and the two farthest are left out.
     */
    suggested(56, 48, 40, 32, 24, 16, 8) shouldBe List(8, 16, 24, 32, 40)
  }
}
