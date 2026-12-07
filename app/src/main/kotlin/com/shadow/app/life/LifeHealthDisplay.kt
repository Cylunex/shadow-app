package com.shadow.app.life

import java.math.RoundingMode
import org.json.JSONObject

internal fun String.healthNumberText(metric: String? = null): String {
    val value = toBigDecimalOrNull() ?: return this
    if (metric == "lab_value" || metric == "fitness_value") return value.stripTrailingZeros().toPlainString()
    val rounded = value.setScale(2, RoundingMode.HALF_UP)
    return (if (rounded.signum() == 0) value else rounded).stripTrailingZeros().toPlainString()
}

internal fun JSONObject.healthReadingText(): String? {
    val value = reviewText("value") ?: return null
    val metric = reviewText("metric_key") ?: reviewText("metric") ?: reviewText("key")
    return listOfNotNull(value.healthNumberText(metric), reviewText("unit")).joinToString(" ")
}

// Older servers and offline snapshots include a complete reading in the event title.
internal fun healthObservationTitle(title: String): String {
    val prefix = "身体测量 · "
    if (!title.startsWith(prefix)) return title
    val reading = title.removePrefix(prefix)
    val unit = reading.substringAfter(' ', "").substringBefore(" · ")
    return prefix + healthReadingLabel(reading, if (unit in listOf("kg", "lb")) "weight" else "lab_value")
}

internal fun healthSearchReading(kind: String, title: String, supporting: String): String =
    if (kind == "measurement") healthReadingLabel(supporting, title.takeIf { it in bodyMetrics } ?: "lab_value")
    else supporting.split(" · ").joinToString(" · ") { reading ->
        val separator = reading.indexOf(' ')
        if (separator < 0) reading
        else reading.substring(0, separator + 1) + healthReadingLabel(reading.substring(separator + 1), reading.substring(0, separator))
    }

private fun healthReadingLabel(reading: String, metric: String): String {
    val value = reading.substringBefore(' ')
    return value.healthNumberText(metric) + reading.substring(value.length)
}
