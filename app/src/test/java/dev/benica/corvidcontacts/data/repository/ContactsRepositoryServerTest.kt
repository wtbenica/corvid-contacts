// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package dev.benica.corvidcontacts.data.repository

import dev.benica.corvidcontacts.data.model.NextcloudCredentials
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The repository's writes to a CardDAV server: a contact or book changes locally only if the server accepted it. */
class ContactsRepositoryServerTest : RepositoryTestBase() {

    private lateinit var server: MockWebServer
    private val requests = mutableListOf<RecordedRequest>()

    private val principalHref = "/remote.php/dav/principals/testuser/"
    private val homeSetHref = "/remote.php/dav/addressbooks/testuser/"
    private val bookHref = "${homeSetHref}contacts/"

    private var putStatus = 201
    private val putStatuses = ArrayDeque<Int>()
    private var putEtag: String? = null
    private var deleteStatus = 204
    private var reportStatus = 207
    private var proppatchStatus = 207
    private var mkcolStatuses = ArrayDeque(listOf(201))
    private var serverBooks = mutableListOf(AddressBookFixture(bookHref, "Contacts"))

    // Used by the offline-save/conflict tests below.
    private var getStatus = 200
    private var getBody = ""
    private var getEtag: String? = null
    private var reportXml = emptyMultistatusResponse()

    @Before
    fun startServer() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val body = request.body.clone().readUtf8()
                return when (request.method) {
                    "PUT" -> MockResponse().setResponseCode(putStatuses.removeFirstOrNull() ?: putStatus)
                        .apply { putEtag?.let { setHeader("ETag", it) } }
                    "GET" -> MockResponse().setResponseCode(getStatus).setBody(getBody)
                        .apply { getEtag?.let { setHeader("ETag", it) } }
                    "DELETE" -> MockResponse().setResponseCode(deleteStatus)
                    "PROPPATCH" -> MockResponse().setResponseCode(proppatchStatus)
                    "REPORT" -> MockResponse().setResponseCode(reportStatus).setBody(reportXml)
                    "MKCOL" -> {
                        val status = mkcolStatuses.removeFirstOrNull() ?: 201
                        if (status == 201) {
                            serverBooks += AddressBookFixture(request.path.orEmpty(), "Created")
                        }
                        MockResponse().setResponseCode(status)
                    }
                    "PROPFIND" -> MockResponse().setResponseCode(207).setBody(
                        when {
                            "current-user-principal" in body -> principalPropfindResponse(principalHref)
                            "addressbook-home-set" in body -> homeSetPropfindResponse(principalHref, homeSetHref)
                            else -> addressBookListResponse(*serverBooks.toTypedArray())
                        }
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        runBlocking {
            authRepository.saveCredentials(
                NextcloudCredentials(server.url("/").toString(), "testuser", "app-password")
            )
        }
    }

    @After
    fun stopServer() {
        server.shutdown()
    }

    private fun localBook() = booksInRoom().single { it.href == localHref }

    private fun requestsOf(method: String) = requests.filter { it.method == method }

    private val localHref = ContactsRepository.DEFAULT_LOCAL_ADDRESS_BOOK_HREF

    // --- Contacts -----------------------------------------------------------------------------

    @Test
    fun `a saved contact is uploaded to its book as a vCard and then kept`() {
        seedBooks(book(bookHref))

        val result = runBlocking { repository.saveContact(contact("c1", bookHref, "Ada Lovelace")) }

        assertTrue(result.isSuccess)
        val put = requestsOf("PUT").single()
        assertEquals("${bookHref}c1.vcf", put.path)
        assertTrue(put.body.clone().readUtf8().contains("FN:Ada Lovelace"))
        assertEquals("${bookHref}c1.vcf", contactInRoom("c1")?.contactHref)
    }

    @Test
    fun `a contact the server refuses is not kept`() {
        seedBooks(book(bookHref))
        putStatus = 500

        val result = runBlocking { repository.saveContact(contact("c1", bookHref)) }

        assertTrue(result.isFailure)
        assertNull(contactInRoom("c1"))
    }

    @Test
    fun `a contact in a local book is saved without contacting the server`() {
        seedBooks(book(localHref))

        val result = runBlocking { repository.saveContact(contact("c1", localHref)) }

        assertTrue(result.isSuccess)
        assertTrue(requests.isEmpty())
        assertNotNull(contactInRoom("c1"))
    }

    @Test
    fun `a contact with no book goes to the first visible server book`() {
        seedBooks(book(bookHref))

        runBlocking { repository.saveContact(contact("c1", bookHref = null)) }

        assertEquals(bookHref, contactInRoom("c1")?.addressBookHref)
    }

    @Test
    fun `deleting a server contact deletes it on the server and then locally`() {
        seedBooks(book(bookHref))
        seedContacts(contact("c1", bookHref).copy(contactHref = "${bookHref}c1.vcf"))

        val result = runBlocking { repository.deleteContact(contactInRoom("c1")!!) }

        assertTrue(result.isSuccess)
        assertEquals("${bookHref}c1.vcf", requestsOf("DELETE").single().path)
        assertNull(contactInRoom("c1"))
    }

    @Test
    fun `a contact the server will not delete stays`() {
        seedBooks(book(bookHref))
        seedContacts(contact("c1", bookHref).copy(contactHref = "${bookHref}c1.vcf"))
        deleteStatus = 403

        val result = runBlocking { repository.deleteContact(contactInRoom("c1")!!) }

        assertTrue(result.isFailure)
        assertNotNull(contactInRoom("c1"))
    }

    @Test
    fun `a server contact with no path cannot be deleted`() {
        seedBooks(book(bookHref))
        seedContacts(contact("c1", bookHref))

        val result = runBlocking { repository.deleteContact(contactInRoom("c1")!!) }

        assertTrue(result.isFailure)
        assertTrue(requestsOf("DELETE").isEmpty())
        assertNotNull(contactInRoom("c1"))
    }

    // --- Address books ------------------------------------------------------------------------

    @Test
    fun `renaming a server book renames it on the server and then locally`() {
        seedBooks(book(bookHref, "Old"))

        val result = runBlocking { repository.renameAddressBook(booksInRoom().single(), "New") }

        assertTrue(result.isSuccess)
        assertTrue(requestsOf("PROPPATCH").single().body.clone().readUtf8().contains("New"))
        assertEquals("New", booksInRoom().single().displayName)
    }

    @Test
    fun `a server book the server will not rename keeps its name`() {
        seedBooks(book(bookHref, "Old"))
        proppatchStatus = 403

        val result = runBlocking { repository.renameAddressBook(booksInRoom().single(), "New") }

        assertTrue(result.isFailure)
        assertEquals("Old", booksInRoom().single().displayName)
    }

    @Test
    fun `deleting a server book deletes it on the server, with its contacts here`() {
        seedBooks(book(bookHref))
        seedContacts(contact("c1", bookHref))

        val result = runBlocking { repository.deleteAddressBook(booksInRoom().single()) }

        assertTrue(result.isSuccess)
        assertEquals(1, requestsOf("DELETE").size)
        assertTrue(booksInRoom().isEmpty())
        assertNull(contactInRoom("c1"))
    }

    @Test
    fun `a server book the server will not delete is kept with its contacts`() {
        seedBooks(book(bookHref))
        seedContacts(contact("c1", bookHref))
        deleteStatus = 403

        val result = runBlocking { repository.deleteAddressBook(booksInRoom().single()) }

        assertTrue(result.isFailure)
        assertEquals(1, booksInRoom().size)
        assertNotNull(contactInRoom("c1"))
    }

    @Test
    fun `a new server book is made under the home set with a name taken from its title, and takes the colour given`() {
        val created = runBlocking { repository.createAddressBook("Family", 0xFF112233.toInt(), iconName = "people") }.getOrThrow()

        assertEquals("${homeSetHref}family/", requestsOf("MKCOL").single().path)
        assertFalse(created.isLocal)
        assertEquals(0xFF112233.toInt(), created.colorInt)
        assertEquals("people", created.iconName)
        assertEquals(created, booksInRoom().first { it.href == created.href })
    }

    @Test
    fun `a taken book name is retried with a suffix`() {
        mkcolStatuses = ArrayDeque(listOf(405, 201))

        val created = runBlocking { repository.createAddressBook("Family", 0xFF112233.toInt()) }

        assertTrue(created.isSuccess)
        val paths = requestsOf("MKCOL").map { it.path }
        assertEquals(2, paths.size)
        assertEquals("${homeSetHref}family/", paths[0])
        assertTrue(paths[1]!!.startsWith("${homeSetHref}family-"))
    }

    @Test
    fun `a book the server refuses for any other reason is not retried or kept`() {
        mkcolStatuses = ArrayDeque(listOf(403))

        val result = runBlocking { repository.createAddressBook("Family", 0xFF112233.toInt()) }

        assertTrue(result.isFailure)
        assertEquals(1, requestsOf("MKCOL").size)
    }

    @Test
    fun `a book whose three names are all taken fails`() {
        mkcolStatuses = ArrayDeque(listOf(405, 405, 405))

        val result = runBlocking { repository.createAddressBook("Family", 0xFF112233.toInt()) }

        assertTrue(result.isFailure)
        assertEquals(3, requestsOf("MKCOL").size)
    }

    @Test
    fun `a book made on request as local never contacts the server`() {
        val created = runBlocking { repository.createAddressBook("Family", 0, forceLocal = true) }.getOrThrow()

        assertTrue(created.isLocal)
        assertTrue(requests.isEmpty())
    }

    // --- Uploading a local book ---------------------------------------------------------------

    @Test
    fun `uploading a local book makes a server book, uploads every contact and removes the local book`() {
        seedBooks(book(localHref, "Local"), book(bookHref))
        seedContacts(contact("c1", localHref, "Ada"), contact("c2", localHref, "Grace"))

        val result = runBlocking { repository.uploadLocalAddressBook(localBook(), "Uploaded") }.getOrThrow()

        assertEquals(2, result.uploadedCount)
        assertEquals(0, result.failedCount)
        assertTrue(result.fullyCompleted)
        assertEquals(2, requestsOf("PUT").size)
        assertTrue(booksInRoom().none { it.href == localHref })
        val newBook = booksInRoom().single { it.href != bookHref }
        assertEquals(2, booksInRoom().size)
        assertEquals(setOf(newBook.href), listOf("c1", "c2").map { contactInRoom(it)?.addressBookHref }.toSet())
    }

    @Test
    fun `when some contacts fail to upload the local book is kept`() {
        seedBooks(book(localHref, "Local"), book(bookHref))
        seedContacts(contact("c1", localHref), contact("c2", localHref))
        putStatus = 500

        val result = runBlocking { repository.uploadLocalAddressBook(localBook(), "Uploaded") }.getOrThrow()

        assertEquals(0, result.uploadedCount)
        assertEquals(2, result.failedCount)
        assertFalse(result.fullyCompleted)
        assertTrue(booksInRoom().any { it.href == localHref })
        assertEquals(localHref, contactInRoom("c1")?.addressBookHref)
    }

    @Test
    fun `an empty local book is just removed on upload`() {
        seedBooks(book(localHref))

        val result = runBlocking { repository.uploadLocalAddressBook(booksInRoom().single(), "Uploaded") }.getOrThrow()

        assertTrue(result.fullyCompleted)
        assertTrue(booksInRoom().isEmpty())
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `uploading while signed out fails`() = runBlocking {
        authRepository.clearCredentials()
        seedBooks(book(localHref))

        assertTrue(repository.uploadLocalAddressBook(booksInRoom().single(), "Uploaded").isFailure)
    }

    // --- Offline edits and conflicts ----------------------------------------------------------

    @Test
    fun `an edit made while the server can't be reached is kept locally and queued`() {
        seedBooks(book(bookHref))
        seedContacts(contact("c1", bookHref, "Ada Lovelace").copy(contactHref = "${bookHref}c1.vcf", etag = "etag-1"))
        server.shutdown()

        val result = runBlocking { repository.saveContact(contactInRoom("c1")!!.copy(displayName = "Ada L.")) }

        assertTrue(result.isSuccess)
        assertEquals(SaveOutcome.QueuedOffline, result.getOrNull())
        val saved = contactInRoom("c1")
        assertEquals("Ada L.", saved?.displayName)
        assertTrue(saved?.pendingSync == true)
    }

    @Test
    fun `saving a contact the server has since moved on from is kept locally as a conflict, not overwritten`() {
        seedBooks(book(bookHref))
        seedContacts(contact("c1", bookHref, "Ada Lovelace").copy(contactHref = "${bookHref}c1.vcf", etag = "etag-1"))
        putStatus = 412
        getBody = """
            BEGIN:VCARD
            VERSION:4.0
            UID:c1
            FN:Someone Else's Edit
            END:VCARD
        """.trimIndent()

        val result =
            runBlocking { repository.saveContact(contactInRoom("c1")!!.copy(displayName = "My Edit")) }

        assertTrue(result.isSuccess)
        assertEquals(SaveOutcome.Conflict, result.getOrNull())
        val saved = contactInRoom("c1")
        assertEquals("My Edit", saved?.displayName)
        assertTrue(saved?.pendingSync == true)

        val conflict = runBlocking { repository.conflicts.first() }.single()
        assertEquals("c1", conflict.local.id)
        assertEquals("Someone Else's Edit", conflict.serverSnapshot?.displayName)
    }

    @Test
    fun `keeping my version of a conflicted contact overwrites the server unconditionally`() {
        seedBooks(book(bookHref))
        seedContacts(contact("c1", bookHref, "Ada Lovelace").copy(contactHref = "${bookHref}c1.vcf", etag = "etag-1"))
        putStatus = 412
        getBody = "BEGIN:VCARD\nVERSION:4.0\nUID:c1\nFN:Someone Else's Edit\nEND:VCARD"
        runBlocking { repository.saveContact(contactInRoom("c1")!!.copy(displayName = "My Edit")) }
        putStatus = 204

        val result = runBlocking { repository.resolveConflictKeepMine("c1") }

        assertTrue(result.isSuccess)
        assertEquals("My Edit", contactInRoom("c1")?.displayName)
        assertFalse(contactInRoom("c1")?.pendingSync == true)
        assertTrue(runBlocking { repository.conflicts.first() }.isEmpty())
        assertNull(requestsOf("PUT").last().headers["If-Match"])
    }

    @Test
    fun `a reviewed conflict is saved over the server copy it was reviewed against`() {
        seedBooks(book(bookHref))
        seedContacts(contact("c1", bookHref, "Ada Lovelace").copy(contactHref = "${bookHref}c1.vcf", etag = "etag-1"))
        putStatus = 412
        getBody = "BEGIN:VCARD\nVERSION:4.0\nUID:c1\nFN:Someone Else's Edit\nEND:VCARD"
        runBlocking { repository.saveContact(contactInRoom("c1")!!.copy(displayName = "My Edit")) }
        val serverEtag = runBlocking { repository.conflicts.first() }.single().serverSnapshot?.etag
        putStatus = 204

        val result = runBlocking {
            repository.resolveConflict(contactInRoom("c1")!!.copy(displayName = "Merged"))
        }

        assertEquals(SaveOutcome.Saved, result.getOrNull())
        assertEquals("Merged", contactInRoom("c1")?.displayName)
        assertFalse(contactInRoom("c1")?.pendingSync == true)
        assertEquals(serverEtag, requestsOf("PUT").last().headers["If-Match"])
        assertTrue(runBlocking { repository.conflicts.first() }.isEmpty())
    }

    @Test
    fun `an unreachable server ends the sync at the first queued contact`() {
        seedBooks(book(bookHref))
        seedContacts(
            contact("c1", bookHref, "Ada Lovelace").copy(pendingSync = true),
            contact("c2", bookHref, "Alan Turing").copy(pendingSync = true),
        )
        putStatus = 503

        val result = runBlocking { repository.syncContacts() }

        assertTrue(result.isFailure)
        assertEquals(1, requestsOf("PUT").size)
    }

    @Test
    fun `a sync pushes a queued offline edit up and clears the pending flag`() {
        seedBooks(book(bookHref))
        seedContacts(
            contact("c1", bookHref, "Ada L.").copy(
                contactHref = "${bookHref}c1.vcf",
                etag = "etag-1",
                pendingSync = true,
            )
        )
        putStatus = 204

        val result = runBlocking { repository.syncContacts() }

        assertTrue(result.isSuccess)
        val put = requestsOf("PUT").single()
        assertEquals("etag-1", put.headers["If-Match"])
        assertFalse(contactInRoom("c1")?.pendingSync == true)
    }

    @Test
    fun `a sync that finds the queued edit now conflicts keeps it pending instead of overwriting it with the pull`() {
        seedBooks(book(bookHref))
        seedContacts(
            contact("c1", bookHref, "My Edit").copy(
                contactHref = "${bookHref}c1.vcf",
                etag = "etag-1",
                pendingSync = true,
            )
        )
        putStatus = 412
        getBody = "BEGIN:VCARD\nVERSION:4.0\nUID:c1\nFN:Server's Edit\nEND:VCARD"
        reportXml = contactsReportResponse(
            href = "${bookHref}c1.vcf",
            etag = "\"etag-2\"",
            vcard = "BEGIN:VCARD\nVERSION:4.0\nUID:c1\nFN:Server's Edit\nEND:VCARD",
        )

        val result = runBlocking { repository.syncContacts() }

        assertTrue(result.isSuccess)
        val saved = contactInRoom("c1")
        assertEquals("My Edit", saved?.displayName)
        assertTrue(saved?.pendingSync == true)
        assertEquals(1, runBlocking { repository.conflicts.first() }.size)
    }

    @Test
    fun `a queued edit the server rejects is not overwritten by the pull`() {
        seedBooks(book(bookHref))
        seedContacts(
            contact("c1", bookHref, "My Edit").copy(
                contactHref = "${bookHref}c1.vcf",
                etag = "\"etag-1\"",
                pendingSync = true,
            )
        )
        putStatus = 500
        reportXml = contactsReportResponse(
            href = "${bookHref}c1.vcf",
            etag = "\"etag-1\"",
            vcard = "BEGIN:VCARD\nVERSION:4.0\nUID:c1\nFN:Server's Copy\nEND:VCARD",
        )

        runBlocking { repository.syncContacts() }

        assertEquals("My Edit", contactInRoom("c1")?.displayName)
        assertTrue(contactInRoom("c1")?.pendingSync == true)
    }

    @Test
    fun `a contact created offline survives a sync that can't push it`() {
        seedBooks(book(bookHref))
        seedContacts(contact("c2", bookHref, "New Person").copy(pendingSync = true))
        putStatus = 500

        runBlocking { repository.syncContacts() }

        assertEquals("New Person", contactInRoom("c2")?.displayName)
    }

    @Test
    fun `a conflict whose server copy can't be fetched is not treated as a deletion`() {
        seedBooks(book(bookHref))
        seedContacts(contact("c1", bookHref, "Ada Lovelace").copy(contactHref = "${bookHref}c1.vcf", etag = "\"etag-1\""))
        putStatus = 412
        getStatus = 500

        val result = runBlocking { repository.saveContact(contactInRoom("c1")!!.copy(displayName = "My Edit")) }

        assertEquals(SaveOutcome.QueuedOffline, result.getOrNull())
        assertTrue(runBlocking { repository.conflicts.first() }.isEmpty())
        assertTrue(contactInRoom("c1")?.pendingSync == true)
    }

    @Test
    fun `a second edit sends the ETag from the first save with its quotes`() {
        seedBooks(book(bookHref))
        seedContacts(contact("c1", bookHref, "Ada Lovelace").copy(contactHref = "${bookHref}c1.vcf", etag = "\"etag-1\""))
        putStatus = 204
        putEtag = "\"etag-2\""
        runBlocking { repository.saveContact(contactInRoom("c1")!!.copy(displayName = "Ada")) }

        runBlocking { repository.saveContact(contactInRoom("c1")!!.copy(displayName = "Ada L.")) }

        assertEquals("\"etag-2\"", requestsOf("PUT").last().headers["If-Match"])
    }

    @Test
    fun `an edit made while the server is down behind a proxy is queued`() {
        seedBooks(book(bookHref))
        seedContacts(contact("c1", bookHref, "Ada Lovelace").copy(contactHref = "${bookHref}c1.vcf", etag = "\"etag-1\""))
        putStatus = 502

        val result = runBlocking { repository.saveContact(contactInRoom("c1")!!.copy(displayName = "Ada L.")) }

        assertEquals(SaveOutcome.QueuedOffline, result.getOrNull())
        assertTrue(contactInRoom("c1")?.pendingSync == true)
    }

    @Test
    fun `changes that don't clash are combined and sent without asking`() {
        seedBooks(book(bookHref))
        seedContacts(contact("c1", bookHref, "Ada Lovelace").copy(contactHref = "${bookHref}c1.vcf", etag = "\"etag-1\""))
        putStatuses += listOf(412, 204)
        getBody = "BEGIN:VCARD\nVERSION:4.0\nUID:c1\nFN:Ada Lovelace\nORG:Engines\nEND:VCARD"

        val result = runBlocking { repository.saveContact(contactInRoom("c1")!!.copy(jobTitle = "Analyst")) }

        assertEquals(SaveOutcome.Saved, result.getOrNull())
        assertEquals("Engines", contactInRoom("c1")?.company)
        assertEquals("Analyst", contactInRoom("c1")?.jobTitle)
        assertFalse(contactInRoom("c1")?.pendingSync == true)
        assertTrue(runBlocking { repository.conflicts.first() }.isEmpty())
    }

    private fun seedSynced() {
        seedBooks(book(bookHref))
        seedContacts(contact("c1", bookHref, "Ada Lovelace").copy(contactHref = "${bookHref}c1.vcf", etag = "\"etag-1\""))
    }

    @Test
    fun `a delete made while the server is down is sent on the next sync`() {
        seedSynced()
        deleteStatus = 503

        val result = runBlocking { repository.deleteContact(contactInRoom("c1")!!) }

        assertEquals(SaveOutcome.QueuedOffline, result.getOrNull())
        assertNull(contactInRoom("c1"))

        deleteStatus = 204
        runBlocking { repository.syncContacts() }

        assertEquals("\"etag-1\"", requestsOf("DELETE").last().headers["If-Match"])
        assertTrue(runBlocking { repository.refusedDeletes.first() }.isEmpty())
    }

    @Test
    fun `a queued delete of a contact since changed on the server is dropped and reported`() {
        seedSynced()
        deleteStatus = 503
        runBlocking { repository.deleteContact(contactInRoom("c1")!!) }
        deleteStatus = 412

        runBlocking { repository.syncContacts() }

        assertEquals(listOf("Ada Lovelace"), runBlocking { repository.refusedDeletes.first() }.map { it.name })
    }

    @Test
    fun `deleting a contact the server never received only removes it here`() {
        seedBooks(book(bookHref))
        seedContacts(contact("c1", bookHref, "Ada Lovelace").copy(pendingSync = true))

        val result = runBlocking { repository.deleteContact(contactInRoom("c1")!!) }

        assertEquals(SaveOutcome.Saved, result.getOrNull())
        assertNull(contactInRoom("c1"))
        assertTrue(requestsOf("DELETE").isEmpty())
    }

    @Test
    fun `a contact moved off the server while it is down is not moved back by the next sync`() {
        seedSynced()
        seedBooks(book(localHref))
        deleteStatus = 503
        putStatus = 503

        runBlocking { repository.moveContact(contactInRoom("c1")!!, localHref) }
        deleteStatus = 204
        runBlocking { repository.syncContacts() }

        assertEquals(localHref, contactInRoom("c1")?.addressBookHref)
        assertEquals(2, requestsOf("DELETE").size)
    }

    @Test
    fun `a queued delete the server rejects is dropped and reported`() {
        seedSynced()
        deleteStatus = 503
        runBlocking { repository.deleteContact(contactInRoom("c1")!!) }
        deleteStatus = 403

        runBlocking { repository.syncContacts() }
        runBlocking { repository.syncContacts() }

        val notice = runBlocking { repository.refusedDeletes.first() }.single()
        assertNull(notice.etag)
        assertEquals(2, requestsOf("DELETE").size)
    }

    @Test
    fun `a queued edit the server rejects is not sent again`() {
        seedSynced()
        putStatus = 503
        runBlocking { repository.saveContact(contactInRoom("c1")!!.copy(displayName = "My Edit")) }
        putStatus = 403

        runBlocking { repository.syncContacts() }
        runBlocking { repository.syncContacts() }

        assertEquals(listOf("My Edit"), runBlocking { repository.refusedDeletes.first() }.map { it.name })
        assertEquals(2, requestsOf("PUT").size)
    }

    @Test
    fun `an unsent edit counts as unsent until it is pushed`() {
        seedSynced()
        putStatus = 503
        runBlocking { repository.saveContact(contactInRoom("c1")!!.copy(displayName = "My Edit")) }
        assertTrue(runBlocking { repository.hasUnsentChanges.first() })

        putStatus = 204
        runBlocking { repository.syncContacts() }

        assertFalse(runBlocking { repository.hasUnsentChanges.first() })
    }

    @Test
    fun `a repair upload's new etag is kept`() {
        seedBooks(book(bookHref))
        reportXml = contactsReportResponse(
            "${bookHref}c1.vcf",
            "\"etag-1\"",
            "BEGIN:VCARD\nVERSION:4.0\nUID:c1\nFN:Ada Lovelace\nTEL:3125551933\nEND:VCARD"
        )
        putEtag = "\"etag-2\""

        runBlocking { repository.syncContacts() }

        assertEquals(1, requestsOf("PUT").size)
        assertEquals("\"etag-2\"", contactInRoom("c1")?.etag)
    }

    @Test
    fun `an unsent edit in a book removed from the server is kept on the device`() {
        seedSynced()
        putStatus = 503
        runBlocking { repository.saveContact(contactInRoom("c1")!!.copy(displayName = "My Edit")) }
        serverBooks.clear()

        runBlocking { repository.syncContacts() }

        val kept = contactInRoom("c1")!!
        assertEquals(localHref, kept.addressBookHref)
        assertEquals("My Edit", kept.displayName)
        assertEquals(1, requestsOf("PUT").size)
    }

    @Test
    fun `contacts in a book that fails to load are kept`() {
        seedSynced()
        reportStatus = 500

        runBlocking { repository.syncContacts() }

        assertNotNull(contactInRoom("c1"))
    }

    @Test
    fun `an etag left off a save's reply is fetched`() {
        seedSynced()
        putEtag = null
        getEtag = "\"etag-2\""

        runBlocking { repository.saveContact(contactInRoom("c1")!!.copy(displayName = "My Edit")) }

        assertEquals("\"etag-2\"", contactInRoom("c1")?.etag)
    }
}
