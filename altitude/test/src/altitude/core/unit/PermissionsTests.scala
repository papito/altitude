package altitude.core.unit

import altitude.test.TestFocus
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.{ an, be, should, shouldBe, thrownBy }

import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.util.JsonCodec

@DoNotDiscover class PermissionsTests extends funsuite.AnyFunSuite with TestFocus {

  test("Permissions are in the order shown in the UI, each on its own bit") {

    /**
     * Setup:
     *
     * The eleven Permissions.
     *
     * Assertions:
     *
     * They are in the UI's order, on bits 0 to 10. The bitmask is stored, so a bit never moves.
     *
     * Edge cases:
     *
     * Manage metadata, on the highest bit, is listed after Edit metadata.
     */
    Permission.values.toList.map(p => p -> p.bit) shouldBe List(
      Permission.Import -> 0,
      Permission.CurateOwn -> 1,
      Permission.CurateAll -> 2,
      Permission.Organize -> 3,
      Permission.EditMetadata -> 4,
      Permission.ManageMetadata -> 10,
      Permission.CreateUsers -> 5,
      Permission.CreateGuests -> 6,
      Permission.Recycle -> 7,
      Permission.Purge -> 8,
      Permission.EditImages -> 9
    )
  }

  test("A Permission set encodes as a bitmask and rejects unknown bits") {

    /**
     * Setup:
     *
     * Import and Purge, every Permission, none, and masks with a bit no Permission has.
     *
     * Assertions:
     *
     * Import and Purge are the mask 257, holding and listing exactly those two. Every Permission is 2047 and none is an empty 0.
     * A set's JSON is its bare mask and reads back as the same set.
     *
     * Edge cases:
     *
     * A mask with bit 11 set, and a negative one, are refused.
     */
    val importAndPurge = Permissions.of(Permission.Import, Permission.Purge)

    importAndPurge.mask shouldBe 257
    importAndPurge.has(Permission.Import) shouldBe true
    importAndPurge.has(Permission.Recycle) shouldBe false
    importAndPurge.toList shouldBe List(Permission.Import, Permission.Purge)

    Permissions.all.mask shouldBe 2047
    Permissions.none.mask shouldBe 0
    Permissions.none.isEmpty shouldBe true

    JsonCodec.write(importAndPurge) shouldBe "257"
    JsonCodec.read[Permissions]("257") shouldBe importAndPurge

    an[IllegalArgumentException] should be thrownBy Permissions(2048)
    an[IllegalArgumentException] should be thrownBy Permissions(-1)
  }
}
