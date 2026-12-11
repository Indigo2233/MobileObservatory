package com.indigo.mobileobservatory.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.assistant.IrisApiException
import com.indigo.mobileobservatory.assistant.IrisCatalogModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

/** A display priority for IDs and aliases actually advertised by the provider. */
private fun preferredModelName(text: String): Boolean {
    val compact = text.lowercase().filter(Char::isLetterOrDigit)
    return compact.contains("gpt62sol") || compact.contains("deepseekv41flash") ||
        compact.contains("deepseek41flash") || compact.contains("ds41flash")
}

private fun catalogError(error: Exception) = when {
    error is IllegalArgumentException -> R.string.iris_catalog_invalid
    error is IrisApiException && error.status in listOf(401, 403) -> R.string.iris_auth_failed
    error is IrisApiException && error.status == 429 -> R.string.iris_rate_limit
    error is IrisApiException && error.status in listOf(404, 405, 501) -> R.string.iris_catalog_unsupported
    else -> R.string.iris_catalog_failed
}

@Composable
internal fun IrisModelPicker(
    endpoint: String,
    key: String,
    selectedId: String,
    form: Job,
    listModels: suspend (String, String) -> List<IrisCatalogModel>,
    onDismiss: () -> Unit,
    onManual: () -> Unit,
    onSelected: (String) -> Unit
) {
    var models by remember { mutableStateOf(emptyList<IrisCatalogModel>()) }
    var query by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableIntStateOf(0) }
    LaunchedEffect(endpoint, key, refresh) {
        val request = coroutineContext.job
        val registration = form.invokeOnCompletion { request.cancel() }
        try {
            ensureActive()
            val response = listModels(endpoint.trim(), key.trim())
            ensureActive()
            models = withContext(Dispatchers.Default) {
                val (selected, rest) = response.partition { it.id == selectedId }
                val (preferred, other) = rest.partition { preferredModelName(it.id) || it.name?.let(::preferredModelName) == true }
                selected + preferred + other
            }
            if (models.size <= 8) query = ""
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            ensureActive()
            error = catalogError(e)
        } finally {
            registration.dispose()
            if (request.isActive) loading = false
        }
    }
    val visible = remember(models, query) {
        val needle = query.trim()
        models.filter { it.id.contains(needle, ignoreCase = true) || it.name?.contains(needle, ignoreCase = true) == true }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.iris_available_models)) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                if (loading) item {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.iris_catalog_loading))
                    }
                }
                if (error != 0) item {
                    Text(stringResource(error), Modifier.testTag("iris-model-error"),
                        color = MaterialTheme.colorScheme.error)
                }
                if (models.size > 8) item {
                    OutlinedTextField(query, { query = it }, singleLine = true,
                        label = { Text(stringResource(R.string.iris_model_search)) },
                        modifier = Modifier.fillMaxWidth().testTag("iris-model-search"))
                }
                if (!loading && error == 0 && visible.isEmpty()) item {
                    Text(stringResource(if (models.isEmpty()) R.string.iris_catalog_empty else R.string.iris_model_no_match),
                        Modifier.padding(vertical = 8.dp).testTag("iris-model-empty"))
                }
                items(visible, key = { it.id }) { model ->
                    val name = model.name?.takeIf { it != model.id }
                    val selected = model.id == selectedId
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("iris-model-option-" + model.id)
                        .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelected(model.id) })
                        .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(name ?: model.id, style = MaterialTheme.typography.bodyLarge)
                            if (name != null) Text(model.id, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (selected) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                models = emptyList()
                loading = true
                error = 0
                refresh++
            }, enabled = !loading, modifier = Modifier.testTag("iris-model-refresh")) {
                Text(stringResource(R.string.iris_refresh_models))
            }
        },
        dismissButton = {
            TextButton(onClick = onManual, modifier = Modifier.testTag("iris-model-close")) {
                Text(stringResource(R.string.iris_model_manual))
            }
        }
    )
}
