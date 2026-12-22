package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table
import scalasql.core.Expr
import scalasql.dialects.Dialect
import scalasql.query.Select

import altitude.core.{ Const => C }
import altitude.core.Const.FaceRecognition
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.Db
import altitude.core.dao.sql.tables.PersonRow
import altitude.core.models.Person
import altitude.core.service.PersonService
import altitude.core.util.SortKey

abstract class PersonDao(override val config: Config) extends BaseDao[Person] with altitude.core.dao.PersonDao:

  final override val tableName = "person"

  final override type Row[T[_]] = PersonRow[T]
  final override protected def table: Table[Row] = PersonRow

  override protected val sortKeyColumns: Map[String, String] = Map(FieldConst.Person.NAME -> FieldConst.Person.NAME_SORT)

  override protected def toModel(row: PersonRow[Sc]): Person =
    Person(
      id = Option(row.id),
      isHidden = row.isHidden,
      isBadMatch = row.isBadMatch,
      isNamed = row.isNamed,
      name = Option(row.name),
      coverFaceId = row.coverFaceId,
      numOfFaces = row.numOfFaces
    )

  override protected def makeModel(rec: Map[String, AnyRef]): Person =
    Person(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      isHidden = getBooleanField(rec(FieldConst.Person.IS_HIDDEN)),
      isBadMatch = getBooleanField(rec(FieldConst.Person.IS_BAD_MATCH)),
      isNamed = getBooleanField(rec(FieldConst.Person.IS_NAMED)),
      name = Option(rec(FieldConst.Person.NAME).asInstanceOf[String]),
      coverFaceId = Option(rec(FieldConst.Person.COVER_FACE_ID).asInstanceOf[String]),
      numOfFaces = rec(FieldConst.Person.NUM_OF_FACES).asInstanceOf[Int]
    )

  override def add(person: Person): Person =
    // A Long on PostgreSQL; on SQLite an Integer until the label outgrows one
    val personSeqNum = getNextVal("person_label").asInstanceOf[Number].longValue

    val sql =
      s"""
        INSERT INTO person (${FieldConst.ID},
                            ${FieldConst.REPO_ID},
                            ${FieldConst.Person.NAME},
                            ${FieldConst.Person.NAME_KEY},
                            ${FieldConst.Person.NAME_SORT},
                            ${FieldConst.Person.IS_NAMED})
              VALUES (?, ?, ?, ?, ?, ?)
   """

    val personName = getPersonName(person, personSeqNum)
    val isNamed = person.name.isDefined

    val id = BaseDao.genId

    val sqlVals: List[Any] = List(
      id,
      RequestContext.getRepository.persistedId,
      personName,
      // An unnamed person's is the key of "Unknown 42": the reserved-name rule (PersonService.isReservedName) keeps every named
      // person's key apart from it, and the label sequence makes it unique
      PersonService.nameKey(personName),
      SortKey.of(personName).bytes,
      isNamed
    )

    addRecord(sql, sqlVals)
    person.copy(id = Some(id), name = Some(personName), isNamed = isNamed)

  // The name in NFC, or "Unknown 42" etc
  protected def getPersonName(person: Person, sequenceNum: Long): String =
    if person.name.isDefined then PersonService.normalizedName(person.name.get)
    else s"${PersonService.UNKNOWN_NAME_PREFIX} $sequenceNum"

  def getAll: Map[String, Person] =
    val sql = """SELECT *
                    FROM person
                   WHERE repository_id = ?
                     AND num_of_faces > 0
                     AND is_deleted = FALSE
                ORDER BY num_of_faces DESC
               """
    val recs: List[Map[String, AnyRef]] =
      manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId))

    makePersonLookup(recs)

  private def makePersonLookup(recs: List[Map[String, AnyRef]]): Map[String, Person] =
    recs.map(makeModel).map(p => p.persistedId -> p).toMap

  /**
   * One query for any buckets: the shared clauses, then an OR of the chosen buckets' own. Hidden takes precedence (Matched and
   * Unmatched require `is_hidden = FALSE`), so the buckets are disjoint.
   */
  def getInBuckets(buckets: Set[String]): List[Person] =
    val unknown = buckets -- C.PeopleBucket.ALL
    require(unknown.isEmpty, s"Unknown People bucket(s): ${unknown.mkString(", ")}")
    if buckets.isEmpty then return Nil

    val bucketClauses: List[(String, List[Any])] = buckets.toList.sorted.map {
      case C.PeopleBucket.MATCHED =>
        (
          "(is_hidden = FALSE AND (num_of_faces >= ? OR is_named = ?))",
          List(FaceRecognition.MIN_FACES_THRESHOLD, nativeBool(true)))
      case C.PeopleBucket.UNMATCHED =>
        (
          "(is_hidden = FALSE AND num_of_faces < ? AND is_named = ?)",
          List(FaceRecognition.MIN_FACES_THRESHOLD, nativeBool(false)))
      case C.PeopleBucket.HIDDEN =>
        ("(is_hidden = TRUE)", Nil)
    }

    val sql = s"""SELECT *
                    FROM person
                   WHERE repository_id = ?
                     AND is_bad_match = FALSE
                     AND num_of_faces > 0
                     AND is_deleted = FALSE
                     AND (${bucketClauses.map(_._1).mkString(" OR ")})
                ORDER BY is_named DESC, name_sort, id
               """
    val recs: List[Map[String, AnyRef]] =
      manyBySqlQuery(sql, RequestContext.getRepository.persistedId :: bucketClauses.flatMap(_._2))

    recs.map(makeModel)

  // A Long on PostgreSQL and an Int on SQLite, so it is read through `Number`
  private val TRIAGED_ASSETS = "triaged_assets"

  override def getTriagedAssetCounts: Map[String, Int] =
    val (sql, values) = triagedAssetCountsStatement
    manyBySqlQuery(sql, values)
      .map(rec => rec(FieldConst.Face.PERSON_ID).asInstanceOf[String] -> rec(TRIAGED_ASSETS).asInstanceOf[Number].intValue)
      .toMap

  /**
   * Exposed for the plan test. The flags are literals: SQLite uses the partial `asset_triage_*` indexes only for a matching
   * predicate, which a flag bound as text is not. `is_pipeline_processed` is not filtered: an in-flight import's Faces are in
   * `num_of_faces`, and its assets are triaged.
   */
  def triagedAssetCountsStatement: (String, List[Any]) =
    val sql = s"""
      SELECT f.${FieldConst.Face.PERSON_ID}, COUNT(DISTINCT f.${FieldConst.Face.ASSET_ID}) AS $TRIAGED_ASSETS
        FROM asset a
        JOIN face f ON f.${FieldConst.Face.ASSET_ID} = a.${FieldConst.ID}
       WHERE a.${FieldConst.REPO_ID} = ?
         AND a.${FieldConst.Asset.IS_TRIAGED} = TRUE
         AND a.${FieldConst.Asset.IS_RECYCLED} = FALSE
    GROUP BY f.${FieldConst.Face.PERSON_ID}
    """
    (sql, List(RequestContext.getRepository.persistedId))

  // By `person_01`
  override def getLiveByNameKey(nameKey: String): Option[Person] =
    val live = PersonDao.liveByNameKey(dialect, RequestContext.getRepository.persistedId, nameKey)
    Db.read(dialect)(_.run(live)).headOption.map(toModel)

  override def lockName(nameKey: String): Unit =
    advisoryLock(s"person-name:${RequestContext.getRepository.persistedId}:$nameKey")

  // By `person_03`, the partial index over the live people
  override def getAssignable: List[Person] =
    val sql = """SELECT *
                   FROM person
                  WHERE repository_id = ?
                    AND is_deleted = FALSE
                    AND is_bad_match = FALSE
               ORDER BY is_named DESC, name_sort, id
              """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId)).map(makeModel)

  def recycleFacesForAssets(assetIds: Set[String]): Unit = addFacesOfAssets(assetIds, sign = "-")

  def restoreFacesForAssets(assetIds: Set[String]): Unit = addFacesOfAssets(assetIds, sign = "+")

  /**
   * Adds to (or with `-`, takes from) each person's face count the given assets they have a Face on; an asset with two of their
   * Faces counts once. The people come from one uncorrelated read of the assets' Faces by the asset index, rather than testing
   * every person. Another repository's asset counts for nobody.
   */
  private def addFacesOfAssets(assetIds: Set[String], sign: String): Unit =
    val repositoryId = RequestContext.getRepository.persistedId
    val sql = s"""
      UPDATE person
         SET num_of_faces = num_of_faces $sign (
            SELECT COUNT(DISTINCT f.asset_id)
              FROM face f
             WHERE f.repository_id = ?
               AND f.person_id = person.id
               AND f.asset_id $inIdSet)
       WHERE repository_id = ?
         AND id IN (SELECT person_id FROM face WHERE repository_id = ? AND asset_id $inIdSet)
    """
    updateByBySql(sql, List(repositoryId, idSet(assetIds), repositoryId, repositoryId, idSet(assetIds)))

  // Locks on PostgreSQL only; SQLite's one write connection serializes the writers
  override def lockAssetPeople(assetIds: Set[String]): Set[String] =
    if assetIds.isEmpty then return Set.empty

    val sql = s"""
      SELECT id
        FROM person
       WHERE repository_id = ?
         AND id IN (SELECT person_id FROM face WHERE repository_id = ? AND asset_id $inIdSet)
    ORDER BY id
      $forUpdate
    """
    val repositoryId = RequestContext.getRepository.persistedId
    manyBySqlQuery(sql, List(repositoryId, repositoryId, idSet(assetIds))).map(_(FieldConst.ID).asInstanceOf[String]).toSet

  override def getAssetPeople(assetIds: Set[String]): Set[String] =
    if assetIds.isEmpty then return Set.empty

    val sql = s"SELECT DISTINCT person_id FROM face WHERE repository_id = ? AND asset_id $inIdSet"
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))
      .map(_(FieldConst.Face.PERSON_ID).asInstanceOf[String])
      .toSet

  // The dead are locked too and left out afterwards, so a caller waits for whatever is changing them
  override def lockAndGetLive(personIds: Set[String]): Set[String] =
    if personIds.isEmpty then return Set.empty

    val sql = s"""
      SELECT id, is_deleted, is_bad_match
        FROM person
       WHERE repository_id = ?
         AND id $inIdSet
    ORDER BY id
      $forUpdate
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(personIds)))
      .filterNot(
        rec => getBooleanField(rec(FieldConst.Person.IS_DELETED)) || getBooleanField(rec(FieldConst.Person.IS_BAD_MATCH)))
      .map(_(FieldConst.ID).asInstanceOf[String])
      .toSet

  override def deleteFaceless(personIds: Set[String], keepNamed: Boolean): Set[String] =
    if personIds.isEmpty then return Set.empty

    val repositoryId = RequestContext.getRepository.persistedId
    val namedTest = if keepNamed then s"AND ${FieldConst.Person.IS_NAMED} = FALSE" else ""
    val sql = s"""
      SELECT id
        FROM person
       WHERE repository_id = ?
         AND id $inIdSet
         $namedTest
         AND NOT EXISTS (SELECT 1 FROM face WHERE face.repository_id = person.repository_id AND face.person_id = person.id)
    """
    val faceless = manyBySqlQuery(sql, List(repositoryId, idSet(personIds)))
      .map(_(FieldConst.ID).asInstanceOf[String])
      .toSet

    if faceless.nonEmpty then
      updateByBySql(s"DELETE FROM person WHERE repository_id = ? AND id $inIdSet", List(repositoryId, idSet(faceless)))
    faceless

  // The people by `person_04`, the Faces of the assets by the index that leads with the asset, and each Person's best Face by
  // `face_02`, whose order it is read in, so it stops at the first that can be one. The set is excluded through a subselect, which
  // both engines look up by hash: tested directly, PostgreSQL goes through all of it for each Face once it has a plan for any set
  // (10 s instead of 0.2 s for the covers of 5,000 people among 100,000 assets)
  override def coverMoves(assetIds: Set[String]): List[altitude.core.dao.PersonDao.MovedCover] =
    if assetIds.isEmpty then return Nil

    val cover = FieldConst.Person.COVER_FACE_ID
    val sql = s"""
      SELECT person.${FieldConst.ID}, person.$cover,
             (SELECT face.${FieldConst.ID}
                FROM face, asset
               WHERE face.${FieldConst.REPO_ID} = person.${FieldConst.REPO_ID}
                 AND face.${FieldConst.Face.PERSON_ID} = person.${FieldConst.ID}
                 AND face.${FieldConst.Face.ASSET_ID} NOT IN (SELECT ${FieldConst.ID} FROM asset WHERE ${FieldConst.ID} $inIdSet)
                 AND asset.${FieldConst.ID} = face.${FieldConst.Face.ASSET_ID}
                 AND asset.${FieldConst.Asset.IS_RECYCLED} = FALSE
               ORDER BY face.${FieldConst.Face.DETECTION_SCORE} DESC, face.${FieldConst.ID}
               LIMIT 1) AS next_cover
        FROM person
       WHERE person.${FieldConst.REPO_ID} = ?
         AND person.$cover IN (
               SELECT ${FieldConst.ID} FROM face WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.Face.ASSET_ID} $inIdSet)
    """
    val repositoryId = RequestContext.getRepository.persistedId
    val ids = idSet(assetIds)
    manyBySqlQuery(sql, List(ids, repositoryId, repositoryId, ids)).map {
      rec =>
        altitude.core.dao.PersonDao
          .MovedCover(rec(FieldConst.ID).toString, rec(cover).toString, Option(rec("next_cover")).map(_.toString))
    }

  override def moveCovers(moves: List[altitude.core.dao.PersonDao.MovedCover]): Unit =
    val sql = s"UPDATE person SET ${FieldConst.Person.COVER_FACE_ID} = ? WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ?"
    val repositoryId = RequestContext.getRepository.persistedId
    batchBySql(sql, moves.map(move => List(move.givenFaceId.orNull, repositoryId, move.personId))): Unit

  // By their IDs' order, as `person_distinct` keeps a pair: IDs are ASCII, which Scala and both engines compare alike
  private def pairOf(personId: String, otherId: String): List[String] =
    List(RequestContext.getRepository.persistedId) ++ List(personId, otherId).sorted

  override def addDistinct(personId: String, otherId: String): Unit =
    val C = FieldConst.PersonDistinct
    val sql = s"""
      INSERT INTO person_distinct (${FieldConst.REPO_ID}, ${C.PERSON_ID}, ${C.OTHER_PERSON_ID})
           VALUES (?, ?, ?)
      ON CONFLICT (${C.PERSON_ID}, ${C.OTHER_PERSON_ID}) DO NOTHING
    """
    updateByBySql(sql, pairOf(personId, otherId)): Unit

  override def deleteDistinct(personId: String, otherId: String): Unit =
    val C = FieldConst.PersonDistinct
    val sql = s"DELETE FROM person_distinct WHERE ${FieldConst.REPO_ID} = ? AND ${C.PERSON_ID} = ? AND ${C.OTHER_PERSON_ID} = ?"
    updateByBySql(sql, pairOf(personId, otherId)): Unit

  // Each side by its own index
  override def getDistinctFrom(personId: String): Set[String] =
    val C = FieldConst.PersonDistinct
    val sql = s"""
      SELECT ${C.OTHER_PERSON_ID} AS ${FieldConst.ID} FROM person_distinct WHERE ${FieldConst.REPO_ID} = ? AND ${C.PERSON_ID} = ?
       UNION ALL
      SELECT ${C.PERSON_ID} AS ${FieldConst.ID} FROM person_distinct WHERE ${FieldConst.REPO_ID} = ? AND ${C.OTHER_PERSON_ID} = ?
    """
    val repositoryId = RequestContext.getRepository.persistedId
    manyBySqlQuery(sql, List(repositoryId, personId, repositoryId, personId)).map(_(FieldConst.ID).toString).toSet

  // One batch. Where a cover was set on a Face again after it was moved off it, and is moved off once more, the row keeps the one
  // given last (`recoverable_cover_01`)
  override def keepMovedCovers(moved: List[altitude.core.dao.PersonDao.MovedCover]): Unit =
    val C = FieldConst.RecoverableCover
    val sql = s"""
      INSERT INTO recoverable_cover (${FieldConst.REPO_ID}, ${C.PERSON_ID}, ${C.FACE_ID}, ${C.GIVEN_FACE_ID})
           VALUES (?, ?, ?, ?)
      ON CONFLICT (${C.FACE_ID}, ${C.PERSON_ID}) DO UPDATE SET ${C.GIVEN_FACE_ID} = excluded.${C.GIVEN_FACE_ID}
    """
    val repositoryId = RequestContext.getRepository.persistedId
    batchBySql(sql, moved.map(move => List(repositoryId, move.personId, move.faceId, move.givenFaceId.orNull))): Unit

  // By `recoverable_cover_01`, each Face of the assets by the index that leads with the asset
  override def takeMovedCovers(assetIds: Set[String]): List[altitude.core.dao.PersonDao.MovedCover] =
    if assetIds.isEmpty then return Nil

    val C = FieldConst.RecoverableCover
    val ofAsset = s"""
      FROM recoverable_cover
     WHERE ${FieldConst.REPO_ID} = ?
       AND ${C.FACE_ID} IN (
             SELECT ${FieldConst.ID} FROM face WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.Face.ASSET_ID} $inIdSet)
    """
    val repositoryId = RequestContext.getRepository.persistedId
    val values = List(repositoryId, repositoryId, idSet(assetIds))
    val moved = manyBySqlQuery(s"SELECT ${C.PERSON_ID}, ${C.FACE_ID}, ${C.GIVEN_FACE_ID} $ofAsset", values).map {
      rec =>
        altitude.core.dao.PersonDao
          .MovedCover(rec(C.PERSON_ID).toString, rec(C.FACE_ID).toString, Option(rec(C.GIVEN_FACE_ID)).map(_.toString))
    }
    updateByBySql(s"DELETE $ofAsset", values): Unit
    moved

  override def coveredRecoverable(): Set[String] = coveredWhere(s"a.${FieldConst.Asset.IS_RECOVERABLE} = TRUE")

  override def coveredInTrash(): Set[String] =
    coveredWhere(s"a.${FieldConst.Asset.IS_RECYCLED} = TRUE AND a.${FieldConst.Asset.IS_PURGED} = FALSE")

  // Each cover by `person_04`'s column, its Face and asset by their keys: a Library has as many covers as people
  private def coveredWhere(assetTest: String): Set[String] =
    val sql = s"""
      SELECT DISTINCT f.${FieldConst.Face.ASSET_ID}
        FROM person p
        JOIN face f
          ON f.${FieldConst.ID} = p.${FieldConst.Person.COVER_FACE_ID}
         AND f.${FieldConst.REPO_ID} = p.${FieldConst.REPO_ID}
        JOIN asset a
          ON a.${FieldConst.ID} = f.${FieldConst.Face.ASSET_ID}
         AND a.${FieldConst.REPO_ID} = f.${FieldConst.REPO_ID}
       WHERE p.${FieldConst.REPO_ID} = ?
         AND $assetTest
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId)).map(_(FieldConst.Face.ASSET_ID).toString).toSet

object PersonDao:

  /**
   * The live person with that name key. The predicate is `person_01`'s, its flags bound as numbers: SQLite uses a partial index
   * only when the query's terms imply its predicate, which a flag bound as text would not.
   */
  def liveByNameKey(dialect: Dialect, repositoryId: String, nameKey: String): Select[PersonRow[Expr], PersonRow[Sc]] =
    import dialect.*

    PersonRow.select.filter {
      person =>
        (person.repositoryId `=` repositoryId) && (person.nameKey `=` nameKey) && (person.isDeleted `=` false) &&
        (person.isBadMatch `=` false)
    }
