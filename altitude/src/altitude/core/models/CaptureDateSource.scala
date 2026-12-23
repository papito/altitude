package altitude.core.models

import altitude.core.util.JsonCodec

/** Which metadata rung produced a capture time, or that a user shifted it. Persist dbValue, never the enum name. */
enum CaptureDateSource(val dbValue: String):
  case ExifOriginal extends CaptureDateSource("exif_original")
  case ExifDigitized extends CaptureDateSource("exif_digitized")
  case ExifFileChange extends CaptureDateSource("exif_file_change")
  case XmpCreateDate extends CaptureDateSource("xmp_create_date")
  case IptcCreated extends CaptureDateSource("iptc_created")
  case PngCreationTime extends CaptureDateSource("png_creation_time")
  case QuickTimeCreationDate extends CaptureDateSource("qt_creation_date")
  case PngModified extends CaptureDateSource("png_modified")
  case ContainerCreationTime extends CaptureDateSource("container_creation_time")
  case GpsTimestamp extends CaptureDateSource("gps_timestamp")
  case FileName extends CaptureDateSource("filename")
  // An XMP creation date with no time of day, read as midnight: no clock spaces two frames by it, and every rung with a time of
  // day ranks above it
  case XmpDateOnly extends CaptureDateSource("xmp_date_only")
  // `xmp:ModifyDate`, the last save's time, which an export sets for a whole batch; ranked last
  case XmpModifyDate extends CaptureDateSource("xmp_modify_date")
  // Not read off the file: a refresh keeps the date
  case Shifted extends CaptureDateSource("shifted")

  /** The source as the Detail panel names it after "from" */
  def label: String = this match
    case ExifOriginal => "EXIF original"
    case ExifDigitized => "EXIF digitized"
    case ExifFileChange => "EXIF file change"
    case XmpCreateDate => "XMP"
    case XmpDateOnly => "XMP, no time"
    case XmpModifyDate => "the XMP modify date"
    case IptcCreated => "IPTC"
    case PngCreationTime => "PNG creation time"
    case QuickTimeCreationDate => "QuickTime"
    case PngModified => "PNG modified"
    case ContainerCreationTime => "the container"
    case GpsTimestamp => "GPS"
    case FileName => "the file name"
    case Shifted => "a date shift"

object CaptureDateSource:
  def fromDbValue(value: String): Option[CaptureDateSource] = values.find(_.dbValue == value)

  // Stored unknown sources can degrade to None through fromDbValue; JSON requires a recognized source.
  given JsonCodec.ReadWriter[CaptureDateSource] = JsonCodec
    .readwriter[String]
    .bimap(
      _.dbValue,
      value => fromDbValue(value).getOrElse(throw IllegalArgumentException(s"Unknown capture date source: $value")))
