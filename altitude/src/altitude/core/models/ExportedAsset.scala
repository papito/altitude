package altitude.core.models

case class ExportedAsset(
    assetId: String,
    fileName: String,
    folderPath: List[String],
    sizeBytes: Long,
    isExternal: Boolean,
    isUnreadable: Boolean,
    isHidden: Boolean = false)
