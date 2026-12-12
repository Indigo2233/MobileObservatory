package com.indigo.mobileobservatory.assistant

import android.content.Context
import android.content.res.Configuration
import com.indigo.mobileobservatory.R
import java.util.Locale

/**
 * Old topics and providers can still quote the previous menu language. Only adapt complete,
 * known paths in assistant prose, never user input, stored text, code, links or single words.
 */
internal class IrisMenuPaths(private val context: Context) {
    private val replacements by lazy {
        val other = if (context.getString(R.string.iris_ui_language) == "en")
            Locale.SIMPLIFIED_CHINESE else Locale.ENGLISH
        // Look up aliases in a temporary configuration only. This never changes the app locale.
        val source = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            setLocale(other)
        })
        buildMap<List<String>, String> {
            for (from in listOf(context, source)) {
                for (item in IrisFeature.entries) {
                    if (item.parents.isNotEmpty()) put(item.labels(from::getString), item.path(context::getString))
                }
                put(listOf(from.getString(R.string.star_map), from.getString(R.string.push_to_targets)),
                    IrisFeature.TARGETS.path(context::getString))
                for (title in listOf(R.string.plate_solve, R.string.polar_alignment, R.string.stack_offline_title)) {
                    val path = listOf(R.string.cockpit_tab_tools, title)
                    put(path.map(from::getString), path.joinToString(" → ", transform = context::getString))
                }
            }
            // These paths were in older replies and do not match the current UI resources.
            put(listOf("Tools", "Plate solving"), listOf(R.string.cockpit_tab_tools, R.string.plate_solve)
                .joinToString(" → ", transform = context::getString))
            for ((old, item) in listOf("Find with scope" to IrisFeature.PUSH_TO,
                "pointing-camera alignment" to IrisFeature.CALIBRATION, "Polar alignment" to IrisFeature.POLAR_ALIGNMENT)) {
                put(listOf("Star map", "Prepare", old), item.path(context::getString))
            }
        }.map { (labels, replacement) ->
            val path = labels.joinToString("""[ \t]*[>›→＞][ \t]*""", transform = Regex::escape)
            Regex("""(?<![a-zA-Z0-9_])$path(?![a-zA-Z0-9_])""", RegexOption.IGNORE_CASE) to replacement
        }
    }

    fun forDisplay(message: IrisMessage): IrisMessage {
        if (message.role != "assistant" || message.text.none { it in ">›→＞" }) return message
        var fence: String? = null
        val localized = message.text.lineSequence().joinToString("\n") { line ->
            val marker = line.trimStart().takeWhile { it == '`' || it == '~' }
            val open = fence
            when {
                open != null -> {
                    if (marker.startsWith(open) && line.trim() == marker) fence = null
                    line
                }
                marker.length >= 3 -> { fence = marker; line }
                '`' in line || "://" in line || "](" in line || line.none { it in ">›→＞" } -> line
                else -> replacements.fold(line) { text, (path, label) -> path.replace(text) { label } }
            }
        }
        return if (localized == message.text) message else message.copy(text = localized)
    }
}
