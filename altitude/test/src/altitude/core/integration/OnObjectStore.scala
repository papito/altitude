package altitude.core.integration

import altitude.test.TestObjectStore
import software.amazon.awssdk.services.s3.S3Client

import scala.jdk.CollectionConverters.*
import scala.util.Using

import altitude.core.service.filestore.ObjectStore

/** For a suite about a Library on an Object store: each test's Library is on one, and leaves nothing in the bucket */
trait OnObjectStore extends IntegrationTestCore {
  protected def objectStore: ObjectStore = testApp.objectStores(TestObjectStore.NAME)

  override def beforeEach(): Unit = {
    super.beforeEach()
    switchContextRepo(testContext.keepOnObjectStore(testContext.repository, TestObjectStore.NAME))
  }

  override def afterEach(): Unit =
    try
      inBucket {
        client =>
          for (library <- testContext.repositories; key <- keysOf(client, library.persistedId))
            client.deleteObject(_.bucket(objectStore.bucket).key(key): Unit)
      }
    finally super.afterEach()

  /** The names of all that the bucket has of the test's Library */
  protected def objects: List[String] = inBucket(keysOf(_, testContext.repository.persistedId))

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
