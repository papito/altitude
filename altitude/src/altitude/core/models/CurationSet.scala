package altitude.core.models

case class CurationFrame(asset: Asset, faces: List[Face], inAlbumOrLocation: Boolean, histogram: Option[Histogram] = None):

  def isMeasured: Boolean = asset.imageQuality.isDefined

enum BundleKind:
  case PoorFaces, EyesClosed, Blurry, TooDark, TooBright

case class BundledFrame(frame: CurationFrame, otherProblems: List[BundleKind])

case class CurationBundle(kind: BundleKind, frames: List[BundledFrame])

case class CurationOutcome(change: LibraryChange.Curate, undo: String):

  def sequenceOf: Map[String, String] = change.restoration.sequenceOf

  def recycled: Set[String] = change.restoration.assetIds

case class CurationFaceRow(personId: String, faces: Map[String, Face])

object CurationSet:
  case class Summary(sequenceId: String, size: Int)

case class CurationSet(
    frames: List[CurationFrame],
    bundles: List[CurationBundle],
    contenders: List[CurationFrame],
    closedEyes: Set[(String, String)] = Set.empty,
    heldBack: Int = 0):

  def stripFrames: List[CurationFrame] = contenders ++ bundles.flatMap(_.frames.map(_.frame))

  def faceRows: List[CurationFaceRow] =
    val placed = for
      frame <- stripFrames
      face <- frame.faces
      personId <- face.personId
    yield (personId, frame.asset.persistedId, face)

    placed
      .groupBy(_._1)
      .toList
      .sortBy((personId, faces) => (-faces.map(_._2).distinct.size, placed.indexWhere(_._1 == personId)))
      .map((personId, faces) => CurationFaceRow(personId, faces.groupMap(_._2)(_._3).view.mapValues(_.maxBy(_.quality)).toMap))
