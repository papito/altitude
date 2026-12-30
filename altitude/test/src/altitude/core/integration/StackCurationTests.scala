package altitude.core.integration

import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.models.Asset

/** What a Curation outcome and its Undo do to a Stack */
@DoNotDiscover class StackCurationTests(override val testApp: Altitude) extends Stacks with BurstFrames {
  import BurstFrames.*

  private def curation = testApp.service.curation

  /** Imports frames of one Sequence, taken a second apart, and answers them as they are stored */
  private def burst(count: Int): List[Asset] =
    (0 until count).toList
      .map(n => importFrame(frame(n), taken = Some(takenAt(n)), model = Some(MODEL)))
      .map(now)

  test("Resolving a Sequence whose Stack loses its primary hands the Stack to a kept frame, out of the Sequence") {

    /**
     * Setup:
     *
     * A Sequence of three frames in one Stack. The primary is recycled and the two others are kept.
     *
     * Assertions:
     *
     * The first of the kept frames is the primary of the other, and neither is in the Sequence.
     *
     * Edge cases:
     *
     * The Undo puts all three back in the Sequence. The Stack stays with its new primary, and the old one is on its own.
     */
    val frames = burst(3)
    val List(first, second, third) = frames: @unchecked
    val sequenceId = frames.last.sequenceId
    stacked(frames*)

    val outcome = curation.resolve(keepIds = ids(second, third), recycleIds = ids(first), sequenceId)
    (outcome.recycled, outcome.sequenceOf.keySet) shouldBe (ids(first), ids(second, third))
    stackWith(second) shouldBe List(second, third).map(_.persistedId)
    List(second, third).map(now).flatMap(_.sequenceId) shouldBe Nil

    curation.reopen(outcome.undo)
    frames.map(now).map(_.sequenceId) shouldBe List.fill(3)(sequenceId)
    frames.map(primaryOf) shouldBe List(None, None, Some(second.persistedId))
  }
}
