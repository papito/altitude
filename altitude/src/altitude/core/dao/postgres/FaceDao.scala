package altitude.core.dao.postgres

import com.typesafe.config.Config

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.jdbc.FaceDao.PeopleFilter
import altitude.core.service.FaceDetectionService
import altitude.core.service.FaceRecognitionService

object FaceDao:

  /**
   * Candidates asked of the vector index per match wanted: the index is approximate and orders by half-precision vectors, so
   * exact distances are taken over a few more than the answer needs
   */
  private val CANDIDATES_PER_MATCH = 4

  /**
   * The stored Faces within a threshold of a query vector, nearest first, with their exact cosine distance.
   *
   * The inner order and `is_enrolled = TRUE` match the half-precision HNSW index, and its filters apply as the index is read
   * (`TransactionManager.vectorSearchSetup` keeps the scan going until the limit is met). The threshold is applied outside, on
   * the full-precision distance: inside, a query with nothing near enough would send the index looking for rows that are not
   * there. `nearest.*` rather than `*`: the join would put the person's ID and dates into the row map under the same keys.
   */
  def nearestSql(filter: PeopleFilter): String =
    s"""
      SELECT nearest.*, nearest.features <=> ?::vector AS ${altitude.core.dao.jdbc.FaceDao.DISTANCE}
        FROM (SELECT face.*
                FROM face JOIN person ON person.id = face.person_id
               WHERE face.repository_id = ?
                 AND face.is_enrolled = TRUE
                 AND person.is_bad_match = FALSE
                 AND person.is_deleted = FALSE
                 ${filter.sql}
               ORDER BY face.features::halfvec(${FaceDetectionService.EMBEDDING_DIMENSIONS}) <=> ?::halfvec(${FaceDetectionService.EMBEDDING_DIMENSIONS})
               LIMIT ?) AS nearest
       WHERE nearest.features <=> ?::vector < ?
       ORDER BY ${altitude.core.dao.jdbc.FaceDao.DISTANCE}
       LIMIT ?
    """

class FaceDao(override val config: Config) extends altitude.core.dao.jdbc.FaceDao(config) with PostgresOverrides:

  override def getAverageFaces(personIds: Set[String]): Map[String, Array[Float]] =
    if personIds.isEmpty then return Map.empty

    val sql = s"""
      SELECT ${FieldConst.Face.PERSON_ID}, avg(${FieldConst.Face.FEATURES}) AS ${FieldConst.Face.FEATURES}
        FROM face
       WHERE repository_id = ?
         AND person_id $inIdSet
         AND is_enrolled = TRUE
       GROUP BY person_id
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(personIds))).flatMap {
      rec =>
        featuresOf(rec).map {
          average => rec(FieldConst.Face.PERSON_ID).toString -> FaceRecognitionService.normalized(average.map(_.toDouble))
        }
    }.toMap

  override protected def nearest(
      features: Array[Float],
      filter: PeopleFilter,
      limit: Int,
      distanceThreshold: Double): List[Map[String, AnyRef]] =
    val vector = PostgresOverrides.vectorLiteral(features)
    val binds = List(vector, RequestContext.getRepository.persistedId) ++ filter.binds ++
      List(vector, limit * FaceDao.CANDIDATES_PER_MATCH, vector, distanceThreshold, limit)

    manyBySqlQuery(FaceDao.nearestSql(filter), binds)
