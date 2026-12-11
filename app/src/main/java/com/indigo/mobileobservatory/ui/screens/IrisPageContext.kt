package com.indigo.mobileobservatory.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf

/** Read by the shell on the UI thread before opening Iris covers the originating screen. */
internal class IrisPageContext {
    private class Entry(val priority: Int, val read: () -> String)
    private val entries = mutableListOf<Entry>()

    fun register(priority: Int, read: () -> String): () -> Unit {
        val entry = Entry(priority, read)
        entries += entry
        return { entries.remove(entry) }
    }

    fun snapshot(): String = entries.maxByOrNull { it.priority }?.let { it.read().take(400) }.orEmpty()
}

internal val LocalIrisPageContext = staticCompositionLocalOf<IrisPageContext?> { null }

internal fun String.singleLineTarget(): String = take(64).replace('\n', ' ').replace('\r', ' ')

/** The shell only supplies a registry to the visible page while Iris is enabled. */
@Composable
internal inline fun IrisPageHelp(priority: Int = 0, crossinline read: () -> String) {
    val registry = LocalIrisPageContext.current ?: return
    val current = rememberUpdatedState { read() }
    DisposableEffect(registry, priority) {
        val remove = registry.register(priority) { current.value() }
        onDispose(remove)
    }
}
