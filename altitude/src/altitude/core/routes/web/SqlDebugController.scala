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
  // The values of the `kind` parameter
  val READ = "read"
  val WRITE = "write"

  /** The spans of time, in minutes, that the page can narrow the log to */
  val MINUTES: List[Int] = List(1, 5, 10, 15)

/**
 * The page that shows the SQL explain log. Only an Admin may open it, as the statements can hold values from any Library. `App`
 * registers these routes in dev only.
 */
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

  /** Answers the page as it is with the log cleared */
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
