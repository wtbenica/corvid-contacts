// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ContactConflictDao {
    @Query("SELECT * FROM contact_conflicts")
    fun getAll(): Flow<List<ContactConflictEntity>>

    @Query("SELECT * FROM contact_conflicts WHERE contactId = :contactId")
    suspend fun getByContactId(contactId: ContactId): ContactConflictEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrReplace(conflict: ContactConflictEntity)

    @Query("DELETE FROM contact_conflicts WHERE contactId = :contactId")
    suspend fun deleteByContactId(contactId: ContactId)

    @Query("DELETE FROM contact_conflicts")
    suspend fun clearConflicts()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBase(base: ContactBaseEntity)

    @Query("SELECT * FROM contact_bases WHERE contactId = :contactId")
    suspend fun getBase(contactId: ContactId): ContactBaseEntity?

    @Query("DELETE FROM contact_bases WHERE contactId = :contactId")
    suspend fun deleteBase(contactId: ContactId)

    @Query("DELETE FROM contact_bases")
    suspend fun clearBases()
}
