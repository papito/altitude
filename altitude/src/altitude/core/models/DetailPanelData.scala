package altitude.core.models

case class DetailPanelData(
    asset: Asset,
    faces: List[(Face, Person)],
    folderPath: List[Folder],
    albums: List[Album],
    location: Option[Location],
    fields: List[AssetField],
    curationSetSize: Option[Int],
    stack: Option[Stack],
    stackPrimary: Option[StackPrimary])

case class StackPrimary(asset: Asset, width: Int, height: Int)
