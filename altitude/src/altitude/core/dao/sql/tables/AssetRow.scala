package altitude.core.dao.sql.tables

import java.time.LocalDateTime
import java.time.OffsetDateTime
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.dao.sql.Db

enum BulkyMetadata:
  case Kept

  case Omitted

  case AsNull

case class AssetRow[T[_]](
    id: T[String],
    repositoryId: T[String],
    ownerUserId: T[String],
    originalOwner: T[String],
    checksum: T[String],
    mediaType: T[String],
    mediaSubtype: T[String],
    mimeType: T[String],
    width: T[Int],
    height: T[Int],
    areaSize: T[Long],
    publicMetadata: T[Option[String]],
    extractedMetadata: T[Option[String]],
    folderId: T[Option[String]],
    externalFolderId: T[Option[String]],
    filename: T[String],
    sizeBytes: T[Long],
    isTriaged: T[Boolean],
    isRecycled: T[Boolean],
    isPurged: T[Boolean],
    isRecoverable: T[Boolean],
    isPipelineProcessed: T[Boolean],
    originalCreatedAt: T[Option[LocalDateTime]],
    originalCreatedAtSource: T[Option[String]],
    latitude: T[Option[Double]],
    longitude: T[Option[Double]],
    durationMs: T[Option[Long]],
    sharpness: T[Option[Double]],
    luminance: T[Option[Double]],
    clippedHighlights: T[Option[Double]],
    crushedShadows: T[Option[Double]],
    imageQuality: T[Option[Int]],
    perceptualHash: T[Option[Long]],
    sequenceId: T[Option[String]],
    stackPrimaryId: T[Option[String]],
    editRev: T[Int],
    version: T[Int],
    fileKey: T[String],
    storedBytes: T[Long],
    needsPreview: T[Boolean],
    createdAt: T[Option[OffsetDateTime]])

object AssetRow extends Table[AssetRow]:
  override def tableName: String = "asset"

  def columnList(bulkyMetadata: BulkyMetadata = BulkyMetadata.Kept): String =
    Table
      .labels(this)
      .map(Db.config.columnNameMapper)
      .flatMap {
        name =>
          if name != FieldConst.Asset.EXTRACTED_METADATA then Some(s"asset.$name")
          else
            bulkyMetadata match
              case BulkyMetadata.Kept => Some(s"asset.$name")
              case BulkyMetadata.Omitted => None
              case BulkyMetadata.AsNull => Some(s"NULL AS $name")
      }
      .mkString(", ")
