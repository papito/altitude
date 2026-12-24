package altitude.core.service.filestore

import java.io.InputStream
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Duration
import java.util.Base64
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.apache.commons.codec.digest.DigestUtils
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.core.ResponseInputStream
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration
import software.amazon.awssdk.core.exception.AbortedException
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.AbortableInputStream
import software.amazon.awssdk.http.ContentStreamProvider
import software.amazon.awssdk.http.SdkHttpClient
import software.amazon.awssdk.http.apache5.Apache5HttpClient
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.retries.DefaultRetryStrategy
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.S3Configuration
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload
import software.amazon.awssdk.services.s3.model.CompletedPart
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectResponse
import software.amazon.awssdk.services.s3.model.NoSuchBucketException
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.UploadPartRequest

import scala.jdk.CollectionConverters._
import scala.util.Try
import scala.util.Using
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.FieldConst
import altitude.core.NotFoundException
import altitude.core.ObjectStoreException
import altitude.core.ObjectStoreException.Reason
import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.models.AssetWithData
import altitude.core.util.DaemonThreads

object ObjectStoreService:
  /** An original larger than this goes up in parts of this size. AWS takes none under 5 MB. */
  val PART_BYTES: Long = 16L * 1024 * 1024

  /** S3's limit for one upload */
  private val MAX_PARTS = 10000

  /** How many Face images are written at once: a group photo has hundreds, and recognition waits for them */
  val FACE_IMAGE_WRITERS = 8

  private val FILE_NAME = "file-name"

  /** S3 takes 2 KB of metadata with an object, names included */
  private val MAX_FILE_NAME_BYTES = 1900

  /** Far more than a marker has, so that a file of that name which is none is not read whole */
  private val MAX_MARKER_BYTES = 1000

  private val ATTEMPTS = 3

  private val CONNECT_LIMIT = Duration.ofSeconds(3)

  /** Long, as some services put the parts of an upload together before they answer */
  private val SILENCE_LIMIT = Duration.ofSeconds(30)

  /** For putting together the parts of an original of many GB, which can take AWS minutes. It sends whitespace meanwhile. */
  private val COMPLETION_LIMIT = Duration.ofMinutes(10)

  /**
   * Up to the first byte of the answer to a request that uploads nothing. Short, as people wait for reads, and purges and Watch
   * folder scans make their requests one after another.
   */
  private val ATTEMPT_LIMIT = Duration.ofSeconds(5)
  private val CALL_LIMIT = Duration.ofSeconds(12)

  /** A line of 3 Mbit/s that a dozen uploads share */
  private val SLOWEST_BYTES_PER_SECOND = 32 * 1024

  /** With fewer connections than threads that use it, a request can spend its time limit waiting for one */
  def http(connections: Int): SdkHttpClient =
    Apache5HttpClient
      .builder()
      .maxConnections(connections)
      .connectionTimeout(CONNECT_LIMIT)
      .socketTimeout(SILENCE_LIMIT)
      .build()

  private def limitsFor(uploadBytes: Long): AwsRequestOverrideConfiguration =
    val attempt = SILENCE_LIMIT.plusSeconds(uploadBytes / SLOWEST_BYTES_PER_SECOND)
    AwsRequestOverrideConfiguration.builder().apiCallAttemptTimeout(attempt).apiCallTimeout(attempt.multipliedBy(2)).build()

  /** Percent-encoded, as a header holds ASCII alone. A name too long for the metadata loses its end; the type tells the extension. */
  private def metadataOf(fileName: String): java.util.Map[String, String] =
    val encoded = fileName.codePoints.toArray.map(char => URLEncoder.encode(Character.toString(char), UTF_8).replace("+", "%20"))
    val fitting = encoded.scanLeft(0)(_ + _.length).lastIndexWhere(_ <= MAX_FILE_NAME_BYTES)
    java.util.Map.of(FILE_NAME, encoded.take(fitting).mkString)

  /**
   * A window of a file as the body of an upload. Each attempt opens the file anew, as the interrupt that ends one at its time
   * limit can close the channel.
   */
  private class FilePart(file: Path, start: Long, length: Long) extends ContentStreamProvider with AutoCloseable:
    private var opened: Option[LocalOriginal] = None

    override def newStream(): InputStream =
      close()
      val original = LocalOriginal(FileChannel.open(file, StandardOpenOption.READ))
      opened = Some(original)
      original.stream(start, length)

    override def close(): Unit =
      opened.foreach(_.close())
      opened = None

  private def reasonOf(failure: Throwable): Reason =
    failure match
      // Whatever an interrupted call comes to, the interrupt is why
      case _ if Thread.currentThread.isInterrupted => Reason.Other
      case _: AbortedException => Reason.Other
      case _: NoSuchBucketException => Reason.BucketMissing
      case refusal: AwsServiceException if refusal.isThrottlingException => Reason.Throttled
      // Signed for another region than the bucket's
      case refusal: AwsServiceException if codeOf(refusal).contains("AuthorizationHeaderMalformed") => Reason.Refused
      case refusal: AwsServiceException =>
        refusal.statusCode match
          case 301 | 401 | 403 => Reason.Refused
          case status if status >= 500 => Reason.Unreachable
          case _ => Reason.Other
      case _: SdkClientException => Reason.Unreachable
      case _ => Reason.Other

  private def codeOf(refusal: AwsServiceException): Option[String] =
    Option(refusal.awsErrorDetails).flatMap(details => Option(details.errorCode))

  private def causeOf(failure: Throwable): String =
    failure match
      // Without the service's own message, which can have the access key in it
      case refusal: AwsServiceException =>
        val requestId = Option(refusal.requestId).map(id => s"(request ID $id)")
        ("it answered" :: refusal.statusCode.toString :: codeOf(refusal).toList ::: requestId.toList).mkString(" ")
      case other => other.toString

/**
 * The store of the Libraries on one Object store. A call that fails is an `ObjectStoreException`, whose reason says what of the
 * Object store is wrong. Every request for a Library's files goes past `gate`. The service closes `http`.
 */
class ObjectStoreService(
    app: Altitude,
    store: ObjectStore,
    http: SdkHttpClient,
    gate: StorageGate,
    partBytes: Long = ObjectStoreService.PART_BYTES)
  extends FileStoreService
  with AutoCloseable:
  import ObjectStoreService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  private val client: S3Client =
    val region = Region.of(store.region)
    S3Client
      .builder()
      .httpClient(http)
      .region(region)
      .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(store.accessKey, store.secretKey)))
      .forcePathStyle(store.isPathStyle)
      // All three are set, for AWS too: the client takes one that is not from the `AWS_` variables, `aws.` properties or ~/.aws
      // of other software, which could send photos elsewhere
      .endpointOverride(store.endpoint.getOrElse(URI(s"https://${S3Client.serviceMetadata.endpointFor(region)}")))
      .dualstackEnabled(false)
      .fipsEnabled(false)
      // The SDK's own checksums, and a body signed in chunks, are more than some services understand
      .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
      .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
      .serviceConfiguration(S3Configuration.builder().chunkedEncodingEnabled(false).build())
      .overrideConfiguration(
        ClientOverrideConfiguration
          .builder()
          .apiCallAttemptTimeout(ATTEMPT_LIMIT)
          .apiCallTimeout(CALL_LIMIT)
          .retryStrategy(DefaultRetryStrategy.standardStrategyBuilder().maxAttempts(ATTEMPTS).build())
          .build())
      .build()

  override def openOriginal(assetId: String): OpenOriginal =
    val name = originalOf(assetId)
    val length =
      try sizeOf(name)
      catch
        case missing: NotFoundException =>
          // The answer has no body that would tell a missing bucket from a missing object
          call("open", name)(_.headBucket(_.bucket(store.bucket): Unit))
          throw missing
    RemoteOriginal(name, length)

  private def sizeOf(name: String): Long =
    val answer = call("open", name)(_.headObject(_.bucket(store.bucket).key(name): Unit))
    Option(answer.contentLength).fold(throw unfit(s"$described does not say how large $name is"))(_.longValue)

  override def isOriginal(assetId: String, file: Path): Boolean = false

  /** An asset has a handful of files of a kind, where one answer has up to a thousand */
  override def namesOf(assetId: String, kind: String): List[String] =
    val prefix = nameOf(kind, assetId)
    call("list", prefix)(_.listObjectsV2(_.bucket(store.bucket).prefix(prefix): Unit)).contents.asScala
      .map(_.key.split('/').last)
      .toList

  override protected def storeOriginal(name: String, dataAsset: AssetWithData): Unit =
    val file = dataAsset.path
    app.service.staging.requireStaged(file)
    val size =
      try Files.size(file)
      catch case ex: IOException => throw StorageException(s"Error reading $file: $ex")

    val (mime, metadata) = (dataAsset.asset.assetType.mime, metadataOf(dataAsset.asset.fileName))
    if size > partBytes then storeInParts(name, file, size, mime, metadata)
    else
      Using.resource(FilePart(file, 0, size)) {
        part => put(name, RequestBody.fromContentProvider(part, size, mime), _.contentType(mime).metadata(metadata))
      }
    logger.trace(s"Stored $file as $name")

    try app.service.staging.discard(file)
    catch
      case ex: IOException => logger.warn(s"Staged file $file is stored as $name, but the staged copy could not be deleted: $ex")

  /** One part after another, as the import stores several originals at once */
  private def storeInParts(name: String, file: Path, size: Long, mime: String, metadata: java.util.Map[String, String]): Unit =
    val uploadId = call("store", name) {
      _.createMultipartUpload(_.bucket(store.bucket).key(name).contentType(mime).metadata(metadata): Unit)
    }.uploadId
    try
      val length = math.max(partBytes, size / MAX_PARTS + 1)
      val parts = (0L until size by length).zipWithIndex.map {
        (start, index) => storePart(name, uploadId, index + 1, file, start, math.min(length, size - start))
      }
      val completion = CompleteMultipartUploadRequest
        .builder()
        .bucket(store.bucket)
        .key(name)
        .uploadId(uploadId)
        .multipartUpload(CompletedMultipartUpload.builder().parts(parts.asJava).build())
        // AWS refuses the upload when its parts come to another size
        .mpuObjectSize(size)
        .overrideConfiguration(_.apiCallAttemptTimeout(COMPLETION_LIMIT).apiCallTimeout(COMPLETION_LIMIT): Unit)
        .build()
      try call("store", name)(_.completeMultipartUpload(completion)): Unit
      catch
        // The parts may have been put together all the same, and only the answer be lost or late
        case failure: ObjectStoreException if !failure.reason.needsAdmin && hasSize(name, size) =>
          logger.info(s"$name is stored, though its upload seemed to fail. ${failure.msg}")
    catch
      case NonFatal(failure) =>
        abort(name, uploadId)
        throw failure

  private def hasSize(name: String, size: Long): Boolean =
    try sizeOf(name) == size
    catch case _: NotFoundException | _: StorageException => false

  private def storePart(name: String, uploadId: String, number: Int, file: Path, start: Long, length: Long): CompletedPart =
    Using.resource(FilePart(file, start, length)) {
      part =>
        val body = RequestBody.fromContentProvider(part, length, "application/octet-stream")
        val request = UploadPartRequest
          .builder()
          .bucket(store.bucket)
          .key(name)
          .uploadId(uploadId)
          .partNumber(number)
          .contentLength(length)
          .contentMD5(checksumOf(name, body))
          .overrideConfiguration(limitsFor(length))
          .build()
        val tag = upload(s"store part $number of", name)(_.uploadPart(request, body)).eTag
        CompletedPart.builder().partNumber(number).eTag(tag).build()
    }

  /** Parts that are not aborted stay in the bucket, where nothing in the app lists them */
  private def abort(name: String, uploadId: String): Unit =
    // The SDK sends nothing for an interrupted thread
    val wasInterrupted = Thread.interrupted()
    try
      call("abort the upload of", name) {
        _.abortMultipartUpload(_.bucket(store.bucket).key(name).uploadId(uploadId): Unit)
      }: Unit
    catch case NonFatal(failure) => logger.warn(s"Parts of an unfinished upload may be left in the bucket. ${failure.getMessage}")
    finally if wasInterrupted then Thread.currentThread.interrupt()

  override protected def storeImage(name: String, data: Array[Byte]): Unit = put(name, RequestBody.fromBytes(data))

  override protected def storeFaceImages(images: List[(String, Array[Byte])]): Unit =
    val library = RequestContext.repository.value
    // Its close waits for every write that has begun
    Using.resource(Executors.newFixedThreadPool(FACE_IMAGE_WRITERS, DaemonThreads.named("face-images"))) {
      writers =>
        // The failure is not seen below before every earlier write has ended
        val hasFailed = AtomicBoolean()
        def write(name: String, data: Array[Byte]): Unit =
          if !hasFailed.get then
            try RequestContext.repository.withValue(library)(storeImage(name, data))
            catch
              case failure: Throwable =>
                hasFailed.set(true)
                throw failure
        val writes = images.map((name, data) => writers.submit[Unit](() => write(name, data)))
        try writes.foreach(_.get())
        catch
          case failure: ExecutionException =>
            writers.shutdownNow()
            throw failure.getCause
          case interrupt: InterruptedException =>
            writers.shutdownNow()
            Thread.currentThread.interrupt()
            throw failed("store", images.head._1, interrupt)
    }

  private def put(name: String, body: RequestBody, describe: PutObjectRequest.Builder => Unit = _ => ()): Unit =
    val request = putOf(name, body).overrideConfiguration(limitsFor(body.optionalContentLength.get))
    describe(request)
    upload("store", name)(_.putObject(request.build(), body)): Unit

  private def putOf(name: String, body: RequestBody): PutObjectRequest.Builder =
    PutObjectRequest
      .builder()
      .bucket(store.bucket)
      .key(name)
      .contentMD5(checksumOf(name, body))

  /** Read ahead of the upload, so that a staged file that cannot be read is not taken for a failure of the Object store */
  private def checksumOf(name: String, body: RequestBody): String =
    try Using.resource(body.contentStreamProvider.newStream())(bytes => Base64.getEncoder.encodeToString(DigestUtils.md5(bytes)))
    catch case ex: IOException => throw StorageException(s"Error reading what is to be stored as $name: $ex")

  override protected def read(name: String): Array[Byte] = Using.resource(get(name))(_.readAllBytes())

  override protected def delete(name: String): Unit =
    ignoringMissing(call("delete", name)(_.deleteObject(_.bucket(store.bucket).key(name): Unit)): Unit)

  /** For a Library that is being created, whose files no gate stands before */
  private def deleteUngated(name: String): Unit =
    ignoringMissing(request("delete", name)(_.deleteObject(_.bucket(store.bucket).key(name): Unit)): Unit)

  /** Some services answer so when there is nothing to delete */
  private def ignoringMissing(delete: => Unit): Unit =
    try delete
    catch case _: NotFoundException => ()

  override def close(): Unit =
    client.close()
    http.close()

  private class RemoteOriginal(name: String, override val size: Long) extends OpenOriginal:
    override def stream(start: Long, length: Long): InputStream =
      if length == 0 then InputStream.nullInputStream()
      else
        try get(name, Some((start, length)))
        catch case _: NotFoundException => throw StorageException(s"$name was deleted from $described after it was opened")

    override def close(): Unit = ()

  /** The object, or the `(start, length)` of it that is asked for. A read that fails is a `StorageException`. */
  private def get(name: String, window: Option[(Long, Long)] = None): InputStream =
    val request = GetObjectRequest.builder().bucket(store.bucket).key(name)
    window.foreach((start, length) => request.range(s"bytes=$start-${start + length - 1}"))
    val answer = call("read", name)(_.getObject(request.build()))
    // None from a service that ignores the range or does not say how much it sends
    val length = Option(answer.response.contentLength).map(_.longValue).filter(sent => window.forall(_._2 == sent))
    if length.isEmpty then
      answer.abort()
      throw StorageException(s"Could not read $name from $described: it sends ${answer.response.contentLength} bytes for $window")
    Download(name, answer, length.get)

  private class Download(name: String, answer: ResponseInputStream[GetObjectResponse], private var left: Long)
    extends InputStream:
    override def read(): Int =
      val one = new Array[Byte](1)
      if read(one, 0, 1) < 0 then -1 else one(0) & 0xff

    override def read(bytes: Array[Byte], offset: Int, length: Int): Int =
      if length == 0 then 0
      else if left == 0 then -1
      else
        val count =
          try answer.read(bytes, offset, math.min(length, left).toInt)
          catch case failure @ (_: IOException | _: SdkException) => throw reported(name, failed("read", name, failure))
        if count < 0 then throw StorageException(s"$name from $described has ended $left bytes too soon")
        left -= count
        count

    /** Ends the connection where some is left, as the client would otherwise read it all to use the connection again */
    override def close(): Unit =
      try if left > 0 then answer.abort() else answer.close()
      // As on an interrupted thread. What was to be read has been read
      catch case _: IOException | _: SdkException => answer.abort()

  /**
   * Throws an `ObjectStoreException` unless the bucket has the Library's marker, and so is the one with its files, and the marker
   * names this server. Like [[prepare]], [[discard]] and [[takeOver]], it asks whatever state the Library is in.
   */
  def requireMarker(libraryId: String): Unit =
    val name = markerOf(libraryId)
    val content = markIn(name)
    if !content.get(FieldConst.ID).contains(libraryId) then
      throw ObjectStoreException(Reason.MarkerMissing, s"$name in $described is missing, or does not name the Library")
    val server = content.get(FieldConst.SystemMetadata.SERVER_ID)
    if !server.contains(app.service.system.serverId) then
      throw ObjectStoreException(Reason.OtherServer, s"$name in $described names ${server.fold("no server")("server " + _)}")

  /** Has the Library's marker name this server in place of another. Only a marker of the Library is written over. */
  def takeOver(libraryId: String): Unit =
    outsideTransaction {
      try requireMarker(libraryId)
      catch
        case failure: ObjectStoreException if failure.reason == Reason.OtherServer =>
          // The other server may have replaced the edited images that this server's rows name
          app.service.assetEdit.renderAllAgain(libraryId)
          mark(markerOf(libraryId), libraryId)
    }

  /**
   * For a Library that is being created: does with a test file all that the app asks of an Object store, and then leaves the
   * marker, which says that the bucket is the one with the Library's files. Where that fails, neither is left, unless it cannot
   * be deleted, which is logged.
   */
  def prepare(libraryId: String): Unit =
    outsideTransaction {
      val test = s"$libraryId/test.json"
      deletingOnFailure(test) {
        mark(test, libraryId)
        if !markIn(test).get(FieldConst.ID).contains(libraryId) then
          throw unfit(s"$test does not read as it was stored in $described")
        val listed = request("list", test)(_.listObjectsV2(_.bucket(store.bucket).prefix(test): Unit)).contents.asScala
        if !listed.exists(_.key == test) then throw unfit(s"$test is not among the files that $described lists")
        deleteUngated(test)
      }
      val marker = markerOf(libraryId)
      deletingOnFailure(marker)(mark(marker, libraryId))
    }

  /** Takes back the marker that [[prepare]] left */
  def discard(libraryId: String): Unit = outsideTransaction(deleteOrWarn(markerOf(libraryId)))

  private def deletingOnFailure(name: String)(work: => Unit): Unit =
    try work
    catch
      case NonFatal(failure) =>
        // An upload whose answer was lost may be stored all the same
        deleteOrWarn(name)
        throw failure

  private def deleteOrWarn(name: String): Unit =
    try deleteUngated(name)
    catch case failure: ObjectStoreException => logger.warn(s"$name may be left in the bucket. ${failure.msg}")

  private def unfit(problem: String): ObjectStoreException = ObjectStoreException(Reason.Other, problem)

  private def markerOf(libraryId: String): String = s"$libraryId/library.json"

  /**
   * Stores a file that names the Library and this server. Under the time limits of a request that uploads nothing, as somebody
   * waits.
   */
  private def mark(name: String, libraryId: String): Unit =
    val content = ujson.Obj(FieldConst.ID -> libraryId, FieldConst.SystemMetadata.SERVER_ID -> app.service.system.serverId)
    val body = RequestBody.fromString(ujson.write(content))
    request("store", name)(_.putObject(putOf(name, body).contentType("application/json").build(), body)): Unit

  /** What a file that [[mark]] stored says; empty where it is missing or is none */
  private def markIn(name: String): Map[String, String] =
    val content =
      try
        request("read", name) {
          _.getObject(
            GetObjectRequest.builder().bucket(store.bucket).key(name).build(),
            // Read within the time limits of the request, as what is read of a stream afterwards is not
            (_: GetObjectResponse, body: AbortableInputStream) => body.readNBytes(MAX_MARKER_BYTES)
          )
        }
      catch case _: NotFoundException => Array.emptyByteArray
    Try(ujson.read(content).obj.toMap).getOrElse(Map.empty).collect { case (key, ujson.Str(value)) => key -> value }

  /** A request of a Library that has to be Reachable: the one that `name`, which begins with its ID, is a file of */
  private def call[A](what: String, name: String)(ask: S3Client => A): A =
    gate.requireReachable(libraryOf(name))
    try request(what, name)(ask)
    catch case failure: ObjectStoreException => throw reported(name, failure)

  private def upload[A](what: String, name: String)(ask: S3Client => A): A =
    val answer = call(what, name)(ask)
    gate.stored(libraryOf(name))
    answer

  private def request[A](what: String, name: String)(ask: S3Client => A): A =
    try ask(client)
    catch
      case _: NoSuchKeyException => throw NotFoundException(s"Cannot find $name in $described")
      case NonFatal(failure) => throw failed(what, name, failure)

  private def failed(what: String, name: String, failure: Throwable): ObjectStoreException =
    ObjectStoreException(reasonOf(failure), s"Could not $what $name in $described: ${causeOf(failure)}")

  private def reported(name: String, failure: ObjectStoreException): ObjectStoreException =
    gate.requestFailed(libraryOf(name), failure.reason)
    failure

  /** Not the context's Library, as an original is streamed once the request's context is gone */
  private def libraryOf(name: String): String = name.takeWhile(_ != '/')

  private def described: String = s"bucket [${store.bucket}] of Object store [${store.name}]"
