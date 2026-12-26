package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Person

object PersonDao:
  case class MovedCover(personId: String, faceId: String, givenFaceId: Option[String])

trait PersonDao extends BaseDao[Person]:
  def getAll: Map[String, Person]

  def getInBuckets(buckets: Set[String]): List[Person]

  def getTriagedAssetCounts: Map[String, Int]

  def getLiveByNameKey(nameKey: String): Option[Person]

  def lockName(nameKey: String): Unit

  def getAssignable: List[Person]

  def recycleFacesForAssets(assetIds: Set[String]): Unit
  def restoreFacesForAssets(assetIds: Set[String]): Unit

  def lockAssetPeople(assetIds: Set[String]): Set[String]

  def getAssetPeople(assetIds: Set[String]): Set[String]

  def lockAndGetLive(personIds: Set[String]): Set[String]

  def deleteFaceless(personIds: Set[String], keepNamed: Boolean): Set[String]

  def coverMoves(assetIds: Set[String]): List[PersonDao.MovedCover]

  def moveCovers(moves: List[PersonDao.MovedCover]): Unit

  def addDistinct(personId: String, otherId: String): Boolean

  def deleteDistinct(personId: String, otherId: String): Boolean

  def keepMovedCovers(moved: List[PersonDao.MovedCover]): Unit

  def takeMovedCovers(assetIds: Set[String]): List[PersonDao.MovedCover]

  def coveredRecoverable(): Set[String]

  def coveredInTrash(): Set[String]
