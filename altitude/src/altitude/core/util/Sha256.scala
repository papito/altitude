package altitude.core.util

import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

object Sha256:
  def hex(bytes: Array[Byte]): String = render(newDigest.digest(bytes))

  def hex(path: Path): String =
    val digest = Digest()
    digest.update(path)
    digest.hex()

  def hex(stream: InputStream): String =
    val digest = Digest()
    digest.update(stream)
    digest.hex()

  def ofSet(texts: Iterable[String]): String = hex(texts.toList.sorted.mkString(",").getBytes(StandardCharsets.UTF_8))

  final class Digest:
    private val md = newDigest

    def update(bytes: Array[Byte], offset: Int, length: Int): Unit = md.update(bytes, offset, length)

    def update(stream: InputStream): Unit =
      val chunk = new Array[Byte](8192)
      var read = stream.read(chunk)
      while read != -1 do
        md.update(chunk, 0, read)
        read = stream.read(chunk)

    def update(path: Path): Unit =
      val stream = Files.newInputStream(path)
      try update(stream)
      finally stream.close()

    def hex(): String = render(md.digest())

  private def newDigest: MessageDigest = MessageDigest.getInstance("SHA-256")

  private def render(hash: Array[Byte]): String = HexFormat.of().formatHex(hash)
