package altitude.core.util

import java.time.LocalDate

import scala.collection.mutable

import altitude.core.models.ExportedAsset

/** Whether an Export holds its files all together, or in the folders of the Library */
enum ExportLayout(val apiValue: String):
  case Files extends ExportLayout("files")
  case Tree extends ExportLayout("tree")

object ExportLayout:
  def fromApiValue(value: String): Option[ExportLayout] = ExportLayout.values.find(_.apiValue == value)

/**
 * The paths of an Export's files. No two share a Name key, and each is safe to unpack on Windows, macOS and Linux: none leads out
 * of the directory it is unpacked in. Folders are named up front, from all of `contents`, and each file when it is asked for.
 */
class ExportNames(contents: Seq[ExportedAsset], layout: ExportLayout):
  import ExportNames.*

  private val top = Directory("")
  top.file(NOT_EXPORTED): Unit

  private val directoryOf: List[String] => Directory = layout match
    case ExportLayout.Files => _ => top
    case ExportLayout.Tree =>
      // Parents first, also those that hold no asset themselves
      val folderPaths = contents.map(_.folderPath).distinct.flatMap(_.inits.toList.reverse.tail).distinct
      val directories = folderPaths.foldLeft(Map(List.empty[String] -> top)) {
        (made, path) => made.updated(path, made(path.init).directory(path.last))
      }
      // Last, so that a top-level folder named "root" keeps its name
      directories.updated(Nil, top.directory(ROOT))

  /**
   * The path of the asset's file, its names joined with "/". `newExtension`, without a dot, replaces the original's where the
   * format changed. Each call takes a name, so ask once per asset.
   */
  def pathOf(asset: ExportedAsset, newExtension: Option[String] = None): String =
    directoryOf(asset.folderPath).file(asset.fileName, newExtension)

object ExportNames:
  /** The list of what could not be exported, at an archive's top level, where no file or folder of the Library gets its name */
  val NOT_EXPORTED = "NOT EXPORTED.txt"

  private val ROOT = "root"

  // To Windows, a device's name with any extension is still the device
  private val DEVICE = "(?i)^(?=(con|prn|aux|nul|(com|lpt)[1-9\u00b9\u00b2\u00b3]) *(\\.|\\z))"

  /** An archive's file name: the name of the folder or Library it is of, then the date, if any */
  def archiveName(name: String, date: Option[LocalDate], extension: String): String =
    safe(s"${(name +: date.toList).mkString(" ")}.$extension")

  /** The name with "_" for whatever Windows refuses; never empty, "." or ".." */
  private def safe(name: String): String =
    val allowed = name.replaceAll("[<>:\"/\\\\|?*\\p{Cntrl}\\x{80}-\\x{9f}]", "_").replaceFirst(DEVICE, "_")
    if allowed.isEmpty then "_" else allowed.replaceFirst("[. ]\\z", "_")

  /** A directory of the export, and the names taken in it. `prefix` is its path with a "/" after it, empty for the top level. */
  private class Directory(prefix: String):
    // The last number tried for each Name key, so that many files of one name do not each start over
    private val lastNumbers = mutable.Map.empty[String, Int]

    def directory(name: String): Directory = Directory(take(safe(name), "") + RelPath.SEPARATOR)

    def file(name: String, newExtension: Option[String] = None): String =
      val safeName = safe(name)
      val (base, extension) = safeName.lastIndexOf('.') match
        case dot if dot > 0 => safeName.splitAt(dot)
        case _ => (safeName, "")
      take(base, newExtension.fold(extension)("." + _))

    /** The path under the first free name: the name itself, or it with " (2)", " (3)" and so on before the extension */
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
