package altitude.core.unit

import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.models.AccountSnapshot
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.util.StackRule
import altitude.core.util.StackRule.Change
import altitude.core.util.StackRule.Place

/** The pure rule that keeps Stacks whole as assets move, on hand-built assets */
@DoNotDiscover class StackRuleTests extends AnyFunSuite {
  private val here = Place("here", isTriaged = false)
  private val there = Place("there", isTriaged = false)
  private val inTriage = Place("here", isTriaged = true)

  private def asset(id: String, primary: Option[String] = None, taken: Option[Int] = None): Asset =
    Asset(
      id = Some(id),
      ownerUserId = "u",
      originalOwner = AccountSnapshot("u", "U", "u", "u@example.com"),
      assetType = AssetType("image", "jpeg", "image/jpeg"),
      fileName = s"$id.jpg",
      checksum = id,
      sizeBytes = 10,
      folderId = here.folderId,
      originalCreatedAt = taken.map(LocalDateTime.of(2024, 6, 1, 12, 0, _)),
      stackPrimaryId = primary
    )

  // A Stack in `here`. By Date Taken the order is late, early; the asset with no date is last whatever its ID
  private val primary = asset("p")
  private val early = asset("late-id", Some("p"), taken = Some(1))
  private val late = asset("early-id", Some("p"), taken = Some(9))
  private val undated = asset("a-first-id", Some("p"))

  test("A move keeps a Stack together, or takes the asset that parts from it out") {

    /**
     * Setup:
     *
     * A Stack of a primary and three hidden assets in one folder, two of them with a Date Taken. Moves of all of it, of the
     * primary alone, of a hidden asset alone, of the primary with one hidden asset, and of the two apart.
     *
     * Assertions:
     *
     * Moved together, nothing changes. A hidden asset that goes elsewhere, out of Triage or to another folder, names no primary
     * any more. Where the primary goes, the earliest taken of those left behind becomes the primary of the rest.
     *
     * Edge cases:
     *
     * An asset moved into the folder that it is in stays in its Stack. One that leaves the live assets keeps its primary, for its
     * restore. The last asset left behind names none. An asset with no date is after every dated one, whatever its ID.
     */
    def moved(assets: Asset*)(to: Asset => Option[Place]): Change = {
      val ids = assets.map(_.persistedId).toSet
      val left = List(early, late, undated).filterNot(asset => ids(asset.persistedId)).filter(_ => ids("p"))
      StackRule.settle(assets.toList, left, to)
    }
    val unchanged = Change(Set.empty, Map.empty)
    val handedToEarly = Map("late-id" -> None, "early-id" -> Some("late-id"), "a-first-id" -> Some("late-id"))

    moved(primary, early, late, undated)(_ => Some(there)) shouldBe unchanged
    moved(primary, early, late, undated)(_ => None) shouldBe unchanged
    moved(primary)(_ => Some(here)) shouldBe unchanged
    moved(early)(_ => Some(here)) shouldBe unchanged
    moved(early)(_ => None) shouldBe unchanged

    moved(early)(_ => Some(there)) shouldBe Change(Set("late-id"), Map.empty)
    moved(early)(_ => Some(inTriage)) shouldBe Change(Set("late-id"), Map.empty)

    moved(primary)(_ => Some(there)) shouldBe Change(Set.empty, handedToEarly)
    moved(primary)(_ => None) shouldBe Change(Set.empty, handedToEarly)
    moved(primary, early)(_ => Some(there)) shouldBe Change(Set.empty, Map("early-id" -> None, "a-first-id" -> Some("early-id")))
    moved(primary, early, late)(asset => Option.when(asset != primary)(there)) shouldBe
      Change(Set("late-id", "early-id"), Map("a-first-id" -> None))
  }

  test("An asset comes back into its Stack only beside its primary") {

    /**
     * Setup:
     *
     * A hidden asset that comes back to its folder, with its primary live there, live elsewhere, hidden by another primary, gone,
     * or coming back in the same call.
     *
     * Assertions:
     *
     * It keeps its primary where that is live beside it or comes back beside it, and names none in every other case, so that no
     * live asset is hidden by one that does not show.
     */
    def returns(back: Asset*)(primaries: Asset*): Set[String] = StackRule.returning(back.toList, primaries.toList, Place.of)

    returns(early)(primary) shouldBe Set.empty
    returns(primary, early)() shouldBe Set.empty
    returns(early)(primary.copy(folderId = "there")) shouldBe Set("late-id")
    returns(early)(primary.copy(isTriaged = true)) shouldBe Set("late-id")
    returns(early)(primary.copy(stackPrimaryId = Some("other"))) shouldBe Set("late-id")
    returns(early)() shouldBe Set("late-id")
  }
}
