package altitude.core.pipeline

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.collection.mutable

import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.models.TaskState
import altitude.core.service.ProgressService
import altitude.core.service.TaskHandle
import altitude.core.service.TaskOf

/**
 * Counts what a queue is handed and what has left it, and reports the items of each key as one Background task of `taskClass` and
 * `phase`, from the first taken to the last settled (**A tally**, `docs/progress.md`). Each item taken must be settled or lost
 * exactly once. Every method may be called from any thread and never throws.
 */
final class QueueTally(progress: ProgressService, taskClass: TaskClass, phase: TaskPhase):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  final private class Task(val handle: TaskHandle, var left: Long)

  // Under the tally's lock, so an item that settles cannot end a task that is being handed more
  private val tasks = mutable.Map[String, Task]()

  /**
   * Counts `items` that the queue is about to be offered for `key`. Unless a task of the key is under way, one starts, with that
   * scope and label. Call it before the offer: an item that settles first is never counted as done, and its task never ends.
   */
  def taken(key: String, scope: TaskScope, label: Option[String], items: Long): Unit = synchronized {
    if items > 0 then
      val task = tasks.getOrElseUpdate(
        key, {
          logger.debug(s"A ${phase.apiValue} task of [$key] starts")
          Task(progress.start(TaskOf(taskClass, phase, scope, label)), left = 0)
        })
      task.handle.expect(items)
      task.left += items
  }

  /** Counts `items` of `key` as done: they left the queue, whatever became of them */
  def settled(key: String, items: Long = 1): Unit = gone(key, items)(_.advance(_))

  /** Takes `items` of `key` off the total: they were counted as taken but never entered the queue */
  def lost(key: String, items: Long): Unit = gone(key, items)((handle, counted) => handle.expect(-counted))

  /** Ends every task under way as failed, for a queue whose stream has failed. An item taken afterwards starts a new task. */
  def failAll(): Unit = synchronized {
    if tasks.nonEmpty then
      logger.warn(s"The ${phase.apiValue} tasks of [${tasks.keys.mkString(", ")}] end as failed: their queue has failed")
    tasks.values.foreach(_.handle.end(TaskState.Failed))
    tasks.clear()
  }

  // Counts no more than the task has left, and nothing without a task: a late or repeated call cannot pass the total
  private def gone(key: String, items: Long)(count: (TaskHandle, Long) => Unit): Unit = synchronized {
    tasks.get(key).foreach {
      task =>
        val counted = items.min(task.left)
        if counted > 0 then
          count(task.handle, counted)
          task.left -= counted
          if task.left == 0 then
            logger.debug(s"The ${phase.apiValue} task of [$key] ends: nothing is left of it")
            task.handle.end()
            tasks.remove(key): Unit
    }
  }
