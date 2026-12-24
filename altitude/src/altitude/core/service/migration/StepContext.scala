package altitude.core.service.migration

import com.typesafe.config.Config
import java.nio.file.Path
import java.sql.Connection

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.service.filestore.ObjectStore
import altitude.core.util.ModelFiles

/**
 * All that a data step works with. It has no service and no DAO: those are written for the newest schema, and a step runs on the
 * schema of its own version.
 *
 * @param objectStores
 *   by name. `ObjectStore.allOf` makes them from the loaded config: the one that [[Altitude.prepareConfig]] answers has none.
 */
final class StepContext(config: Config, val objectStores: Map[String, ObjectStore]):
  /** The connection of the batch's transaction, which the step neither commits nor closes */
  def connection: Connection = RequestContext.getConn

  /** The directory of the Libraries' files on This server */
  val filesDir: Path = Path.of(Altitude.dataPathOf(config), Const.DataStore.REPOSITORIES)

  /** Lazy, as the first use downloads the model files that are missing, about 1.6 GB in all */
  lazy val models: ModelFiles = ModelFiles.ensure(config)
