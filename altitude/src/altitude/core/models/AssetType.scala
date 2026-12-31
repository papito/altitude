package altitude.core.models

import java.util.Locale
import org.apache.tika.mime.MimeTypes

import scala.jdk.CollectionConverters._

import altitude.core.util.JsonCodec
import altitude.core.util.JsonCodec.given

object AssetType:
  given JsonCodec.ReadWriter[AssetType] = JsonCodec.macroRW
  given Conversion[ujson.Value, AssetType] = json => JsonCodec.read[AssetType](json)

  // Originals are stored under these extensions: changing an entry, or adding one for a type already stored, loses them
  private val FILE_EXTENSIONS: Map[String, String] = Map(
    "jpeg" -> "jpg",
    "quicktime" -> "mov",
    "x-msvideo" -> "avi",
    "x-matroska" -> "mkv",
    "x-ms-wmv" -> "wmv",
    "x-ms-asf" -> "asf",
    "mpeg" -> "mpg",
    "3gpp" -> "3gp",
    "3gpp2" -> "3g2",
    "vnd.zbrush.pcx" -> "pcx",
    "x-sgi-movie" -> "mv",
    "x-dirac" -> "ogv"
  )

case class AssetType(mediaType: String, mediaSubtype: String, mime: String) extends BaseModel with NoId with NoDates:

  lazy val toJson: ujson.Obj = JsonCodec.writeJs(this).asInstanceOf[ujson.Obj]

  def rawFormat: Option[RawFormat] = RawFormat.values.find(_.assetType == this)

  def isRaw: Boolean = rawFormat.isDefined

  def fileExtension: String = rawFormat
    .map(_.label.toLowerCase(Locale.ROOT))
    .orElse(AssetType.FILE_EXTENSIONS.get(mediaSubtype))
    .getOrElse(mediaSubtype.stripPrefix("x-").replaceAll("[^A-Za-z0-9]", ""))

  def hasExtension(extension: String): Boolean =
    val known = Option(MimeTypes.getDefaultMimeTypes.getRegisteredMimeType(mime)).toList.flatMap(_.getExtensions.asScala)
    (s".$fileExtension" :: known).exists(_.equalsIgnoreCase(s".$extension"))

  override def equals(other: Any): Boolean = other match
    case that: AssetType =>
      that.mime == this.mime &&
      that.mediaType == this.mediaType &&
      that.mediaSubtype == this.mediaSubtype
    case _ => false

  override def toString: String = List(mediaType, mediaSubtype, mime).mkString(":")

  override def hashCode: Int = (mediaType + mediaSubtype + mime).hashCode
