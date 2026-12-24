package altitude.test

import java.util.concurrent.ConcurrentHashMap
import software.amazon.awssdk.http.HttpExecuteResponse
import software.amazon.awssdk.http.SdkHttpMethod
import software.amazon.awssdk.http.SdkHttpRequest

import scala.jdk.CollectionConverters.*

/**
 * An Object store that works, for `SwitchableFileStores.answering` where there is none to connect to. It keeps the names of its
 * files alone, as a test between the app and the network does not see what is uploaded. Each reads as what the app puts into the
 * files it stores while it creates a Library: that one's ID.
 */
class StandInObjectStore extends (SdkHttpRequest => Option[HttpExecuteResponse]) {
  private val stored = ConcurrentHashMap.newKeySet[String]()

  def names: Set[String] = stored.asScala.toSet

  override def apply(request: SdkHttpRequest): Option[HttpExecuteResponse] = {
    // After the bucket's name
    val name = request.encodedPath.split('/').drop(2).mkString("/")
    Some(request.method match {
      case SdkHttpMethod.PUT =>
        stored.add(name)
        InterceptedHttp.response(200, Array.emptyByteArray)
      case SdkHttpMethod.DELETE =>
        stored.remove(name)
        InterceptedHttp.response(204, Array.emptyByteArray)
      case _ if name.isEmpty =>
        val prefix = request.firstMatchingRawQueryParameter("prefix").orElse("")
        val contents = names.filter(_.startsWith(prefix)).map(name => s"<Contents><Key>$name</Key></Contents>").mkString
        InterceptedHttp.response(200, s"<ListBucketResult>$contents</ListBucketResult>".getBytes)
      case _ if stored.contains(name) =>
        InterceptedHttp.response(200, s"""{"id": "${name.takeWhile(_ != '/')}"}""".getBytes)
      case _ => InterceptedHttp.refusal(404, "NoSuchKey")
    })
  }
}
