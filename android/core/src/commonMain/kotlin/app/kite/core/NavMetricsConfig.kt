package app.kite.core

/** H2: one optional navigation metric. Critical instructions are never represented here. */
enum class NavMetric(val key: String) {
    REMAINING_TIME("time"),
    REMAINING_DISTANCE("distance"),
    ETA("eta"),
    CURRENT_SPEED("speed"),
    NEXT_SPEED_LIMIT("limit"),
    ELEVATION_GAIN("elevation");

    fun label(czech: Boolean): String = when (this) {
        REMAINING_TIME -> if (czech) "Zbývající čas" else "Remaining time"
        REMAINING_DISTANCE -> if (czech) "Zbývající vzdálenost" else "Remaining distance"
        ETA -> if (czech) "Odhad příjezdu" else "ETA"
        CURRENT_SPEED -> if (czech) "Aktuální rychlost" else "Current speed"
        NEXT_SPEED_LIMIT -> if (czech) "Nejbližší limit" else "Next speed limit"
        ELEVATION_GAIN -> if (czech) "Převýšení" else "Elevation gain"
    }
}

/** Append-only persistence for `navMetrics` (`"default"` keeps the classic time/distance/ETA). */
object NavMetricsConfig {
    val DEFAULT: Set<NavMetric> = linkedSetOf(
        NavMetric.REMAINING_TIME,
        NavMetric.REMAINING_DISTANCE,
        NavMetric.ETA,
    )
    val PRIMARY: List<NavMetric> = listOf(
        NavMetric.REMAINING_TIME, NavMetric.REMAINING_DISTANCE, NavMetric.ETA,
    )
    val SUPPLEMENTARY: List<NavMetric> = listOf(
        NavMetric.CURRENT_SPEED, NavMetric.NEXT_SPEED_LIMIT, NavMetric.ELEVATION_GAIN,
    )

    fun parse(stored: String?): Set<NavMetric> {
        val text = stored?.trim().orEmpty()
        if (text.isEmpty() || text.equals("default", ignoreCase = true)) return DEFAULT
        if (text.equals("none", ignoreCase = true)) return emptySet()
        return NavMetric.entries.filter { it.key in text.split(",").map { t -> t.trim().lowercase() } }
            .toCollection(linkedSetOf())
    }

    fun serialize(metrics: Set<NavMetric>): String = when {
        metrics == DEFAULT -> "default"
        metrics.isEmpty() -> "none"
        else -> NavMetric.entries.filter { it in metrics }.joinToString(",") { it.key }
    }
}

object NavMetricsPolicy {
    /**
     * Primary summary rows in order. If the user clears every primary metric, time remains as the
     * one clear summary so the trip row is never blank.
     */
    fun primaryMetrics(enabled: Set<NavMetric>): List<NavMetric> {
        val on = NavMetricsConfig.PRIMARY.filter { it in enabled }
        return on.ifEmpty { listOf(NavMetric.REMAINING_TIME) }
    }

    /** Hard width budget: at most 2 compact badges on <= 360dp, at most 3 above. */
    fun compactCap(widthDp: Float): Int = if (widthDp <= 360f) 2 else 3

    /** Supplementary metrics that fit the width budget, in display order. */
    fun compactMetrics(enabled: Set<NavMetric>, widthDp: Float): List<NavMetric> =
        NavMetricsConfig.SUPPLEMENTARY.filter { it in enabled }.take(compactCap(widthDp))

    /** Critical guidance (turn banner, lanes, speed badge, primary controls) is never governed by metrics. */
    fun hidesCriticalGuidance(): Boolean = false
}
