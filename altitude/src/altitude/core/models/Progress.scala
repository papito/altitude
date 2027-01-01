package altitude.core.models

import altitude.core.Api
import altitude.core.service.filestore.StorageState

enum TaskClass(val apiValue: String, val needs: Option[Permission]):
  case Upload extends TaskClass("upload", Some(Permission.Import))
  case WatchFolder extends TaskClass("watch_folder", Some(Permission.Import))
  case ExternalFolder extends TaskClass("external_folder", None)
  case Purge extends TaskClass("purge", Some(Permission.Purge))
  case Preview extends TaskClass("preview", None)
  case Backup extends TaskClass("backup", None)
  case People extends TaskClass("people", None)
  case NearDuplicate extends TaskClass("near_duplicate", None)
  case Migration extends TaskClass("migration", None)

object TaskClass:
  def of(source: ImportSource): TaskClass = source match
    case ImportSource.Upload => Upload
    case ImportSource.WatchFolder => WatchFolder
    case ImportSource.ExternalFolder => ExternalFolder

enum TaskPhase(val apiValue: String):
  case Scanning extends TaskPhase("scanning")
  case Checking extends TaskPhase("checking")
  case Importing extends TaskPhase("importing")
  case Refreshing extends TaskPhase("refreshing")
  case Purging extends TaskPhase("purging")
  case RestoringPreviews extends TaskPhase("restoring_previews")
  case BackingUp extends TaskPhase("backing_up")
  case FindingFaces extends TaskPhase("finding_faces")
  case FindingNearDuplicates extends TaskPhase("finding_near_duplicates")
  case Migrating extends TaskPhase("migrating")

enum TaskState:
  case Running, Finished, Failed

enum TaskScope:
  case Library(repositoryId: String)
  case Server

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

object Progress:
  private val F = Api.Field.Progress

  final case class Viewer(permissions: Permissions, isAdmin: Boolean):
    def sees(report: Report): Boolean =
      report.taskClass.needs.forall(permissions.has) && (isAdmin || report.scope != TaskScope.Server)

  final case class Task(report: Report, isStalled: Boolean = false, isListed: Boolean = true, isSummed: Boolean = true):
    def isUnderWay: Boolean = report.state == TaskState.Running

    private[Progress] def state: String = report.state match
      case TaskState.Running => if isStalled then "stalled" else "running"
      case TaskState.Finished => "finished"
      case TaskState.Failed => "failed"

    private[Progress] def summed: Option[(Long, Long)] =
      if !isSummed then None
      else report.total.map(total => report.done -> (if isUnderWay then total else report.done))

  def frame(tasks: Iterable[Task], viewer: Viewer, files: StorageState, duplicateCheck: Option[String]): ujson.Obj =
    val seen = tasks.filter(task => viewer.sees(task.report) && (task.isListed || task.summed.isDefined)).toList
    val classes = seen.groupBy(_.report.taskClass).toList.sortBy(_._1.ordinal).map {
      (taskClass, ofClass) =>
        ujson.Obj.from((F.CLASS -> ujson.Str(taskClass.apiValue)) +: line(ofClass) :+
          (F.TASKS -> ujson.Arr.from(ofClass.filter(_.isListed).map(listed))))
    }
    ujson.Obj.from(
      line(seen) ++ List(
        F.CLASSES -> ujson.Arr.from(classes),
        F.FILES -> ujson.Str(files.apiValue),
        F.DUPLICATE_CHECK -> orNull(duplicateCheck)))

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
      F.LABEL -> orNull(report.label),
      F.PHASE -> report.phase.apiValue,
      F.DONE -> count(report.done),
      F.TOTAL -> report.total.fold[ujson.Value](ujson.Null)(count),
      F.STATE -> task.state
    )

  private def orNull(text: Option[String]): ujson.Value = text.fold(ujson.Null)(ujson.Str(_))

  // ujson converts a Long to a string
  private def count(items: Long): ujson.Num = ujson.Num(items.toDouble)
