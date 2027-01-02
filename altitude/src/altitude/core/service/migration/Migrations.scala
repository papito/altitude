package altitude.core.service.migration

import altitude.core.models.StepMessage

final case class MigrationVersion(number: Int, steps: List[MigrationStep]):
  require(steps.distinctBy(_.key).size == steps.size, s"Two Migration steps of version $number have the same key")

object Migrations:
  private val FIRST_VERSION = 1

  val VERSIONS: List[MigrationVersion] = List(
    MigrationVersion(2, List(ScriptStep("add-custom-fields", StepMessage("Prepare the database for Custom fields")))),
    MigrationVersion(3, List(ScriptStep("raise-describe-limit", StepMessage("Raise the limit of Describe results")))),
    MigrationVersion(4, List(ScriptStep("one-location-per-asset", StepMessage("Allow one Location for each asset")))),
    MigrationVersion(5, List(ScriptStep("turn-on-place-search", StepMessage("Turn on place-name search")))),
    MigrationVersion(6, List(ScriptStep("add-deleted-libraries", StepMessage("Prepare the database for deleting Libraries")))),
    MigrationVersion(7, List(ScriptStep("add-library-history", StepMessage("Prepare the database for the Library history")))),
    MigrationVersion(8, List(ScriptStep("add-asset-versions", StepMessage("Prepare the database for asset versions")))),
    MigrationVersion(9, List(ScriptStep("add-near-duplicates", StepMessage("Prepare the database for duplicate detection")))),
    MigrationVersion(
      10,
      List(
        DataStep(
          "make-large-previews",
          StepMessage(
            "Make larger previews",
            Some("This step reads every photo and video, and can take hours in a large Library.")),
          LargePreviews
        ))
    )
  )

  val SNAPSHOT: StepMessage = StepMessage("Save a copy of the database")

  val SNAPSHOT_KEY = "snapshot"

  def latestOf(versions: List[MigrationVersion]): Int = versions.lastOption.fold(FIRST_VERSION)(_.number)
