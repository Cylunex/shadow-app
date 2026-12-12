package com.shadow.bot

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class AgendaKind { Reminder, Commitment }

data class AgendaItem(val id: String, val kind: AgendaKind, val title: String, val nextAt: Long) {
    init { require(id.isNotBlank() && title.isNotBlank()) }
    val time: String get() = clock.format(Instant.ofEpochMilli(nextAt))
    private companion object {
        val clock: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.CHINA).withZone(AgendaPage.zone)
    }
}

/** The service projects the remainder of one Shanghai day for just one contact. */
data class AgendaPage(val entryId: String, val date: LocalDate, val items: List<AgendaItem>, val hasMore: Boolean) {
    companion object {
        val zone: ZoneId = ZoneId.of("Asia/Shanghai")
        fun day(at: Long): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    }

    init {
        require(entryId.isNotBlank() && items.size <= 20 && (!hasMore || items.size == 20))
        require(items.all { day(it.nextAt) == date } && items.zipWithNext().all { (a, b) -> a.nextAt <= b.nextAt })
        require(items.distinctBy { it.kind to it.id }.size == items.size)
    }

    fun discussion(item: AgendaItem): String {
        require(item in items) { "安排已变化，请重新查看。" }
        val kind = if (item.kind == AgendaKind.Commitment) "定时跟进" else "提醒"
        return "想和你聊聊这条${kind}（北京时间 $date ${item.time}）\n${item.title}"
    }
}

data class AgendaState(val entryId: String? = null, val page: AgendaPage? = null,
    val loading: Boolean = false, val error: String? = null)

fun BotState.canReadAgenda(entryId: String): Boolean =
    connected && !needsLogin && !offline && syncIssue == null && "agenda" in capabilities &&
        roles.any { it.id == entryId && (selected == entryId || selected == null && !it.archived) }
