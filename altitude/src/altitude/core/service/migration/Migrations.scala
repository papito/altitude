package altitude.core.service.migration

import altitude.core.models.StepMessage

/** A schema version, and the steps, in order, that bring a database to it from the version before */
final case class MigrationVersion(number: Int, steps: List[MigrationStep]):
  require(steps.distinctBy(_.key).size == steps.size, s"Two Migration steps of version $number have the same key")

/** The registry of the app's Migrations */
object Migrations:
  /** The schema version that the registry starts from */
  private val FIRST_VERSION = 1

  /** Every later version, in ascending order */
  val VERSIONS: List[MigrationVersion] = List(
    MigrationVersion(2, List(ScriptStep("add-custom-fields", StepMessage("Prepare the database for Custom fields"))))
  )

  /** What users are told of the copy made of a SQLite database before the first step. The copy is no step of any version. */
  val SNAPSHOT: StepMessage = StepMessage("Save a copy of the database")

  /** Names that copy among the steps shown to users */
  val SNAPSHOT_KEY = "snapshot"

  /** The schema version that a build with these versions needs */
  def latestOf(versions: List[MigrationVersion]): Int = versions.lastOption.fold(FIRST_VERSION)(_.number)
