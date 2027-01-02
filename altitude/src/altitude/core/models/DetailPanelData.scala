package altitude.core.models

case class DetailPanelData(
    asset: Asset,
    faces: List[(Face, Person)],
    folderPath: List[Folder],
    albums: List[Album],
    location: Option[Location],
    fields: List[AssetField],
    curationSet: Option[CurationSet.Summary],
    stack: Option[List[Asset]],
    stackOthersByLocation: Map[String, Int])
