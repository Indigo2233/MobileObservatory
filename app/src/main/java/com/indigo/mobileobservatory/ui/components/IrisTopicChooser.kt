package com.indigo.mobileobservatory.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.assistant.IRIS_TOPIC_NAME_LIMIT
import com.indigo.mobileobservatory.assistant.IrisTopics
import com.indigo.mobileobservatory.assistant.normalizedIrisTopicName

@Composable
internal fun IrisTopicChooser(
    state: IrisTopics, onSelect: (String) -> Unit, onNew: () -> Unit,
    onRename: (String, String) -> Unit, onDelete: (String) -> Unit, onDismiss: () -> Unit
) {
    var renameId by rememberSaveable { mutableStateOf<String?>(null) }
    val renaming = state.items.find { it.id == renameId }
    if (renaming != null) {
        var input by rememberSaveable(renaming.id, stateSaver = TextFieldValue.Saver) {
            mutableStateOf(TextFieldValue(renaming.title, TextRange(0, renaming.title.length)))
        }
        val name = normalizedIrisTopicName(input.text)
        val tooLong = input.text.isNotBlank() && name == null
        val focus = remember { FocusRequester() }
        fun saveName() {
            if (name == null) return
            onRename(renaming.id, name)
            renameId = null
        }
        AlertDialog(onDismissRequest = { renameId = null },
            title = { Text(stringResource(R.string.iris_rename_topic)) },
            text = {
                OutlinedTextField(value = input, onValueChange = { input = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("iris-topic-name"),
                    label = { Text(stringResource(R.string.iris_topic_name)) }, isError = tooLong,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { saveName() }),
                    supportingText = if (tooLong) {
                        { Text(pluralStringResource(
                            R.plurals.iris_topic_name_limit,
                            IRIS_TOPIC_NAME_LIMIT,
                            IRIS_TOPIC_NAME_LIMIT)) }
                    } else null)
                LaunchedEffect(renaming.id) { focus.requestFocus() }
            },
            confirmButton = {
                TextButton(enabled = name != null, onClick = ::saveName, modifier = Modifier.testTag("iris-save-topic-name")) {
                    Text(stringResource(R.string.save))
                }
            },
            dismissButton = { TextButton(onClick = { renameId = null }) { Text(stringResource(android.R.string.cancel)) } })
        return
    }
    var deleteId by remember { mutableStateOf<String?>(null) }
    val deleting = state.items.find { it.id == deleteId }
    if (deleting != null) {
        AlertDialog(onDismissRequest = { deleteId = null },
            title = { Text(stringResource(R.string.iris_delete_title,
                deleting.title.ifBlank { stringResource(R.string.iris_empty_topic) })) },
            text = { Text(stringResource(R.string.iris_delete_detail)) },
            confirmButton = {
                TextButton(onClick = { onDelete(deleting.id) }, modifier = Modifier.testTag("iris-confirm-delete")) {
                    Text(stringResource(R.string.iris_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text(stringResource(android.R.string.cancel)) } })
        return
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.iris_topics)) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                items(state.items, key = { it.id }) { topic ->
                    val title = topic.title.ifBlank { stringResource(R.string.iris_empty_topic) }
                    val active = topic.id == state.activeId
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).heightIn(min = 48.dp).testTag("iris-topic-" + topic.id)
                            .selectable(selected = active, role = Role.RadioButton, onClick = { onSelect(topic.id) }),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (active) Icon(Icons.Default.Check, null, Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary)
                        }
                        IconButton(onClick = { renameId = topic.id }) {
                            Icon(Icons.Default.Edit, stringResource(R.string.iris_rename_named, title))
                        }
                        IconButton(onClick = { deleteId = topic.id }, modifier = Modifier.testTag("iris-delete-topic-" + topic.id)) {
                            Icon(Icons.Default.Delete, stringResource(R.string.iris_delete_named, title))
                        }
                    }
                }
                if (!state.canCreate) item {
                    Text(stringResource(R.string.iris_topics_full), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onNew, enabled = state.canCreate, modifier = Modifier.testTag("iris-new-topic")) {
                Text(stringResource(R.string.iris_new_topic))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } })
}
