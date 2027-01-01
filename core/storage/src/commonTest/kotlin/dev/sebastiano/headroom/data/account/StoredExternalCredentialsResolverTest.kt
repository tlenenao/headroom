package dev.sebastiano.headroom.data.account

import dev.sebastiano.headroom.auth.AuthException
import dev.sebastiano.headroom.auth.ExternalCredentialProvider
import dev.sebastiano.headroom.auth.ExternalCredentialRefresher
import dev.sebastiano.headroom.auth.ExternalStoredCredential
import dev.sebastiano.headroom.auth.InMemoryExternalCredentialStore
import dev.sebastiano.headroom.model.ProviderId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.Duration.Companion.hours

class StoredExternalCredentialsResolverTest {
    private val now = Instant.parse("2027-01-01T12:00:00Z")
    private val clock = object : Clock {
        override fun now(): Instant = now
    }

    @Test
    fun `resolves generic credentials and rejects expired or missing records`() = runTest {
        val store = InMemoryExternalCredentialStore()
        val provider = ProviderId("custom-provider")
        store.save(
            ExternalStoredCredential(
                providerId = provider,
                accountId = "account-1",
                accessToken = "secret",
                refreshToken = "refresh",
                expiresAt = now,
                providerAccountId = "provider-account",
                idToken = "id-token",
                baseUrl = "https://api.example.test",
            ),
            expectedRevision = null,
        )
        val resolver = StoredExternalCredentialsResolver(store, clock)

        assertNull(resolver.resolve(provider, "account-1"))
        assertNull(resolver.resolve(provider, "missing"))

        val activeStore = InMemoryExternalCredentialStore()
        activeStore.save(
            ExternalStoredCredential(provider, "account-2", "active-token", providerAccountId = "remote-2"),
            expectedRevision = null,
        )
        val active = StoredExternalCredentialsResolver(activeStore, clock)
            .resolve(provider, "account-2")!!

        assertEquals("active-token", active.accessToken)
        assertEquals("account-2", active.accountId)
        assertEquals("remote-2", active.providerAccountId)
    }
}
