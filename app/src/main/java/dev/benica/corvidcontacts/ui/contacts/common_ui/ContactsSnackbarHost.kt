// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.ui.contacts.common_ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import dev.benica.corvidcontacts.R
import dev.benica.corvidcontacts.ui.contacts.ContactsEvent
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

/**
 * Shows [events] as snackbars at the bottom of the app, above the keyboard. It sits outside the
 * screens so a message still appears when the screen that caused it has closed.
 */
@Composable
fun ContactsSnackbarHost(
    events: SharedFlow<ContactsEvent>,
    modifier: Modifier = Modifier,
) {
    val hostState = remember { SnackbarHostState() }
    val resources = LocalResources.current

    LaunchedEffect(events) {
        events.collect { event ->
            when (event) {
                is ContactsEvent.Error -> {
                    val message = if (event.formatArgs != null) {
                        resources.getString(
                            event.resId,
                            event.formatArgs
                        )
                    } else {
                        resources.getString(event.resId)
                    }
                    launch { hostState.showSnackbar(message) }
                }

                is ContactsEvent.RepairPerformed -> {
                    val parts = buildList {
                        if (event.stats.photoCount > 0) add("${event.stats.photoCount} photo(s)")
                        if (event.stats.phoneCount > 0) add("${event.stats.phoneCount} phone(s)")
                    }

                    val message = resources
                        .getString(R.string.list_repair_notification)
                        .format(parts.joinToString(", "))
                    launch {
                        hostState.showSnackbar(
                            message = message,
                            duration = SnackbarDuration.Long
                        )
                    }
                }

                is ContactsEvent.Message -> {
                    val message = when (val m = event.message) {
                        is ContactsEvent.ContactsMessage.ContactsArchived -> {
                            resources.getQuantityString(
                                R.plurals.snackbar_contacts_archived,
                                m.count,
                                m.count
                            )
                        }

                        is ContactsEvent.ContactsMessage.ContactsUnarchived -> {
                            resources.getQuantityString(
                                R.plurals.snackbar_contacts_unarchived,
                                m.count,
                                m.count
                            )
                        }

                        is ContactsEvent.ContactsMessage.ContactsDeleted -> {
                            resources.getQuantityString(
                                R.plurals.snackbar_contacts_deleted,
                                m.count,
                                m.count
                            )
                        }

                        is ContactsEvent.ContactsMessage.ContactsMoved -> {
                            resources.getQuantityString(
                                R.plurals.snackbar_contacts_moved,
                                m.count,
                                m.count
                            )
                        }

                        is ContactsEvent.ContactsMessage.ContactsAddedToGroup -> {
                            resources.getQuantityString(
                                R.plurals.snackbar_contacts_added_to_group,
                                m.count,
                                m.count,
                                m.groupName
                            )
                        }

                        is ContactsEvent.ContactsMessage.ContactsRemovedFromGroup -> {
                            resources.getQuantityString(
                                R.plurals.snackbar_contacts_removed_from_group,
                                m.count,
                                m.count,
                                m.groupName
                            )
                        }

                        ContactsEvent.ContactsMessage.ContactsDeletedOffline ->
                            resources.getString(R.string.snackbar_contacts_deleted_offline)

                        is ContactsEvent.ContactsMessage.DeleteRefused ->
                            resources.getString(R.string.snackbar_delete_refused, m.name)

                        is ContactsEvent.ContactsMessage.ChangeRejected ->
                            resources.getString(R.string.snackbar_change_rejected, m.name)

                        ContactsEvent.ContactsMessage.ContactSaved -> resources.getString(R.string.snackbar_contact_saved)
                        ContactsEvent.ContactsMessage.ContactSavedOffline -> resources.getString(R.string.snackbar_contact_saved_offline)
                        ContactsEvent.ContactsMessage.ContactSaveConflict -> resources.getString(R.string.snackbar_contact_save_conflict)
                        ContactsEvent.ContactsMessage.ContactsMerged -> resources.getString(R.string.snackbar_contact_merged)
                    }
                    val duration = when (event.message) {
                        is ContactsEvent.ContactsMessage.DeleteRefused,
                        is ContactsEvent.ContactsMessage.ChangeRejected -> SnackbarDuration.Long

                        else -> SnackbarDuration.Short
                    }
                    launch { hostState.showSnackbar(message, duration = duration) }
                }
            }
        }
    }

    SnackbarHost(
        hostState,
        modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
    )
}
