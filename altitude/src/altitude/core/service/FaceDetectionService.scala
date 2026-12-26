package altitude.core.service

import com.typesafe.config.Config
import java.nio.file.Path
import org.apache.commons.io.FilenameUtils
import org.apache.commons.io.FileUtils
import org.bytedeco.javacpp.Loader
import org.bytedeco.opencv.opencv_java
import org.opencv.calib3d.Calib3d
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.dnn.Dnn.blobFromImage
import org.opencv.dnn.Dnn.readNetFromONNX
import org.opencv.dnn.Net
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.FaceDetectorYN
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.Environment
import altitude.core.models.Face
import altitude.core.models.LibrarySettings
import altitude.core.util.EyeOpenness
import altitude.core.util.ImageUtil
import altitude.core.util.ImageUtil.determineImageScale
import altitude.core.util.ImageUtil.makeImageThumbnail
import altitude.core.util.ImageUtil.matFromBytes
import altitude.core.util.ImportParallelism
import altitude.core.util.ModelFile
import altitude.core.util.NetPool
import altitude.core.util.Sha256

object FaceDetectionService:

  val faceDetectionBoxPx = 80

  def debugDir(config: Config): Option[Path] =
    Option.when(config.getBoolean(Const.Conf.FACE_DEBUG_ENABLED))(Path.of(Environment.ROOT_PATH, "debug"))

  val EMBEDDING_DIMENSIONS = 512

  case class Embedding(features: Array[Float], norm: Float)

  val ARCFACE_REF_LANDMARKS_112: Array[Point] = Array(
    new Point(38.2946 + 8.0, 51.6963),
    new Point(73.5318 + 8.0, 51.5014),
    new Point(56.0252 + 8.0, 71.7366),
    new Point(41.5493 + 8.0, 92.3655),
    new Point(70.7299 + 8.0, 92.2041)
  )

  // OpenCV's binding crashes the JVM on any list but an `ArrayList`
  private val FACE_MESH_OUTPUTS = new java.util.ArrayList(java.util.List.of("Identity", "Identity_1"))

  // OpenCV's default of 3 px drops landmarks of most faces as outliers, and the fit is to use all of them
  private val NO_OUTLIERS_PX = 1e6

  def extractLandmarksFromDetection(detection: Mat): Array[Point] =
    Array(
      new Point(detection.get(0, 4)(0), detection.get(0, 5)(0)),
      new Point(detection.get(0, 6)(0), detection.get(0, 7)(0)),
      new Point(detection.get(0, 8)(0), detection.get(0, 9)(0)),
      new Point(detection.get(0, 10)(0), detection.get(0, 11)(0)),
      new Point(detection.get(0, 12)(0), detection.get(0, 13)(0))
    )

  def estimateSimilarityTransform(src: Array[Point], dst: Array[Point]): Mat =
    require(src.length == dst.length && src.length >= 2, "Need at least 2 matching point pairs")

    val srcMat = new MatOfPoint2f(src*)
    val dstMat = new MatOfPoint2f(dst*)
    val inliers = new Mat

    try {
      val M = Calib3d.estimateAffinePartial2D(srcMat, dstMat, inliers, Calib3d.RANSAC, NO_OUTLIERS_PX)

      require(!M.empty(), "Could not estimate similarity transform from the provided points")

      M
    } finally {
      srcMat.release()
      dstMat.release()
      inliers.release()
    }

  def faceDetectToRect(detectedFace: Mat, imageWidth: Int, imageHeight: Int): Rect =
    val origX = detectedFace.get(0, 0)(0).toInt
    val origY = detectedFace.get(0, 1)(0).toInt
    val origW = detectedFace.get(0, 2)(0).toInt
    val origH = detectedFace.get(0, 3)(0).toInt

    val x = Math.max(0, origX)
    val y = Math.max(0, origY)
    val w = Math.min(origW, imageWidth - x)
    val h = Math.min(origH, imageHeight - y)

    new Rect(x, y, Math.max(0, w), Math.max(0, h))

  def dumpDebugArtifacts(
      imageMat: Mat,
      faceData: List[(Face, Mat, Mat)],
      baseName: String,
      debugDir: String
  ): Unit =
    val green = new Scalar(0, 255, 0)

    val annotated = imageMat.clone()
    faceData.zipWithIndex.foreach {
      case ((face, detectionRow, alignedColor), idx) =>
        val rect = new Rect(face.x1, face.y1, face.width, face.height)
        Imgproc.rectangle(annotated, rect, green, 2)
        extractLandmarksFromDetection(detectionRow).foreach(pt => Imgproc.circle(annotated, pt, 3, green, -1))
        val label =
          f"q=${face.quality}%.1f d=${face.detectionScore}%.2f" + face.eyeOpenness.map(eyes => f" e=$eyes%.2f").getOrElse("")
        Imgproc.putText(
          annotated,
          label,
          new Point(face.x1, Math.max(12, face.y1 - 4)),
          Imgproc.FONT_HERSHEY_SIMPLEX,
          0.5,
          green,
          1)
        Imgcodecs.imwrite(FilenameUtils.concat(debugDir, f"$baseName-${idx + 1}-q${face.quality}%.1f-aligned.png"), alignedColor)
    }
    Imgcodecs.imwrite(FilenameUtils.concat(debugDir, s"$baseName-annotated.jpg"), annotated)
    annotated.release()

class FaceDetectionService(app: Altitude):

  // Not OpenCV's own `System.loadLibrary(Core.NATIVE_LIBRARY_NAME)`, which does not work with the Bytedeco natives
  Loader.load(classOf[opencv_java])

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  private val debugDir: Option[Path] = FaceDetectionService.debugDir(app.config)
  debugDir.foreach {
    dir =>
      FileUtils.forceMkdir(dir.toFile)
      FileUtils.cleanDirectory(dir.toFile)
      logger.debug(s"Cleared debug directory: $dir")
  }

  private val YUNET_MODEL_PATH = app.models.path(ModelFile.YuNet).toString
  private val ARCFACE_MODEL_PATH = app.models.path(ModelFile.ArcFace).toString
  private val FACE_MESH_MODEL_PATH = app.models.path(ModelFile.FaceMesh).toString

  private val arcFaceNets: NetPool[Net] = new NetPool[Net](
    ImportParallelism.ARCFACE_NETS,
    () => {
      logger.debug("Loading an ArcFace net")
      val net = readNetFromONNX(ARCFACE_MODEL_PATH)
      // OpenCV's Winograd convolution doubles the memory a net keeps, from about 370 to 780 MB
      net.enableWinograd(false)
      net
    })

  private val yuNetLocal: ThreadLocal[FaceDetectorYN] =
    ThreadLocal.withInitial(() => FaceDetectorYN.create(YUNET_MODEL_PATH, "", new Size()))

  private val faceMeshLocal: ThreadLocal[Net] = ThreadLocal.withInitial {
    () =>
      logger.debug("Loading a face mesh net")
      readNetFromONNX(FACE_MESH_MODEL_PATH)
  }

  def detectFacesWithYunet(image: Mat): List[Mat] = detectFacesWithYunet(image, app.settings.library)

  private def detectFacesWithYunet(image: Mat, settings: LibrarySettings): List[Mat] =
    if image.empty then
      logger.warn("No data in image")
      return List()

    val minFaceSize = settings.faceDetectionMinFaceSize
    val boundingBoxSize = settings.faceDetectionBoundingBoxSize

    if Math.min(image.size().width, image.size().height).toInt < minFaceSize then
      logger.warn(s"Image dimensions too small to contain a detectable face (${image.width()}x${image.height()} px)")
      return List()

    val detectionResults = new Mat()

    val scaleFactor = determineImageScale(image.width(), image.height(), boundingBoxSize, boundingBoxSize) match {
      case scale if scale < 1.0 => scale
      case _ => 1.0
    }

    val srcMat: Mat =
      if scaleFactor < 1.0 then
        val resized = new Mat()
        Imgproc.resize(image, resized, new Size(), scaleFactor, scaleFactor, Imgproc.INTER_LINEAR)
        resized
      else image.clone()

    val detector = yuNetLocal.get()
    detector.setScoreThreshold(settings.faceYunetConfidenceThreshold.toFloat)
    detector.setNMSThreshold(settings.faceYunetNmsThreshold.toFloat)
    detector.setInputSize(srcMat.size())
    detector.detect(srcMat, detectionResults)
    srcMat.release()

    val numOfFaces = detectionResults.rows()

    val ret: List[Option[Mat]] = (for (idx <- 0 until numOfFaces) yield {
      val detection = detectionResults.row(idx)

      if scaleFactor < 1.0 then
        for (col <- 0 until (detection.cols() - 1)) {
          val originalValue = detection.get(0, col)(0)
          detection.put(0, col, originalValue / scaleFactor)
        }

      val detectionRect = FaceDetectionService.faceDetectToRect(detection, image.cols(), image.rows())

      if detectionRect.height < minFaceSize || detectionRect.width < minFaceSize then
        logger.warn(s"Face region too small (${detectionRect.width}x${detectionRect.height} px)")
        None
      else
        Option(detection.clone())
    }).toList

    detectionResults.release()
    ret.flatten

  def extractFaces(data: Array[Byte], fileName: Option[String] = None): List[(Face, Array[Byte])] =
    val imageMat: Mat = matFromBytes(data)
    try extractFaces(imageMat, fileName, measuresEyes = true)
    finally imageMat.release()

  def extractFaces(imageMat: Mat, fileName: Option[String], measuresEyes: Boolean): List[(Face, Array[Byte])] =
    val settings = app.settings.library
    val results: List[Mat] = detectFacesWithYunet(imageMat, settings)

    val enrollThreshold = settings.faceQualityEnrollThreshold
    val keepThreshold = settings.faceQualityKeepThreshold

    case class FaceEntry(face: Face, displayCrop: Array[Byte], detectionRow: Mat, alignedColor: Mat)

    val entries: List[FaceEntry] = results.map {
      res =>
        val alignedFaceImage = alignCropFaceFromDetection(imageMat, res)
        val embedding = getArcFaceEmbedding(alignedFaceImage)

        val rect = FaceDetectionService.faceDetectToRect(res, imageMat.cols(), imageMat.rows())
        val faceImage: Mat = imageMat.submat(rect)
        val crop =
          try ImageUtil.encodePng(faceImage)
          finally faceImage.release()
        val displayCrop = makeImageThumbnail(crop, FaceDetectionService.faceDetectionBoxPx)

        val face = Face(
          x1 = rect.x,
          y1 = rect.y,
          width = rect.width,
          height = rect.height,
          detectionScore = res.get(0, 14)(0).asInstanceOf[Float],
          features = embedding.features,
          quality = embedding.norm,
          isEnrolled = embedding.norm >= enrollThreshold,
          checksum = Sha256.hex(crop),
          eyeOpenness = if measuresEyes && embedding.norm >= keepThreshold then eyeOpenness(imageMat, res) else None
        )
        logger.trace(s"$face in ${fileName.getOrElse("image")}")

        FaceEntry(face, displayCrop, res, alignedFaceImage)
    }

    for dir <- debugDir; name <- fileName do
      val debugData = entries.map(e => (e.face, e.detectionRow, e.alignedColor))
      FaceDetectionService.dumpDebugArtifacts(imageMat, debugData, FilenameUtils.getBaseName(name), dir.toString)

    entries.foreach {
      e =>
        e.alignedColor.release()
        e.detectionRow.release()
    }

    val (kept, dropped) = entries.partition(_.face.quality >= keepThreshold)
    dropped.foreach(e => logger.trace(s"Dropped below the quality floor $keepThreshold: ${e.face}"))
    kept.map(e => (e.face, e.displayCrop))

  private def eyeOpenness(image: Mat, detection: Mat): Option[Double] =
    val points = FaceDetectionService.extractLandmarksFromDetection(detection)
    val box = FaceDetectionService.faceDetectToRect(detection, image.cols(), image.rows())
    try
      for
        around <- faceLandmarks(image, EyeOpenness.regionOf(box, points(0), points(1)))
        steady <- faceLandmarks(image, EyeOpenness.regionOf(around))
        openness <- EyeOpenness.of(steady)
      yield openness
    catch
      case NonFatal(e) =>
        logger.warn("The face mesh could not read a face. The Face is kept with no eye openness", e)
        None

  private def faceLandmarks(image: Mat, region: EyeOpenness.Region): Option[IndexedSeq[Point]] =
    val crop = EyeOpenness.crop(image, region)
    val outputs = new java.util.ArrayList[Mat]()
    var blob: Mat = null
    try
      if crop.image.channels() == 1 then Imgproc.cvtColor(crop.image, crop.image, Imgproc.COLOR_GRAY2BGR)
      val side = EyeOpenness.INPUT_SIZE
      blob = blobFromImage(crop.image, 1.0 / 255, new Size(side, side), Scalar.all(0), true, false)
      val net = faceMeshLocal.get()
      net.setInput(blob)
      net.forward(outputs, FaceDetectionService.FACE_MESH_OUTPUTS)
      val presence = 1 / (1 + Math.exp(-floatsOf(outputs.get(1), 1)(0)))
      Option.when(presence >= EyeOpenness.MIN_PRESENCE)(
        EyeOpenness.toImage(crop, floatsOf(outputs.get(0), 3 * EyeOpenness.LANDMARKS)))
    finally
      crop.release()
      if blob != null then blob.release()
      outputs.forEach(_.release())

  private def floatsOf(output: Mat, count: Int): Array[Float] =
    val row = output.reshape(1, 1)
    try
      require(row.cols() == count, s"The face mesh gave ${row.cols()} values, not $count")
      val values = new Array[Float](count)
      row.get(0, 0, values)
      values
    finally row.release()

  def alignCropFaceFromDetection(image: Mat, detection: Mat): Mat =
    val srcLandmarks = FaceDetectionService.extractLandmarksFromDetection(detection)
    val dstLandmarks = FaceDetectionService.ARCFACE_REF_LANDMARKS_112

    val transformMatrix = FaceDetectionService.estimateSimilarityTransform(srcLandmarks, dstLandmarks)

    val aligned = new Mat
    Imgproc.warpAffine(
      image,
      aligned,
      transformMatrix,
      new Size(112, 112),
      Imgproc.INTER_LINEAR,
      org.opencv.core.Core.BORDER_REPLICATE,
      new Scalar(0, 0, 0)
    )
    transformMatrix.release()
    aligned

  def getArcFaceEmbedding(alignedFaceImage: Mat): FaceDetectionService.Embedding =
    val blob = blobFromImage(
      alignedFaceImage,
      1.0 / 127.5,
      new Size(112, 112),
      Scalar.all(127.5),
      true,
      false
    )

    val embedding = new Array[Float](FaceDetectionService.EMBEDDING_DIMENSIONS)
    try
      arcFaceNets.borrow {
        net =>
          net.setInput(blob)
          val output = net.forward()
          // The output shares its data with the net: outside the borrow, the next forward pass would overwrite it
          output.get(0, 0, embedding)
          output.release()
      }
    finally blob.release()

    val norm = Math.sqrt(embedding.map(x => x.toDouble * x.toDouble).sum).toFloat
    if norm > 0 then
      for (i <- embedding.indices) {
        embedding(i) = embedding(i) / norm
      }

    FaceDetectionService.Embedding(embedding, norm)
