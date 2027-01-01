package altitude.core.models

import java.net.JarURLConnection
import java.nio.file.Files
import java.nio.file.FileSystems
import java.nio.file.Path
import org.commonmark.ext.front.matter.YamlFrontMatterExtension
import org.commonmark.ext.front.matter.YamlFrontMatterVisitor
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.heading.anchor.IdGenerator
import org.commonmark.node.Code
import org.commonmark.node.CustomBlock
import org.commonmark.node.Heading
import org.commonmark.node.Image
import org.commonmark.node.Node
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.Text
import org.commonmark.parser.Parser

import scala.jdk.CollectionConverters._
import scala.util.Using

import altitude.core.Environment

final case class HelpLabel(adminsOnly: Boolean, needs: List[List[Permission]], features: List[Feature])

final case class HelpSection(title: String, anchor: String)

final case class HelpScreenshot(name: String, sentence: String, width: Int, height: Int):
  val urls: List[(String, String)] =
    List("light", "dark").map(theme => theme -> s"/static/images/screenshots/$name.$theme.png")
  val isTaken: Boolean = urls.forall((_, url) => getClass.getResource(url) != null)

final class HelpLabelBlock(val label: HelpLabel) extends CustomBlock

final class HelpScreenshotBlock(val screenshot: HelpScreenshot) extends CustomBlock

final case class HelpPage(
    slug: String,
    title: String,
    group: String,
    guests: Boolean,
    label: Option[HelpLabel],
    sections: List[HelpSection],
    document: Node)

object HelpPages:
  val ANCHOR_PREFIX = "help-"

  private val FOLDER = "/help"
  private val FILE_NAME = """\d+-(.+)\.md""".r
  private val LABEL_SPAN = "(needs|feature): (.+)".r
  private val SIZE = """(\d+)x(\d+)""".r

  private val parser =
    Parser.builder().extensions(List(TablesExtension.create(), YamlFrontMatterExtension.create()).asJava).build()

  lazy val all: List[HelpPage] = files.map(parse)

  def readableBy(accountType: AccountType): List[HelpPage] = all.filter(_.guests || accountType != AccountType.Guest)

  def find(slug: String, accountType: AccountType): Option[HelpPage] = readableBy(accountType).find(_.slug == slug)

  def neighborsOf(page: HelpPage, accountType: AccountType): (Option[HelpPage], Option[HelpPage]) =
    val (before, after) = readableBy(accountType).span(_ != page)
    before.lastOption -> after.drop(1).headOption

  private def files: List[(String, String)] =
    val folder = getClass.getResource(FOLDER)

    def read(directory: Path): List[(String, String)] =
      Using.resource(Files.list(directory)) {
        _.iterator.asScala.toList
          .sortBy(_.getFileName.toString)
          .map(file => file.getFileName.toString -> file)
          .collect { case (FILE_NAME(slug), file) => slug -> Files.readString(file) }
      }

    folder.openConnection match
      case jar: JarURLConnection =>
        Using.resource(FileSystems.newFileSystem(Environment.pathOf(jar.getJarFileURL)))(zip => read(zip.getPath(FOLDER)))
      case _ => read(Environment.pathOf(folder))

  def parse(slug: String, markdown: String): HelpPage =
    val document = parser.parse(markdown)
    val visitor = YamlFrontMatterVisitor()
    document.accept(visitor)
    val facts = visitor.getData.asScala.view.mapValues(_.asScala.toList).toMap

    val nodes = descendantsOf(document)
    val headings = nodes.collect { case heading: Heading => heading }
    headings.foreach(replaceLabel)
    nodes.collect { case image: Image => image }.foreach(replaceImage)

    val anchors = IdGenerator.builder().prefix(ANCHOR_PREFIX).build()
    HelpPage(
      slug,
      title = facts("title").head,
      group = facts("group").head,
      guests = facts("guests").head.toBoolean,
      label = Option.when(facts.contains("needs") || facts.contains("feature"))(labelOf(facts)),
      sections = headings.map(textOf).map(title => HelpSection(title, anchors.generateId(title))),
      document
    )

  private def labelOf(facts: Map[String, List[String]]): HelpLabel =
    val (admin, permissions) = facts.getOrElse("needs", Nil).partition(_ == AccountType.Admin.toString)
    HelpLabel(
      adminsOnly = admin.nonEmpty,
      needs = permissions.map(_.split(" or ").toList.map(Permission.valueOf)),
      features = facts.getOrElse("feature", Nil).map(Feature.valueOf)
    )

  private def replaceLabel(heading: Heading): Unit = heading.getNext match
    case paragraph: Paragraph =>
      val spans = childrenOf(paragraph).filter {
        case _: SoftLineBreak => false
        case text: Text => !text.getLiteral.isBlank
        case _ => true
      }
      val facts = spans.collect { case code: Code => code.getLiteral }.collect { case LABEL_SPAN(key, value) => key -> value }
      if facts.nonEmpty && facts.size == spans.size then
        paragraph.insertAfter(HelpLabelBlock(labelOf(facts.groupMap(_._1)(_._2))))
        paragraph.unlink()
    case _ =>

  // A figure inside a <p> is invalid: the browser would close the paragraph before it
  private def replaceImage(image: Image): Unit = image.getParent match
    case paragraph: Paragraph if childrenOf(paragraph).sizeIs == 1 =>
      paragraph.insertAfter(HelpScreenshotBlock(screenshotOf(image)))
      paragraph.unlink()
    case _ => throw IllegalArgumentException(s"The screenshot [${image.getDestination}] is not alone in its paragraph")

  private def screenshotOf(image: Image): HelpScreenshot = image.getTitle match
    case SIZE(width, height) => HelpScreenshot(image.getDestination, textOf(image), width.toInt, height.toInt)
    case other => throw IllegalArgumentException(s"No size of the screenshot [${image.getDestination}]: [$other]")

  def childrenOf(node: Node): List[Node] = Iterator.iterate(node.getFirstChild)(_.getNext).takeWhile(_ != null).toList

  private def descendantsOf(node: Node): List[Node] = childrenOf(node).flatMap(child => child :: descendantsOf(child))

  private def textOf(node: Node): String =
    descendantsOf(node).collect {
      case text: Text => text.getLiteral
      case code: Code => code.getLiteral
      case _: SoftLineBreak => " "
    }.mkString
