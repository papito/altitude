package altitude.core.models

enum AssetRefresh:
  def keptFaces: Option[List[Face]]

  case OfExternalFile(file: ImportOrigin.Source.External, keptFaces: Option[List[Face]])

  case OfVersion(change: VersionChange, isStored: Boolean, keptFaces: Option[List[Face]] = None)

  def external: Option[ImportOrigin.Source.External] = this match
    case OfExternalFile(file, _) => Some(file)
    case _: OfVersion => None
