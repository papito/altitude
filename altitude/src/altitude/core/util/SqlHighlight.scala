package altitude.core.util

import scala.util.matching.Regex

/** Splits SQL into the parts that the SQL Debug page colors */
object SqlHighlight:
  enum Kind:
    case Keyword, Text, Number, Comment, Placeholder

  /** A piece of a statement. One with no kind, such as a name, is not colored. */
  case class Token(text: String, kind: Option[Kind])

  // Each kind has a group; a quoted name matches outside them all. A doubled quote ends one string and starts the next, as a
  // repeated group would overflow the stack on a very long string, such as an embedding
  private val PART: Regex = List(
    """(?<comment>--[^\n]*|/\*(?s:.*?)\*/)""",
    """(?<text>'[^']*')""",
    """"[^"]*"""",
    """(?<placeholder>\?|\$\d+)""",
    """(?<number>\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)""",
    """(?<word>[\p{L}_][\w$]*)"""
  ).mkString("|").r

  private val KEYWORDS: Set[String] =
    """ALL AND ANY AS ASC BETWEEN BY CASE CAST COLLATE CONFLICT CROSS DEFAULT DELETE DESC DISTINCT DO ELSE END ESCAPE EXCEPT
      |EXCLUDED EXISTS FALSE FILTER FIRST FOR FROM FULL GROUP HAVING ILIKE IN INDEXED INNER INSERT INTERSECT INTERVAL INTO IS
      |JOIN LAST LATERAL LEFT LIKE LIMIT LOCKED MATERIALIZED NOT NOTHING NULL NULLS OFFSET ON OR ORDER OUTER OVER PARTITION
      |RECURSIVE RETURNING RIGHT ROWS SELECT SET SKIP THEN TRUE UNION UPDATE USING VALUES WHEN WHERE WINDOW
      |WITH""".stripMargin.split("\\s+").toSet

  /** Splits the statement into tokens. Joined, they give the statement back unchanged */
  def tokens(sql: String): List[Token] =
    val tokens = List.newBuilder[Token]
    var end = 0
    for
      part <- PART.findAllMatchIn(sql)
      kind <- kindOf(part)
    do
      if part.start > end then tokens += Token(sql.substring(end, part.start), None)
      tokens += Token(part.matched, Some(kind))
      end = part.end
    if end < sql.length then tokens += Token(sql.substring(end), None)
    tokens.result()

  private def kindOf(part: Regex.Match): Option[Kind] =
    def is(group: String): Boolean = part.group(group) != null

    if is("comment") then Some(Kind.Comment)
    else if is("text") then Some(Kind.Text)
    else if is("placeholder") then Some(Kind.Placeholder)
    else if is("number") then Some(Kind.Number)
    else Option.when(is("word") && KEYWORDS(part.matched.toUpperCase))(Kind.Keyword)
