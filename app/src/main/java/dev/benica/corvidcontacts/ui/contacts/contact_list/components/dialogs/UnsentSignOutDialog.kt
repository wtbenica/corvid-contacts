// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.ui.contacts.contact_list.components.dialogs

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import dev.benica.corvidcontacts.R
import dev.benica.corvidcontacts.ui.contacts.ContactsViewModel
import dev.benica.corvidcontacts.ui.contacts.common_ui.CCAlertDialog

/** Asks before a sign out that would lose changes the server doesn't have yet. */
@Composable
fun UnsentSignOutHost(viewModel: ContactsViewModel) {
    val confirm by viewModel.confirmSignOut.collectAsState()
    if (!confirm) return

    CCAlertDialog(
        onDismissRequest = viewModel::cancelSignOut,
        title = R.string.logout_confirm_title,
        confirmButton = R.string.list_menu_logout,
        onConfirm = { viewModel.logout(confirmed = true) },
        dismissButton = R.string.action_cancel,
    ) {
        Text(
            stringResource(R.string.logout_confirm_message) + "\n\n" +
                    stringResource(R.string.logout_unsent_changes)
        )
    }
}
