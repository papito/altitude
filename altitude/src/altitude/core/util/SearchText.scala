package altitude.core.util

import org.slf4j.LoggerFactory

case class SearchTerm(variants: Seq[Seq[String]], isPhrase: Boolean = false, isExcluded: Boolean = false):

  def isIn(nameVariants: Seq[Seq[String]]): Boolean =
    variants.exists(words => nameVariants.exists(nameWords => isWithin(words, nameWords)))

  private def isWithin(words: Seq[String], nameWords: Seq[String]): Boolean =
    nameWords.sliding(words.size).exists {
      window =>
        window.size == words.size && window.init == words.init &&
        (if isPhrase then window.last == words.last else window.last.startsWith(words.last))
    }

case class SearchGroup(alternatives: Seq[SearchTerm])

case class SearchExpression(groups: Seq[SearchGroup]):
  def isIn(name: String): Boolean =
    val readings = SearchWords.variants(name)
    groups.forall(_.alternatives.exists(term => term.isIn(readings) != term.isExcluded))

object SearchText:
  private val logger = LoggerFactory.getLogger(getClass)

  val MAX_TERMS = 16

  private val Token = """(-?)(?:"([^"]*)"?|([^\s"]+))""".r

  private val Or = "OR"

  def parse(text: String): Option[SearchExpression] =
    val tokens: Seq[Option[SearchTerm]] = Token
      .findAllMatchIn(text)
      .flatMap {
        found =>
          val isExcluded = found.group(1).nonEmpty
          val isPhrase = found.group(2) != null
          val typed = if isPhrase then found.group(2) else found.group(3)

          if !isPhrase && !isExcluded && typed == Or then Some(None)
          else
            Some(SearchWords.variants(SearchWords.withoutScheme(typed)))
              .filter(_.nonEmpty)
              .map(variants => Some(SearchTerm(variants, isPhrase, isExcluded)))
      }
      .toSeq

    val numOfTerms = tokens.count(_.isDefined)
    if numOfTerms > MAX_TERMS then
      logger.debug(s"Search text has $numOfTerms terms: the ones past the first $MAX_TERMS are dropped")

    val (groups, _, _) = tokens.foldLeft((Vector.empty[SearchGroup], false, 0)) {
      case ((groups, _, numKept), None) => (groups, true, numKept)
      case (state @ (_, _, MAX_TERMS), Some(_)) => state
      case ((groups :+ last, true, numKept), Some(term)) =>
        (groups :+ SearchGroup(last.alternatives :+ term), false, numKept + 1)
      case ((groups, _, numKept), Some(term)) => (groups :+ SearchGroup(Seq(term)), false, numKept + 1)
    }

    Option.when(groups.nonEmpty)(SearchExpression(groups))
