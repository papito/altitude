package altitude.core.integration

import altitude.test.TestObjectStore
import org.scalatest.concurrent.Eventually
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span
import software.amazon.awssdk.services.s3.S3Client

import scala.jdk.CollectionConverters.*
import scala.util.Using

import altitude.core.models.Repository
import altitude.core.models.Storage
import altitude.core.service.filestore.ObjectStore
import altitude.core.service.filestore.StorageState

/** For a suite about a Library on an Object store: each test's Library is on one, and leaves nothing in the bucket */
trait OnObjectStore extends IntegrationTestCore {
  protected def objectStore: ObjectStore = testApp.objectStores(TestObjectStore.NAME)

  override def beforeEach(): Unit = {
    super.beforeEach()
    switchContextRepo(testContext.keepOnObjectStore(testContext.repository))
  }

  override def afterEach(): Unit =
    try
      inBucket {
        client =>
          for (library <- testContext.repositories; key <- keysOf(client, library.persistedId))
            client.deleteObject(_.bucket(objectStore.bucket).key(key): Unit)
      }
    finally super.afterEach()

  protected def soon[A](f: => A): A =
    Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(20, Millis)))(f)

  /** Whether the Library, the test's if none is given, has been found Unreachable */
  protected def isUnreachable(library: Repository = testContext.repository): Boolean =
    fileStores.stateOf(library).isInstanceOf[StorageState.Unreachable]

  /** A new Library that is created on the Object store */
  protected def addOnObjectStore(): Repository = testContext.persistRepository(Storage.OnObjectStore(TestObjectStore.NAME))

  /** The names of all that the bucket has of the test's Library, but for its marker */
  protected def objects: List[String] = objectsOf(testContext.repository)

  protected def objectsOf(library: Repository): List[String] =
    allOf(library.persistedId).filterNot(_ == markerOf(library))

  /** The names of all that the bucket has of the Library with the ID, the marker too */
  protected def allOf(libraryId: String): List[String] = inBucket(keysOf(_, libraryId))

  protected def markerOf(library: Repository): String = s"${library.persistedId}/library.json"

  /** Runs `f` with a client that knows nothing of the app */
  protected def inBucket[A](f: S3Client => A): A = Using.resource(TestObjectStore.client(objectStore))(f)

  private def keysOf(client: S3Client, libraryId: String): List[String] =
    client
      .listObjectsV2Paginator(_.bucket(objectStore.bucket).prefix(s"$libraryId/"): Unit)
      .contents
      .asScala
      .map(_.key)
      .toList
}
