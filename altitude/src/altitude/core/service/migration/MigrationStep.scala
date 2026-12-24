package altitude.core.service.migration

import altitude.core.models.StepMessage

/** A part of a Migration. The database stores its `key`, which therefore never changes. */
sealed trait MigrationStep:
  def key: String
  def message: StepMessage

/** A step done by one script for each engine, `migrations/<engine>/<version>/<key>.sql`, in one transaction */
final case class ScriptStep(key: String, message: StepMessage) extends MigrationStep

/** A step done by code, in batches */
final case class DataStep(key: String, message: StepMessage, work: BatchedWork) extends MigrationStep

/**
 * What a data step does to its items, which it takes in an order that never changes. A stop can come between any two batches, and
 * the step then goes on from the position that the last one saved.
 */
trait BatchedWork:
  /** How many items there are in all, asked once as the step begins. Only the progress shown depends on it. */
  def count(context: StepContext): Int

  /**
   * Does the next items after the position `after`, or the first ones if there is none, in a transaction of their own. Answers
   * None if no item is left, which ends the step.
   */
  def nextBatch(context: StepContext, after: Option[String]): Option[Batch]

/**
 * A batch that was done.
 *
 * @param position
 *   the step's own marker of the last item, such as its ID, from which the next batch goes on
 * @param done
 *   how many items it did, including those that it skipped on purpose
 */
final case class Batch(position: String, done: Int)
