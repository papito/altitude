package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.Face
import altitude.core.models.FaceMatch
import altitude.core.models.Person

/** A read of a Face by its ID ([[getById]]) does not find one of a Recoverable asset, as the asset's read by ID does not find it */
trait FaceDao extends BaseDao[Face]:
  def add(face: Face, asset: Asset, person: Person): Face
  def getAssetFaces(assetId: String): List[Face]

  /** In no order, leaving out hidden and bad-match people's as `getAssetFaces` does */
  def getFacesOfAssets(assetIds: Set[String]): List[Face]

  /** Every Face of an asset, those of hidden and bad-match people too, which `getAssetFaces` leaves out */
  def getAllAssetFaces(assetId: String): List[Face]

  def hasFaceOfPerson(assetId: String, personId: String): Boolean

  /** Either person's Faces on the Videos where both have one, in no order: a merge keeps one Face per Person per Video */
  def getFacesOnSharedVideos(personId: String, otherPersonId: String): List[Face]

  /** Best detection score first, then by ID. A Face on an asset in the Trash is left out: it can be no cover there. */
  def getTopFaces(personId: String, limit: Int): List[Face]

  /** The cover a person takes when a Face of theirs goes: the first of [[getTopFaces]]. When assets go, `PersonDao.coverMoves` */
  def getBestCoverCandidate(personId: String): Option[Face]

  /**
   * The enrolled Faces closest first, under the cosine distance `distanceThreshold`, each as its Person and distance; none of a
   * bad-match or merged-away person
   */
  def searchClosestFaceMatches(features: Array[Float], matchCount: Int, distanceThreshold: Double): List[FaceMatch]

  /** The Face's vector, from the engine's vector store: the model never carries it */
  def getFeatures(faceId: String): Option[Array[Float]]

  /** Each person's average face, the L2-normalized mean of their enrolled Faces' vectors; one with no enrolled Face has no entry */
  def getAverageFaces(personIds: Set[String]): Map[String, Array[Float]]

  /** As [[searchClosestFaceMatches]], leaving out `excludedPersonId`'s Faces */
  def searchNearestFacesOfOthers(
      features: Array[Float],
      excludedPersonId: String,
      limit: Int,
      distanceThreshold: Double): List[Face]

  /**
   * The enrolled Faces nearest first, at any distance, of whoever may be suggested to the person for a merge: visible people with
   * a photo outside the Trash, never with the person in a still image nor marked as different from them, and none with a name
   * where the person has one
   */
  def searchNearestMergeableFaces(features: Array[Float], person: Person, limit: Int): List[Face]
