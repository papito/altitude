package altitude.core.models

case class ExportedAsset(
    assetId: String,
    fileName: String,
    folderPath: List[String],
    assetType: AssetType,
    sizeBytes: Long,
    isEdited: Boolean,
    isExternal: Boolean,
    isUnreadable: Boolean,
    isHidden: Boolean = false)
