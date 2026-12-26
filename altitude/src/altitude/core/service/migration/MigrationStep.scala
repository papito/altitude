package altitude.core.service.migration

import altitude.core.models.StepMessage

sealed trait MigrationStep:
  def key: String
  def message: StepMessage

final case class ScriptStep(key: String, message: StepMessage) extends MigrationStep

final case class DataStep(key: String, message: StepMessage, work: BatchedWork) extends MigrationStep

trait BatchedWork:
  def count(context: StepContext): Int

  def nextBatch(context: StepContext, after: Option[String]): Option[Batch]

final case class Batch(position: String, done: Int)
