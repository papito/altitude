package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AssetType
import altitude.core.models.NearDuplicatePair
import altitude.core.models.Picture
import altitude.core.models.SceneEmbedding

object NearDuplicateDao:
  case class Copy(assetId: String, ownerUserId: String, isTriaged: Boolean, assetType: AssetType)

  case class ShownPair(copy: Copy, other: Copy)

trait NearDuplicateDao extends BaseDao[NearDuplicatePair]:
  def getWaiting: List[String]

  def clearWaiting(assetId: String): Int

  def getCandidates: List[Picture]

  def getEmbeddings(assetIds: Set[String]): Map[String, SceneEmbedding]

  def getDismissed(assetId: String): Set[String]

  def replacePairs(assetId: String, scores: Map[String, Double]): Unit

  def getShown(maxScore: Double): List[NearDuplicateDao.ShownPair]

  def dismiss(assetIds: Set[String]): Int
