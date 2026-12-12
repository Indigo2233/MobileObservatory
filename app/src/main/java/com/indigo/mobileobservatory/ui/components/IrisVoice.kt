package com.indigo.mobileobservatory.ui.components

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.assistant.irisSpokenText
import java.util.Locale

internal fun irisSpeechIntent(locale: Locale) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)

internal fun irisDictation(code: Int, intent: Intent?): String? {
    if (code != Activity.RESULT_OK) return null
    return intent?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        ?.trim()?.takeIf { it.isNotEmpty() }?.take(2000)
}

/** The system owns the microphone. This control only fills an empty composer, never sends. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun IrisVoiceButton(enabled: Boolean, lastReply: String?, onText: (String) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val owner = LocalLifecycleOwner.current
    val locale = context.resources.configuration.locales[0]
    var waiting by remember { mutableStateOf(false) }
    val recognizer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val deliver = enabled && waiting
        waiting = false
        if (deliver) irisDictation(it.resultCode, it.data)?.let(onText)
    }
    val reader = remember(context) { IrisReader(context.applicationContext) }
    DisposableEffect(owner, reader) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) reader.stop()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            reader.stop()
        }
    }
    fun unavailable() {
        waiting = false
        Toast.makeText(context, R.string.iris_voice_empty, Toast.LENGTH_SHORT).show()
    }
    fun tap() {
        if (reader.active) return reader.stop()
        if (waiting) return
        focus.clearFocus()
        waiting = true
        try {
            recognizer.launch(irisSpeechIntent(locale))
        } catch (_: ActivityNotFoundException) {
            unavailable()
        } catch (_: SecurityException) {
            unavailable()
        }
    }
    val stop = reader.active
    Box(Modifier.size(48.dp).clip(CircleShape).testTag("iris-mic")
        .combinedClickable(enabled = enabled && !waiting, role = Role.Button, onClick = ::tap,
            onLongClickLabel = stringResource(R.string.iris_voice_read),
            onLongClick = if (lastReply.isNullOrBlank() || stop) null else { { reader.read(lastReply, locale) } }),
        contentAlignment = Alignment.Center) {
        Icon(if (stop) Icons.Default.Stop else Icons.Default.Mic,
            stringResource(if (stop) R.string.iris_voice_stop else R.string.iris_voice),
            tint = if (stop) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Allocate only on an explicit long press and release on completion, cancellation, topic exit or background. */
private class IrisReader(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var generation = 0
    var active by mutableStateOf(false)
        private set

    fun stop() {
        generation++
        active = false
        val previous = engine
        engine = null
        previous?.stop()
        previous?.shutdown()
    }

    fun read(markdown: String, locale: Locale) {
        stop()
        val id = generation
        active = true
        fun finish(error: Boolean) {
            if (id != generation) return
            stop()
            if (error) Toast.makeText(context, R.string.iris_voice_nolocal, Toast.LENGTH_SHORT).show()
        }
        val listener = object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) { main.post { finish(false) } }
            @Deprecated("Android callback")
            override fun onError(utteranceId: String?) { main.post { finish(true) } }
        }
        try {
            engine = TextToSpeech(context) { status ->
                main.post {
                    if (generation != id) return@post
                    val tts = engine ?: return@post finish(true)
                    if (status != TextToSpeech.SUCCESS) return@post finish(true)
                    val voice = tts.voices.orEmpty().filter {
                        !it.isNetworkConnectionRequired && it.locale.language == locale.language &&
                            KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
                    }.maxByOrNull { if (it.locale.country == locale.country) 1 else 0 }
                    if (voice == null || tts.setVoice(voice) != TextToSpeech.SUCCESS) return@post finish(true)
                    tts.setOnUtteranceProgressListener(listener)
                    val text = irisSpokenText(markdown).take(TextToSpeech.getMaxSpeechInputLength())
                    if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply-$id") != TextToSpeech.SUCCESS) finish(true)
                }
            }
        } catch (_: SecurityException) {
            finish(true)
        }
    }
}
