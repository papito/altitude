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

import scala.annotation.tailrec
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
import altitude.core.models.OriginalFile
import altitude.core.util.DaemonThreads

object ObjectStoreService:
  // AWS refuses parts under 5 MB
  val PART_BYTES: Long = 16L * 1024 * 1024

  // S3 takes no more for one upload
  private val MAX_PARTS = 10000

  val REQUESTS_AT_ONCE = 8

  private val FILE_NAME = "file-name"

  // S3 takes 2 KB of metadata with an object, the names of its keys included
  private val MAX_FILE_NAME_BYTES = 1900

  private val MAX_MARKER_BYTES = 1000

  private val ATTEMPTS = 3

  private val CONNECT_LIMIT = Duration.ofSeconds(3)

  private val SILENCE_LIMIT = Duration.ofSeconds(30)

  // AWS can take minutes to put the parts of many GB together
  private val COMPLETION_LIMIT = Duration.ofMinutes(10)

  private val ATTEMPT_LIMIT = Duration.ofSeconds(5)
  private val CALL_LIMIT = Duration.ofSeconds(12)

  private val SLOWEST_BYTES_PER_SECOND = 32 * 1024

  def http(connections: Int): SdkHttpClient =
    Apache5HttpClient
      .builder()
      .maxConnections(connections)
      .connectionTimeout(CONNECT_LIMIT)
      .socketTimeout(SILENCE_LIMIT)
      .build()

  def clientOf(store: ObjectStore, http: SdkHttpClient): S3Client =
    val region = Region.of(store.region)
    S3Client
      .builder()
      .httpClient(http)
      .region(region)
      .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(store.accessKey, store.secretKey)))
      .forcePathStyle(store.isPathStyle)
      // Set for AWS too, all three: the SDK would take a missing one from the `AWS_` variables, `aws.` properties or ~/.aws of
      // other software, which could send photos elsewhere
      .endpointOverride(store.endpoint.getOrElse(URI(s"https://${S3Client.serviceMetadata.endpointFor(region)}")))
      .dualstackEnabled(false)
      .fipsEnabled(false)
      // Some S3-compatible services do not understand the SDK's own checksums, nor a body signed in chunks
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

  def markerOf(libraryId: String): String = s"$libraryId/library.json"

  def markIn(client: S3Client, bucket: String, name: String): Map[String, String] =
    val content = client.getObject(
      GetObjectRequest.builder().bucket(bucket).key(name).build(),
      // Read in here, as the SDK's time limits do not cover a stream that is read once the call has returned
      (_: GetObjectResponse, body: AbortableInputStream) => body.readNBytes(MAX_MARKER_BYTES)
    )
    Try(ujson.read(content).obj.toMap).getOrElse(Map.empty).collect { case (key, ujson.Str(value)) => key -> value }

  def checksumOf(name: String, body: RequestBody): String =
    try Using.resource(body.contentStreamProvider.newStream())(bytes => Base64.getEncoder.encodeToString(DigestUtils.md5(bytes)))
    catch case ex: IOException => throw StorageException(s"Error reading what is to be stored as $name: $ex")

  def limitsFor(uploadBytes: Long): AwsRequestOverrideConfiguration =
    val attempt = SILENCE_LIMIT.plusSeconds(uploadBytes / SLOWEST_BYTES_PER_SECOND)
    AwsRequestOverrideConfiguration.builder().apiCallAttemptTimeout(attempt).apiCallTimeout(attempt.multipliedBy(2)).build()

  private def metadataOf(fileName: String): java.util.Map[String, String] =
    // S3 sends metadata as HTTP headers, which hold only ASCII
    val encoded = fileName.codePoints.toArray.map(char => URLEncoder.encode(Character.toString(char), UTF_8).replace("+", "%20"))
    val fitting = encoded.scanLeft(0)(_ + _.length).lastIndexWhere(_ <= MAX_FILE_NAME_BYTES)
    java.util.Map.of(FILE_NAME, encoded.take(fitting).mkString)

  private class FilePart(file: Path, start: Long, length: Long) extends ContentStreamProvider with AutoCloseable:
    private var opened: Option[LocalOriginal] = None

    override def newStream(): InputStream =
      close()
      // Opened for each attempt: the SDK interrupts one that is over its time limit, which can close the channel
      val original = LocalOriginal(FileChannel.open(file, StandardOpenOption.READ))
      opened = Some(original)
      original.stream(start, length)

    override def close(): Unit =
      opened.foreach(_.close())
      opened = None

  def reasonOf(failure: Throwable): Reason =
    failure match
      case _ if Thread.currentThread.isInterrupted => Reason.Other
      case _: AbortedException => Reason.Other
      case _: NoSuchBucketException => Reason.BucketMissing
      case refusal: AwsServiceException if refusal.isThrottlingException => Reason.Throttled
      // AWS answers 400, not 403, to a request that is signed for another region than the bucket's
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

  def causeOf(failure: Throwable): String =
    failure match
      // Without the service's own message, which can have the access key in it
      case refusal: AwsServiceException =>
        val requestId = Option(refusal.requestId).map(id => s"(request ID $id)")
        ("it answered" :: refusal.statusCode.toString :: codeOf(refusal).toList ::: requestId.toList).mkString(" ")
      case other => other.toString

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

  private val client: S3Client = clientOf(store, http)

  override def openOriginal(original: OriginalFile): OpenOriginal =
    val name = nameOf(original)
    val length =
      try sizeOf(name)
      catch
        case missing: NotFoundException =>
          // The answer to a HEAD request has no body, which would tell a missing bucket from a missing object
          call("open", name)(_.headBucket(_.bucket(store.bucket): Unit))
          throw missing
    RemoteOriginal(name, length)

  private def sizeOf(name: String): Long =
    val answer = call("open", name)(_.headObject(_.bucket(store.bucket).key(name): Unit))
    Option(answer.contentLength).fold(throw unfit(s"$described does not say how large $name is"))(_.longValue)

  override def isOriginal(original: OriginalFile, file: Path): Boolean = false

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
        .mpuObjectSize(size)
        .overrideConfiguration(_.apiCallAttemptTimeout(COMPLETION_LIMIT).apiCallTimeout(COMPLETION_LIMIT): Unit)
        .build()
      try call("store", name)(_.completeMultipartUpload(completion)): Unit
      catch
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

  private def abort(name: String, uploadId: String): Unit =
    // The SDK sends nothing for an interrupted thread, and the parts would stay in the bucket unseen
    val wasInterrupted = Thread.interrupted()
    try
      call("abort the upload of", name) {
        _.abortMultipartUpload(_.bucket(store.bucket).key(name).uploadId(uploadId): Unit)
      }: Unit
    catch case NonFatal(failure) => logger.warn(s"Parts of an unfinished upload may be left in the bucket. ${failure.getMessage}")
    finally if wasInterrupted then Thread.currentThread.interrupt()

  override protected def storeImage(name: String, data: Array[Byte]): Unit = put(name, RequestBody.fromBytes(data))

  override protected def storeFaceImages(images: List[(String, Array[Byte])]): Unit = eachAtOnce(images)(storeImage(_, _))

  private def eachAtOnce[A](items: List[A])(work: A => Unit): Unit =
    val library = RequestContext.repository.value
    Using.resource(Executors.newFixedThreadPool(REQUESTS_AT_ONCE, DaemonThreads.named("object-store"))) {
      workers =>
        val hasFailed = AtomicBoolean()
        def run(item: A): Unit =
          if !hasFailed.get then
            try RequestContext.repository.withValue(library)(work(item))
            catch
              case failure: Throwable =>
                hasFailed.set(true)
                throw failure
        val runs = items.map(item => workers.submit[Unit](() => run(item)))
        try runs.foreach(_.get())
        catch
          case failure: ExecutionException =>
            workers.shutdownNow()
            throw failure.getCause
          case interrupt: InterruptedException =>
            workers.shutdownNow()
            Thread.currentThread.interrupt()
            throw ObjectStoreException(Reason.Other, s"Interrupted while using $described")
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

  override protected def read(name: String): Array[Byte] = Using.resource(get(name))(_.readAllBytes())

  override protected def delete(name: String): Unit =
    ignoringMissing(call("delete", name)(_.deleteObject(_.bucket(store.bucket).key(name): Unit)): Unit)

  private def deleteUngated(name: String): Unit =
    ignoringMissing(request("delete", name)(_.deleteObject(_.bucket(store.bucket).key(name): Unit)): Unit)

  private def ignoringMissing(delete: => Unit): Unit =
    try delete
    // AWS reports success when there is nothing to delete, but some services answer that it is not found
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

  private def get(name: String, window: Option[(Long, Long)] = None): InputStream =
    val request = GetObjectRequest.builder().bucket(store.bucket).key(name)
    window.foreach((start, length) => request.range(s"bytes=$start-${start + length - 1}"))
    val answer = call("read", name)(_.getObject(request.build()))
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

    override def close(): Unit =
      // On a close, the client reads all that is left, to use the connection again
      try if left > 0 then answer.abort() else answer.close()
      catch case _: IOException | _: SdkException => answer.abort()

  def requireMarker(libraryId: String): Unit =
    val name = markerOf(libraryId)
    val content = markIn(name)
    if !content.get(FieldConst.ID).contains(libraryId) then
      throw ObjectStoreException(Reason.MarkerMissing, s"$name in $described is missing, or does not name the Library")
    val server = content.get(FieldConst.SystemMetadata.SERVER_ID)
    if !server.contains(app.service.system.serverId) then
      throw ObjectStoreException(Reason.OtherServer, s"$name in $described names ${server.fold("no server")("server " + _)}")

  def takeOver(libraryId: String): Boolean =
    outsideTransaction {
      try
        requireMarker(libraryId)
        false
      catch
        case failure: ObjectStoreException if failure.reason == Reason.OtherServer =>
          mark(markerOf(libraryId), libraryId)
          true
    }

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

  def deleteAll(libraryId: String): Unit =
    val (prefix, marker) = (s"$libraryId/", markerOf(libraryId))

    @tailrec def deleteFrom(page: Option[String]): Unit =
      val listed = call("list", prefix) {
        _.listObjectsV2(_.bucket(store.bucket).prefix(prefix).continuationToken(page.orNull): Unit)
      }
      eachAtOnce(listed.contents.asScala.map(_.key).toList.filterNot(_ == marker))(delete)
      if listed.isTruncated then deleteFrom(Some(listed.nextContinuationToken))

    outsideTransaction {
      requireMarker(libraryId)
      deleteFrom(page = None)
    }

  def discard(libraryId: String): Unit = outsideTransaction(deleteOrWarn(markerOf(libraryId)))

  private def deletingOnFailure(name: String)(work: => Unit): Unit =
    try work
    catch
      case NonFatal(failure) =>
        deleteOrWarn(name)
        throw failure

  private def deleteOrWarn(name: String): Unit =
    try deleteUngated(name)
    catch case failure: ObjectStoreException => logger.warn(s"$name may be left in the bucket. ${failure.msg}")

  private def unfit(problem: String): ObjectStoreException = ObjectStoreException(Reason.Other, problem)

  private def mark(name: String, libraryId: String): Unit =
    val content = ujson.Obj(FieldConst.ID -> libraryId, FieldConst.SystemMetadata.SERVER_ID -> app.service.system.serverId)
    val body = RequestBody.fromString(ujson.write(content))
    request("store", name)(_.putObject(putOf(name, body).contentType("application/json").build(), body)): Unit

  private def markIn(name: String): Map[String, String] =
    try request("read", name)(ObjectStoreService.markIn(_, store.bucket, name))
    catch case _: NotFoundException => Map.empty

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

  private def libraryOf(name: String): String = name.takeWhile(_ != '/')

  private def described: String = s"bucket [${store.bucket}] of Object store [${store.name}]"
