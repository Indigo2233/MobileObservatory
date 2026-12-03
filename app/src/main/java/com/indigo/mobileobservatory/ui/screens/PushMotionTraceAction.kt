package com.indigo.mobileobservatory.ui.screens

import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.pointing.PhoneSkyAttitudeSource
import com.indigo.mobileobservatory.pointing.pushMotionTrace
import com.indigo.mobileobservatory.util.FileLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PushMotionTraceAction(source: PhoneSkyAttitudeSource, fieldDeg: Double) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var saving by remember { mutableStateOf(false) }
    if (source.available) TextButton(enabled = !saving, onClick = {
        saving = true
        val samples = source.recentMotionSamples()
        scope.launch {
            try {
                val message = withContext(Dispatchers.IO) {
                    val trace = pushMotionTrace(samples, fieldDeg)
                    when {
                        trace == null -> R.string.push_motion_unavailable
                        FileLogger.saveDiagnostic("PushToMotion", trace) -> R.string.push_motion_saved
                        else -> R.string.push_motion_write_failed
                    }
                }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            } finally { saving = false }
        }
    }) { Text(stringResource(R.string.push_motion_trace)) }
}
