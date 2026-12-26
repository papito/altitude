package altitude.core.models

import java.time.Instant

import altitude.core.Api

enum MigrationState(val apiValue: String):
  case Waiting extends MigrationState("waiting")
  case Running extends MigrationState("running")

  case Failed extends MigrationState("failed")

  case Starting extends MigrationState("starting")

  def awaitsAdmin: Boolean = this == Waiting || this == Failed

enum StepState(val apiValue: String):
  case Waiting extends StepState("waiting")
  case Running extends StepState("running")
  case Finished extends StepState("finished")
  case Failed extends StepState("failed")

final case class StepStatus(
    key: String,
    version: Option[Int],
    message: StepMessage,
    state: StepState = StepState.Waiting,
    done: Int = 0,
    total: Option[Int] = None,
    startedAt: Option[Instant] = None,
    endedAt: Option[Instant] = None,
    resumedAt: Option[Instant] = None,
    resumedFrom: Option[Int] = None)

final case class MigrationStatus(state: MigrationState, snapshot: Option[String], steps: List[StepStatus]):
  import MigrationStatus.*

  def in(state: MigrationState): MigrationStatus =
    val told = copy(state = state)
    if state == MigrationState.Failed then told.changingStep(_.copy(state = StepState.Failed)) else told

  def started(version: Option[Int], key: String, now: Instant): MigrationStatus =
    changing(step => step.version == version && step.key == key) {
      step =>
        val running = step.copy(state = StepState.Running, endedAt = None)
        if step.total.isDefined then running.copy(resumedAt = Some(now), resumedFrom = Some(step.done))
        else running.copy(startedAt = Some(now))
    }

  def counted(done: Int, total: Int): MigrationStatus = changingStep(_.copy(done = done, total = Some(total)))

  def finished(snapshot: Option[String], now: Instant): MigrationStatus =
    changingStep(_.copy(state = StepState.Finished, endedAt = Some(now))).copy(snapshot = snapshot.orElse(this.snapshot))

  private def changingStep(change: StepStatus => StepStatus): MigrationStatus =
    changing(_.state == StepState.Running)(change)

  private def changing(isMeant: StepStatus => Boolean)(change: StepStatus => StepStatus): MigrationStatus =
    copy(steps = steps.map(step => if isMeant(step) then change(step) else step))

  def toJson(now: Instant): ujson.Obj =
    ujson.Obj(
      F.STATE -> state.apiValue,
      F.NOW -> millis(now),
      F.SNAPSHOT -> orNull(snapshot)(ujson.Str(_)),
      F.STEPS -> ujson.Arr.from(steps.map(jsonOf)))

object MigrationStatus:
  private val F = Api.Field.Migration

  private def jsonOf(step: StepStatus): ujson.Obj =
    ujson.Obj(
      F.KEY -> step.key,
      F.VERSION -> orNull(step.version)(ujson.Num(_)),
      F.STATE -> step.state.apiValue,
      F.MESSAGE -> ujson.Obj(F.TITLE -> step.message.title, F.DETAIL -> orNull(step.message.detail)(ujson.Str(_))),
      F.DONE -> step.done,
      F.TOTAL -> orNull(step.total)(ujson.Num(_)),
      F.STARTED_AT -> orNull(step.startedAt)(millis),
      F.ENDED_AT -> orNull(step.endedAt)(millis),
      F.RESUMED_AT -> orNull(step.resumedAt)(millis),
      F.RESUMED_FROM -> orNull(step.resumedFrom)(ujson.Num(_))
    )

  // ujson converts a Long to a string
  private def millis(time: Instant): ujson.Num = ujson.Num(time.toEpochMilli.toDouble)

  private def orNull[T](value: Option[T])(write: T => ujson.Value): ujson.Value = value.fold[ujson.Value](ujson.Null)(write)
