package altitude.core.service

import java.util.BitSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.collection.mutable
import scala.collection.mutable.ArrayBuilder

import altitude.core.RequestContext
import altitude.core.dao.CustomFieldValueDao
import altitude.core.transactions.TransactionManager
import altitude.core.util.AssetNumbers
import altitude.core.util.AssetNumberSet

object FieldValueIndex:

  private type Holders = Map[String, AssetNumberSet]

  private case class Key(repositoryId: String, fieldId: String)

  final class LoadedFields private[FieldValueIndex] (numbers: AssetNumbers, fields: Map[String, Holders]):

    /**
     * `read` passes on each match of a search and, for one that a Stack hides, its primary if the search finds that too. With
     * `primariesAreMatches` it can pass on any primary: the search finds those that are matches themselves.
     */
    def mask(primariesAreMatches: Boolean)(read: ((String, Option[String]) => Unit) => Unit): AssetMask =
      val matching, hidden = BitSet()
      val primaries = mutable.Map.empty[Int, Int]
      read {
        (assetId, foundPrimaryId) =>
          val number = numbers.find(assetId)
          if number != AssetNumbers.NONE then
            matching.set(number)
            foundPrimaryId.map(numbers.find).filter(_ != AssetNumbers.NONE).foreach {
              primary =>
                hidden.set(number)
                primaries(number) = primary
            }
      }
      AssetMask(fields, matching, if primariesAreMatches then hiddenBy(matching, hidden, primaries) else hidden, primaries)

  private def hiddenBy(found: BitSet, hidden: BitSet, primaries: collection.Map[Int, Int]): BitSet =
    val kept = BitSet()
    hidden.stream.filter(number => found.get(primaries(number))).forEach(number => kept.set(number))
    kept

  final class AssetMask private[FieldValueIndex] (
      fields: Map[String, Holders],
      matching: BitSet,
      hidden: BitSet,
      primaries: collection.Map[Int, Int]):

    def withPicks(picks: Map[String, Set[String]]): AssetMask =
      if picks.isEmpty then this
      else
        val picked = picks
          .map((fieldId, valueIds) => AssetNumberSet.union(valueIds.flatMap(fields.getOrElse(fieldId, Map.empty).get)))
          .reduce(AssetNumberSet.intersection)
        AssetMask(
          fields,
          AssetNumberSet.intersection(matching, picked),
          hiddenBy(picked, AssetNumberSet.intersection(hidden, picked), primaries),
          primaries)

    /** The counts by value ID, without the values that no asset of the Library has */
    def count(fieldId: String): Map[String, Int] = fields(fieldId).view.mapValues(countIn).toMap

    private def countIn(holders: AssetNumberSet): Int =
      val besideTheirPrimary = holders.numbersIn(hidden).filter(number => holders.contains(primaries(number))).count
      holders.countIn(matching) - besideTheirPrimary.toInt

class FieldValueIndex(txManager: TransactionManager, valueDao: CustomFieldValueDao):
  import FieldValueIndex.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val numbersByLibrary = ConcurrentHashMap[String, AssetNumbers]()

  private val fields = ConcurrentHashMap[Key, FutureTask[Holders]]()

  def load(fieldIds: Set[String]): LoadedFields =
    require(
      RequestContext.conn.value.isEmpty,
      "Load fields outside a transaction: an open one may not see the latest change of their values")
    val repositoryId = RequestContext.getRepository.persistedId
    val numbers = numbersByLibrary.computeIfAbsent(repositoryId, _ => AssetNumbers())
    LoadedFields(numbers, fieldIds.map(id => id -> holdersIn(Key(repositoryId, id), numbers)).toMap)

  def invalidateAfterCommit(fieldIds: Set[String]): Unit =
    val repositoryId = RequestContext.getRepository.persistedId
    txManager.afterCommit(fieldIds.foreach(id => fields.remove(Key(repositoryId, id))))

  private def holdersIn(key: Key, numbers: AssetNumbers): Holders =
    val own = FutureTask[Holders](() => read(key.fieldId, numbers))
    val loading = Option(fields.putIfAbsent(key, own)).getOrElse {
      own.run()
      own
    }
    try loading.get
    catch
      case e: ExecutionException =>
        fields.remove(key, loading)
        throw e.getCause

  private def read(fieldId: String, numbers: AssetNumbers): Holders =
    val started = System.nanoTime
    val holders = mutable.Map.empty[String, ArrayBuilder.ofInt]
    txManager.asReadOnly {
      valueDao.foreachSearchable(fieldId) {
        (valueId, assetId) => holders.getOrElseUpdate(valueId, ArrayBuilder.ofInt()) += numbers.numberOf(assetId)
      }
    }
    logger.debug(s"Read which assets have a value in Custom field [$fieldId] in ${(System.nanoTime - started) / 1000000} ms")
    holders.view.mapValues(numbers => AssetNumberSet(numbers.result())).toMap
