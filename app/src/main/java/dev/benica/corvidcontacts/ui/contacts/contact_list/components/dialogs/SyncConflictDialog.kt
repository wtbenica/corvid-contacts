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
 * Announces the first of [conflicts] (one at a time - resolving it reveals the next, if any). A
 * contact changed on both sides is reviewed field by field; one deleted on the server only needs a
 * yes or no. Shows nothing when [conflicts] is empty.
 */
@Composable
fun SyncConflictDialog(
    conflicts: List<ContactConflict>,
    onReview: (contactId: String) -> Unit,
    onKeepMine: (contactId: String) -> Unit,
    onDelete: (contactId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val conflict = conflicts.firstOrNull() ?: return
    val name = conflict.local.getEffectiveDisplayName()
    val deleted = conflict.serverSnapshot == null

    CCAlertDialog(
        onDismissRequest = onDismiss,
        title = R.string.sync_conflict_dialog_title,
        confirmButton = if (deleted) R.string.sync_conflict_keep_mine else R.string.sync_conflict_review,
        onConfirm = { if (deleted) onKeepMine(conflict.local.id) else onReview(conflict.local.id) },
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
            if (deleted) {
                CCTextButton(
                    text = R.string.sync_conflict_use_server_deleted,
                    onClick = { onDelete(conflict.local.id) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * Surfaces [ContactsViewModel.conflicts] as a [SyncConflictDialog] while [visible]. "Decide later"
 * hides it until a sync or save finds the conflict again.
 */
@Composable
fun SyncConflictHost(
    viewModel: ContactsViewModel,
    visible: Boolean,
    onReview: (contactId: String) -> Unit,
) {
    val conflicts by viewModel.conflicts.collectAsState()
    var dismissed by remember { mutableStateOf(false) }

    LaunchedEffect(conflicts.firstOrNull()?.let { it.local.id to it.detectedAt }) { dismissed = false }

    if (visible && !dismissed) {
        SyncConflictDialog(
            conflicts = conflicts,
            onReview = {
                dismissed = true
                onReview(it)
            },
            onKeepMine = viewModel::resolveConflictKeepMine,
            onDelete = viewModel::resolveConflictAcceptDeletion,
            onDismiss = { dismissed = true },
        )
    }
}
