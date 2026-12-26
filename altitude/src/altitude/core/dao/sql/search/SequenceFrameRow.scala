package altitude.core.dao.sql.search

import java.time.LocalDateTime
import scalasql.Table

private[search] case class SequenceFrameRow[T[_]](
    id: T[String],
    sequenceId: T[Option[String]],
    firstCapturedAt: T[Option[LocalDateTime]],
    sortValue: T[Option[String]],
    secondSortValue: T[Option[LocalDateTime]])

private[search] object SequenceFrameRow extends Table[SequenceFrameRow]:
  override def tableName: String = "sequence_frames"
