package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.tables.AssetEditRow
import altitude.core.models.AssetEdit
import altitude.core.models.EditRecipe
import altitude.core.util.Util

/** Every statement here is hand-written and carries `repository_id`. The recipe is `jsonb` on PostgreSQL, read back as text. */
abstract class AssetEditDao(override val config: Config) extends BaseDao[AssetEdit] with altitude.core.dao.AssetEditDao:
  final override val tableName = "asset_edit"

  final override type Row[T[_]] = AssetEditRow[T]
  final override protected def table: Table[Row] = AssetEditRow

  private val F = FieldConst.AssetEdit

  override protected def toModel(row: AssetEditRow[Sc]): AssetEdit =
    AssetEdit(
      assetId = row.assetId,
      recipe = EditRecipe.parse(row.recipe),
      editVersion = row.editVersion,
      renderedVersion = row.renderedVersion,
      lastRev = row.lastRev,
      isEdited = row.isEdited,
      width = row.width,
      height = row.height,
      updatedByAccountId = row.updatedByAccountId,
      keptOriginalId = row.keptOriginalId,
      createdAt = row.createdAt.map(toLocalDateTime),
      updatedAt = row.updatedAt.map(toLocalDateTime)
    )

  override protected def makeModel(rec: Map[String, AnyRef]): AssetEdit =
    AssetEdit(
      assetId = rec(F.ASSET_ID).toString,
      recipe = EditRecipe.parse(rec(F.RECIPE).toString),
      editVersion = getIntField(rec(F.EDIT_VERSION)),
      renderedVersion = Option(rec(F.RENDERED_VERSION)).map(getIntField),
      lastRev = getIntField(rec(F.LAST_REV)),
      isEdited = getBooleanField(rec(F.IS_EDITED)),
      width = getIntField(rec(F.WIDTH)),
      height = getIntField(rec(F.HEIGHT)),
      updatedByAccountId = Option(rec(F.UPDATED_BY_ACCOUNT_ID)).map(_.toString),
      keptOriginalId = Option(rec(F.KEPT_ORIGINAL_ID)).map(_.toString),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT)),
      updatedAt = getDateTimeField(rec.get(FieldConst.UPDATED_AT))
    )

  private def repositoryId: String = RequestContext.getRepository.persistedId

  private val byAsset = s"${FieldConst.REPO_ID} = ? AND ${F.ASSET_ID} = ?"

  /** An unrendered edit version, NULL counting as unlike any: spelled as partial index `asset_edit_01` is, so it is used */
  protected def versionNotRendered: String

  override def get(assetId: String): Option[AssetEdit] =
    manyBySqlQuery(s"SELECT * FROM $tableName WHERE $byAsset", List(repositoryId, assetId)).headOption.map(makeModel)

  override def getForUpdate(assetId: String): Option[AssetEdit] =
    manyBySqlQuery(s"SELECT * FROM $tableName WHERE $byAsset $forUpdate", List(repositoryId, assetId)).headOption.map(makeModel)

  override def getForUpdate(assetIds: Set[String]): List[AssetEdit] =
    if assetIds.isEmpty then return Nil

    val sql = s"""
      SELECT *
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ? AND ${F.ASSET_ID} $inIdSet
       ORDER BY ${F.ASSET_ID}
       $forUpdate
    """
    manyBySqlQuery(sql, List(repositoryId, idSet(assetIds))).map(makeModel)

  override def editedAssetsOf(keptOriginalIds: Set[String]): Map[String, String] =
    if keptOriginalIds.isEmpty then return Map.empty

    val sql = s"""
      SELECT e.${F.KEPT_ORIGINAL_ID}, e.${F.ASSET_ID}
        FROM ${AssetEditRow.revertingLinks}
       WHERE e.${FieldConst.REPO_ID} = ? AND e.${F.KEPT_ORIGINAL_ID} $inIdSet
    """
    manyBySqlQuery(sql, List(repositoryId, idSet(keptOriginalIds))).map {
      rec => rec(F.KEPT_ORIGINAL_ID).toString -> rec(F.ASSET_ID).toString
    }.toMap

  override def insert(edit: AssetEdit, accountId: String): Unit =
    val sql = s"""
      INSERT INTO $tableName (${FieldConst.REPO_ID}, ${F.ASSET_ID}, ${F.RECIPE}, ${F.EDIT_VERSION}, ${F.IS_EDITED}, ${F.WIDTH},
                              ${F.HEIGHT}, ${F.UPDATED_BY_ACCOUNT_ID}, ${F.KEPT_ORIGINAL_ID}, ${FieldConst.CREATED_AT})
           VALUES (?, ?, $jsonFunc, ?, ?, ?, ?, ?, ?, ?)
      """
    val values = List(
      repositoryId,
      edit.assetId,
      ujson.write(edit.recipe.toJson),
      edit.editVersion,
      nativeBool(edit.isEdited),
      edit.width,
      edit.height,
      accountId,
      edit.keptOriginalId.orNull,
      nativeUtcTimestamp(Util.utcNow)
    )
    addRecord(sql, values)

  override def save(
      assetId: String,
      editVersion: Int,
      recipe: EditRecipe,
      isEdited: Boolean,
      width: Int,
      height: Int,
      accountId: String,
      keptOriginalId: Option[String]): Unit =
    val kept = if keptOriginalId.isDefined then s", ${F.KEPT_ORIGINAL_ID} = ?" else ""
    val sql = s"""
      UPDATE $tableName
         SET ${F.RECIPE} = $jsonFunc, ${F.EDIT_VERSION} = ?, ${F.IS_EDITED} = ?, ${F.WIDTH} = ?, ${F.HEIGHT} = ?,
             ${F.UPDATED_BY_ACCOUNT_ID} = ?$kept
       WHERE $byAsset
      """
    val values = List(ujson.write(recipe.toJson), editVersion, nativeBool(isEdited), width, height, accountId) :::
      keptOriginalId.toList ::: List(repositoryId, assetId)
    val updated = updateByBySql(sql, values)
    require(updated == 1, s"The Edit of asset [$assetId] has $updated rows, not one")

  override def revert(uprightSizes: Map[String, (Int, Int)]): Unit =
    if uprightSizes.isEmpty then return

    // PostgreSQL reads the rows from memory as text: the sizes are cast, and the set finds the Edits by their key, which the join
    // would cast to text. The tables share column names, so each is qualified
    def size(column: String) = s"CAST(${jsonRowColumn("r", column)} AS INTEGER)"
    def ifEdited(column: String, value: String) =
      s"$column = CASE WHEN $tableName.${F.IS_EDITED} THEN $value ELSE $tableName.$column END"
    val sql = s"""
      UPDATE $tableName
         SET ${ifEdited(F.RECIPE, jsonFunc)}, ${ifEdited(F.EDIT_VERSION, s"$tableName.${F.EDIT_VERSION} + 1")},
             ${ifEdited(F.WIDTH, size(F.WIDTH))}, ${ifEdited(F.HEIGHT, size(F.HEIGHT))},
             ${F.IS_EDITED} = FALSE, ${F.KEPT_ORIGINAL_ID} = NULL
        FROM ${jsonRows("r", List(F.ASSET_ID, F.WIDTH, F.HEIGHT), json = Set.empty)}
       WHERE $tableName.${FieldConst.REPO_ID} = ?
         AND $tableName.${F.ASSET_ID} $inIdSet
         AND $tableName.${F.ASSET_ID} = ${jsonRowColumn("r", F.ASSET_ID)}
    """
    val rows = uprightSizes.map {
      case (assetId, (width, height)) => ujson.Obj(F.ASSET_ID -> assetId, F.WIDTH -> width, F.HEIGHT -> height)
    }
    val values = List(ujson.write(EditRecipe.Identity.toJson), jsonRowsBind(rows), repositoryId, idSet(uprightSizes.keySet))
    val updated = updateByBySql(sql, values)
    require(updated == uprightSizes.size, s"${uprightSizes.size} Edits to revert, $updated reverted")

  override def setRendered(assetId: String, editVersion: Int, lastRev: Int): Unit =
    val sql = s"UPDATE $tableName SET ${F.RENDERED_VERSION} = ?, ${F.LAST_REV} = ? WHERE $byAsset"
    val updated = updateByBySql(sql, List(editVersion, lastRev, repositoryId, assetId))
    require(updated == 1, s"The Edit of asset [$assetId] has $updated rows, not one")

  override def setToRender(assetId: String, editedSize: Option[(Int, Int)]): Int =
    val size = if editedSize.isDefined then s", ${F.WIDTH} = ?, ${F.HEIGHT} = ?" else ""
    val sql = s"UPDATE $tableName SET ${F.RENDERED_VERSION} = NULL$size WHERE $byAsset"
    updateByBySql(sql, editedSize.toList.flatMap((width, height) => List(width, height)) ::: List(repositoryId, assetId))

  override def pendingRenders(): List[String] =
    val sql = s"SELECT ${F.ASSET_ID} FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND $versionNotRendered"
    manyBySqlQuery(sql, List(repositoryId)).map(_(F.ASSET_ID).toString)

  override def pendingRendersOf(assetIds: Set[String]): List[String] =
    if assetIds.isEmpty then return Nil

    val sql = s"""
      SELECT ${F.ASSET_ID}
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ? AND ${F.ASSET_ID} $inIdSet AND $versionNotRendered
    """
    manyBySqlQuery(sql, List(repositoryId, idSet(assetIds))).map(_(F.ASSET_ID).toString)
