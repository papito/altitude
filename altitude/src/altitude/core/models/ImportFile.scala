package altitude.core.models

import java.time.LocalDateTime

import altitude.core.Const

/** What became of an Import file. Persist `dbValue`, never the enum name; it also names the Import's counter of the outcome. */
enum ImportOutcome(val dbValue: String, val label: String):
  case Pending extends ImportOutcome("pending", "pending")
  case Imported extends ImportOutcome("imported", "imported")
  case Duplicate extends ImportOutcome("duplicate", "already in the Library")
  case Unsupported extends ImportOutcome("unsupported", "unsupported")
  case Failed extends ImportOutcome("failed", "failed")

object ImportOutcome:
  /** The outcomes a file settles with, in the order the Import history shows them */
  val settled: List[ImportOutcome] = List(Imported, Duplicate, Unsupported, Failed)

  def fromDbValue(value: String): ImportOutcome =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown Import outcome: $value"))

/**
 * One file of an Import with its outcome. `relPath` is its path as delivered (its name for an upload of files). `reason` explains
 * the outcome where there is something to say. `assetId` is the asset an imported file became, or the one a duplicate matches,
 * until that asset is purged.
 */
case class ImportFile(
    id: Option[String] = None,
    importId: String,
    relPath: String,
    outcome: ImportOutcome = ImportOutcome.Pending,
    reason: Option[String] = None,
    assetId: Option[String] = None,
    sizeBytes: Long,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel:

  def displayReason: Option[String] =
    if outcome != ImportOutcome.Failed then reason
    else
      reason.map {
        case "The path holds a NUL character, which cannot be stored" => Const.Msg.Err.PATH_HOLDS_NUL
        case "The copy it matched is not in the Library" => Const.Msg.Err.COPY_NOT_IN_LIBRARY
        case "SamePersonDetectedTwiceException" => Const.Msg.Err.SAME_PERSON_DETECTED_TWICE
        case s"A folder of the path cannot be created: $why" =>
          val current = if why == "Shorten this value" then Const.Msg.Err.NAME_KEY_TOO_LONG else why
          Const.Msg.Err.DESTINATION_FOLDER_NAME.format(current)
        case other => other
      }
