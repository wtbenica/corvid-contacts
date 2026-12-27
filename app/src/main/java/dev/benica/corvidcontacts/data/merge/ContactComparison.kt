// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.data.merge

import dev.benica.corvidcontacts.data.local.ContactEntity
import dev.benica.corvidcontacts.data.model.Email
import dev.benica.corvidcontacts.data.model.Phone
import dev.benica.corvidcontacts.data.model.Relationship
import dev.benica.corvidcontacts.data.model.SocialProfile
import dev.benica.corvidcontacts.data.model.StructuredAddress

/** Which copy of a contact changed on both sides a value comes from. */
enum class ConflictSide { DEVICE, SERVER }

/** A field holding one value. */
enum class DiffField(
    val valueOf: (ContactEntity) -> String?,
    val withValue: ContactEntity.(String?) -> ContactEntity,
) {
    PHOTO({ it.photoUrl.takeIf { _ -> it.hasPhoto } }, { copy(photoUrl = it, hasPhoto = it != null) }),
    DISPLAY_NAME({ it.displayName }, { copy(displayName = it.orEmpty()) }),
    FIRST_NAME({ it.firstName }, { copy(firstName = it) }),
    LAST_NAME({ it.lastName }, { copy(lastName = it) }),
    MIDDLE_NAME({ it.middleName }, { copy(middleName = it) }),
    PREFIX({ it.prefix }, { copy(prefix = it) }),
    SUFFIX({ it.suffix }, { copy(suffix = it) }),
    NICKNAME({ it.nickname }, { copy(nickname = it) }),
    COMPANY({ it.company }, { copy(company = it) }),
    JOB_TITLE({ it.jobTitle }, { copy(jobTitle = it) }),
    BIRTHDAY({ it.birthday }, { copy(birthday = it) }),
    NOTES({ it.notes }, { copy(notes = it) }),
}

/** A field holding any number of entries. */
enum class DiffList { PHONES, EMAILS, ADDRESSES, SOCIAL_PROFILES, WEBSITES, RELATIONSHIPS, GROUPS }

data class FieldDifference(val field: DiffField, val device: String?, val server: String?)

/** A list entry that only [side] has. [key] is what makes two entries the same one. */
data class EntryDifference(
    val list: DiffList,
    val side: ConflictSide,
    val key: Any,
    val text: String,
    val type: String? = null,
)

/**
 * The differences between this device's copy of a contact and the server's. There's no record of
 * the version both started from, so every difference is left to the user.
 */
class ContactComparison(
    private val device: ContactEntity,
    private val server: ContactEntity,
) {
    val fields: List<FieldDifference> = DiffField.entries.mapNotNull { field ->
        val mine = field.valueOf(device)?.ifBlank { null }
        val theirs = field.valueOf(server)?.ifBlank { null }
        if (mine?.trim() == theirs?.trim()) null else FieldDifference(field, mine, theirs)
    }

    val entries: List<EntryDifference> = DiffList.entries.flatMap { list ->
        val mine = entriesOf(device, list)
        val theirs = entriesOf(server, list)
        val myKeys = mine.map { it.key }.toSet()
        val theirKeys = theirs.map { it.key }.toSet()
        mine.filter { it.key !in theirKeys }.map { it.toDifference(list, ConflictSide.DEVICE) } +
                theirs.filter { it.key !in myKeys }.map { it.toDifference(list, ConflictSide.SERVER) }
    }

    /**
     * This device's copy with the server's value for each of [serverFields], and with only the
     * [kept] entries out of those the two copies don't share.
     */
    fun resolve(serverFields: Set<DiffField>, kept: Set<EntryDifference>): ContactEntity {
        val base = serverFields.fold(device) { contact, field ->
            field.withValue(contact, field.valueOf(server))
        }

        fun <T> pick(list: DiffList, items: (ContactEntity) -> List<T>?, key: (T) -> Any): List<T> {
            val mine = items(device).orEmpty()
            val theirs = items(server).orEmpty()
            val myKeys = mine.map(key).toSet()
            val theirKeys = theirs.map(key).toSet()
            val keptKeys = kept.filter { it.list == list }.map { it.key }.toSet()
            return mine.filter { key(it) in theirKeys || key(it) in keptKeys } +
                    theirs.filter { key(it) !in myKeys && key(it) in keptKeys }
        }

        val categories = pick(DiffList.GROUPS, { it.categories }, ::groupKey)
        return base.copy(
            phones = pick(DiffList.PHONES, { it.phones }, ::phoneKey),
            emails = pick(DiffList.EMAILS, { it.emails }, ::emailKey),
            structuredAddresses = pick(DiffList.ADDRESSES, { it.structuredAddresses }, ::addressKey),
            socialProfiles = pick(DiffList.SOCIAL_PROFILES, { it.socialProfiles }, ::socialKey),
            websites = pick(DiffList.WEBSITES, { it.websites }, ::websiteKey),
            relationships = pick(DiffList.RELATIONSHIPS, { it.relationships }, ::relationshipKey),
            categories = categories,
            isArchived = categories.any { it.equals("Archived", ignoreCase = true) },
        )
    }

    private class Entry(val key: Any, val text: String, val type: String?) {
        fun toDifference(list: DiffList, side: ConflictSide) =
            EntryDifference(list, side, key, text, type)
    }

    private fun entriesOf(contact: ContactEntity, list: DiffList): List<Entry> = when (list) {
        DiffList.PHONES -> contact.phones.orEmpty().map { Entry(phoneKey(it), it.value, it.type) }
        DiffList.EMAILS -> contact.emails.orEmpty().map { Entry(emailKey(it), it.value, it.type) }
        DiffList.ADDRESSES -> contact.structuredAddresses.orEmpty()
            .filterNot { it.isBlank() }
            .map { Entry(addressKey(it), it.itemDisplay(), it.type) }

        DiffList.SOCIAL_PROFILES -> contact.socialProfiles.orEmpty()
            .map { Entry(socialKey(it), it.value, it.type) }

        DiffList.WEBSITES -> contact.websites.orEmpty().map { Entry(websiteKey(it), it, null) }
        DiffList.RELATIONSHIPS -> contact.relationships.orEmpty()
            .map { Entry(relationshipKey(it), it.value, it.type) }

        DiffList.GROUPS -> contact.categories.orEmpty().map { Entry(groupKey(it), it, null) }
    }

    private fun phoneKey(phone: Phone): Any =
        phone.value.filter { it.isDigit() }.ifEmpty { phone.value.trim() } to
                (phone.type?.uppercase() ?: "CELL")

    private fun emailKey(email: Email): Any =
        email.value.trim().lowercase() to (email.type?.uppercase() ?: "HOME")

    private fun addressKey(address: StructuredAddress): Any =
        address.cleaned().let { it.copy(type = it.type?.uppercase() ?: "HOME") }

    private fun socialKey(profile: SocialProfile): Any =
        profile.value.trim().removePrefix("@").lowercase() to (profile.type?.uppercase() ?: "OTHER")

    private fun websiteKey(website: String): Any = website.trim().lowercase()

    private fun relationshipKey(relationship: Relationship): Any =
        Triple(relationship.type.lowercase(), relationship.value.trim(), relationship.isUid)

    private fun groupKey(group: String): Any = group.trim().lowercase()
}
