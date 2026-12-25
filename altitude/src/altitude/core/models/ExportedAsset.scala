package altitude.core.models

/**
 * An asset as an Export takes it. `folderPath` has the names of the folders from the top-level one down to the asset's own, and
 * is empty for an asset of the root folder or of none. The type and the size are the original's, also where `isEdited` says that
 * the asset is shown with its Edit. `isUnreadable` is what the last scan knows of an External asset's original, and `isHidden`
 * says that the asset comes with its Stack's primary.
 */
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
