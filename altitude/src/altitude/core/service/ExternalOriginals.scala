package altitude.core.service

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.Try

import altitude.core.Altitude
import altitude.core.FileChangedException
import altitude.core.dao.ExternalFileDao
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFolder
import altitude.core.models.ImportOrigin
import altitude.core.service.filestore.LocalOriginal
import altitude.core.service.filestore.OpenOriginal
import altitude.core.service.scan.DirectoryCalls
import altitude.core.service.scan.DirectoryWalk
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.RealPaths
import altitude.core.transactions.TransactionManager
import altitude.core.util.Util

object ExternalOriginals:
  private val logger: Logger = LoggerFactory.getLogger(classOf[ExternalOriginals])

  private val MOST_HANGING = 8

  def toImport(externalFolder: ExternalFolder, file: Found, described: AssetWithData, importFileId: String): AssetWithData =
    described.copy(
      asset = described.asset.keyedByContent,
      origin = Some(ImportOrigin(importFileId, file.folders, sourceOf(externalFolder, file, described.path))))

  def sourceOf(externalFolder: ExternalFolder, file: Found, path: Path): ImportOrigin.Source.External =
    new ImportOrigin.Source.External(
      externalFolder.persistedId,
      externalFolder.path,
      file.relPath,
      path,
      file.sizeBytes,
      file.modifiedAt)

  def fileAt(directory: String, relPath: String): Option[Path] =
    try
      val root = Path.of(directory).toRealPath()
      val file = root.resolve(relPath)
      Option.when(DirectoryWalk.isWithin(root, file) && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))(file)
    catch
      case unreadable @ (_: IOException | _: InvalidPathException) =>
        logger.debug(s"No file to read in an External folder's directory: ${Util.printable(unreadable)}")
        None

  def contentAt(directory: String, file: ExternalFile): Option[String] =
    fileAt(directory, file.relPath)
      .filter(DirectoryWalk.isAs(_, file))
      .flatMap(_ => file.content)

class ExternalOriginals(app: Altitude, open: Path => FileChannel, isThere: Path => Boolean):
  import ExternalOriginals.fileAt
  import ExternalOriginals.logger

  private val txManager: TransactionManager = app.txManager
  private val fileDao: ExternalFileDao = app.DAO.externalFile
  private val looks = DirectoryCalls[Boolean]("external-directories", RealPaths.LIMIT)
  private val opens = DirectoryCalls[Boolean]("external-originals", RealPaths.LIMIT)

  def describe(externalFolder: ExternalFolder, file: Found): AssetWithData =
    val path = fileAt(externalFolder.path, file.relPath).getOrElse(throw NoSuchFileException(file.relPath))
    app.service.intake.fileToAsset(path.getFileName.toString, path)

  export ExternalOriginals.toImport

  def requireAsRead(file: ImportOrigin.Source.External): Unit =
    if !DirectoryWalk.isUnchanged(file.path, file.sizeBytes, file.modifiedAt) then throw FileChangedException()

  def linkOriginal(file: ImportOrigin.Source.External, asset: Asset): Unit =
    requireRemembered(txManager.withTransaction {
      fileDao.setIndexed(
        file.externalFolderId,
        file.relPath,
        file.sizeBytes,
        file.modifiedAt.toMillis,
        asset.checksum,
        asset.persistedId)
    })

  def linkReturned(file: ImportOrigin.Source.External, asset: Asset, newContent: Option[String]): Unit =
    requireRemembered(txManager.withTransaction {
      fileDao.setReturned(
        file.externalFolderId,
        file.relPath,
        file.sizeBytes,
        file.modifiedAt.toMillis,
        asset.checksum,
        newContent,
        asset.persistedId,
        Util.utcNow)
    })

  def setRefreshed(file: ImportOrigin.Source.External, fresh: Asset): Unit =
    requireRemembered(txManager.withTransaction {
      fileDao.setRefreshed(
        file.externalFolderId,
        file.relPath,
        file.sizeBytes,
        file.modifiedAt.toMillis,
        fresh.checksum,
        fresh.persistedId)
    })

  private def requireRemembered(rows: Int): Unit = if rows == 0 then throw FileChangedException()

  def contentOf(assetId: String): Option[String] =
    rememberedOf(assetId).flatMap(ExternalOriginals.contentAt(_, _))

  private def rememberedOf(assetId: String): Option[(String, ExternalFile)] =
    txManager.asReadOnly {
      fileDao.ofAsset(assetId).flatMap(file => app.DAO.externalFolder.find(file.externalFolderId).map(_.path -> file))
    }

  def openOriginal(assetId: String): Option[OpenOriginal] = rememberedOf(assetId).flatMap(opened)

  private def opened(directory: String, remembered: ExternalFile): Option[OpenOriginal] =
    fileAt(directory, remembered.relPath).flatMap {
      file =>
        openedAt(file).filter {
          original =>
            // NOFOLLOW_LINKS guards the last path element alone, so a directory above may have become a link before the open
            val isStillThere = fileAt(directory, remembered.relPath).contains(file)
            if !isStillThere then original.close()
            isStillThere
        }
    }

  private def openedAt(file: Path): Option[OpenOriginal] =
    try Some(LocalOriginal(open(file)))
    catch
      case _: NoSuchFileException => None
      case unreadable: IOException =>
        logger.warn(s"An original cannot be read: ${Util.printable(unreadable)}")
        None

  def hasOriginal(assetId: String): Boolean =
    rememberedOf(assetId).exists {
      (path, remembered) =>
        val directory = Path.of(path)
        looks.to(directory)(_ => isThere(directory)).result.contains(true) && isOpened(directory, remembered)
    }

  private def isOpened(directory: Path, remembered: ExternalFile): Boolean =
    Try(directory.resolve(remembered.relPath)).toOption.exists {
      file =>
        // Opening a file on a network mount whose server is gone can block its thread for good
        val hanging = opens.hanging.filter(_.startsWith(directory))
        if hanging.size >= ExternalOriginals.MOST_HANGING || hanging.exists(_.getParent == file.getParent) then false
        else
          opens
            .to(file)(
              _ =>
                opened(directory.toString, remembered).exists {
                  original =>
                    original.close()
                    true
                })
            .result
            .contains(true)
    }
