package altitude.core.models

import java.time.Instant

import altitude.core.Api

/** The state of a Migration. `apiValue` names it in the migration feed. */
enum MigrationState(val apiValue: String):
  /** An Admin has not started it yet */
  case Waiting extends MigrationState("waiting")
  case Running extends MigrationState("running")

  /** It stopped, and an Admin can start it again */
  case Failed extends MigrationState("failed")

  /** It is done, and the app is starting */
  case Starting extends MigrationState("starting")

  def awaitsAdmin: Boolean = this == Waiting || this == Failed

/** The state of a Migration step. `apiValue` names it in the migration feed. */
enum StepState(val apiValue: String):
  case Waiting extends StepState("waiting")
  case Running extends StepState("running")
  case Finished extends StepState("finished")
  case Failed extends StepState("failed")

/**
 * What the migration page is told of a step. The copy of the database is a step with no `version`. `done` counts the items saved.
 * A script and the copy have no `total`. `resumedAt` is when the step last went on after a stop or a failure, with `resumedFrom`
 * items done.
 */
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

/**
 * The whole state of a Migration, never a change to it. `snapshot` is the file name of the copy of a SQLite database. The status
 * gives no reason for a failure, as anyone can read it. The log has the reason.
 */
final case class MigrationStatus(state: MigrationState, snapshot: Option[String], steps: List[StepStatus]):
  import MigrationStatus.*

  /** The Migration in another state. If it has failed, so has the step under way. */
  def in(state: MigrationState): MigrationStatus =
    val told = copy(state = state)
    if state == MigrationState.Failed then told.changingStep(_.copy(state = StepState.Failed)) else told

  /** The step begins, or goes on if it had begun to count its items. The copy of the database has no `version`. */
  def started(version: Option[Int], key: String, now: Instant): MigrationStatus =
    changing(step => step.version == version && step.key == key) {
      step =>
        val running = step.copy(state = StepState.Running, endedAt = None)
        if step.total.isDefined then running.copy(resumedAt = Some(now), resumedFrom = Some(step.done))
        else running.copy(startedAt = Some(now))
    }

  /** The step under way has saved `done` of its `total` items */
  def counted(done: Int, total: Int): MigrationStatus = changingStep(_.copy(done = done, total = Some(total)))

  /** The step under way has finished. `snapshot` is the file name of the copy that it made of the database, if any. */
  def finished(snapshot: Option[String], now: Instant): MigrationStatus =
    changingStep(_.copy(state = StepState.Finished, endedAt = Some(now))).copy(snapshot = snapshot.orElse(this.snapshot))

  private def changingStep(change: StepStatus => StepStatus): MigrationStatus =
    changing(_.state == StepState.Running)(change)

  private def changing(isMeant: StepStatus => Boolean)(change: StepStatus => StepStatus): MigrationStatus =
    copy(steps = steps.map(step => if isMeant(step) then change(step) else step))

  /** The migration feed's message, sent at `now` */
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

  // ujson would write a `Long` as a string
  private def millis(time: Instant): ujson.Num = ujson.Num(time.toEpochMilli.toDouble)

  private def orNull[T](value: Option[T])(write: T => ujson.Value): ujson.Value = value.fold[ujson.Value](ujson.Null)(write)
