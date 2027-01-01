package altitude.core

import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.heading.anchor.HeadingAnchorExtension
import org.commonmark.node.Link
import org.commonmark.node.Node
import org.commonmark.node.Text
import org.commonmark.renderer.NodeRenderer
import org.commonmark.renderer.html.HtmlNodeRendererContext
import org.commonmark.renderer.html.HtmlRenderer
import play.twirl.api.Html

import scala.jdk.CollectionConverters._

import altitude.core.models.HelpLabel
import altitude.core.models.HelpLabelBlock
import altitude.core.models.HelpPage
import altitude.core.models.HelpPages
import altitude.core.models.HelpScreenshot
import altitude.core.models.HelpScreenshotBlock

object HelpText:
  private val PAGE_LINK = """\d+-(.+)\.md(?:#(.+))?""".r
  private val NEW_TAB = Map("target" -> "_blank", "rel" -> "noopener")

  def html(page: HelpPage)(label: HelpLabel => Html, screenshot: HelpScreenshot => Html): Html =
    val anchors = HeadingAnchorExtension.builder().idPrefix(HelpPages.ANCHOR_PREFIX).build()
    val renderer = HtmlRenderer
      .builder()
      .extensions(List(TablesExtension.create(), anchors).asJava)
      .nodeRendererFactory(context => Nodes(context, label, screenshot))
      .build()
    Html(renderer.render(page.document))

  private class Nodes(context: HtmlNodeRendererContext, label: HelpLabel => Html, screenshot: HelpScreenshot => Html)
    extends NodeRenderer:
    private val out = context.getWriter

    override def getNodeTypes: java.util.Set[Class[? <: Node]] =
      java.util.Set.of(classOf[Text], classOf[Link], classOf[HelpLabelBlock], classOf[HelpScreenshotBlock])

    override def render(node: Node): Unit = node match
      case text: Text => out.raw(ShortcutHints.hint(text.getLiteral).body)
      case link: Link =>
        link.getDestination match
          case PAGE_LINK(slug, anchor) =>
            anchorTag(link, Urls.Page.helpPage(slug) + Option(anchor).fold("")(toAnchor))
          case s"#$anchor" => anchorTag(link, toAnchor(anchor))
          case url if url.startsWith("https:") =>
            anchorTag(link, url, NEW_TAB, """<span class="visually-hidden"> (opens in a new tab)</span>""")
          case other => anchorTag(link, other)
      case block: HelpLabelBlock => out.raw(label(block.label).body)
      case block: HelpScreenshotBlock => out.raw(screenshot(block.screenshot).body)

    private def toAnchor(anchor: String): String = s"#${HelpPages.ANCHOR_PREFIX}$anchor"

    private def anchorTag(link: Link, href: String, attributes: Map[String, String] = Map.empty, after: String = ""): Unit =
      out.tag("a", (attributes + ("href" -> href)).asJava)
      HelpPages.childrenOf(link).foreach(context.render)
      out.raw(after)
      out.tag("/a")
