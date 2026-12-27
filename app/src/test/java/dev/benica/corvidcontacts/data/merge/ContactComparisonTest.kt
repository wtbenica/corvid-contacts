// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.data.merge

import dev.benica.corvidcontacts.data.local.ContactEntity
import dev.benica.corvidcontacts.data.model.Phone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactComparisonTest {

    private val base = ContactEntity(
        id = "A",
        displayName = "Ada",
        company = "Engines",
        jobTitle = "Analyst",
        emails = null,
        phones = listOf(Phone("+1 888-188-1900", "HOME")),
        photoUrl = null,
        etag = "etag-1",
    )

    @Test
    fun `values each side changed alone are combined without review`() {
        val comparison = ContactComparison(
            device = base.copy(company = "Looms"),
            server = base.copy(jobTitle = null),
            base = base,
        )

        assertFalse(comparison.needsReview)
        assertEquals("Looms", comparison.preview.company)
        assertEquals(null, comparison.preview.jobTitle)
    }

    @Test
    fun `a value both sides changed is a clash that starts with the device's`() {
        val comparison = ContactComparison(
            device = base.copy(company = "Looms"),
            server = base.copy(company = "Gears"),
            base = base,
        )

        assertEquals(
            listOf(ContactMergeConflict(ConflictField.COMPANY, "Looms", "Gears")),
            comparison.clashes
        )
        assertEquals("Looms", comparison.preview.company)
    }

    @Test
    fun `lists keep every entry, marked with the side that alone has it`() {
        val comparison = ContactComparison(
            device = base.copy(phones = listOf(Phone("+1 888-188-1933", "HOME"))),
            server = base.copy(phones = listOf(Phone("+1 888-188-1999", "HOME"))),
            base = base,
        )

        assertTrue(comparison.needsReview)
        assertEquals(
            listOf("+1 888-188-1933", "+1 888-188-1999"),
            comparison.preview.phones?.map { it.value }
        )
        assertEquals(
            listOf(ConflictSide.DEVICE, ConflictSide.SERVER),
            comparison.sources[DiffList.PHONES]
        )
    }

    @Test
    fun `without the original every difference is a clash`() {
        val comparison = ContactComparison(base.copy(company = "Looms"), base, null)

        assertEquals(listOf(ConflictField.COMPANY), comparison.clashes.map { it.field })
    }
}
