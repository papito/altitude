package altitude.core.service.backup

import com.typesafe.config.Config
import java.io.InputStream
import java.io.IOException
import java.io.OutputStream
import java.io.UncheckedIOException
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.FileSystems
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.ProviderNotFoundException
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import java.sql.Connection
import java.sql.SQLException
import java.util.zip.ZipInputStream
import org.apache.commons.io.FileUtils
import org.apache.commons.io.input.TeeInputStream
import org.postgresql.PGConnection
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.collection.mutable
import scala.concurrent.duration.Deadline
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters._
import scala.util.Try
import scala.util.Using
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.BackupException
import altitude.core.Const
import altitude.core.models.AssetImage
import altitude.core.models.AssetType
import altitude.core.models.BackupFormat
import altitude.core.service.filestore.FileStoreService
import altitude.core.service.migration.MigrationService
import altitude.core.transactions.TransactionManager
import altitude.core.transactions.TransactionManager.execute
import altitude.core.transactions.TransactionManager.rowsOf
import altitude.core.util.RelPath
import altitude.core.util.Sha256
import altitude.core.util.Util

object ServerRestore:
  val RESTORE = "--restore"
  val SKIP_DAMAGED = "--skip-damaged"

  val UNFINISHED = ".restoring"

  val LOCK: String = s"$UNFINISHED.lock"

  val LEFT_OUT = "server-restore-left-out.txt"

  val UNREADABLE_IN_A_ROW = 50

  private val READ_AGAIN_AFTER: FiniteDuration = 5.seconds

  private val REPORT_EVERY: FiniteDuration = 30.seconds

  private val BACKUPS_NAMED = 10
  private val DAMAGED_NAMED = 5

  private val MADE_LAST =
    """SELECT format('ALTER TABLE %s DROP CONSTRAINT %I', conrelid::regclass, conname),
              format('ALTER TABLE %s ADD CONSTRAINT %I %s', conrelid::regclass, conname, pg_get_constraintdef(oid))
         FROM pg_constraint
        WHERE contype = 'f' AND conparentid = 0 AND connamespace = quote_ident(current_schema())::regnamespace
       UNION ALL
       SELECT format('DROP INDEX %s', i.oid::regclass), pg_get_indexdef(i.oid)
         FROM pg_class i JOIN pg_am a ON a.oid = i.relam
        WHERE a.amname = 'hnsw' AND i.relkind = 'i' AND i.relnamespace = quote_ident(current_schema())::regnamespace"""

  private val EMPTY_ALL =
    s"""SELECT 'TRUNCATE ' || string_agg(c.oid::regclass::text, ', ') FROM pg_class c
         WHERE ${MigrationService.IS_OURS} AND c.relkind = 'r'"""

  // A restore runs before the Migration, and `asset_version` came with schema version 8
  private def completeVersions(schemaVersion: Int): String =
    val versions =
      if schemaVersion >= 8 then "asset_version"
      else """(SELECT repository_id, id AS asset_id, 1 AS version, '' AS file_key, media_type, media_subtype, mime_type,
                   filename
              FROM asset
             WHERE external_folder_id IS NULL)"""
    s"""$versions v JOIN asset a ON a.repository_id = v.repository_id AND a.id = v.asset_id
         AND a.is_pipeline_processed = TRUE AND a.is_purged = FALSE"""

  private def filesOfVersions(schemaVersion: Int): String =
    s"""SELECT v.repository_id, v.asset_id, v.file_key, v.media_type, v.media_subtype, v.mime_type
          FROM ${completeVersions(schemaVersion)}"""

  private def namesOfVersions(schemaVersion: Int): String =
    s"""SELECT r.name, v.filename, v.version, v.file_key
          FROM ${completeVersions(schemaVersion)}
          JOIN repository r ON r.id = a.repository_id
         WHERE v.repository_id = ? AND v.asset_id = ?
         ORDER BY v.version DESC"""

  final private case class DatabaseSource(file: Path, sha256: String, firstEntry: String, isJson: Boolean)

  final private class DamagedFile(cause: IOException) extends Exception(cause)

class ServerRestore(loadedConfig: Config, path: Path, skipDamaged: Boolean = false):
  import ServerRestore.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  private val backup = Try(path.toRealPath()).getOrElse(path.toAbsolutePath.normalize)

  private val config = Altitude.withSqliteUrl(loadedConfig)
  private val engine = config.getString(Const.Conf.DB_ENGINE)
  private val isPostgres = engine == Const.DbEngineName.POSTGRES

  private val dataDir = Path.of(Altitude.dataPathOf(config)).toAbsolutePath
  private val store = dataDir.resolve(Const.DataStore.REPOSITORIES)
  private val unfinishedStore = beside(store, UNFINISHED)
  private val lockFile = beside(store, LOCK)
  private val leftOutList = dataDir.resolve(LEFT_OUT)
  private val databaseFile = Altitude.sqliteFileOf(config)
  private val unfinishedDatabase = beside(databaseFile, UNFINISHED)

  private def beside(file: Path, suffix: String): Path = file.resolveSibling(s"${file.getFileName}$suffix")

  def run(): Unit =
    Altitude.requirePostgresPassword(config)
    try
      requireEmptyServer()
      requireBackup()
      logger.info(s"Starting the Server restore of $backup into $dataDir. Checking the Backup")
      Backup.read(backup) {
        contents =>
          val (manifest, database) = checked(contents)
          val (originals, others) = alone {
            requireEmptyServer()
            requireReplaceableStore()
            if isPostgres then trySchema(database)
            onDisk(removeUnfinished())
            requireSpace(manifest, database)
            load(contents, manifest, database)
          }
          val leftOut = originals + others
          logger.info(
            s"The Server restore is complete: ${manifest.files - leftOut} files, and the database as of ${manifest.createdAt}. Start " +
              "Altitude and log in as before. Watch folders are paused until an Admin resumes them, and no backup starts until " +
              "an Admin saves the System Backup settings")
          if manifest.lackedOriginals > 0 then
            logger.warn(
              s"${Util.counted(manifest.lackedOriginals, "original was", "originals were")} missing or damaged on the source server. " +
                "Their Library entries were restored without the files.")
          if leftOut > 0 then
            logger.warn(s"Photos and videos left out because they are missing or damaged in the Backup: $originals. Their assets are in the " +
              s"Libraries, but these files cannot be opened. Other files left out, such as Previews and face images: $others. " +
              s"The full list is in $leftOutList. If you still have any of the photos or videos, read there how to put them back " +
              "before you start Altitude")
      }
    catch
      case e: SQLException => throw BackupException(s"The database could not be used: ${e.getMessage}", Some(e))
      case e: IOException => throw unreadable(e)
      case e: UncheckedIOException => throw unreadable(e.getCause)

  protected def awaitDrive(): Unit = Thread.sleep(READ_AGAIN_AFTER.toMillis)

  private def unreadable(e: IOException) = Backup.failure(s"The Backup $backup could not be read", e)

  private def requireEmptyServer(): Unit = onDisk {
    requireNoDatabase()
    val isElsewhere =
      Files.isSymbolicLink(store) || Files.isDirectory(store) && Files.getFileStore(store) != Files.getFileStore(dataDir)
    if isElsewhere then throw notReplaceable()
    if Files.exists(store) && (!Files.isDirectory(store) || Backup.namesIn(store).nonEmpty) then
      throw notEmpty(
        s"there are files in $store",
        " If these files are from an interrupted restore, move the folder out of the Data directory and retry."
      )
  }

  private def requireReplaceableStore(): Unit =
    if Files.exists(store) then
      // Only a deletion reveals every mount: a bind mount can be on the Data directory's own file system
      try Files.delete(store)
      catch case e: IOException => throw notReplaceable(Some(e))
      onDisk(Files.createDirectory(store)): Unit

  private def notReplaceable(cause: Option[Throwable] = None): BackupException =
    BackupException(
      s"A Server restore has to create the folder $store itself, but cannot replace the one that is there. It may be a link or a " +
        "mount. Remove the link or the mount, and run the command again. The folder can be moved to another disk afterwards.",
      cause
    )

  private def requireNoDatabase(): Unit =
    if isPostgres then txManager.withSnapshot(requireNoTables)
    else
      // Not opened to look for tables, as SQLite creates a file that is missing
      List("", "-wal", "-shm", "-journal").map(beside(databaseFile, _)).find(Files.exists(_)).foreach {
        file => throw notEmpty(s"it has a database, $file")
      }

  private def requireNoTables(conn: Connection): Unit =
    MigrationService.requireSearchPathToSchema(conn)
    MigrationService.tablesIn(conn, engine).foreach(named => throw notEmpty(s"its database has tables ($named)"))

  private def notEmpty(why: String, advice: String = ""): BackupException =
    BackupException(
      s"This server is not empty: $why. A Backup can be restored only into a server that was never started, with a Data " +
        s"directory and a database of its own. Nothing was changed.$advice")

  private def requireBackup(): Unit =
    def refuse(why: String): Nothing = throw BackupException(s"$backup $why.${othersToTry()}")

    def isArchive: Boolean =
      try Using.resource(FileSystems.newFileSystem(backup))(zip => Files.exists(zip.getPath("/", Backup.MANIFEST)))
      catch case _: ProviderNotFoundException | _: IOException => false

    val name = Option(backup.getFileName).fold("")(_.toString)
    if !Files.exists(backup) then
      refuse("does not exist, or its drive is not connected. In Docker, give its path inside the container")
    else if !(if Files.isDirectory(backup) then Backup.isComplete(backup) else isArchive) then
      backupsIn(backup) match
        case Nil if Backup.INCREMENTAL_NAME.matches(name) || Backup.UNFINISHED_ARCHIVE_NAME.matches(name) =>
          refuse("is unfinished: the backup was cut off before it was complete")
        case Nil => refuse(s"is no Backup, or is damaged: it has no ${Backup.MANIFEST} that can be read")
        case backups =>
          throw BackupException(s"Choose one Backup from $backup. Options include ${named(backups)}.")

  private def backupsIn(directory: Path): List[Backup] =
    if Files.isDirectory(directory) then Try(Backup.allIn(directory)).getOrElse(Nil) else Nil

  private def named(backups: List[Backup]): String = firstOf(backups.map(_.path), BACKUPS_NAMED)

  private def firstOf(items: List[Any], atMost: Int): String =
    items.take(atMost).mkString(", ") + (if items.size > atMost then ", …" else "")

  private def othersToTry(mayDo: Backup => Boolean = _ => true): String =
    val others = Option(backup.getParent).toList.flatMap(backupsIn).filter(_.path != backup).filter(mayDo)
    if others.isEmpty then "" else s" Other Backups to try, the latest first: ${named(others)}"

  private def damaged(
      what: String,
      files: List[Backup.StoredFile] = Nil,
      cause: Option[Throwable] = None,
      advice: String = s"The option $SKIP_DAMAGED cannot help with this."): BackupException =
    val shared = files.filter(file => file.storedAt == Backup.storedShared(file.sha256)).map(_.sha256).toSet
    def listsAny(other: Backup): Boolean = other.format == BackupFormat.Incremental && shared.nonEmpty &&
      Try(Backup.read(other.path)(_.files(_.exists(file => shared.contains(file.sha256))))).getOrElse(true)
    BackupException(
      s"The Backup $backup is damaged: $what. The server is still empty. $advice${othersToTry(!listsAny(_))}",
      cause)

  private def checked(contents: Backup.Contents): (Backup.Manifest, DatabaseSource) =
    val manifest =
      try contents.manifest
      catch case NonFatal(e) => throw damaged(s"${Backup.MANIFEST} cannot be read", cause = Some(e))

    if manifest.formatVersion > Backup.FORMAT_VERSION || manifest.schemaVersion > Altitude.SCHEMA_VERSION then
      throw BackupException(
        s"The Backup $backup was made by a newer version of Altitude. Install that version or a later one here, and run the " +
          "command again.")
    val database =
      if manifest.engine == engine then
        val first = if isPostgres then DatabaseCopy.SCHEMA else DatabaseCopy.SQLITE_FILE
        DatabaseSource(contents.database, manifest.databaseSha256, first, isJson = false)
      else
        val sha256 = manifest.jsonCopySha256.getOrElse {
          throw BackupException(
            s"This Backup has no JSON copy, so it requires ${Const.DbEngineName.displayName(manifest.engine)}. Set " +
              s"ALTITUDE_DB_ENGINE or ${Const.Conf.DB_ENGINE} to ${manifest.engine} and retry, or make a new Backup that includes " +
              "a JSON copy of the database.")
        }
        DatabaseSource(contents.jsonCopy, sha256, JsonCopy.schemaEntry(engine), isJson = true)

    for (file, sha256) <- List(database.file -> database.sha256, contents.fileList -> manifest.fileListSha256) do
      def unusable(e: IOException) = damaged(s"${file.getFileName} is missing or cannot be read", cause = Some(e))
      if reading(file, unusable)(Sha256.hex(_)) != sha256 then
        throw damaged(s"${file.getFileName} has changed since the Backup was made")

    val holders = List(backup.resolveSibling(Backup.SHARED), backup.resolve(Const.DataStore.REPOSITORIES))
    if Files.isDirectory(backup) && manifest.files > 0 && !holders.exists(Files.exists(_)) then
      throw BackupException(
        s"""The files of $backup are missing. An Incremental backup needs the folder "${Backup.SHARED}" from the directory it """ +
          s"was made in. Copy that folder to ${backup.getParent} too, and run the command again.")
    (manifest, database)

  private def trySchema(database: DatabaseSource): Unit = txManager.withLoading {
    conn =>
      readingDatabase(database)(createSchema(conn, _))
      conn.rollback()
  }

  private def createSchema(conn: Connection, zip: ZipInputStream): Unit =
    val script = textOf(zip)
    try execute(conn, "CREATE EXTENSION IF NOT EXISTS vector")
    catch
      case e: SQLException =>
        throw BackupException(
          "The pgvector extension cannot be created in this server's database. The server is still empty. Make sure that pgvector " +
            "is installed on the PostgreSQL server, have a superuser run CREATE EXTENSION vector in this database, and run the " +
            s"command again. PostgreSQL says: ${e.getMessage}")
    try execute(conn, script)
    catch
      case e: SQLException =>
        throw BackupException(
          "The tables of the Backup cannot be created in this server's database. The server is still empty. If the database was " +
            s"used before, drop it, create it again, and run the command again. PostgreSQL says: ${e.getMessage}",
          Some(e)
        )

  private def textOf(zip: ZipInputStream): String = String(zip.readAllBytes(), UTF_8)

  private def requireSpace(manifest: Backup.Manifest, database: DatabaseSource): Unit =
    val databaseSize =
      if isPostgres then 0L
      else
        readingDatabase(database) {
          zip =>
            def size: Long = zip.transferTo(OutputStream.nullOutputStream)
            if database.isJson then 2 * Backup.entriesOf(zip).map(_ => size).sum else size
        }
    onDisk(Backup.requireSpace(manifest.bytes + databaseSize, dataDir, "the Data directory", "The Server restore"))

  private def alone[A](work: => A): A =
    onDisk(Files.createDirectories(dataDir))
    Using.resource(onDisk(FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE))) {
      channel =>
        if onDisk(channel.tryLock()) == null then
          throw BackupException(s"Another Server restore into $dataDir is under way. Wait for it to end.")
        try work
        finally Files.deleteIfExists(lockFile): Unit
    }

  private def load(contents: Backup.Contents, manifest: Backup.Manifest, database: DatabaseSource): (Int, Int) =
    var isStorePlaced = false
    def placeStore(): Unit = onDisk {
      Files.deleteIfExists(store)
      Files.move(unfinishedStore, store)
      isStorePlaced = true
      Backup.flushDirectory(dataDir)
    }

    try
      val leftOut = copyFiles(contents, manifest)
      val source =
        if database.isJson then
          s" from its JSON copy, as the Backup was made with ${Const.DbEngineName.displayName(manifest.engine)}"
        else ""
      logger.info(s"Loading the database$source")
      var originals = 0
      def finish(conn: Connection): Unit =
        adapt(conn, manifest, database)
        markWithoutPreview(conn, manifest.schemaVersion, leftOut)
        if leftOut.nonEmpty then originals = listLeftOut(conn, manifest.schemaVersion, leftOut)
      if isPostgres then loadPostgres(database, finish, placeStore) else loadSqlite(database, finish, placeStore)
      (originals, leftOut.size - originals)
    catch
      case e: Throwable =>
        if isStorePlaced && Try(requireNoDatabase()).isFailure then
          val startOver = if isPostgres then "drop the database and create it again" else s"delete $databaseFile"
          val leftOutNote = if Files.exists(leftOutList) then s" The files left out are listed in $leftOutList." else ""
          throw BackupException(
            "The last step of the Server restore failed, but the restore may be complete anyway. Start Altitude. If you can log " +
              s"in as before, it is. If not, stop Altitude, $startOver, move $store out of the Data directory, and run the " +
              s"command again.$leftOutNote",
            Some(e)
          )
        try
          if isStorePlaced then Files.move(store, unfinishedStore)
          removeUnfinished()
        catch
          case NonFatal(e) =>
            logger.warn("The files of the failed Server restore cannot be deleted. The next restore tries again", e)
        throw e

  private def removeUnfinished(): Unit =
    Files.deleteIfExists(leftOutList)
    if Files.exists(unfinishedStore) then FileUtils.deleteDirectory(unfinishedStore.toFile)
    List("", "-journal").foreach(suffix => Files.deleteIfExists(beside(unfinishedDatabase, suffix)))

  private def copyFiles(contents: Backup.Contents, manifest: Backup.Manifest): List[Backup.StoredFile] =
    onDisk(Files.createDirectories(unfinishedStore))
    val damagedFiles = mutable.ListBuffer[Backup.StoredFile]()
    var originals = 0
    var done = 0
    var unreadableInARow = 0
    var nextReport = Deadline.now
    contents.files(_.foreach {
      file =>
        if nextReport.isOverdue() then
          logger.info(s"Files checked: $done of ${manifest.files}. Damaged: ${damagedFiles.size}")
          nextReport = Deadline.now + REPORT_EVERY
        val from = contents.at(file)
        val target = placeOf(file)
        try
          inTwoTries(if skipDamaged || damagedFiles.isEmpty then copy(from, file, target) else check(from, file))
          unreadableInARow = 0
        catch
          case e: DamagedFile =>
            // Fails if the whole Backup is gone, as with its drive: every file would otherwise count as damaged
            contents.manifest: Unit
            unreadableInARow = if e.getCause == null then 0 else unreadableInARow + 1
            if unreadableInARow == UNREADABLE_IN_A_ROW then
              throw BackupException(
                s"$UNREADABLE_IN_A_ROW files of the Backup $backup in a row could not be read, so its drive may be failing. The " +
                  s"server is still empty. Check the drive and its connection, and run the command again.${othersToTry()}",
                Some(e.getCause)
              )
            logger.debug(s"Damaged: ${file.path}, at $from", e)
            onDisk(Files.deleteIfExists(target))
            damagedFiles += file
            if !skipDamaged && damagedFiles.size == 1 then
              logger.warn(
                "A file of the Backup is damaged. Nothing more is copied, but the other files are checked, to count the " +
                  "damaged ones")
        if isOriginal(file) then originals += 1
        done += 1
    })
    if done != manifest.files then throw damaged(s"${Backup.FILE_LIST} lists $done files, not ${manifest.files}")
    val (damagedOriginals, damagedOthers) = damagedFiles.toList.partition(isOriginal)
    if done > 0 && damagedFiles.size == done || originals > 0 && damagedOriginals.size == originals then
      throw damaged("none of its photos and videos is intact", damagedFiles.toList)
    if !skipDamaged && damagedFiles.nonEmpty then throw refusalOf(damagedOriginals, damagedOthers)
    onDisk(Using.resource(Files.walk(unfinishedStore)) {
      _.iterator.asScala.filter(Files.isDirectory(_)).foreach(Backup.flushDirectory)
    })
    damagedFiles.toList

  private def isOriginal(file: Backup.StoredFile): Boolean = file.path.split(RelPath.SEPARATOR) match
    case Array(_, Const.DataStore.FILES, _, _) => true
    case _ => false

  private def placeOf(file: Backup.StoredFile): Path =
    val target = unfinishedStore.resolve(file.path)
    val isInStore = target.startsWith(unfinishedStore) && target != unfinishedStore && target.normalize == target
    val isInBackup = Set(Backup.storedShared(file.sha256), Backup.storedInArchive(file.path)).contains(file.storedAt)
    if !isInStore || !isInBackup || Files.exists(target, NOFOLLOW_LINKS) then
      throw damaged(s"${Backup.FILE_LIST} lists ${file.path} twice, or in a wrong place")
    target

  private def inTwoTries(work: => Unit): Unit =
    try work
    catch
      case e: DamagedFile if e.getCause != null =>
        logger.info(s"A file cannot be read. Reading it again in $READ_AGAIN_AFTER: ${e.getCause}")
        awaitDrive()
        work

  private def copy(from: Path, file: Backup.StoredFile, target: Path): Unit =
    onDisk(Files.createDirectories(target.getParent))
    requireWhole(file, from)(in => onDisk(Backup.writing(target)(out => Sha256.hex(TeeInputStream(in, out)))))
    onDisk(Files.setLastModifiedTime(target, FileTime.from(file.modifiedAt))): Unit

  private def check(from: Path, file: Backup.StoredFile): Unit = requireWhole(file, from)(Sha256.hex(_))

  private def requireWhole(file: Backup.StoredFile, from: Path)(sha256Of: InputStream => String): Unit =
    if reading(from, DamagedFile(_))(sha256Of) != file.sha256 then throw DamagedFile(null)

  private def refusalOf(originals: List[Backup.StoredFile], others: List[Backup.StoredFile]): BackupException =
    val files = originals ++ others
    damaged(
      "some of its files are missing, cannot be read, or have changed since it was made. Photos and videos: " +
        s"${originals.size}. Other files, such as Previews and face images: ${others.size}. The first of them: " +
        firstOf(files.map(_.path), DAMAGED_NAMED),
      files,
      advice = s"Rerun with $SKIP_DAMAGED to restore the remaining files and list what was skipped."
    )

  private def listLeftOut(conn: Connection, schemaVersion: Int, leftOut: List[Backup.StoredFile]): Int =
    val named = Using.resource(conn.prepareStatement(namesOfVersions(schemaVersion))) {
      statement =>
        for
          file <- leftOut.filter(isOriginal)
          parts = file.path.split(RelPath.SEPARATOR)
          assetId = FileStoreService.idIn(parts.last)
          (library, filename) <- {
            statement.setString(1, parts.head)
            statement.setString(2, assetId)
            val versions = Using.resource(statement.executeQuery()) {
              rows =>
                Iterator
                  .continually(rows)
                  .takeWhile(_.next())
                  .map(row => (row.getString(1), row.getString(2), row.getInt(3), row.getString(4)))
                  .toList
            }
            versions.find(version => FileStoreService.fileKeyIn(parts.last).contains(version._4)).map {
              case shown @ (library, filename, version, _) =>
                (library, if shown == versions.head then filename else s"$filename (version $version, not the latest)")
            }
          }
        yield (library, filename, assetId, file)
    }
    val originals = named.sortBy((library, filename, assetId, _) => (library, filename, assetId)).map {
      (library, filename, assetId, file) =>
        s"""$filename, in the Library "$library", asset ID $assetId, at ${Const.DataStore.REPOSITORIES}/${file.path}"""
    }
    val others = leftOut.map(_.path).diff(named.map((_, _, _, file) => file.path)).sorted
    val lines = List(
      s"Files that the Server restore left out because they are missing or damaged in the Backup $backup",
      "",
      "Before starting Altitude, copy any unchanged originals to their listed paths under the Data directory to retain their " +
        "albums and people.",
      "Do not import it instead: it would be refused as a duplicate, and a Watch folder that deletes imported files would delete it.",
      "",
      s"Photos and videos: ${originals.size}",
      "Their assets are in the Libraries, but cannot be opened. Where a version is named, only that version cannot be opened."
    ) ++ originals ++ List(
      "",
      s"Other files, such as Previews and face images: ${others.size}",
      "After it starts, Altitude makes missing Previews again from their originals. Missing face images and Previews of External " +
        "assets stay missing."
    ) ++ others
    onDisk(Backup.writing(leftOutList)(_.write(lines.mkString("", "\n", "\n").getBytes(UTF_8))))
    originals.size

  private def loadSqlite(database: DatabaseSource, finish: Connection => Unit, placeStore: () => Unit): Unit =
    onDisk(Files.createDirectories(databaseFile.getParent))
    if !database.isJson then readingDatabase(database)(zip => onDisk(Backup.writing(unfinishedDatabase)(zip.transferTo(_): Unit)))
    TransactionManager(Altitude.withSqliteFile(config, unfinishedDatabase), None, () => None).withLoading {
      conn =>
        if database.isJson then
          readingDatabase(database) {
            zip =>
              // sqlite-jdbc's `execute` runs only the first statement of a script
              Using.resource(conn.createStatement())(_.executeUpdate(textOf(zip)))
              JsonCopy(conn, engine).load(zip)
          }
          val broken = TransactionManager.brokenReferences(conn)
          if broken.nonEmpty then
            throw damaged(s"${Backup.JSON_COPY} has rows that refer to missing rows: ${broken.mkString(", ")}")
        finish(conn)
    }
    placeStore()
    onDisk {
      Files.move(unfinishedDatabase, databaseFile)
      Backup.flushDirectory(databaseFile.getParent)
    }

  private def loadPostgres(database: DatabaseSource, finish: Connection => Unit, placeStore: () => Unit): Unit =
    txManager.withLoading {
      conn =>
        requireNoTables(conn)
        val remade = readingDatabase(database) {
          zip =>
            createSchema(conn, zip)
            rowsOf(conn, EMPTY_ALL)(_.getString(1)).foreach(execute(conn, _))
            val madeLast = rowsOf(conn, MADE_LAST)(row => (row.getString(1), row.getString(2)))
            madeLast.foreach((drop, _) => execute(conn, drop))

            if database.isJson then JsonCopy(conn, engine).load(zip) else loadCopies(conn, zip)
            madeLast.map((_, make) => make)
        }
        finish(conn)
        logger.info("Building the foreign keys and the vector indexes")
        // pgvector builds an index in memory for 120,000 photos with this, and for 30,000 with PostgreSQL's default. A parallel
        // build would need the memory in /dev/shm, which has 64 MB in a container.
        execute(conn, "SET LOCAL maintenance_work_mem = '256MB'; SET LOCAL max_parallel_maintenance_workers = 0")
        remade.foreach(execute(conn, _))
        placeStore()
    }

  private def loadCopies(conn: Connection, zip: ZipInputStream): Unit =
    val copyApi = conn.unwrap(classOf[PGConnection]).getCopyAPI
    Backup.entriesOf(zip).foreach {
      case DatabaseCopy.SEQUENCES => Some(textOf(zip)).filterNot(_.isBlank).foreach(execute(conn, _))
      case table =>
        val target = Iterator.continually(zip.read()).takeWhile(byte => byte >= 0 && byte != '\n').map(_.toByte)
        val rows = copyApi.copyIn(s"COPY ${String(target.toArray, UTF_8)} FROM STDIN", zip)
        logger.debug(s"Loaded $table: $rows rows")
    }

  private def adapt(conn: Connection, manifest: Backup.Manifest, database: DatabaseSource): Unit =
    val version = rowsOf(conn, "SELECT version FROM system")(_.getInt(1)).headOption
    if !version.contains(manifest.schemaVersion) then
      throw damaged(
        s"${database.file.getFileName} is of schema version ${version.getOrElse("none")}, not ${manifest.schemaVersion}")

    Using.resource(
      conn.prepareStatement("UPDATE import_watch_folder SET is_paused = TRUE, status_reason = ? WHERE is_paused = FALSE")) {
      statement =>
        statement.setString(1, Const.WatchFolder.SERVER_RESTORED)
        val paused = statement.executeUpdate()
        logger.info(s"Watch folders paused: $paused")
    }
    Using.resource(conn.createStatement()) {
      statement =>
        statement.executeUpdate("""UPDATE backup
              SET schedule_kind = 'off', is_restored = TRUE, last_started_at = NULL, last_ended_at = NULL, last_outcome = NULL,
                  last_error = NULL, last_missing_files = NULL""")
        statement.executeUpdate("DELETE FROM account_session")
        statement.executeUpdate("UPDATE system SET server_id = NULL")
    }: Unit

    val elsewhere = rowsOf(
      conn,
      s"SELECT name FROM repository WHERE file_store_type <> '${Const.StorageEngineName.FS}' ORDER BY name")(_.getString(1))
    if elsewhere.nonEmpty then
      logger.warn(
        s"Backups leave out the files of Libraries on Object stores: ${elsewhere.mkString(", ")}. Set up the same Object stores in " +
          "this server's config file. Stop the original server for good, and an Admin can then have this server use those files")

  private def markWithoutPreview(conn: Connection, schemaVersion: Int, leftOut: List[Backup.StoredFile]): Unit =
    val leftOutPaths = leftOut.map(_.path).toSet
    val hasLargePreviews = schemaVersion >= 10
    def isRestored(path: String): Boolean = Files.exists(unfinishedStore.resolve(path))

    execute(conn, "UPDATE asset SET needs_preview = FALSE WHERE needs_preview = TRUE")
    val withoutPreview = rowsOf(conn, filesOfVersions(schemaVersion)) {
      row =>
        val assetType = AssetType(row.getString(4), row.getString(5), row.getString(6))
        (row.getString(1), row.getString(2), row.getString(3), assetType)
    }.filter {
      (libraryId, assetId, fileKey, assetType) =>
        val original = FileStoreService.originalNameIn(libraryId, assetId, fileKey, assetType)
        (isRestored(original) || leftOutPaths(original)) &&
        !AssetImage
          .madeOf(fileKey, assetType)
          .filter(image => hasLargePreviews || image.kind != Const.DataStore.LARGE_PREVIEW)
          .forall(image => isRestored(FileStoreService.nameIn(libraryId, image.kind, assetId, image.suffix)))
    }.map((_, assetId, _, _) => assetId)
      .distinct
    Using.resource(conn.prepareStatement("UPDATE asset SET needs_preview = TRUE WHERE id = ?")) {
      statement =>
        withoutPreview.foreach {
          assetId =>
            statement.setString(1, assetId)
            statement.addBatch()
        }
        statement.executeBatch()
    }: Unit
    if withoutPreview.nonEmpty then
      logger.info(s"Previews to make again in the background once the server starts: ${withoutPreview.size}")

  private def txManager = TransactionManager(config, None, () => None)

  private def readingDatabase[A](database: DatabaseSource)(f: ZipInputStream => A): A =
    reading(database.file) {
      in =>
        val zip = ZipInputStream(in)
        if !Backup.entriesOf(zip).contains(database.firstEntry) then
          throw damaged(s"${database.file.getFileName} has no ${database.firstEntry}")
        f(zip)
    }

  private def reading[A](file: Path, failed: IOException => Exception = unreadable)(f: InputStream => A): A =
    val opened =
      try Files.newInputStream(file)
      catch case e: IOException => throw failed(e)
    Using.resource(opened)(in => f(Backup.failingAs(in, failed)))

  private def onDisk[A](work: => A): A =
    try work
    catch case e: IOException => throw Backup.failure(s"The Server restore could not use the Data directory $dataDir", e)
