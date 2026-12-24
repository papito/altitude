package altitude.core.controller

import altitude.test.TestMigrations
import java.nio.file.Files
import java.nio.file.Path

import scala.collection.mutable

import altitude.core.App
import altitude.core.service.migration.MigrationService
import altitude.core.service.migration.MigrationVersion

/**
 * `App` as a later build would have it, with the two schema versions of [[TestMigrations]]. Each argument names a data step by
 * its key. `<key>` makes the step fail on its first try. `<key>=<file>` holds the step's first batch, done but not saved, until
 * the file is deleted.
 */
object LaterApp:
  /** Printed once a batch is held */
  val HOLDING = "Holding a batch"

  def main(arguments: Array[String]): Unit =
    val failing = mutable.Set(arguments*)
    val holds = mutable.Map.from(arguments.collect { case s"$key=$file" => key -> Path.of(file) })

    run(TestMigrations.versions(beforeSave = (key, batch) =>
      if failing.remove(key) then throw RuntimeException("The step was made to fail")
      holds.remove(key).foreach {
        file =>
          println(HOLDING)
          while Files.exists(file) do Thread.sleep(20)
      }
      batch))

  def run(versions: List[MigrationVersion]): Unit =
    App.newMigrationService = MigrationService(_, _, versions, TestMigrations.SCRIPTS_DIR)
    App.main(Array.empty)
