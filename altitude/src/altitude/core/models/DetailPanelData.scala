package altitude.core.models

/**
 * What the Detail panel shows of an asset, read in one snapshot. `faces` leaves out bad matches; `folderPath` runs from the top
 * down to the asset's own folder (empty for the root or triage); `fields` holds every Custom field of the Library, those in which
 * the asset has no value too; `curationSetSize` is set when its Sequence has a Curation set, and `stack` when it is in a Stack,
 * with `stackPrimary` where that Stack hides it.
 */
case class DetailPanelData(
    asset: Asset,
    faces: List[(Face, Person)],
    folderPath: List[Folder],
    albums: List[Album],
    locations: List[Location],
    fields: List[AssetField],
    curationSetSize: Option[Int],
    stack: Option[Stack],
    stackPrimary: Option[StackPrimary])

/** The primary of a Stack for its thumbnail, with the size of the picture that its Preview shows */
case class StackPrimary(asset: Asset, width: Int, height: Int)
