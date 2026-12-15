package com.shadow.app

import androidx.compose.runtime.*
import com.shadow.bot.ApiFailure
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.LocalDate

private val historyPath = Regex("""(?:snapshots|funds/[0-9]{6}/history)[?]to=([0-9]{4}-[0-9]{2}-[0-9]{2})""")

internal fun validDatedHistoryPath(path: String): Boolean {
    val day = historyPath.matchEntire(path)?.groupValues?.get(1) ?: return false
    return runCatching { LocalDate.parse(day) }.isSuccess
}

internal data class DatedHistory(val page: JSONObject? = null, val error: String? = null)

// A custom date can precede the latest 1096 rows. Fetch only when the server
// confirms there is an older page. Never label the latest page as historical.
@Composable internal fun datedHistory(
    latest: JSONObject, through: LocalDate?, path: String, read: FoliantRead, onDenied: (ApiFailure) -> Unit,
): DatedHistory {
    if (through == null) return DatedHistory(latest)
    val currentRead by rememberUpdatedState(read)
    val denied by rememberUpdatedState(onDenied)
    var state by remember(latest, through, path) { mutableStateOf(DatedHistory()) }
    LaunchedEffect(latest, through, path) {
        state = try {
            val page = currentRead.readActive("$path?to=$through", "")
            check(page.folioText("through") == through.toString())
            if (path.startsWith("funds/")) check(page.folioText("code") == latest.folioText("code"))
            DatedHistory(page)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            if (failure is ApiFailure && failure.status in setOf(401,403)) denied(failure)
            DatedHistory(error = "无法读取更早的历史，请刷新重试。")
        }
    }
    return state
}
