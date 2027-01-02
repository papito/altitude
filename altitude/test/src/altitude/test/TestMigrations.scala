package altitude.test

import java.nio.file.Files
import java.nio.file.Path

import scala.util.Using

import altitude.core.Altitude
import altitude.core.models.StepMessage
import altitude.core.service.migration.Batch
import altitude.core.service.migration.BatchedWork
import altitude.core.service.migration.DataStep
import altitude.core.service.migration.MigrationVersion
import altitude.core.service.migration.ScriptStep
import altitude.core.service.migration.StepContext

/**
 * Two schema versions after the app's own, as a later build would have them. Each script, and each batch of a data step, adds a
 * row to the table `step_log`.
 */
object TestMigrations {

  /** The folder of the versions' scripts */
  val SCRIPTS_DIR = "/schema-scripts/two-ahead"

  private val BATCH_SIZE = 2

  /**
   * Version 11 has a script, then a data step. Version 12 has a data step that writes a file for each item, then a script.
   *
   * @param items
   *   how many items each data step has. It does two in a batch, and its position is the number of the last one done.
   * @param beforeSave
   *   is given a step's key and a batch that is done but not saved, and answers the batch to save. It may wait, which slows the
   *   step down or holds it there, or throw, as if the step failed or the server stopped at that batch.
   */
  def versions(items: Int = 5, beforeSave: (String, Batch) => Batch = (_, batch) => batch): List[MigrationVersion] = {
    require(Altitude.SCHEMA_VERSION == 10, "The test's versions are the two after the app's: renumber them and their scripts")

    def dataStep(key: String, message: StepMessage)(work: (StepContext, Int) => Unit): DataStep =
      DataStep(key, message, new ItemWork(key, items, beforeSave, work))

    List(
      MigrationVersion(
        11,
        List(
          ScriptStep("add-log", StepMessage("Add a change log")),
          dataStep("log-items", StepMessage("Add every photo to the change log", Some("This step reads every photo.")))(
            (_, _) => ())
        )
      ),
      MigrationVersion(
        12,
        List(
          dataStep("write-files", StepMessage("Write a details file for every photo")) {
            (context, item) =>
              val file = fileOf(context.filesDir, item)
              Files.createDirectories(file.getParent)
              Files.writeString(file, s"Item $item"): Unit
          },
          ScriptStep("finish-log", StepMessage("Finish the change log"))
        )
      )
    )
  }

  /** The file that version 12 writes for an item */
  def fileOf(filesDir: Path, item: Int): Path = filesDir.resolve("step-files").resolve(s"$item.txt")

  private class ItemWork(key: String, items: Int, beforeSave: (String, Batch) => Batch, work: (StepContext, Int) => Unit)
    extends BatchedWork {

    override def count(context: StepContext): Int = items

    override def nextBatch(context: StepContext, after: Option[String]): Option[Batch] = {
      val batch = (after.fold(1)(_.toInt + 1) to items).take(BATCH_SIZE)
      batch.lastOption.map {
        last =>
          batch.foreach(work(context, _))
          log(context, last)
          beforeSave(key, Batch(last.toString, batch.size))
      }
    }

    private def log(context: StepContext, item: Int): Unit = {
      val sql = """
        INSERT INTO step_log (id, step, item, found_version, upgrading_to)
             SELECT (SELECT COUNT(*) FROM step_log) + 1, ?, ?, version, upgrading_to FROM system
      """
      Using.resource(context.connection.prepareStatement(sql)) {
        statement =>
          statement.setString(1, key)
          statement.setInt(2, item)
          statement.executeUpdate(): Unit
      }
    }
  }
}
