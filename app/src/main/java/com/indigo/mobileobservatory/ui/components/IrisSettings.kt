@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.indigo.mobileobservatory.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.assistant.*
import com.indigo.mobileobservatory.ui.screens.rememberPageForeground
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

internal fun irisErrorLabel(error: Exception): Int = when (error) {
    is IrisPrivateOutputException -> R.string.iris_private_reply
    is IrisPersonaUnavailableException -> R.string.iris_persona_unavailable
    is IrisApiException -> when (error.status) {
        401, 403 -> R.string.iris_auth_failed
        404 -> R.string.iris_model_failed
        429 -> R.string.iris_rate_limit
        else -> R.string.iris_network_failed
    }
    is IllegalArgumentException -> R.string.iris_invalid_config
    else -> R.string.iris_network_failed
}

@Composable
internal fun IrisSettings(
    store: IrisConfigStore = IrisConfigStore.get(LocalContext.current),
    listModels: suspend (String, String) -> List<IrisCatalogModel> = IrisService::listModels,
    verify: suspend (IrisConfig) -> Boolean = { IrisService.verify(it) }
) {
    val enabled by store.enabled.collectAsState()
    var form by remember(store) { mutableStateOf<Job?>(null) }
    var editSession by remember(store) { mutableStateOf<IrisConfig?>(null) }
    var storageError by remember { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    fun closeForm() {
        form?.cancel()
        form = null
        editSession = null
    }
    DisposableEffect(owner, store) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) closeForm()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            closeForm()
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("iris-switch")
        .toggleable(value = enabled, role = Role.Switch) { activate ->
            storageError = false
            try {
                when {
                    form != null -> closeForm()
                    !activate -> store.disable()
                    !store.reenableSaved() -> form = Job()
                }
            } catch (_: Exception) { storageError = true }
        }, verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.iris_feature), Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall)
        Switch(checked = enabled, onCheckedChange = null)
    }
    if (storageError) Text(stringResource(R.string.iris_store_failed), color = MaterialTheme.colorScheme.error)
    if (enabled) TextButton(onClick = {
        try {
            editSession = store.disableForEditing()
            storageError = false
            form = Job()
        } catch (_: Exception) { storageError = true }
    }) { Text(stringResource(R.string.iris_edit_connection)) }
    val ticket = form
    if (ticket != null && !enabled && rememberPageForeground()) {
        key(ticket) {
            IrisConnectionForm(store, editSession, ticket, listModels, verify, ::closeForm)
        }
    }
}

@Composable
private fun IrisConnectionForm(
    store: IrisConfigStore,
    editSession: IrisConfig?,
    ticket: Job,
    listModels: suspend (String, String) -> List<IrisCatalogModel>,
    verify: suspend (IrisConfig) -> Boolean,
    close: () -> Unit
) {
    var key by remember { mutableStateOf("") }
    var endpoint by remember { mutableStateOf("https://api.openai.com/v1") }
    var model by remember { mutableStateOf("") }
    var pickingModel by remember(endpoint, key) { mutableStateOf(false) }
    var focusModel by remember { mutableStateOf(false) }
    val modelFocus = remember { FocusRequester() }
    var protocol by remember { mutableStateOf(IrisProtocol.RESPONSES) }
    var rememberKey by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var errorRes by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    DisposableEffect(ticket) { onDispose { ticket.cancel() } }
    BackHandler(onBack = close)
    LaunchedEffect(store) {
        try {
            val saved = editSession ?: withContext(Dispatchers.IO) { store.load() }
            if (saved != null) {
                key = saved.key
                endpoint = saved.endpoint
                model = saved.model
                protocol = saved.protocol
                rememberKey = editSession == null
            }
        } catch (c: CancellationException) { throw c }
        catch (_: Exception) { errorRes = R.string.iris_store_failed }
        finally { loading = false }
    }
    LaunchedEffect(focusModel) {
        if (focusModel) {
            modelFocus.requestFocus()
            focusModel = false
        }
    }
    val editable = !busy && !loading
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(endpoint, { value ->
            if (value != endpoint) {
                // A credential or deployment name entered for one endpoint must never follow an edit.
                key = ""
                model = ""
                errorRes = 0
                endpoint = value
                suggestedIrisProtocol(value)?.let { protocol = it }
            }
        }, enabled = editable, singleLine = true, label = { Text(stringResource(R.string.iris_endpoint)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth().testTag("iris-endpoint"))
        OutlinedTextField(key, { key = it; errorRes = 0 }, enabled = editable, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            label = { Text(stringResource(R.string.iris_api_key)) },
            modifier = Modifier.fillMaxWidth().testTag("iris-api-key"))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(model, { model = it; errorRes = 0 }, enabled = editable, singleLine = true,
                label = { Text(stringResource(R.string.iris_model)) },
                placeholder = { Text(stringResource(R.string.iris_model_id_hint)) },
                modifier = Modifier.weight(1f).focusRequester(modelFocus).testTag("iris-model"))
            OutlinedButton(onClick = {
                focusManager.clearFocus()
                pickingModel = true
            }, enabled = editable && endpoint.isNotBlank() && key.isNotBlank(),
                modifier = Modifier.testTag("iris-list-models")) {
                Text(stringResource(R.string.iris_choose_model))
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("iris-remember")
            .toggleable(rememberKey, enabled = editable, role = Role.Checkbox) { rememberKey = it },
            verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = rememberKey, onCheckedChange = null, enabled = editable)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.iris_remember_key))
        }
        TextButton(onClick = { advanced = !advanced }, enabled = editable, modifier = Modifier.testTag("iris-advanced")) {
            Text(stringResource(R.string.iris_advanced))
            Icon(if (advanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
        }
        if (advanced) {
            for ((value, name) in listOf(IrisProtocol.RESPONSES to "Responses", IrisProtocol.CHAT to "Chat Completions")) {
                FilterChip(selected = protocol == value, onClick = { protocol = value },
                    enabled = editable, label = { Text(name) }, modifier = Modifier.testTag("iris-protocol-${value.name}"))
            }
        }
        if (errorRes != 0) Text(stringResource(errorRes), color = MaterialTheme.colorScheme.error)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                busy = true
                errorRes = 0
                scope.launch(ticket) {
                    try {
                        val config = IrisConfig(endpoint = endpoint.trim(), model = model.trim(),
                            key = key.trim(), protocol = protocol)
                        val supported = verify(config)
                        // Cancel, Back and ON_STOP revoke this form synchronously. A late
                        // provider response must never persist the key or re-enable Iris.
                        ticket.ensureActive()
                        ensureActive()
                        store.enable(config.copy(toolsEnabled = supported), rememberKey)
                        key = ""
                        close()
                    } catch (c: CancellationException) { throw c }
                    catch (e: Exception) { errorRes = irisErrorLabel(e) }
                    finally { busy = false }
                }
            }, enabled = editable && key.isNotBlank() && model.isNotBlank() && endpoint.isNotBlank(),
                modifier = Modifier.testTag("iris-enable")) {
                Text(stringResource(if (busy) R.string.iris_connecting else R.string.iris_enable))
            }
            TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) }
        }
    }
    if (pickingModel) {
        IrisModelPicker(endpoint, key, model, ticket, listModels,
            onDismiss = { pickingModel = false },
            onManual = { pickingModel = false; focusModel = true },
            onSelected = {
                model = it
                pickingModel = false
                errorRes = 0
            })
    }
}

private fun suggestedIrisProtocol(address: String): IrisProtocol? {
    val uri = runCatching { URI(address.trim()) }.getOrNull() ?: return null
    val path = uri.path.orEmpty().trimEnd('/')
    return when {
        path.endsWith("/chat/completions") -> IrisProtocol.CHAT
        path.endsWith("/responses") -> IrisProtocol.RESPONSES
        uri.host.equals("api.deepseek.com", ignoreCase = true) -> IrisProtocol.CHAT
        uri.host.equals("api.openai.com", ignoreCase = true) -> IrisProtocol.RESPONSES
        else -> null
    }
}
