package altitude.core.controller

import altitude.test.IntegrationTestUtil
import altitude.test.InterceptedHttp
import altitude.test.LoggedLine
import altitude.test.TestContext
import altitude.test.TestRawFiles
import altitude.test.TestVideos
import ch.qos.logback.classic.{ Level, Logger }
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PrintStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.{ Files, Path }
import java.nio.file.attribute.FileTime
import java.time.Instant
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.must.Matchers.{ endWith, include, not, startWith }
import org.scalatest.matchers.should.Matchers.{ should, shouldBe }
import org.slf4j.LoggerFactory
import software.amazon.awssdk.http.SdkHttpMethod

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*

import altitude.core.{ App, Const, FieldConst, RequestContext, Urls }
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.{ AccountType, Asset, EditRecipe, ExternalFolder, Face, ImportAsset, Permissions, Person, RawFormat }
import altitude.core.routes.decorators
import altitude.core.util.RawFile

@DoNotDiscover class ContentViewControllerTests extends ControllerTestCore {

  test("Content requires login and access to the Library") {

    /**
     * Setup:
     *
     * A logged-in user's repository with images/1.jpg imported, and a second user's repository with images/2.jpg imported.
     *
     * Assertions:
     *
     * Without a cookie, a preview request is redirected to login. With it, the user's own preview is served and the other user's
     * is a 404.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    val importedAsset: Asset = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/1.jpg"))
    login()

    val stranger = testContext.persistUser()
    val strangersRepo = testContext.persistRepository()
    testContext.grant(stranger, strangersRepo)
    testApp.service.repository.switchContextToRepository(strangersRepo)
    testApp.service.user.switchContextToUser(stranger)
    val foreign: Asset = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/2.jpg"))

    withServer(App) {
      host =>
        val anonymous = requests.get(previewUrl(host, repoId, importedAsset.persistedId), maxRedirects = 0, check = false)
        anonymous.statusCode shouldBe 302
        anonymous.headers("location").head should startWith("/login")

        requests
          .get(previewUrl(host, repoId, importedAsset.persistedId), cookies = testContext.cookies)
          .statusCode shouldBe 200

        requests
          .get(previewUrl(host, strangersRepo.persistedId, foreign.persistedId), cookies = testContext.cookies, check = false)
          .statusCode shouldBe 404
    }
  }

  test("Originals, Previews and Face images from another Library return 404 even with a signature") {

    /**
     * Setup:
     *
     * A logged-in user's repository, and a second repository of theirs holding an image with a Person's Face, its files stored.
     *
     * Assertions:
     *
     * Through the first repository, the original, the preview and the Face's image are plain-text 404s, with the cookie and by a
     * signed URL alike. Through the second they are served.
     */
    val repo = testContext.persistRepository()
    val repoId = repo.persistedId
    login()

    val otherRepo = testContext.persistRepository()
    testContext.grant(testContext.user, otherRepo)
    testApp.service.repository.switchContextToRepository(otherRepo)
    val foreign = testContext.persistAsset(repository = Some(otherRepo))
    val person = testApp.service.person.addPerson(altitude.core.models.Person())
    val face = testContext.addTestFace(person, foreign, altitude.test.TestContext.unitVector(1), withFiles = true)
    testApp.service.repository.switchContextToRepository(repo)

    withServer(App) {
      host =>
        val items = List(
          Const.DataStore.FILE -> foreign.persistedId,
          Const.DataStore.PREVIEW -> foreign.persistedId,
          Const.DataStore.FACE -> face.persistedId)

        for ((dataType, itemId) <- items) withClue(s"[$dataType]: ") {
          val own = requests.get(contentUrl(host, otherRepo.persistedId, dataType, itemId), cookies = testContext.cookies)
          own.statusCode shouldBe 200

          for (
            response <- List(
              requests.get(contentUrl(host, repoId, dataType, itemId), cookies = testContext.cookies, check = false),
              requests.get(signedUrl(host, repoId, dataType, itemId), check = false)
            )
          ) {
            response.statusCode shouldBe 404
            response.headers("content-type") shouldBe Seq("text/plain")
            response.text() shouldBe "Not found"
          }
        }
    }
  }

  test("An invalid item UUID returns 400, and an unknown item returns an uncached 404") {

    /**
     * Setup:
     *
     * A logged-in user's repository with images/2.jpg imported, its stored preview and original then deleted from disk.
     *
     * Assertions:
     *
     * A non-UUID item ID is a plain-text 400 for every data type. An unknown UUID, a preview or original whose file is gone, and
     * an unknown data type are plain-text 404s. Each says that it must not be cached.
     *
     * Edge cases:
     *
     * A path traversal attempt as the item ID.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    val gone: Asset = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/2.jpg"))
    testApp.service.fileStore.purgeAssetById(gone.persistedId)
    login()

    withServer(App) {
      host =>
        def get(url: String): requests.Response = requests.get(url, cookies = testContext.cookies, check = false)

        Seq(Const.DataStore.PREVIEW, Const.DataStore.FILE, Const.DataStore.FACE).foreach {
          dataType =>
            withClue(dataType) {
              Seq("not-a-uuid", "..%2F..%2Fsecret").foreach {
                itemId =>
                  val response = get(contentUrl(host, repoId, dataType, itemId))
                  assertUncached(response, 400)
                  response.text() shouldBe Const.Msg.Err.VALUE_NOT_A_UUID
              }
              assertUncached(get(contentUrl(host, repoId, dataType, BaseDao.genId)), 404)
            }
        }

        assertUncached(get(previewUrl(host, repoId, gone.persistedId)), 404)
        assertUncached(get(fileUrl(host, repoId, gone.persistedId)), 404)
        assertUncached(get(contentUrl(host, repoId, "unknown", BaseDao.genId)), 404)
    }
  }

  test("Previews, Face images and originals are cached indefinitely, served without MIME sniffing and sandboxed") {

    /**
     * Setup:
     *
     * A logged-in user's repository with people/woman-at-desk.jpg imported, in which the import detects a face.
     *
     * Assertions:
     *
     * The preview, face and file routes answer with a private, year-long, immutable Cache-Control, since the bytes under a
     * content URL never change, and with nosniff and a sandbox CSP, since an original is a user's upload served on the app's
     * origin.
     *
     * Edge cases:
     *
     * A 206 window of the original, and a 416 for a range past its end.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId

    val importedAsset: Asset =
      testContext.addImportAsset(IntegrationTestUtil.getImportAsset("people/woman-at-desk.jpg"))
    val face: Face = testApp.service.person.getAssetFaces(importedAsset.persistedId).head

    login()

    withServer(App) {
      host =>
        def get(url: String, headers: Map[String, String] = Map.empty): requests.Response =
          requests.get(url, headers = headers, cookies = testContext.cookies, check = false)

        Seq(
          200 -> get(previewUrl(host, repoId, importedAsset.persistedId)),
          200 -> get(faceUrl(host, repoId, face.persistedId)),
          200 -> get(fileUrl(host, repoId, importedAsset.persistedId)),
          206 -> get(fileUrl(host, repoId, importedAsset.persistedId), Map("Range" -> "bytes=0-99")),
          416 -> get(fileUrl(host, repoId, importedAsset.persistedId), Map("Range" -> s"bytes=${importedAsset.sizeBytes}-"))
        ).foreach {
          case (status, response) =>
            withClue(response.url) {
              response.statusCode shouldBe status
              response.headers("cache-control") shouldBe Seq("private, max-age=31536000, immutable")
              response.headers("x-content-type-options") shouldBe Seq("nosniff")
              response.headers("content-security-policy") shouldBe Seq("sandbox")
            }
        }
    }
  }

  test("Only an original is served inline under its own filename") {

    /**
     * Setup:
     *
     * A logged-in user's repository with people/woman-at-desk.jpg imported under a file name with non-ASCII characters, spaces, a
     * double quote and a backslash, in which the import detects a face.
     *
     * Assertions:
     *
     * The whole original and a 206 window carry an inline Content-Disposition naming the file twice: as ASCII with non-ASCII
     * characters, the quote and the backslash replaced, and as RFC 5987 UTF-8. The preview and the face carry none.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId

    val fixture = IntegrationTestUtil.getImportAsset("people/woman-at-desk.jpg")
    val importAsset = ImportAsset("""Crème brûlée "ben"\1.jpg""", fixture.path)
    val importedAsset: Asset = testContext.addImportAsset(importAsset)
    val face: Face = testApp.service.person.getAssetFaces(importedAsset.persistedId).head

    login()

    withServer(App) {
      host =>
        val disposition =
          """inline; filename="Cr_me br_l_e _ben__1.jpg"; filename*=UTF-8''Cr%C3%A8me%20br%C3%BBl%C3%A9e%20%22ben%22%5C1.jpg"""

        val whole = requests.get(fileUrl(host, repoId, importedAsset.persistedId), cookies = testContext.cookies)
        whole.statusCode shouldBe 200
        whole.headers("content-disposition") shouldBe Seq(disposition)

        val window =
          requests.get(
            fileUrl(host, repoId, importedAsset.persistedId),
            headers = Map("Range" -> "bytes=0-99"),
            cookies = testContext.cookies)
        window.statusCode shouldBe 206
        window.headers("content-disposition") shouldBe Seq(disposition)

        Seq(previewUrl(host, repoId, importedAsset.persistedId), faceUrl(host, repoId, face.persistedId)).foreach {
          url => requests.get(url, cookies = testContext.cookies).headers.contains("content-disposition") shouldBe false
        }
    }
  }

  test("A signed URL serves Previews, Face images and originals without login, just as a logged-in request does") {

    /**
     * Setup:
     *
     * A user's repository with people/woman-at-desk.jpg imported, in which the import detects a face. Each item is requested by a
     * signed URL without a cookie, and by its plain URL with the cookie.
     *
     * Assertions:
     *
     * The preview, the face, the whole original and a 206 window are served to the signed request with the same status, bytes and
     * content headers as the logged-in one.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId

    val importedAsset: Asset =
      testContext.addImportAsset(IntegrationTestUtil.getImportAsset("people/woman-at-desk.jpg"))
    val face: Face = testApp.service.person.getAssetFaces(importedAsset.persistedId).head

    login()

    withServer(App) {
      host =>
        val contentHeaders = Seq(
          "content-type",
          "content-length",
          "content-range",
          "accept-ranges",
          "cache-control",
          "x-content-type-options",
          "content-security-policy",
          "content-disposition"
        )

        Seq(
          (200, Const.DataStore.PREVIEW, importedAsset.persistedId, Map.empty[String, String]),
          (200, Const.DataStore.FACE, face.persistedId, Map.empty[String, String]),
          (200, Const.DataStore.FILE, importedAsset.persistedId, Map.empty[String, String]),
          (206, Const.DataStore.FILE, importedAsset.persistedId, Map("Range" -> "bytes=0-99"))
        ).foreach {
          case (status, dataType, itemId, headers) =>
            withClue(s"$dataType $headers") {
              val signed =
                requests.get(signedUrl(host, repoId, dataType, itemId), headers = headers, maxRedirects = 0, check = false)
              val loggedIn =
                requests.get(contentUrl(host, repoId, dataType, itemId), headers = headers, cookies = testContext.cookies)

              signed.statusCode shouldBe status
              loggedIn.statusCode shouldBe status
              contentHeaders.foreach(name => withClue(name)(signed.headers.get(name) shouldBe loggedIn.headers.get(name)))
              signed.bytes shouldBe loggedIn.bytes
            }
        }
    }
  }

  test("A signed URL with a changed expiry, an invalid signature or an expired timestamp returns an uncached 403") {

    /**
     * Setup:
     *
     * A user's repository with images/1.jpg imported, its preview requested by signed URLs without a cookie.
     *
     * Assertions:
     *
     * A moved expiry, a changed signature character and a past expiry are each a plain-text 403 with no Cache-Control, all with
     * one body, so a refusal does not say which it was.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    val importedAsset: Asset = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/1.jpg"))

    withServer(App) {
      host =>
        val path = contentPath(repoId, Const.DataStore.PREVIEW, importedAsset.persistedId)
        val exp = Instant.now.plusSeconds(3600).getEpochSecond
        val sig = signature(App.altitude.service.contentSigner.sign(path, Instant.ofEpochSecond(exp)))
        val changedSig = (if sig.head == 'A' then 'B' else 'A') +: sig.tail

        val refusals = Seq(
          s"$host$path?exp=${exp + 1}&sig=$sig",
          s"$host$path?exp=$exp&sig=$changedSig",
          signedUrl(host, repoId, Const.DataStore.PREVIEW, importedAsset.persistedId, Instant.now.minusSeconds(60))
        ).map(url => requests.get(url, maxRedirects = 0, check = false))

        refusals.foreach {
          response =>
            withClue(response.url) {
              response.statusCode shouldBe 403
              response.contentType.head should startWith("text/plain")
              response.headers.contains("cache-control") shouldBe false
            }
        }
        refusals.map(_.text()).distinct.size shouldBe 1
    }
  }

  test("A signature for one item opens neither another item nor the same item as another data type") {

    /**
     * Setup:
     *
     * A user's repository with images/1.jpg and images/2.jpg imported, the first asset's preview signed.
     *
     * Assertions:
     *
     * The signature's exp and sig on the second asset's preview path, or on the first asset's file path, are 403s: the signature
     * covers the path, which names one item of one data type.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    val signedAsset: Asset = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/1.jpg"))
    val otherAsset: Asset = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/2.jpg"))

    withServer(App) {
      host =>
        val signed = signedUrl(host, repoId, Const.DataStore.PREVIEW, signedAsset.persistedId)
        val query = signed.substring(signed.indexOf('?'))

        Seq(
          previewUrl(host, repoId, otherAsset.persistedId),
          fileUrl(host, repoId, signedAsset.persistedId)
        ).foreach {
          url =>
            withClue(url) {
              requests.get(url + query, maxRedirects = 0, check = false).statusCode shouldBe 403
            }
        }
    }
  }

  test("A request with only exp or sig follows the normal session rules") {

    /**
     * Setup:
     *
     * A logged-in user's repository with images/1.jpg imported, its preview requested with only the exp, then only the sig, of a
     * valid signed URL.
     *
     * Assertions:
     *
     * Without a cookie each is redirected to login, as an unsigned request is. With the cookie each is served: the lone parameter
     * is not an unknown argument.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    val importedAsset: Asset = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/1.jpg"))

    login()

    withServer(App) {
      host =>
        val path = contentPath(repoId, Const.DataStore.PREVIEW, importedAsset.persistedId)
        val signed = App.altitude.service.contentSigner.sign(path, Instant.now.plusSeconds(3600))
        val exp = signed.substring(signed.indexOf("exp=")).takeWhile(_ != '&')

        Seq(s"$host$path?$exp", s"$host$path?sig=${signature(signed)}").foreach {
          url =>
            withClue(url) {
              val anonymous = requests.get(url, maxRedirects = 0, check = false)
              anonymous.statusCode shouldBe 302
              anonymous.headers("location").head should startWith("/login")

              requests.get(url, cookies = testContext.cookies, check = false).statusCode shouldBe 200
            }
        }
    }
  }

  test("A signed URL for an unknown Library returns 404") {

    /**
     * Setup:
     *
     * A preview path naming a random repository and a random item, signed by the server's signer.
     *
     * Assertions:
     *
     * The signed URL, without a cookie, is a plain-text 404.
     */
    withServer(App) {
      host =>
        val response =
          requests.get(signedUrl(host, BaseDao.genId, Const.DataStore.PREVIEW, BaseDao.genId), maxRedirects = 0, check = false)
        response.statusCode shouldBe 404
        response.contentType.head should startWith("text/plain")
    }
  }

  test("A request with exp and sig is authorized solely by the signature") {

    /**
     * Setup:
     *
     * A logged-in user's repository with images/1.jpg imported, and a second user's repository with images/2.jpg imported.
     *
     * Assertions:
     *
     * A valid signed URL for the second user's preview is served despite the first user's cookie, which alone would be a 404. The
     * first user's own preview with a changed signature is a 403 despite their cookie, which alone would serve it.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    val ownAsset: Asset = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/1.jpg"))
    login()

    val stranger = testContext.persistUser()
    val strangersRepo = testContext.persistRepository()
    testContext.grant(stranger, strangersRepo)
    testApp.service.repository.switchContextToRepository(strangersRepo)
    testApp.service.user.switchContextToUser(stranger)
    val foreign: Asset = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/2.jpg"))

    withServer(App) {
      host =>
        def get(url: String): requests.Response =
          requests.get(url, cookies = testContext.cookies, maxRedirects = 0, check = false)

        get(signedUrl(host, strangersRepo.persistedId, Const.DataStore.PREVIEW, foreign.persistedId)).statusCode shouldBe 200

        val signed = signedUrl(host, repoId, Const.DataStore.PREVIEW, ownAsset.persistedId)
        val sig = signature(signed)
        val changedSig = (if sig.head == 'A' then 'B' else 'A') +: sig.tail
        get(signed.stripSuffix(sig) + changedSig).statusCode shouldBe 403
    }
  }

  test("A rejected signature logs the original request path so encoded line breaks cannot forge log lines") {

    /**
     * Setup:
     *
     * Anonymous preview requests whose repository ID carries a percent-encoded CR LF and a fake log line, one with a wrong
     * signature and one with a past expiry.
     *
     * Assertions:
     *
     * Both are 403s, and each refusal is logged with the path still percent-encoded, so no log line carries a line break.
     */
    withServer(App) {
      host =>
        val path = s"/${Const.DataStore.CONTENT}/r/x%0D%0AFORGED/${Const.DataStore.PREVIEW}/${BaseDao.genId}"

        val logged = decoratorsLogged {
          Seq(Instant.now.plusSeconds(3600), Instant.now.minusSeconds(60)).foreach {
            expiresAt =>
              requests
                .get(s"$host$path?exp=${expiresAt.getEpochSecond}&sig=x", maxRedirects = 0, check = false)
                .statusCode shouldBe 403
          }
        }

        logged.count(message => message.startsWith("Signed URL for [") && message.contains("x%0D%0AFORGED")) shouldBe 2
        logged.exists(message => message.contains('\n') || message.contains('\r')) shouldBe false
    }
  }

  test("Previews are served uncompressed even when the client accepts gzip") {

    /**
     * Setup:
     *
     * A logged-in user's repository with images/1.jpg imported, its preview requested with different Accept-Encoding headers.
     *
     * Assertions:
     *
     * The preview is sent uncompressed whatever the client accepts: an image is compressed already.
     *
     * Edge cases:
     *
     * gzip alone, in a list with and without a space after the comma, with a quality weight, in upper case, and identity.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId

    val importAsset = IntegrationTestUtil.getImportAsset("images/1.jpg")
    val importedAsset: Asset = testContext.addImportAsset(importAsset)

    login()

    withServer(App) {
      host =>
        Seq("gzip", "gzip,deflate", "deflate, gzip", "gzip;q=1.0, deflate", "GZIP", "identity").foreach {
          acceptEncoding =>
            withClue(acceptEncoding) {
              val response = requests.get(
                previewUrl(host, repoId, importedAsset.persistedId),
                headers = Map("Accept-Encoding" -> acceptEncoding),
                cookies = testContext.cookies
              )
              response.headers.contains("content-encoding") shouldBe false
            }
        }
    }
  }

  test("The search results fragment is gzipped for a client that accepts gzip, and plain for one that does not") {

    /**
     * Setup:
     *
     * A logged-in user's repository.
     *
     * Assertions:
     *
     * The search results fragment is gzipped for a client that accepts gzip, and plain for one that accepts identity only.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId

    login()

    withServer(App) {
      host =>
        def searchResults(acceptEncoding: String) = requests.get(
          s"$host/htmx/search/r/$repoId",
          headers = Map("Accept-Encoding" -> acceptEncoding),
          cookies = testContext.cookies
        )

        val gzipped = searchResults("gzip")
        gzipped.statusCode shouldBe 200
        gzipped.contentType.head should startWith("text/html")
        gzipped.headers("content-encoding") shouldBe Seq("gzip")
        searchResults("identity").headers.contains("content-encoding") shouldBe false
    }
  }

  test("The full original is served with its detected media type and support for byte ranges") {

    /**
     * Setup:
     *
     * A logged-in user's repository with images/1.jpg imported.
     *
     * Assertions:
     *
     * The file route sends the stored original byte for byte, with its full length, typed as the detected JPEG, and offers byte
     * ranges.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId

    val importAsset = IntegrationTestUtil.getImportAsset("images/1.jpg")
    val importedAsset: Asset = testContext.addImportAsset(importAsset)

    login()

    withServer(App) {
      host =>
        val response = requests.get(fileUrl(host, repoId, importedAsset.persistedId), cookies = testContext.cookies)
        response.statusCode shouldBe 200
        response.contentType.head should startWith("image/jpeg")
        response.headers("accept-ranges") shouldBe Seq("bytes")
        response.headers("content-length") shouldBe Seq(importedAsset.sizeBytes.toString)
        response.bytes shouldBe importAsset.bytes
    }
  }

  test("A valid byte range returns an uncompressed 206 and a range past the end returns 416") {

    /**
     * Setup:
     *
     * A logged-in user's repository with images/1.jpg imported, its file requested with Range headers by a client that also
     * accepts gzip.
     *
     * Assertions:
     *
     * A satisfiable range is a 206 of exactly that window, with a matching Content-Range and length and no compression. A range
     * starting at or past the end is a 416 naming the file's size.
     *
     * Edge cases:
     *
     * An open-ended range, a suffix range, a start exactly at the size, and positions too long for a Long: such a start is past
     * the end, and such a suffix covers the whole file.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId

    val importAsset = IntegrationTestUtil.getImportAsset("images/1.jpg")
    val importedAsset: Asset = testContext.addImportAsset(importAsset)
    val size = importedAsset.sizeBytes

    login()

    withServer(App) {
      host =>
        def range(value: String) = requests.get(
          fileUrl(host, repoId, importedAsset.persistedId),
          headers = Map("Range" -> value, "Accept-Encoding" -> "gzip"),
          cookies = testContext.cookies,
          check = false)

        val first = range("bytes=0-99")
        first.statusCode shouldBe 206
        first.headers("content-range") shouldBe Seq(s"bytes 0-99/$size")
        first.headers("content-length") shouldBe Seq("100")
        first.headers.contains("content-encoding") shouldBe false
        first.bytes shouldBe importAsset.bytes.take(100)

        val tail = range(s"bytes=${size - 10}-")
        tail.statusCode shouldBe 206
        tail.headers("content-range") shouldBe Seq(s"bytes ${size - 10}-${size - 1}/$size")
        tail.bytes shouldBe importAsset.bytes.takeRight(10)

        val last = range("bytes=-10")
        last.statusCode shouldBe 206
        last.bytes shouldBe importAsset.bytes.takeRight(10)

        val pastTheEnd = range(s"bytes=$size-")
        pastTheEnd.statusCode shouldBe 416
        pastTheEnd.headers("content-range") shouldBe Seq(s"bytes */$size")

        // A position too long for a Long is past the end too, not a server error
        range("bytes=99999999999999999999-").statusCode shouldBe 416
        val lastTooMany = range("bytes=-99999999999999999999")
        lastTooMany.statusCode shouldBe 206
        lastTooMany.bytes shouldBe importAsset.bytes
    }
  }

  test("An External asset's original supports byte ranges and returns 404 when its file is gone") {

    /**
     * Setup:
     *
     * A Library with an External folder, whose directory has a photo in "2026" and a video, both imported. A logged-in user and a
     * Guest with access to the Library.
     *
     * Assertions:
     *
     * The user, the Guest and a signed URL with no login get the photo's bytes, whole, typed as detected and under its own name.
     * The video is served in windows as any other: one at its start, one at its end, and a 416 past it.
     *
     * Once the two files are gone, each original is a plain-text 404 that names nothing of the directory and is not cached, whole
     * or in a range, while the Previews are served as before.
     *
     * Edge cases:
     *
     * Only the asset's ID names the file in a request: the ID of the External folder's record of it is an unknown item, and its
     * path is not an ID.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    val guest = testContext.persistUser(Some(testContext.makeUser().copy(accountType = AccountType.Guest)))
    testContext.grant(guest, library, Permissions.none)
    val archive = addExternalFolder("Archive")
    val dir = java.nio.file.Path.of(archive.path)
    java.nio.file.Files.createDirectory(dir.resolve("2026"))
    val photoFile =
      java.nio.file.Files.copy(IntegrationTestUtil.getImportAsset("images/1.jpg").path, dir.resolve("2026/beach.jpg"))
    val clipFile = java.nio.file.Files
      .move(TestVideos.clip(Seq(TestVideos.person("woman-in-park.jpg", seconds = 1))), dir.resolve("clip.mp4"))

    try {
      val List(photo, clip) =
        testContext.importExternal(archive, "2026/beach.jpg", "clip.mp4").map(_.left.toOption.get): @unchecked
      val fileIds = testContext.externalMemory(archive).map(_.persistedId)
      val (photoBytes, clipBytes) = (java.nio.file.Files.readAllBytes(photoFile), java.nio.file.Files.readAllBytes(clipFile))

      withServer(App) {
        host =>
          val user = cookiesOf(host, testContext.persistUser(Some(testContext.makeAdminUser())))
          def get(url: String, range: Option[String] = None): requests.Response =
            requests.get(url, headers = range.map("Range" -> _).toMap, cookies = user, check = false)

          val whole = List(
            get(fileUrl(host, repoId, photo.persistedId)),
            requests.get(fileUrl(host, repoId, photo.persistedId), cookies = cookiesOf(host, guest)),
            requests.get(signedUrl(host, repoId, Const.DataStore.FILE, photo.persistedId))
          )
          whole.foreach {
            response =>
              response.statusCode shouldBe 200
              response.contentType.head should startWith("image/jpeg")
              response.headers("content-disposition").head should startWith("inline; filename=\"beach.jpg\"")
              response.bytes shouldBe photoBytes
          }

          val clipUrl = fileUrl(host, repoId, clip.persistedId)
          val first = get(clipUrl, Some("bytes=0-99"))
          (first.statusCode, first.headers("content-range")) shouldBe (206, Seq(s"bytes 0-99/${clipBytes.length}"))
          first.contentType.head should startWith(clip.assetType.mime)
          first.bytes shouldBe clipBytes.take(100)
          get(clipUrl, Some("bytes=-10")).bytes shouldBe clipBytes.takeRight(10)
          get(clipUrl, Some(s"bytes=${clipBytes.length}-")).statusCode shouldBe 416

          fileIds.foreach(id => get(fileUrl(host, repoId, id)).statusCode shouldBe 404)
          get(fileUrl(host, repoId, "2026%2Fbeach.jpg")).statusCode shouldBe 400

          List(photoFile, clipFile).foreach(java.nio.file.Files.delete)
          for (asset <- List(photo, clip); range <- List(None, Some("bytes=0-99"))) {
            val gone = get(fileUrl(host, repoId, asset.persistedId), range)
            assertUncached(gone, 404)
            gone.text() shouldBe "Not found"
            get(previewUrl(host, repoId, asset.persistedId)).statusCode shouldBe 200
          }
      }
    } finally org.apache.commons.io.FileUtils.cleanDirectory(dir.toFile)
  }

  /** Puts `bytes` in the file of an External folder's directory and scans until everything derived from the file is rebuilt */
  private def rewrite(externalFolder: ExternalFolder, relPath: String, bytes: Array[Byte]): Unit = {
    val path = Path.of(externalFolder.path, relPath)
    Files.write(path, bytes)
    // A different time than the file had, however the file system rounds it
    Files.setLastModifiedTime(path, FileTime.from(Instant.now.minusSeconds(scala.util.Random.between(1000, 1_000_000))))
    for (_ <- 1 to 2) {
      Await.result(testApp.service.externalFolder.scan(externalFolder.persistedId), 60.seconds)
      eventually(testContext.isExternalFolderWorking(externalFolder.persistedId) shouldBe false)
      testContext.letExternalFilesRest()
    }
  }

  private def png(size: Int): Array[Byte] = IntegrationTestUtil.generateRandomImagBytesBgr(size)

  /**
   * Imports a photo of the External folder, beside two others: if it were the only one, rewriting it would rewrite most of the
   * folder, which an Admin is asked about
   */
  private def importedPhoto(externalFolder: ExternalFolder, bytes: Array[Byte]): Asset = {
    val files = List("photo.png" -> bytes, "second.png" -> png(60), "third.png" -> png(61))
    for ((name, content) <- files) Files.write(Path.of(externalFolder.path, name), content)
    testContext.importExternal(externalFolder, files.map(_._1)*).head.left.toOption.get
  }

  test("An External asset's original is revalidated by checksum, and a range request requires the same content") {

    /**
     * Setup:
     *
     * An External folder with a photo among others, imported, and an asset of the Library's own. The photo is asked for with the
     * tags that a browser may hold, and in ranges; then the file is touched, then rewritten with another picture and scanned.
     *
     * Assertions:
     *
     * The photo is answered with its checksum as the `ETag`, to be revalidated each time, and the usual content headers. A
     * browser that holds it gets a 304 with the same headers and no body, also when the tag is one of several, weak or `*`.
     * Another tag gets the photo.
     *
     * A range is a 206 without `If-Range` or with the content's tag in it. With another tag, a weak one or a date it is the whole
     * photo, so that no browser joins two contents.
     *
     * A file changed since the last scan has no tag and is sent whole whatever tag is held. Once its asset is refreshed, the old
     * tag gets the new photo, with its own tag.
     *
     * Edge cases:
     *
     * The Library's own original has no `ETag` and is cached indefinitely, and a range of it is a 206 whatever `If-Range` says. A
     * Guest and a signed URL get the same answers as the user.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    val guest = testContext.persistUser(Some(testContext.makeUser().copy(accountType = AccountType.Guest)))
    testContext.grant(guest, library, Permissions.none)
    val own = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/2.jpg"))
    val archive = addExternalFolder("Archive")
    val file = Path.of(archive.path, "photo.png")
    val before = png(80)

    try {
      val photo = importedPhoto(archive, before)

      withServer(App) {
        host =>
          val user = cookiesOf(host, testContext.persistUser(Some(testContext.makeAdminUser())))
          def get(asset: Asset, headers: (String, String)*): requests.Response =
            requests.get(fileUrl(host, repoId, asset.persistedId), headers = headers.toMap, cookies = user, check = false)
          def isWhole(response: requests.Response, bytes: Array[Byte]): Unit = {
            response.statusCode shouldBe 200
            response.bytes shouldBe bytes
          }
          def isRevalidated(response: requests.Response, tag: Option[String]): Unit = {
            response.headers.get("etag") shouldBe tag.map(Seq(_))
            response.headers("cache-control") shouldBe Seq("private, no-cache")
            response.headers("x-content-type-options") shouldBe Seq("nosniff")
            response.headers("content-security-policy") shouldBe Seq("sandbox")
          }

          val tag = s"\"${photo.checksum}\""
          val first = get(photo)
          isWhole(first, before)
          isRevalidated(first, Some(tag))
          for (held <- List(tag, s"W/$tag", s"\"another\", $tag", "*")) withClue(s"$held: ") {
            val same = get(photo, "If-None-Match" -> held)
            (same.statusCode, same.bytes.length) shouldBe (304, 0)
            isRevalidated(same, Some(tag))
          }
          isWhole(get(photo, "If-None-Match" -> "\"another\""), before)
          val shared = List(
            requests.get(fileUrl(host, repoId, photo.persistedId), cookies = cookiesOf(host, guest)),
            requests.get(signedUrl(host, repoId, Const.DataStore.FILE, photo.persistedId))
          )
          shared.foreach(isRevalidated(_, Some(tag)))

          val range = "Range" -> "bytes=10-19"
          for (headers <- List(Seq(range), Seq(range, "If-Range" -> tag))) {
            val part = get(photo, headers*)
            (part.statusCode, part.headers("content-range")) shouldBe (206, Seq(s"bytes 10-19/${before.length}"))
            part.bytes shouldBe before.slice(10, 20)
            isRevalidated(part, Some(tag))
          }
          for (other <- List("\"another\"", s"W/$tag", "Wed, 21 Oct 2015 07:28:00 GMT"))
            isWhole(get(photo, range, "If-Range" -> other), before)
          get(photo, range, "If-None-Match" -> tag).statusCode shouldBe 304

          Files.setLastModifiedTime(file, FileTime.from(Instant.now.minusSeconds(5000)))
          val touched = get(photo, "If-None-Match" -> tag)
          isWhole(touched, before)
          isRevalidated(touched, None)
          isWhole(get(photo, range, "If-Range" -> tag), before)

          val after = png(90)
          rewrite(archive, "photo.png", after)
          val refreshed = get(photo, "If-None-Match" -> tag)
          isWhole(refreshed, after)
          val newTag = s"\"${testApp.service.asset.getById(photo.persistedId).checksum}\""
          isRevalidated(refreshed, Some(newTag))
          isWhole(get(photo, range, "If-Range" -> tag), after)
          get(photo, "If-None-Match" -> newTag).statusCode shouldBe 304

          val kept = get(own, range, "If-Range" -> "\"another\"")
          (kept.statusCode, kept.headers.get("etag")) shouldBe (206, None)
          kept.headers("cache-control") shouldBe Seq("private, max-age=31536000, immutable")
      }
    } finally org.apache.commons.io.FileUtils.cleanDirectory(new java.io.File(archive.path))
  }

  test("Only a Preview requested under its current content key is cached indefinitely") {

    /**
     * Setup:
     *
     * An External folder with a photo among others, imported, which is rewritten with another one and scanned; and an asset of
     * the Library's own.
     *
     * Assertions:
     *
     * Requested by its content key, the Preview is cached indefinitely. Rewriting the file changes the key. A URL that a page
     * built before gets the new Preview, which is not cached. Neither is the Preview requested by an unknown key.
     *
     * Edge cases:
     *
     * The Preview of the Library's own asset, whose URL has no key, is cached indefinitely.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    val own = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/2.jpg"))
    val archive = addExternalFolder("Archive")

    try {
      val photo = importedPhoto(archive, png(80))

      withServer(App) {
        host =>
          val user = cookiesOf(host, testContext.persistUser(Some(testContext.makeAdminUser())))
          def get(assetId: String, key: Option[String]): (Seq[Byte], Seq[String]) = {
            val url = previewUrl(host, repoId, assetId) + key.fold("")(key => s"?c=$key")
            val response = requests.get(url, cookies = user)
            response.headers("x-content-type-options") shouldBe Seq("nosniff")
            (response.bytes.toSeq, response.headers("cache-control"))
          }
          def stored = testApp.service.asset.getPreview(photo.persistedId).data.toSeq
          def keyNow = testApp.service.asset.getById(photo.persistedId).contentKey.get
          val (forGood, notKept) = (Seq("private, max-age=31536000, immutable"), Seq("no-store"))

          val (firstKey, firstPreview) = (keyNow, stored)
          get(photo.persistedId, Some(firstKey)) shouldBe (firstPreview, forGood)
          get(photo.persistedId, Some("0123456789abcdef")) shouldBe (firstPreview, notKept)

          rewrite(archive, "photo.png", png(90))
          val newKey = keyNow
          (newKey == firstKey, stored == firstPreview) shouldBe (false, false)
          get(photo.persistedId, Some(newKey)) shouldBe (stored, forGood)
          get(photo.persistedId, Some(firstKey)) shouldBe (stored, notKept)

          own.contentKey shouldBe None
          get(own.persistedId, None)._2 shouldBe forGood
      }
    } finally org.apache.commons.io.FileUtils.cleanDirectory(new java.io.File(archive.path))
  }

  test("The grid, Asset detail and map identify External asset images by content and Library-managed images by ID") {

    /**
     * Setup:
     *
     * An External folder with a photo that has coordinates, imported, and an asset of the Library's own with others. The photo is
     * then given an edited Preview.
     *
     * Assertions:
     *
     * The photo's cell names its Preview by content key and carries the key. So do its map cell and its Asset detail, as a page
     * and as JSON, which also names the original by the key. The Library's own asset has its images by its ID alone and no key
     * anywhere.
     *
     * Edge cases:
     *
     * The edited Preview is named by its revision, without the key.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    val own = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/exif/gps-south-west.jpg"))
    testApp.service.triage.sortAssets(Set(own.persistedId))
    val archive = addExternalFolder("Archive")
    val file = Path.of(archive.path, "photo.jpg")
    Files.copy(IntegrationTestUtil.getImportAsset("images/exif/gps-north-east.jpg").path, file)

    try {
      val photo = testContext.importExternal(archive, "photo.jpg").head.left.toOption.get
      val key = photo.contentKey.get
      key shouldBe photo.checksum.take(16)

      withServer(App) {
        host =>
          val user = cookiesOf(host, testContext.persistUser(Some(testContext.makeAdminUser())))
          def get(path: String, headers: (String, String)*): String =
            requests.get(host + path, headers = headers.toMap, cookies = user).text()
          def imageOf(asset: Asset): String = {
            val grid = get(s"/htmx/search/r/$repoId")
            grid.linesIterator.mkString(" ").split("<img ").find(_.startsWith(s"data-asset-id=\"${asset.persistedId}\"")).get
          }
          def detail(asset: Asset) = s"/htmx/asset/r/$repoId/modals/asset-detail/${asset.persistedId}"
          def jsonOf(asset: Asset) = ujson.read(get(detail(asset), "Accept" -> "application/json")).obj
          def preview(asset: Asset) = s"/content/r/$repoId/preview/${asset.persistedId}"
          def original(asset: Asset) = s"/content/r/$repoId/file/${asset.persistedId}"

          imageOf(photo) should include(s"data-src=\"${preview(photo)}?c=$key\"")
          imageOf(photo) should include(s"data-content-key=\"$key\"")
          imageOf(own) should include(s"data-src=\"${preview(own)}\"")
          (imageOf(own) should not).include("data-content-key")

          get(detail(photo)) should include(s"data-app-image-detail-url=\"${original(photo)}?c=$key\"")
          get(detail(photo)) should include(s"data-app-image-detail-content-key=\"$key\"")
          get(detail(own)) should include(s"data-app-image-detail-url=\"${original(own)}\"")
          (get(detail(own)) should not).include("data-app-image-detail-content-key")
          jsonOf(photo)("shownUrl").str shouldBe s"${original(photo)}?c=$key"
          jsonOf(photo)("contentKey").str shouldBe key
          jsonOf(own).contains("contentKey") shouldBe false

          val cells = ujson.read(get(s"/api/map/r/$repoId/cells?viewport=-90,-180,90,180&zoom=8"))("cells").arr
          cells.map(cell => cell("assetId").str -> cell("contentKey").strOpt).toMap shouldBe
            Map(photo.persistedId -> Some(key), own.persistedId -> None)

          testApp.service.assetEdit.save(photo.persistedId, 0, EditRecipe.Identity.copy(exposure = 1), RequestContext.getAccount)
          testApp.service.editRender.render(photo.persistedId)
          imageOf(photo) should include(s"data-src=\"${preview(photo)}?v=1\"")
      }
    } finally org.apache.commons.io.FileUtils.cleanDirectory(new java.io.File(archive.path))
  }

  test("An unreadable External original returns 404 like a missing one, and an unreadable stored original returns 500") {

    /**
     * Setup:
     *
     * A Library with an External asset and an asset whose original it keeps. The server may then read neither's file. Where the
     * file system has no such permissions the test is cancelled.
     *
     * Assertions:
     *
     * The External original is a plain-text 404, whole or in a range, and the kept one a 500, as a 404 would say that it is gone.
     * Neither is cached, nor a 200 whose body breaks off. The Previews are served, and once the files can be read again, so are
     * the originals.
     */
    assume(java.nio.file.FileSystems.getDefault.supportedFileAttributeViews.contains("posix"))
    val repoId = testContext.persistRepository().persistedId
    val archive = addExternalFolder("Archive")
    val dir = java.nio.file.Path.of(archive.path)
    val shown = java.nio.file.Files.copy(IntegrationTestUtil.getImportAsset("images/1.jpg").path, dir.resolve("beach.jpg"))
    val external = testContext.importExternal(archive, "beach.jpg").head.left.toOption.get
    val kept = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/2.jpg"))
    val files = List(shown, testContext.storedFile(kept.persistedId))
    def permit(permissions: String): Unit = files.foreach(
      java.nio.file.Files.setPosixFilePermissions(_, java.nio.file.attribute.PosixFilePermissions.fromString(permissions)))

    try
      withServer(App) {
        host =>
          val user = cookiesOf(host, testContext.persistUser(Some(testContext.makeAdminUser())))
          permit("---------")
          // Root reads whatever the permissions say
          assume(files.forall(file => !java.nio.file.Files.isReadable(file)))
          for ((asset, status) <- List(external -> 404, kept -> 500)) {
            for (range <- List(Map.empty, Map("Range" -> "bytes=0-99"))) {
              val refused =
                requests.get(fileUrl(host, repoId, asset.persistedId), headers = range, cookies = user, check = false)
              refused.statusCode shouldBe status
              // No cache keeps a 500 of itself
              refused.headers.get("cache-control") shouldBe Option.when(status == 404)(Seq("no-store"))
            }
            requests.get(previewUrl(host, repoId, asset.persistedId), cookies = user).statusCode shouldBe 200
          }
          permit("rw-r--r--")
          for ((asset, file) <- List(external, kept).zip(files))
            requests.get(fileUrl(host, repoId, asset.persistedId), cookies = user).bytes shouldBe
              java.nio.file.Files.readAllBytes(file)
      }
    finally {
      permit("rw-r--r--")
      org.apache.commons.io.FileUtils.cleanDirectory(dir.toFile)
    }
  }

  /** An asset of the context repository imported from `images/1.jpg`, its Edit saved `saves` times, each save rendered */
  private def editedAsset(saves: Int, isTriaged: Boolean = false): Asset =
    val asset = testContext.persistAsset(isTriaged = isTriaged)
    for (version <- 1 to saves) {
      testApp.service.assetEdit.save(
        asset.persistedId,
        version - 1,
        EditRecipe.Identity.copy(exposure = version * 0.25),
        testContext.user)
      testApp.service.editRender.render(asset.persistedId)
    }
    asset

  test("The edited Preview and Display image are served at the current revision while an Edit exists") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an image saved and rendered twice, so its edited images are revision 2's; then its Edit
     * reverted to the identity and rendered.
     *
     * Assertions:
     *
     * `preview?v=2` and `display?v=2` serve the edited images as WebP, and the Preview without `v` the original's, each with the
     * content headers. Once the Edit is the identity, the `v=2` requests are plain-text 404s, never cached, and the Preview
     * without `v` is still the original's.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    val assetId = editedAsset(saves = 2).persistedId
    login()

    withServer(App) {
      host =>
        def get(dataType: String, query: String): requests.Response =
          requests.get(contentUrl(host, repoId, dataType, assetId) + query, cookies = testContext.cookies, check = false)

        val original = testApp.service.asset.getPreview(assetId).data
        val preview = testContext.editedImage(assetId, Const.DataStore.PREVIEW)
        val display = testContext.editedImage(assetId, Const.DataStore.DISPLAY)
        preview.sameElements(original) shouldBe false

        for (
          (dataType, query, bytes) <- List(
            (Const.DataStore.PREVIEW, "?v=2", preview),
            (Const.DataStore.PREVIEW, "", original),
            (Const.DataStore.DISPLAY, "?v=2", display)
          )
        )
          withClue(s"[$dataType$query]: ") {
            val response = get(dataType, query)
            response.statusCode shouldBe 200
            response.contentType.head shouldBe "image/webp"
            response.bytes shouldBe bytes
            response.headers("cache-control") shouldBe Seq("private, max-age=31536000, immutable")
            response.headers("x-content-type-options") shouldBe Seq("nosniff")
            response.headers("content-security-policy") shouldBe Seq("sandbox")
          }

        testApp.service.assetEdit.save(assetId, 2, EditRecipe.Identity, testContext.user)
        testApp.service.editRender.render(assetId)
        for (dataType <- List(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY)) withClue(s"[$dataType?v=2]: ") {
          assertUncached(get(dataType, "?v=2"), 404)
        }
        get(Const.DataStore.PREVIEW, "").bytes shouldBe original
    }
  }

  test("An older revision redirects to the current revision without caching and preserves the signature") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an image saved and rendered twice, so its edited images are revision 2's. `v=1` is asked
     * for with the cookie, and by a signed URL without one.
     *
     * Assertions:
     *
     * `preview?v=1` and `display?v=1` are a `no-store` 302 to `v=2`, so the browser never keeps current bytes under an older
     * revision. The signed redirect keeps its `exp` and `sig`, and following it serves the current image without a cookie.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    val assetId = editedAsset(saves = 2).persistedId
    login()

    withServer(App) {
      host =>
        for (dataType <- List(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY)) withClue(s"[$dataType?v=1]: ") {
          val stale = requests.get(
            contentUrl(host, repoId, dataType, assetId) + "?v=1",
            cookies = testContext.cookies,
            maxRedirects = 0,
            check = false)
          stale.statusCode shouldBe 302
          stale.headers("location") shouldBe Seq(contentPath(repoId, dataType, assetId) + "?v=2")
          stale.headers("cache-control") shouldBe Seq("no-store")

          val signed = signedUrl(host, repoId, dataType, assetId)
          val signedStale = requests.get(signed + "&v=1", maxRedirects = 0, check = false)
          signedStale.statusCode shouldBe 302
          val location = signedStale.headers("location").head
          location should startWith(contentPath(repoId, dataType, assetId) + "?v=2&exp=")
          location should endWith(s"&sig=${signature(signed)}")
          signedStale.headers("cache-control") shouldBe Seq("no-store")

          val followed = requests.get(host + location, maxRedirects = 0, check = false)
          followed.statusCode shouldBe 200
          followed.bytes shouldBe testContext.editedImage(assetId, dataType)
          followed.headers("cache-control") shouldBe Seq("private, max-age=31536000, immutable")
        }
    }
  }

  test("A request for an image that is replaced as it is read gets the current one") {

    /**
     * Setup:
     *
     * An image, edited and rendered, and an External folder with a photo among others. While a request reads an image, another
     * one takes its place and its file is deleted: another Edit is rendered as the edited Preview and then the Display image are
     * requested, and the photo's file is rewritten and its asset refreshed as its Preview is.
     *
     * Assertions:
     *
     * A request for an edited image is redirected to the revision that is current by then, and gets that image there. The one for
     * the photo's Preview gets the new Preview, which is not cached under the key of the content before.
     */
    val repoId = testContext.persistRepository().persistedId
    val edited = editedAsset(saves = 1).persistedId
    val archive = addExternalFolder("Archive")
    val served = App.altitude.service.asset

    def replacingFirst[T](replace: => Unit)(request: => T): T =
      served.beforeImageRead = _ => {
        served.beforeImageRead = _ => ()
        replace
      }
      try request
      finally served.beforeImageRead = _ => ()

    try {
      val photo = importedPhoto(archive, png(80))
      withServer(App) {
        host =>
          val user = cookiesOf(host, testContext.persistUser(Some(testContext.makeAdminUser())))
          for ((kind, version) <- List(Const.DataStore.PREVIEW -> 1, Const.DataStore.DISPLAY -> 2)) withClue(s"$kind: ") {
            val moved = replacingFirst {
              val recipe = EditRecipe.Identity.copy(exposure = -version * 0.25)
              testApp.service.assetEdit.save(edited, version, recipe, RequestContext.getAccount)
              testApp.service.editRender.render(edited): Unit
            }(requests
              .get(contentUrl(host, repoId, kind, edited) + s"?v=$version", cookies = user, maxRedirects = 0, check = false))
            moved.statusCode shouldBe 302
            moved.headers("cache-control") shouldBe Seq("no-store")
            moved.headers("location") shouldBe Seq(contentPath(repoId, kind, edited) + s"?v=${version + 1}")
            requests.get(host + moved.headers("location").head, cookies = user).bytes shouldBe
              testContext.editedImage(edited, kind)
          }

          val before = testApp.service.asset.getPreview(photo.persistedId).data
          val url = previewUrl(host, repoId, photo.persistedId) + s"?c=${photo.contentKey.get}"
          val replaced = replacingFirst(rewrite(archive, "photo.png", png(90)))(requests.get(url, cookies = user, check = false))
          (replaced.statusCode, replaced.headers("cache-control")) shouldBe (200, Seq("no-store"))
          replaced.bytes shouldBe testApp.service.asset.getPreview(photo.persistedId).data
          replaced.bytes.sameElements(before) shouldBe false
      }
    } finally org.apache.commons.io.FileUtils.cleanDirectory(new java.io.File(archive.path))
  }

  test("Zero and future revisions return 404, while nonnumeric revisions and a missing Display image revision return 400") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an imported image never edited, and one edited and rendered as revision 1.
     *
     * Assertions:
     *
     * `v=1` of the unedited image and `v=2` of the edited one are plain-text 404s: a revision not used yet may name other bytes
     * later, so it is never answered or cached. A non-digit `v`, and a `display` with no `v`, are plain-text 400s saying why,
     * never cached.
     *
     * Edge cases:
     *
     * `v=0` names no edited image: a 404 for the edited image's Preview and Display image alike.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    val unedited = testContext.persistAsset().persistedId
    val edited = editedAsset(saves = 1).persistedId
    login()

    withServer(App) {
      host =>
        def get(dataType: String, assetId: String, query: String): requests.Response =
          requests.get(contentUrl(host, repoId, dataType, assetId) + query, cookies = testContext.cookies, check = false)

        def plainError(response: requests.Response, status: Int, message: String): Unit =
          assertUncached(response, status)
          response.text() shouldBe message

        plainError(get(Const.DataStore.DISPLAY, unedited, "?v=1"), 404, "Not found")
        plainError(get(Const.DataStore.PREVIEW, unedited, "?v=1"), 404, "Not found")
        for (dataType <- List(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY); v <- List(2, 0)) withClue(s"[$dataType?v=$v]: ") {
          plainError(get(dataType, edited, s"?v=$v"), 404, "Not found")
        }
        for (bad <- List("x", "-1", "1.5", "1e3", "12345678901")) withClue(s"[v=$bad]: ") {
          plainError(get(Const.DataStore.PREVIEW, edited, s"?v=$bad"), 400, Const.Msg.Err.REVISION_NOT_A_NUMBER)
          plainError(get(Const.DataStore.DISPLAY, edited, s"?v=$bad"), 400, Const.Msg.Err.REVISION_NOT_A_NUMBER)
        }
        plainError(get(Const.DataStore.DISPLAY, edited, ""), 400, Const.Msg.Err.REVISION_REQUIRED)
    }
  }

  test("Nothing stored of an asset marked for purging is served") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an imported image that has a rendered Edit and a Face with its image. The asset is
     * recycled and then marked for purging, with all of its files still in the store, as a purge leaves it that cannot delete
     * them.
     *
     * Assertions:
     *
     * In the Trash its original, its Preview, its edited Preview and Display image and its Face's image are served. Marked for
     * purging, each is a 404.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId
    val asset = editedAsset(saves = 1)
    val person = testApp.service.person.addPerson(Person())
    val face = testContext.addTestFace(person, asset, TestContext.unitVector(1), withFiles = true)
    testApp.service.library.recycleAssets(Set(asset.persistedId))
    login()

    withServer(App) {
      host =>
        def statuses: List[Int] =
          List(
            fileUrl(host, repoId, asset.persistedId),
            previewUrl(host, repoId, asset.persistedId),
            previewUrl(host, repoId, asset.persistedId) + "?v=1",
            contentUrl(host, repoId, Const.DataStore.DISPLAY, asset.persistedId) + "?v=1",
            faceUrl(host, repoId, face.persistedId)
          ).map(requests.get(_, cookies = testContext.cookies, check = false).statusCode)

        statuses shouldBe List.fill(5)(200)
        testApp.service.asset.updateById(asset.persistedId, Map(FieldConst.Asset.IS_PURGED -> true))
        statuses shouldBe List.fill(5)(404)
    }
  }

  test("The image of a Face that the Library no longer has is served to nobody") {

    /**
     * Setup:
     *
     * A logged-in user's repository with an image that has a Face with its image. Then the Face's row goes and its image stays in
     * the store, as where it could not be deleted.
     *
     * Assertions:
     *
     * The Face's image is served to a member, to a Guest and by a signed URL. Once the row is gone, each gets an uncached 404.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    login()
    val face = testContext.addTestFace(
      testApp.service.person.addPerson(Person()),
      testContext.insertAsset(),
      TestContext.unitVector(1),
      withFiles = true)
    val guest = testContext.persistUser(Some(testContext.makeUser().copy(accountType = AccountType.Guest)))
    testContext.grant(guest, library, Permissions.none)

    withServer(App) {
      host =>
        val url = faceUrl(host, repoId, face.persistedId)
        val signed = signedUrl(host, repoId, Const.DataStore.FACE, face.persistedId)
        val people = List(url -> testContext.cookies, url -> cookiesOf(host, guest), signed -> Map.empty)
        def answers: List[requests.Response] =
          people.map((url, cookies) => requests.get(url, cookies = cookies, maxRedirects = 0, check = false))

        answers.map(_.statusCode) shouldBe List.fill(3)(200)
        testApp.txManager.withTransaction(testApp.DAO.face.deleteById(face.persistedId))
        answers.foreach(assertUncached(_, 404))
    }
  }

  test("While a Library's files cannot be reached, content is an uncached 503, and only for those who may see it") {

    /**
     * Setup:
     *
     * A Library with a sorted and a triaged image, each edited and rendered, a triaged raw file, a Face with its image, and an
     * External asset. Every kind of content is requested by a member, by a Guest, by an account with no access to the Library,
     * with no login, and by signed URLs: first with the files on This server, and then on an Object store that does not answer.
     *
     * Assertions:
     *
     * What was served is then a plain-text 503 that is not cached. What was refused is refused as before, so an outage tells
     * nobody that the item exists.
     *
     * Edge cases:
     *
     * The External asset's original is still served, as it is in its External folder. A Face that is not in the Library is a 404
     * all the same. Once the Library is Reachable, a file that its Object store does not have is a 404, not cached either.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    login()
    val sorted = editedAsset(saves = 1)
    val triaged = editedAsset(saves = 1, isTriaged = true)
    val raw = testContext.addFile("photo.nef", rawFile(width = 1400))
    val person = testApp.service.person.addPerson(Person())
    val face = testContext.addTestFace(person, sorted, TestContext.unitVector(1), withFiles = true)
    val external = addExternalAsset(addExternalFolder("Archive"))
    val guest = testContext.persistUser(Some(testContext.makeUser().copy(accountType = AccountType.Guest)))
    testContext.grant(guest, library, Permissions.none)
    val stranger = testContext.persistUser()

    val files = Const.DataStore
    val versions = List(files.FILE -> "", files.PREVIEW -> "", files.PREVIEW -> "?v=1", files.DISPLAY -> "?v=1")
    val items =
      List(sorted, triaged).flatMap(asset => versions.map((kind, query) => (kind, asset.persistedId, query))) ++
        List((files.CAMERA, raw.persistedId, ""), (files.FACE, face.persistedId, ""), (files.PREVIEW, external.persistedId, ""))

    withServer(App) {
      host =>
        val people = List(testContext.cookies, cookiesOf(host, guest), cookiesOf(host, stranger), Map.empty)
        def answers: List[(String, requests.Response)] =
          for {
            (kind, id, query) <- items
            (url, cookies) <- people.map(contentUrl(host, repoId, kind, id) + query -> _) :+
              (signedUrl(host, repoId, kind, id) + query.replace('?', '&') -> Map.empty)
          } yield url -> requests.get(url, cookies = cookies, maxRedirects = 0, check = false)

        val before = answers
        before.map(_._2.statusCode).toSet shouldBe Set(200, 302, 404)
        val cutOff = keepOnObjectStore(library)
        for (((url, was), (_, is)) <- before.zip(answers)) withClue(s"$url, which was a ${was.statusCode}: ") {
          if (was.statusCode == 200) assertUncached(is, 503)
          else {
            is.statusCode shouldBe was.statusCode
            is.text() shouldBe was.text()
          }
        }

        def get(kind: String, id: String): requests.Response =
          requests.get(contentUrl(host, repoId, kind, id), cookies = people.head, check = false)
        get(files.FILE, external.persistedId).statusCode shouldBe 200
        assertUncached(get(files.FACE, BaseDao.genId), 404)

        serverFileStores.answering {
          request => serverFileStores.markerFor(request).orElse(Some(InterceptedHttp.refusal(404, "NoSuchKey")))
        } {
          serverFileStores.comeBack(cutOff)
          assertUncached(get(files.PREVIEW, sorted.persistedId), 404)
        }
    }
  }

  private def assertUncached(refused: requests.Response, status: Int): Unit = {
    refused.statusCode shouldBe status
    refused.headers("content-type") shouldBe Seq("text/plain")
    refused.headers("cache-control") shouldBe Seq("no-store")
  }

  test("An original that breaks off as it is sent is not taken for a whole one, and is logged once") {

    /**
     * Setup:
     *
     * An imported image in a Reachable Library, whose Object store loses the connection halfway through the original.
     *
     * Mocks:
     *
     * The HTTP answers of the Object store, as the bundle has none.
     *
     * Assertions:
     *
     * The client is told the size of the original, and its connection ends before it has as much, so the request fails, whole and
     * in a range. The failure is one line at DEBUG with no stack trace, as a page's requests may all meet it, and nothing goes to
     * stderr.
     *
     * Edge cases:
     *
     * A range so short that the server has sent nothing of it by then, and one of which not a byte arrives.
     */
    val library = testContext.persistRepository()
    login()
    val asset = testContext.persistAsset()
    val original = Files.readAllBytes(testContext.storedFile(asset.persistedId))
    keepOnObjectStore(library)

    withServer(App) {
      host =>
        // Not by `requests`, which fails before it tells the headers
        def assertCutOff(range: Option[String], length: Int): Unit = {
          val request = HttpRequest
            .newBuilder(URI.create(fileUrl(host, library.persistedId, asset.persistedId)))
            .header("Cookie", testContext.cookies.values.map(c => s"${c.getName}=${c.getValue}").mkString("; "))
          range.foreach(request.header("Range", _))
          val response = HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofInputStream())
          response.headers.firstValueAsLong("Content-Length").getAsLong shouldBe length
          intercept[IOException](response.body.readAllBytes())
        }

        def linesOf(range: Option[String], length: Int, arriving: Int): Seq[LoggedLine] =
          serverFileStores.answering {
            request =>
              serverFileStores
                .markerFor(request)
                .orElse(Some(request.method match {
                  case SdkHttpMethod.HEAD => InterceptedHttp.response(200, Array.emptyByteArray, length = Some(original.length))
                  case _ => InterceptedHttp.breakingOff(original.take(arriving), length)
                }))
          }(LoggedLine.during(assertCutOff(range, length)))

        val stderr = ByteArrayOutputStream()
        val was = System.err
        System.setErr(PrintStream(stderr, true))
        try
          for (
            (range, length, arriving) <- List(
              (None, original.length, original.length / 2),
              (Some("bytes=0-99"), 100, 50),
              (Some("bytes=0-99"), 100, 0))
          ) withClue(s"$arriving bytes of $length: ") {
            linesOf(range, length, arriving)
              .filter(line => line.onRequestThread && line.message.contains(asset.fileName))
              .map(line => (line.level, line.cause)) shouldBe Seq((Level.DEBUG, None))
          }
        finally System.setErr(was)
        stderr.toString shouldBe ""
    }
  }

  test("Guests can access edited Previews and Display images only for assets visible in Browse") {

    /**
     * Setup:
     *
     * A Library holding two imported images, each edited and rendered: one sorted, one triaged; and a Guest with access to it.
     *
     * Assertions:
     *
     * The Guest gets the sorted asset's `preview?v=1` and `display?v=1`, and a 404 for the triaged one's.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    val sorted = editedAsset(saves = 1).persistedId
    val triaged = editedAsset(saves = 1, isTriaged = true).persistedId
    val guest = testContext.persistUser(Some(testContext.makeUser().copy(accountType = AccountType.Guest)))
    testContext.grant(guest, library, Permissions.none)

    withServer(App) {
      host =>
        val cookies = cookiesOf(host, guest)
        for (
          (assetId, status) <- List(sorted -> 200, triaged -> 404);
          dataType <- List(Const.DataStore.PREVIEW, Const.DataStore.DISPLAY)
        )
          withClue(s"[$dataType of ${if (status == 200) "sorted" else "triaged"}]: ") {
            requests
              .get(contentUrl(host, repoId, dataType, assetId) + "?v=1", cookies = cookies, check = false)
              .statusCode shouldBe status
          }
    }
  }

  private def rawFile(width: Int): Array[Byte] = TestRawFiles.raw(RawFormat.Nef, TestRawFiles.jpeg(width, 900))

  test("The Camera picture is served as a JPEG to those who may see the original") {

    /**
     * Setup:
     *
     * A Library with four raw files: one in Triage, one sorted, one in the Trash and one marked for purging. The original and the
     * Camera picture of each are requested by a member, by a Guest, by an account with no access to the Library, with no login,
     * and by signed URLs. The Library also has a JPEG of its own, and a raw file in an External folder.
     *
     * Assertions:
     *
     * Each request for a Camera picture has the same status as the one for the original. The Camera picture is a JPEG, cached
     * indefinitely, served without MIME sniffing and sandboxed.
     *
     * Edge cases:
     *
     * The JPEG has no Camera picture, which is an uncached 404. The Camera picture of the External asset is cached only under its
     * current content key. Once the file is gone from the External folder, the picture is still served, and Asset detail shows it
     * and allows an Edit.
     */
    val library = testContext.persistRepository()
    val repoId = library.persistedId
    login()
    val sortedFile = rawFile(width = 1410)
    val List(triaged, sorted, recycled, purged) =
      List(rawFile(width = 1400), sortedFile, rawFile(width = 1420), rawFile(width = 1430))
        .map(testContext.addFile("photo.nef", _)): @unchecked
    testApp.service.triage.sortAssets(Set(sorted, recycled, purged).map(_.persistedId))
    testApp.service.library.recycleAssets(Set(recycled, purged).map(_.persistedId))
    testApp.service.asset.updateById(purged.persistedId, Map(FieldConst.Asset.IS_PURGED -> true))
    val jpeg = testContext.addImportAsset(IntegrationTestUtil.getImportAsset("images/1.jpg"))
    val guest = testContext.persistUser(Some(testContext.makeUser().copy(accountType = AccountType.Guest)))
    testContext.grant(guest, library, Permissions.none)
    val stranger = testContext.persistUser()
    val archive = addExternalFolder("Archive")
    val externalFile = rawFile(width = 1440)
    val shown = Files.write(Path.of(archive.path, "photo.nef"), externalFile)

    try {
      val external = testContext.importExternal(archive, "photo.nef").head.left.toOption.get
      withServer(App) {
        host =>
          val people = List(testContext.cookies, cookiesOf(host, guest), cookiesOf(host, stranger), Map.empty)
          for (
            (asset, statuses) <- List(
              triaged -> List(200, 404, 404, 302, 200),
              sorted -> List(200, 200, 404, 302, 200),
              recycled -> List(200, 404, 404, 302, 200),
              purged -> List(404, 404, 404, 302, 404));
            dataType <- List(Const.DataStore.FILE, Const.DataStore.CAMERA)
          ) withClue(s"[$dataType of an asset of width ${asset.width}]: ") {
            val requested = people.map(contentUrl(host, repoId, dataType, asset.persistedId) -> _) :+
              (signedUrl(host, repoId, dataType, asset.persistedId) -> Map.empty)
            requested.map(
              (url, cookies) =>
                requests.get(url, cookies = cookies, maxRedirects = 0, check = false).statusCode) shouldBe statuses
          }

          def get(url: String): requests.Response = requests.get(host + url, cookies = people.head, check = false)
          def assertServed(response: requests.Response, raw: Array[Byte], cacheControl: String): Unit = {
            response.statusCode shouldBe 200
            response.headers("content-type") shouldBe Seq("image/jpeg")
            response.bytes shouldBe RawFile.cameraPicture(raw)
            response.headers("cache-control") shouldBe Seq(cacheControl)
            response.headers("x-content-type-options") shouldBe Seq("nosniff")
            response.headers("content-security-policy") shouldBe Seq("sandbox")
          }
          val forGood = "private, max-age=31536000, immutable"
          assertServed(get(Urls.Content.camera(sorted)), sortedFile, forGood)
          assertUncached(get(Urls.Content.camera(jpeg)), 404)

          Files.delete(shown)
          get(Urls.Content.original(external)).statusCode shouldBe 404
          assertServed(get(Urls.Content.camera(external)), externalFile, forGood)
          val underAnotherKey = contentPath(repoId, Const.DataStore.CAMERA, external.persistedId) + "?c=0123456789abcdef"
          assertServed(get(underAnotherKey), externalFile, "no-store")

          val detail = ujson
            .read(
              requests
                .get(
                  s"$host/htmx/asset/r/$repoId/modals/asset-detail/${external.persistedId}",
                  headers = Map("Accept" -> "application/json"),
                  cookies = people.head)
                .text())
            .obj
          detail("shownUrl").str shouldBe Urls.Content.camera(external)
          (detail("editable").bool, detail.contains("originalUnavailable")) shouldBe (true, false)
      }
    } finally org.apache.commons.io.FileUtils.cleanDirectory(new java.io.File(archive.path))
  }

  private def contentPath(repoId: String, dataType: String, itemId: String): String =
    s"/${Const.DataStore.CONTENT}/r/$repoId/$dataType/$itemId"

  private def contentUrl(host: String, repoId: String, dataType: String, itemId: String): String =
    host + contentPath(repoId, dataType, itemId)

  // Signed by the server's own signer: `testApp` is another instance, which may hold another key
  private def signedUrl(
      host: String,
      repoId: String,
      dataType: String,
      itemId: String,
      expiresAt: Instant = Instant.now.plusSeconds(3600)): String =
    host + App.altitude.service.contentSigner.sign(contentPath(repoId, dataType, itemId), expiresAt)

  // The `sig` of a signed URL, its last query parameter
  private def signature(signed: String): String = signed.substring(signed.indexOf("sig=") + "sig=".length)

  /** The messages the decorators log, at any level, while the block runs; the server runs in this JVM, so it logs here too */
  private def decoratorsLogged(block: => Unit): Seq[String] =
    val logger = LoggerFactory.getLogger(decorators.getClass).asInstanceOf[Logger]
    val appender = ListAppender[ILoggingEvent]()
    val level = logger.getLevel
    appender.start()
    logger.addAppender(appender)
    logger.setLevel(Level.TRACE)
    try block
    finally
      logger.detachAppender(appender)
      logger.setLevel(level)
    appender.list.asScala.toSeq.map(_.getFormattedMessage)

  private def fileUrl(host: String, repoId: String, assetId: String): String =
    contentUrl(host, repoId, Const.DataStore.FILE, assetId)

  private def previewUrl(host: String, repoId: String, assetId: String): String =
    contentUrl(host, repoId, Const.DataStore.PREVIEW, assetId)

  private def faceUrl(host: String, repoId: String, faceId: String): String =
    contentUrl(host, repoId, Const.DataStore.FACE, faceId)

  test("A Person's cover image can be viewed") {

    /**
     * Setup:
     *
     * A logged-in user's repository with people/woman-at-desk.jpg imported, in which the import detects a face.
     *
     * Assertions:
     *
     * The face route, which person covers are drawn from, serves the face's image as a PNG.
     */
    testContext.persistRepository()
    val repoId = testContext.repository.persistedId

    val importAsset = IntegrationTestUtil.getImportAsset("people/woman-at-desk.jpg")
    val importedAsset: Asset = testContext.addImportAsset(importAsset)

    val faces = testApp.service.person.getAssetFaces(importedAsset.persistedId)
    val face: Face = faces.head

    login()

    withServer(App) {
      host =>
        val response = requests.get(faceUrl(host, repoId, face.persistedId), cookies = testContext.cookies)
        response.statusCode shouldBe 200
        response.contentType.head should startWith("image/png")
    }
  }
}
