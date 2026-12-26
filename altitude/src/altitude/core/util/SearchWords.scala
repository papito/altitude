package altitude.core.util

import java.text.Normalizer

import scala.util.matching.Regex

object SearchWords:
  private val CombiningMarks = """\p{M}+""".r

  private val CaseFreeBoundary = """[^\p{L}\p{Nd}]+|(?<=\p{L})(?=\p{Nd})|(?<=\p{Nd})(?=\p{L})""".r

  private val Boundary = ("""(?<=\p{Ll})(?=\p{Lu})|""" + CaseFreeBoundary.regex).r

  def of(text: String): Seq[String] = words(unmarked(text), Boundary)

  private val Scheme = """^[^\p{L}\p{Nd}]*(?i:https?)://""".r

  def withoutScheme(text: String): String = Scheme.replaceFirstIn(text, "")

  private val MEMO_SIZE = 50000

  private val memo: java.util.Map[String, Seq[Seq[String]]] =
    java.util.Collections.synchronizedMap(new java.util.LinkedHashMap[String, Seq[Seq[String]]](1024, 0.75f, true) {
      override def removeEldestEntry(eldest: java.util.Map.Entry[String, Seq[Seq[String]]]): Boolean = size > MEMO_SIZE
    })

  def variants(text: String): Seq[Seq[String]] = memo.computeIfAbsent(text, readings)

  def readings(text: String): Seq[Seq[String]] =
    val plain = unmarked(text)
    Seq(words(plain, Boundary), words(plain, CaseFreeBoundary)).distinct.filter(_.nonEmpty)

  private def unmarked(text: String): String =
    CombiningMarks.replaceAllIn(Normalizer.normalize(text, Normalizer.Form.NFD), "")

  private def words(unmarked: String, boundary: Regex): Seq[String] =
    boundary.split(unmarked).toSeq.filter(_.nonEmpty).map(folded)

  // PostgreSQL does not index a word over 2046 bytes and fails a search for one. A character takes at most 4
  private val MAX_WORD_LENGTH = 500

  // Not `String.toLowerCase`, which picks σ or ς by context and keeps variants such as ſ. PostgreSQL's `simple` configuration
  // does not fold those, so one word would become two
  private def folded(word: String): String =
    val out = new java.lang.StringBuilder(word.length)
    word.codePoints
      .limit(MAX_WORD_LENGTH)
      .forEach(letter => out.appendCodePoint(Character.toLowerCase(Character.toUpperCase(letter)))): Unit
    out.toString
