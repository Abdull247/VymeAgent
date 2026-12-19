package vyme.ai.agent.feature.agent.presentation.component

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import vyme.ai.agent.R
import vyme.ai.agent.core.ui.AppTextField
import vyme.ai.agent.core.ui.dialogTextFieldColors

/**
 * Small rename dialog for a chat session. Shared by the sidebar long-press sheet and the chat
 * header tools menu, so both entries keep the same behaviour.
 */
@Composable
fun ChatRenameDialog(
    title: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var renameText by remember(title) { mutableStateOf(title) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_rename_session)) },
        text = {
            AppTextField(
                value = renameText,
                onValueChange = { renameText = it },
                singleLine = true,
                label = stringResource(R.string.chat_session_name),
                modifier = Modifier.fillMaxWidth(),
                colors = dialogTextFieldColors()
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(renameText) },
                enabled = renameText.isNotBlank() && renameText != title
            ) { Text(stringResource(R.string.common_rename)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    )
}
