package altitude.core.service.migration

import java.nio.file.Path

import altitude.core.service.TaskHandle

trait StepReporter:
  def snapshot(take: => Path): Unit

  def step(version: Int, key: String)(run: TaskHandle => Unit): Unit

object StepReporter:
  val none: StepReporter = new StepReporter:
    def snapshot(take: => Path): Unit = take: Unit
    def step(version: Int, key: String)(run: TaskHandle => Unit): Unit = run(TaskHandle.none)
