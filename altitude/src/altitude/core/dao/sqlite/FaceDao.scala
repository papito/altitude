package altitude.core.dao.sqlite

import com.typesafe.config.Config

import scala.collection.mutable

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.jdbc.FaceDao.PeopleFilter
import altitude.core.service.FaceRecognitionService

class FaceDao(override val config: Config) extends altitude.core.dao.jdbc.FaceDao(config) with SqliteOverrides:

  private def toVectorAsF32Arg(values: Array[Float]): String =
    values.mkString("[", ", ", "]")

  // sqlite-vector has no average, so the vectors are summed here
  override def getAverageFaces(personIds: Set[String]): Map[String, Array[Float]] =
    if personIds.isEmpty then return Map.empty

    val sql = s"""
      SELECT ${FieldConst.Face.PERSON_ID}, ${FieldConst.Face.FEATURES}
        FROM face
       WHERE repository_id = ?
         AND person_id $inIdSet
         AND is_enrolled = TRUE
    """
    val sums = mutable.Map.empty[String, Array[Double]]
    foreachBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(personIds))) {
      rec =>
        featuresOf(rec).foreach {
          features =>
            val sum = sums.getOrElseUpdate(rec(FieldConst.Face.PERSON_ID).toString, new Array[Double](features.length))
            features.indices.foreach(i => sum(i) += features(i))
        }
    }
    sums.view.mapValues(FaceRecognitionService.normalized).toMap

  // sqlite-vector's quantized scan would miss the rows added since the table was last quantized.
  // `CROSS JOIN` makes SQLite keep the scan as the outer loop; as an inner one it would run again for each row.
  override protected def nearest(
      features: Array[Float],
      filter: PeopleFilter,
      limit: Int,
      distanceThreshold: Double): List[Map[String, AnyRef]] =
    val sql =
      s"""
      SELECT
        v.rowid,
        row_number() OVER (ORDER BY v.distance) AS rank_number,
        v.distance AS ${altitude.core.dao.jdbc.FaceDao.DISTANCE},
        face.*
      FROM vector_full_scan('face', 'features', vector_as_f32(?)) AS v
      CROSS JOIN face ON face.rowid = v.rowid
      CROSS JOIN person ON person.id = face.person_id
      WHERE face.repository_id = ?
        AND face.is_enrolled = TRUE
        AND person.is_bad_match = FALSE
        AND person.is_deleted = FALSE
        ${filter.sql}
        AND v.distance < ?
      ORDER BY v.distance
      LIMIT ?;
   """

    val binds = List(toVectorAsF32Arg(features), RequestContext.getRepository.persistedId) ++ filter.binds ++
      List(distanceThreshold, limit)

    manyBySqlQuery(sql, binds)
