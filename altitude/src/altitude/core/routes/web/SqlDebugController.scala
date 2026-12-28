package altitude.core.routes.web

import cask.model.Response
import java.time.Duration
import java.time.Instant

import altitude.core.App
import altitude.core.Urls
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.rememberRepository
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireLogin

object SqlDebugController:
  val READ = "read"
  val WRITE = "write"

  val MINUTES: List[Int] = List(1, 5, 10, 15)

class SqlDebugController extends BaseController:
  import SqlDebugController.*

  @requireLogin()
  @requireAdmin()
  @rememberRepository()
  @cask.get(Urls.Page.sqlDebug.path)
  def sqlDebug(repoId: String, kind: Option[String] = None, minutes: Option[String] = None): Response[String] =
    val isWrite = kind.collect {
      case READ => false
      case WRITE => true
    }
    val within = minutes.flatMap(_.toIntOption).filter(MINUTES.contains)
    page(isWrite, within)

  @requireLogin()
  @requireAdmin()
  @cask.post(Urls.SqlDebug.clear.path)
  def clear(repoId: String): Response[String] =
    App.altitude.service.sqlDebug.clear()
    page()

  private def page(isWrite: Option[Boolean] = None, within: Option[Int] = None): Response[String] =
    val since = within.map(span => Instant.now.minus(Duration.ofMinutes(span)))
    htmlResponse(
      html.sql_debug(App.altitude.service.stats.getStats, App.altitude.service.sqlDebug.queries(isWrite, since), isWrite, within))

  initialize()
