package com.shadow.app.life

import java.math.RoundingMode
import org.json.JSONObject

internal fun String.healthNumberText(metric: String? = null, settings: HomeHealthSettings? = null, unit: String = ""): String {
    val value = toBigDecimalOrNull() ?: return this
    if (metric == "lab_value" || metric == "fitness_value") return value.stripTrailingZeros().toPlainString()
    val rounded = value.setScale(2, RoundingMode.HALF_UP)
    // Avoid displaying e.g. "24 · 正常" if a value just below an exclusive upper bound rounds up.
    if (metric != null && settings != null && rounded.compareTo(value) != 0) {
        val scale = settings.scale(metric)
        if (scale != null && scale.status(value.toDouble(), unit) != scale.status(rounded.toDouble(), unit)) {
            return value.stripTrailingZeros().toPlainString()
        }
    }
    return (if (rounded.signum() == 0) value else rounded).stripTrailingZeros().toPlainString()
}

internal fun JSONObject.healthReadingText(settings: HomeHealthSettings? = null): String? {
    val value = reviewText("value") ?: return null
    val metric = reviewText("metric_key") ?: reviewText("metric") ?: reviewText("key")
    val unit = reviewText("unit")
    return listOfNotNull(value.healthNumberText(metric, settings, unit.orEmpty()), unit).joinToString(" ")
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

// Keep the observed axis intact. A distant goal must not flatten the measured variation.
internal fun HealthScale.chartBoundaries(unit: String, min: Double, max: Double): List<Double> {
    if (!unit.equals(range.unit, ignoreCase = true) || min >= max) return emptyList()
    return listOfNotNull(range.low, range.high).distinct().filter { it > min && it < max }
}
