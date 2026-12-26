package altitude.core.util

import com.ibm.icu.text.Collator
import com.ibm.icu.text.RuleBasedCollator
import com.ibm.icu.util.ULocale
import java.nio.ByteBuffer
import java.util.Arrays

final class SortKey private (private val key: Array[Byte]):

  def bytes: Array[Byte] = key.clone

  override def equals(other: Any): Boolean = other match
    case that: SortKey => Arrays.equals(key, that.key)
    case _ => false

  override def hashCode: Int = Arrays.hashCode(key)

object SortKey:

  private val frozen: Collator =
    val root = Collator.getInstance(ULocale.ROOT).asInstanceOf[RuleBasedCollator]
    root.setStrength(Collator.TERTIARY)
    root.setNumericCollation(true)
    root.setDecomposition(Collator.CANONICAL_DECOMPOSITION)
    root.freeze()

  // A frozen ICU collator computes each key under a lock, so threads that share it would wait on each other
  private val collator: ThreadLocal[Collator] = ThreadLocal.withInitial(() => frozen.cloneAsThawed())

  def of(name: String): SortKey =
    val collated = collator.get.getCollationKey(name).toByteArray
    val key =
      ByteBuffer.allocate(collated.length + Integer.BYTES + name.length * Character.BYTES).put(collated).putInt(name.length)
    name.foreach(key.putChar)
    SortKey(key.array)

  given Ordering[SortKey] = (a, b) => Arrays.compareUnsigned(a.key, b.key)
