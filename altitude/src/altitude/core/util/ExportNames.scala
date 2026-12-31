package altitude.core.util

import java.time.LocalDate

import scala.collection.mutable

import altitude.core.models.ExportedAsset

enum ExportLayout(val apiValue: String):
  case Files extends ExportLayout("files")
  case Tree extends ExportLayout("tree")

object ExportLayout:
  def fromApiValue(value: String): Option[ExportLayout] = ExportLayout.values.find(_.apiValue == value)

class ExportNames(contents: Seq[ExportedAsset], layout: ExportLayout):
  import ExportNames.*

  private val top = Directory("")
  top.file(NOT_EXPORTED): Unit

  private val directoryOf: List[String] => Directory = layout match
    case ExportLayout.Files => _ => top
    case ExportLayout.Tree =>
      val folderPaths = contents.map(_.folderPath).distinct.flatMap(_.inits.toList.reverse.tail).distinct
      val directories = folderPaths.foldLeft(Map(List.empty[String] -> top)) {
        (made, path) => made.updated(path, made(path.init).directory(path.last))
      }
      directories.updated(Nil, top.directory(ROOT))

  def pathOf(asset: ExportedAsset): String = directoryOf(asset.folderPath).file(asset.fileName)

object ExportNames:
  val NOT_EXPORTED = "NOT EXPORTED.txt"

  private val ROOT = "root"

  // Windows reads these names as devices, whatever their extension
  private val DEVICE = "(?i)^(?=(con|prn|aux|nul|(com|lpt)[1-9\u00b9\u00b2\u00b3]) *(\\.|\\z))"

  def archiveName(name: String, date: Option[LocalDate], extension: String): String =
    safe(s"${(name +: date.toList).mkString(" ")}.$extension")

  def ofVersion(fileName: String, version: Int): String =
    val (base, extension) = split(fileName)
    s"$base-v$version$extension"

  def safe(name: String): String =
    val allowed = name.replaceAll("[<>:\"/\\\\|?*\\p{Cntrl}\\x{80}-\\x{9f}]", "_").replaceFirst(DEVICE, "_")
    if allowed.isEmpty then "_" else allowed.replaceFirst("[. ]\\z", "_")

  private def split(fileName: String): (String, String) = fileName.lastIndexOf('.') match
    case dot if dot > 0 => fileName.splitAt(dot)
    case _ => (fileName, "")

  private class Directory(prefix: String):
    private val lastNumbers = mutable.Map.empty[String, Int]

    def directory(name: String): Directory = Directory(take(safe(name), "") + RelPath.SEPARATOR)

    def file(name: String): String =
      val (base, extension) = split(safe(name))
      take(base, extension)

    private def take(base: String, extension: String): String =
      val key = NameKey.of(base + extension)
      val (name, number) = Iterator
        .from(lastNumbers.getOrElse(key, 0) + 1)
        .map(n => (if n == 1 then base + extension else s"$base ($n)$extension", n))
        .find((candidate, _) => !lastNumbers.contains(NameKey.of(candidate)))
        .get
      lastNumbers(NameKey.of(name)) = 1
      lastNumbers(key) = number
      prefix + name
