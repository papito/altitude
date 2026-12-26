package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response
import java.io.File
import java.time.ZoneId
import play.twirl.api.Html

import altitude.core.{ Const => C }
import altitude.core.App
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.NativeLibraries
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.models.BackupSpec
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireLogin
import altitude.core.service.backup.Backup
import altitude.core.service.backup.BackupService
import altitude.core.service.backup.BackupService.Start
import altitude.core.service.backup.DestinationCheck.Listing

object BackupController:
  private val PLAIN_WORD = """[\w@%+=:,./-]+""".r

  private def backups: BackupService = App.altitude.service.backup

  def form: Html = render(BackupSpec.of(backups.saved), Map.empty)

  private def render(entered: BackupSpec, errors: Map[String, String]): Html =
    htmx.html.backup_form(entered, ZoneId.systemDefault.getId, errors)

  def status(isReadAgain: Boolean = false): Html =
    val saved = backups.saved
    htmx.html.backup_status(saved, backups.status, backups.nextRun(saved), isReadAgain)

  def restoreCommands(backup: Backup): List[(String, String)] =
    val path = shellWord(backup.path.toString)
    val jar = NativeLibraries.ownJar.fold("altitude.jar")(_.getFileName.toString)
    List(
      "Native" -> s"java -jar ${shellWord(jar)} --restore $path",
      "Docker" -> s"docker compose run --rm altitude --restore $path")

  def otherEngine(engine: String): String =
    C.DbEngineName.displayName(if engine == C.DbEngineName.SQLITE then C.DbEngineName.POSTGRES else C.DbEngineName.SQLITE)

  private def shellWord(path: String): String =
    if File.separatorChar == '\\' then s"\"$path\""
    else if PLAIN_WORD.matches(path) then path
    else s"'${path.replace("'", "'\\''")}'"

class BackupController extends BaseController:
  import BackupController.*

  @requireLogin()
  @requireAdmin()
  @cask.post(Urls.Backup.save.path)
  def save(repoId: String)(using request: Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val F = FieldConst.Backup
      val entered = BackupSpec(
        destination = fieldText(json, F.DESTINATION),
        format = fieldText(json, F.FORMAT),
        leavesOutPreviews = fieldText(json, F.LEAVES_OUT_PREVIEWS) == "true",
        includesJsonCopy = fieldText(json, F.INCLUDES_JSON_COPY) == "true",
        scheduleKind = fieldText(json, F.SCHEDULE_KIND),
        weekday = fieldText(json, F.SCHEDULE_WEEKDAY),
        time = fieldText(json, F.SCHEDULE_MINUTE),
        keepCount = fieldText(json, F.KEEP_COUNT)
      )
      submitting(render(entered, _)) {
        backups.save(entered)
        htmlResponse(form)
      }
    }

  @requireLogin()
  @requireAdmin()
  @cask.post(Urls.Backup.start.path)
  def start(repoId: String): Response[String] =
    answering {
      backups.start() match
        case Start.Started(_) =>
          logger.info(s"Account [${RequestContext.getAccount.persistedId}] started a backup")
          noContentResponse
        case Start.UnderWay => throw IllegalOperationException(C.Msg.Err.BACKUP_UNDER_WAY)
        case Start.NoDestination => throw IllegalOperationException(C.Msg.Err.BACKUP_NOT_SAVED)
        case Start.Restored => throw IllegalOperationException(C.Msg.Err.BACKUP_RESTORED)
        case Start.Stopping => throw IllegalOperationException(C.Msg.Err.BACKUP_STOPPING)
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.Backup.status.path)
  def showStatus(repoId: String): Response[String] =
    htmlResponse(status(isReadAgain = true))

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.Backup.list.path)
  def list(repoId: String): Response[String] =
    htmlResponse(htmx.html.backup_list(backups.destination.fold(Right(Listing()))(backups.backupsIn)))

  initialize()
