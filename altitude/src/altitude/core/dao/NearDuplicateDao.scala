package altitude.core.dao

import java.time.LocalDateTime

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AssetType
import altitude.core.models.NearDuplicateCopy
import altitude.core.models.NearDuplicatePair
import altitude.core.models.OwnedAsset
import altitude.core.models.Picture
import altitude.core.models.SceneEmbedding

object NearDuplicateDao:
  case class Copy(assetId: String, ownerUserId: String, isTriaged: Boolean, assetType: AssetType, importedAt: LocalDateTime)
    extends OwnedAsset

  case class ShownPair(copy: Copy, other: Copy):
    def copies: List[Copy] = List(copy, other)

trait NearDuplicateDao extends BaseDao[NearDuplicatePair]:
  def getWaiting: List[String]

  def clearWaiting(assetId: String): Int

  def getCandidates: List[Picture]

  def getEmbeddings(assetIds: Set[String]): Map[String, SceneEmbedding]

  def getDismissed(assetId: String): Set[String]

  def replacePairs(assetId: String, scores: Map[String, Double]): Unit

  def getShown(maxScore: Double): List[NearDuplicateDao.ShownPair]

  def getCopies(assetIds: Set[String]): List[NearDuplicateCopy]

  def dismiss(assetIds: Set[String]): Set[(String, String)]

  def undismiss(pairs: Set[(String, String)]): Set[(String, String)]
