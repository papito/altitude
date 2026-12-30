package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AssetVersion

trait AssetVersionDao extends BaseDao[AssetVersion]:
  def getChecksums(assetIds: Set[String]): Map[String, Set[String]]

  /** The assets, in the Trash too, of which a version before the latest has the content */
  def getAssetsOnceWith(checksum: String): Set[String]
