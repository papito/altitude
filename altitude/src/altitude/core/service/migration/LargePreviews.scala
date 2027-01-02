package altitude.core.service.migration

import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.sql.ResultSet
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.SdkHttpClient
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest

import scala.collection.concurrent.TrieMap
import scala.util.Using

import altitude.core.Const
import altitude.core.ObjectStoreException
import altitude.core.ObjectStoreException.Reason
import altitude.core.models.AssetImage
import altitude.core.models.AssetType
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileState
import altitude.core.models.Storage
import altitude.core.service.ExternalOriginals
import altitude.core.service.VideoService
import altitude.core.service.filestore.FileStoreService
import altitude.core.service.filestore.FileSystemStoreService
import altitude.core.service.filestore.ObjectStore
import altitude.core.service.filestore.ObjectStoreService
import altitude.core.transactions.TransactionManager.rowsOf
import altitude.core.util.DaemonThreads
import altitude.core.util.ImageUtil
import altitude.core.util.RawFile
import altitude.core.util.Util

object LargePreviews extends BatchedWork:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val ASSETS_PER_BATCH = 16
  private val BOX_PIXELS = 384

  final private case class Original(
      assetId: String,
      libraryId: String,
      storage: Storage,
      externalFile: Option[(String, ExternalFile)],
      isExternal: Boolean,
      checksum: String,
      fileKey: String,
      assetType: AssetType):
    def name: String = FileStoreService.originalNameIn(libraryId, assetId, fileKey, assetType)

    def previewName: String =
      val preview = AssetImage.LargePreview(fileKey)
      FileStoreService.nameIn(libraryId, preview.kind, assetId, preview.suffix)

    def place(filesDir: Path): String = (externalFile, storage) match
      case (Some((directory, file)), _) =>
        Util.printable(s"$directory/${file.relPath}", Const.ScannedDirectory.MAX_PATH_BYTES)
      case (None, _) if isExternal => "a file that no External folder has"
      case (None, Storage.ThisServer) => filesDir.resolve(name).toString
      case (None, Storage.OnObjectStore(objectStore)) => s"$name on Object store [$objectStore]"

  final private case class FrameChoice(intervalMs: Long, maxFrames: Int, minLuminance: Double)

  private val ASSETS_TO_DO =
    """FROM asset a JOIN repository r ON r.id = a.repository_id
      WHERE a.is_pipeline_processed = TRUE AND a.is_purged = FALSE AND a.media_type IN ('image', 'video')
        AND r.is_deleted = FALSE"""

  override def count(context: StepContext): Int =
    rowsOf(context.connection, s"SELECT COUNT(*) $ASSETS_TO_DO")(_.getInt(1)).head

  override def nextBatch(context: StepContext, after: Option[String]): Option[Batch] =
    val originals = originalsAfter(context, after)
    originals.lastOption.map {
      last =>
        Using.resource(Stores(context)) {
          stores =>
            leaveOutThoseOfOthers(context, originals.map(file => file.libraryId -> file.storage).distinct, stores)
            val toDo = originals.filterNot(file => context.librariesLeftOut(file.libraryId))
            val choices = toDo.map(_.libraryId).distinct.map(id => id -> frameChoiceOf(context, id)).toMap
            makeAll(context, toDo)(original => make(original, stores, choices(original.libraryId)))
        }
        Batch(last.assetId, originals.distinctBy(_.assetId).size)
    }

  private def leaveOutThoseOfOthers(context: StepContext, libraries: List[(String, Storage)], stores: Stores): Unit =
    val serverId = rowsOf(context.connection, "SELECT server_id FROM system")(row => Option(row.getString(1))).head
    for case (libraryId, Storage.OnObjectStore(name)) <- libraries if !context.librariesLeftOut(libraryId) do
      val isOurs = serverId.exists(stores.bucketOf(name).isMarkedFor(libraryId, _))
      if !isOurs then
        context.librariesLeftOut += libraryId
        logger.warn(
          s"Library [$libraryId] gets no Large Previews: its files are on Object store [$name], and this server may not use " +
            "them until an Admin says so, as after a Server restore")

  private def originalsAfter(context: StepContext, after: Option[String]): List[Original] =
    val sql =
      s"""SELECT b.id, b.repository_id, b.file_store_type, b.file_store_config, b.external_folder_id AS of_external_folder,
                 b.checksum AS asset_checksum, x.path, f.external_folder_id, f.rel_path, f.size_bytes, f.modified_at,
                 f.checksum, f.new_checksum, f.state, COALESCE(v.file_key, b.file_key) AS file_key,
                 COALESCE(v.media_type, b.media_type) AS media_type,
                 COALESCE(v.media_subtype, b.media_subtype) AS media_subtype, COALESCE(v.mime_type, b.mime_type) AS mime_type
            FROM (SELECT a.id, a.repository_id, a.external_folder_id, a.checksum, a.file_key, a.media_type, a.media_subtype,
                         a.mime_type, r.file_store_type, r.file_store_config
                    $ASSETS_TO_DO ${if after.isDefined then "AND a.id > ?" else ""}
                   ORDER BY a.id
                   LIMIT $ASSETS_PER_BATCH) b
            LEFT JOIN asset_version v ON v.repository_id = b.repository_id AND v.asset_id = b.id
            LEFT JOIN external_file f ON f.repository_id = b.repository_id AND f.asset_id = b.id
            LEFT JOIN external_folder x ON x.repository_id = b.repository_id AND x.id = f.external_folder_id
           ORDER BY b.id"""
    Using.resource(context.connection.prepareStatement(sql)) {
      statement =>
        after.foreach(statement.setString(1, _))
        val rows = statement.executeQuery()
        Iterator.continually(rows).takeWhile(_.next()).map(originalIn).toList.distinctBy(file => (file.assetId, file.fileKey))
    }

  private def originalIn(row: ResultSet): Original =
    import row.getString
    val config = ujson.read(getString("file_store_config")).obj.map((key, value) => key -> value.str).toMap
    Original(
      assetId = getString("id"),
      libraryId = getString("repository_id"),
      storage = Storage
        .of(getString("file_store_type"), config)
        .getOrElse(throw IllegalStateException(s"The storage of Library [${getString("repository_id")}] is not known")),
      externalFile = Option(getString("path")).map(_ -> externalFileIn(row)),
      isExternal = getString("of_external_folder") != null,
      checksum = getString("asset_checksum"),
      fileKey = getString("file_key"),
      assetType = AssetType(getString("media_type"), getString("media_subtype"), getString("mime_type"))
    )

  private def externalFileIn(row: ResultSet): ExternalFile =
    import row.getString
    ExternalFile(
      externalFolderId = getString("external_folder_id"),
      relPath = getString("rel_path"),
      sizeBytes = row.getLong("size_bytes"),
      modifiedAt = row.getLong("modified_at"),
      checksum = Option(getString("checksum")),
      newChecksum = Option(getString("new_checksum")),
      state = ExternalFileState.fromDbValue(getString("state"))
    )

  private def frameChoiceOf(context: StepContext, libraryId: String): FrameChoice =
    val values = rowsOf(
      context.connection,
      s"""SELECT s.name, COALESCE(o.value, s.value)
            FROM setting s LEFT JOIN setting_override o ON o.name = s.name AND o.repository_id = '$libraryId'
           WHERE s.name IN ('video.faces.sample_interval_ms', 'video.faces.max_sampled_frames', 'video.preview.min_luminance')"""
    )(row => row.getString(1) -> row.getString(2)).toMap
    FrameChoice(
      values("video.faces.sample_interval_ms").toLong,
      values("video.faces.max_sampled_frames").toInt,
      values("video.preview.min_luminance").toDouble)

  private def makeAll(context: StepContext, originals: List[Original])(make: Original => Unit): Unit =
    val failed = Using.resource(Executors.newFixedThreadPool(context.parallelism, DaemonThreads.named("large-previews"))) {
      workers =>
        originals.map(original => original -> workers.submit[Unit](() => make(original))).filter {
          (original, work) =>
            try
              work.get()
              false
            catch
              case failure: ExecutionException =>
                logger.error(
                  s"The Large Preview of asset [${original.assetId}] cannot be made from ${original.place(context.filesDir)}: " +
                    Util.printable(failure.getCause))
                true
        }
    }
    if failed.nonEmpty then
      throw IllegalStateException(
        s"Large Previews that could not be made: ${failed.size}. The log names each asset and its original. Once the originals " +
          "can be read, try again")

  private def make(original: Original, stores: Stores, frames: FrameChoice): Unit =
    val preview = stores.reading(original) {
      file =>
        if original.assetType.mediaType == "video" then ofVideo(file, frames)
        else
          val content = Files.readAllBytes(file)
          ImageUtil.makeImageThumbnail(if original.assetType.isRaw then RawFile.cameraPicture(content) else content, BOX_PIXELS)
    }
    preview.foreach(stores.store(original, _))

  private def ofVideo(file: Path, frames: FrameChoice): Array[Byte] =
    val durationMs = VideoService.probe(file).durationMs
    val frame = VideoService.previewFrame(file, durationMs, frames.intervalMs, frames.maxFrames, frames.minLuminance)
    try ImageUtil.makeImageThumbnail(frame.image, orientation = 1, BOX_PIXELS)
    finally frame.image.release()

  private class Stores(context: StepContext) extends AutoCloseable:
    private val buckets = TrieMap[String, Bucket]()

    def bucketOf(name: String): Bucket =
      buckets.getOrElseUpdate(
        name, {
          val store = context.objectStores.getOrElse(
            name,
            throw ObjectStoreException(
              Reason.NotConfigured,
              s"The config file has no Object store [$name], which a Library uses"))
          Bucket(store, ObjectStoreService.http(context.parallelism))
        }
      )

    def reading[A](original: Original)(read: Path => A): Option[A] =
      if original.isExternal then readingExternal(original)(read)
      else
        original.storage match
          case Storage.ThisServer => Some(read(context.filesDir.resolve(original.name)))
          case Storage.OnObjectStore(name) =>
            Files.createDirectories(context.stagingDir)
            val copy = context.stagingDir.resolve(UUID.randomUUID.toString)
            try
              bucketOf(name).download(original.name, copy)
              Some(read(copy))
            finally Files.deleteIfExists(copy): Unit

    private def readingExternal[A](original: Original)(read: Path => A): Option[A] =
      val found =
        for
          (directory, remembered) <- original.externalFile
          file <- ExternalOriginals.fileAt(directory, remembered.relPath)
        yield file -> ExternalOriginals.contentAt(directory, remembered)
      found match
        case Some((file, content)) if content.contains(original.checksum) => Some(read(file))
        case Some(_) =>
          logger.warn(
            s"Asset [${original.assetId}] gets no Large Preview, as ${original.place(context.filesDir)} is not the file that " +
              "the asset was made from")
          None
        case None => throw NoSuchFileException(original.place(context.filesDir))

    def store(original: Original, preview: Array[Byte]): Unit =
      original.storage match
        case Storage.ThisServer =>
          FileSystemStoreService.storeWhole(context.filesDir.resolve(original.previewName), preview)
        case Storage.OnObjectStore(name) => bucketOf(name).upload(original.previewName, preview)

    override def close(): Unit = buckets.values.foreach(_.close())

  private class Bucket(store: ObjectStore, http: SdkHttpClient) extends AutoCloseable:
    private val client: S3Client = ObjectStoreService.clientOf(store, http)

    def isMarkedFor(libraryId: String, serverId: String): Boolean =
      val marker = asked("read the marker of", s"Library [$libraryId]") {
        try ObjectStoreService.markIn(client, store.bucket, ObjectStoreService.markerOf(libraryId))
        catch case _: NoSuchKeyException => Map.empty
      }
      if !marker.get("id").contains(libraryId) then
        throw ObjectStoreException(
          Reason.MarkerMissing,
          s"Object store [${store.name}] has no marker of Library [$libraryId], so its bucket may not be the Library's")
      marker.get("server_id").contains(serverId)

    def download(name: String, destination: Path): Unit =
      asked("read", name) {
        val content = client.getObject(GetObjectRequest.builder().bucket(store.bucket).key(name).build())
        try
          val size = Files.copy(content, destination, StandardCopyOption.REPLACE_EXISTING)
          if !Option(content.response.contentLength).exists(_.longValue == size) then
            throw IOException(s"$name ended after $size bytes")
          content.close()
        catch
          case failure: Throwable =>
            // A close would first read all that is left, which for a Video can be many GB
            content.abort()
            throw failure
      }

    def upload(name: String, data: Array[Byte]): Unit =
      val body = RequestBody.fromBytes(data)
      val request = PutObjectRequest
        .builder()
        .bucket(store.bucket)
        .key(name)
        .contentMD5(ObjectStoreService.checksumOf(name, body))
        .overrideConfiguration(ObjectStoreService.limitsFor(data.length))
        .build()
      asked("store", name)(client.putObject(request, body)): Unit

    private def asked[A](what: String, name: String)(ask: => A): A =
      try ask
      catch
        case failure: SdkException =>
          throw ObjectStoreException(
            ObjectStoreService.reasonOf(failure),
            s"Could not $what $name on Object store [${store.name}]: ${ObjectStoreService.causeOf(failure)}")

    override def close(): Unit =
      client.close()
      http.close()
