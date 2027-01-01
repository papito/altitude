package altitude.core.models

import altitude.core.util.JsonCodec

object ExtractedMetadata:
  private type FieldValuesType = Map[String, String]
  private type MetadataType = Map[String, FieldValuesType]

  given JsonCodec.ReadWriter[ExtractedMetadata] = JsonCodec
    .readwriter[ujson.Value]
    .bimap(
      (em: ExtractedMetadata) => {
        val result = ujson.Obj()
        em.data.foreach {
          case (dirName, fields) =>
            val inner = ujson.Obj()
            fields.foreach { case (k, v) => inner(k) = ujson.Str(v) }
            result(dirName) = inner
        }
        result
      },
      (json: ujson.Value) =>
        ExtractedMetadata(
          json.obj.map {
            case (key, value) =>
              key -> value.obj.map { case (fieldKey, fieldValue) => fieldKey -> fieldValue.str }.toMap
          }.toMap
        )
    )

  val EXIF_IFD0 = "Exif IFD0"
  val ORIENTATION = "Orientation"

  private val RAW_IMAGE = "Raw Image"
  private val WIDTH = "Width"
  private val HEIGHT = "Height"

  given Conversion[ujson.Value, ExtractedMetadata] = json => JsonCodec.read[ExtractedMetadata](json)

case class ExtractedMetadata(var data: ExtractedMetadata.MetadataType = Map[String, ExtractedMetadata.FieldValuesType]())
  extends BaseModel
  with NoId
  with NoDates:

  lazy val toJson: ujson.Obj = JsonCodec.writeJs(this).asInstanceOf[ujson.Obj]

  def addValue(directoryName: String, fieldName: String, value: String): Unit =
    val directory = data.getOrElse(directoryName, Map())
    val updatedDirectory = directory + (fieldName -> value)
    data = data + (directoryName -> updatedDirectory)

  def merge(other: ExtractedMetadata): ExtractedMetadata =
    ExtractedMetadata(other.data.foldLeft(data) {
      case (merged, (directory, fields)) =>
        merged.updated(directory, merged.getOrElse(directory, Map.empty) ++ fields)
    })

  def getFieldValues(directoryName: String): ExtractedMetadata.FieldValuesType =
    data.getOrElse(directoryName, Map())

  def rawSize: Option[(Int, Int)] =
    val fields = getFieldValues(ExtractedMetadata.RAW_IMAGE)
    for
      width <- fields.get(ExtractedMetadata.WIDTH).flatMap(_.toIntOption)
      height <- fields.get(ExtractedMetadata.HEIGHT).flatMap(_.toIntOption)
    yield (width, height)

  def addRawSize(width: Int, height: Int): Unit =
    addValue(ExtractedMetadata.RAW_IMAGE, ExtractedMetadata.WIDTH, width.toString)
    addValue(ExtractedMetadata.RAW_IMAGE, ExtractedMetadata.HEIGHT, height.toString)
