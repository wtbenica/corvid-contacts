// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.ui.contacts.contact_merge

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.benica.corvidcontacts.R
import dev.benica.corvidcontacts.data.local.ContactEntity
import dev.benica.corvidcontacts.data.local.ContactWithAddressBook
import dev.benica.corvidcontacts.data.merge.ConflictSide
import dev.benica.corvidcontacts.data.merge.ContactComparison
import dev.benica.corvidcontacts.data.merge.DiffField
import dev.benica.corvidcontacts.data.merge.DiffList
import dev.benica.corvidcontacts.data.merge.EntryDifference
import dev.benica.corvidcontacts.data.model.VCardType
import dev.benica.corvidcontacts.ui.contacts.ContactColors
import dev.benica.corvidcontacts.ui.contacts.PhoneFormatter
import dev.benica.corvidcontacts.ui.contacts.common_ui.BackNavButton
import dev.benica.corvidcontacts.ui.contacts.common_ui.CCIconButton
import dev.benica.corvidcontacts.ui.contacts.common_ui.CCScaffold
import dev.benica.corvidcontacts.ui.contacts.common_ui.CCScrollableColumn
import dev.benica.corvidcontacts.ui.contacts.common_ui.ContactAvatar
import dev.benica.corvidcontacts.ui.contacts.common_ui.ScreenChrome
import dev.benica.corvidcontacts.ui.contacts.contact_merge.components.ConflictContainer
import kotlinx.coroutines.launch

/**
 * Lists what differs between this device's copy of a contact ([local]) and the server's, with
 * each value marked by where it comes from. This device's values are selected to start with.
 */
@Composable
fun ConflictReviewScreen(
    local: ContactWithAddressBook,
    server: ContactEntity,
    onSave: suspend (ContactEntity) -> Boolean,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    includeCountryCode: Boolean = true,
    allContacts: List<ContactWithAddressBook> = emptyList(),
    showScaffold: Boolean = true,
    onChromeChange: ((ScreenChrome) -> Unit)? = null,
) {
    val context = LocalContext.current
    val comparison = remember(local.contact, server, includeCountryCode) {
        // The device's numbers were formatted when saved, so format the server's the same way.
        val phones = server.phones?.map {
            it.copy(value = PhoneFormatter.format(it.value, includeCountryCode, context, it.region))
        }
        ContactComparison(local.contact, server.copy(phones = phones))
    }
    var serverFields by remember(comparison) { mutableStateOf(emptySet<DiffField>()) }
    var kept by remember(comparison) {
        mutableStateOf(comparison.entries.filter { it.side == ConflictSide.DEVICE }.toSet())
    }
    var isSaving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val color = ContactColors.getAddressBookColorWithFallback(
        customColor = local.addressBook?.colorInt,
        href = local.contact.addressBookHref ?: ""
    )

    BackHandler(onBack = onCancel)

    val title = stringResource(R.string.sync_conflict_dialog_title)
    val navigationIcon: @Composable () -> Unit = { BackNavButton(onCancel) }
    val actions: @Composable RowScope.() -> Unit = {
        CCIconButton(
            icon = Icons.Rounded.Check,
            contentDescription = R.string.action_save,
            onClick = {
                isSaving = true
                scope.launch {
                    onSave(comparison.resolve(serverFields, kept))
                    isSaving = false
                }
            },
            color = MaterialTheme.colorScheme.onSurface,
            enabled = !isSaving
        )
    }

    val body: @Composable (PaddingValues) -> Unit = { padding ->
        CCScrollableColumn(systemPadding = padding) {
            Text(local.contact.getEffectiveDisplayName(), style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(
                    if (comparison.fields.isEmpty() && comparison.entries.isEmpty()) {
                        R.string.sync_conflict_no_differences
                    } else {
                        R.string.sync_conflict_review_note
                    }
                ),
                style = MaterialTheme.typography.bodyMedium
            )

            comparison.fields.forEach { difference ->
                val field = difference.field
                DifferenceCard(stringResource(field.labelRes), color) {
                    ConflictSide.entries.forEach { side ->
                        val fromServer = side == ConflictSide.SERVER
                        val value = if (fromServer) difference.server else difference.device
                        val selected = (field in serverFields) == fromServer
                        val select = {
                            serverFields = if (fromServer) serverFields + field else serverFields - field
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(selected, role = Role.RadioButton, onClick = select),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            if (field == DiffField.PHOTO && value != null) {
                                SourcedValue(side, "")
                                ContactAvatar(
                                    displayName = local.contact.getEffectiveDisplayName(),
                                    photoUrl = value,
                                    hasPhoto = true,
                                    id = local.contact.id,
                                    size = 56.dp,
                                    initials = local.contact.getInitials()
                                )
                            } else {
                                SourcedValue(side, value ?: stringResource(R.string.sync_conflict_empty))
                            }
                        }
                    }
                }
            }

            DiffList.entries.forEach { list ->
                val entries = comparison.entries.filter { it.list == list }
                if (entries.isNotEmpty()) {
                    DifferenceCard(stringResource(list.labelRes), color) {
                        entries.forEach { entry ->
                            EntryRow(
                                entry = entry,
                                allContacts = allContacts,
                                checked = entry in kept,
                                onCheckedChange = { kept = if (it) kept + entry else kept - entry }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showScaffold) {
        CCScaffold(
            title = title,
            navigationIcon = navigationIcon,
            topBarActions = actions,
            baseColor = color,
            modifier = modifier,
            content = body
        )
    } else {
        SideEffect {
            onChromeChange?.invoke(
                ScreenChrome(title = title, navigationIcon = navigationIcon, actions = actions)
            )
        }
        body(PaddingValues())
    }
}

@Composable
private fun DifferenceCard(
    label: String,
    color: Color,
    content: @Composable () -> Unit,
) {
    ConflictContainer(color = color) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

/** A value under the name of the copy it comes from. */
@Composable
private fun SourcedValue(side: ConflictSide, value: String) {
    Column {
        Text(
            stringResource(
                if (side == ConflictSide.DEVICE) R.string.sync_conflict_this_device
                else R.string.sync_conflict_server
            ),
            style = MaterialTheme.typography.labelMedium
        )
        if (value.isNotEmpty()) Text(value)
    }
}

@Composable
private fun EntryRow(
    entry: EntryDifference,
    allContacts: List<ContactWithAddressBook>,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    // A relationship can point at another contact by ID.
    val text = allContacts.find { it.contact.id == entry.text }?.contact?.getEffectiveDisplayName()
        ?: entry.text
    val type = entry.type?.let { VCardType.getLabel(it) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(checked, role = Role.Checkbox, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        SourcedValue(entry.side, listOfNotNull(text, type).joinToString(" · "))
    }
}

private val DiffField.labelRes: Int
    get() = when (this) {
        DiffField.PHOTO -> R.string.merge_conflict_field_photo
        DiffField.DISPLAY_NAME -> R.string.common_display_name
        DiffField.FIRST_NAME -> R.string.common_first_name
        DiffField.LAST_NAME -> R.string.common_last_name
        DiffField.MIDDLE_NAME -> R.string.common_middle_name
        DiffField.PREFIX -> R.string.common_prefix
        DiffField.SUFFIX -> R.string.common_suffix
        DiffField.NICKNAME -> R.string.common_nickname
        DiffField.COMPANY -> R.string.common_company
        DiffField.JOB_TITLE -> R.string.common_job_title
        DiffField.BIRTHDAY -> R.string.common_birthday
        DiffField.NOTES -> R.string.common_notes
    }

private val DiffList.labelRes: Int
    get() = when (this) {
        DiffList.PHONES -> R.string.common_phone
        DiffList.EMAILS -> R.string.common_email
        DiffList.ADDRESSES -> R.string.common_address
        DiffList.SOCIAL_PROFILES -> R.string.common_social
        DiffList.WEBSITES -> R.string.common_website
        DiffList.RELATIONSHIPS -> R.string.common_relationship
        DiffList.GROUPS -> R.string.common_groups
    }
