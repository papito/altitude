package altitude.core.models

import java.nio.file.Path
import java.nio.file.attribute.FileTime

object ImportOrigin:
  /** What holds the file that an Import file is of */
  enum Source:
    /** Its staged file alone, as an upload delivers it */
    case Staged

    /** A Watch folder's `file`, which its staged copy was made from */
    case Watched(file: Path)

    /**
     * A file of an External folder's directory, read where it is, at `path`: it has no staged copy, and nothing writes, moves or
     * deletes it. `directory` is the External folder's path as it was read there. `relPath`, its path below the directory, the
     * size and the modified time are as the scan found it, which the External folder's memory has it by.
     */
    case External(externalFolderId: String, directory: String, relPath: String, path: Path, sizeBytes: Long, modifiedAt: FileTime)

/**
 * Where a file in the import pipeline came from: the Import file to settle, the folders under the Import's destination it lands
 * in (none for a file at the top of the delivery), and what holds the file
 */
case class ImportOrigin(
    importFileId: String,
    folderPath: Seq[String] = Seq.empty,
    source: ImportOrigin.Source = ImportOrigin.Source.Staged):

  /** The file of an External folder it is, if it is one */
  def external: Option[ImportOrigin.Source.External] = source match
    case file: ImportOrigin.Source.External => Some(file)
    case _ => None
