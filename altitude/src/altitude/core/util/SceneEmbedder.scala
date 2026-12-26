package altitude.core.util

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.locks.ReentrantReadWriteLock
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.collection.mutable
import scala.util.control.NonFatal

import altitude.core.ImageException
import altitude.core.SceneEmbedderClosedException
import altitude.core.models.SceneEmbedding
import altitude.core.models.SceneEmbeddings
import altitude.core.models.SceneFit
import altitude.core.models.SceneModel

trait SceneEmbedder extends AutoCloseable:

  def embed(image: Mat, name: String): SceneEmbeddings

object NoSceneEmbedder extends SceneEmbedder:
  override def embed(image: Mat, name: String): SceneEmbeddings = throw SceneEmbedderClosedException()
  override def close(): Unit = ()

private[core] object OnnxEnvironment:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  val TELEMETRY_OFF: (String, String) = "ORT_DISABLE_TELEMETRY" -> "1"

  lazy val get: OrtEnvironment =
    val environment = withoutTelemetry(OrtEnvironment.getEnvironment, sys.env.get(TELEMETRY_OFF._1))
    retain(environment)
    environment

  // ONNX Runtime's own shutdown hook releases the environment while a stop is still embedding, which crashes the JVM. Its API
  // cannot take a second reference to keep the environment alive, so this takes one through a private method
  private def retain(environment: OrtEnvironment): Unit =
    def broken(why: String, cause: Throwable | Null): IllegalStateException =
      IllegalStateException(
        s"ONNX Runtime ${environment.getVersion} gives no second reference to its environment ($why), so its shutdown hook " +
          "would release the environment under the sessions a stop is still draining. OnnxEnvironment.retain needs adapting " +
          "to this version",
        cause
      )

    val handle =
      try
        val api = Class.forName("ai.onnxruntime.OnnxRuntime").getDeclaredField("ortApiHandle")
        api.setAccessible(true)
        val own = classOf[OrtEnvironment].getDeclaredField("nativeHandle")
        own.setAccessible(true)
        val createHandle =
          classOf[OrtEnvironment].getDeclaredMethod("createHandle", java.lang.Long.TYPE, Integer.TYPE, classOf[String])
        createHandle.setAccessible(true)
        val level = Integer.valueOf(OrtLoggingLevel.ORT_LOGGING_LEVEL_WARNING.getValue)
        createHandle.invoke(null, api.get(null), level, OrtEnvironment.DEFAULT_NAME) -> own.get(environment)
      catch case e: ReflectiveOperationException => throw broken(e.toString, e)

    if handle._1 != handle._2 then throw broken(s"createHandle answered environment ${handle._1}, not ${handle._2}", null)
    logger.debug("Holding a second reference to ONNX Runtime's environment, which its shutdown hook's release leaves alive")

  def withoutTelemetry(environment: OrtEnvironment, variable: Option[String]): OrtEnvironment =
    if !variable.contains(TELEMETRY_OFF._2) then
      logger.warn(
        s"ONNX Runtime's telemetry is on: ${TELEMETRY_OFF._1} is not ${TELEMETRY_OFF._2} in this process's environment, so it " +
          "keeps a device ID under the home folder's cache and sends usage events to Microsoft. " +
          s"Set ${TELEMETRY_OFF._1}=${TELEMETRY_OFF._2} before the start to switch it off")
    // Too late to replace the variable: creating the environment has already stored a device ID and started the uploader
    environment.setTelemetry(false)
    environment

private[util] object OnnxSessions:

  def open(environment: OrtEnvironment, path: Path): OrtSession =
    val options = new OrtSession.SessionOptions()
    try
      options.setIntraOpNumThreads(1)
      options.setInterOpNumThreads(1)
      environment.createSession(path.toString, options)
    finally options.close()

  def embed(session: OrtSession, input: String, tensor: OnnxTensor, model: SceneModel): SceneEmbedding =
    val result = session.run(Collections.singletonMap(input, tensor))
    try
      val output = result.get(0).asInstanceOf[OnnxTensor].getFloatBuffer
      if output.remaining() != model.dimensions then
        throw IllegalStateException(s"Scene model ${model.name} gave ${output.remaining()} values, not ${model.dimensions}")
      val values = new Array[Float](model.dimensions)
      output.get(values)
      SceneEmbedding(IArray.unsafeFromArray(unit(values)))
    finally result.close()

  private def unit(values: Array[Float]): Array[Float] =
    var sum = 0.0
    var i = 0
    while i < values.length do
      sum += values(i).toDouble * values(i)
      i += 1
    if sum == 0.0 then throw IllegalStateException("The model gave a zero vector")
    val norm = Math.sqrt(sum).toFloat
    i = 0
    while i < values.length do
      values(i) /= norm
      i += 1
    values

object OnnxSceneEmbedder:
  private val CHANNELS = 3

  private val INPUT = "image"

  private class ModelInput(model: SceneModel):
    val pixels: Int = model.inputSize * model.inputSize
    val shape: Array[Long] = Array(1L, CHANNELS, model.inputSize, model.inputSize)
    val scale: IArray[Float] = model.std.map(std => 1f / (255f * std))
    val offset: IArray[Float] = model.mean.zip(model.std).map((mean, std) => -mean / std)

  private[core] val CROP_FIRST_ASPECT = 16

  private[core] def prepare(image: Mat, model: SceneModel): Array[Byte] =
    val side = model.inputSize
    model.fit match
      case SceneFit.CenterCrop if isPastCropFirstAspect(image) =>
        val short = Math.min(image.width(), image.height())
        val center = new Mat(image, new Rect((image.width() - short) / 2, (image.height() - short) / 2, short, short))
        try
          val squared = resized(center, side, side)
          try rgbBytes(squared)
          finally squared.release()
        finally center.release()
      case SceneFit.CenterCrop =>
        val fitted = fitShortSide(image, side)
        try
          val square = new Mat(fitted, new Rect((fitted.width() - side) / 2, (fitted.height() - side) / 2, side, side))
          try rgbBytes(square)
          finally square.release()
        finally fitted.release()
      case SceneFit.Squash =>
        val squashed = resized(image, side, side)
        try rgbBytes(squashed)
        finally squashed.release()

  private def isPastCropFirstAspect(image: Mat): Boolean =
    Math.max(image.width(), image.height()).toLong > CROP_FIRST_ASPECT.toLong * Math.min(image.width(), image.height())

  private def fitShortSide(image: Mat, side: Int): Mat =
    val scale = side.toDouble / Math.min(image.width(), image.height())
    val width = Math.max(side, Math.round(image.width() * scale).toInt)
    val height = Math.max(side, Math.round(image.height() * scale).toInt)
    resized(image, width, height)

  private def resized(image: Mat, width: Int, height: Int): Mat =
    // INTER_CUBIC aliases a large photo as it shrinks it, and INTER_AREA does not interpolate as it enlarges
    val interpolation = if width <= image.width() && height <= image.height() then Imgproc.INTER_AREA else Imgproc.INTER_CUBIC
    val out = new Mat()
    try Imgproc.resize(image, out, new Size(width, height), 0, 0, interpolation)
    catch
      case e: Throwable =>
        out.release()
        throw e
    out

  private def rgbBytes(fitted: Mat): Array[Byte] =
    val code = fitted.channels() match
      case 1 => Imgproc.COLOR_GRAY2RGB
      case 3 => Imgproc.COLOR_BGR2RGB
      case 4 => Imgproc.COLOR_BGRA2RGB
      case channels => throw ImageException(s"An image of $channels channels cannot be embedded")
    val rgb = new Mat()
    try
      Imgproc.cvtColor(fitted, rgb, code)
      val bytes = new Array[Byte](fitted.rows() * fitted.cols() * CHANNELS)
      rgb.get(0, 0, bytes)
      bytes
    finally rgb.release()

class OnnxSceneEmbedder(models: ModelFiles) extends SceneEmbedder:
  import OnnxSceneEmbedder.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val environment: OrtEnvironment = OnnxEnvironment.get

  private val sessions: Map[SceneModel, OrtSession] = openSessions()

  private val inputs: Map[SceneModel, ModelInput] = SceneModel.values.map(model => model -> ModelInput(model)).toMap

  // `OrtSession.close` frees the native session at once, and a pass still running on it crashes the JVM
  private val lifecycle = ReentrantReadWriteLock()

  private var closed = false

  private def openSessions(): Map[SceneModel, OrtSession] =
    val opened = mutable.LinkedHashMap.empty[SceneModel, OrtSession]
    try
      SceneModel.values.foreach(model => opened(model) = openSession(model))
      opened.toMap
    catch
      case e: Throwable =>
        opened.values.foreach {
          session =>
            try session.close()
            catch case NonFatal(suppressed) => e.addSuppressed(suppressed)
        }
        throw e

  private def openSession(model: SceneModel): OrtSession =
    val path = models.path(model.file)
    val session = OnnxSessions.open(environment, path)
    logger.info(s"Opened the ONNX session of Scene model ${model.name} from $path")
    session

  override def embed(image: Mat, name: String): SceneEmbeddings =
    val reading = lifecycle.readLock()
    reading.lock()
    try
      if closed then throw SceneEmbedderClosedException()
      SceneEmbeddings(dinov2 = embed(image, SceneModel.Dinov2, name), siglip2 = embed(image, SceneModel.Siglip2, name))
    finally reading.unlock()

  private def embed(image: Mat, model: SceneModel, name: String): Option[SceneEmbedding] =
    try Some(run(prepare(image, model), model))
    catch
      case NonFatal(e) =>
        logger.warn(s"Scene model ${model.name} could not embed $name", e)
        None

  private def run(rgb: Array[Byte], model: SceneModel): SceneEmbedding =
    val input = inputs(model)
    val tensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(normalize(rgb, input)), input.shape)
    try OnnxSessions.embed(sessions(model), INPUT, tensor, model)
    finally tensor.close()

  private def normalize(rgb: Array[Byte], input: ModelInput): Array[Float] =
    val pixels = input.pixels
    val values = new Array[Float](CHANNELS * pixels)
    var channel = 0
    while channel < CHANNELS do
      val scale = input.scale(channel)
      val offset = input.offset(channel)
      val plane = channel * pixels
      var pixel = 0
      while pixel < pixels do
        values(plane + pixel) = (rgb(pixel * CHANNELS + channel) & 0xff) * scale + offset
        pixel += 1
      channel += 1
    values

  override def close(): Unit =
    val writing = lifecycle.writeLock()
    writing.lock()
    try
      if !closed then
        closed = true
        sessions.values.foreach(_.close())
    finally writing.unlock()
