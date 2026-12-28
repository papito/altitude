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

abstract class LocationDao(override val config: Config) extends MembershipDao[Location] with altitude.core.dao.LocationDao:
  final override val tableName = "location"
  override protected val membershipTable = "location_asset"
  override protected val groupColumn: String = FieldConst.Location.LOCATION_ID

  final override type Row[T[_]] = LocationRow[T]
  final override protected def table: Table[Row] = LocationRow

  override protected val sortKeyColumns: Map[String, String] = Map(FieldConst.Location.NAME -> FieldConst.Location.NAME_SORT)

  override protected def toModel(row: LocationRow[Sc]): Location =
    Location(
      id = Option(row.id),
      name = row.name,
      kind = kindOf(row.kind),
      categoryId = row.categoryId,
      latitude = row.latitude,
      longitude = row.longitude,
      isTriaged = row.isTriaged,
      createdAt = row.createdAt.map(toLocalDateTime)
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
      categoryName = rec.get(FieldConst.Location.CATEGORY_NAME).flatMap(Option(_)).map(_.asInstanceOf[String]),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  private def kindOf(dbValue: String): LocationKind =
    LocationKind.fromDbValue(dbValue).getOrElse(throw IllegalStateException(s"Unknown location kind stored: $dbValue"))

  override def add(location: Location): Location =
    val id = location.id.getOrElse(BaseDao.genId)

    val sql = s"""
        INSERT INTO $tableName (${FieldConst.ID}, ${FieldConst.REPO_ID}, ${FieldConst.Location.CATEGORY_ID},
                                ${FieldConst.Location.KIND}, ${FieldConst.Location.NAME}, ${FieldConst.Location.NAME_KEY},
                                ${FieldConst.Location.NAME_SORT}, ${FieldConst.Location.LATITUDE}, ${FieldConst.Location.LONGITUDE},
                                ${FieldConst.Location.IS_TRIAGED}, ${FieldConst.CREATED_AT})
             VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, $createdAtOrNow)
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
      nativeBool(location.isTriaged),
      createdAtOf(location)
    )

    addRecord(sql, values)
    location.copy(id = Some(id))

  override def getAll: List[Location] =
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

  override def removeAssetsFromAllLocations(assetIds: Set[String]): Int =
    val sql = s"""
      DELETE FROM $membershipTable
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Location.ASSET_ID} $inIdSet
    """

    updateByBySql(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))

  override def removeFromOthers(locationId: String, assetIds: Set[String]): Map[String, Set[String]] =
    val sql = s"""
      DELETE FROM $membershipTable
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Location.LOCATION_ID} <> ?
         AND ${FieldConst.Location.ASSET_ID} $inIdSet
      RETURNING ${FieldConst.Location.LOCATION_ID}, ${FieldConst.Location.ASSET_ID}
    """

    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, locationId, idSet(assetIds)))
      .groupMap(_(FieldConst.Location.LOCATION_ID).toString)(_(FieldConst.Location.ASSET_ID).toString)
      .map((from, taken) => from -> taken.toSet)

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

  override def getLocationsOfAssets(assetIds: Set[String]): Map[String, Location] =
    val sql = s"""
      SELECT l.*, p.${FieldConst.Location.NAME} AS ${FieldConst.Location.CATEGORY_NAME}, la.${FieldConst.Location.ASSET_ID}
        FROM $tableName l
             JOIN $membershipTable la ON la.${FieldConst.Location.LOCATION_ID} = l.${FieldConst.ID}
             LEFT JOIN $tableName p ON p.${FieldConst.ID} = l.${FieldConst.Location.CATEGORY_ID}
       WHERE la.${FieldConst.REPO_ID} = ?
         AND la.${FieldConst.Location.ASSET_ID} $inIdSet
    """

    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))
      .map(rec => rec(FieldConst.Location.ASSET_ID).asInstanceOf[String] -> makeModel(rec))
      .toMap

  override def getMemberships(assetIds: Set[String]): Map[String, Set[String]] =
    membershipsIn(membershipTable, FieldConst.Location.LOCATION_ID, FieldConst.Location.ASSET_ID, assetIds)

  override def getAssetsInAnyLocation(assetIds: Set[String]): Set[String] =
    if assetIds.isEmpty then return Set.empty[String]

    val sql = s"""
      SELECT ${FieldConst.Location.ASSET_ID}
        FROM $membershipTable
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Location.ASSET_ID} $inIdSet
    """

    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))
      .map(_(FieldConst.Location.ASSET_ID).asInstanceOf[String])
      .toSet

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

  override def clearTriaged(locationIds: Set[String], kind: LocationKind): Set[String] =
    val (triaged, values) = triagedAmong(locationIds)
    // PostgreSQL's UPDATE locks rows in scan order, so without the ordered subquery two writers of the same rows can deadlock.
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
      RETURNING ${FieldConst.ID}
    """

    idsOf(sql, List(nativeBool(false), RequestContext.getRepository.persistedId) ::: values ::: List(kind.dbValue))

  override def lockWithLocations(ids: Set[String]): Set[String] =
    if ids.isEmpty then return Set.empty

    val sql = s"""
      SELECT ${FieldConst.ID}
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Location.KIND} = ?
         AND (${FieldConst.ID} $inIdSet OR ${FieldConst.Location.CATEGORY_ID} $inIdSet)
    ORDER BY ${FieldConst.ID}
         $forUpdate
    """
    def locked(kind: LocationKind): Set[String] =
      idsOf(sql, List(RequestContext.getRepository.persistedId, kind.dbValue, idSet(ids), idSet(ids)))

    locked(LocationKind.Location) ++ locked(LocationKind.Category)

  override def setTriaged(ids: Set[String], lockedIds: Set[String]): Set[String] =
    def written(kind: LocationKind, unlessExists: String, values: List[Any] = Nil): Set[String] =
      val sql = s"""
        UPDATE $tableName
           SET ${FieldConst.Location.IS_TRIAGED} = ?
         WHERE ${FieldConst.REPO_ID} = ?
           AND ${FieldConst.ID} $inIdSet
           AND ${FieldConst.Location.KIND} = ?
           AND ${FieldConst.Location.IS_TRIAGED} = ?
           AND NOT EXISTS ($unlessExists)
        RETURNING ${FieldConst.ID}
      """
      val repositoryId = RequestContext.getRepository.persistedId
      idsOf(sql, List(nativeBool(true), repositoryId, idSet(ids & lockedIds), kind.dbValue, nativeBool(false)) ::: values)

    def sortedIn(table: String) = s"""
      SELECT 1
        FROM $table m
             JOIN asset a ON a.${FieldConst.ID} = m.${FieldConst.Location.ASSET_ID}
       WHERE m.${FieldConst.Location.LOCATION_ID} = $tableName.${FieldConst.ID}
         AND a.${FieldConst.Asset.IS_TRIAGED} = FALSE
         AND (a.${FieldConst.Asset.IS_PURGED} = FALSE OR a.${FieldConst.Asset.IS_RECOVERABLE} = TRUE)"""

    val inBrowseOrNotLocked = s"""
      SELECT 1
        FROM $tableName l
       WHERE l.${FieldConst.Location.CATEGORY_ID} = $tableName.${FieldConst.ID}
         AND (l.${FieldConst.Location.IS_TRIAGED} = FALSE OR NOT (l.${FieldConst.ID} $inIdSet))"""

    val locationIds = written(LocationKind.Location, s"${sortedIn(membershipTable)} UNION ALL ${sortedIn(keptTable)}")
    locationIds ++ written(LocationKind.Category, inBrowseOrNotLocked, List(idSet(lockedIds)))

  override def moveChildrenToRoot(categoryId: String): Set[String] =
    // PostgreSQL's UPDATE locks rows in scan order, so without the ordered subquery two writers of the same rows can deadlock.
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
      RETURNING ${FieldConst.ID}
    """

    val repositoryId = RequestContext.getRepository.persistedId
    idsOf(sql, List(repositoryId, repositoryId, categoryId))

  override def shareLockAll(ids: Set[String]): List[Location] =
    val sql = s"""
      SELECT *
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.ID} $inIdSet
    ORDER BY ${FieldConst.ID}
         $forKeyShare
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(ids))).map(makeModel)

  override def lockAtTopLevel(locationIds: Set[String]): List[Location] =
    if locationIds.isEmpty then return Nil

    val sql = s"""
      SELECT *
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.ID} $inIdSet
         AND ${FieldConst.Location.CATEGORY_ID} IS NULL
    ORDER BY ${FieldConst.ID}
         $forNoKeyUpdate
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(locationIds))).map(makeModel)
