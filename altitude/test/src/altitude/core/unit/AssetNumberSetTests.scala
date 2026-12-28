package altitude.core.unit

import altitude.test.TestFocus
import java.util.BitSet
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.util.AssetNumberSet

@DoNotDiscover class AssetNumberSetTests extends AnyFunSuite with TestFocus {

  test("A set holds and counts its numbers, whether they are many or few") {

    /**
     * Setup:
     *
     * Four sets, each made from numbers in descending order: every third number, every hundredth, 0 alone, and one high number
     * alone. The numbers to compare them with are the even ones below 50,000, so some sets reach further.
     *
     * Assertions:
     *
     * Each set contains its own numbers, but not the ones that follow them. It counts and finds the numbers that it shares with
     * the even ones. The union of the sets has the numbers of them all.
     */
    val others = (0 until 50000 by 2).toSet
    val otherBits = BitSet()
    others.foreach(otherBits.set)

    val cases = List(
      "many" -> (0 until 90000 by 3),
      "few" -> (0 until 90000 by 100),
      "the lowest number alone" -> List(0),
      "a high number alone" -> List(70000)
    )

    for ((name, numbers) <- cases) withClue(s"$name: ") {
      val set = AssetNumberSet(numbers.reverse.toArray)
      val shared = numbers.filter(others)

      numbers.flatMap(number => List(number, number + 1)).filter(set.contains) shouldBe numbers
      set.countIn(otherBits) shouldBe shared.size
      set.numbersIn(otherBits).toArray.toList shouldBe shared
    }

    AssetNumberSet.union(cases.map((_, numbers) => AssetNumberSet(numbers.toArray))).stream.toArray.toList shouldBe
      cases.flatMap(_._2).distinct.sorted
  }
}
