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
  /** The arguments of the command: the path of the Backup follows the first, and the second is `skipDamaged` */
  val RESTORE = "--restore"
  val SKIP_DAMAGED = "--skip-damaged"

  /** What the names of the Libraries' files and of the SQLite database end in until they are whole and checked */
  val UNFINISHED = ".restoring"

  /** What the name of the file ends in that a restore holds locked while it changes the server */
  val LOCK: String = s"$UNFINISHED.lock"

  /** The file at the top of the Data directory that lists what a restore left out */
  val LEFT_OUT = "server-restore-left-out.txt"

  /** How many unreadable files one after another mean that the drive fails, not that the files are damaged */
  val UNREADABLE_IN_A_ROW = 50

  // Long enough for a drive or a network share to come back after its connection dropped for a moment
  private val READ_AGAIN_AFTER: FiniteDuration = 5.seconds

  private val REPORT_EVERY: FiniteDuration = 30.seconds

  private val BACKUPS_NAMED = 10
  private val DAMAGED_NAMED = 5

  // The foreign keys, whose tables come in no order that they allow, and the vector indexes, which take several times as long to
  // fill row by row. For each the statement that drops it, and the one that makes it again.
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

  // As the originals that a backup must find, so that the next one counts the same ones as missing
  private val NAMES_OF_ORIGINAL =
    """SELECT r.name, a.filename FROM asset a JOIN repository r ON r.id = a.repository_id
        WHERE a.id = ? AND a.is_pipeline_processed = TRUE AND a.is_purged = FALSE"""

  private val COMPLETE_ASSETS =
    "SELECT repository_id, id FROM asset WHERE is_pipeline_processed = TRUE AND is_purged = FALSE"

  /**
   * The copy of the database that this server loads: its own engine's, or the JSON copy if the Backup was made with the other
   * engine. The load starts at `firstEntry` of the zip.
   */
  final private case class DatabaseSource(file: Path, sha256: String, firstEntry: String, isJson: Boolean)

  /** A file that the Backup does not have whole. The cause is null if it could be read, but has other bytes. */
  final private class DamagedFile(cause: IOException) extends Exception(cause)

/**
 * The Server restore: loads the Backup at `path` into the empty server that the loaded config is of, before an [[Altitude]] is
 * built there. It writes over nothing. The files and the database are whole and checked before either is in its place. One of the
 * Libraries' files that is not whole in the Backup ends the restore, or with `skipDamaged` is left out and listed in
 * [[LEFT_OUT]].
 */
class ServerRestore(loadedConfig: Config, path: Path, skipDamaged: Boolean = false):
  import ServerRestore.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  // A link followed, as an Incremental backup has its files beside itself, not beside the link
  private val backup = Try(path.toRealPath()).getOrElse(path.toAbsolutePath.normalize)

  private val config = Altitude.withSqliteUrl(loadedConfig)
  private val engine = config.getString(Const.Conf.DB_ENGINE)
  private val isPostgres = engine == Const.DbEngineName.POSTGRES

  private val dataDir = Path.of(Altitude.dataPathOf(config)).toAbsolutePath
  private val store = dataDir.resolve(Const.DataStore.REPOSITORIES)
  private val unfinishedStore = beside(store, UNFINISHED)
  private val lockFile = beside(store, LOCK)
  private val leftOutList = dataDir.resolve(LEFT_OUT)
  // SQLite's alone
  private val databaseFile = Altitude.sqliteFileOf(config)
  private val unfinishedDatabase = beside(databaseFile, UNFINISHED)

  private def beside(file: Path, suffix: String): Path = file.resolveSibling(s"${file.getFileName}$suffix")

  /**
   * Restores the server, which can be started once this ends. A refusal changes nothing, and a failure leaves the server empty,
   * so that the same can be run again. Either is a [[BackupException]] whose message says what to do, an `IllegalStateException`
   * of a config that no server starts with, or an error that nobody expected.
   */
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
            // Another restore may have ended meanwhile
            requireEmptyServer()
            requireReplaceableStore()
            if isPostgres then trySchema(database)
            onDisk(removeUnfinished())
            // After what a cut-off restore left is gone, which may have filled the disk
            requireSpace(manifest, database)
            load(contents, manifest, database)
          }
          val leftOut = originals + others
          logger.info(
            s"The Server restore is complete: ${manifest.files - leftOut} files, and the database as of ${manifest.createdAt}. Start " +
              "Altitude and log in as before. Watch folders are paused until an Admin resumes them, and no backup starts until " +
              "an Admin saves the Backup page")
          if manifest.lackedOriginals > 0 then
            logger.warn(
              s"${Util.counted(manifest.lackedOriginals, "original was", "originals were")} missing or damaged on the source server. " +
                "Their Library entries were restored without the files.")
          if leftOut > 0 then
            logger.warn(s"Photos and videos left out because they are missing or damaged in the Backup: $originals. Their assets are in the " +
              s"Libraries, but cannot be opened. Other files left out, such as Previews, edited images and face images: $others. " +
              s"The full list is in $leftOutList. If you still have any of the photos or videos, read there how to put them back " +
              "before you start Altitude")
      }
    catch
      case e: SQLException => throw BackupException(s"The database could not be used: ${e.getMessage}", Some(e))
      case e: IOException => throw unreadable(e)
      case e: UncheckedIOException => throw unreadable(e.getCause)

  /** The wait before a file that cannot be read is read once more */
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

  /** Only a deletion tells of every mount: one can be of the same file system as the Data directory */
  private def requireReplaceableStore(): Unit =
    if Files.exists(store) then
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
      // Not opened, as that would create it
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

  /** Refuses a path that leads to no complete Backup, and names those that are near it */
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

  /** A sentence that names the complete Backups beside this one that may do in its place; none if there are none */
  private def othersToTry(mayDo: Backup => Boolean = _ => true): String =
    val others = Option(backup.getParent).toList.flatMap(backupsIn).filter(_.path != backup).filter(mayDo)
    if others.isEmpty then "" else s" Other Backups to try, the latest first: ${named(others)}"

  /** `files` are those that are damaged, which other Incremental backups may share */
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

  /**
   * The manifest and the copy of the database to load. Fails unless this server can restore the Backup, and that copy and the
   * file list are whole.
   */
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

  /** Refuses a PostgreSQL database that the load would fail in once all files are copied, by creating the schema and undoing it */
  private def trySchema(database: DatabaseSource): Unit = txManager.withLoading {
    conn =>
      readingDatabase(database)(createSchema(conn, _))
      conn.rollback()
  }

  /** `zip` is at the script */
  private def createSchema(conn: Connection, zip: ZipInputStream): Unit =
    val script = textOf(zip)
    // The script does it too, but only a superuser can, so its failure needs advice of its own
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
    // PostgreSQL has its database elsewhere, where it cannot be asked for its space
    val databaseSize =
      if isPostgres then 0L
      else
        readingDatabase(database) {
          zip =>
            def size: Long = zip.transferTo(OutputStream.nullOutputStream)
            // With its indexes a database is larger than the rows are as JSON, by less than twice
            if database.isJson then 2 * Backup.entriesOf(zip).map(_ => size).sum else size
        }
    onDisk(Backup.requireSpace(manifest.bytes + databaseSize, dataDir, "the Data directory", "The Server restore"))

  /**
   * Runs `work` unless another restore into this server is under way, whose copies it would delete. It does not wait for that
   * one, as `LockFile` would, and leaves no lock file.
   */
  private def alone[A](work: => A): A =
    onDisk(Files.createDirectories(dataDir))
    Using.resource(onDisk(FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE))) {
      channel =>
        if onDisk(channel.tryLock()) == null then
          throw BackupException(s"Another Server restore into $dataDir is under way. Wait for it to end.")
        try work
        finally Files.deleteIfExists(lockFile): Unit
    }

  /** Answers how many originals were left out, and how many other files */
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
        markWithoutPreview(conn, leftOut)
        if leftOut.nonEmpty then originals = listLeftOut(conn, leftOut)
      if isPostgres then loadPostgres(database, finish, placeStore) else loadSqlite(database, finish, placeStore)
      (originals, leftOut.size - originals)
    catch
      case e: Throwable =>
        // A connection that is lost during the commit does not tell whether the database is there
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

  /**
   * Answers the files that were left out. Without `skipDamaged` the first damaged file ends the copy, but the rest is still
   * checked, so that the refusal can say how many are damaged.
   */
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
            // Fails if the whole Backup is gone, as its drive may be: every file would then count as damaged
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

  /** Where the file goes. Refuses one that would leave the store, that the Backup has elsewhere, or that is there already. */
  private def placeOf(file: Backup.StoredFile): Path =
    val target = unfinishedStore.resolve(file.path)
    val isInStore = target.startsWith(unfinishedStore) && target != unfinishedStore && target.normalize == target
    val isInBackup = Set(Backup.storedShared(file.sha256), Backup.storedInArchive(file.path)).contains(file.storedAt)
    if !isInStore || !isInBackup || Files.exists(target, NOFOLLOW_LINKS) then
      throw damaged(s"${Backup.FILE_LIST} lists ${file.path} twice, or in a wrong place")
    target

  /** Does `work` once more, after a wait, if a file cannot be read */
  private def inTwoTries(work: => Unit): Unit =
    try work
    catch
      case e: DamagedFile if e.getCause != null =>
        logger.info(s"A file cannot be read. Reading it again in $READ_AGAIN_AFTER: ${e.getCause}")
        awaitDrive()
        work

  /** Throws [[DamagedFile]] if the file is not whole in the Backup, and may then leave a part of it at `target` */
  private def copy(from: Path, file: Backup.StoredFile, target: Path): Unit =
    onDisk(Files.createDirectories(target.getParent))
    requireWhole(file, from)(in => onDisk(Backup.writing(target)(out => Sha256.hex(TeeInputStream(in, out)))))
    onDisk(Files.setLastModifiedTime(target, FileTime.from(file.modifiedAt))): Unit

  /** As [[copy]], but writes nothing */
  private def check(from: Path, file: Backup.StoredFile): Unit = requireWhole(file, from)(Sha256.hex(_))

  private def requireWhole(file: Backup.StoredFile, from: Path)(sha256Of: InputStream => String): Unit =
    if reading(from, DamagedFile(_))(sha256Of) != file.sha256 then throw DamagedFile(null)

  private def refusalOf(originals: List[Backup.StoredFile], others: List[Backup.StoredFile]): BackupException =
    val files = originals ++ others
    damaged(
      "some of its files are missing, cannot be read, or have changed since it was made. Photos and videos: " +
        s"${originals.size}. Other files, such as Previews, edited images and face images: ${others.size}. The first of them: " +
        firstOf(files.map(_.path), DAMAGED_NAMED),
      files,
      advice = s"Rerun with $SKIP_DAMAGED to restore the remaining files and list what was skipped."
    )

  /** Writes [[LEFT_OUT]], which has each original by the names that a person knows, and answers how many originals there are */
  private def listLeftOut(conn: Connection, leftOut: List[Backup.StoredFile]): Int =
    val named = Using.resource(conn.prepareStatement(NAMES_OF_ORIGINAL)) {
      statement =>
        for
          file <- leftOut.filter(isOriginal)
          assetId = file.path.split(RelPath.SEPARATOR).last
          (library, filename) <- {
            statement.setString(1, assetId)
            Using.resource(statement.executeQuery())(row => Option.when(row.next())((row.getString(1), row.getString(2))))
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
        "albums, edits and people.",
      "Do not import it instead: it would be refused as a duplicate, and a Watch folder that deletes imported files would delete it.",
      "",
      s"Photos and videos: ${originals.size}",
      "Their assets are in the Libraries, but cannot be opened."
    ) ++ originals ++ List(
      "",
      s"Other files, such as Previews, edited images and face images: ${others.size}",
      "After it starts, Altitude makes missing Previews and edited images again from their originals. Missing face images and " +
        "Previews of External assets stay missing."
    ) ++ others
    onDisk(Backup.writing(leftOutList)(_.write(lines.mkString("", "\n", "\n").getBytes(UTF_8))))
    originals.size

  /** `finish` gets the connection once the database is loaded */
  private def loadSqlite(database: DatabaseSource, finish: Connection => Unit, placeStore: () => Unit): Unit =
    onDisk(Files.createDirectories(databaseFile.getParent))
    if !database.isJson then readingDatabase(database)(zip => onDisk(Backup.writing(unfinishedDatabase)(zip.transferTo(_): Unit)))
    TransactionManager(Altitude.withSqliteFile(config, unfinishedDatabase), None, () => None).withLoading {
      conn =>
        if database.isJson then
          readingDatabase(database) {
            zip =>
              // `execute` runs only the first statement of a script on SQLite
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

  /** `finish` gets the connection once the database is loaded */
  private def loadPostgres(database: DatabaseSource, finish: Connection => Unit, placeStore: () => Unit): Unit =
    txManager.withLoading {
      conn =>
        // Again, as the copy of the files took a while
        requireNoTables(conn)
        val remade = readingDatabase(database) {
          zip =>
            createSchema(conn, zip)
            // The script seeds some tables
            rowsOf(conn, EMPTY_ALL)(_.getString(1)).foreach(execute(conn, _))
            val madeLast = rowsOf(conn, MADE_LAST)(row => (row.getString(1), row.getString(2)))
            madeLast.foreach((drop, _) => execute(conn, drop))

            if database.isJson then JsonCopy(conn, engine).load(zip) else loadCopies(conn, zip)
            madeLast.map((_, make) => make)
        }
        // Before the vector indexes are built, as each asset that it marks would add an entry to them
        finish(conn)
        logger.info("Building the foreign keys and the vector indexes")
        // Fits 120,000 photos, the default 30,000. A parallel build would need it in /dev/shm, which has 64 MB in a container.
        execute(conn, "SET LOCAL maintenance_work_mem = '256MB'; SET LOCAL max_parallel_maintenance_workers = 0")
        remade.foreach(execute(conn, _))
        placeStore()
    }

  /** Loads the entries of a PostgreSQL database copy that come after its schema */
  private def loadCopies(conn: Connection, zip: ZipInputStream): Unit =
    val copyApi = conn.unwrap(classOf[PGConnection]).getCopyAPI
    Backup.entriesOf(zip).foreach {
      case DatabaseCopy.SEQUENCES => Some(textOf(zip)).filterNot(_.isBlank).foreach(execute(conn, _))
      case table =>
        val target = Iterator.continually(zip.read()).takeWhile(byte => byte >= 0 && byte != '\n').map(_.toByte)
        val rows = copyApi.copyIn(s"COPY ${String(target.toArray, UTF_8)} FROM STDIN", zip)
        logger.debug(s"Loaded $table: $rows rows")
    }

  /** Makes the loaded database that of a server beside the original one, which may still run */
  private def adapt(conn: Connection, manifest: Backup.Manifest, database: DatabaseSource): Unit =
    val version = rowsOf(conn, "SELECT version FROM system")(_.getInt(1)).headOption
    if !version.contains(manifest.schemaVersion) then
      throw damaged(
        s"${database.file.getFileName} is of schema version ${version.getOrElse("none")}, not ${manifest.schemaVersion}")

    // No Library in any of them: a restore is of the whole server
    Using.resource(
      conn.prepareStatement("UPDATE import_watch_folder SET is_paused = TRUE, status_reason = ? WHERE is_paused = FALSE")) {
      statement =>
        statement.setString(1, Const.WatchFolder.SERVER_RESTORED)
        val paused = statement.executeUpdate()
        logger.info(s"Watch folders paused: $paused")
    }
    Using.resource(conn.createStatement()) {
      statement =>
        // The Backup was made during a run, which its row still has under way
        statement.executeUpdate("""UPDATE backup
              SET schedule_kind = 'off', is_restored = TRUE, last_started_at = NULL, last_ended_at = NULL, last_outcome = NULL,
                  last_error = NULL, last_missing_files = NULL""")
        // An edited image may be newer than the database, or gone since
        statement.executeUpdate("UPDATE asset_edit SET rendered_version = NULL WHERE rendered_version IS NOT NULL")
        // Everyone logs in to the restored server anew
        statement.executeUpdate("DELETE FROM account_session")
        // The next start makes one. With the original server's, both would use the files of the Libraries on Object stores
        statement.executeUpdate("UPDATE system SET server_id = NULL")
    }: Unit

    val elsewhere = rowsOf(
      conn,
      s"SELECT name FROM repository WHERE file_store_type <> '${Const.StorageEngineName.FS}' ORDER BY name")(_.getString(1))
    if elsewhere.nonEmpty then
      logger.warn(
        s"Backups leave out the files of Libraries on Object stores: ${elsewhere.mkString(", ")}. Set up the same Object stores in " +
          "this server's config file. Stop the original server for good, and an Admin can then have this server use those files")

  /**
   * Marks the assets that have their originals among the restored files but no Preview, for the start to make one
   * (`PreviewService`). An original in `leftOut` counts too, as an Admin may copy it back by hand ([[LEFT_OUT]]). The marks in
   * the Backup are cleared first, as they tell of the original server's files.
   */
  private def markWithoutPreview(conn: Connection, leftOut: List[Backup.StoredFile]): Unit =
    val leftOutPaths = leftOut.map(_.path).toSet
    def isRestored(path: String): Boolean = Files.exists(unfinishedStore.resolve(path))

    execute(conn, "UPDATE asset SET needs_preview = FALSE WHERE needs_preview = TRUE")
    val withoutPreview = rowsOf(conn, COMPLETE_ASSETS)(row => (row.getString(1), row.getString(2))).filter {
      (libraryId, assetId) =>
        val original = FileStoreService.nameIn(libraryId, Const.DataStore.FILES, assetId)
        val preview =
          FileStoreService.nameIn(libraryId, Const.DataStore.PREVIEW, assetId, AssetImage.Preview(contentKey = None).suffix)
        (isRestored(original) || leftOutPaths(original)) && !isRestored(preview)
    }
    Using.resource(conn.prepareStatement("UPDATE asset SET needs_preview = TRUE WHERE id = ?")) {
      statement =>
        withoutPreview.foreach {
          (_, assetId) =>
            statement.setString(1, assetId)
            statement.addBatch()
        }
        statement.executeBatch()
    }: Unit
    if withoutPreview.nonEmpty then
      logger.info(s"Previews to make again in the background once the server starts: ${withoutPreview.size}")

  private def txManager = TransactionManager(config, None, () => None)

  /** Lends `f` the zip of the database, open at `firstEntry` */
  private def readingDatabase[A](database: DatabaseSource)(f: ZipInputStream => A): A =
    reading(database.file) {
      in =>
        val zip = ZipInputStream(in)
        if !Backup.entriesOf(zip).contains(database.firstEntry) then
          throw damaged(s"${database.file.getFileName} has no ${database.firstEntry}")
        f(zip)
    }

  /** Lends `f` a stream of a file of the Backup, whose failures are told from those of what `f` writes to */
  private def reading[A](file: Path, failed: IOException => Exception = unreadable)(f: InputStream => A): A =
    val opened =
      try Files.newInputStream(file)
      catch case e: IOException => throw failed(e)
    Using.resource(opened)(in => f(Backup.failingAs(in, failed)))

  /** For what reads or writes the server's own files, to tell its failures from the Backup's */
  private def onDisk[A](work: => A): A =
    try work
    catch case e: IOException => throw Backup.failure(s"The Server restore could not use the Data directory $dataDir", e)
