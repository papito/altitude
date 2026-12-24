package altitude.test

import java.net.URI
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.S3Configuration

import altitude.core.service.filestore.ObjectStore

/** The Object store that the tests use */
object TestObjectStore {
  val NAME = "tests"

  private val VARIABLES =
    Seq("ENDPOINT", "REGION", "BUCKET", "ACCESS_KEY", "SECRET_KEY").map(name => s"ALTITUDE_TEST_OBJECT_STORE_$name")

  /**
   * The one that the environment variables name, all five of them, or the Garage of `compose.test.yaml` when none is set. A part
   * of them is refused: the tests would otherwise write to another store than the one meant.
   */
  def fromEnvironment(): ObjectStore =
    VARIABLES.map(name => sys.env.get(name).filter(_.nonEmpty)) match {
      case Seq(Some(endpoint), Some(region), Some(bucket), Some(accessKey), Some(secretKey)) =>
        of(endpoint, region, bucket, accessKey, secretKey)
      case values if values.forall(_.isEmpty) => garage
      case values =>
        val missing = VARIABLES.zip(values).collect { case (name, None) => name }.mkString(", ")
        throw IllegalStateException(s"The tests' Object store needs all of its variables or none. Missing: $missing")
    }

  /** One at a port where nothing listens, for the bundles that run without Docker */
  def closed: ObjectStore = like(garage, endpoint = Some("http://127.0.0.1:1"))

  /** The same Object store with another address, bucket or secret key */
  def like(
      store: ObjectStore,
      endpoint: Option[String] = None,
      bucket: Option[String] = None,
      secretKey: Option[String] = None): ObjectStore =
    of(
      endpoint.getOrElse(store.endpoint.get.toString),
      store.region,
      bucket.getOrElse(store.bucket),
      store.accessKey,
      secretKey.getOrElse(store.secretKey))

  /** A client of its own, to look at the bucket past the app. The caller closes it. */
  def client(store: ObjectStore): S3Client =
    S3Client
      .builder()
      .endpointOverride(store.endpoint.get)
      .region(Region.of(store.region))
      .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(store.accessKey, store.secretKey)))
      .forcePathStyle(true)
      // As the app's own: Garage refuses what the client puts into an upload by default
      .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
      .serviceConfiguration(S3Configuration.builder().chunkedEncodingEnabled(false).build())
      .build()

  private def of(endpoint: String, region: String, bucket: String, accessKey: String, secretKey: String) =
    ObjectStore(NAME, Some(URI.create(endpoint)), region, bucket, accessKey, secretKey, isPathStyle = true)

  private def garage = of(
    endpoint = "http://127.0.0.1:13900",
    region = "garage",
    bucket = "altitude-test",
    accessKey = "GK616c7469747564652d746573",
    secretKey = "616c7469747564652d746573742d6f626a6563742d73746f72652d6b65792121"
  )
}
