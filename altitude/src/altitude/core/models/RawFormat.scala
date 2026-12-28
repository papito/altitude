package altitude.core.models

import com.drew.imaging.FileType

enum RawFormat(val label: String, subtype: String, val signature: Option[FileType] = None, val make: Option[String] = None):
  case Cr2 extends RawFormat("CR2", "x-canon-cr2", signature = Some(FileType.Cr2))
  case Cr3 extends RawFormat("CR3", "x-canon-cr3", signature = Some(FileType.Crx))
  case Nef extends RawFormat("NEF", "x-raw-nikon", make = Some("NIKON"))
  case Arw extends RawFormat("ARW", "x-raw-sony", make = Some("SONY"))
  case Raf extends RawFormat("RAF", "x-raw-fuji", signature = Some(FileType.Raf))
  case Orf extends RawFormat("ORF", "x-raw-olympus", signature = Some(FileType.Orf))
  case Rw2 extends RawFormat("RW2", "x-raw-panasonic", signature = Some(FileType.Rw2))
  case Dng extends RawFormat("DNG", "x-raw-adobe")

  val assetType: AssetType = AssetType(mediaType = "image", mediaSubtype = subtype, mime = s"image/$subtype")
