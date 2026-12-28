// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A server copy still to be deleted because the server couldn't be reached at the time. A refused
 * row is a notice for the user, and is also used for edits the server rejected.
 *
 * @property etag When set, the delete only goes ahead if the server's copy still matches.
 * @property refused The server didn't take the change and the user hasn't been told yet. With an
 * [etag], the server's copy had changed; without one, the server rejected the change outright.
 */
@Entity(tableName = "pending_deletes")
data class PendingDeleteEntity(
    @PrimaryKey val contactId: ContactId,
    val contactHref: String,
    val etag: String?,
    val name: String,
    val refused: Boolean = false,
)
