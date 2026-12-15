package com.shadow.app

import com.shadow.bot.Attachment
import com.shadow.bot.Work
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

private val endedStates = setOf("completed", "cancelled", "failed", "excluded", "interrupted", "superseded")
internal fun Work.isOngoing() = state !in endedStates

private val monthDay = DateTimeFormatter.ofPattern("M月d日")
private val fullDay = DateTimeFormatter.ofPattern("yyyy年M月d日")
private val hourMinute = DateTimeFormatter.ofPattern("HH:mm")

internal fun messageTime(at: Long, zone: ZoneId = ZoneId.systemDefault()) =
    if (at <= 0) "" else Instant.ofEpochMilli(at).atZone(zone).format(hourMinute)

internal fun dayLabel(at: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
    if (at <= 0) return ""
    val date = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when (date) {
        today -> "今天"
        today.minusDays(1) -> "昨天"
        else -> date.format(if (date.year == today.year) monthDay else fullDay)
    }
}

internal fun contactTime(at: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
    val day = dayLabel(at, now, zone)
    return if (day == "今天") messageTime(at, zone) else day
}

private val dateTimeLabel = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")

internal fun localTimestampLabel(at: Long, zone: ZoneId = ZoneId.systemDefault()): String? =
    at.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).format(dateTimeLabel) }

internal fun localTimestampLabel(raw: String?, zone: ZoneId = ZoneId.systemDefault()): String? {
    if (raw.isNullOrBlank()) return null
    val stamp = raw.trim().replace(' ', 'T')
    return try {
        OffsetDateTime.parse(stamp).atZoneSameInstant(zone).format(dateTimeLabel)
    } catch (_: DateTimeParseException) {
        runCatching { LocalDateTime.parse(stamp).format(dateTimeLabel) }.getOrNull()
            ?: runCatching { LocalDate.parse(stamp).toString() }.getOrNull()
    }
}

internal fun ScreenState.reconnectPage(): Destination {
    val page = if (destination == Destination.AttachmentPreview) attachmentOrigin else destination
    if (page != Destination.MessageContext) return page
    return if (bot.messageContext?.entryId == bot.selected && bot.selected != null) page else messageContextOrigin
}

internal fun visibleAttachment(state: ScreenState, attachment: Attachment, entry: String?): Boolean {
    if (entry == null || state.bot.selected != entry || state.bot.needsLogin) return false
    if (state.destination == Destination.MessageContext ||
        state.destination == Destination.AttachmentPreview && state.attachmentOrigin == Destination.MessageContext) {
        val page = state.bot.messageContext ?: return false
        return page.entryId == entry && page.items.any { attachment in it.attachments }
    }
    return state.attachmentDrafts[entry].orEmpty().any { it.uploaded == attachment } ||
        state.bot.pending.any { it.entryId == entry && attachment in it.attachments } ||
        state.bot.messages.any { attachment in it.attachments }
}
