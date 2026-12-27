package altitude.core.unit

import altitude.test.TestFocus
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.util.SqlHighlight
import altitude.core.util.SqlHighlight.Kind

@DoNotDiscover class SqlHighlightTests extends AnyFunSuite with TestFocus {

  test("Each part of a statement gets its kind, and the text is unchanged") {

    /**
     * Setup:
     *
     * Statements with keywords in either case, strings, numbers, comments and placeholders of both engines.
     *
     * Assertions:
     *
     * The tokens that have a kind are the expected ones, in order, and all the tokens joined give the statement.
     *
     * Edge cases:
     *
     * A keyword or a digit inside a name, a quoted name, a string or a comment is not a part of its own. A string that never ends
     * and a string of 100,000 characters are split too.
     */
    val long = s"'${"0.123," * 16_667}'"

    val expected = List(
      "SELECT name FROM asset" -> List("SELECT" -> Kind.Keyword, "FROM" -> Kind.Keyword),
      "select x1, from_id, 1.5" -> List("select" -> Kind.Keyword, "1.5" -> Kind.Number),
      """SELECT "order" """ -> List("SELECT" -> Kind.Keyword),
      "'it''s FROM 2'" -> List("'it'" -> Kind.Text, "'s FROM 2'" -> Kind.Text),
      "a = ? AND b = $1" -> List("?" -> Kind.Placeholder, "AND" -> Kind.Keyword, "$1" -> Kind.Placeholder),
      "a -- FROM 'here'\n+ 2" -> List("-- FROM 'here'" -> Kind.Comment, "2" -> Kind.Number),
      "a /* 1\n2 */ + 3" -> List("/* 1\n2 */" -> Kind.Comment, "3" -> Kind.Number),
      "a < 'never ends" -> Nil,
      s"a = $long" -> List(long -> Kind.Text)
    )

    for ((sql, parts) <- expected) withClue(s"[${sql.take(40)}]: ") {
      val tokens = SqlHighlight.tokens(sql)
      tokens.collect { case SqlHighlight.Token(text, Some(kind)) => text -> kind } shouldBe parts
      tokens.map(_.text).mkString shouldBe sql
    }
  }
}
