package dev.sebastiano.headroom.auth

import dev.sebastiano.headroom.model.ProviderId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

class ExternalProviderAuthConnectorTest {
    private val provider = ProviderId("custom-provider")
    private val store = InMemoryExternalCredentialStore()

    private fun connector(
        authenticator: ExternalProviderAuthenticator = ExternalProviderAuthenticator { account ->
            ExternalStoredCredential(provider, account, "access-token")
        },
    ) = ExternalProviderAuthConnector(provider, store, authenticator)

    @Test
    fun `sign in persists a provider scoped credential and restore reads it`() = runTest {
        val connector = connector()
        val saved = connector.signIn("account-1")

        assertEquals(1L, saved.revision)
        assertEquals(saved, connector.restore("account-1"))
        assertNull(connector.restore("other-account"))
    }

    @Test
    fun `sign in rejects a result for another provider or account`() = runTest {
        val wrongProvider =
            connector(
                ExternalProviderAuthenticator { account ->
                    ExternalStoredCredential(ProviderId("other-provider"), account, "token")
                },
            )
        assertFailsWith<IllegalArgumentException> { wrongProvider.signIn("account") }
        val wrongAccount =
            connector(
                ExternalProviderAuthenticator {
                    ExternalStoredCredential(provider, "different-account", "token")
                },
            )
        assertFailsWith<IllegalArgumentException> { wrongAccount.signIn("account") }
    }

    @Test
    fun `remove account only deletes the selected credential`() = runTest {
        val connector = connector()
        connector.signIn("account-1")
        connector.signIn("account-2")

        assertEquals(true, connector.removeAccount("account-1"))
        assertFalse(connector.removeAccount("account-1"))
        assertNull(connector.restore("account-1"))
        assertEquals("access-token", connector.restore("account-2")?.accessToken)
    }

    @Test
    fun `registry rejects duplicate provider ids and unregister preserves stored credentials`() =
        runTest {
            val first = connector()
            val registry = ExternalProviderAuthConnectorRegistry(listOf(first))
            assertFailsWith<IllegalArgumentException> { registry.register(connector()) }
            first.signIn("account")
            assertEquals(first, registry.unregister(provider))
            assertEquals("access-token", store.load(provider, "account")?.accessToken)
        }
}
