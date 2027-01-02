package altitude.core.service

import java.nio.file.Path
import org.bytedeco.ffmpeg.global.avformat
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacpp.Loader
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.OpenCVFrameConverter
import org.bytedeco.opencv.opencv_java
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.VideoException
import altitude.core.models.LibrarySettings
import altitude.core.models.VideoInfo

object VideoService:
  private val logger: Logger = LoggerFactory.getLogger(classOf[VideoService])

  Loader.load(classOf[opencv_java])
  avutil.av_log_set_level(avutil.AV_LOG_ERROR)

  /** The receiver must release `image`, whose pixels are in native memory */
  case class SampledFrame(timeMs: Long, image: Mat)

  def sampleTimes(durationMs: Long, intervalMs: Long, maxFrames: Int): Seq[Long] =
    if durationMs <= 0 then return Seq(0L)
    val interval = Math.max(intervalMs, (durationMs + maxFrames - 1) / maxFrames)
    0L until durationMs by interval

  def meanLuminance(image: Mat): Double =
    val gray = new Mat()
    Imgproc.cvtColor(image, gray, Imgproc.COLOR_BGR2GRAY)
    try Core.mean(gray).`val`(0)
    finally gray.release()

  def uprightRotation(displayRotation: Double): Int =
    val clockwise = Math.round(-displayRotation / 90.0).toInt * 90
    ((clockwise % 360) + 360) % 360

  def probe(path: Path): VideoInfo = withGrabber(path) {
    grabber =>
      val rotation = uprightRotation(grabber.getDisplayRotation)
      val (width, height) =
        if rotation == 90 || rotation == 270 then (grabber.getImageHeight, grabber.getImageWidth)
        else (grabber.getImageWidth, grabber.getImageHeight)

      val info = VideoInfo(
        width = width,
        height = height,
        durationMs = Math.round(grabber.getLengthInTime / 1000.0),
        frameRate = grabber.getFrameRate,
        hasAudio = grabber.getAudioChannels > 0)
      logger.trace(s"Probed $path: $info, rotation $rotation")
      info
  }

  def withFrames[A](path: Path)(consume: (Seq[Long] => Iterator[SampledFrame]) => A): A =
    withGrabber(path) {
      grabber =>
        val rotation = uprightRotation(grabber.getDisplayRotation)
        val converter = new OpenCVFrameConverter.ToOrgOpenCvCoreMat()

        def decode(times: Seq[Long]): Iterator[SampledFrame] = times.iterator.flatMap {
          timeMs =>
            grabber.setTimestamp(timeMs * 1000)
            Option(grabber.grabImage()).map {
              frame =>
                val image = upright(converter.convert(frame), rotation)
                SampledFrame(Math.round(frame.timestamp / 1000.0), image)
            }
        }

        try consume(decode)
        finally converter.close()
    }

  def sampledFrames[A](path: Path, times: Seq[Long])(consume: Iterator[SampledFrame] => A): A =
    logger.trace(s"Decoding ${times.size} frames of $path")
    withFrames(path)(decode => consume(decode(times)))

  def previewFrame(path: Path, durationMs: Long, intervalMs: Long, maxFrames: Int, minLuminance: Double): SampledFrame =
    withFrames(path) {
      decode =>
        val bright = decode(sampleTimes(durationMs, intervalMs, maxFrames)).find {
          frame =>
            meanLuminance(frame.image) >= minLuminance || {
              frame.image.release()
              false
            }
        }

        bright.foreach(frame => logger.trace(s"The Preview of $path is the frame at ${frame.timeMs}ms"))
        bright.getOrElse {
          logger.debug(
            s"No Sampled frame of $path clears the brightness floor; the Preview is the frame at a tenth of the duration")
          decode(Seq(durationMs / 10))
            .nextOption()
            .getOrElse(throw VideoException(s"No frame could be decoded from $path"))
        }
    }

  private def withGrabber[A](path: Path)(f: FFmpegFrameGrabber => A): A =
    val grabber = new FFmpegFrameGrabber(path.toFile)
    try
      try grabber.start()
      catch case ex: FFmpegFrameGrabber.Exception => throw VideoException(s"Cannot open $path: ${ex.getMessage}")

      if !hasVideoStream(grabber) then throw VideoException(s"No video stream in $path")
      f(grabber)
    finally grabber.release()

  private def hasVideoStream(grabber: FFmpegFrameGrabber): Boolean =
    val context = grabber.getFormatContext
    (0 until context.nb_streams()).exists {
      i =>
        val stream = context.streams(i)
        stream.codecpar().codec_type() == avutil.AVMEDIA_TYPE_VIDEO &&
        // FFmpeg reports an audio file's cover art as a video stream
        (stream.disposition() & avformat.AV_DISPOSITION_ATTACHED_PIC) == 0
    }

  private def upright(frame: Mat, rotation: Int): Mat =
    val image = new Mat()
    rotation match
      case 90 => Core.rotate(frame, image, Core.ROTATE_90_CLOCKWISE)
      case 180 => Core.rotate(frame, image, Core.ROTATE_180)
      case 270 => Core.rotate(frame, image, Core.ROTATE_90_COUNTERCLOCKWISE)
      // Not `frame` itself: it wraps the grabber's buffer, which the next decoded frame overwrites
      case _ => frame.copyTo(image)
    image

class VideoService(settings: () => LibrarySettings):
  export VideoService.{ probe, sampledFrames, withFrames }

  def sampleTimes(durationMs: Long): Seq[Long] =
    val current = settings()
    VideoService.sampleTimes(durationMs, current.videoFacesSampleIntervalMs, current.videoFacesMaxSampledFrames)

  def previewFrame(path: Path, durationMs: Long): VideoService.SampledFrame =
    val current = settings()
    import current.*
    VideoService.previewFrame(path, durationMs, videoFacesSampleIntervalMs, videoFacesMaxSampledFrames, videoPreviewMinLuminance)
