package altitude.core.service.migration

import com.typesafe.config.Config
import java.nio.file.Path
import java.sql.Connection

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.service.filestore.ObjectStore
import altitude.core.util.ModelFiles

final class StepContext(config: Config, val objectStores: Map[String, ObjectStore]):
  def connection: Connection = RequestContext.getConn

  val filesDir: Path = Path.of(Altitude.dataPathOf(config), Const.DataStore.REPOSITORIES)

  lazy val models: ModelFiles = ModelFiles.ensure(config)
