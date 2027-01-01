package altitude.core.models

import java.time.LocalDateTime

case class NearDuplicateCopy(
    assetId: String,
    fileName: String,
    fileKey: String,
    assetType: AssetType,
    width: Int,
    height: Int,
    sizeBytes: Long,
    folderId: Option[String],
    isTriaged: Boolean)
  extends OriginalFile:

  def pixels: Long = width.toLong * height

object NearDuplicateSet:
  final case class Position(importedAt: LocalDateTime, assetId: String)

  object Position:
    given Ordering[Position] = (one, other) =>
      val byTime = one.importedAt.compareTo(other.importedAt)
      if byTime != 0 then byTime else one.assetId.compareTo(other.assetId)

/** The copies from the largest to the smallest, and for each asset ID those of the copies that it matches directly */
case class NearDuplicateSet(copies: List[NearDuplicateCopy], matches: Map[String, Set[String]]):

  def suggested: NearDuplicateCopy = copies.head

  def keepingSuggested: NearDuplicateChoice = NearDuplicateChoice(suggested.assetId, matches(suggested.assetId))

case class NearDuplicatePage(sets: List[NearDuplicateSet], next: Option[NearDuplicateSet.Position], total: Int)
