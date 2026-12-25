package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.tables.LocationRow
import altitude.core.models.Location
import altitude.core.models.LocationKind
import altitude.core.util.SortKey

abstract class LocationDao(override val config: Config) extends BaseDao[Location] with altitude.core.dao.LocationDao:
  final override val tableName = "location"
  private val membershipTable = "location_asset"

  final override type Row[T[_]] = LocationRow[T]
  final override protected def table: Table[Row] = LocationRow

  override protected val sortKeyColumns: Map[String, String] = Map(FieldConst.Location.NAME -> FieldConst.Location.NAME_SORT)

  // `numOfAssets` and `categoryName` come only from the hand-written queries; the typed paths never select them
  override protected def toModel(row: LocationRow[Sc]): Location =
    Location(
      id = Option(row.id),
      name = row.name,
      kind = kindOf(row.kind),
      categoryId = row.categoryId,
      latitude = row.latitude,
      longitude = row.longitude,
      isTriaged = row.isTriaged
    )

  override protected def makeModel(rec: Map[String, AnyRef]): Location =
    Location(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      name = rec(FieldConst.Location.NAME).asInstanceOf[String],
      kind = kindOf(rec(FieldConst.Location.KIND).asInstanceOf[String]),
      categoryId = Option(rec(FieldConst.Location.CATEGORY_ID)).map(_.asInstanceOf[String]),
      latitude = getDoubleField(rec(FieldConst.Location.LATITUDE)),
      longitude = getDoubleField(rec(FieldConst.Location.LONGITUDE)),
      isTriaged = getBooleanField(rec(FieldConst.Location.IS_TRIAGED)),
      numOfAssets = rec.get(FieldConst.Location.NUM_OF_ASSETS).map(getIntField).getOrElse(0),
      categoryName = rec.get(FieldConst.Location.CATEGORY_NAME).flatMap(Option(_)).map(_.asInstanceOf[String])
    )

  private def kindOf(dbValue: String): LocationKind =
    LocationKind.fromDbValue(dbValue).getOrElse(throw IllegalStateException(s"Unknown location kind stored: $dbValue"))

  override def add(location: Location): Location =
    val id = location.id.getOrElse(BaseDao.genId)

    val sql = s"""
        INSERT INTO $tableName (${FieldConst.ID}, ${FieldConst.REPO_ID}, ${FieldConst.Location.CATEGORY_ID},
                                ${FieldConst.Location.KIND}, ${FieldConst.Location.NAME}, ${FieldConst.Location.NAME_KEY},
                                ${FieldConst.Location.NAME_SORT}, ${FieldConst.Location.LATITUDE}, ${FieldConst.Location.LONGITUDE},
                                ${FieldConst.Location.IS_TRIAGED})
             VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
    """

    val values: List[Any] = List(
      id,
      RequestContext.getRepository.persistedId,
      location.categoryId.orNull,
      location.kind.dbValue,
      location.name,
      location.nameKey,
      SortKey.of(location.name).bytes,
      location.latitude.orNull,
      location.longitude.orNull,
      nativeBool(location.isTriaged)
    )

    addRecord(sql, values)
    location.copy(id = Some(id))

  override def getAll: List[Location] =
    // Path order: Locations sort under their category's name, after the category itself; name order alone would put "Alba"
    // before "Italy"
    val stacks = hiddenMembers("s", membershipTable, FieldConst.Location.LOCATION_ID, FieldConst.Location.ASSET_ID)
    val sql = s"""
      SELECT l.*, p.${FieldConst.Location.NAME} AS ${FieldConst.Location.CATEGORY_NAME}, (
        SELECT COUNT(*)
          FROM $membershipTable la
         WHERE la.${FieldConst.Location.LOCATION_ID} = l.${FieldConst.ID}
      ) - COALESCE(s.hidden, 0) AS ${FieldConst.Location.NUM_OF_ASSETS}
        FROM $tableName l
             LEFT JOIN $tableName p ON p.${FieldConst.ID} = l.${FieldConst.Location.CATEGORY_ID}
             LEFT JOIN $stacks ON s.${FieldConst.Location.LOCATION_ID} = l.${FieldConst.ID}
       WHERE l.${FieldConst.REPO_ID} = ?
       ORDER BY COALESCE(p.${FieldConst.Location.NAME_SORT}, l.${FieldConst.Location.NAME_SORT}),
                CASE WHEN l.${FieldConst.Location.CATEGORY_ID} IS NULL THEN 0 ELSE 1 END,
                l.${FieldConst.Location.NAME_SORT}, l.${FieldConst.ID}
    """

    val repositoryId = RequestContext.getRepository.persistedId
    manyBySqlQuery(sql, List(repositoryId, repositoryId)).map(makeModel)

  override def addAssets(locationId: String, assetIds: Set[String]): Int =
    // Selected from `asset` to drop unknown, foreign and recycled IDs. A member is skipped by the unique index rather than by a
    // test of the table, which cannot see a concurrent add's uncommitted row: that add's row is waited for, then skipped. The
    // rows are written in ID order, so two adds of the same assets wait on each other's rows in one order whatever each reads
    // them by. The count is of the rows that were new. The `WHERE` stays ahead of the `ORDER BY`: SQLite reads an upsert after
    // a `SELECT` with none as a join's `ON`.
    val sql = s"""
      INSERT INTO $membershipTable (${FieldConst.REPO_ID}, ${FieldConst.Location.LOCATION_ID}, ${FieldConst.Location.ASSET_ID})
      SELECT asset.${FieldConst.REPO_ID}, ?, asset.${FieldConst.ID}
        FROM asset
       WHERE asset.${FieldConst.REPO_ID} = ?
         AND asset.${FieldConst.ID} $inIdSet
         AND asset.${FieldConst.Asset.IS_RECYCLED} = ?
       ORDER BY asset.${FieldConst.ID}
          ON CONFLICT DO NOTHING
    """

    val values: List[Any] = List(locationId, RequestContext.getRepository.persistedId, idSet(assetIds), nativeBool(false))

    updateByBySql(sql, values)

  override def removeAssets(locationId: String, assetIds: Set[String]): Int =
    val sql = s"""
      DELETE FROM $membershipTable
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Location.LOCATION_ID} = ?
         AND ${FieldConst.Location.ASSET_ID} $inIdSet
    """

    updateByBySql(sql, List(RequestContext.getRepository.persistedId, locationId, idSet(assetIds)))

  override def removeAssetsFromAllLocations(assetIds: Set[String]): Int =
    val sql = s"""
      DELETE FROM $membershipTable
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Location.ASSET_ID} $inIdSet
    """

    updateByBySql(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))

  override def getAssetIds(locationId: String): Set[String] =
    val sql = s"""
      SELECT ${FieldConst.Location.ASSET_ID}
        FROM $membershipTable
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Location.LOCATION_ID} = ?
    """

    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, locationId))
      .map(_(FieldConst.Location.ASSET_ID).asInstanceOf[String])
      .toSet

  override def getLocationsOfAssets(assetIds: Set[String]): Map[String, List[Location]] =
    // By the index that leads with the asset. Path order as in `getAll`, less the category-first key: a member is never a
    // category
    val sql = s"""
      SELECT l.*, p.${FieldConst.Location.NAME} AS ${FieldConst.Location.CATEGORY_NAME}, la.${FieldConst.Location.ASSET_ID}
        FROM $tableName l
             JOIN $membershipTable la ON la.${FieldConst.Location.LOCATION_ID} = l.${FieldConst.ID}
             LEFT JOIN $tableName p ON p.${FieldConst.ID} = l.${FieldConst.Location.CATEGORY_ID}
       WHERE la.${FieldConst.REPO_ID} = ?
         AND la.${FieldConst.Location.ASSET_ID} $inIdSet
       ORDER BY COALESCE(p.${FieldConst.Location.NAME_SORT}, l.${FieldConst.Location.NAME_SORT}), l.${FieldConst.Location.NAME_SORT},
                l.${FieldConst.ID}
    """

    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))
      .groupMap(_(FieldConst.Location.ASSET_ID).asInstanceOf[String])(makeModel)

  override def getMemberships(assetIds: Set[String]): Map[String, Set[String]] =
    membershipsIn(membershipTable, FieldConst.Location.LOCATION_ID, FieldConst.Location.ASSET_ID, assetIds)

  override def getAssetsInAnyLocation(assetIds: Set[String]): Set[String] =
    if assetIds.isEmpty then return Set.empty[String]

    val sql = s"""
      SELECT DISTINCT ${FieldConst.Location.ASSET_ID}
        FROM $membershipTable
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Location.ASSET_ID} $inIdSet
    """

    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))
      .map(_(FieldConst.Location.ASSET_ID).asInstanceOf[String])
      .toSet

  /**
   * The test of a `location` row that still carries the triaged flag and is one of the rows of the IDs or the Category of one,
   * with its bind values
   */
  private def triagedAmong(locationIds: Set[String]): (String, List[Any]) =
    val test = s"""${FieldConst.REPO_ID} = ?
                  AND ${FieldConst.Location.IS_TRIAGED} = ?
                  AND (${FieldConst.ID} $inIdSet
                       OR ${FieldConst.ID} IN (
                            SELECT ${FieldConst.Location.CATEGORY_ID}
                              FROM $tableName
                             WHERE ${FieldConst.REPO_ID} = ?
                               AND ${FieldConst.ID} $inIdSet))"""

    val repositoryId = RequestContext.getRepository.persistedId
    val ids = idSet(locationIds)
    (test, List(repositoryId, nativeBool(true), ids, repositoryId, ids))

  override def anyTriaged(locationIds: Set[String]): Boolean =
    val (triaged, values) = triagedAmong(locationIds)
    manyBySqlQuery(s"SELECT 1 AS found FROM $tableName WHERE $triaged LIMIT 1", values).nonEmpty

  override def clearTriaged(locationIds: Set[String], kind: LocationKind): Int =
    val (triaged, values) = triagedAmong(locationIds)
    // The rows are locked in ID order by the subquery before the update writes them: the update's own scan would lock them in
    // its scan's order, and two writers of the same rows in different orders can deadlock
    val sql = s"""
      UPDATE $tableName
         SET ${FieldConst.Location.IS_TRIAGED} = ?
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.ID} IN (
               SELECT ${FieldConst.ID}
                 FROM $tableName
                WHERE $triaged
                  AND ${FieldConst.Location.KIND} = ?
                ORDER BY ${FieldConst.ID} $forNoKeyUpdate)
    """

    updateByBySql(sql, List(nativeBool(false), RequestContext.getRepository.persistedId) ::: values ::: List(kind.dbValue))

  override def moveChildrenToRoot(categoryId: String): Int =
    // Locked in ID order by the subquery, as `clearTriaged` locks the Locations it writes: the update's own scan would lock
    // them in its scan's order, and a delete of the Category would then deadlock with an entry of two of them into Browse
    val sql = s"""
      UPDATE $tableName
         SET ${FieldConst.Location.CATEGORY_ID} = NULL
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.ID} IN (
               SELECT ${FieldConst.ID}
                 FROM $tableName
                WHERE ${FieldConst.REPO_ID} = ?
                  AND ${FieldConst.Location.CATEGORY_ID} = ?
                ORDER BY ${FieldConst.ID} $forNoKeyUpdate)
    """

    val repositoryId = RequestContext.getRepository.persistedId
    updateByBySql(sql, List(repositoryId, repositoryId, categoryId))
