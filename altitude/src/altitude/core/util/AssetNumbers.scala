package altitude.core.util

import java.util.UUID
import java.util.concurrent.atomic.AtomicIntegerArray

object AssetNumbers:
  val NONE: Int = -1

  final private class Table(val capacity: Int):
    private val ids = new Array[Long](2 * capacity)
    private val numbers = AtomicIntegerArray(capacity)

    private def firstSlot(id: UUID): Int = id.hashCode & (capacity - 1)

    private def next(slot: Int): Int = (slot + 1) & (capacity - 1)

    private def holds(slot: Int, id: UUID): Boolean =
      ids(2 * slot) == id.getMostSignificantBits && ids(2 * slot + 1) == id.getLeastSignificantBits

    def find(id: UUID): Int =
      var slot = firstSlot(id)
      var stored = numbers.get(slot)
      while stored != 0 && !holds(slot, id) do
        slot = next(slot)
        stored = numbers.get(slot)
      stored - 1

    def put(id: UUID, number: Int): Unit =
      var slot = firstSlot(id)
      while numbers.get(slot) != 0 do slot = next(slot)
      ids(2 * slot) = id.getMostSignificantBits
      ids(2 * slot + 1) = id.getLeastSignificantBits
      // Must come last: `find` takes no lock, and reads the slot's ID as soon as it sees a number
      numbers.set(slot, number + 1)

    def doubled: Table =
      val bigger = Table(2 * capacity)
      for slot <- 0 until capacity if numbers.get(slot) != 0 do
        bigger.put(UUID(ids(2 * slot), ids(2 * slot + 1)), numbers.get(slot) - 1)
      bigger

final class AssetNumbers:
  import AssetNumbers.*

  @volatile private var table = Table(1024)

  private var size = 0

  def find(assetId: String): Int = table.find(UUID.fromString(assetId))

  def numberOf(assetId: String): Int =
    val id = UUID.fromString(assetId)
    val known = table.find(id)
    if known != NONE then known else synchronized(add(id))

  private def add(id: UUID): Int =
    val known = table.find(id)
    if known != NONE then known
    else
      if size >= table.capacity / 4 * 3 then table = table.doubled
      val number = size
      table.put(id, number)
      size += 1
      number
