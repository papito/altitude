package altitude.core.util

import java.util.Arrays
import java.util.BitSet
import java.util.stream.IntStream

object AssetNumberSet:

  /** Takes at least one number, and none twice */
  def apply(numbers: Array[Int]): AssetNumberSet =
    val highest = numbers.max
    if numbers.length <= highest / Integer.SIZE then Few(numbers.sorted)
    else
      val bits = BitSet(highest + 1)
      numbers.foreach(bits.set)
      Many(bits)

  def union(sets: Iterable[AssetNumberSet]): BitSet =
    val all = BitSet()
    sets.foreach(_.addTo(all))
    all

  def intersection(some: BitSet, others: BitSet): BitSet =
    val both = some.clone.asInstanceOf[BitSet]
    both.and(others)
    both

  private class Few(sorted: Array[Int]) extends AssetNumberSet:
    def contains(number: Int): Boolean = Arrays.binarySearch(sorted, number) >= 0

    def addTo(others: BitSet): Unit = sorted.foreach(others.set)

    def countIn(others: BitSet): Int = sorted.count(others.get)

    def numbersIn(others: BitSet): IntStream = Arrays.stream(sorted).filter(others.get(_))

  private class Many(bits: BitSet) extends AssetNumberSet:
    def contains(number: Int): Boolean = bits.get(number)

    def addTo(others: BitSet): Unit = others.or(bits)

    def countIn(others: BitSet): Int = intersection(bits, others).cardinality

    def numbersIn(others: BitSet): IntStream = intersection(bits, others).stream

sealed trait AssetNumberSet:
  def contains(number: Int): Boolean

  def addTo(others: BitSet): Unit

  def countIn(others: BitSet): Int

  def numbersIn(others: BitSet): IntStream
