package altitude.core.models

/**
 * The refresh of an External asset whose original was rewritten, as it goes through the stages of an import that read the file:
 * the asset is the one there was, with what is read of its file now. `keptFaces` are the Faces it has and keeps, as the file has
 * the same picture still; none where they are detected again.
 */
case class AssetRefresh(file: ImportOrigin.Source.External, keptFaces: Option[List[Face]])
