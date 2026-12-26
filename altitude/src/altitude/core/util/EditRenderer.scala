package altitude.core.util

import com.drew.imaging.ImageProcessingException
import java.io.IOException
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

import scala.util.control.NonFatal

import altitude.core.ImageException
import altitude.core.models.EditCrop
import altitude.core.models.EditRecipe

object EditRenderer:

  val TABLE_SIZE = 4096

  val REFERENCE_LONG_EDGE = 3840.0

  private val STRAIGHTEN_LONG_EDGE = 1280
  private val STRAIGHTEN_MIN_LINE = 0.08
  private val STRAIGHTEN_BAND = 10.0
  private val STRAIGHTEN_VERTICAL_WEIGHT = 0.5
  private val STRAIGHTEN_BIN = 0.2
  private val STRAIGHTEN_PEAK_WINDOW = 1.0
  private val STRAIGHTEN_CONSENSUS = 0.35
  private val STRAIGHTEN_MIN_TOTAL = 0.5

  def frameSize(uprightWidth: Int, uprightHeight: Int, recipe: EditRecipe): (Int, Int) =
    if recipe.rotate == 90 || recipe.rotate == 270 then (uprightHeight, uprightWidth) else (uprightWidth, uprightHeight)

  def turn(x: Double, y: Double, uprightWidth: Int, uprightHeight: Int, recipe: EditRecipe): (Double, Double) =
    val (tx, ty) = recipe.rotate match
      case 90 => (uprightHeight - y, x)
      case 180 => (uprightWidth - x, uprightHeight - y)
      case 270 => (y, uprightWidth - x)
      case _ => (x, y)
    val (width, height) = frameSize(uprightWidth, uprightHeight, recipe)
    (if recipe.flipH then width - tx else tx, if recipe.flipV then height - ty else ty)

  final class Warp(width: Double, height: Double, recipe: EditRecipe):
    private val s = Math.max(width, height) / 2
    private val theta = Math.toRadians(recipe.straighten)
    private val (cos, sin) = (Math.cos(theta), Math.sin(theta))

    val moves: Boolean = recipe.straighten != 0

    def forward(x: Double, y: Double): (Double, Double) =
      val (ux, uy) = ((x - width / 2) / s, (y - height / 2) / s)
      ((cos * ux - sin * uy) * s + width / 2, (sin * ux + cos * uy) * s + height / 2)

    def inverse(x: Double, y: Double): (Double, Double) =
      val (qx, qy) = ((x - width / 2) / s, (y - height / 2) / s)
      ((cos * qx + sin * qy) * s + width / 2, (-sin * qx + cos * qy) * s + height / 2)

    def covers(x: Double, y: Double): Boolean =
      val (px, py) = inverse(x, y)
      px >= 0 && px <= width && py >= 0 && py <= height

  def warp(x: Double, y: Double, width: Double, height: Double, recipe: EditRecipe): (Double, Double) =
    Warp(width, height, recipe).forward(x, y)

  def unwarp(x: Double, y: Double, width: Double, height: Double, recipe: EditRecipe): (Double, Double) =
    Warp(width, height, recipe).inverse(x, y)

  def outline(width: Double, height: Double, recipe: EditRecipe): List[(Double, Double)] =
    List((0.0, 0.0), (width, 0.0), (width, height), (0.0, height)).map {
      (x, y) =>
        val (wx, wy) = warp(x, y, width, height, recipe)
        (wx / width, wy / height)
    }

  def srgbToLinear(v: Double): Double = if v <= 0.04045 then v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)

  def linearToSrgb(l: Double): Double = if l <= 0.0031308 then 12.92 * l else 1.055 * Math.pow(l, 1 / 2.4) - 0.055

  def whiteBalanceGains(recipe: EditRecipe): (Double, Double, Double) =
    val (t, tint) = (recipe.temperature / 100.0, recipe.tint / 100.0)
    val (r, g, b) = ((1 + 0.28 * t) * (1 + 0.08 * tint), 1 - 0.2 * tint, (1 - 0.28 * t) * (1 + 0.08 * tint))
    val luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b
    (r / luminance, g / luminance, b / luminance)

  private def clamp(v: Double): Double = if v < 0 then 0 else if v > 1 then 1 else v

  def smoothstep(t: Double): Double =
    val x = clamp(t)
    x * x * (3 - 2 * x)

  def tone(value: Double, recipe: EditRecipe): Double =
    val blackPoint = -0.1 * recipe.blacks / 100
    val whitePoint = 1 - 0.15 * recipe.whites / 100
    var v = (value - blackPoint) / (whitePoint - blackPoint)

    val x = clamp(v)
    v += 0.95 * (recipe.shadows / 100.0) * x * (1 - x) * (1 - x)

    if recipe.highlights < 0 then
      val u = Math.max(0, v - 0.45)
      val shoulder = v - u + u / (1 + 1.6 * u)
      v += (shoulder - v) * (-recipe.highlights / 100.0)
    else if recipe.highlights > 0 then v += 0.3 * (recipe.highlights / 100.0) * smoothstep((v - 0.35) / 0.65)

    if recipe.gamma != 0 && v > 0 then v = Math.pow(v, 1 / Math.pow(2, recipe.gamma / 100.0))

    if recipe.contrast != 0 then
      val c = recipe.contrast / 100.0
      val x = clamp(v)
      val s = if c > 0 then 0.5 - 0.5 * Math.cos(Math.PI * x) else Math.acos(1 - 2 * x) / Math.PI
      v = x + 0.85 * Math.abs(c) * (s - x)

    clamp(v)

  final class Curve(points: List[(Double, Double)]):
    private val xs = points.map(_._1).toArray
    private val ys = points.map(_._2).toArray
    private val n = xs.length
    private val tangents: Array[Double] =
      val secants = Array.tabulate(n - 1)(i => (ys(i + 1) - ys(i)) / Math.max(1e-6, xs(i + 1) - xs(i)))
      val m = new Array[Double](n)
      m(0) = secants(0)
      m(n - 1) = secants(n - 2)
      for i <- 1 until n - 1 do m(i) = if secants(i - 1) * secants(i) <= 0 then 0 else (secants(i - 1) + secants(i)) / 2
      for i <- 0 until n - 1 do
        if secants(i) == 0 then
          m(i) = 0
          m(i + 1) = 0
        else
          val (alpha, beta) = (m(i) / secants(i), m(i + 1) / secants(i))
          val s = alpha * alpha + beta * beta
          if s > 9 then
            val t = 3 / Math.sqrt(s)
            m(i) = t * alpha * secants(i)
            m(i + 1) = t * beta * secants(i)
      m

    def apply(x: Double): Double =
      if x <= xs(0) then ys(0)
      else if x >= xs(n - 1) then ys(n - 1)
      else
        var seg = 0
        while seg < n - 2 && x > xs(seg + 1) do seg += 1
        val h = xs(seg + 1) - xs(seg)
        val t = (x - xs(seg)) / h
        val (t2, t3) = (t * t, t * t * t)
        clamp(
          (2 * t3 - 3 * t2 + 1) * ys(seg) + (t3 - 2 * t2 + t) * h * tangents(seg) + (-2 * t3 + 3 * t2) * ys(seg + 1) +
            (t3 - t2) * h * tangents(seg + 1))

  def channelValue(v: Double, channel: Int, recipe: EditRecipe, curve: Option[Curve] = None): Double =
    val (r, g, b) = whiteBalanceGains(recipe)
    val gain = channel match
      case 0 => r
      case 1 => g
      case _ => b
    val toned = tone(linearToSrgb(srgbToLinear(v) * gain * Math.pow(2, recipe.exposure)), recipe)
    curve.getOrElse(Curve(recipe.curve))(toned)

  def tables(recipe: EditRecipe): Array[Array[Float]] =
    val curve = Curve(recipe.curve)
    Array.tabulate(3)(
      channel => Array.tabulate(TABLE_SIZE)(i => channelValue(i / (TABLE_SIZE - 1.0), channel, recipe, Some(curve)).toFloat))

  def lookup(table: Array[Float], v: Double): Double =
    val f = clamp(v) * (TABLE_SIZE - 1)
    val i = f.toInt
    if i >= TABLE_SIZE - 1 then table(TABLE_SIZE - 1) else table(i) + (table(i + 1) - table(i)) * (f - i)

  def saturate(r: Double, g: Double, b: Double, recipe: EditRecipe): (Double, Double, Double) =
    val y = 0.2126 * r + 0.7152 * g + 0.0722 * b
    val chroma = Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b))
    val vib = recipe.vibrance / 100.0
    val k = (1 + recipe.saturation / 100.0) * (1 + vib * (if vib > 0 then 1 - Math.min(1, 1.6 * chroma) else 1))
    (y + (r - y) * k, y + (g - y) * k, y + (b - y) * k)

  def vignetteWeight(x: Int, y: Int, width: Int, height: Int): Double =
    val dx = (x - width / 2.0) / (width / 2.0)
    val dy = (y - height / 2.0) / (height / 2.0)
    smoothstep((Math.sqrt((dx * dx + dy * dy) / 2) - 0.39375) / 0.65625)

  def hash(x: Int, y: Int): Double =
    var h = x * 374761393 + y * 668265263
    h = (h ^ (h >>> 13)) * 1274126177
    Integer.toUnsignedLong(h ^ (h >>> 16)).toDouble / 4294967295.0

  def grainCell(width: Int, height: Int): Double = Math.max(1.0, rawGrainCell(width, height))

  def grainScale(width: Int, height: Int): Double = Math.min(1.0, rawGrainCell(width, height))

  private def rawGrainCell(width: Int, height: Int): Double = 1.75 * Math.max(width, height) / REFERENCE_LONG_EDGE

  def grainNoise(x: Int, y: Int, cell: Double): Double =
    val (gx, gy) = (x / cell, y / cell)
    val (x0, y0) = (Math.floor(gx).toInt, Math.floor(gy).toInt)
    val (fx, fy) = (gx - x0, gy - y0)
    (hash(x0, y0) * (1 - fx) + hash(x0 + 1, y0) * fx) * (1 - fy) +
      (hash(x0, y0 + 1) * (1 - fx) + hash(x0 + 1, y0 + 1) * fx) * fy - 0.5

  def outputSize(editedWidth: Int, editedHeight: Int, longEdge: Option[Int]): (Int, Int) =
    val long = Math.max(editedWidth, editedHeight)
    longEdge.filter(_ < long).fold((editedWidth, editedHeight)) {
      edge =>
        val short = Math.max(1, Math.round(Math.min(editedWidth, editedHeight).toDouble * edge / long).toInt)
        if editedWidth >= editedHeight then (edge, short) else (short, edge)
    }

  final private class Owned(val mat: Mat, ours: Boolean):
    def release(): Unit = if ours then mat.release()

    def map(next: Mat => Mat): Owned =
      val result =
        try next(mat)
        catch
          case NonFatal(e) =>
            release()
            throw e
      if result eq mat then this
      else
        release()
        Owned(result, ours = true)

  def render(original: Array[Byte], recipe: EditRecipe, longEdge: Option[Int]): Mat =
    val orientation = orientationOf(original)
    val jpegUpright = ImageUtil.jpegSize(original).map(uprightSizeOf(_, orientation))
    val reduction = jpegUpright.fold(1)(upright => reductionFor(frameScale(upright, recipe, longEdge)))
    val stored = if reduction > 1 then ImageUtil.decodeReduced(original, reduction) else ImageUtil.decodeUnchanged(original)
    val upright = jpegUpright.getOrElse(uprightSizeOf((stored.width, stored.height), orientation))
    rendered(Owned(stored, ours = true), orientation, upright, recipe, longEdge)

  def render(upright: Mat, recipe: EditRecipe, longEdge: Option[Int]): Mat =
    rendered(Owned(upright, ours = false), 1, (upright.width, upright.height), recipe, longEdge)

  private def orientationOf(data: Array[Byte]): Int =
    try ImageUtil.exifOrientation(data)
    catch case _: ImageProcessingException | _: IOException => 1

  private def uprightSizeOf(size: (Int, Int), orientation: Int): (Int, Int) =
    if orientation >= 5 && orientation <= 8 then size.swap else size

  private def frameScale(upright: (Int, Int), recipe: EditRecipe, longEdge: Option[Int]): Double =
    val (editedWidth, editedHeight) = recipe.editedSize(upright._1, upright._2)
    val (width, height) = outputSize(editedWidth, editedHeight, longEdge)
    val (frameWidth, frameHeight) = frameSize(upright._1, upright._2, recipe)
    val crop = recipe.crop.getOrElse(EditCrop(0, 0, 1, 1))
    Math.min(width / (crop.w * frameWidth), height / (crop.h * frameHeight))

  private def reductionFor(scale: Double): Int = List(8, 4, 2).find(k => scale * k <= 1).getOrElse(1)

  private def rendered(stored: Owned, orientation: Int, upright: (Int, Int), recipe: EditRecipe, longEdge: Option[Int]): Mat =
    val refusal =
      if !Set(CvType.CV_8U, CvType.CV_16U).contains(stored.mat.depth()) then
        Some(s"An image of depth ${stored.mat.depth()} cannot be edited")
      else if !Set(1, 3, 4).contains(stored.mat.channels()) then
        Some(s"An image of ${stored.mat.channels()} channels cannot be edited")
      else None
    refusal.foreach {
      why =>
        stored.release()
        throw ImageException(why)
    }

    val (editedWidth, editedHeight) = recipe.editedSize(upright._1, upright._2)
    val (width, height) = outputSize(editedWidth, editedHeight, longEdge)
    val frame = stored.map(turned(_, frameOrientation(orientation, recipe)))
    val crop = recipe.crop.getOrElse(EditCrop(0, 0, 1, 1))
    val shrink = Math.min(width / (crop.w * frame.mat.width), height / (crop.h * frame.mat.height))
    val source = frame.map(shrunk(_, shrink))
    val (frameWidth, frameHeight) = frameSize(upright._1, upright._2, recipe)

    val maxValue = if source.mat.depth() == CvType.CV_16U then 65535.0 else 255.0
    val colors =
      try warped(source.mat, frameWidth, frameHeight, recipe, width, height)
      finally source.release()
    val image =
      try floatBgra(colors, 1 / maxValue)
      finally colors.release()
    try
      val warp = Warp(frameWidth, frameHeight, recipe)
      val (scaleX, scaleY) = (width / (crop.w * frameWidth), height / (crop.h * frameHeight))
      def covered(i: Int, j: Int): Boolean =
        !warp.moves || warp.covers(crop.x * frameWidth + (i + 0.5) / scaleX, crop.y * frameHeight + (j + 0.5) / scaleY)
      val luminance = toned(image, recipe, covered)
      try finished(image, luminance, recipe)
      finally luminance.release()
    finally image.release()

  private def frameOrientation(orientation: Int, recipe: EditRecipe): Int =
    val probe = new Mat(2, 3, CvType.CV_8UC1)
    probe.put(0, 0, Array[Byte](1, 2, 3, 4, 5, 6))
    def valuesOf(image: Mat): (Int, Int, Seq[Byte]) =
      val bytes = new Array[Byte](6)
      image.get(0, 0, bytes)
      (image.width, image.height, bytes.toSeq)
    val upright = ImageUtil.orient(probe, orientation)
    val frame = new Mat()
    try
      recipe.rotate match
        case 90 => Core.rotate(upright, frame, Core.ROTATE_90_CLOCKWISE)
        case 180 => Core.rotate(upright, frame, Core.ROTATE_180)
        case 270 => Core.rotate(upright, frame, Core.ROTATE_90_COUNTERCLOCKWISE)
        case _ => upright.copyTo(frame)
      (recipe.flipH, recipe.flipV) match
        case (true, true) => Core.flip(frame, frame, -1)
        case (true, false) => Core.flip(frame, frame, 1)
        case (false, true) => Core.flip(frame, frame, 0)
        case _ =>
      val wanted = valuesOf(frame)
      (1 to 8).find {
        code =>
          val candidate = ImageUtil.orient(probe, code)
          try valuesOf(candidate) == wanted
          finally candidate.release()
      }.get
    finally List(probe, upright, frame).foreach(_.release())

  private def turned(image: Mat, code: Int): Mat = if code == 1 then image else ImageUtil.orient(image, code)

  private def shrunk(image: Mat, scale: Double): Mat =
    // `warpAffine` samples bilinearly, which skips source pixels when it shrinks an image to less than half.
    if scale >= 0.5 then image
    else
      val factor = 2 * scale
      val result = new Mat()
      filled(result) {
        val size = new Size(
          Math.max(1, Math.round(image.width * factor)).toDouble,
          Math.max(1, Math.round(image.height * factor)).toDouble)
        // OpenCV rounds the averages of an 8-bit image to 8 bits, losing their fractions.
        if image.depth() == CvType.CV_8U then
          image.convertTo(result, CvType.CV_16U, 257)
          Imgproc.resize(result, result, size, 0, 0, Imgproc.INTER_AREA)
        else Imgproc.resize(image, result, size, 0, 0, Imgproc.INTER_AREA)
      }

  private def floatBgra(image: Mat, scale: Double): Mat =
    val bgra = new Mat()
    filled(bgra) {
      image.channels() match
        case 4 => image.copyTo(bgra)
        case 3 => Imgproc.cvtColor(image, bgra, Imgproc.COLOR_BGR2BGRA)
        case _ => Imgproc.cvtColor(image, bgra, Imgproc.COLOR_GRAY2BGRA)
      bgra.convertTo(bgra, CvType.CV_32F, scale)
    }

  private def filled(image: Mat)(fill: => Unit): Mat =
    try
      fill
      image
    catch
      case NonFatal(e) =>
        image.release()
        throw e

  private type Matrix = Array[Double]

  private def times(m: Matrix, n: Matrix): Matrix =
    Array.tabulate(9)(k => (0 until 3).map(j => m(k / 3 * 3 + j) * n(j * 3 + k % 3)).sum)

  private def translation(x: Double, y: Double): Matrix = Array(1, 0, x, 0, 1, y, 0, 0, 1)
  private def scaling(x: Double, y: Double): Matrix = Array(x, 0, 0, 0, y, 0, 0, 0, 1)

  private def warped(source: Mat, frameWidth: Double, frameHeight: Double, recipe: EditRecipe, width: Int, height: Int): Mat =
    val crop = recipe.crop.getOrElse(EditCrop(0, 0, 1, 1))
    val (scaleX, scaleY) = (width / (crop.w * frameWidth), height / (crop.h * frameHeight))
    val theta = Math.toRadians(recipe.straighten)
    val (cos, sin) = (Math.cos(theta), Math.sin(theta))
    // OpenCV puts a pixel's center at 0, the rest of this math at 0.5, hence the half-pixel shifts at both ends.
    val transform = List(
      translation(-0.5, -0.5),
      scaling(scaleX, scaleY),
      translation(-crop.x * frameWidth, -crop.y * frameHeight),
      translation(frameWidth / 2, frameHeight / 2),
      Array(cos, -sin, 0, sin, cos, 0, 0, 0, 1),
      translation(-frameWidth / 2, -frameHeight / 2),
      scaling(frameWidth / source.width, frameHeight / source.height),
      translation(0.5, 0.5)
    ).reduce(times)

    val output = new Mat()
    filled(output) {
      val matrix = new Mat(2, 3, CvType.CV_64F)
      try
        matrix.put(0, 0, transform.take(6)*)
        Imgproc.warpAffine(source, output, matrix, new Size(width, height), Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
      finally matrix.release()
    }

  private def toned(image: Mat, recipe: EditRecipe, covered: (Int, Int) => Boolean): Mat =
    val Array(red, green, blue) = tables(recipe)
    val (width, height) = (image.width, image.height)
    val saturates = recipe.saturation != 0 || recipe.vibrance != 0
    val luminance = new Mat(height, width, CvType.CV_32FC1)
    filled(luminance) {
      val row = new Array[Float](width * 4)
      val luminanceRow = new Array[Float](width)
      for j <- 0 until height do
        image.get(j, 0, row)
        for i <- 0 until width do
          val p = i * 4
          val (r0, g0, b0) = (lookup(red, row(p + 2)), lookup(green, row(p + 1)), lookup(blue, row(p)))
          val (r, g, b) = if saturates then saturate(r0, g0, b0, recipe) else (r0, g0, b0)
          row(p) = b.toFloat
          row(p + 1) = g.toFloat
          row(p + 2) = r.toFloat
          if !covered(i, j) then row(p + 3) = 0
          luminanceRow(i) = (0.2126 * r + 0.7152 * g + 0.0722 * b).toFloat
        image.put(j, 0, row)
        luminance.put(j, 0, luminanceRow)
    }

  private def blurred(luminance: Mat, sigma: Option[Double]): Option[Mat] =
    sigma.map {
      s =>
        val blur = new Mat()
        Imgproc.GaussianBlur(luminance, blur, new Size(0, 0), s)
        blur
    }

  private def finished(image: Mat, luminance: Mat, recipe: EditRecipe): Mat =
    val (width, height) = (image.width, image.height)
    val long = Math.max(width, height)
    val clarity = recipe.clarity / 100.0 * 1.4
    val sharpen = recipe.sharpen / 100.0 * 2.2
    val vignette = recipe.vignette / 100.0
    val grain = recipe.grain / 100.0 * 0.22 * grainScale(width, height)
    val cell = grainCell(width, height)

    val clarityBlur = blurred(luminance, Option.when(clarity != 0)(0.015 * Math.min(width, height)))
    try
      val sharpenBlur = blurred(luminance, Option.when(sharpen != 0)(Math.max(0.4, 0.8 * long / REFERENCE_LONG_EDGE)))
      try
        val output = new Mat(height, width, CvType.CV_8UC4)
        filled(output) {
          val row = new Array[Float](width * 4)
          val lRow = new Array[Float](width)
          val clarityRow = new Array[Float](width)
          val sharpenRow = new Array[Float](width)
          val out = new Array[Byte](width * 4)
          def byte(v: Double): Byte = Math.round(clamp(v) * 255).toByte

          for j <- 0 until height do
            image.get(j, 0, row)
            luminance.get(j, 0, lRow)
            clarityBlur.foreach(_.get(j, 0, clarityRow))
            sharpenBlur.foreach(_.get(j, 0, sharpenRow))
            for i <- 0 until width do
              val p = i * 4
              val l = lRow(i).toDouble
              var (b, g, r) = (row(p).toDouble, row(p + 1).toDouble, row(p + 2).toDouble)

              var delta = 0.0
              if clarity != 0 then
                val m = 2 * l - 1
                delta += (l - clarityRow(i)) * clarity * (1 - 0.7 * m * m)
              if sharpen != 0 then delta += (l - sharpenRow(i)) * sharpen
              r += delta
              g += delta
              b += delta

              if vignette != 0 then
                val f = vignette * vignetteWeight(i, j, width, height)
                if vignette < 0 then
                  r *= 1 + f
                  g *= 1 + f
                  b *= 1 + f
                else
                  r += (1 - r) * f
                  g += (1 - g) * f
                  b += (1 - b) * f

              if grain != 0 then
                val d = grainNoise(i, j, cell) * grain * (1 - 0.5 * Math.abs(2 * l - 1))
                r += d
                g += d
                b += d

              out(p) = byte(b)
              out(p + 1) = byte(g)
              out(p + 2) = byte(r)
              out(p + 3) = byte(row(p + 3))
            output.put(j, 0, out)
        }
      finally sharpenBlur.foreach(_.release())
    finally clarityBlur.foreach(_.release())

  private def levelOf(leans: Seq[(Double, Double)]): Option[Double] =
    val total = leans.map(_._2).sum
    if total < STRAIGHTEN_MIN_TOTAL * STRAIGHTEN_LONG_EDGE then None
    else
      val bins = Math.round(2 * STRAIGHTEN_BAND / STRAIGHTEN_BIN).toInt + 1
      val histogram = new Array[Double](bins)
      leans.foreach((lean, weight) => histogram(Math.round((lean + STRAIGHTEN_BAND) / STRAIGHTEN_BIN).toInt) += weight)
      val smoothed =
        histogram.indices.map(i => (histogram(Math.max(0, i - 1)) + 2 * histogram(i) + histogram(Math.min(bins - 1, i + 1))) / 4)
      val peak = smoothed.indices.maxBy(smoothed) * STRAIGHTEN_BIN - STRAIGHTEN_BAND
      val near = leans.filter((lean, _) => Math.abs(lean - peak) <= STRAIGHTEN_PEAK_WINDOW)
      val nearWeight = near.map(_._2).sum
      if nearWeight < STRAIGHTEN_CONSENSUS * total then None
      else
        val lean = near.map((l, w) => l * w).sum / nearWeight
        Some(Math.round(-lean * 10) / 10.0 + 0.0)

  def autoStraightenAngle(original: Array[Byte], recipe: EditRecipe): Option[Double] =
    val orientation = orientationOf(original)
    val reduction = ImageUtil.jpegSize(original).fold(1) {
      (width, height) => List(8, 4, 2).find(k => Math.max(width, height) / k >= STRAIGHTEN_LONG_EDGE).getOrElse(1)
    }
    val stored = if reduction > 1 then ImageUtil.decodeReduced(original, reduction) else ImageUtil.decodeUnchanged(original)
    val frame = Owned(stored, ours = true)
      .map(turned(_, frameOrientation(orientation, recipe)))
      .map {
        image =>
          val scale = STRAIGHTEN_LONG_EDGE.toDouble / Math.max(image.width, image.height)
          val small = new Mat()
          filled(small) {
            Imgproc.resize(image, small, new Size(), scale, scale, if scale < 1 then Imgproc.INTER_AREA else Imgproc.INTER_LINEAR)
          }
      }
    val gray = new Mat()
    val edges = new Mat()
    val lines = new Mat()
    try
      frame.mat.channels() match
        case 4 => Imgproc.cvtColor(frame.mat, gray, Imgproc.COLOR_BGRA2GRAY)
        case 3 => Imgproc.cvtColor(frame.mat, gray, Imgproc.COLOR_BGR2GRAY)
        case _ => frame.mat.copyTo(gray)
      if gray.depth() == CvType.CV_16U then gray.convertTo(gray, CvType.CV_8U, 1.0 / 257)
      Imgproc.GaussianBlur(gray, gray, new Size(3, 3), 0)
      Imgproc.Canny(gray, edges, 50, 150)
      val minLength = STRAIGHTEN_MIN_LINE * STRAIGHTEN_LONG_EDGE
      Imgproc.HoughLinesP(edges, lines, 1, Math.PI / 720, 60, minLength, 6)

      val leans = (0 until lines.rows).flatMap {
        k =>
          val Array(x1, y1, x2, y2) = lines.get(k, 0)
          val length = Math.hypot(x2 - x1, y2 - y1)
          val angle = Math.toDegrees(Math.atan2(y2 - y1, x2 - x1))
          val lean = ((angle + 45) % 90 + 90) % 90 - 45
          val plumb = Math.abs(Math.abs(((angle % 180) + 180) % 180) - 90) < 45
          val weight = if plumb then length * STRAIGHTEN_VERTICAL_WEIGHT else length
          Option.when(length > minLength && Math.abs(lean) <= STRAIGHTEN_BAND)((lean, weight))
      }
      levelOf(leans)
    finally
      frame.release()
      List(gray, edges, lines).foreach(_.release())
