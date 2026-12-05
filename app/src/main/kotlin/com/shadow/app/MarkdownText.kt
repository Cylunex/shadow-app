package com.shadow.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Document
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.LinkReferenceDefinition
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text as MarkdownLiteral
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser

private val markdownParser = Parser.builder().maxOpenBlockParsers(32).build()

@Composable internal fun MarkdownText(text: String, modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyLarge) {
    val colors = MaterialTheme.colorScheme
    val code = SpanStyle(fontFamily = FontFamily.Monospace, background = colors.surfaceContainerHigh, fontSize = .94.em)
    val quote = SpanStyle(color = colors.onSurfaceVariant)
    val link = SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)
    val rendered = remember(text, code, quote, link) { markdownText(text, code, quote, link) }
    Text(rendered, modifier, style = style)
}

internal fun markdownText(
    text: String, code: SpanStyle = SpanStyle(fontFamily = FontFamily.Monospace),
    quote: SpanStyle = SpanStyle(), link: SpanStyle = SpanStyle(textDecoration = TextDecoration.Underline),
): AnnotatedString {
    if (text.length > 120_000) return AnnotatedString(text)
    val rendered = try {
        val root = markdownParser.parse(text)
        buildAnnotatedString { MarkdownContents(this, code, quote, TextLinkStyles(style = link)).node(root, 0) }
    } catch (_: IllegalStateException) {
        null
    }
    return rendered?.takeIf { it.isNotBlank() } ?: AnnotatedString(text)
}

private class MarkdownContents(
    private val text: AnnotatedString.Builder, private val code: SpanStyle,
    private val quote: SpanStyle, private val link: TextLinkStyles,
) {
    private var nesting = 0

    private fun Node.children() = generateSequence(firstChild) { it.next }

    private fun contents(parent: Node, depth: Int, separator: String = "") {
        check(nesting < 64)
        nesting++
        try {
            parent.children().filterNot { it is LinkReferenceDefinition }.forEachIndexed { index, child ->
                if (index > 0) text.append(separator)
                node(child, depth)
            }
        } finally {
            nesting--
        }
    }

    fun node(node: Node, depth: Int) {
        when (node) {
            is Document -> contents(node, depth, "\n\n")
            is MarkdownLiteral -> text.append(node.literal)
            is Heading -> text.withStyle(SpanStyle(fontWeight = FontWeight.Bold,
                fontSize = if (node.level <= 2) 1.18.em else 1.06.em)) { contents(node, depth) }
            is StrongEmphasis -> text.withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { contents(node, depth) }
            is Emphasis -> text.withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { contents(node, depth) }
            is Code -> text.withStyle(code) { append(node.literal) }
            is FencedCodeBlock -> text.withStyle(code) { append(node.literal.removeSuffix("\n")) }
            is IndentedCodeBlock -> text.withStyle(code) { append(node.literal.removeSuffix("\n")) }
            is HtmlInline -> text.append(node.literal)
            is HtmlBlock -> text.append(node.literal)
            is HardLineBreak, is SoftLineBreak -> text.append('\n')
            is ThematicBreak -> text.append("—")
            is BlockQuote -> text.withStyle(quote) {
                append("│ ")
                contents(node, depth, "\n│ ")
            }
            is BulletList -> list(node, depth) { "• " }
            is OrderedList -> list(node, depth) { index -> "${(node.markerStartNumber ?: 1).toLong() + index}. " }
            is Link -> {
                val address = personalSiteAddress(node.destination)
                if (address == null) contents(node, depth)
                else text.withLink(LinkAnnotation.Url(address.toASCIIString(), link)) { contents(node, depth) }
            }
            else -> contents(node, depth)
        }
    }

    private fun list(list: Node, depth: Int, marker: (Int) -> String) {
        list.children().forEachIndexed { index, item ->
            if (index > 0) text.append('\n')
            text.append("  ".repeat(depth) + marker(index))
            contents(item, depth + 1, "\n")
        }
    }
}
