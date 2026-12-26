package altitude.core.service.filestore

import java.io.InputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel

import altitude.core.StorageException

trait OpenOriginal extends AutoCloseable:
  def size: Long

  def stream(start: Long, length: Long): InputStream

object LocalOriginal:
  def apply(channel: FileChannel): LocalOriginal =
    try new LocalOriginal(channel, channel.size())
    catch
      case unreadable: IOException =>
        channel.close()
        throw unreadable

class LocalOriginal private (channel: FileChannel, override val size: Long) extends OpenOriginal:
  override def stream(start: Long, length: Long): InputStream = Window(start, start + length)

  override def close(): Unit = channel.close()

  private class Window(private var position: Long, end: Long) extends InputStream:
    override def read(): Int =
      val one = new Array[Byte](1)
      if read(one, 0, 1) < 0 then -1 else one(0) & 0xff

    override def read(bytes: Array[Byte], offset: Int, length: Int): Int =
      if length == 0 then 0
      else if position >= end then -1
      else
        val wanted = Math.min(length, end - position).toInt
        val read =
          try channel.read(ByteBuffer.wrap(bytes, offset, wanted), position)
          catch case failure: IOException => throw StorageException(s"Error reading an original at byte $position: $failure")
        advance(read)
        read

    override def transferTo(out: OutputStream): Long =
      val start = position
      val target = Channels.newChannel(out)
      while position < end do advance(channel.transferTo(position, end - position, target))
      position - start

    private def advance(count: Long): Unit =
      if count <= 0 then throw StorageException(s"An original of $size bytes has ended at byte $position")
      position += count
