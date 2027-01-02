package altitude.core.service.migration

import com.typesafe.config.Config
import java.nio.file.Path
import java.sql.Connection

import scala.collection.mutable

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.service.filestore.ObjectStore
import altitude.core.transactions.TransactionManager
import altitude.core.util.ImportParallelism
import altitude.core.util.ModelFiles

final class StepContext(config: Config, val objectStores: Map[String, ObjectStore]):
  def connection: Connection = RequestContext.getConn

  val filesDir: Path = Path.of(Altitude.dataPathOf(config), Const.DataStore.REPOSITORIES)

  val stagingDir: Path = Path.of(Altitude.dataPathOf(config), Const.DataStore.STAGING)

  lazy val parallelism: Int =
    val setting =
      TransactionManager.rowsOf(connection, "SELECT value FROM setting WHERE name = 'import.parallelism'")(_.getInt(1))
    ImportParallelism.onThisServer(setting.head, config).value

  val librariesLeftOut: mutable.Set[String] = mutable.Set.empty

  lazy val models: ModelFiles = ModelFiles.ensure(config)
