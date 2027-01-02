package dev.sebastiano.headroom.auth

import dev.sebastiano.headroom.model.ProviderId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class ExternalCredentialsTest {
    @Test
    fun `records are isolated by provider and account and revisions survive deletion`() = runTest {
        val store = InMemoryExternalCredentialStore()
        val providerA = ProviderId("provider-a")
        val providerB = ProviderId("provider-b")
        val first = ExternalStoredCredential(providerA, "same-account", "secret-a")

        val saved = store.save(first, expectedRevision = null)!!
        assertEquals(1L, saved.revision)
        assertNull(store.save(first, expectedRevision = null))
        assertNull(store.load(providerB, "same-account"))
        assertEquals("secret-a", store.load(providerA, "same-account")?.accessToken)

        assertTrue(store.delete(providerA, "same-account", saved.revision))
        val next = store.save(first, expectedRevision = null)!!
        assertEquals(2L, next.revision)
        assertEquals(false, store.delete(providerA, "same-account", saved.revision))
    }

    @Test
    fun `a stale revision cannot delete a newer credential`() = runTest {
        val store = InMemoryExternalCredentialStore()
        val provider = ProviderId("provider-a")
        val first =
            store.save(
                ExternalStoredCredential(provider, "account", "old"),
                expectedRevision = null,
            )!!
        val second =
            store.save(
                ExternalStoredCredential(provider, "account", "new"),
                expectedRevision = first.revision,
            )!!

        assertEquals(false, store.delete(provider, "account", first.revision))
        assertEquals("new", store.load(provider, "account")?.accessToken)
        assertEquals(2L, second.revision)
    }
}
