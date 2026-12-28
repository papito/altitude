package altitude.core.unit

import altitude.test.TestFocus
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt

import altitude.core.util.AssetNumbers

@DoNotDiscover class AssetNumbersTests extends AnyFunSuite with TestFocus {

  test("Each asset gets a number of its own and keeps it, whatever is numbered at the same time") {

    /**
     * Setup:
     *
     * 20,000 asset IDs, each numbered by four threads at once, in different orders.
     *
     * Assertions:
     *
     * All threads get the same number for an asset, and it is the one that is found afterwards. The numbers run from 0 without a
     * gap.
     *
     * Edge cases:
     *
     * An asset that nobody numbered is not found.
     */
    val ids = List.fill(20000)(UUID.randomUUID.toString)
    val numbers = AssetNumbers()

    val orders = List(ids, ids.reverse, ids.sorted, ids.sorted.reverse)
    val told = Await.result(Future.traverse(orders)(order => Future(order.map(id => id -> numbers.numberOf(id)).toMap)), 1.minute)

    told.distinct should have size 1
    ids.map(numbers.find) shouldBe ids.map(told.head)
    told.head.values.toList.sorted shouldBe ids.indices.toList
    numbers.find(UUID.randomUUID.toString) shouldBe AssetNumbers.NONE
  }
}
