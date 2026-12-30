package altitude.core.models

case class DetailPanelData(
    asset: Asset,
    faces: List[(Face, Person)],
    folderPath: List[Folder],
    albums: List[Album],
    location: Option[Location],
    fields: List[AssetField],
    curationSet: Option[Members],
    stack: Option[Members],
    stackOthersByLocation: Map[String, Int])

case class Members(assets: List[Asset], total: Int)
