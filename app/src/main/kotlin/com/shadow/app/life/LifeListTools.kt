package com.shadow.app.life

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.graphics.Color
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

private val spaces = Regex("""[\s\p{Z}\uFEFF]+""")
internal fun listSearchKey(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC)
    .replace(spaces, " ").trim().lowercase(Locale.ROOT)

internal fun shoppingNeed(list: JSONObject, item: JSONObject): String? {
    if (item.optString("state") != "needed") return null
    val planned = item.kText("quantity")
    val amount = when {
        list.kText("shortfall_on") != null -> planned
        list.kText("required_on") != null -> item.optJSONObject("stock_check")?.kText("missing")
        else -> null
    }
    if (amount?.toBigDecimalOrNull()?.signum() == 0) return null
    val name = item.getString("name")
    val unit = item.kText("unit")?.let { " $it" }.orEmpty()
    return when {
        amount != null -> "$name · $amount$unit"
        planned != null -> "$name · 计划 $planned$unit，待核对库存"
        else -> "$name · 待核对数量"
    }
}

@Composable internal fun CopyListButton(label: String, lines: List<String>, enabled: Boolean) {
    if (lines.isEmpty()) return
    val context = LocalContext.current
    var message by remember(lines) { mutableStateOf("") }
    TextButton(enabled = enabled, onClick = {
        message = runCatching {
            val clipboard = requireNotNull(context.getSystemService(ClipboardManager::class.java))
            clipboard.setPrimaryClip(ClipData.newPlainText(label, lines.joinToString("\n")))
            "已复制 ${lines.size} 项"
        }.getOrDefault("无法访问剪贴板，请重试")
    }) { Text("$label（${lines.size}）") }
    if (message.isNotEmpty()) Text(message)
}

internal fun readingMatches(text: String, search: String): List<Int> {
    val term = search.trim()
    if (term.isEmpty()) return emptyList()
    return Regex(Regex.escape(term), RegexOption.IGNORE_CASE).findAll(text).map { it.range.first }.toList()
}

// The reader splits long paragraphs for rendering. A match can straddle two parts.
internal fun highlightedPart(part: LibraryPart, offset: Int?, length: Int) = buildAnnotatedString {
    append(part.text.trimEnd('\r', '\n'))
    if (offset != null) {
        val start = maxOf(0, offset - part.offset)
        val end = minOf(this.length, offset - part.offset + length)
        if (end > start) addStyle(SpanStyle(color = Color(0xFF1D2420), background = Color(0xFFFFE480)), start, end)
    }
}
