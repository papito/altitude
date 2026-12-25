package altitude.core.service.migration

import java.nio.file.Path

import altitude.core.service.TaskHandle

/** Runs the steps of a Migration and tells how they go. It never delays a step, and lets a step's failure through. */
trait StepReporter:
  /** Runs `take`, which copies the database */
  def snapshot(take: => Path): Unit

  /** Runs the step `key` of `version`, which counts its items on the handle once they are saved */
  def step(version: Int, key: String)(run: TaskHandle => Unit): Unit

object StepReporter:
  /** For a Migration without a page: tells nobody */
  val none: StepReporter = new StepReporter:
    def snapshot(take: => Path): Unit = take: Unit
    def step(version: Int, key: String)(run: TaskHandle => Unit): Unit = run(TaskHandle.none)
