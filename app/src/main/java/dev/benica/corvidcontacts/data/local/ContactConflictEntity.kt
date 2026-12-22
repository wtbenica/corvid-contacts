// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Records that pushing a locally-edited contact up to the server was rejected because the
 * server's copy had moved on since the edit was made, so the local edit couldn't be applied
 * blindly without risking losing whatever changed server-side.
 *
 * @property contactId The conflicting contact's ID.
 * @property serverSnapshotJson The server's current copy of the contact (JSON-encoded
 * [ContactEntity]), for the user to compare against their own edit - `null` if the contact was
 * deleted on the server instead.
 * @property detectedAt When the conflict was found, in epoch millis.
 */
@Entity(tableName = "contact_conflicts")
data class ContactConflictEntity(
    @PrimaryKey val contactId: ContactId,
    val serverSnapshotJson: String?,
    val detectedAt: Long,
)
