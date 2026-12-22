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
import altitude.core.service.scan.DirectoryCalls
import altitude.core.service.scan.DirectoryWalk
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.RealPaths
import altitude.core.transactions.TransactionManager
import altitude.core.util.Util

object ExternalOriginals:
  /** How many files of an External folder may hang as they are opened, each on a thread, before no other is ([[hasOriginal]]) */
  private val MOST_HANGING = 8

  /**
   * A described file as the import pipeline takes it, to be settled as the Import file `importFileId`. The pipeline reads it
   * where it is too.
   */
  def toImport(externalFolder: ExternalFolder, file: Found, described: AssetWithData, importFileId: String): AssetWithData =
    described.copy(origin = Some(ImportOrigin(importFileId, file.folders, sourceOf(externalFolder, file, described.path))))

  /**
   * The file as the pipeline and the refresh queue know it: as it was found, in the directory that the External folder had then.
   * `path` is where it was read, which is to be found unchanged later ([[ExternalOriginals.requireAsRead]]). That is another
   * place than the walk found it in where a link above it has been led elsewhere meanwhile.
   */
  def sourceOf(externalFolder: ExternalFolder, file: Found, path: Path): ImportOrigin.Source.External =
    new ImportOrigin.Source.External(
      externalFolder.persistedId,
      externalFolder.path,
      file.relPath,
      path,
      file.sizeBytes,
      file.modifiedAt)

/**
 * The files of External folders' directories as the originals of assets: described as one for an import, remembered as one by the
 * completion of an import or of a refresh, and found, opened and told by their content for whatever reads an asset's original.
 * They are only ever read. `open` opens one, and `isThere` says whether a directory is there, which is asked within a time limit.
 */
class ExternalOriginals(app: Altitude, open: Path => FileChannel, isThere: Path => Boolean):
  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager
  private val fileDao: ExternalFileDao = app.DAO.externalFile
  // Whether a directory is there, and whether a file of one can be opened
  private val looks = DirectoryCalls[Boolean]("external-directories", RealPaths.LIMIT)
  private val opens = DirectoryCalls[Boolean]("external-originals", RealPaths.LIMIT)

  /**
   * A file the walk of the directory found, described where it is as an asset of the context account, the External folder's
   * owner: its checksum, type and size. Nothing is copied. It is read by the path it is remembered under, which its original is
   * served by later ([[fileAt]]). One with no file there is a `NoSuchFileException`: it is gone, or its name on the disk is no
   * text, so that the path as written finds nothing.
   */
  def describe(externalFolder: ExternalFolder, file: Found): AssetWithData =
    val path = fileAt(externalFolder.path, file.relPath).getOrElse(throw NoSuchFileException(file.relPath))
    app.service.library.fileToAsset(path.getFileName.toString, path)

  export ExternalOriginals.toImport

  /**
   * Fails with a `FileChangedException` unless the file is still of the size and the modified time it was found with, and so what
   * has been read of it since is of one content. It asks the disk, and so is called in no transaction.
   */
  def requireAsRead(file: ImportOrigin.Source.External): Unit =
    if !DirectoryWalk.isUnchanged(file.path, file.sizeBytes, file.modifiedAt) then throw FileChangedException()

  /**
   * Remembers the file as the original of the asset its import has made, in the transaction that completes the import. One that
   * the memory no longer has as it was read is a `FileChangedException`: a scan found it changed meanwhile, or gone, or it is
   * another asset's original.
   */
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

  /**
   * Remembers the file as the original of a Recoverable asset that has come back with it, in the transaction of its return
   * (`ExternalReturns`): as an import's is remembered ([[linkOriginal]]) where it has the content that the asset was made from,
   * and with the `newContent` that it has instead, as the same picture, as an original that was rewritten so: the scans then have
   * the asset refreshed from it. A `FileChangedException` as in [[linkOriginal]].
   */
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

  /**
   * Marks the original of an asset, which changed, as one whose refresh begins to write, in a transaction of its own. From then
   * on a scan has the asset refreshed whatever the file has, until [[setRefreshed]]. A `FileChangedException` where the file is
   * not remembered as it was read for the refresh (`fresh` is the asset as it was read), or is another asset's by now.
   */
  def refreshBegins(file: ImportOrigin.Source.External, fresh: Asset): Unit =
    requireRemembered(txManager.withTransaction {
      fileDao.refreshBegins(
        file.externalFolderId,
        file.relPath,
        file.sizeBytes,
        file.modifiedAt.toMillis,
        fresh.checksum,
        fresh.persistedId,
        Util.utcNow)
    })

  /**
   * Remembers the file as the original of the asset as that was refreshed from it, in the transaction that completes the refresh.
   * A `FileChangedException` as in [[refreshBegins]].
   */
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

  /**
   * The file that is an External asset's original, or none while there is none: the one the External folder remembers, below its
   * directory as that is now ([[fileAt]]). An asset's ID finds it, so nothing of a request is ever in the path. Whatever reads it
   * asks for it opened ([[openOriginal]]).
   */
  def originalOf(assetId: String): Option[Path] =
    rememberedOf(assetId).flatMap((directory, file) => fileAt(directory, file.relPath))

  /**
   * The checksum of what an External asset's original has, as far as a scan has read it: none where the file is not there, or is
   * not of the size and the modified time it was read with, or was found changed and not read yet. Before the asset is refreshed
   * it is not that of the asset. Ask it once the file is open or read, so that what was read is of that content.
   */
  def contentOf(assetId: String): Option[String] =
    rememberedOf(assetId).flatMap {
      (directory, file) =>
        fileAt(directory, file.relPath)
          .filter(DirectoryWalk.isAs(_, file))
          .flatMap(_ => file.content)
    }

  /**
   * Whether `key` is of the content that an External asset was made from (`Asset.contentKey`), and the Preview that the store has
   * is of that content too: it may be another's while a refresh of the asset writes ([[refreshBegins]]).
   */
  def isPreviewOf(assetId: String, key: String): Boolean =
    rememberedOf(assetId).exists((_, file) => file.refreshBeganAt.isEmpty && file.checksum.exists(Asset.contentKeyOf(_) == key))

  // Its External folder's directory, and the file as it is remembered; none where the External folder was removed, though the
  // asset is not purged yet. The disk is asked once this read has ended
  private def rememberedOf(assetId: String): Option[(String, ExternalFile)] =
    txManager.asReadOnly {
      fileDao.ofAsset(assetId).flatMap(file => app.DAO.externalFolder.find(file.externalFolderId).map(_.path -> file))
    }

  /**
   * An External asset's original opened to read, for the caller to close, or none when there is none that the server may read.
   *
   * What is opened is the file that was found, though the directory may change meanwhile. A symbolic link put in the file's own
   * place is not followed. One put in the place of a directory above it is, so the file is looked for again once it is open, and
   * what was opened is read only if it is still found where it was. What is left is a directory that is swapped for a link after
   * the first look and swapped back before the second.
   */
  def openOriginal(assetId: String): Option[FileChannel] = rememberedOf(assetId).flatMap(opened)

  // It asks the disk alone, so it can be asked on a thread that knows no Library
  private def opened(directory: String, remembered: ExternalFile): Option[FileChannel] =
    fileAt(directory, remembered.relPath).flatMap {
      file =>
        AssetService.opened(open(file)).filter {
          channel =>
            val isStillThere = fileAt(directory, remembered.relPath).contains(file)
            if !isStillThere then channel.close()
            isStillThere
        }
    }

  /**
   * Whether an External asset has an original that the server may read at this moment, for who is to say so before anything asks
   * for it. The disk is asked, and not what the scans know, so a drive that was mounted again a moment ago is there.
   *
   * Its directory may be on a mount whose server is gone, or have one below it. So the directory is asked first and then the
   * file, each within the limit of [[DirectoryCalls]], and what does not answer soon is no original to read. A file that hangs
   * holds a thread. So none is asked while another of its own directory hangs, which is on the same mount, nor once
   * `MOST_HANGING` of the External folder do.
   */
  def hasOriginal(assetId: String): Boolean =
    rememberedOf(assetId).exists {
      (path, remembered) =>
        val directory = Path.of(path)
        looks.to(directory)(_ => isThere(directory)).result.contains(true) && isOpened(directory, remembered)
    }

  private def isOpened(directory: Path, remembered: ExternalFile): Boolean =
    // None for a name that is no path here, which `fileAt` would not find either
    Try(directory.resolve(remembered.relPath)).toOption.exists {
      file =>
        val hanging = opens.hanging.filter(_.startsWith(directory))
        if hanging.size >= ExternalOriginals.MOST_HANGING || hanging.exists(_.getParent == file.getParent) then false
        else
          opens
            .to(file)(
              _ =>
                opened(directory.toString, remembered).exists {
                  channel =>
                    channel.close()
                    true
                })
            .result
            .contains(true)
    }

  /**
   * The file at the path below the directory, or none when there is none there. It is a regular file under the directory's real
   * path, reached by no symbolic link, as a walk finds one: a link put in its place, or in that of a directory on the way, leads
   * nowhere.
   */
  private def fileAt(directory: String, relPath: String): Option[Path] =
    try
      val root = Path.of(directory).toRealPath()
      val file = root.resolve(relPath)
      Option.when(DirectoryWalk.isWithin(root, file) && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))(file)
    catch
      case unreadable @ (_: IOException | _: InvalidPathException) =>
        logger.debug(s"No file to read in an External folder's directory: ${Util.printable(unreadable)}")
        None
