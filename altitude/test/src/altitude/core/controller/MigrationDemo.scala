package altitude.core.controller

import altitude.test.TestAltitudeApp
import altitude.test.TestMigrations
import org.slf4j.MDC

import scala.util.Using

import altitude.core.Const
import altitude.core.Environment
import altitude.core.RequestContext
import altitude.core.models.AccountType
import altitude.core.models.Storage
import altitude.core.models.User

/**
 * Shows the migration page at work (`make migration-demo`): [[LaterApp]] with slow steps, on a new database in the working
 * directory. With the argument `fail`, the first data step fails once, after a quarter of its items.
 */
object MigrationDemo:
  private val ASSETS = 24318
  // Makes each data step take about a minute
  private val BATCH_MILLIS = 4

  private val ADMIN = User(email = "demo@example.com", username = "demo", name = "Demo", accountType = AccountType.Admin)
  private val PASSWORD = "demo-password"

  def main(arguments: Array[String]): Unit =
    require(
      Environment.CURRENT == Environment.Name.TEST,
      "The demo needs ALTITUDE_ENV=test. Any other environment could lead it to a real database")
    var fails = arguments.contains("fail")

    setUp()
    println(s"\nOpen the address below and start the upgrade as ${ADMIN.username} with the password $PASSWORD\n")
    LaterApp.run(
      TestMigrations.versions(
        ASSETS,
        (_, batch) =>
          Thread.sleep(BATCH_MILLIS)
          if fails && batch.position.toInt > ASSETS / 4 then
            fails = false
            throw RuntimeException("The step was made to fail")
          batch
      ))

  /** Makes an installation at the app's own schema version. Its assets are rows with no files, as importing so many takes hours. */
  private def setUp(): Unit =
    val app = TestAltitudeApp.build(Const.DbEngineName.SQLITE)
    try
      app.service.system.initializeSystem("Family photos", Storage.ThisServer, ADMIN, PASSWORD)
      app.txManager.withTransaction {
        Using.resource(RequestContext.getConn.createStatement())(_.executeUpdate(s"""
          INSERT INTO asset (id, repository_id, owner_user_id, checksum, media_type, media_subtype, mime_type, area_size,
                             filename, size_bytes, stored_bytes, is_triaged, is_pipeline_processed, is_face_scanned, original_owner,
                             filename_sort)
            WITH RECURSIVE number (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM number WHERE n < $ASSETS)
          SELECT printf('%036d', n), repository.id, account.id, printf('%064d', n), 'image', 'jpeg', 'image/jpeg', 1,
                 'IMG_' || n || '.jpg', 1, 1, TRUE, TRUE, TRUE,
                 json_object('id', account.id, 'name', account.name, 'username', username, 'email', email), n
            FROM number, repository, account
        """))
      }
    finally
      TestAltitudeApp.shutDown(app)
      // The setup signs its Admin in on this thread
      RequestContext.clear()
      MDC.clear()
