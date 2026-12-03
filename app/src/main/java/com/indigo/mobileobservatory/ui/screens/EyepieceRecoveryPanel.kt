package com.indigo.mobileobservatory.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.astro.ObserverSite
import com.indigo.mobileobservatory.astro.EquatorialCoordinates
import com.indigo.mobileobservatory.astro.PushSolarBody
import com.indigo.mobileobservatory.catalog.AssetDeepSkyCatalog
import com.indigo.mobileobservatory.catalog.CatalogObject
import com.indigo.mobileobservatory.catalog.eyepieceCheckStar
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal enum class EyepieceFixState(val hint: Int) {
    FIRST(R.string.sse_recovery_first), GUIDING(R.string.sse_recovery_guiding),
    AT_EYEPIECE(R.string.sse_recovery_low_power), MOVED(R.string.sse_recovery_moved),
    EXPIRED(R.string.sse_recovery_expired)
}

internal fun eyepieceFixState(observedElapsedMs: Long?, nowElapsedMs: Long, guiding: Boolean,
                             atEyepiece: Boolean): EyepieceFixState = when {
    observedElapsedMs == null -> EyepieceFixState.FIRST
    nowElapsedMs - observedElapsedMs !in 0L until com.indigo.mobileobservatory.pointing.QuickPushAlignment.MAX_AGE_MS -> EyepieceFixState.EXPIRED
    atEyepiece -> EyepieceFixState.AT_EYEPIECE
    guiding -> EyepieceFixState.GUIDING
    else -> EyepieceFixState.MOVED
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EyepieceRecoveryPanel(
    targetName: String,
    site: ObserverSite?,
    fixState: EyepieceFixState,
    canMeasure: Boolean,
    onMeasure: () -> Unit,
    onChangeField: (() -> Unit)?,
    onRealign: () -> Unit,
    onCheckStar: ((CatalogObject) -> Unit)?,
    onClose: () -> Unit,
    guidePosition: EquatorialCoordinates? = null,
    solarBody: PushSolarBody? = null,
    onCheckRemount: (() -> Unit)? = null,
    realignLabel: Int = R.string.sse_recovery_align
) {
    val context = LocalContext.current.applicationContext
    val catalog = remember(context) { AssetDeepSkyCatalog(context) }
    val foreground = rememberPageForeground()
    val checkStar by produceState<CatalogObject?>(null, targetName, site, foreground && onCheckStar != null,
        solarBody ?: guidePosition) {
        value = null
        if (site != null && onCheckStar != null && foreground) {
            while (isActive) {
                value = withContext(Dispatchers.IO) { catalog.eyepieceCheckStar(targetName, site, Instant.now(), guidePosition, solarBody) }
                delay(60_000)
            }
        }
    }
    BackHandler(enabled = foreground, onBack = onClose)
    // Keep the shell's device controls and global STOP outside this task surface.
    val colors = MaterialTheme.colorScheme
    Scaffold(containerColor = colors.background, contentColor = colors.onBackground, topBar = {
        TopAppBar(title = { Text(stringResource(R.string.sse_recovery_title, targetName),
            maxLines = 1, overflow = TextOverflow.Ellipsis) },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background,
                titleContentColor = colors.onBackground, navigationIconContentColor = colors.onBackground),
            navigationIcon = { IconButton(onClick = onClose) {
                Icon(Icons.Default.ArrowBack, stringResource(R.string.back))
            } })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(fixState.hint), Modifier.testTag("eyepiece-recovery-guidance"))
            if (fixState == EyepieceFixState.GUIDING) {
                Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.sse_recovery_continue))
                }
                TextButton(onClick = onMeasure, enabled = canMeasure) { Text(stringResource(R.string.sse_refresh_fix)) }
            } else Button(onClick = onMeasure, enabled = canMeasure, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (fixState == EyepieceFixState.FIRST) R.string.sse_recovery_locate else R.string.sse_refresh_fix))
            }
            if (onChangeField != null) TextButton(onClick = onChangeField) {
                Text(stringResource(R.string.sse_recovery_field))
            }
            TextButton(onClick = onCheckRemount ?: onRealign) {
                Text(stringResource(if (onCheckRemount != null) R.string.sse_recovery_check_mount else realignLabel))
            }
            val star = checkStar
            if (star != null && onCheckStar != null) TextButton(onClick = { onCheckStar(star) }) {
                Text(stringResource(R.string.sse_recovery_bright, star.name))
            }
        }
    }
}
