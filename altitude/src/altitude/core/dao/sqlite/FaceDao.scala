package altitude.core.dao.sqlite

import com.typesafe.config.Config

import scala.collection.mutable

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.models.Face
import altitude.core.models.FaceMatch
import altitude.core.service.FaceRecognitionService

class FaceDao(override val config: Config) extends altitude.core.dao.jdbc.FaceDao(config) with SqliteOverrides:

  private def toVectorAsF32Arg(values: Array[Float]): String =
    // The bracketed list `vector_as_f32(?)` parses, e.g. '[0.3, 1.0, ...]', bound as a String
    values.mkString("[", ", ", "]")

  def searchClosestFaceMatches(features: Array[Float], matchCount: Int, distanceThreshold: Double): List[FaceMatch] =
    nearest(features, Nil, matchCount, distanceThreshold).map(faceMatchOf)

  override def searchNearestFacesOfOthers(
      features: Array[Float],
      excludedPersonId: String,
      limit: Int,
      distanceThreshold: Double): List[Face] =
    nearest(features, List(excludedPersonId), limit, distanceThreshold).map(makeModel)

  // sqlite-vector has no average, so the rows are summed as they stream in: a Library's vectors are never all in memory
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

  /**
   * The nearest Faces to a vector by an exact scan of every Face, filtered afterwards. `excludedPersonId` holds at most one
   * Person, whose Faces are left out. Not sqlite-vector's quantized scan: that misses the rows added since the table was last
   * quantized, such as the previous Face of the same image.
   */
  private def nearest(
      features: Array[Float],
      excludedPersonId: List[String],
      limit: Int,
      distanceThreshold: Double): List[Map[String, AnyRef]] =
    val personFilter = if excludedPersonId.nonEmpty then "AND face.person_id <> ?" else ""

    val sql =
      s"""
      SELECT
        v.rowid,
        row_number() OVER (ORDER BY v.distance) AS rank_number,
        v.distance AS ${altitude.core.dao.jdbc.FaceDao.DISTANCE},
        face.*
      FROM vector_full_scan('face', 'features', vector_as_f32(?)) AS v
      JOIN face ON face.rowid = v.rowid
      JOIN person ON person.id = face.person_id
      WHERE face.repository_id = ?
        AND face.is_enrolled = TRUE
        AND person.is_bad_match = FALSE
        AND person.is_deleted = FALSE
        $personFilter
        AND v.distance < ?
      ORDER BY v.distance
      LIMIT ?;
   """

    val binds = List(toVectorAsF32Arg(features), RequestContext.getRepository.persistedId) ++ excludedPersonId ++
      List(distanceThreshold, limit)

    manyBySqlQuery(sql, binds)
