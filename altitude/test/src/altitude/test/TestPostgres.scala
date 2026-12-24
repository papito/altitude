package altitude.test

import com.typesafe.config.Config
import com.typesafe.config.ConfigValueFactory
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.sql.DriverManager

import scala.util.Using

import altitude.core.Const
import altitude.core.util.Sha256

/**
 * The PostgreSQL database of this checkout on the test server, which every worktree shares: a run resets its database, and
 * would drop the tables of another's.
 */
object TestPostgres {

  // PostgreSQL cuts a name off at 63 bytes
  private lazy val name: String = {
    val checkout = Path.of(sys.env("ALTITUDE_SOURCE_DIR")).getParent.getParent
    val folder = checkout.getFileName.toString.toLowerCase.replaceAll("[^a-z0-9]+", "-").take(30)
    s"altitude-test-$folder-${Sha256.hex(checkout.toString.getBytes(UTF_8)).take(8)}"
  }

  private var isCreated = false

  /** The config with this checkout's database, which the first call in a JVM creates anew */
  def configured(config: Config): Config = synchronized {
    val serverUrl = config.getString(Const.Conf.POSTGRES_URL)
    if (!isCreated) {
      val (user, password) = (config.getString(Const.Conf.POSTGRES_USER), config.getString(Const.Conf.POSTGRES_PASSWORD))
      Using.resource(DriverManager.getConnection(serverUrl, user, password)) {
        conn =>
          Using.resource(conn.createStatement()) {
            statement =>
              statement.execute(s"""DROP DATABASE IF EXISTS "$name" WITH (FORCE)""")
              statement.execute(s"""CREATE DATABASE "$name"""")
          }
      }: Unit
      isCreated = true
    }
    config.withValue(
      Const.Conf.POSTGRES_URL,
      ConfigValueFactory.fromAnyRef(serverUrl.substring(0, serverUrl.lastIndexOf('/') + 1) + name))
  }
}
