package altitude.core.models

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

import altitude.core.UnreadableFileException
import altitude.core.util.RawFile

case class AssetWithData(
    asset: Asset,
    path: Path,
    detectedFaces: Option[DetectedFaces] = None,
    origin: Option[ImportOrigin] = None,
    refresh: Option[AssetRefresh] = None):
  def external: Option[ImportOrigin.Source.External] = refresh.flatMap(_.external).orElse(origin.flatMap(_.external))

  def bytes: Array[Byte] =
    val content =
      try Files.readAllBytes(path)
      catch case failure: IOException => throw UnreadableFileException(failure)
    if asset.isRaw then RawFile.cameraPicture(content) else content

  def ownFile: Option[Path] = Option.when(external.isEmpty)(path)

  override def toString: String =
    s"Asset with data: [${asset.id}] at [$path]"
