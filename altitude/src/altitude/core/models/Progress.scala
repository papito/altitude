package altitude.core.models

import altitude.core.Api
import altitude.core.service.filestore.StorageState

/**
 * The class of a Background task. `needs` is the Permission required to see its tasks, if any. `apiValue` names it in the
 * progress feed.
 */
enum TaskClass(val apiValue: String, val needs: Option[Permission]):
  case Upload extends TaskClass("upload", Some(Permission.Import))
  case WatchFolder extends TaskClass("watch_folder", Some(Permission.Import))
  case ExternalFolder extends TaskClass("external_folder", None)
  case Purge extends TaskClass("purge", Some(Permission.Purge))
  case Preview extends TaskClass("preview", None)
  case Backup extends TaskClass("backup", None)
  case People extends TaskClass("people", None)
  case Migration extends TaskClass("migration", None)

object TaskClass:
  def of(source: ImportSource): TaskClass = source match
    case ImportSource.Upload => Upload
    case ImportSource.WatchFolder => WatchFolder
    case ImportSource.ExternalFolder => ExternalFolder

/** What a Background task is doing. `apiValue` names it in the progress feed. */
enum TaskPhase(val apiValue: String):
  case Scanning extends TaskPhase("scanning")
  case Checking extends TaskPhase("checking")
  case Importing extends TaskPhase("importing")
  case Refreshing extends TaskPhase("refreshing")
  case Purging extends TaskPhase("purging")
  case RestoringPreviews extends TaskPhase("restoring_previews")
  case BackingUp extends TaskPhase("backing_up")
  case FindingFaces extends TaskPhase("finding_faces")
  case Migrating extends TaskPhase("migrating")

enum TaskState:
  case Running, Finished, Failed

/** What a Background task belongs to: a Library or the server */
enum TaskScope:
  case Library(repositoryId: String)
  case Server

/**
 * The whole state of one Background task, never a change to it. `seq` rises with each report of a task, so the highest is its
 * latest. `done` and `total` count files or assets, and `total` is none while unknown. `label` is a user's text, never a path on
 * the server.
 */
final case class Report(
    id: String,
    taskClass: TaskClass,
    phase: TaskPhase,
    scope: TaskScope,
    label: Option[String],
    done: Long,
    total: Option[Long],
    state: TaskState,
    seq: Long)

object Report:
  /** The report of a committed Import. It has no total until the Import has an expected number of files or is marked complete. */
  def of(repositoryId: String, anImport: Import): Report =
    Report(
      id = anImport.persistedId,
      taskClass = TaskClass.of(anImport.source),
      phase = TaskPhase.Importing,
      scope = TaskScope.Library(repositoryId),
      label = anImport.name,
      done = anImport.total - anImport.pending,
      total = Option.when(anImport.isComplete || anImport.expectedFiles.isDefined)(anImport.expectedTotal),
      state = if anImport.isInProgress then TaskState.Running else TaskState.Finished,
      seq = anImport.progress
    )

/** The progress feed's message, made from the tasks its actor knows */
object Progress:
  private val F = Api.Field.Progress

  /** What an account may see: classes whose Permission, if any, it holds in the Library and, as an Admin, the server's tasks */
  final case class Viewer(permissions: Permissions, isAdmin: Boolean):
    def sees(report: Report): Boolean =
      report.taskClass.needs.forall(permissions.has) && (isAdmin || report.scope != TaskScope.Server)

  /**
   * A task as the feed's actor hands it over. `isStalled` counts only while it is under way. An ended one leaves the list and the
   * sums at different times, so the actor clears `isListed` and `isSummed` separately.
   */
  final case class Task(report: Report, isStalled: Boolean = false, isListed: Boolean = true, isSummed: Boolean = true):
    def isUnderWay: Boolean = report.state == TaskState.Running

    private[Progress] def state: String = report.state match
      case TaskState.Running => if isStalled then "stalled" else "running"
      case TaskState.Finished => "finished"
      case TaskState.Failed => "failed"

    // An ended task's `done` is also its total, so that a failed one does not keep the bar from filling. A task with no total
    // is in no sum, even once ended: the files that a walk found are not work done.
    private[Progress] def summed: Option[(Long, Long)] =
      if !isSummed then None
      else report.total.map(total => report.done -> (if isUnderWay then total else report.done))

  /**
   * The message for one viewer, of the tasks it sees. A line's `done` and `total` sum the tasks that have a total, and `unknown`
   * counts those under way that have none. The classes are in the order of [[TaskClass]], each with its tasks in the order given.
   * `files` is the state of the Library's files, told without its reason.
   */
  def frame(tasks: Iterable[Task], viewer: Viewer, files: StorageState): ujson.Obj =
    // A task that is neither listed nor in a sum must not keep its class in the message
    val seen = tasks.filter(task => viewer.sees(task.report) && (task.isListed || task.summed.isDefined)).toList
    val classes = seen.groupBy(_.report.taskClass).toList.sortBy(_._1.ordinal).map {
      (taskClass, ofClass) =>
        ujson.Obj.from((F.CLASS -> ujson.Str(taskClass.apiValue)) +: line(ofClass) :+
          (F.TASKS -> ujson.Arr.from(ofClass.filter(_.isListed).map(listed))))
    }
    ujson.Obj.from(line(seen) ++ List(F.CLASSES -> ujson.Arr.from(classes), F.FILES -> ujson.Str(files.apiValue)))

  private def line(tasks: List[Task]): List[(String, ujson.Value)] =
    val underWay = tasks.filter(_.isUnderWay)
    val (done, total) = tasks.flatMap(_.summed).unzip
    List(
      F.RUNNING -> ujson.Num(underWay.size),
      F.DONE -> count(done.sum),
      F.TOTAL -> count(total.sum),
      F.UNKNOWN -> ujson.Num(underWay.count(_.report.total.isEmpty)))

  private def listed(task: Task): ujson.Obj =
    val report = task.report
    ujson.Obj(
      F.ID -> report.id,
      F.LABEL -> report.label.fold[ujson.Value](ujson.Null)(ujson.Str(_)),
      F.PHASE -> report.phase.apiValue,
      F.DONE -> count(report.done),
      F.TOTAL -> report.total.fold[ujson.Value](ujson.Null)(count),
      F.STATE -> task.state
    )

  // ujson would write a `Long` as a string
  private def count(items: Long): ujson.Num = ujson.Num(items.toDouble)
