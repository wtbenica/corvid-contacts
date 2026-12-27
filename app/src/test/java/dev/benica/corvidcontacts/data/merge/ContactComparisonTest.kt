// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.data.merge

import dev.benica.corvidcontacts.data.local.ContactEntity
import dev.benica.corvidcontacts.data.model.Phone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactComparisonTest {

    private val device = ContactEntity(
        id = "A",
        displayName = "Ada",
        company = "Engines",
        emails = null,
        phones = listOf(Phone("+1 888-188-1933", "HOME"), Phone("+1 312-000-0000", "CELL")),
        photoUrl = null,
        etag = "etag-1",
    )
    private val server = device.copy(
        company = null,
        phones = listOf(Phone("+1 888-188-1999", "HOME"), Phone("+13120000000", "CELL")),
        etag = "etag-2",
    )
    private val comparison = ContactComparison(device, server)

    @Test
    fun `only differences are listed, each under its source`() {
        assertEquals(listOf(FieldDifference(DiffField.COMPANY, "Engines", null)), comparison.fields)
        assertEquals(
            listOf(
                ConflictSide.DEVICE to "+1 888-188-1933",
                ConflictSide.SERVER to "+1 888-188-1999",
            ),
            comparison.entries.map { it.side to it.text }
        )
    }

    @Test
    fun `choosing nothing from the server keeps the device's copy`() {
        val kept = comparison.entries.filter { it.side == ConflictSide.DEVICE }.toSet()

        val result = comparison.resolve(emptySet(), kept)

        assertEquals("Engines", result.company)
        assertEquals(device.phones, result.phones)
    }

    @Test
    fun `server choices replace the device's values`() {
        val kept = comparison.entries.filter { it.side == ConflictSide.SERVER }.toSet()

        val result = comparison.resolve(setOf(DiffField.COMPANY), kept)

        assertNull(result.company)
        assertTrue(result.phones!!.map { it.value } == listOf("+1 312-000-0000", "+1 888-188-1999"))
    }
}
