package dev.sebastiano.headroom.auth

import dev.sebastiano.headroom.model.ProviderId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

class ExternalCredentialProviderTest {
    private val now = Instant.parse("2027-01-01T12:00:00Z")
    private val clock =
        object : Clock {
            override fun now(): Instant = now
        }
    private val provider = ProviderId("custom-provider")
    private val store = InMemoryExternalCredentialStore()

    private fun credential(expiry: Instant? = now) =
        ExternalStoredCredential(provider, "account", "access-1", "refresh-1", expiry)

    @Test
    fun `refreshes expired credential and persists rotated tokens with CAS revision`() = runTest {
        val first = store.save(credential(), null)!!
        val credentials =
            ExternalCredentialProvider(
                store,
                mapOf(
                    provider to
                        ExternalCredentialRefresher {
                            it.copy(
                                accessToken = "access-2",
                                refreshToken = "refresh-2",
                                expiresAt = now + 2.hours,
                            )
                        },
                ),
                clock,
            )

        val valid = credentials.validCredential(provider, "account")

        assertEquals("access-2", valid.accessToken)
        assertEquals("refresh-2", valid.refreshToken)
        assertEquals(2L, valid.revision)
        assertEquals(valid, store.load(provider, "account"))
        assertEquals(1L, first.revision)
    }

    @Test
    fun `concurrent callers share one refresh operation`() = runTest {
        store.save(credential(), null)
        var calls = 0
        val credentials =
            ExternalCredentialProvider(
                store,
                mapOf(
                    provider to
                        ExternalCredentialRefresher {
                            calls++
                            yield()
                            it.copy(accessToken = "rotated", expiresAt = now + 2.hours)
                        },
                ),
                clock,
            )

        val answers =
            List(6) { async { credentials.validCredential(provider, "account") } }.awaitAll()

        assertEquals(1, calls)
        assertEquals(List(6) { "rotated" }, answers.map { it.accessToken })
    }

    @Test
    fun `expired credential without refresh support requires sign in`() = runTest {
        store.save(credential(), null)
        val credentials = ExternalCredentialProvider(store, emptyMap(), clock)
        assertFailsWith<AuthException.SignInExpired> {
            credentials.validCredential(provider, "account")
        }
    }

    @Test
    fun `refresh failure uses a newer valid credential saved by another writer`() = runTest {
        val first = store.save(credential(), null)!!
        val credentials =
            ExternalCredentialProvider(
                store,
                mapOf(
                    provider to
                        ExternalCredentialRefresher {
                            store.save(
                                first.copy(accessToken = "winner", expiresAt = now + 2.hours),
                                first.revision,
                            )
                            throw AuthException.Rejected(
                                400,
                                "invalid_grant",
                                "refresh token already used",
                            )
                        },
                ),
                clock,
            )

        assertEquals("winner", credentials.validCredential(provider, "account").accessToken)
    }

    @Test
    fun `unexpected refresh failure uses a newer valid credential saved by another writer`() =
        runTest {
            val first = store.save(credential(), null)!!
            val credentials =
                ExternalCredentialProvider(
                    store,
                    mapOf(
                        provider to
                            ExternalCredentialRefresher {
                                store.save(
                                    first.copy(accessToken = "winner", expiresAt = now + 2.hours),
                                    first.revision,
                                )
                                error("temporary provider transport failure")
                            },
                    ),
                    clock,
                )

            assertEquals("winner", credentials.validCredential(provider, "account").accessToken)
        }

    @Test
    fun `missing account is not signed in`() = runTest {
        val credentials = ExternalCredentialProvider(store, emptyMap(), clock)
        assertFailsWith<AuthException.NotSignedIn> {
            credentials.validCredential(provider, "missing")
        }
        assertNull(store.load(provider, "missing"))
    }
}
