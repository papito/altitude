package altitude.core.util

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.Base64

import altitude.core.Api
import altitude.core.SearchCursorException

case class SearchCursor(
    key: Option[String],
    groupId: Option[String],
    sortValue: SortValue,
    id: String,
    scope: String,
    secondSortValue: Option[SortValue] = None):

  def encode: String =
    val json = ujson.Obj(
      "v" -> SearchCursor.VERSION,
      "k" -> key.map(ujson.Str.apply).getOrElse(ujson.Null),
      "g" -> groupId.map(ujson.Str.apply).getOrElse(ujson.Null),
      "s" -> SearchCursor.sortValueToJson(sortValue),
      "s2" -> secondSortValue.map(SearchCursor.sortValueToJson).getOrElse(ujson.Null),
      "i" -> id,
      "f" -> scope
    )
    Base64.getUrlEncoder.withoutPadding.encodeToString(ujson.write(json).getBytes(StandardCharsets.UTF_8))

  def requireScope(currentScope: String): Unit =
    if scope != currentScope then throw SearchCursorException("The cursor does not belong to this search")

  def requireSecondSortValue: SortValue =
    secondSortValue.getOrElse(throw SearchCursor.malformed)

object SearchCursor:
  private val VERSION = 6

  def malformed: SearchCursorException = SearchCursorException("Malformed cursor")

  def decode(token: String): SearchCursor =
    try
      val json = ujson.read(new String(Base64.getUrlDecoder.decode(token), StandardCharsets.UTF_8))
      if json("v").num.toInt != VERSION then throw SearchCursorException("Unsupported cursor version")
      SearchCursor(
        key = json("k").strOpt,
        groupId = json("g").strOpt,
        sortValue = sortValueFromJson(json("s")),
        id = json("i").str,
        scope = json("f").str,
        secondSortValue = Option.unless(json("s2").isNull)(sortValueFromJson(json("s2")))
      )
    catch
      case ex: SearchCursorException => throw ex
      case _: Exception => throw malformed

  def scopeFingerprint(query: SearchQuery, repositoryId: String, dbEngine: String): String =
    def canonical(value: Any): String = value match
      case None => ""
      case Some(present) => canonical(present)
      case Query.IN(values) => canonical(values)
      case pairs: Map[?, ?] => pairs.toList.map((key, value) => s"$key=${canonical(value)}").sorted.mkString(";")
      case values: Iterable[?] => values.map(canonical).toList.sorted.mkString(",")
      case other => other.toString

    fingerprintOf(dbEngine +: repositoryId +: query.asked.map((name, value) => s"$name=${canonical(value)}")*)

  def describeFingerprint(
      description: String,
      query: SearchQuery,
      repositoryId: String,
      dbEngine: String,
      part: Option[DescribedPart] = None): String =
    fingerprintOf(
      Seq(Api.Field.Search.DESCRIBE, description) ++ part.map(_.toString) :+ scopeFingerprint(query, repositoryId, dbEngine)*)

  private def fingerprintOf(parts: String*): String =
    MessageDigest
      .getInstance("SHA-256")
      .digest(parts.mkString("|").getBytes(StandardCharsets.UTF_8))
      .take(16)
      .map("%02x".format(_))
      .mkString

  private def sortValueToJson(value: SortValue): ujson.Obj = value match
    case SortValue.Text(text) => ujson.Obj("t" -> "text", "v" -> text)
    case SortValue.Num(number) => ujson.Obj("t" -> "num", "v" -> number.toString)
    case SortValue.Real(number) => ujson.Obj("t" -> "real", "v" -> number.toString)
    case SortValue.LocalTimestamp(dateTime) => ujson.Obj("t" -> "ts", "v" -> dateTime.toString)
    case SortValue.UtcInstant(instant) => ujson.Obj("t" -> "tsz", "v" -> instant.toString)
    case SortValue.Bytes(_) => throw IllegalStateException("A cursor carries a file name, never its sort key")
    case SortValue.Null => ujson.Obj("t" -> "null")

  private def sortValueFromJson(json: ujson.Value): SortValue = json("t").str match
    case "text" => SortValue.Text(json("v").str)
    case "num" => SortValue.Num(json("v").str.toLong)
    case "real" => SortValue.Real(json("v").str.toDouble)
    case "ts" => SortValue.LocalTimestamp(LocalDateTime.parse(json("v").str))
    case "tsz" => SortValue.UtcInstant(OffsetDateTime.parse(json("v").str))
    case "null" => SortValue.Null
    case other => throw SearchCursorException(s"Unknown cursor value type: $other")
