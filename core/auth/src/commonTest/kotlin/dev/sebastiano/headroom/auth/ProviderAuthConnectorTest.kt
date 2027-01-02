package dev.sebastiano.headroom.auth

import dev.sebastiano.headroom.model.Provider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

class ProviderAuthConnectorTest {
    @Test
    fun `registry exposes only implemented sign in methods`() {
        val connector = ProviderAuthConnector(Provider.MuseWeb, AuthMethods(), InMemoryTokenStore())

        assertEquals(
            setOf(
                ProviderAuthMethod.WebSession,
                ProviderAuthMethod.ManualCookie,
                ProviderAuthMethod.WebViewSession,
            ),
            connector.metadata.methods,
        )
        assertIs<AuthMethod.ApiKey>(connector.beginSignIn())
        assertEquals("muse-web", connector.metadata.provider.id)
    }

    @Test
    fun `two accounts of one provider persist and restore independently`() = runTest {
        val store = InMemoryTokenStore()
        val connector = ProviderAuthConnector(Provider.MuseWeb, AuthMethods(), store)
        val first =
            TokenSet(
                provider = Provider.MuseWeb,
                kind = CredentialKind.WebSession,
                accessToken = "session-cookie-one",
                refreshToken = null,
                expiresAt = null,
                label = "one",
            )
        val second = first.copy(accessToken = "session-cookie-two", label = "two")

        val savedFirst = assertNotNull(connector.persist("muse-account-one", first))
        val savedSecond = assertNotNull(connector.persist("muse-account-two", second))

        assertEquals("session-cookie-one", connector.restore("muse-account-one")?.accessToken)
        assertEquals("session-cookie-two", connector.restore("muse-account-two")?.accessToken)
        assertEquals(savedFirst.accountId, connector.restore("muse-account-one")?.accountId)
        assertEquals(savedSecond.accountId, connector.restore("muse-account-two")?.accountId)
    }

    @Test
    fun `removing one account leaves other accounts untouched`() = runTest {
        val store = InMemoryTokenStore()
        val connector = ProviderAuthConnector(Provider.MuseWeb, AuthMethods(), store)
        val tokens =
            TokenSet(
                provider = Provider.MuseWeb,
                kind = CredentialKind.WebSession,
                accessToken = "cookie",
                refreshToken = null,
                expiresAt = null,
            )
        connector.persist("account-a", tokens)
        connector.persist("account-b", tokens.copy(accessToken = "other-cookie"))

        connector.removeAccount("account-a")

        assertNull(connector.restore("account-a"))
        assertEquals("other-cookie", connector.restore("account-b")?.accessToken)
    }

    @Test
    fun `linked credential lifecycle is isolated from parent and sibling accounts`() = runTest {
        val store = InMemoryTokenStore()
        val connector = ProviderAuthConnector(Provider.MuseWeb, AuthMethods(), store)
        val namespace = LinkedCredentialNamespace("browser-session") { "$it#legacy-browser" }
        val parent =
            TokenSet(
                Provider.MuseWeb,
                CredentialKind.WebSession,
                "parent-cookie",
                null,
                null,
            )
        val linked = parent.copy(accessToken = "linked-cookie")
        connector.persist("parent-a", parent)
        connector.persist(namespace.storageId("parent-a"), linked)
        connector.persist(
            namespace.storageId("parent-b"),
            linked.copy(accessToken = "sibling-cookie"),
        )

        assertEquals(
            "linked-cookie",
            connector.restoreLinked("parent-a", namespace)?.accessToken,
        )
        assertEquals(
            "linked-cookie",
            connector.validateLinked("parent-a", namespace).accessToken,
        )
        connector.removeLinked("parent-a", namespace)

        assertEquals("parent-cookie", connector.restore("parent-a")?.accessToken)
        assertNull(connector.restoreLinked("parent-a", namespace))
        assertEquals(
            "sibling-cookie",
            connector.restoreLinked("parent-b", namespace)?.accessToken,
        )
    }

    @Test
    fun `auth methods creates a complete registry for all real providers`() {
        val registry =
            AuthMethods(http = { error("no network in this test") })
                .connectorRegistry(InMemoryTokenStore())

        assertEquals(
            Provider.entries.map { it.id }.toSet(),
            registry.all().map { it.provider.id }.toSet(),
        )
        assertEquals(
            setOf(
                ProviderAuthMethod.WebSession,
                ProviderAuthMethod.ManualCookie,
                ProviderAuthMethod.WebViewSession,
            ),
            registry.get(Provider.MuseWeb).metadata.methods,
        )
        assertEquals(
            setOf(ProviderAuthMethod.DeviceCode),
            registry.get(Provider.Muse).metadata.methods,
        )
    }

    @Test
    fun `a connector cannot overwrite or delete another providers account`() = runTest {
        val store = InMemoryTokenStore()
        val otherProviderTokens =
            TokenSet(
                provider = Provider.Muse,
                kind = CredentialKind.OAuth,
                accessToken = "muse-code-token",
                refreshToken = "refresh",
                expiresAt = null,
            )
        checkNotNull(
            store.save(otherProviderTokens.toCredential("shared-id"), expectedRevision = null),
        )
        val museWeb = ProviderAuthConnector(Provider.MuseWeb, AuthMethods(), store)

        assertFailsWith<IllegalArgumentException> {
            museWeb.persist(
                "shared-id",
                TokenSet(
                    provider = Provider.MuseWeb,
                    kind = CredentialKind.WebSession,
                    accessToken = "cookie",
                    refreshToken = null,
                    expiresAt = null,
                ),
            )
        }
        assertFailsWith<IllegalArgumentException> { museWeb.removeAccount("shared-id") }
        assertEquals(Provider.Muse, store.load("shared-id")?.provider)
    }

    @Test
    fun `restoring a legacy linked credential migrates it to the canonical key`() = runTest {
        val store = InMemoryTokenStore()
        val connector = ProviderAuthConnector(Provider.MuseWeb, AuthMethods(), store)
        val namespace = LinkedCredentialNamespace("browser-session") { "$it#legacy-browser" }
        val legacyId = namespace.legacyStorageId("parent-a")!!
        val tokens =
            TokenSet(
                Provider.MuseWeb,
                CredentialKind.WebSession,
                "legacy-cookie",
                null,
                null,
            )
        store.save(tokens.toCredential(legacyId), expectedRevision = null)

        val restored = connector.restoreLinked("parent-a", namespace)

        val canonicalId = namespace.storageId("parent-a")
        assertEquals(canonicalId, restored?.accountId)
        assertEquals("legacy-cookie", store.load(canonicalId)?.accessToken)
        assertNull(store.load(legacyId))
    }

    @Test
    fun `restoring canonical linked credentials finishes interrupted legacy cleanup`() = runTest {
        val store = InMemoryTokenStore()
        val connector = ProviderAuthConnector(Provider.MuseWeb, AuthMethods(), store)
        val namespace = LinkedCredentialNamespace("browser-session") { "$it#legacy-browser" }
        val canonicalId = namespace.storageId("parent-a")
        val legacyId = namespace.legacyStorageId("parent-a")!!
        val tokens =
            TokenSet(
                Provider.MuseWeb,
                CredentialKind.WebSession,
                "canonical-cookie",
                null,
                null,
            )
        store.save(tokens.toCredential(canonicalId), expectedRevision = null)
        store.save(
            tokens.copy(accessToken = "stale-legacy-cookie").toCredential(legacyId),
            expectedRevision = null,
        )

        val restored = connector.restoreLinked("parent-a", namespace)

        assertEquals("canonical-cookie", restored?.accessToken)
        assertNull(store.load(legacyId))
        assertEquals("canonical-cookie", store.load(canonicalId)?.accessToken)
    }

    @Test
    fun `legacy cleanup does not delete a value replaced after migration read`() = runTest {
        val delegate = InMemoryTokenStore()
        val namespace = LinkedCredentialNamespace("browser-session") { "$it#legacy-browser" }
        val legacyId = namespace.legacyStorageId("parent-a")!!
        val tokens =
            TokenSet(
                Provider.MuseWeb,
                CredentialKind.WebSession,
                "legacy-cookie",
                null,
                null,
            )
        delegate.save(tokens.toCredential(legacyId), expectedRevision = null)
        val racingStore =
            object : TokenStore by delegate {
                override suspend fun delete(accountId: String, expectedRevision: Long): Boolean {
                    if (accountId == legacyId) {
                        val current = checkNotNull(delegate.load(legacyId))
                        delegate.save(
                            current.copy(accessToken = "newer-legacy-cookie"),
                            expectedRevision = current.revision,
                        )
                    }
                    return delegate.delete(accountId, expectedRevision)
                }
            }
        val connector = ProviderAuthConnector(Provider.MuseWeb, AuthMethods(), racingStore)

        val restored = connector.restoreLinked("parent-a", namespace)

        assertEquals("legacy-cookie", restored?.accessToken)
        assertEquals("newer-legacy-cookie", delegate.load(legacyId)?.accessToken)
        assertEquals(
            "legacy-cookie",
            delegate.load(namespace.storageId("parent-a"))?.accessToken,
        )
    }

    @Test
    fun `linked credential removal rejects a credential claiming another parent`() = runTest {
        val store = InMemoryTokenStore()
        val namespace = LinkedCredentialNamespace("browser-session") { "$it#legacy-browser" }
        val forged =
            TokenSet(
                    Provider.MuseWeb,
                    CredentialKind.WebSession,
                    "sibling-cookie",
                    null,
                    null,
                )
                .toCredential(namespace.storageId("parent-a"))
                .copy(accountId = namespace.storageId("parent-b"))
        // A store keys by the credential's own id, so only a tampered one can return this.
        val tampered =
            object : TokenStore by store {
                override suspend fun load(accountId: String) = forged.takeIf {
                    accountId == namespace.storageId("parent-a")
                }

                override suspend fun loadForSure(accountId: String) = load(accountId)
            }
        val connector = ProviderAuthConnector(Provider.MuseWeb, AuthMethods(), tampered)

        assertFailsWith<IllegalArgumentException> {
            connector.removeLinked("parent-a", namespace)
        }
    }

    @Test
    fun `registry rejects duplicate provider identities`() {
        val store = InMemoryTokenStore()
        val connector = ProviderAuthConnector(Provider.MuseWeb, AuthMethods(), store)
        val registry = ProviderAuthConnectorRegistry(listOf(connector))

        kotlin.test.assertFailsWith<IllegalArgumentException> {
            registry.register(ProviderAuthConnector(Provider.MuseWeb, AuthMethods(), store))
        }
        assertEquals(connector, registry.getById("muse-web"))
    }

    @Test
    fun `linked credential cannot claim a different parent account`() = runTest {
        val store = InMemoryTokenStore()
        val namespace = LinkedCredentialNamespace("browser-session") { "$it#legacy-browser" }
        val forged =
            TokenSet(
                    Provider.MuseWeb,
                    CredentialKind.WebSession,
                    "sibling-cookie",
                    null,
                    null,
                )
                .toCredential(namespace.storageId("parent-a"))
                .copy(accountId = namespace.storageId("parent-b"))
        // A store keys by the credential's own id, so only a tampered one can return this.
        val tampered =
            object : TokenStore by store {
                override suspend fun load(accountId: String) = forged.takeIf {
                    accountId == namespace.storageId("parent-a")
                }

                override suspend fun loadForSure(accountId: String) = load(accountId)
            }
        val connector = ProviderAuthConnector(Provider.MuseWeb, AuthMethods(), tampered)

        assertFailsWith<IllegalArgumentException> {
            connector.restoreLinked("parent-a", namespace)
        }
    }
}
