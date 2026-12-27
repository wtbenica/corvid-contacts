// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.data.merge

import dev.benica.corvidcontacts.data.local.ContactEntity
import dev.benica.corvidcontacts.data.repository.ContactsRepository.Companion.FAVORITE_CATEGORY

/** Which copy of a contact changed on both sides a value comes from. */
enum class ConflictSide { DEVICE, SERVER }

/** A field holding any number of entries. */
enum class DiffList { PHONES, EMAILS, ADDRESSES, SOCIAL_PROFILES, WEBSITES, RELATIONSHIPS, GROUPS }

private const val ARCHIVED_CATEGORY = "Archived"

/**
 * Combines this device's copy of a contact with the server's. With [base], the copy both started
 * from, a value only one side changed is taken from that side. Lists keep every entry.
 */
class ContactComparison(
    device: ContactEntity,
    server: ContactEntity,
    base: ContactEntity?,
) {
    /** Single values that both sides changed, or that differ with no [base] to compare against. */
    val clashes: List<ContactMergeConflict>

    /** Where each entry of [preview]'s lists came from, in order; `null` if both copies have it. */
    val sources: Map<DiffList, List<ConflictSide?>>

    /** The combined contact, holding this device's value wherever there's a clash. */
    val preview: ContactEntity

    val needsReview: Boolean
        get() = clashes.isNotEmpty() || sources.values.any { list -> list.any { it != null } }

    init {
        val found = mutableListOf<ContactMergeConflict>()
        val values = ConflictField.entries.fold(device) { contact, field ->
            val mine = device.valueOf(field)
            val theirs = server.valueOf(field)
            val original = base?.valueOf(field)
            when {
                comparable(field, mine) == comparable(field, theirs) -> contact
                // Only whether there was a photo is known about the original, not which one.
                field == ConflictField.PHOTO_URL && base != null && !base.hasPhoto && mine == null ->
                    contact.with(field, theirs)

                field == ConflictField.PHOTO_URL && base != null && !base.hasPhoto && theirs == null -> contact
                field != ConflictField.PHOTO_URL && base != null &&
                        comparable(field, mine) == comparable(field, original) -> contact.with(field, theirs)

                field != ConflictField.PHOTO_URL && base != null &&
                        comparable(field, theirs) == comparable(field, original) -> contact

                else -> {
                    found += ContactMergeConflict(field, mine.orEmpty(), theirs.orEmpty())
                    contact
                }
            }
        }
        clashes = found

        val origins = mutableMapOf<DiffList, List<ConflictSide?>>()
        fun <T> combine(list: DiffList, mine: List<T>, theirs: List<T>, key: (T) -> Any): List<T> {
            val myKeys = mine.map(key).toSet()
            val theirKeys = theirs.map(key).toSet()
            val extra = theirs.filter { key(it) !in myKeys }
            origins[list] = mine.map { if (key(it) in theirKeys) null else ConflictSide.DEVICE } +
                    extra.map { ConflictSide.SERVER }
            return mine + extra
        }

        fun flag(isSet: (ContactEntity) -> Boolean): Boolean =
            if (base != null && isSet(device) == isSet(base)) isSet(server) else isSet(device)

        val isFavorite = flag { contact ->
            contact.categories.orEmpty().any { it.equals(FAVORITE_CATEGORY, ignoreCase = true) }
        }
        val isArchived = flag { it.isArchived }
        val groups = combine(
            DiffList.GROUPS,
            device.groups(),
            server.groups(),
        ) { it.trim().lowercase() }

        preview = values.copy(
            phones = combine(DiffList.PHONES, device.phones.orEmpty(), server.phones.orEmpty()) { phone ->
                phone.value.filter { it.isDigit() }.ifEmpty { phone.value.trim() } to
                        (phone.type?.uppercase() ?: "CELL")
            },
            emails = combine(DiffList.EMAILS, device.emails.orEmpty(), server.emails.orEmpty()) {
                it.value.trim().lowercase() to (it.type?.uppercase() ?: "HOME")
            },
            structuredAddresses = combine(
                DiffList.ADDRESSES,
                device.structuredAddresses.orEmpty().filterNot { it.isBlank() },
                server.structuredAddresses.orEmpty().filterNot { it.isBlank() },
            ) { address -> address.cleaned().let { it.copy(type = it.type?.uppercase() ?: "HOME") } },
            socialProfiles = combine(
                DiffList.SOCIAL_PROFILES,
                device.socialProfiles.orEmpty(),
                server.socialProfiles.orEmpty(),
            ) {
                it.value.trim().removePrefix("@").lowercase() to (it.type?.uppercase() ?: "OTHER")
            },
            websites = combine(DiffList.WEBSITES, device.websites.orEmpty(), server.websites.orEmpty()) {
                it.trim().lowercase()
            },
            relationships = combine(
                DiffList.RELATIONSHIPS,
                device.relationships.orEmpty(),
                server.relationships.orEmpty(),
            ) { Triple(it.type.lowercase(), it.value.trim(), it.isUid) },
            categories = groups +
                    listOfNotNull(
                        FAVORITE_CATEGORY.takeIf { isFavorite },
                        ARCHIVED_CATEGORY.takeIf { isArchived },
                    ),
            isArchived = isArchived,
        )
        sources = origins
    }

    private fun ContactEntity.groups(): List<String> = categories.orEmpty().filterNot {
        it.equals(ARCHIVED_CATEGORY, ignoreCase = true) || it.equals(FAVORITE_CATEGORY, ignoreCase = true)
    }

    /** A photo's URL carries a timestamp that changes on every save. */
    private fun comparable(field: ConflictField, value: String?): String? =
        if (field == ConflictField.PHOTO_URL) value?.substringBefore("?") else value?.trim()

    private fun ContactEntity.valueOf(field: ConflictField): String? = when (field) {
        ConflictField.DISPLAY_NAME -> displayName
        ConflictField.FIRST_NAME -> firstName
        ConflictField.LAST_NAME -> lastName
        ConflictField.MIDDLE_NAME -> middleName
        ConflictField.PREFIX -> prefix
        ConflictField.SUFFIX -> suffix
        ConflictField.COMPANY -> company
        ConflictField.JOB_TITLE -> jobTitle
        ConflictField.BIRTHDAY -> birthday
        ConflictField.NICKNAME -> nickname
        ConflictField.PHOTO_URL -> photoUrl.takeIf { hasPhoto }
        ConflictField.NOTES -> notes
    }?.ifBlank { null }

    private fun ContactEntity.with(field: ConflictField, value: String?): ContactEntity = when (field) {
        ConflictField.DISPLAY_NAME -> copy(displayName = value.orEmpty())
        ConflictField.FIRST_NAME -> copy(firstName = value)
        ConflictField.LAST_NAME -> copy(lastName = value)
        ConflictField.MIDDLE_NAME -> copy(middleName = value)
        ConflictField.PREFIX -> copy(prefix = value)
        ConflictField.SUFFIX -> copy(suffix = value)
        ConflictField.COMPANY -> copy(company = value)
        ConflictField.JOB_TITLE -> copy(jobTitle = value)
        ConflictField.BIRTHDAY -> copy(birthday = value)
        ConflictField.NICKNAME -> copy(nickname = value)
        ConflictField.PHOTO_URL -> copy(photoUrl = value, hasPhoto = value != null)
        ConflictField.NOTES -> copy(notes = value)
    }
}
