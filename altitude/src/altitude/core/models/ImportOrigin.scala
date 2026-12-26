package altitude.core.models

import java.nio.file.Path
import java.nio.file.attribute.FileTime

object ImportOrigin:
  enum Source:
    case Staged

    case Watched(file: Path)

    case External(externalFolderId: String, directory: String, relPath: String, path: Path, sizeBytes: Long, modifiedAt: FileTime)

case class ImportOrigin(
    importFileId: String,
    folderPath: Seq[String] = Seq.empty,
    source: ImportOrigin.Source = ImportOrigin.Source.Staged):

  def external: Option[ImportOrigin.Source.External] = source match
    case file: ImportOrigin.Source.External => Some(file)
    case _ => None
