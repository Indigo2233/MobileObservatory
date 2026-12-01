package com.indigo.mobileobservatory.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.sequence.SequenceCaptureService

@Composable
internal fun SequenceNotificationOption() {
    val active by SequenceCaptureService.active.collectAsState()
    if (!active || Build.VERSION.SDK_INT < 33) return
    val context = LocalContext.current
    var handled by rememberSaveable { mutableStateOf(false) }
    if (handled || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED) return
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { handled = true }
    TextButton(onClick = { request.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
        Text(stringResource(R.string.sequence_bg_enable_notifications))
    }
}
