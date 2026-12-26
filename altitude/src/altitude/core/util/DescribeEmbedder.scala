package altitude.core.util

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.LinkedHashMap
import java.util.Map.Entry
import java.util.concurrent.locks.ReentrantReadWriteLock
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.Using

import altitude.core.models.SceneEmbedding
import altitude.core.models.SceneModel

trait DescribeEmbedder extends AutoCloseable:

  def embed(description: String): Option[SceneEmbedding]

object OnnxDescribeEmbedder:

  val CACHE_SIZE = 256

  private val INPUT = "token_embeddings"

  private val VOCABULARY_SIZE = 256000

  private val DIMENSIONS = SceneModel.Siglip2.dimensions
  private val INPUT_SHAPE: Array[Long] = Array(1L, Siglip2Tokenizer.MAX_TOKENS, DIMENSIONS)

  private val WHITESPACE = "(?U)\\s+".r

  private def normalized(description: String): String =
    Siglip2Tokenizer.lowercase(WHITESPACE.replaceAllIn(description, " ").strip())

  // Replace with `Float.float16ToFloat` once Java 20 is the minimum; Java 17 lacks it.
  private[core] def halfToFloat(half: Short): Float =
    val sign = (half & 0x8000) << 16
    val exponent = (half >>> 10) & 0x1f
    val mantissa = half & 0x3ff
    exponent match
      case 0 => Math.scalb(if sign == 0 then mantissa.toFloat else -mantissa.toFloat, -24)
      case 0x1f => java.lang.Float.intBitsToFloat(sign | 0x7f800000 | (mantissa << 13))
      case _ => java.lang.Float.intBitsToFloat(sign | ((exponent + 112) << 23) | (mantissa << 13))

  private[core] class TextTower(environment: OrtEnvironment, session: OrtSession, table: ShortBuffer) extends AutoCloseable:

    def embed(ids: IArray[Int]): SceneEmbedding =
      val tensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(tokenEmbeddings(ids)), INPUT_SHAPE)
      try OnnxSessions.embed(session, INPUT, tensor, SceneModel.Siglip2)
      finally tensor.close()

    private def tokenEmbeddings(ids: IArray[Int]): Array[Float] =
      val values = new Array[Float](ids.length * DIMENSIONS)
      val row = new Array[Short](DIMENSIONS)
      var token = 0
      while token < ids.length do
        table.get(ids(token) * DIMENSIONS, row)
        val start = token * DIMENSIONS
        var i = 0
        while i < DIMENSIONS do
          values(start + i) = halfToFloat(row(i))
          i += 1
        token += 1
      values

    override def close(): Unit = session.close()

  private[core] object TextTower:

    def open(environment: OrtEnvironment, towerPath: Path, tablePath: Path): TextTower =
      val session = OnnxSessions.open(environment, towerPath)
      try TextTower(environment, session, mapTable(tablePath))
      catch
        case e: Throwable =>
          session.close()
          throw e

    private def mapTable(path: Path): ShortBuffer =
      Using.resource(FileChannel.open(path, StandardOpenOption.READ)) {
        channel =>
          val expected = VOCABULARY_SIZE.toLong * DIMENSIONS * java.lang.Short.BYTES
          if channel.size() != expected then
            throw IllegalStateException(s"The token-embedding table $path is ${channel.size()} bytes, not $expected")
          channel.map(FileChannel.MapMode.READ_ONLY, 0, expected).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
      }

class OnnxDescribeEmbedder(models: ModelFiles, cacheSize: Int = OnnxDescribeEmbedder.CACHE_SIZE) extends DescribeEmbedder:
  import OnnxDescribeEmbedder.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val lifecycle = ReentrantReadWriteLock()

  @volatile private var tower: Option[TextTower] = None
  @volatile private var closed = false

  private lazy val tokenizer: Siglip2Tokenizer = Siglip2Tokenizer.load(models.path(ModelFile.Siglip2Tokenizer))

  private val cache = new LinkedHashMap[String, SceneEmbedding](16, 0.75f, true):
    override def removeEldestEntry(eldest: Entry[String, SceneEmbedding]): Boolean = size() > cacheSize

  override def embed(description: String): Option[SceneEmbedding] =
    if closed then throw closedException
    val text = normalized(description)
    val cached = cache.synchronized(Option(cache.get(text)))
    cached.orElse {
      val started = System.nanoTime()
      val embedding = pass(tokenizer.tokenize(text))
      logger.debug(s"Embedded a description by a pass of the text tower in ${(System.nanoTime() - started) / 1000000} ms")
      Some(cache.synchronized(Option(cache.putIfAbsent(text, embedding)).getOrElse(embedding)))
    }

  private def pass(ids: IArray[Int]): SceneEmbedding =
    if tower.isEmpty then open()
    val reading = lifecycle.readLock()
    reading.lock()
    try tower.getOrElse(throw closedException).embed(ids)
    finally reading.unlock()

  private def open(): Unit =
    val writing = lifecycle.writeLock()
    writing.lock()
    try
      if closed then throw closedException
      if tower.isEmpty then tower = Some(openTower())
    finally writing.unlock()

  protected def openTower(): TextTower =
    val started = System.nanoTime()
    val towerPath = models.path(ModelFile.Siglip2Text)
    val tablePath = models.path(ModelFile.Siglip2TokenEmbeddings)
    val opened = TextTower.open(OnnxEnvironment.get, towerPath, tablePath)
    logger.info(
      s"Opened SigLIP 2's text tower from $towerPath and mapped its token embeddings from $tablePath in " +
        s"${(System.nanoTime() - started) / 1000000} ms")
    opened

  private def closedException = IllegalStateException("The Describe embedder is closed")

  override def close(): Unit =
    val writing = lifecycle.writeLock()
    writing.lock()
    try
      closed = true
      tower.foreach(_.close())
      tower = None
    finally writing.unlock()
    cache.synchronized(cache.clear())
