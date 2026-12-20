package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AssetEdit
import altitude.core.models.EditRecipe

trait AssetEditDao extends BaseDao[AssetEdit]:

  /** None when the asset was never edited */
  def get(assetId: String): Option[AssetEdit]

  /** The Edit locked for the transaction (`FOR UPDATE` on PostgreSQL), so its writers take turns; None locks nothing */
  def getForUpdate(assetId: String): Option[AssetEdit]

  /** The Edits of the assets, locked as [[getForUpdate]] locks one, in one statement and in asset ID order */
  def getForUpdate(assetIds: Set[String]): List[AssetEdit]

  /**
   * For each of these that an Edit names as its Kept original, the asset of that Edit, unless that is marked for purging: a
   * restore of such a Kept original reverts nothing. One statement, nothing locked.
   */
  def editedAssetsOf(keptOriginalIds: Set[String]): Map[String, String]

  /**
   * The asset's first Edit. The caller holds the asset's lock (`AssetDao.lockUnpurged`), which every save takes before the Edit,
   * so no other first save inserts it meanwhile.
   */
  def insert(edit: AssetEdit, accountId: String): Unit

  /** With `keptOriginalId`, links the Kept original in the same write; without, leaves the link as it is */
  def save(
      assetId: String,
      editVersion: Int,
      recipe: EditRecipe,
      isEdited: Boolean,
      width: Int,
      height: Int,
      accountId: String,
      keptOriginalId: Option[String]): Unit

  /**
   * Has the Edit of each asset be the identity as its next edit version, not edited, of the upright size given, and name no Kept
   * original, in one statement however many they are. An Edit that is not edited only loses its link. The rendered version and
   * the revisions used stay, so the render sees an edit version that is not rendered.
   */
  def revert(uprightSizes: Map[String, (Int, Int)]): Unit

  /** Records the edit version whose edited images are stored, and the highest image revision the asset has used */
  def setRendered(assetId: String, editVersion: Int, lastRev: Int): Unit

  /**
   * Has the asset's Edit be rendered again, as its original is another one now, whose edited size is that given, or not known for
   * one that no Edit changes; how many rows changed
   */
  def setToRender(assetId: String, editedSize: Option[(Int, Int)]): Int

  /** The assets whose Edit's edit version is not rendered */
  def pendingRenders(): List[String]

  /** Those of the assets whose Edit's edit version is not rendered, in one statement however many they are */
  def pendingRendersOf(assetIds: Set[String]): List[String]
