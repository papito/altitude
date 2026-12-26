package altitude.core.models

import java.time.Instant

case class ImportEntry(
    anImport: Import,
    openedAt: Option[Instant],
    deliveredBy: Option[String],
    destination: Option[String],
    isInterrupted: Boolean)

case class ImportHistory(entries: List[ImportEntry], total: Int):
  def inProgress: List[ImportEntry] = entries.filter(_.anImport.isInProgress)

  def earlier: List[ImportEntry] = entries.filterNot(_.anImport.isInProgress)

case class ImportFiles(anImport: Import, outcome: Option[ImportOutcome], files: List[ImportFile]):
  def total: Int = outcome.fold(anImport.total)(anImport.count)
