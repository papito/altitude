package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.Face
import altitude.core.models.FaceMatch
import altitude.core.models.Person

trait FaceDao extends BaseDao[Face]:
  def add(face: Face, asset: Asset, person: Person): Face
  def getAssetFaces(assetId: String): List[Face]

  def getFacesOfAssets(assetIds: Set[String]): List[Face]

  def getAllAssetFaces(assetId: String): List[Face]

  def hasFaceOfPerson(assetId: String, personId: String): Boolean

  def getLiveAssetIds(personId: String): Set[String]

  def getFacesOnSharedVideos(personId: String, otherPersonId: String): List[Face]

  def getTopFaces(personId: String, limit: Int): List[Face]

  def getBestCoverCandidate(personId: String): Option[Face]

  def searchClosestFaceMatches(features: Array[Float], matchCount: Int, distanceThreshold: Double): List[FaceMatch]

  def getFeatures(faceId: String): Option[Array[Float]]

  def getAverageFaces(personIds: Set[String]): Map[String, Array[Float]]

  def searchNearestFacesOfOthers(
      features: Array[Float],
      excludedPersonId: String,
      limit: Int,
      distanceThreshold: Double): List[Face]

  def searchNearestMergeableFaces(features: Array[Float], person: Person, limit: Int): List[Face]
