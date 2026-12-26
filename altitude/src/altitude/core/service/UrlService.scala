package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Urls

class UrlService:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  def getBrowserViewUrl(queryParams: Seq[(String, String)], browserUrl: String): String =
    val url = Urls.Page.results(queryParams*) + fragmentOf(browserUrl)
    logger.trace("Sending browser view URL: " + url)
    url

  private def fragmentOf(browserUrl: String): String =
    if browserUrl == null then return ""

    val hashIdx = browserUrl.indexOf('#')
    if hashIdx < 0 || hashIdx == browserUrl.length - 1 then "" else browserUrl.substring(hashIdx)
