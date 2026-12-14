package altitude.core.models

import java.time.Instant

/**
 * An Import as the Import history shows it. `deliveredBy` is the delivering account's name, for a scan the owner's of what was
 * scanned, and none once that account is deleted; `destination` is the path of the folder its files went into, the last one it
 * had for a folder deleted since, and none for Triage alone; `isInterrupted` is whether a restart failed files of it.
 */
case class ImportEntry(
    anImport: Import,
    openedAt: Option[Instant],
    deliveredBy: Option[String],
    destination: Option[String],
    isInterrupted: Boolean)

/** The top of a Library's Import history, the Imports in progress first, then the newest first, of `total` Imports in all */
case class ImportHistory(entries: List[ImportEntry], total: Int):
  def inProgress: List[ImportEntry] = entries.filter(_.anImport.isInProgress)

  def earlier: List[ImportEntry] = entries.filterNot(_.anImport.isInProgress)

/** The first `files` of an Import in path order, those of one outcome when `outcome` is given */
case class ImportFiles(anImport: Import, outcome: Option[ImportOutcome], files: List[ImportFile]):
  /** How many files the Import has under the filter, by its counters */
  def total: Int = outcome.fold(anImport.total)(anImport.count)
