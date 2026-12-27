// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A server copy still to be deleted because the server couldn't be reached at the time.
 *
 * @property etag When set, the delete only goes ahead if the server's copy still matches.
 * @property refused The server's copy had changed, so it was kept and the user hasn't been told yet.
 */
@Entity(tableName = "pending_deletes")
data class PendingDeleteEntity(
    @PrimaryKey val contactId: ContactId,
    val contactHref: String,
    val etag: String?,
    val name: String,
    val refused: Boolean = false,
)
