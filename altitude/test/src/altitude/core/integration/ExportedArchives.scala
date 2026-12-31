package altitude.core.integration

import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream

import scala.collection.mutable
import scala.util.Random

import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.EditRecipe
import altitude.core.models.ExportedAsset
import altitude.core.routes.ArchiveFormat
import altitude.core.routes.ExportStreaming
import altitude.core.service.filestore.OpenOriginal
import altitude.core.util.ExportLayout
import altitude.core.util.ExportNames.NOT_EXPORTED

/** For a suite that writes the archives of an Export: the export, its client, and what the archive says */
trait ExportedArchives extends IntegrationTestCore {

  protected val brighter: EditRecipe = EditRecipe.Identity.copy(exposure = 0.4)

  /** Bytes with no run of zeros, which could pass for the end of a tar */
  protected def content(size: Int): Array[Byte] = Array.fill(size)((1 + Random.nextInt(255)).toByte)

  protected def contentsOf(assets: Asset*): List[ExportedAsset] =
    val contents = testApp.service.exports.contents(assets.map(_.persistedId).toSet)
    assets.toList.map(asset => contents.find(_.assetId == asset.persistedId).value)

  /** An original that says whether it, or a stream of it, is still open */
  protected class WatchedOriginal(original: OpenOriginal) extends OpenOriginal:
    private val open = mutable.Set[AnyRef](this)

    def isOpen: Boolean = open.nonEmpty

    override def size: Long = original.size

    override def stream(start: Long, length: Long): InputStream =
      val opened = new FilterInputStream(original.stream(start, length)):
        override def close(): Unit =
          super.close()
          open -= this
      open += opened
      opened

    override def close(): Unit =
      original.close()
      open -= this

  /** An export as a tree. It keeps the originals that it opened and counts how often it closed the client's connection. */
  protected class Export(contents: List[ExportedAsset], format: ArchiveFormat):
    val originals = mutable.ListBuffer.empty[WatchedOriginal]
    var disconnects = 0

    def open(assetId: String, original: OpenOriginal): OpenOriginal = original

    private val streaming =
      new ExportStreaming(testApp, contents, ExportLayout.Tree, format, () => disconnects += 1):
        override protected def openOriginal(asset: Asset): OpenOriginal =
          val original = WatchedOriginal(open(asset.persistedId, super.openOriginal(asset)))
          originals += original
          original

    /** Writes the archive as a request does: once its context is cleared */
    def writeTo(out: OutputStream): Unit =
      RequestContext.repository.withValue(None)(RequestContext.account.withValue(None)(streaming.writeBytesTo(out)))

    def written: Array[Byte] =
      val out = ByteArrayOutputStream()
      writeTo(out)
      out.toByteArray

  /** A client that takes `accepted` bytes, and before each later write runs `onLater`, which may throw */
  protected class Client(accepted: Int)(onLater: => Unit) extends OutputStream:
    val received = ByteArrayOutputStream()

    override def write(b: Int): Unit = write(Array(b.toByte), 0, 1)

    override def write(bytes: Array[Byte], offset: Int, length: Int): Unit =
      if received.size + length > accepted then onLater
      received.write(bytes, offset, length)

  /** Whether the archive has the end that its format puts after the last file */
  protected def isWhole(format: ArchiveFormat, archive: Array[Byte]): Boolean = format match
    case ArchiveFormat.Zip => archive.containsSlice("PK\u0005\u0006".getBytes)
    case ArchiveFormat.Tar => archive.length >= 1024 && archive.takeRight(1024).forall(_ == 0)

  protected def noted(files: List[(String, Seq[Byte])]): String = String(files.toMap.apply(NOT_EXPORTED).toArray, "UTF-8")
}
