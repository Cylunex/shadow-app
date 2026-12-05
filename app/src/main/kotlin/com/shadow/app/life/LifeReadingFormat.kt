package com.shadow.app.life

import java.math.RoundingMode
import java.time.ZoneId

internal fun recordZone(id: String?, fallback: ZoneId = ZoneId.systemDefault()): ZoneId =
    id?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: fallback

internal fun durationLabel(rawMinutes: String?): String? {
    val minutes = rawMinutes?.toBigDecimalOrNull()?.takeIf { it.signum() >= 0 }
        ?.setScale(0, RoundingMode.HALF_UP)?.toPlainString()?.toLongOrNull() ?: return null
    val hours = minutes / 60
    val remainder = minutes % 60
    return when {
        hours == 0L -> "${remainder}分"
        remainder == 0L -> "${hours}小时"
        else -> "${hours}小时${remainder}分"
    }
}
