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

import scala.util.Using

import altitude.core.Const
import altitude.core.ObjectStoreException
import altitude.core.ObjectStoreException.Reason
import altitude.core.models.AssetImage
import altitude.core.models.AssetType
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
      externalFile: Option[(String, String)],
      isExternal: Boolean,
      fileKey: String,
      assetType: AssetType):
    def name: String = FileStoreService.originalNameIn(libraryId, assetId, fileKey, assetType)

    def previewName: String =
      val preview = AssetImage.LargePreview(fileKey)
      FileStoreService.nameIn(libraryId, preview.kind, assetId, preview.suffix)

    def place(filesDir: Path): String = (externalFile, storage) match
      case (Some((directory, relPath)), _) => Util.printable(s"$directory/$relPath", Const.ScannedDirectory.MAX_PATH_BYTES)
      case (None, _) if isExternal => "a file that no External folder has"
      case (None, Storage.ThisServer) => filesDir.resolve(name).toString
      case (None, Storage.OnObjectStore(objectStore)) => s"$name on Object store [$objectStore]"

  final private case class FrameChoice(intervalMs: Long, maxFrames: Int, minLuminance: Double)

  override def count(context: StepContext): Int =
    val serverId = serverIdIn(context)
    if serverId.isEmpty then
      rowsOf(context.connection, "SELECT id FROM repository WHERE is_deleted = FALSE AND file_store_type = 's3'")(_.getString(1))
        .foreach {
          libraryId =>
            logger.warn(
              s"Library [$libraryId] gets no Large Previews: its files are on an Object store, and this server has been restored " +
                "from a Backup and has not taken them over")
        }
    rowsOf(context.connection, s"SELECT COUNT(*) ${assetsToDo(serverId)}")(_.getInt(1)).head

  override def nextBatch(context: StepContext, after: Option[String]): Option[Batch] =
    val serverId = serverIdIn(context)
    val originals = originalsAfter(context, serverId, after)
    originals.lastOption.map {
      last =>
        val choices = originals.map(_.libraryId).distinct.map(id => id -> frameChoiceOf(context, id)).toMap
        Using.resource(Stores(context, originals, serverId)) {
          stores => makeAll(context, originals)(original => make(original, stores, choices(original.libraryId)))
        }
        Batch(last.assetId, originals.distinctBy(_.assetId).size)
    }

  private def serverIdIn(context: StepContext): Option[String] =
    rowsOf(context.connection, "SELECT server_id FROM system")(row => Option(row.getString(1))).head

  private def assetsToDo(serverId: Option[String]): String =
    s"""FROM asset a JOIN repository r ON r.id = a.repository_id
       WHERE a.is_pipeline_processed = TRUE AND a.is_purged = FALSE AND a.media_type IN ('image', 'video')
         AND r.is_deleted = FALSE ${if serverId.isEmpty then "AND r.file_store_type <> 's3'" else ""}"""

  private def originalsAfter(context: StepContext, serverId: Option[String], after: Option[String]): List[Original] =
    val sql =
      s"""SELECT b.id, b.repository_id, b.file_store_type, b.file_store_config, b.external_folder_id, x.path, f.rel_path,
                 COALESCE(v.file_key, b.file_key), COALESCE(v.media_type, b.media_type),
                 COALESCE(v.media_subtype, b.media_subtype), COALESCE(v.mime_type, b.mime_type)
            FROM (SELECT a.id, a.repository_id, a.external_folder_id, a.file_key, a.media_type, a.media_subtype, a.mime_type,
                         r.file_store_type, r.file_store_config
                    ${assetsToDo(serverId)} ${if after.isDefined then "AND a.id > ?" else ""}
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
    val config = ujson.read(row.getString(4)).obj.map((key, value) => key -> value.str).toMap
    Original(
      assetId = row.getString(1),
      libraryId = row.getString(2),
      storage = Storage
        .of(row.getString(3), config)
        .getOrElse(throw IllegalStateException(s"The storage of Library [${row.getString(2)}] is not known")),
      externalFile = Option(row.getString(6)).map(_ -> row.getString(7)),
      isExternal = row.getString(5) != null,
      fileKey = row.getString(8),
      assetType = AssetType(row.getString(9), row.getString(10), row.getString(11))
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
    stores.store(original, preview)

  private def ofVideo(file: Path, frames: FrameChoice): Array[Byte] =
    val durationMs = VideoService.probe(file).durationMs
    val frame = VideoService.previewFrame(file, durationMs, frames.intervalMs, frames.maxFrames, frames.minLuminance)
    try ImageUtil.makeImageThumbnail(frame.image, orientation = 1, BOX_PIXELS)
    finally frame.image.release()

  private class Stores(context: StepContext, originals: List[Original], serverId: Option[String]) extends AutoCloseable:
    private val buckets: Map[Storage, Bucket] =
      val used = originals.map(_.storage).distinct.collect {
        case storage @ Storage.OnObjectStore(name) =>
          storage -> context.objectStores.getOrElse(
            name,
            throw ObjectStoreException(
              Reason.NotConfigured,
              s"The config file has no Object store [$name], which a Library uses"))
      }
      used.map((storage, store) => storage -> Bucket(store, ObjectStoreService.http(context.parallelism))).toMap

    try
      for original <- originals.distinctBy(_.libraryId); bucket <- buckets.get(original.storage) do
        bucket.requireMarker(original.libraryId, serverId)
    catch
      case failure: Throwable =>
        close()
        throw failure

    def reading[A](original: Original)(read: Path => A): A =
      if original.isExternal then
        val file = original.externalFile.flatMap(ExternalOriginals.fileAt(_, _))
        read(file.getOrElse(throw NoSuchFileException(original.place(context.filesDir))))
      else
        buckets.get(original.storage).fold(read(context.filesDir.resolve(original.name))) {
          bucket =>
            Files.createDirectories(context.stagingDir)
            val copy = context.stagingDir.resolve(UUID.randomUUID.toString)
            try
              bucket.download(original.name, copy)
              read(copy)
            finally Files.deleteIfExists(copy): Unit
        }

    def store(original: Original, preview: Array[Byte]): Unit =
      buckets.get(original.storage) match
        case Some(bucket) => bucket.upload(original.previewName, preview)
        case None => FileSystemStoreService.storeWhole(context.filesDir.resolve(original.previewName), preview)

    override def close(): Unit = buckets.values.foreach(_.close())

  private class Bucket(store: ObjectStore, http: SdkHttpClient) extends AutoCloseable:
    private val client: S3Client = ObjectStoreService.clientOf(store, http)

    def requireMarker(libraryId: String, serverId: Option[String]): Unit =
      val marker = asked("read the marker of", s"Library [$libraryId]") {
        try ObjectStoreService.markIn(client, store.bucket, ObjectStoreService.markerOf(libraryId))
        catch case _: NoSuchKeyException => Map.empty
      }
      if !marker.get("id").contains(libraryId) then
        throw ObjectStoreException(
          Reason.MarkerMissing,
          s"Object store [${store.name}] has no marker of Library [$libraryId], so its bucket may not be the Library's")
      if marker.get("server_id") != serverId then
        throw ObjectStoreException(Reason.OtherServer, s"Another server uses the files of Library [$libraryId]")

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
