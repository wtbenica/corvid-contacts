// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.ui.contacts.contact_list.components.dialogs

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.benica.corvidcontacts.R
import dev.benica.corvidcontacts.data.repository.ContactConflict
import dev.benica.corvidcontacts.ui.contacts.ContactsViewModel
import dev.benica.corvidcontacts.ui.contacts.common_ui.CCAlertDialog
import dev.benica.corvidcontacts.ui.contacts.common_ui.CCTextButton

/**
 * Shows the first of [conflicts] (one at a time - resolving it reveals the next, if any) and lets
 * the user pick which version to keep. Shows nothing when [conflicts] is empty.
 */
@Composable
fun SyncConflictDialog(
    conflicts: List<ContactConflict>,
    onKeepMine: (contactId: String) -> Unit,
    onUseServerVersion: (contactId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val conflict = conflicts.firstOrNull() ?: return
    val name = conflict.local.getEffectiveDisplayName()
    val deleted = conflict.serverSnapshot == null

    CCAlertDialog(
        onDismissRequest = onDismiss,
        title = R.string.sync_conflict_dialog_title,
        confirmButton = R.string.sync_conflict_keep_mine,
        onConfirm = { onKeepMine(conflict.local.id) },
        dismissButton = R.string.sync_conflict_cancel,
    ) {
        Column(modifier = Modifier.padding(4.dp)) {
            Text(
                stringResource(
                    if (deleted) R.string.sync_conflict_dialog_message_deleted
                    else R.string.sync_conflict_dialog_message,
                    name
                )
            )
            CCTextButton(
                text = if (deleted) R.string.sync_conflict_use_server_deleted else R.string.sync_conflict_use_server,
                onClick = { onUseServerVersion(conflict.local.id) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Surfaces [ContactsViewModel.conflicts] as a [SyncConflictDialog], one at a time. Dismissing it
 * ("Decide later") hides it only until the next new conflict arrives or the current one is
 * resolved, at which point it's shown again - conflicts aren't lost, just deferred.
 */
@Composable
fun SyncConflictHost(viewModel: ContactsViewModel) {
    val conflicts by viewModel.conflicts.collectAsState()
    var dismissed by remember { mutableStateOf(false) }

    LaunchedEffect(conflicts.firstOrNull()?.local?.id) { dismissed = false }

    if (!dismissed) {
        SyncConflictDialog(
            conflicts = conflicts,
            onKeepMine = viewModel::resolveConflictKeepMine,
            onUseServerVersion = viewModel::resolveConflictKeepServer,
            onDismiss = { dismissed = true },
        )
    }
}
