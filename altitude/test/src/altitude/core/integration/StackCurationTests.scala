package altitude.core.integration

import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.RestoreResult

/** Curation's Stack, which keeps every frame of a set, and its Undo */
@DoNotDiscover class StackCurationTests(override val testApp: Altitude) extends Stacks with BurstFrames {
  import BurstFrames.*

  private def curation = testApp.service.curation

  /** Imports frames of one Sequence, taken a second apart, and answers them as they are stored */
  private def burst(count: Int): List[Asset] =
    (0 until count).toList
      .map(n => importFrame(frame(n), taken = Some(takenAt(n)), model = Some(MODEL)))
      .map(now)

  test("Stacking a Curation set takes it out of the queue, and its Undo puts back the Sequence and ends the Stack") {

    /**
     * Setup:
     *
     * A Sequence of three frames. Its last is made the primary.
     *
     * Assertions:
     *
     * Nothing is recycled. Triage shows the last frame alone, the queue is empty, and the outcome names the Sequence that each
     * frame left. After the Undo the frames are in their Sequence and in no Stack.
     *
     * Edge cases:
     *
     * An Undo sent twice changes nothing more.
     */
    val frames = burst(3)
    val sequenceId = frames.last.sequenceId.get

    val outcome = curation.stack(frames.last.persistedId, ids(frames*), Some(sequenceId))
    outcome.recycled shouldBe empty
    outcome.sequenceOf shouldBe frames.map(_.persistedId -> sequenceId).toMap
    stackWith(frames.last) shouldBe List(frames.last, frames.head, frames(1)).map(_.persistedId)
    curation.countQueue() shouldBe 0
    requireStacksHold()

    for (_ <- 1 to 2) {
      curation.reopen(outcome.undo) shouldBe RestoreResult(Set.empty, Set.empty)
      frames.map(now).map(frame => (frame.sequenceId, frame.stackPrimaryId)) shouldBe List.fill(3)((Some(sequenceId), None))
    }
    curation.countQueue() shouldBe 1
  }

  test("The Undo of a Stack made in Curation puts back the Stacks that its frames were in") {

    /**
     * Setup:
     *
     * Four frames and an asset that is none, all in Triage. The first two frames are a Stack, and the third is hidden by the
     * asset. Curation stacks the four under the second.
     *
     * Assertions:
     *
     * The second frame hides the others, and the asset is in no Stack. After the Undo each is as it was before.
     *
     * Edge cases:
     *
     * A Stack changed since is left as it is: with another primary the Undo ends nothing. Of an earlier primary that has been
     * recycled since, the frame it hid is on its own.
     */
    val frames = burst(4)
    val List(first, second, third, _) = frames: @unchecked
    val other = testContext.insertAsset(testContext.makeAsset(isTriaged = true))
    def stackedBefore(): Unit = { stacked(first, second); stacked(other, third) }
    def pointers: List[Option[String]] = (frames :+ other).map(primaryOf)
    def stackSet(): String = curation.stack(second.persistedId, ids(frames*), sequenceId = None).undo

    stackedBefore()
    val before = pointers
    val undo = stackSet()
    pointers shouldBe List(Some(second.persistedId), None, Some(second.persistedId), Some(second.persistedId), None)
    curation.reopen(undo)
    pointers shouldBe before

    val undoOfChanged = stackSet()
    testApp.service.stack.makePrimary(first.persistedId)
    val changed = pointers
    curation.reopen(undoOfChanged)
    pointers shouldBe changed

    testApp.service.stack.unstack(ids(frames*))
    stackedBefore()
    val undoWithoutOther = stackSet()
    testApp.service.library.recycleAssets(ids(other))
    curation.reopen(undoWithoutOther)
    (frames.map(primaryOf)) shouldBe List(None, Some(first.persistedId), None, None)
  }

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

  test("A set that cannot be stacked whole is refused and left as it was") {

    /**
     * Setup:
     *
     * A Sequence of two frames. One frame is moved to a Triaged folder. Then, with both in it, another account that holds Curate
     * own alone asks.
     *
     * Assertions:
     *
     * Each time the set is refused, no frame is stacked, and both are still in their Sequence.
     */
    val frames = burst(2)
    def requireUnchanged(): Unit =
      frames.map(now).foreach(frame => (frame.sequenceId, frame.stackPrimaryId) shouldBe (frames.last.sequenceId, None))
    def stackSet(): Unit =
      curation.stack(frames.head.persistedId, ids(frames*), frames.last.sequenceId): Unit

    val folder = testApp.service.folder.add("sorting", fromTriage = true).persistedId
    testApp.service.library.moveAssetsToFolder(ids(frames.head), folder)
    an[IllegalOperationException] should be thrownBy stackSet()
    requireUnchanged()

    testApp.service.library.moveAssetsToFolder(ids(frames*), folder)
    val curator = testContext.persistUser(Some(testContext.makeUser().copy(accountType = AccountType.User)))
    switchContextUser(curator)
    a[ForbiddenException] should be thrownBy RequestContext.permissions.withValue(Permissions.of(Permission.CurateOwn))(
      stackSet())
    requireUnchanged()
  }
}
