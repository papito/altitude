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

final class QueueTally(progress: ProgressService, taskClass: TaskClass, phase: TaskPhase):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  final private class Task(val handle: TaskHandle, var left: Long)

  private val tasks = mutable.Map[String, Task]()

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

  def settled(key: String, items: Long = 1): Unit = gone(key, items)(_.advance(_))

  def lost(key: String, items: Long): Unit = gone(key, items)((handle, counted) => handle.expect(-counted))

  def failAll(): Unit = synchronized {
    if tasks.nonEmpty then
      logger.warn(s"The ${phase.apiValue} tasks of [${tasks.keys.mkString(", ")}] end as failed: their queue has failed")
    tasks.values.foreach(_.handle.end(TaskState.Failed))
    tasks.clear()
  }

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
