package altitude.core.models

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

import altitude.core.UnreadableFileException

/**
 * An asset and its file on disk as it moves through the import pipeline: a staged file until the file store renames it into place
 * and the stored file after, or a file of an External folder, where it is all along. A video never sits in the heap; `bytes`
 * reads the whole file, for image-only consumers. `origin` is the Import file to settle, none for a file imported outside an
 * Import. `refresh` is there where the asset is one that the Library has already, whose original was rewritten.
 */
case class AssetWithData(
    asset: Asset,
    path: Path,
    detectedFaces: Option[DetectedFaces] = None,
    origin: Option[ImportOrigin] = None,
    refresh: Option[AssetRefresh] = None):
  /** The file of an External folder that it is, if it is one */
  def external: Option[ImportOrigin.Source.External] = refresh.map(_.file).orElse(origin.flatMap(_.external))

  /** Fails with an `UnreadableFileException`, which tells a read that failed from a content that makes no sense */
  def bytes: Array[Byte] =
    try Files.readAllBytes(path)
    catch case failure: IOException => throw UnreadableFileException(failure)

  /**
   * The file as the pipeline's own, to move into the store or to delete: none for one of an External folder, which is only ever
   * read. Whatever writes, moves or deletes the file asks this and not [[path]].
   */
  def ownFile: Option[Path] = Option.when(external.isEmpty)(path)

  override def toString: String =
    s"Asset with data: [${asset.id}] at [$path]"
