package com.indigo.mobileobservatory.sequence

data class SequenceSignals(
    val nowMillis: Long = 0L,
    val altitudeDeg: Double? = null,
    val altitudeRising: Boolean? = null,
    val minutesToMeridian: Double? = null,
    val temperatureC: Double? = null,
    val lastHfr: Double? = null,
    val filterName: String? = null,
    val sunAltitudeDeg: Double? = null,
    val moonAltitudeDeg: Double? = null,
    val moonIlluminationPct: Double? = null,
    val minutesSinceAutofocus: Double = Double.POSITIVE_INFINITY,
    val temperatureAtAutofocus: Double? = null,
    val filterAtAutofocus: String? = null,
    val hfrAtAutofocus: Double? = null
)

enum class TriggerMoment { Before, After }

class TriggerMemory {
    val meridianFired = mutableSetOf<NinaNode>()
    private val lights = mutableMapOf<NinaNode, Int>()

    fun clear() {
        lights.clear()
        meridianFired.clear()
    }

    fun noteLight(triggers: List<NinaNode>) {
        for (trigger in triggers) {
            when (trigger.className) {
                "DitherAfterExposures", "AutofocusAfterExposures", "CenterAfterDriftTrigger" ->
                    lights[trigger] = (lights[trigger] ?: 0) + 1
            }
        }
    }

    fun intervalDue(trigger: NinaNode, defaultInterval: Int): Boolean {
        val interval = (expressionNumber(trigger, "AfterExposures") ?: defaultInterval.toDouble()).toInt()
        return interval > 0 && (lights[trigger] ?: 0) >= interval
    }

    fun fired(trigger: NinaNode) {
        lights.remove(trigger)
        if (trigger.className == "MeridianFlipTrigger") meridianFired += trigger
    }

    fun resetInterval(className: String) {
        lights.keys.removeAll { it.className == className }
    }
}

fun knownCondition(className: String): Boolean = className in setOf(
    "LoopCondition",
    "AltitudeCondition",
    "TimeCondition",
    "TimeSpanCondition",
    "AboveHorizonCondition",
    "SunAltitudeCondition",
    "MoonAltitudeCondition",
    "MoonIlluminationCondition"
)

fun knownTrigger(className: String): Boolean = className in setOf(
    "MeridianFlipTrigger",
    "CenterAfterDriftTrigger",
    "DitherAfterExposures",
    "RestoreGuiding",
    "AutofocusAfterExposures",
    "AutofocusAfterTimeTrigger",
    "AutofocusAfterTemperatureChangeTrigger",
    "AutofocusAfterFilterChange",
    "AutofocusAfterHFRIncreaseTrigger"
)

fun loopAllows(condition: NinaNode, completed: Int): Boolean {
    val limit = expressionNumber(condition, "Iterations") ?: 2.0
    return completed < limit
}

fun limitAllows(condition: NinaNode, signals: SequenceSignals, startedAtMillis: Long): Boolean {
    return when (condition.className) {
        "AltitudeCondition", "AboveHorizonCondition" -> {
            val altitude = signals.altitudeDeg ?: return false
            if (signals.altitudeRising == true) return true
            altitude >= altitudeOffset(condition)
        }
        "SunAltitudeCondition" -> {
            val altitude = signals.sunAltitudeDeg ?: return false
            !compareOrdered(altitude, altitudeOffset(condition), altitudeComparator(condition))
        }
        "MoonAltitudeCondition" -> {
            val altitude = signals.moonAltitudeDeg ?: return false
            !compareOrdered(altitude, altitudeOffset(condition), altitudeComparator(condition))
        }
        "MoonIlluminationCondition" -> {
            val illumination = signals.moonIlluminationPct ?: return false
            val limit = expressionNumber(condition, "UserMoonIllumination") ?: 0.0
            !compareOrdered(illumination, limit, condition.intField("Comparator") ?: 3)
        }
        "TimeCondition" -> !localTimeReached(condition, signals.nowMillis)
        "TimeSpanCondition" -> {
            val legacyMinutes = expressionNumber(condition, "TimeSpan")
            val seconds = legacyMinutes?.times(60.0) ?: (
                (condition.doubleField("Hours") ?: 0.0) * 3600.0 +
                    (condition.doubleField("Minutes") ?: 0.0) * 60.0 +
                    (condition.doubleField("Seconds") ?: 0.0)
                )
            signals.nowMillis - startedAtMillis < (seconds * 1000.0).toLong()
        }
        else -> true
    }
}

fun altitudeComparator(node: NinaNode): Int {
    node.intField("Comparator")?.let { return it }
    val data = (node.fields["Data"] as? NinaValue.Obj)?.node
    return data?.intField("Comparator") ?: 3
}

fun compareOrdered(value: Double, threshold: Double, comparator: Int): Boolean = when (comparator) {
    0 -> kotlin.math.abs(value - threshold) < 0.5
    1 -> value < threshold
    2 -> value <= threshold
    3 -> value > threshold
    4 -> value >= threshold
    5 -> kotlin.math.abs(value - threshold) >= 0.5
    else -> value > threshold
}

fun altitudeOffset(condition: NinaNode): Double {
    condition.doubleField("AltitudeOffset")?.let { return it }
    val data = (condition.fields["Data"] as? NinaValue.Obj)?.node
    return data?.doubleField("Offset") ?: 30.0
}

fun localTimeReached(condition: NinaNode, nowMillis: Long): Boolean {
    val hours = condition.intField("Hours") ?: return false
    val minutes = condition.intField("Minutes") ?: 0
    val local = java.time.Instant.ofEpochMilli(nowMillis)
        .atZone(java.time.ZoneId.systemDefault())
    return local.hour * 60 + local.minute >= hours * 60 + minutes
}

fun insertedInstructions(trigger: NinaNode, settings: SequenceSettings = SequenceSettings()): List<String> =
    when (trigger.className) {
        "MeridianFlipTrigger" -> buildList {
            add("StopGuiding")
            add("SlewScopeToRaDec")
            if (settings.recenterAfterFlip) add("Center")
            if (settings.autofocusAfterFlip) add("RunAutofocus")
            add("StartGuiding")
        }
        "CenterAfterDriftTrigger" -> listOf("Center")
        "DitherAfterExposures" -> listOf("Dither")
        "RestoreGuiding" -> listOf("StartGuiding")
        "AutofocusAfterExposures",
        "AutofocusAfterTemperatureChangeTrigger",
        "AutofocusAfterTimeTrigger",
        "AutofocusAfterFilterChange",
        "AutofocusAfterHFRIncreaseTrigger" -> listOf("RunAutofocus")
        else -> emptyList()
    }

fun triggerRunnerItems(trigger: NinaNode): List<NinaNode> {
    val runner = (trigger.fields["TriggerRunner"] as? NinaValue.Obj)?.node ?: return emptyList()
    return runner.childItems()
}

internal fun shouldTriggerBefore(
    trigger: NinaNode,
    next: NinaNode?,
    readSignals: () -> SequenceSignals,
    memory: TriggerMemory,
    settings: SequenceSettings
): Boolean {
    return when (trigger.className) {
        "MeridianFlipTrigger" -> {
            if (trigger in memory.meridianFired) false
            else {
                val minutes = readSignals().minutesToMeridian ?: return false
                meridianFlipDue(minutes, settings)
            }
        }
        "CenterAfterDriftTrigger" -> nextIsLight(next) && memory.intervalDue(trigger, 1)
        "DitherAfterExposures" -> nextIsLight(next) && memory.intervalDue(trigger, 3)
        "RestoreGuiding" -> nextIsLight(next)
        "AutofocusAfterExposures" -> nextIsLight(next) && memory.intervalDue(trigger, 5)
        "AutofocusAfterTimeTrigger" -> {
            val minutes = expressionNumber(trigger, "Amount") ?: 30.0
            readSignals().minutesSinceAutofocus >= minutes
        }
        "AutofocusAfterTemperatureChangeTrigger" -> {
            val delta = expressionNumber(trigger, "Amount") ?: 5.0
            val now = readSignals().temperatureC ?: return false
            val then = readSignals().temperatureAtAutofocus ?: return false
            kotlin.math.abs(now - then) >= delta
        }
        "AutofocusAfterFilterChange" -> {
            val now = readSignals().filterName ?: return false
            val then = readSignals().filterAtAutofocus ?: return false
            now != then
        }
        "AutofocusAfterHFRIncreaseTrigger" -> {
            val percent = expressionNumber(trigger, "Amount") ?: 5.0
            val now = readSignals().lastHfr ?: return false
            val base = readSignals().hfrAtAutofocus ?: return false
            base > 0.0 && now >= base * (1.0 + percent / 100.0)
        }
        else -> false
    }
}

internal fun nextIsLight(next: NinaNode?): Boolean =
    next?.className == "TakeExposure" && (next.textField("ImageType")?.ifBlank { "LIGHT" } ?: "LIGHT").equals("LIGHT", ignoreCase = true)
