// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A contact as it was before its first edit that hasn't reached the server, so a later conflict
 * can tell which side changed what.
 */
@Entity(tableName = "contact_bases")
data class ContactBaseEntity(
    @PrimaryKey val contactId: ContactId,
    val contactJson: String,
)
