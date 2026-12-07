package com.shadow.app

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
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

private val markdownParser = Parser.builder().maxOpenBlockParsers(32).extensions(listOf(
    TablesExtension.create(), StrikethroughExtension.create(),
)).build()

private fun Node.children() = generateSequence(firstChild) { it.next }

private fun parseMarkdown(text: String): Node? = if (text.length <= 120_000) {
    try { markdownParser.parse(text) } catch (_: IllegalStateException) { null }
} else null

private data class MarkdownStyles(val code: SpanStyle, val quote: SpanStyle, val link: SpanStyle)

@Composable internal fun MarkdownText(text: String, modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyLarge) {
    val colors = MaterialTheme.colorScheme
    val code = SpanStyle(fontFamily = FontFamily.Monospace, background = colors.surfaceContainerHigh, fontSize = .94.em)
    val quote = SpanStyle(color = colors.onSurfaceVariant)
    val link = SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)
    val styles = MarkdownStyles(code, quote, link)
    val root = remember(text) { parseMarkdown(text) }
    if (root == null || root.firstChild == null) Text(text, modifier, style = style)
    else MarkdownBlocks(root, styles, style, modifier)
}

@Composable private fun MarkdownBlocks(root: Node, styles: MarkdownStyles, style: TextStyle, modifier: Modifier = Modifier) {
    val blocks = remember(root) {
        val groups = mutableListOf<List<Node>>()
        val paragraphs = mutableListOf<Node>()
        for (node in root.children().filterNot { it is LinkReferenceDefinition }) {
            when (node) {
                is FencedCodeBlock, is IndentedCodeBlock, is TableBlock, is BlockQuote, is ThematicBreak -> {
                    if (paragraphs.isNotEmpty()) { groups += paragraphs.toList(); paragraphs.clear() }
                    groups += listOf(node)
                }
                else -> paragraphs += node
            }
        }
        if (paragraphs.isNotEmpty()) groups += paragraphs
        groups
    }
    val line = MaterialTheme.colorScheme.outline
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (group in blocks) {
            when (val block = group.singleOrNull()) {
                is FencedCodeBlock -> MarkdownCodeBlock(block.literal, block.info.orEmpty().trim().substringBefore(' ').take(32))
                is IndentedCodeBlock -> MarkdownCodeBlock(block.literal, "")
                is TableBlock -> MarkdownTable(block, styles, style)
                is ThematicBreak -> HorizontalDivider()
                is BlockQuote -> MarkdownBlocks(block, styles, style.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
                    Modifier.drawBehind {
                        val x = if (layoutDirection == LayoutDirection.Ltr) 1.dp.toPx() else size.width - 1.dp.toPx()
                        drawLine(line, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
                    }.padding(start = 12.dp))
                else -> Text(remember(group, styles) { renderMarkdown(group, styles) }, style = style)
            }
        }
    }
}

@Composable private fun MarkdownCodeBlock(literal: String, language: String) {
    val code = literal.removeSuffix("\n")
    val colors = MaterialTheme.colorScheme
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var lastCopy by remember(code) { mutableIntStateOf(0) }
    var copied by remember(code) { mutableStateOf(false) }
    LaunchedEffect(lastCopy) {
        if (copied) { delay(1800); copied = false }
    }
    val shape = MaterialTheme.shapes.medium
    Column(Modifier.fillMaxWidth().border(shadowCardBorder(), shape).clip(shape).background(colors.surfaceContainerHigh)) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (language.isNotBlank()) Text(language, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
            TextButton(onClick = { scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("代码", code)))
                copied = true
                lastCopy++
            } }) {
                Text(if (copied) "已复制" else "复制代码")
            }
        }
        HorizontalDivider()
        Box(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp)) {
            SelectionContainer {
                Text(code, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace), softWrap = false)
            }
        }
    }
}

@Composable private fun MarkdownTable(table: TableBlock, styles: MarkdownStyles, style: TextStyle) {
    val rows = remember(table) {
        table.children().flatMap { section ->
            section.children().map { (section is TableHead) to it.children().filterIsInstance<TableCell>().toList() }
        }.toList()
    }
    val columnCount = rows.maxOfOrNull { it.second.size } ?: 0
    if (columnCount > 24 || rows.sumOf { it.second.size } > 800) {
        Text(remember(table, styles) { renderMarkdown(listOf(table), styles) }, style = style)
        return
    }
    val colors = MaterialTheme.colorScheme
    val cells = remember(rows, styles) { rows.map { (header, row) -> header to row.map { renderMarkdown(listOf(it), styles) } } }
    val widths = remember(cells) {
        List(columnCount) { index ->
            (cells.maxOf { it.second.getOrNull(index)?.text?.fold(0) { width, c -> width + if (c.code >= 0x2e80) 2 else 1 } ?: 0 }
                .coerceIn(11, 24) * 8 + 24).dp
        }
    }
    val tableWidth = widths.fold(0.dp) { width, cell -> width + cell } + (columnCount - 1).coerceAtLeast(0).dp
    val shape = MaterialTheme.shapes.medium
    Column(Modifier.border(shadowCardBorder(), shape).clip(shape).background(colors.surfaceContainerLow).horizontalScroll(rememberScrollState())) {
        for ((index, item) in cells.withIndex()) {
            val (header, row) = item
            if (index > 0) HorizontalDivider(Modifier.width(tableWidth))
            Row(Modifier.height(IntrinsicSize.Min).then(if (header) Modifier.background(colors.surfaceContainerHigh) else Modifier)) {
                for ((column, width) in widths.withIndex()) {
                    if (column > 0) Box(Modifier.fillMaxHeight().width(1.dp).background(colors.outlineVariant))
                    val alignment = when (rows[index].second.getOrNull(column)?.alignment) {
                        TableCell.Alignment.LEFT -> TextAlign.Left
                        TableCell.Alignment.CENTER -> TextAlign.Center
                        TableCell.Alignment.RIGHT -> TextAlign.Right
                        else -> TextAlign.Start
                    }
                    Text(row.getOrElse(column) { AnnotatedString("") }, Modifier.width(width).padding(9.dp),
                        textAlign = alignment, style = if (header) style.copy(fontWeight = FontWeight.SemiBold) else style)
                }
            }
        }
    }
}

internal fun markdownText(
    text: String, code: SpanStyle = SpanStyle(fontFamily = FontFamily.Monospace),
    quote: SpanStyle = SpanStyle(), link: SpanStyle = SpanStyle(textDecoration = TextDecoration.Underline),
): AnnotatedString {
    val rendered = parseMarkdown(text)?.let { renderMarkdown(listOf(it), MarkdownStyles(code, quote, link)) }
    return rendered?.takeIf { it.isNotBlank() } ?: AnnotatedString(text)
}

private fun renderMarkdown(nodes: List<Node>, styles: MarkdownStyles) = buildAnnotatedString {
    val contents = MarkdownContents(this, styles.code, styles.quote, TextLinkStyles(style = styles.link))
    nodes.forEachIndexed { index, node ->
        if (index > 0) append("\n\n")
        contents.node(node, 0)
    }
}

private class MarkdownContents(
    private val text: AnnotatedString.Builder, private val code: SpanStyle,
    private val quote: SpanStyle, private val link: TextLinkStyles,
) {
    private var nesting = 0

    private fun contents(parent: Node, depth: Int, separator: String = "") {
        if (nesting >= 64) {
            val pending = ArrayDeque<Node>()
            parent.children().toList().asReversed().forEach(pending::addLast)
            while (pending.isNotEmpty()) {
                when (val child = pending.removeLast()) {
                    is MarkdownLiteral -> text.append(child.literal)
                    is Code -> text.append(child.literal)
                    is HardLineBreak, is SoftLineBreak -> text.append('\n')
                    else -> child.children().toList().asReversed().forEach(pending::addLast)
                }
            }
            return
        }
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
            is Strikethrough -> text.withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { contents(node, depth) }
            is Emphasis -> text.withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { contents(node, depth) }
            is Code -> text.withStyle(code) { append(node.literal) }
            is FencedCodeBlock -> text.withStyle(code) { append(node.literal.removeSuffix("\n")) }
            is IndentedCodeBlock -> text.withStyle(code) { append(node.literal.removeSuffix("\n")) }
            is HtmlInline -> text.append(node.literal)
            is HtmlBlock -> text.append(node.literal)
            is HardLineBreak, is SoftLineBreak -> text.append('\n')
            is ThematicBreak -> text.append("—")
            is TableBlock, is TableHead, is TableBody -> contents(node, depth, "\n")
            is TableRow -> contents(node, depth, "  ")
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
