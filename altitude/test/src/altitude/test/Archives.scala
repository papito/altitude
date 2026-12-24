package altitude.test

import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream

import altitude.core.routes.ArchiveFormat

object Archives {

  /** The paths and the bytes of the archive's files, in its order */
  def unpacked(format: ArchiveFormat, archive: Array[Byte]): List[(String, Seq[Byte])] =
    val in = ByteArrayInputStream(archive)
    format match
      case ArchiveFormat.Zip =>
        val zip = ZipInputStream(in)
        Iterator.continually(zip.getNextEntry).takeWhile(_ != null).map(_.getName -> zip.readAllBytes.toSeq).toList
      case ArchiveFormat.Tar =>
        val tar = TarArchiveInputStream(in)
        Iterator.continually(tar.getNextEntry).takeWhile(_ != null).map(_.getName -> tar.readAllBytes.toSeq).toList
}
