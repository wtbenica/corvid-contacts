// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.data.repository

import dev.benica.corvidcontacts.data.merge.ContactComparison
import dev.benica.corvidcontacts.data.local.ContactBaseEntity
import dev.benica.corvidcontacts.data.local.PendingDeleteEntity
import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.toColorInt
import dev.benica.corvidcontacts.R
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import dev.benica.corvidcontacts.data.local.AddressBookDao
import dev.benica.corvidcontacts.data.local.AddressBookEntity
import dev.benica.corvidcontacts.data.local.ContactConflictDao
import dev.benica.corvidcontacts.data.local.ContactConflictEntity
import dev.benica.corvidcontacts.data.local.ContactDao
import dev.benica.corvidcontacts.data.local.ContactEntity
import dev.benica.corvidcontacts.data.local.ContactId
import dev.benica.corvidcontacts.data.local.ContactWithAddressBook
import dev.benica.corvidcontacts.data.model.NextcloudCredentials
import dev.benica.corvidcontacts.data.model.SystemContactsLevel
import dev.benica.corvidcontacts.data.remote.DavAddressBook
import dev.benica.corvidcontacts.data.remote.DavParser
import dev.benica.corvidcontacts.data.remote.NextcloudApiProvider
import dev.benica.corvidcontacts.data.remote.NextcloudService
import dev.benica.corvidcontacts.extensions.farthestHue
import dev.benica.corvidcontacts.extensions.oklch
import dev.benica.corvidcontacts.extensions.toOklch
import dev.benica.corvidcontacts.ui.contacts.PhoneFormatter
import dev.benica.corvidcontacts.ui.contacts.common_ui.HueSliderDefaults
import dev.benica.corvidcontacts.widgets.SingleContactWidget
import ezvcard.Ezvcard
import ezvcard.VCardVersion
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import java.io.IOException
import java.util.UUID

/**
 * Stats for a sync session.
 * @property photoCount URL photos converted to embedded data.
 * @property phoneCount Phone numbers reformatted.
 */
data class SyncRepairStats(
    val photoCount: Int = 0,
    val phoneCount: Int = 0,
) {
    val total: Int get() = photoCount + phoneCount
}

/**
 * Result of [ContactsRepository.saveContact].
 */
sealed class SaveOutcome {
    /** Saved to the server (or to local storage, for a local-only contact). */
    object Saved : SaveOutcome()

    /** The server couldn't be reached, so the edit was saved locally and will be pushed up on the next sync. */
    object QueuedOffline : SaveOutcome()

    /** The server's copy had changed since this edit was based on, so it wasn't pushed. Saved locally
     *  for the user to resolve - see [ContactsRepository.conflicts]. */
    object Conflict : SaveOutcome()
}

/**
 * A locally-edited contact whose push to the server was rejected because the server's copy had
 * moved on in the meantime.
 *
 * @property local This device's edited copy.
 * @property serverSnapshot The server's current copy, or `null` if the contact was deleted there.
 * @property detectedAt When the conflict was found, in epoch millis.
 * @property base The copy both sides started from.
 */
data class ContactConflict(
    val local: ContactEntity,
    val serverSnapshot: ContactEntity?,
    val detectedAt: Long,
    val base: ContactEntity? = null,
)

/**
 * Result of [ContactsRepository.importVCardText].
 */
data class ImportResult(
    val imported: Int,
    val failed: Int,
)

/**
 * Result of [ContactsRepository.uploadLocalAddressBook].
 */
data class AddressBookUploadResult(
    val uploadedCount: Int,
    val failedCount: Int,
    val fullyCompleted: Boolean,
)

/**
 * Central repository for contact data, handling sync and local storage.
 *
 * @property context Application context.
 * @property contactDao DAO for contacts.
 * @property addressBookDao DAO for address books.
 * @property authRepository Repository for authentication.
 * @property settingsRepository Repository for settings.
 * @property photoManager Manager for contact photos.
 * @property vCardMapper Mapper for VCard conversions.
 */
class ContactsRepository(
    private val context: Context,
    private val contactDao: ContactDao,
    private val addressBookDao: AddressBookDao,
    private val authRepository: AuthRepository,
    private val settingsRepository: SettingsRepository,
    private val photoManager: PhotoManager = PhotoManager(context),
    private val vCardMapper: VCardMapper = VCardMapper(photoManager),
    private val contactConflictDao: ContactConflictDao,
) {
    private val conflictMoshi = Moshi
        .Builder()
        .add(KotlinJsonAdapterFactory())
        .build()
    private val contactEntityAdapter = conflictMoshi.adapter(ContactEntity::class.java)

    val allContacts: Flow<List<ContactWithAddressBook>> = contactDao.getAllVisibleContacts()

    /** Local edits whose push to the server was rejected because its copy had moved on - see [ContactConflict]. */
    val conflicts: Flow<List<ContactConflict>> =
        contactConflictDao.getAll().map { rows ->
            rows.mapNotNull { row ->
                val local = contactDao.getContactById(row.contactId)?.contact ?: return@mapNotNull null
                ContactConflict(
                    local = local,
                    serverSnapshot = row.serverSnapshotJson?.let { contactEntityAdapter.fromJson(it) },
                    detectedAt = row.detectedAt,
                    base = baseOf(row.contactId),
                )
            }
        }

    /** Contacts whose queued delete was dropped because the server's copy had changed. */
    val refusedDeletes: Flow<List<PendingDeleteEntity>> = contactConflictDao.observeRefusedDeletes()

    /** Whether any edit or delete made here has still to reach the server. */
    val hasUnsentChanges: Flow<Boolean> = contactConflictDao.observeHasUnsentChanges()

    val archivedContacts: Flow<List<ContactWithAddressBook>> = contactDao.getArchivedContacts()

    /**
     * Every contact there is, including archived ones and those in hidden books. For changes that
     * must reach all of them (renaming a group, repointing links after a merge), unlike
     * [allContacts], which is only what the list shows.
     */
    suspend fun getAllContacts(): List<ContactWithAddressBook> = contactDao.getAllContactsSync()

    val userManageableAddressBooks: Flow<List<AddressBookEntity>> =
        addressBookDao.getUserManageableAddressBooks()

    /** Delegates photo copying to [PhotoManager]. */
    suspend fun copyContactPhoto(
        fromContactId: String,
        toContactId: String,
    ): String? =
        photoManager.copyContactPhoto(
            fromContactId,
            toContactId
        )

    private fun normalizeHref(href: String?): String? {
        if (href == null) return null
        return if (href.startsWith("/") || href.startsWith("http")) href else "/$href"
    }

    private fun assignInitialColors(
        addressBookDATs: List<DavAddressBook>,
        existingBooks: List<AddressBookEntity> = emptyList(),
        additionalUsedColors: List<Int> = emptyList(),
    ): List<AddressBookEntity> {
        val newEntities = addressBookDATs.filter { book ->
            existingBooks.none { it.href == book.href }
        }

        val matchedBooks: List<AddressBookEntity> = addressBookDATs.mapNotNull { book ->
            val existing = existingBooks.find { it.href == book.href }
            val serverColor = try {
                book.color?.toColorInt()
            } catch (_: Exception) {
                null
            }
            val resolvedColor = serverColor ?: existing?.colorInt

            resolvedColor?.let {
                AddressBookEntity(
                    href = book.href,
                    displayName = book.displayName,
                    isVisible = existing?.isVisible ?: true,
                    colorInt = it,
                    sortOrder = existing?.sortOrder ?: 0
                )
            }
        }

        val usedHues: MutableList<Float> = (matchedBooks.map { it.colorInt } + additionalUsedColors)
            .map { Color(it).toOklch().h }
            .toMutableList()

        val newBooks: List<AddressBookEntity> = newEntities
            .sortedBy { it.href }
            .map { entity ->
                val hue = farthestHue(usedHues)
                usedHues.add(hue)
                val color = oklch(
                    HueSliderDefaults.LIGHTNESS,
                    HueSliderDefaults.CHROMA,
                    hue
                ).toArgb()

                AddressBookEntity(
                    href = entity.href,
                    displayName = entity.displayName,
                    isVisible = true,
                    colorInt = color,
                    sortOrder = 0
                )
            }

        return matchedBooks + newBooks
    }

    /**
     * Syncs contacts with the remote server.
     */
    suspend fun syncContacts(): Result<SyncRepairStats> = syncMutex.withLock {
        val credentials = authRepository.credentials.first() ?: run {
            Log.e(
                TAG,
                "Sync failed: Not logged in"
            )
            return Result.failure(Exception("Not logged in"))
        }
        val includeCountryCode = settingsRepository.alwaysAddCountryCode.first()
        val autoLoadRemotePhotos = settingsRepository.autoLoadRemotePhotos.first()

        return try {
            val service = NextcloudApiProvider.createService(
                credentials,
                authRepository
            )
            // Before anything is sent, so edits in a book that's gone are moved out rather than pushed.
            val addressBookEntities = syncAddressBookList(
                service,
                credentials
            )
            val unsentEdits = pushPendingContacts(
                service,
                credentials
            )
            // After the edits, so a merged-away contact isn't deleted before its survivor is sent.
            pushPendingDeletes(service, credentials)
            // Contacts the pull below must leave as they are here.
            val unpushedIds = unsentEdits + contactConflictDao.getPendingDeletes().map { it.contactId }

            val allEntitiesMap = mutableMapOf<String, ContactEntity>()
            var photoRepairCount = 0
            var phoneRepairCount = 0
            val unloadedBooks = mutableSetOf<String?>()

            for ((href, displayName, isVisible) in addressBookEntities) {
                try {
                    val bookPath = href
                        .removePrefix(credentials.serverUrl)
                        .removePrefix("/")
                    val reportResponse = service.report(
                        bookPath,
                        body = createReportBody()
                    )

                    if (reportResponse.isSuccessful) {
                        val rawXml = reportResponse
                            .body()
                            ?.string() ?: throw IOException("Empty response")
                        DavParser
                            .parseContacts(rawXml)
                            .forEach { davContact ->
                                try {
                                    Ezvcard
                                        .parse(davContact.vcardData)
                                        .all()
                                        .forEach { vcard ->
                                            // This device's edit hasn't reached the server yet, so
                                            // don't let the pull overwrite it or its photo.
                                            if (vcard.uid?.value?.removePrefix("urn:uuid:") in unpushedIds) return@forEach

                                            val entity = vCardMapper.mapVCardToEntity(
                                                vcard,
                                                normalizeHref(href)!!,
                                                normalizeHref(davContact.href)!!,
                                                davContact.etag,
                                            )

                                            var finalEntity = downloadPhotoIfNeeded(
                                                entity,
                                                autoLoadRemotePhotos
                                            )

                                            val isReadOnly = isReadOnlyAddressBook(
                                                href,
                                                displayName
                                            )

                                            val phonesToFormat = finalEntity.phones ?: emptyList()
                                            val formattedPhones = phonesToFormat.map {
                                                it.copy(
                                                    value = PhoneFormatter.format(
                                                        it.value,
                                                        includeCountryCode,
                                                        context,
                                                        it.region
                                                    )
                                                )
                                            }
                                            if (phonesToFormat != formattedPhones) {
                                                if (!isReadOnly) phoneRepairCount++
                                                finalEntity =
                                                    finalEntity.copy(phones = formattedPhones)
                                            }

                                            if (finalEntity.photoUrl != entity.photoUrl || finalEntity.phones != entity.phones) {
                                                if (!isReadOnly) {
                                                    if (finalEntity.photoUrl != entity.photoUrl) photoRepairCount++
                                                    uploadContact(
                                                        finalEntity,
                                                        credentials
                                                    )?.let { finalEntity = finalEntity.copy(etag = it) }
                                                }
                                            }

                                            val existingInCurrentSync =
                                                allEntitiesMap[finalEntity.id]
                                            if (existingInCurrentSync != null) {
                                                val existingBook =
                                                    addressBookEntities.find { it.href == existingInCurrentSync.addressBookHref }
                                                if (existingBook?.isVisible == true && !isVisible) return@forEach
                                            }
                                            allEntitiesMap[finalEntity.id] = finalEntity
                                        }
                                } catch (e: Exception) {
                                    Log.e(
                                        TAG,
                                        "Error parsing contact ${davContact.href}: ${e.message}"
                                    )
                                }
                            }
                    } else {
                        unloadedBooks += normalizeHref(href)
                    }
                } catch (e: Exception) {
                    unloadedBooks += normalizeHref(href)
                    Log.e(
                        TAG,
                        "Error syncing address book $displayName: ${e.message}"
                    )
                }
            }

            updateLocalDatabase(allEntitiesMap.values.toList(), unpushedIds, unloadedBooks)
            SingleContactWidget.updateAll(context)

            Result.success(
                SyncRepairStats(
                    photoRepairCount,
                    phoneRepairCount
                )
            )
        } catch (e: Exception) {
            Log.e(
                TAG,
                "CRITICAL SYNC ERROR: ${e.message}",
                e
            )
            Result.failure(e)
        }
    }

    /** @return the uploaded copy's ETag, if the server gave one. */
    private suspend fun uploadContact(
        contact: ContactEntity,
        credentials: NextcloudCredentials,
    ): String? {
        try {
            val service = NextcloudApiProvider.createService(
                credentials,
                authRepository
            )
            val vcard = vCardMapper.mapEntityToVCard(contact)
            val vcardString = Ezvcard
                .write(vcard)
                .version(VCardVersion.V4_0)
                .go()

            val fullPath = contact.contactHref
                ?.removePrefix(credentials.serverUrl)
                ?.removePrefix("/")
                ?: "remote.php/dav/addressbooks/users/${credentials.username}/contacts/${contact.id}.vcf"

            val response = service.putContactByPath(
                fullPath,
                vcardString.toRequestBody("text/vcard".toMediaType())
            )
            if (response.isSuccessful) {
                return uploadedEtag(service, fullPath, response)
            } else {
                Log.e(
                    TAG,
                    "Failed to upload repaired contact ${contact.id}: ${response.code()}"
                )
            }
        } catch (e: Exception) {
            Log.e(
                TAG,
                "Failed to upload repaired contact ${contact.id}: ${e.message}"
            )
        }
        return null
    }

    @SuppressLint("UseKtx")
    private suspend fun syncAddressBookList(
        service: NextcloudService,
        credentials: NextcloudCredentials,
    ): List<AddressBookEntity> {
        val listBooksPath = discoverAddressBookHomeSetPath(
            service,
            credentials
        )
        val listBooksXml = service
            .propfind(
                listBooksPath,
                depth = 1,
                body = createPropfindBody(
                    listOf(
                        "d:displayname",
                        "d:resourcetype",
                        "ical:addressbook-color"
                    ),
                    "DAV:",
                    "http://apple.com/ns/ical/"
                )
            )
            .body()
            ?.string() ?: throw Exception("Failed Step 3")

        val addressBooks = DavParser
            .parseAddressBooks(listBooksXml)
            .filter {
                !isIgnoredAddressBook(
                    it.href,
                    it.displayName
                )
            }

        val existingBooks = addressBookDao
            .getAllAddressBooks()
            .first()

        val serverHrefs = addressBooks
            .map { it.href }
            .toSet()
        val booksToDelete = existingBooks.filter { !serverHrefs.contains(it.href) && !it.isLocal }
        if (booksToDelete.isNotEmpty()) {
            keepUnsentContacts(booksToDelete)
            booksToDelete.forEach { book -> contactDao.deleteContactsByAddressBook(book.href) }
            addressBookDao.deleteAddressBooks(booksToDelete)
        }

        val localBookColors = existingBooks
            .filter { it.isLocal }
            .map { it.colorInt }
        val addressBookEntities = assignInitialColors(
            addressBooks,
            existingBooks,
            localBookColors
        )
        addressBookDao.insertAddressBooks(addressBookEntities)
        return addressBookEntities
    }

    private suspend fun discoverAddressBookHomeSetPath(
        service: NextcloudService,
        credentials: NextcloudCredentials,
    ): String {
        val principalXml = service
            .getPrincipal(body = createPropfindBody("current-user-principal"))
            .body()
            ?.string() ?: throw Exception("Failed Step 1")
        val principalHref =
            DavParser.parsePrincipal(principalXml)?.href ?: throw Exception("No Principal Href")

        val homeSetPath = principalHref
            .removePrefix(credentials.serverUrl)
            .removePrefix("/")
        val homeSetXml = service
            .propfind(
                homeSetPath,
                body = createPropfindBody(
                    "card:addressbook-home-set",
                    "DAV:",
                    "urn:ietf:params:xml:ns:carddav"
                )
            )
            .body()
            ?.string() ?: throw Exception("Failed Step 2")
        val homeSetHref = DavParser.parsePrincipal(homeSetXml)?.addressbookHomeSetHref
            ?: throw Exception("No Home Set")

        return homeSetHref
            .removePrefix(credentials.serverUrl)
            .removePrefix("/")
    }

    private fun createPropfindBody(
        prop: String,
        vararg namespaces: String,
    ): RequestBody {
        val tag = if (prop.contains(":")) prop else "d:$prop"
        return createPropfindBody(
            listOf(tag),
            *namespaces
        )
    }

    private fun createPropfindBody(
        props: List<String>,
        vararg namespaces: String,
    ): RequestBody {
        val nsString = namespaces
            .distinct()
            .joinToString(" ") { ns ->
                when (ns) {
                    "DAV:" -> "xmlns:d=\"DAV:\""
                    "urn:ietf:params:xml:ns:carddav" -> "xmlns:card=\"urn:ietf:params:xml:ns:carddav\""
                    "http://apple.com/ns/ical/" -> "xmlns:ical=\"http://apple.com/ns/ical/\""
                    else -> ""
                }
            }
            .ifBlank { "xmlns:d=\"DAV:\"" }

        val propsString = props.joinToString("\n") { "<$it />" }
        val body = """
            <?xml version="1.0" encoding="UTF-8" ?>
            <d:propfind $nsString>
                <d:prop>
                    ${
            propsString
                .prependIndent("        ")
                .trimStart()
        }
                </d:prop>
            </d:propfind>
        """
            .trimIndent()
            .trim()
        return body.toRequestBody("application/xml".toMediaType())
    }

    private fun createReportBody() = """
        <?xml version="1.0" encoding="UTF-8"?>
        <card:addressbook-query xmlns:d="DAV:" xmlns:card="urn:ietf:params:xml:ns:carddav">
            <d:prop>
                <d:getetag />
                <card:address-data />
            </d:prop>
        </card:addressbook-query>
    """
        .trimIndent()
        .trim()
        .toRequestBody("application/xml".toMediaType())

    private fun createMkcolAddressBookBody(displayName: String): RequestBody = """
        <?xml version="1.0" encoding="UTF-8"?>
        <mkcol xmlns="DAV:" xmlns:card="urn:ietf:params:xml:ns:carddav">
            <set>
                <prop>
                    <resourcetype>
                        <collection/>
                        <card:addressbook/>
                    </resourcetype>
                    <displayname>${escapeXml(displayName)}</displayname>
                </prop>
            </set>
        </mkcol>
    """
        .trimIndent()
        .trim()
        .toRequestBody("application/xml".toMediaType())

    private fun createProppatchDisplayNameBody(displayName: String): RequestBody = """
        <?xml version="1.0" encoding="UTF-8"?>
        <propertyupdate xmlns="DAV:">
            <set>
                <prop>
                    <displayname>${escapeXml(displayName)}</displayname>
                </prop>
            </set>
        </propertyupdate>
    """
        .trimIndent()
        .trim()
        .toRequestBody("application/xml".toMediaType())

    private fun escapeXml(value: String): String = value
        .replace(
            "&",
            "&amp;"
        )
        .replace(
            "<",
            "&lt;"
        )
        .replace(
            ">",
            "&gt;"
        )

    private fun slugifyAddressBookName(name: String): String = name
        .lowercase()
        .replace(
            Regex("[^a-z0-9]+"),
            "-"
        )
        .trim('-')

    private suspend fun updateLocalDatabase(
        allEntities: List<ContactEntity>,
        preserveIds: Set<String> = emptySet(),
        unloadedBooks: Set<String?> = emptySet(),
    ) {
        val serverIds = allEntities
            .map { it.id }
            .toSet() + preserveIds
        val localContacts = contactDao.getAllContactsSync()
        val toDelete = localContacts.filter {
            !serverIds.contains(it.contact.id) &&
                    normalizeHref(it.contact.addressBookHref) !in unloadedBooks &&
                    it.contact.addressBookHref?.let { href -> isLocalAddressBook(href) } != true
        }

        contactDao.insertContacts(allEntities)
        toDelete.forEach { contactDao.deleteContact(it.contact) }
    }

    /** Logs out the user and clears session state. */
    suspend fun logout() {
        authRepository.clearCredentials()
        contactDao.clearAllExceptLocal()
        addressBookDao.clearAllExceptLocal()
        contactConflictDao.clearConflicts()
        contactConflictDao.clearBases()
        contactConflictDao.clearPendingDeletes()
        settingsRepository.apply {
            saveSelfContactId(null)
            saveLastOnboardedAccountKey(null)
            saveLocalOnlyMode(false)
            saveLocalOnboardingCompleted(false)
        }
    }

    /** Deletes all app data (contacts and address books) and resets session-specific state. */
    suspend fun deleteAllLocalData() {
        contactDao.clearAll()
        addressBookDao.clearAll()
        photoManager.deleteAllPhotos()
        contactConflictDao.clearConflicts()
        contactConflictDao.clearBases()
        contactConflictDao.clearPendingDeletes()
        settingsRepository.apply {
            saveSelfContactId(null)
            saveLocalOnlyMode(false)
            saveLocalOnboardingCompleted(false)
            saveLastOnboardedAccountKey(null)
            clearResolvedLocalBookHrefs()
            saveGroupOrder(emptyList())
        }
    }

    /** Fills in a default address book when [contact] doesn't have one, and applies the same
     *  phone-formatting and photo cache-busting whether the save ends up local or remote. */
    private suspend fun prepareContactForSave(
        contact: ContactEntity,
        includeCountryCode: Boolean,
    ): ContactEntity {
        var updated = contact
        if (updated.addressBookHref == null) {
            val availableBooks = addressBookDao
                .getAllAddressBooks()
                .first()
            val targetBook = availableBooks.find { it.isVisible } ?: availableBooks.firstOrNull()
            if (targetBook != null) {
                updated = updated.copy(addressBookHref = targetBook.href)
            }
        }

        val phones = updated.phones ?: emptyList()
        val formattedPhones = phones.map {
            it.copy(
                value = PhoneFormatter.format(
                    it.value,
                    includeCountryCode,
                    context,
                    it.region
                )
            )
        }
        updated = updated.copy(phones = formattedPhones)

        if (updated.photoUrl?.startsWith("file://") == true) {
            val clean = updated.photoUrl.substringBefore("?")
            updated = updated.copy(photoUrl = "$clean?t=${System.currentTimeMillis()}")
        }

        return updated
    }

    /** The WebDAV path [contact] lives (or will be created) at, relative to the server root. */
    private fun resolveContactPath(
        contact: ContactEntity,
        credentials: NextcloudCredentials,
    ): String = contact.contactHref
        ?.removePrefix(credentials.serverUrl)
        ?.removePrefix("/")
        ?: if (contact.addressBookHref != null) {
            val base = contact.addressBookHref
                .removePrefix(credentials.serverUrl)
                .removePrefix("/")
            if (base.endsWith("/")) "$base${contact.id}.vcf" else "$base/${contact.id}.vcf"
        } else {
            "remote.php/dav/addressbooks/users/${credentials.username}/contacts/${contact.id}.vcf"
        }

    private fun buildVCardString(contact: ContactEntity): String {
        val vcard = vCardMapper.mapEntityToVCard(contact)
        return Ezvcard
            .write(vcard)
            .version(VCardVersion.V4_0)
            .go()
    }

    /**
     * The server's current copy of the contact at [path], to show as the other side of a conflict,
     * or null if it has been deleted there.
     *
     * @throws IOException if the server's copy couldn't be fetched.
     */
    private suspend fun fetchServerSnapshot(
        service: NextcloudService,
        path: String,
        local: ContactEntity,
    ): ContactEntity? {
        val response = service.getContactByPath(path)
        if (response.code() == 404) return null
        val vcard = response.body()?.string()?.let { Ezvcard.parse(it).first() }
        if (vcard == null) throw IOException("Couldn't fetch the server's copy: ${response.code()}")
        val snapshot = vCardMapper.mapVCardToEntity(
            vcard,
            normalizeHref(local.addressBookHref) ?: "",
            normalizeHref(path)!!,
            response.headers()["ETag"],
            photoFileId = serverPhotoId(local.id),
        )

        // An unchanged photo shouldn't be offered as a choice.
        val localPhoto = photoManager.getPhotoFile(local.id)
        val serverPhoto = photoManager.getPhotoFile(serverPhotoId(local.id))
        val samePhoto = local.hasPhoto && snapshot.photoUrl?.contains(serverPhoto.name) == true &&
                localPhoto.exists() && localPhoto.readBytes().contentEquals(serverPhoto.readBytes())
        val includeCountryCode = settingsRepository.alwaysAddCountryCode.first()
        return snapshot.copy(
            photoUrl = if (samePhoto) local.photoUrl else snapshot.photoUrl,
            phones = snapshot.phones?.map {
                it.copy(value = PhoneFormatter.format(it.value, includeCountryCode, context, it.region))
            },
        )
    }

    /**
     * The uploaded copy's ETag. The server can leave it off its reply, and it's then fetched, so that
     * the next change doesn't look like it clashes with someone else's.
     */
    private suspend fun uploadedEtag(
        service: NextcloudService,
        path: String,
        response: retrofit2.Response<Unit>,
    ): String? = response.headers()["ETag"] ?: try {
        service.getContactByPath(path).headers()["ETag"]
    } catch (e: IOException) {
        null
    }

    /**
     * Deals with the server having changed since [local]'s edit was based on it. If the two sets of
     * changes don't clash, they're combined and sent; otherwise the conflict is left for the user.
     */
    private suspend fun handleConflict(
        service: NextcloudService,
        path: String,
        local: ContactEntity,
    ): SaveOutcome {
        val snapshot = fetchServerSnapshot(service, path, local)
        if (snapshot != null) {
            val comparison = ContactComparison(local, snapshot, baseOf(local.id))
            if (!comparison.needsReview) {
                val combined = adoptServerPhoto(comparison.preview)
                val response = service.putContactByPath(
                    path,
                    buildVCardString(combined).toRequestBody("text/vcard".toMediaType()),
                    snapshot.etag
                )
                if (response.isSuccessful) {
                    contactDao.insertContacts(
                        listOf(
                            combined.copy(
                                contactHref = normalizeHref(path),
                                etag = uploadedEtag(service, path, response) ?: snapshot.etag,
                                pendingSync = false
                            )
                        )
                    )
                    forgetSyncState(local.id)
                    return SaveOutcome.Saved
                }
            }
        }
        recordConflict(local.id, snapshot)
        return SaveOutcome.Conflict
    }

    /** Makes the server's photo the contact's own, if [contact] points at the fetched copy. */
    private suspend fun adoptServerPhoto(contact: ContactEntity): ContactEntity {
        val serverPhoto = photoManager.getPhotoFile(serverPhotoId(contact.id)).name
        if (contact.photoUrl?.contains(serverPhoto) != true) return contact
        return contact.copy(
            photoUrl = photoManager.copyContactPhoto(serverPhotoId(contact.id), contact.id)
        )
    }

    private suspend fun baseOf(contactId: String): ContactEntity? =
        contactConflictDao.getBase(contactId)?.let { contactEntityAdapter.fromJson(it.contactJson) }

    private suspend fun saveBase(contact: ContactEntity) =
        contactConflictDao.insertBase(
            ContactBaseEntity(contact.id, contactEntityAdapter.toJson(contact))
        )

    /** Records the stored copy as the original, unless it already holds an unsent edit. */
    private suspend fun keepBase(contactId: String) {
        val stored = contactDao.getContactById(contactId)?.contact
        if (stored != null && !stored.pendingSync) saveBase(stored)
    }

    private suspend fun forgetSyncState(contactId: String) {
        contactConflictDao.deleteByContactId(contactId)
        contactConflictDao.deleteBase(contactId)
    }

    private suspend fun recordConflict(
        contactId: String,
        serverSnapshot: ContactEntity?,
    ) {
        contactConflictDao.insertOrReplace(
            ContactConflictEntity(
                contactId = contactId,
                serverSnapshotJson = serverSnapshot?.let { contactEntityAdapter.toJson(it) },
                detectedAt = System.currentTimeMillis()
            )
        )
    }

    /**
     * Saves a contact locally or to the server.
     *
     * If the server can't be reached, the edit is kept locally (marked [ContactEntity.pendingSync])
     * and pushed up on the next successful [syncContacts] - see [SaveOutcome.QueuedOffline]. If the
     * server's copy has changed since this edit was based on, the edit is kept locally rather than
     * overwriting it, and surfaced via [conflicts] - see [SaveOutcome.Conflict].
     */
    suspend fun saveContact(contact: ContactEntity): Result<SaveOutcome> = syncMutex.withLock {
        val credentials = authRepository.credentials.first()
        val includeCountryCode = settingsRepository.alwaysAddCountryCode.first()
        val contactIsLocal = contact.addressBookHref?.let { isLocalAddressBook(it) } == true
        val prepared = prepareContactForSave(contact, includeCountryCode)

        if (credentials == null || contactIsLocal) {
            return try {
                contactDao.insertContacts(listOf(prepared.copy(pendingSync = false)))
                SingleContactWidget.updateAll(context)
                Result.success(SaveOutcome.Saved)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        val finalContact = prepared.copy(addressBookHref = normalizeHref(prepared.addressBookHref))

        return try {
            val service = NextcloudApiProvider.createService(
                credentials,
                authRepository
            )
            val fullPath = resolveContactPath(finalContact, credentials)
            // A contact saved back to where a queued delete points mustn't be deleted by it.
            normalizeHref(fullPath)?.let {
                contactConflictDao.removePendingDeleteAt(finalContact.id, it)
            }
            val vcardString = buildVCardString(finalContact)
            val ifMatch = finalContact.contactHref
                ?.takeIf { it.isNotBlank() }
                ?.let { finalContact.etag }

            val response = service.putContactByPath(
                fullPath,
                vcardString.toRequestBody("text/vcard".toMediaType()),
                ifMatch
            )

            when {
                response.isSuccessful -> {
                    val newEtag = uploadedEtag(service, fullPath, response)
                    contactDao.insertContacts(
                        listOf(
                            finalContact.copy(
                                contactHref = normalizeHref(fullPath),
                                etag = newEtag ?: finalContact.etag,
                                pendingSync = false
                            )
                        )
                    )
                    forgetSyncState(finalContact.id)
                    SingleContactWidget.updateAll(context)
                    Result.success(SaveOutcome.Saved)
                }

                response.code() == 412 -> {
                    keepBase(finalContact.id)
                    contactDao.insertContacts(listOf(finalContact.copy(pendingSync = true)))
                    val outcome = handleConflict(service, fullPath, finalContact)
                    SingleContactWidget.updateAll(context)
                    Result.success(outcome)
                }

                // A proxy in front of a server that's down or in maintenance.
                response.code() in 502..504 -> throw IOException("Server returned ${response.code()}")

                else -> Result.failure(Exception("Server returned ${response.code()}"))
            }
        } catch (e: IOException) {
            keepBase(finalContact.id)
            contactDao.insertContacts(listOf(finalContact.copy(pendingSync = true)))
            SingleContactWidget.updateAll(context)
            Result.success(SaveOutcome.QueuedOffline)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Pushes every locally-edited contact still waiting to reach the server (see
     * [ContactEntity.pendingSync]). Returns the IDs of those still waiting afterwards, whether
     * from a conflict or a failed push - the caller must keep them out of whatever it does with
     * the contacts it just pulled from the server, so the pull doesn't clobber the local edit.
     */
    private suspend fun pushPendingContacts(
        service: NextcloudService,
        credentials: NextcloudCredentials,
    ): Set<String> {
        for (contact in contactDao.getPendingSyncContacts()) {
            if (contact.addressBookHref?.let { isLocalAddressBook(it) } == true) continue

            var serverReached = false
            try {
                val fullPath = resolveContactPath(contact, credentials)
                val vcardString = buildVCardString(contact)
                val ifMatch = contact.contactHref
                    ?.takeIf { it.isNotBlank() }
                    ?.let { contact.etag }

                val response = service.putContactByPath(
                    fullPath,
                    vcardString.toRequestBody("text/vcard".toMediaType()),
                    ifMatch
                )
                if (response.code() in 502..504) throw IOException("Server returned ${response.code()}")
                serverReached = true

                when {
                    response.isSuccessful -> {
                        val newEtag = uploadedEtag(service, fullPath, response)
                        contactDao.insertContacts(
                            listOf(
                                contact.copy(
                                    contactHref = normalizeHref(fullPath),
                                    etag = newEtag ?: contact.etag,
                                    pendingSync = false
                                )
                            )
                        )
                        forgetSyncState(contact.id)
                    }

                    response.code() == 412 -> handleConflict(service, fullPath, contact)

                    contact.contactHref != null && response.code() == 404 -> {
                        // Deleted on the server while this device edited it offline.
                        recordConflict(contact.id, null)
                    }

                    response.code() in REJECTED_CODES -> rejectPendingEdit(contact)

                    else -> Log.e(
                        TAG,
                        "Failed to push pending contact ${contact.id}: ${response.code()}"
                    )
                }
            } catch (e: Exception) {
                // End the sync now instead of waiting out a timeout for every queued contact.
                if (e is IOException && !serverReached) throw e
                Log.e(TAG, "Failed to push pending contact ${contact.id}: ${e.message}")
            }
        }

        return contactDao.getPendingSyncContacts().map { it.id }.toSet()
    }

    /**
     * Gives up on an edit the server won't accept, so the pull restores the server's copy. A contact
     * that was never sent has no such copy, so it stays unsent rather than being lost.
     */
    private suspend fun rejectPendingEdit(contact: ContactEntity) {
        val href = contact.contactHref.orEmpty()
        if (href.isNotBlank()) {
            contactDao.insertContacts(listOf(contact.copy(pendingSync = false)))
            forgetSyncState(contact.id)
        }
        reportRejected(contact, href)
    }

    /** Leaves the user a notice that the server never took a change to [contact]. */
    private suspend fun reportRejected(contact: ContactEntity, href: String) =
        contactConflictDao.insertPendingDelete(
            PendingDeleteEntity(
                contact.id,
                href,
                etag = null,
                name = contact.getEffectiveDisplayName(),
                refused = true,
            )
        )

    /** Moves unsent edits out of books that are gone from the server, so they aren't deleted with them. */
    private suspend fun keepUnsentContacts(goneBooks: List<AddressBookEntity>) {
        val goneHrefs = goneBooks.map { normalizeHref(it.href) }.toSet()
        val stranded = contactDao.getPendingSyncContacts()
            .filter { normalizeHref(it.addressBookHref) in goneHrefs }
        if (stranded.isEmpty()) return

        if (getLocalAddressBooks().none { it.href == DEFAULT_LOCAL_ADDRESS_BOOK_HREF }) {
            ensureLocalAddressBookExists()
        }
        for (contact in stranded) {
            contactDao.insertContacts(
                listOf(
                    contact.copy(
                        addressBookHref = DEFAULT_LOCAL_ADDRESS_BOOK_HREF,
                        contactHref = null,
                        etag = null,
                        pendingSync = false,
                    )
                )
            )
            forgetSyncState(contact.id)
            reportRejected(contact, href = "")
        }
    }

    /** Keeps [contactId]'s local edit and overwrites the server's copy with it unconditionally. */
    suspend fun resolveConflictKeepMine(contactId: String): Result<Unit> = syncMutex.withLock {
        val credentials =
            authRepository.credentials.first() ?: return Result.failure(Exception("Not logged in"))
        val local =
            contactDao.getContactById(contactId)?.contact ?: return Result.failure(Exception("Contact not found"))

        return try {
            val service = NextcloudApiProvider.createService(
                credentials,
                authRepository
            )
            val fullPath = resolveContactPath(local, credentials)
            val vcardString = buildVCardString(local)
            val response = service.putContactByPath(
                fullPath,
                vcardString.toRequestBody("text/vcard".toMediaType())
            )

            if (response.isSuccessful) {
                val newEtag = uploadedEtag(service, fullPath, response)
                contactDao.insertContacts(
                    listOf(
                        local.copy(
                            contactHref = normalizeHref(fullPath),
                            etag = newEtag,
                            pendingSync = false
                        )
                    )
                )
                forgetSyncState(contactId)
                SingleContactWidget.updateAll(context)
                Result.success(Unit)
            } else {
                Result.failure(Exception("Server returned ${response.code()}"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Saves [merged], the user's choice between their edit and the server's copy, as an edit of the
     * server's copy. If the server has changed yet again, that is a new conflict.
     */
    suspend fun resolveConflict(merged: ContactEntity): Result<SaveOutcome> {
        val snapshot = contactConflictDao
            .getByContactId(merged.id)
            ?.serverSnapshotJson
            ?.let { contactEntityAdapter.fromJson(it) }
            ?: return Result.failure(Exception("No conflict for this contact"))

        val result = saveContact(adoptServerPhoto(merged).copy(etag = snapshot.etag))
        if (result.getOrNull() == SaveOutcome.QueuedOffline) {
            // The choices were made against the server's copy, so that's what a later conflict
            // should be compared with.
            saveBase(snapshot)
            contactConflictDao.deleteByContactId(merged.id)
        }
        return result
    }

    /** Deletes this device's copy of a contact that was deleted on the server. */
    suspend fun resolveConflictAcceptDeletion(contactId: String): Result<Unit> = syncMutex.withLock {
        return try {
            contactDao.getContactById(contactId)?.contact?.let { contactDao.deleteContact(it) }
            forgetSyncState(contactId)
            SingleContactWidget.updateAll(context)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun serverPhotoId(contactId: String) = "$contactId-server"

    /** Exports all contacts as a VCard string. */
    suspend fun exportAllContacts(): String {
        val allContacts = contactDao
            .getAllContactsSync()
            .map { it.contact }
        return getVCardStringForContacts(allContacts)
    }

    /** Returns VCard string for a single contact. */
    fun getVCardString(contact: ContactEntity): String {
        val vcard = vCardMapper.mapEntityToVCard(contact)
        return Ezvcard
            .write(vcard)
            .version(VCardVersion.V3_0)
            .go()
    }

    /** Returns VCard string for multiple contacts. */
    fun getVCardStringForContacts(contacts: List<ContactEntity>): String {
        val vcards = contacts.map { vCardMapper.mapEntityToVCard(it) }
        return Ezvcard
            .write(vcards)
            .version(VCardVersion.V3_0)
            .go()
    }

    /** Whether any vCard in [vcardText] references its photo by URL instead of embedding it. */
    fun vCardTextHasRemotePhotoUrls(vcardText: String): Boolean =
        Ezvcard.parse(vcardText).all().any { vcard ->
            vcard.photos.any { it.data == null && it.url != null }
        }

    /** Imports every vCard in [vcardText] into [targetAddressBookHref] as new contacts. */
    suspend fun importVCardText(
        vcardText: String,
        targetAddressBookHref: String,
        downloadRemotePhotos: Boolean,
    ): ImportResult {
        val includeCountryCode = settingsRepository.alwaysAddCountryCode.first()
        val vcards = Ezvcard.parse(vcardText).all()
        val imported = vcards.mapNotNull { vcard ->
            try {
                val entity = vCardMapper.mapVCardToEntity(
                    vcard = vcard,
                    bookHref = targetAddressBookHref,
                    contactHref = "",
                    etag = null,
                )
                val formattedPhones = entity.phones?.map {
                    it.copy(
                        value = PhoneFormatter.format(
                            it.value,
                            includeCountryCode,
                            context,
                            it.region
                        )
                    )
                }
                downloadPhotoIfNeeded(entity.copy(phones = formattedPhones), downloadRemotePhotos)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to import a vCard entry: ${e.message}")
                null
            }
        }
        contactDao.insertContacts(imported)
        return ImportResult(
            imported = imported.size,
            failed = vcards.size - imported.size
        )
    }

    /** Fetches [entity]'s photo now if it's still a remote URL and [autoLoad] is true. */
    private suspend fun downloadPhotoIfNeeded(
        entity: ContactEntity,
        autoLoad: Boolean
    ): ContactEntity {
        val url = entity.photoUrl?.takeIf { autoLoad && it.startsWith("http") } ?: return entity
        return try {
            val photoPath = photoManager.fetchPhotoAndSave(entity.id, url)
            if (photoPath != null) entity.copy(photoUrl = photoPath) else entity
        } catch (e: Exception) {
            Log.e(TAG, "Failed to convert URL photo: ${e.message}")
            entity
        }
    }

    /** Downloads every contact's still-remote photo, across all address books. */
    suspend fun downloadAllPendingRemotePhotos(): Int {
        val pending = contactDao.getContactsWithPendingRemotePhotos()
        return pending.count { downloadContactPhoto(it) }
    }

    /** Downloads a contact photo if it's external. */
    suspend fun downloadContactPhoto(contact: ContactEntity): Boolean {
        val url = contact.photoUrl?.takeIf { it.startsWith("http") } ?: return false
        val photoPath = photoManager.fetchPhotoAndSave(
            contact.id,
            url
        ) ?: return false
        return saveContact(
            contact.copy(
                photoUrl = photoPath,
                hasPhoto = true
            )
        ).isSuccess
    }

    /**
     * Deletes a contact here and on the server. If the server can't be reached, it's deleted there
     * on the next sync, and the result is [SaveOutcome.QueuedOffline].
     *
     * @param offline The server is already known to be unreachable, so don't wait on it again.
     */
    suspend fun deleteContact(
        contact: ContactEntity,
        offline: Boolean = false,
    ): Result<SaveOutcome> = syncMutex.withLock {
        val credentials = authRepository.credentials.first()
        val contactIsLocal = contact.addressBookHref?.let { isLocalAddressBook(it) } == true

        return try {
            val neverSent = contact.pendingSync && contact.contactHref.isNullOrBlank()
            val outcome =
                if (credentials == null || contactIsLocal || neverSent) {
                    SaveOutcome.Saved
                } else {
                    deleteFromServer(credentials, contact, contact.etag, offline)
                }
            contactDao.deleteContact(contact)
            forgetSyncState(contact.id)
            SingleContactWidget.updateAll(context)
            Result.success(outcome)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Deletes [contact]'s server copy, or queues that if the server can't be reached.
     *
     * @param queuedEtag What the server's copy must still match for a queued delete to go ahead.
     * @throws IllegalStateException if the server refused.
     */
    private suspend fun deleteFromServer(
        credentials: NextcloudCredentials,
        contact: ContactEntity,
        queuedEtag: String?,
        offline: Boolean = false,
    ): SaveOutcome {
        val href = requireNotNull(contact.contactHref?.takeIf { it.isNotBlank() }) { "No path" }
        if (!offline) {
            try {
                val service = NextcloudApiProvider.createService(
                    credentials,
                    authRepository
                )
                val response = service.deleteContactByPath(
                    href
                        .removePrefix(credentials.serverUrl)
                        .removePrefix("/")
                )
                if (response.isSuccessful || response.code() == 404) return SaveOutcome.Saved
                check(response.code() in 502..504) { "Delete failed: ${response.code()}" }
            } catch (e: IOException) {
                Log.d(TAG, "Server unreachable, queueing delete: ${e.message}")
            }
        }
        contactConflictDao.insertPendingDelete(
            PendingDeleteEntity(contact.id, href, queuedEtag, contact.getEffectiveDisplayName())
        )
        return SaveOutcome.QueuedOffline
    }

    /** Sends the deletes made while the server couldn't be reached. */
    private suspend fun pushPendingDeletes(
        service: NextcloudService,
        credentials: NextcloudCredentials,
    ) {
        for (delete in contactConflictDao.getPendingDeletes()) {
            val response = service.deleteContactByPath(
                delete.contactHref
                    .removePrefix(credentials.serverUrl)
                    .removePrefix("/"),
                delete.etag
            )
            when {
                response.isSuccessful || response.code() == 404 ->
                    contactConflictDao.removePendingDelete(delete.contactId)

                // Someone changed it in the meantime. Keep their changes; the pull brings it back.
                response.code() == 412 -> contactConflictDao.markDeleteRefused(delete.contactId)

                response.code() in 502..504 -> throw IOException("Server returned ${response.code()}")

                response.code() in REJECTED_CODES ->
                    contactConflictDao.insertPendingDelete(delete.copy(etag = null, refused = true))

                else -> Log.e(TAG, "Failed to push delete ${delete.contactId}: ${response.code()}")
            }
        }
    }

    suspend fun clearRefusedDeletes() = contactConflictDao.clearRefusedDeletes()

    /** Sets whether [href]'s contacts are mirrored to the system contacts. */
    suspend fun setAddressBookSharedWithSystem(href: String, share: Boolean) =
        addressBookDao.updateShareWithSystem(href, share)

    /** Sets how much of each contact in [href] is mirrored to the system contacts while it is shared. */
    suspend fun setAddressBookSystemContactsLevel(href: String, level: SystemContactsLevel) =
        addressBookDao.updateSystemContactsLevel(href, level)

    /** Updates visibility for an address book. */
    suspend fun updateAddressBookVisibility(addressBook: AddressBookEntity) =
        addressBookDao.updateAddressBook(addressBook)

    /**
     * Transitions the app into local-only mode.
     * Ensures any lingering server data is cleared first.
     */
    suspend fun enterLocalOnlyMode() {
        if (authRepository.credentials.first() != null) return

        // Wipe lingering server data before entering local mode
        contactDao.clearAllExceptLocal()
        addressBookDao.clearAllExceptLocal()

        ensureLocalAddressBookExists()
        settingsRepository.apply {
            saveLocalOnlyMode(true)
            saveLocalOnboardingCompleted(false)
        }
    }

    /** Ensures the default local address book exists. */
    suspend fun ensureLocalAddressBookExists() {
        val entity = assignInitialColors(
            addressBookDATs = listOf(
                DavAddressBook(
                    href = DEFAULT_LOCAL_ADDRESS_BOOK_HREF,
                    displayName = context.getString(R.string.local_address_book_name)
                )
            )
        )
        addressBookDao.insertAddressBooks(entity)
    }

    /** Returns all local address books. */
    suspend fun getLocalAddressBooks(): List<AddressBookEntity> =
        addressBookDao
            .getAllAddressBooks()
            .first()
            .filter { it.isLocal }

    /** Returns the number of contacts in a specific address book. */
    suspend fun getContactCountInAddressBook(href: String): Int =
        contactDao.getContactCountInAddressBook(href)

    /** Creates a new address book. */
    suspend fun createAddressBook(
        displayName: String,
        colorInt: Int,
        forceLocal: Boolean = false,
        iconName: String? = null,
    ): Result<AddressBookEntity> = syncMutex.withLock {
        val credentials = authRepository.credentials.first()

        if (credentials == null || forceLocal) {
            return try {
                val entity = AddressBookEntity(
                    href = "$LOCAL_ADDRESS_BOOK_PREFIX${UUID.randomUUID()}",
                    displayName = displayName,
                    colorInt = colorInt,
                    iconName = iconName
                )
                addressBookDao.insertAddressBooks(listOf(entity))
                settingsRepository.markLocalBooksResolved(listOf(entity.href))
                Result.success(entity)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        return try {
            val service = NextcloudApiProvider.createService(
                credentials,
                authRepository
            )
            val homeSetPath = discoverAddressBookHomeSetPath(
                service,
                credentials
            )
            val slug = slugifyAddressBookName(displayName)
            val candidateSegments = if (slug.isNotEmpty()) {
                listOf(
                    slug,
                    "$slug-${
                        UUID
                            .randomUUID()
                            .toString()
                            .take(4)
                    }",
                    UUID
                        .randomUUID()
                        .toString()
                )
            } else {
                listOf(
                    UUID
                        .randomUUID()
                        .toString()
                )
            }

            var createResponse: Response<ResponseBody>? = null
            for (segment in candidateSegments) {
                val attempt = service.mkcol(
                    "$homeSetPath$segment/",
                    body = createMkcolAddressBookBody(displayName)
                )
                if (attempt.isSuccessful) {
                    createResponse = attempt
                    break
                }
                if (attempt.code() != 405) return Result.failure(Exception("Failed to create book: ${attempt.code()}"))
            }
            if (createResponse == null) return Result.failure(Exception("Failed to create book: name taken"))

            val hrefsBeforeSync = addressBookDao
                .getAllAddressBooks()
                .first()
                .map { it.href }
                .toSet()
            syncAddressBookList(
                service,
                credentials
            )
            val newBook = addressBookDao
                .getAllAddressBooks()
                .first()
                .firstOrNull { it.href !in hrefsBeforeSync }
                ?: return Result.failure(Exception("Address book created but not found after sync"))

            val coloredBook = newBook.copy(colorInt = colorInt, iconName = iconName)
            addressBookDao.updateAddressBook(coloredBook)
            Result.success(coloredBook)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Uploads a local address book to the server. */
    suspend fun uploadLocalAddressBook(
        localBook: AddressBookEntity,
        newDisplayName: String,
    ): Result<AddressBookUploadResult> {
        if (authRepository.credentials.first() == null) return Result.failure(Exception("Not logged in"))

        val localContacts = contactDao
            .getAllContactsSync()
            .map { it.contact }
            .filter { it.addressBookHref == localBook.href }
        if (localContacts.isEmpty()) {
            addressBookDao.deleteAddressBooks(listOf(localBook))
            return Result.success(
                AddressBookUploadResult(
                    0,
                    0,
                    true
                )
            )
        }

        val newBook = createAddressBook(
            newDisplayName,
            localBook.colorInt
        ).getOrElse { return Result.failure(it) }

        var succeeded = 0
        var failed = 0
        for (contact in localContacts) {
            val uploadResult = saveContact(
                contact.copy(
                    addressBookHref = newBook.href,
                    contactHref = null,
                    etag = null
                )
            )
            if (uploadResult.isSuccess) succeeded++ else failed++
        }

        val fullyCompleted = failed == 0
        if (fullyCompleted) addressBookDao.deleteAddressBooks(listOf(localBook))
        return Result.success(
            AddressBookUploadResult(
                succeeded,
                failed,
                fullyCompleted
            )
        )
    }

    /** Renames an address book. */
    suspend fun renameAddressBook(
        addressBook: AddressBookEntity,
        newDisplayName: String,
    ): Result<Unit> {
        val credentials = authRepository.credentials.first()
        if (credentials == null || addressBook.isLocal) {
            return try {
                addressBookDao.updateDisplayName(
                    addressBook.href,
                    newDisplayName
                )
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        return try {
            val service = NextcloudApiProvider.createService(
                credentials,
                authRepository
            )
            val path = addressBook.href
                .removePrefix(credentials.serverUrl)
                .removePrefix("/")
            val response = service.proppatch(
                path,
                body = createProppatchDisplayNameBody(newDisplayName)
            )
            if (!response.isSuccessful) return Result.failure(Exception("Failed to rename: ${response.code()}"))

            addressBookDao.updateDisplayName(
                addressBook.href,
                newDisplayName
            )
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deleteAddressBook(addressBook: AddressBookEntity): Result<Unit> {
        val credentials = authRepository.credentials.first()
        if (credentials == null || addressBook.isLocal) {
            return try {
                contactDao.deleteContactsByAddressBook(addressBook.href)
                addressBookDao.deleteAddressBooks(listOf(addressBook))
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        return try {
            val service = NextcloudApiProvider.createService(
                credentials,
                authRepository
            )
            val path = addressBook.href
                .removePrefix(credentials.serverUrl)
                .removePrefix("/")
            val response = service.deleteCollection(path)
            if (!response.isSuccessful) return Result.failure(Exception("Failed to delete: ${response.code()}"))

            contactDao.deleteContactsByAddressBook(addressBook.href)
            addressBookDao.deleteAddressBooks(listOf(addressBook))
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Synchronously returns a contact by ID. */
    suspend fun getContactByIdSync(id: String) = contactDao.getContactById(id)

    /** Moves a contact to another address book. */
    suspend fun moveContact(
        contact: ContactEntity,
        targetAddressBookHref: String,
    ): Result<Unit> {
        val sourceIsLocal = contact.addressBookHref?.let { isLocalAddressBook(it) } == true
        val targetIsLocal = isLocalAddressBook(targetAddressBookHref)

        if (sourceIsLocal || targetIsLocal) {
            val oldContactHref = contact.contactHref
            val hadServerCopy = !sourceIsLocal && !oldContactHref.isNullOrBlank()
            val result = saveContact(
                contact.copy(
                    addressBookHref = targetAddressBookHref,
                    contactHref = null,
                    etag = null
                )
            )

            if (result.isSuccess && hadServerCopy) {
                val credentials = authRepository.credentials.first()
                if (credentials != null) {
                    syncMutex.withLock {
                        try {
                            // Unconditional when queued too: the contact lives on in its new book.
                            deleteFromServer(credentials, contact, queuedEtag = null)
                        } catch (e: IllegalStateException) {
                            Log.e(TAG, "Failed to delete the moved contact: ${e.message}")
                        }
                        forgetSyncState(contact.id)
                    }
                }
            }
            return result.map { }
        }

        val credentials =
            authRepository.credentials.first() ?: return Result.failure(Exception("Not logged in"))
        val service = NextcloudApiProvider.createService(
            credentials,
            authRepository
        )

        return try {
            val sourcePath = contact.contactHref
                ?.removePrefix(credentials.serverUrl)
                ?.removePrefix("/")
                ?: return Result.failure(Exception("No source"))
            val filename = sourcePath.substringAfterLast("/")
            val destBase =
                if (targetAddressBookHref.startsWith("/")) targetAddressBookHref else "/${
                    targetAddressBookHref
                        .removePrefix(credentials.serverUrl)
                        .removePrefix("/")
                }"
            val destPath =
                if (destBase.endsWith("/")) "$destBase$filename" else "$destBase/$filename"

            if (service.move(
                    sourcePath,
                    destPath
                ).isSuccessful
            ) {
                val updated = contact.copy(
                    addressBookHref = targetAddressBookHref,
                    contactHref = destPath
                )
                contactDao.insertContacts(listOf(updated))
                Result.success(Unit)
            } else Result.failure(Exception("Move failed"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Archives a contact. */
    suspend fun archiveContact(contact: ContactEntity) =
        saveContact(contact.copy(isArchived = true))

    /** Unarchives a contact. */
    suspend fun unarchiveContact(contact: ContactEntity) =
        saveContact(contact.copy(isArchived = false))

    /** Observes a contact by ID. */
    fun observeContactById(contactId: ContactId): Flow<ContactWithAddressBook?> =
        contactDao.getContactByIdFlow(contactId)

    companion object {
        const val FAVORITE_CATEGORY = "Favorites"
        private const val TAG = "ContactsRepository"

        /** Shared, because background sync builds its own repository. */
        private val syncMutex = Mutex()

        /** Answers that trying again won't change. */
        private val REJECTED_CODES = setOf(400, 403, 405, 413, 415)

        // Keep in sync with `clearAllExceptLocal()` in `ContactDao.kt`
        const val LOCAL_ADDRESS_BOOK_PREFIX = "local://"
        const val DEFAULT_LOCAL_ADDRESS_BOOK_HREF = "${LOCAL_ADDRESS_BOOK_PREFIX}contacts"

        fun isLocalAddressBook(href: String): Boolean = href.startsWith(LOCAL_ADDRESS_BOOK_PREFIX)

        private fun isIgnoredAddressBook(
            href: String,
            displayName: String?,
        ): Boolean {
            val indicators = listOf(
                "z-server",
                "z-app-generated",
                "/addressbooks/system/",
                "/system/",
                "system"
            )
            return indicators.any {
                href.contains(
                    it,
                    ignoreCase = true
                ) || displayName?.contains(
                    it,
                    ignoreCase = true
                ) == true
            }
        }

        private fun isReadOnlyAddressBook(
            href: String,
            displayName: String?,
        ): Boolean = isIgnoredAddressBook(
            href,
            displayName
        )
    }
}
