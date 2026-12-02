package com.indigo.mobileobservatory.ui.components

import kotlin.math.max

/** Scale each trace to its visible finite observations, including a margin for a flat trace. */
internal fun focusPlotRange(values: List<Float?>, percent: Boolean): ClosedFloatingPointRange<Float>? {
    var low = Float.POSITIVE_INFINITY
    var high = Float.NEGATIVE_INFINITY
    for (value in values) {
        if (value == null || !value.isFinite()) continue
        low = minOf(low, value)
        high = maxOf(high, value)
    }
    if (low > high) return null
    val margin = max((high - low) * .08f, .02f)
    val upper = if (percent) (high + margin).coerceAtMost(100f) else high + margin
    return (low - margin).coerceAtLeast(0f)..upper
}
