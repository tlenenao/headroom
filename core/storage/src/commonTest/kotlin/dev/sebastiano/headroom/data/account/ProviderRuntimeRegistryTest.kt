package dev.sebastiano.headroom.data.account

import dev.sebastiano.headroom.auth.AuthException
import dev.sebastiano.headroom.auth.AuthMethods
import dev.sebastiano.headroom.auth.CredentialKind
import dev.sebastiano.headroom.auth.ExternalProviderAuthConnector
import dev.sebastiano.headroom.auth.ExternalProviderAuthenticator
import dev.sebastiano.headroom.auth.ExternalStoredCredential
import dev.sebastiano.headroom.auth.InMemoryExternalCredentialStore
import dev.sebastiano.headroom.auth.InMemoryTokenStore
import dev.sebastiano.headroom.auth.ProviderAuthConnector
import dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry
import dev.sebastiano.headroom.auth.TokenSet
import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.QuotaResult
import dev.sebastiano.headroom.quota.ProviderAuthenticationMethod
import dev.sebastiano.headroom.quota.ProviderCredentials
import dev.sebastiano.headroom.quota.ProviderQuotaFetcher
import dev.sebastiano.headroom.quota.ProviderQuotaFetcherRegistry
import dev.sebastiano.headroom.quota.ProviderQuotaResult
import dev.sebastiano.headroom.quota.ProviderQuotaSnapshot
import dev.sebastiano.headroom.quota.QuotaFetcher
import dev.sebastiano.headroom.quota.QuotaFetchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlinx.coroutines.test.runTest

class ProviderRuntimeRegistryTest {
    @Test
    fun `external quota providers appear in runtime discovery without enum coercion`() {
        val externalId = ProviderId("my-provider")
        val externalFetcher = ExternalFetcher(externalId)
        val externalRegistry = ProviderQuotaFetcherRegistry(listOf(externalFetcher))
        val registry =
            ProviderRuntimeRegistry(
                ProviderAuthConnectorRegistry(),
                QuotaFetchers(emptyList()),
                externalRegistry,
            )

        assertSame(externalFetcher, registry.getExternalQuotaFetcher(externalId))
        assertEquals(
            ProviderRuntimeAvailability("my-provider", hasAuthentication = false, hasQuota = true),
            registry.availability(externalId),
        )
        val descriptor = assertNotNull(registry.descriptor(externalId))
        assertEquals("my-provider", descriptor.metadata.id)
        assertEquals("my-provider", descriptor.metadata.displayName)
        assertEquals(emptySet(), descriptor.metadata.authenticationMethods)
        assertEquals(listOf("my-provider"), registry.descriptors().map { it.metadata.id })

        registry.unregister("my-provider")

        assertEquals(null, registry.getExternalQuotaFetcher(externalId))
        assertEquals(null, registry.descriptor(externalId))
        assertEquals(emptyList(), registry.availability())
    }

    @Test
    fun `runtime registry composes every real auth and quota connector by stable id`() {
        val auth =
            AuthMethods(http = { error("No network expected") })
                .connectorRegistry(InMemoryTokenStore())
        val quotas = QuotaFetchers(Provider.entries.map(::NoOpFetcher))

        val registry = ProviderRuntimeRegistry(auth, quotas)

        assertEquals(
            Provider.entries.map { it.id }.toSet(),
            registry.all().map { it.metadata.id }.toSet(),
        )
        assertSame(auth.get(Provider.MuseWeb), registry[Provider.MuseWeb].auth)
        assertSame(auth.get(Provider.Muse), registry.getById("muse")?.auth)
        assertSame(quotas[Provider.Grok], registry[Provider.Grok].quotaFetcher)
    }

    @Test
    fun `typed provider ids resolve runtime capabilities and descriptors`() {
        val registry = runtimeRegistry()
        val id = ProviderId("muse-web")

        assertSame(registry[Provider.MuseWeb].auth, registry.getById(id)?.auth)
        assertEquals(registry.availability("muse-web"), registry.availability(id))
        assertEquals(registry.descriptor("muse-web"), registry.descriptor(id))
        assertEquals(null, registry.getById(ProviderId("not-installed")))
    }

    @Test
    fun `runtime metadata exposes implemented web session capabilities`() {
        val registry = runtimeRegistry()

        assertEquals(
            setOf(
                ProviderAuthenticationMethod.WebSession,
                ProviderAuthenticationMethod.ManualCookie,
                ProviderAuthenticationMethod.WebViewSession,
            ),
            registry[Provider.MuseWeb].metadata.authenticationMethods,
        )
        assertEquals(
            setOf(ProviderAuthenticationMethod.DeviceCode),
            registry[Provider.Muse].metadata.authenticationMethods,
        )
    }

    @Test
    fun `runtime registry installs and removes a complete provider connector`() {
        val methods = AuthMethods(http = { error("No network expected") })
        val store = InMemoryTokenStore()
        val auth = ProviderAuthConnectorRegistry()
        val quotas = QuotaFetchers(emptyList())
        val registry = ProviderRuntimeRegistry(auth, quotas)
        val connector = ProviderAuthConnector(Provider.Claude, methods, store)
        val fetcher = NoOpFetcher(Provider.Claude)

        registry.register(connector, fetcher)

        assertSame(connector, registry[Provider.Claude].auth)
        assertSame(fetcher, registry[Provider.Claude].quotaFetcher)
        assertEquals(listOf(Provider.Claude.id), registry.all().map { it.provider.id })

        val removed = registry.unregister(Provider.Claude.id)
        assertSame(connector, removed?.auth)
        assertEquals(null, registry.getById(Provider.Claude.id))
        assertEquals(null, auth.getById(Provider.Claude.id))
        assertEquals(null, quotas.getOrNull(Provider.Claude))
        assertEquals(emptyList(), registry.all())
    }

    @Test
    fun `runtime batch replacement swaps connectors and returns previous runtimes`() {
        val methods = AuthMethods(http = { error("No network expected") })
        val auth = ProviderAuthConnectorRegistry()
        val quotas = QuotaFetchers(emptyList())
        val registry = ProviderRuntimeRegistry(auth, quotas)
        val oldClaudeAuth = ProviderAuthConnector(Provider.Claude, methods, InMemoryTokenStore())
        val oldGrokAuth = ProviderAuthConnector(Provider.Grok, methods, InMemoryTokenStore())
        val oldClaudeQuota = NoOpFetcher(Provider.Claude)
        val oldGrokQuota = NoOpFetcher(Provider.Grok)
        registry.registerAll(listOf(oldClaudeAuth to oldClaudeQuota, oldGrokAuth to oldGrokQuota))

        val newClaudeAuth = ProviderAuthConnector(Provider.Claude, methods, InMemoryTokenStore())
        val newGrokAuth = ProviderAuthConnector(Provider.Grok, methods, InMemoryTokenStore())
        val newClaudeQuota = NoOpFetcher(Provider.Claude)
        val newGrokQuota = NoOpFetcher(Provider.Grok)
        val previous =
            registry.replaceAll(
                listOf(newClaudeAuth to newClaudeQuota, newGrokAuth to newGrokQuota),
            )

        assertSame(oldClaudeAuth, previous[0]?.auth)
        assertSame(oldClaudeQuota, previous[0]?.quotaFetcher)
        assertSame(oldGrokAuth, previous[1]?.auth)
        assertSame(oldGrokQuota, previous[1]?.quotaFetcher)
        assertSame(newClaudeAuth, registry[Provider.Claude].auth)
        assertSame(newGrokAuth, registry[Provider.Grok].auth)
        assertSame(newClaudeQuota, registry[Provider.Claude].quotaFetcher)
        assertSame(newGrokQuota, registry[Provider.Grok].quotaFetcher)
    }

    @Test
    fun `runtime batch replacement rejects partial old runtime before mutating any provider`() {
        val methods = AuthMethods(http = { error("No network expected") })
        val auth = ProviderAuthConnectorRegistry()
        val quotas = QuotaFetchers(emptyList())
        val registry = ProviderRuntimeRegistry(auth, quotas)
        val existingClaude = ProviderAuthConnector(Provider.Claude, methods, InMemoryTokenStore())
        val existingGrok = ProviderAuthConnector(Provider.Grok, methods, InMemoryTokenStore())
        val existingGrokQuota = NoOpFetcher(Provider.Grok)
        auth.register(existingClaude)
        auth.register(existingGrok)
        quotas.register(existingGrokQuota)

        assertFailsWith<IllegalArgumentException> {
            registry.replaceAll(
                listOf(
                    ProviderAuthConnector(Provider.Grok, methods, InMemoryTokenStore()) to
                        NoOpFetcher(Provider.Grok),
                    ProviderAuthConnector(Provider.Claude, methods, InMemoryTokenStore()) to
                        NoOpFetcher(Provider.Claude),
                ),
            )
        }

        assertSame(existingClaude, auth.getById(Provider.Claude.id))
        assertSame(existingGrok, registry[Provider.Grok].auth)
        assertSame(existingGrokQuota, registry[Provider.Grok].quotaFetcher)
        assertEquals(false, registry.availability(Provider.Claude.id).isReady)
    }

    @Test
    fun `runtime batch removal returns previous connectors and preserves requested order`() {
        val methods = AuthMethods(http = { error("No network expected") })
        val auth = ProviderAuthConnectorRegistry()
        val quotas = QuotaFetchers(emptyList())
        val registry = ProviderRuntimeRegistry(auth, quotas)
        val claudeAuth = ProviderAuthConnector(Provider.Claude, methods, InMemoryTokenStore())
        val grokAuth = ProviderAuthConnector(Provider.Grok, methods, InMemoryTokenStore())
        val claudeQuota = NoOpFetcher(Provider.Claude)
        val grokQuota = NoOpFetcher(Provider.Grok)
        registry.registerAll(listOf(claudeAuth to claudeQuota, grokAuth to grokQuota))

        val removed =
            registry.unregisterAll(listOf(Provider.Grok.id, "unknown", Provider.Claude.id))

        assertSame(grokAuth, removed[0]?.auth)
        assertSame(grokQuota, removed[0]?.quotaFetcher)
        assertEquals(null, removed[1])
        assertSame(claudeAuth, removed[2]?.auth)
        assertSame(claudeQuota, removed[2]?.quotaFetcher)
        assertEquals(emptyList(), registry.all())
    }

    @Test
    fun `runtime batch removal rejects partial runtime before removing complete entries`() {
        val methods = AuthMethods(http = { error("No network expected") })
        val auth = ProviderAuthConnectorRegistry()
        val quotas = QuotaFetchers(emptyList())
        val registry = ProviderRuntimeRegistry(auth, quotas)
        val claudeAuth = ProviderAuthConnector(Provider.Claude, methods, InMemoryTokenStore())
        val grokAuth = ProviderAuthConnector(Provider.Grok, methods, InMemoryTokenStore())
        val grokQuota = NoOpFetcher(Provider.Grok)
        auth.register(claudeAuth)
        auth.register(grokAuth)
        quotas.register(grokQuota)

        assertFailsWith<IllegalArgumentException> {
            registry.unregisterAll(listOf(Provider.Grok.id, Provider.Claude.id))
        }

        assertSame(grokAuth, registry[Provider.Grok].auth)
        assertSame(grokQuota, registry[Provider.Grok].quotaFetcher)
        assertSame(claudeAuth, auth.getById(Provider.Claude.id))
    }

    @Test
    fun `runtime batch removal rejects duplicate ids without mutation`() {
        val methods = AuthMethods(http = { error("No network expected") })
        val auth = ProviderAuthConnectorRegistry()
        val quotas = QuotaFetchers(emptyList())
        val registry = ProviderRuntimeRegistry(auth, quotas)
        val claudeAuth = ProviderAuthConnector(Provider.Claude, methods, InMemoryTokenStore())
        val claudeQuota = NoOpFetcher(Provider.Claude)
        registry.register(claudeAuth, claudeQuota)

        assertFailsWith<IllegalArgumentException> {
            registry.unregisterAll(listOf(Provider.Claude.id, Provider.Claude.id))
        }

        assertSame(claudeAuth, registry[Provider.Claude].auth)
        assertSame(claudeQuota, registry[Provider.Claude].quotaFetcher)
    }

    @Test
    fun `runtime availability distinguishes missing and partial capabilities`() {
        val methods = AuthMethods(http = { error("No network expected") })
        val auth = ProviderAuthConnectorRegistry()
        val quotas = QuotaFetchers(emptyList())
        val registry = ProviderRuntimeRegistry(auth, quotas)

        assertEquals(
            ProviderRuntimeAvailability("claude", hasAuthentication = false, hasQuota = false),
            registry.availability("claude"),
        )
        assertEquals(emptyList(), registry.availability())

        auth.register(ProviderAuthConnector(Provider.Claude, methods, InMemoryTokenStore()))
        assertEquals(
            ProviderRuntimeAvailability("claude", hasAuthentication = true, hasQuota = false),
            registry.availability("claude"),
        )
        assertEquals(false, registry.availability("claude").isReady)

        quotas.register(NoOpFetcher(Provider.Grok))
        assertEquals(
            listOf(
                ProviderRuntimeAvailability("claude", true, false),
                ProviderRuntimeAvailability("grok", false, true),
            ),
            registry.availability(),
        )

        quotas.register(NoOpFetcher(Provider.Claude))
        assertEquals(true, registry.availability("claude").isReady)
        auth.unregister(Provider.Claude.id)
        assertEquals(
            ProviderRuntimeAvailability("claude", false, true),
            registry.availability("claude"),
        )
    }

    @Test
    fun `complete runtime descriptor matches the operational connector metadata`() {
        val registry = runtimeRegistry()
        val runtime = registry[Provider.MuseWeb]
        val descriptor = assertNotNull(registry.descriptor(Provider.MuseWeb.id))

        assertEquals(runtime.metadata, descriptor.metadata)
        assertEquals(
            runtime.metadata.authenticationMethods,
            descriptor.metadata.authenticationMethods,
        )
        assertEquals(true, descriptor.availability.isReady)
    }

    @Test
    fun `quota-only descriptor retains quota connector metadata`() {
        val quotas = QuotaFetchers(emptyList())
        val registry = ProviderRuntimeRegistry(ProviderAuthConnectorRegistry(), quotas)
        val fetcher = NoOpFetcher(Provider.Claude)
        quotas.register(fetcher)

        val descriptor = assertNotNull(registry.descriptor(Provider.Claude.id))
        assertEquals(Provider.Claude.displayName, descriptor.metadata.displayName)
        assertEquals(Provider.Claude.id, descriptor.metadata.id)
        assertEquals(
            setOf(ProviderAuthenticationMethod.BrowserOAuth),
            descriptor.metadata.authenticationMethods,
        )
        assertEquals(false, descriptor.availability.isReady)
    }

    @Test
    fun `runtime descriptors report auth-only and quota-only installations`() {
        val methods = AuthMethods(http = { error("No network expected") })
        val auth = ProviderAuthConnectorRegistry()
        val quotas = QuotaFetchers(emptyList())
        val registry = ProviderRuntimeRegistry(auth, quotas)
        auth.register(ProviderAuthConnector(Provider.Claude, methods, InMemoryTokenStore()))
        quotas.register(NoOpFetcher(Provider.Grok))

        val authOnly = registry.descriptor(Provider.Claude.id)
        assertNotNull(authOnly)
        assertEquals(Provider.Claude.id, authOnly.metadata.id)
        assertEquals(Provider.Claude.displayName, authOnly.metadata.displayName)
        assertEquals(true, authOnly.availability.hasAuthentication)
        assertEquals(false, authOnly.availability.hasQuota)
        assertEquals(false, authOnly.availability.isReady)

        val quotaOnly = registry.descriptor(Provider.Grok.id)
        assertNotNull(quotaOnly)
        assertEquals(Provider.Grok.id, quotaOnly.metadata.id)
        assertEquals(Provider.Grok.displayName, quotaOnly.metadata.displayName)
        assertEquals(false, quotaOnly.availability.hasAuthentication)
        assertEquals(true, quotaOnly.availability.hasQuota)
        assertEquals(false, quotaOnly.availability.isReady)

        assertEquals(null, registry.descriptor("not-installed"))
        assertEquals(
            listOf(Provider.Claude.id, Provider.Grok.id),
            registry.descriptors().map { it.metadata.id },
        )
    }

    @Test
    fun `runtime replacement preserves account credentials and returns previous connector`() =
        runTest {
            val methods = AuthMethods(http = { error("No network expected") })
            val store = InMemoryTokenStore()
            val auth = ProviderAuthConnectorRegistry()
            val quotas = QuotaFetchers(emptyList())
            val registry = ProviderRuntimeRegistry(auth, quotas)
            val originalAuth = ProviderAuthConnector(Provider.Claude, methods, store)
            val originalQuota = NoOpFetcher(Provider.Claude)
            registry.register(originalAuth, originalQuota)
            val tokens =
                TokenSet(
                    provider = Provider.Claude,
                    kind = CredentialKind.OAuth,
                    accessToken = "existing-account-token",
                    refreshToken = "refresh",
                    expiresAt = null,
                )
            assertNotNull(originalAuth.persist("account-1", tokens, expectedRevision = null))

            val replacementAuth = ProviderAuthConnector(Provider.Claude, methods, store)
            val replacementQuota = NoOpFetcher(Provider.Claude)
            val previous = registry.replace(replacementAuth, replacementQuota)

            assertSame(originalAuth, previous?.auth)
            assertSame(originalQuota, previous?.quotaFetcher)
            assertSame(replacementAuth, registry[Provider.Claude].auth)
            assertSame(replacementQuota, registry[Provider.Claude].quotaFetcher)
            assertEquals(
                "existing-account-token",
                registry[Provider.Claude].restore("account-1")?.accessToken,
            )
        }

    @Test
    fun `failed runtime registration rolls back its quota half`() {
        val methods = AuthMethods(http = { error("No network expected") })
        val store = InMemoryTokenStore()
        val auth =
            ProviderAuthConnectorRegistry(
                listOf(ProviderAuthConnector(Provider.Claude, methods, store)),
            )
        val quotas = QuotaFetchers(emptyList())
        val registry = ProviderRuntimeRegistry(auth, quotas)

        assertFailsWith<IllegalArgumentException> {
            registry.register(
                ProviderAuthConnector(Provider.Claude, methods, store),
                NoOpFetcher(Provider.Claude),
            )
        }

        assertEquals(null, quotas.getOrNull(Provider.Claude))
        assertEquals(1, auth.all().size)
        assertEquals(null, registry.getById(Provider.Claude.id))
    }

    @Test
    fun `runtime registry installs a batch of providers together`() {
        val methods = AuthMethods(http = { error("No network expected") })
        val store = InMemoryTokenStore()
        val auth = ProviderAuthConnectorRegistry()
        val quotas = QuotaFetchers(emptyList())
        val registry = ProviderRuntimeRegistry(auth, quotas)
        val claudeAuth = ProviderAuthConnector(Provider.Claude, methods, store)
        val grokAuth = ProviderAuthConnector(Provider.Grok, methods, store)
        val claudeQuota = NoOpFetcher(Provider.Claude)
        val grokQuota = NoOpFetcher(Provider.Grok)

        registry.registerAll(listOf(claudeAuth to claudeQuota, grokAuth to grokQuota))

        assertSame(claudeAuth, registry[Provider.Claude].auth)
        assertSame(grokAuth, registry[Provider.Grok].auth)
        assertEquals(
            setOf(Provider.Claude, Provider.Grok),
            registry.all().map { it.provider }.toSet(),
        )
    }

    @Test
    fun `runtime batch preflight rejects duplicate providers without partial installation`() {
        val methods = AuthMethods(http = { error("No network expected") })
        val auth =
            AuthMethods(http = { error("No network expected") })
                .connectorRegistry(InMemoryTokenStore())
        val quotas = QuotaFetchers(emptyList())
        val registry = ProviderRuntimeRegistry(auth, quotas)
        val first = ProviderAuthConnector(Provider.Claude, methods, InMemoryTokenStore())
        val duplicate = ProviderAuthConnector(Provider.Claude, methods, InMemoryTokenStore())

        assertFailsWith<IllegalArgumentException> {
            registry.registerAll(
                listOf(
                    first to NoOpFetcher(Provider.Claude),
                    duplicate to NoOpFetcher(Provider.Claude),
                ),
            )
        }

        assertEquals(null, registry.getById(Provider.Claude.id))
        assertEquals(null, quotas.getOrNull(Provider.Claude))
        assertEquals(
            Provider.entries.map { it.id }.toSet(),
            auth.all().map { it.provider.id }.toSet(),
        )
    }

    @Test
    fun `runtime account lifecycle isolates two accounts of the same provider`() = runTest {
        val registry = runtimeRegistry()
        val connector = registry[Provider.MuseWeb]
        val first =
            TokenSet(
                provider = Provider.MuseWeb,
                kind = CredentialKind.WebSession,
                accessToken = "cookie-account-one",
                refreshToken = null,
                expiresAt = null,
            )
        val second = first.copy(accessToken = "cookie-account-two")

        assertNotNull(connector.persist("account-one", first, expectedRevision = null))
        assertNotNull(connector.persist("account-two", second, expectedRevision = null))
        assertEquals("cookie-account-one", connector.restore("account-one")?.accessToken)
        assertEquals("cookie-account-two", connector.restore("account-two")?.accessToken)

        connector.removeAccount("account-one")

        assertEquals(null, connector.restore("account-one"))
        assertEquals("cookie-account-two", connector.restore("account-two")?.accessToken)
    }

    @Test
    fun `external runtime keeps local account identity separate from provider identity`() =
        runTest {
            val providerId = ProviderId("perplexity-computer")
            val store = InMemoryExternalCredentialStore()
            val auth =
                ExternalProviderAuthConnector(
                    providerId = providerId,
                    store = store,
                    authenticator =
                        ExternalProviderAuthenticator { accountId ->
                            ExternalStoredCredential(
                                providerId = providerId,
                                accountId = accountId,
                                accessToken = "oauth-access-token",
                                providerAccountId = "perplexity-user-42",
                            )
                        },
                    displayName = "Perplexity Computer",
                )
            var received: ProviderCredentials? = null
            val fetcher =
                object : ProviderQuotaFetcher {
                    override val providerId: ProviderId = providerId

                    override suspend fun fetch(
                        credentials: ProviderCredentials,
                    ): ProviderQuotaResult {
                        received = credentials
                        return ProviderQuotaResult.Success(
                            ProviderQuotaSnapshot(
                                providerId = providerId,
                                accountId = credentials.accountId.orEmpty(),
                                planLabel = null,
                                windows = emptyList(),
                                fetchedAt = kotlin.time.Instant.fromEpochMilliseconds(0),
                            ),
                        )
                    }
                }
            val runtime = ExternalProviderRuntimeConnector(auth, fetcher)

            assertEquals("perplexity-computer", runtime.metadata.id)
            assertEquals("Perplexity Computer", runtime.metadata.displayName)

            runtime.signIn("headroom-local-account")
            val result = runtime.fetchQuota("headroom-local-account")

            assertEquals("headroom-local-account", received?.accountId)
            assertEquals("perplexity-user-42", received?.providerAccountId)
            assertEquals(
                "headroom-local-account",
                (result as ProviderQuotaResult.Success).snapshot.accountId,
            )
        }

    @Test
    fun `external runtime reports expired credentials as authentication failures`() = runTest {
        val providerId = ProviderId("mistral-vibe")
        val store = InMemoryExternalCredentialStore()
        val auth =
            ExternalProviderAuthConnector(
                providerId = providerId,
                store = store,
                authenticator =
                    ExternalProviderAuthenticator { accountId ->
                        ExternalStoredCredential(
                            providerId = providerId,
                            accountId = accountId,
                            accessToken = "expired-access-token",
                            expiresAt = kotlin.time.Instant.fromEpochMilliseconds(0),
                        )
                    },
            )
        var quotaFetcherCalled = false
        val fetcher =
            object : ProviderQuotaFetcher {
                override val providerId: ProviderId = providerId

                override suspend fun fetch(credentials: ProviderCredentials): ProviderQuotaResult {
                    quotaFetcherCalled = true
                    return ProviderQuotaResult.Failure(
                        QuotaErrorKind.Unknown,
                        "Should not be called",
                    )
                }
            }
        val runtime = ExternalProviderRuntimeConnector(auth, fetcher)
        runtime.signIn("local-account")

        val result = runtime.fetchQuota("local-account")

        assertEquals(false, quotaFetcherCalled)
        assertEquals(QuotaErrorKind.Auth, (result as ProviderQuotaResult.Failure).kind)
        assertEquals("The sign-in for account local-account expired", result.message)
    }

    @Test
    fun `external runtime converts quota transport and auth exceptions into typed failures`() =
        runTest {
            val providerId = ProviderId("external-provider")
            val store = InMemoryExternalCredentialStore()
            val auth =
                ExternalProviderAuthConnector(
                    providerId = providerId,
                    store = store,
                    authenticator =
                        ExternalProviderAuthenticator { accountId ->
                            ExternalStoredCredential(
                                providerId = providerId,
                                accountId = accountId,
                                accessToken = "access-token",
                            )
                        },
                )
            val networkFetcher =
                object : ProviderQuotaFetcher {
                    override val providerId: ProviderId = providerId

                    override suspend fun fetch(
                        credentials: ProviderCredentials,
                    ): ProviderQuotaResult {
                        throw AuthException.Network("Provider temporarily unavailable")
                    }
                }
            val accessFetcher =
                object : ProviderQuotaFetcher {
                    override val providerId: ProviderId = providerId

                    override suspend fun fetch(
                        credentials: ProviderCredentials,
                    ): ProviderQuotaResult {
                        throw AuthException.Rejected(403, "forbidden", "Provider access denied")
                    }
                }
            val networkRuntime = ExternalProviderRuntimeConnector(auth, networkFetcher)
            networkRuntime.signIn("local-account")
            val network = networkRuntime.fetchQuota("local-account")
            assertEquals(QuotaErrorKind.Network, (network as ProviderQuotaResult.Failure).kind)
            assertEquals("Provider temporarily unavailable", network.message)

            val accessRuntime = ExternalProviderRuntimeConnector(auth, accessFetcher)
            val access = accessRuntime.fetchQuota("local-account")
            assertEquals(QuotaErrorKind.Access, (access as ProviderQuotaResult.Failure).kind)
            assertEquals("Provider access denied", access.message)
        }

    private fun runtimeRegistry(): ProviderRuntimeRegistry =
        ProviderRuntimeRegistry(
            AuthMethods(http = { error("No network expected") })
                .connectorRegistry(InMemoryTokenStore()),
            QuotaFetchers(Provider.entries.map(::NoOpFetcher)),
        )

    private class ExternalFetcher(
        override val providerId: ProviderId,
    ) : ProviderQuotaFetcher {
        override suspend fun fetch(credentials: ProviderCredentials): ProviderQuotaResult =
            ProviderQuotaResult.Failure(QuotaErrorKind.Unknown, "Not invoked by registry test")
    }

    private class NoOpFetcher(override val provider: Provider) : QuotaFetcher {
        override suspend fun fetch(credentials: ProviderCredentials): QuotaResult =
            QuotaResult.Failure(QuotaErrorKind.Unknown, "Not invoked by registry test")
    }
}
