package altitude.core.models

case class AssetRefresh(file: ImportOrigin.Source.External, keptFaces: Option[List[Face]])
