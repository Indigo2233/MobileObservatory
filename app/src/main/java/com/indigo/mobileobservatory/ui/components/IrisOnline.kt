package com.indigo.mobileobservatory.ui.components

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.assistant.IrisAction
import com.indigo.mobileobservatory.assistant.IrisLookup
import com.indigo.mobileobservatory.assistant.IrisSkyPosition
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred

internal class IrisLookupApproval(val query: IrisLookup) {
    val decision = CompletableDeferred<Boolean>()
}

@Composable
internal fun IrisOnlineConsent(approval: IrisLookupApproval) {
    val query = approval.query
    fun reply(ok: Boolean) { approval.decision.complete(ok) }
    AlertDialog(
        onDismissRequest = { reply(false) },
        title = { Text(stringResource(query.feed.title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(listOfNotNull(query.feed.source, query.designation).joinToString(" · "),
                    style = MaterialTheme.typography.titleSmall)
                Text(stringResource(if (query.includesSite) R.string.iris_lookup_site else R.string.iris_lookup_public))
                if (query.feed.license != null) Text(
                    stringResource(R.string.iris_source_terms, query.feed.license), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { reply(true) }, modifier = Modifier.testTag("iris-allow-lookup")) {
            Text(stringResource(R.string.iris_lookup_once))
        } },
        dismissButton = { TextButton(onClick = { reply(false) }, modifier = Modifier.testTag("iris-deny-lookup")) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
internal fun IrisPositionDialog(position: IrisSkyPosition, onDismiss: () -> Unit, confirm: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(position.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("J2000", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.iris_ra_hours, String.format(Locale.ROOT, "%.6f", position.raHours)),
                    fontFamily = FontFamily.Monospace)
                Text(stringResource(R.string.iris_dec_degrees, String.format(Locale.ROOT, "%+.5f", position.decDeg)),
                    fontFamily = FontFamily.Monospace)
                Text(stringResource(if (position.measuredAt == null) R.string.iris_fixed_position else R.string.iris_snapshot_position))
            }
        },
        confirmButton = { TextButton(onClick = {
            if (position.current(Instant.now())) confirm() else {
                onDismiss()
                Toast.makeText(context, R.string.iris_expired_position, Toast.LENGTH_SHORT).show()
            }
        }, modifier = Modifier.testTag("iris-confirm-position")) { Text(stringResource(R.string.iris_map_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
internal fun IrisCitation(action: IrisAction.Citation) {
    val context = LocalContext.current
    fun open(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, url, Toast.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Toast.makeText(context, url, Toast.LENGTH_LONG).show()
        }
    }
    val feed = action.feed
    TextButton(onClick = { open(feed.link) }, modifier = Modifier.testTag("iris-source")) {
        Text(action.label, style = MaterialTheme.typography.labelMedium)
    }
    if (feed.licenseUrl != null && feed.license != null) {
        TextButton(onClick = { open(feed.licenseUrl) }) {
            Text(stringResource(R.string.iris_source_credit, feed.license), style = MaterialTheme.typography.labelSmall)
        }
    }
}
