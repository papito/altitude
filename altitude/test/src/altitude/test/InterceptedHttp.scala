package altitude.test

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import software.amazon.awssdk.http.AbortableInputStream
import software.amazon.awssdk.http.ExecutableHttpRequest
import software.amazon.awssdk.http.HttpExecuteRequest
import software.amazon.awssdk.http.HttpExecuteResponse
import software.amazon.awssdk.http.SdkHttpClient
import software.amazon.awssdk.http.SdkHttpRequest
import software.amazon.awssdk.http.SdkHttpResponse

import scala.jdk.CollectionConverters.*

/**
 * An Object store's HTTP client with a test between it and the network: `answer` gives a request an answer that the Object store
 * never gave, or none to send it on. It runs on the thread of the call, once for each attempt, and may also block or throw.
 */
class InterceptedHttp(network: SdkHttpClient)(answer: SdkHttpRequest => Option[HttpExecuteResponse]) extends SdkHttpClient {
  private val seen = new ConcurrentLinkedQueue[SdkHttpRequest]()

  /** Every attempt at a request so far, answered here or sent on */
  def requests: List[SdkHttpRequest] = seen.asScala.toList

  /** How many requests are being answered now */
  val underWay = new AtomicInteger(0)

  override def prepareRequest(request: HttpExecuteRequest): ExecutableHttpRequest = {
    val sent = network.prepareRequest(request)
    new ExecutableHttpRequest {
      override def call(): HttpExecuteResponse = {
        seen.add(request.httpRequest)
        underWay.incrementAndGet()
        try answer(request.httpRequest).getOrElse(sent.call())
        finally underWay.decrementAndGet(): Unit
      }
      override def abort(): Unit = sent.abort()
    }
  }

  override def close(): Unit = network.close()
}

object InterceptedHttp {

  /** A refusal of the S3 protocol, such as 503 `SlowDown` */
  def refusal(status: Int, code: String): HttpExecuteResponse =
    response(status, s"<Error><Code>$code</Code><Message>Refused by the test</Message></Error>".getBytes(UTF_8))

  /** `length` is what the answer says of its body, which may be shorter */
  def response(status: Int, body: Array[Byte], length: Option[Int] = None): HttpExecuteResponse =
    HttpExecuteResponse
      .builder()
      .response(
        SdkHttpResponse
          .builder()
          .statusCode(status)
          .putHeader("Content-Length", length.getOrElse(body.length).toString)
          .build())
      .responseBody(AbortableInputStream.create(new ByteArrayInputStream(body)))
      .build()
}
