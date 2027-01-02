package dev.sebastiano.headroom.data.account

import dev.sebastiano.headroom.auth.ExternalCredentialStore
import dev.sebastiano.headroom.auth.ExternalProviderAuthConnector
import dev.sebastiano.headroom.auth.ExternalProviderAuthConnectorRegistry
import dev.sebastiano.headroom.auth.ExternalProviderAuthenticator
import dev.sebastiano.headroom.auth.ExternalStoredCredential
import dev.sebastiano.headroom.auth.InMemoryExternalCredentialStore
import dev.sebastiano.headroom.data.db.RoomExternalAccountsRepository
import dev.sebastiano.headroom.data.db.RoomExternalQuotaRepository
import dev.sebastiano.headroom.data.db.inMemoryDatabase
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.QuotaWindow
import dev.sebastiano.headroom.model.WindowKind
import dev.sebastiano.headroom.quota.ProviderCredentials
import dev.sebastiano.headroom.quota.ProviderQuotaFetcher
import dev.sebastiano.headroom.quota.ProviderQuotaFetcherRegistry
import dev.sebastiano.headroom.quota.ProviderQuotaResult
import dev.sebastiano.headroom.quota.QuotaFetchers
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

class ExternalAccountManagerTest {
    private val db = inMemoryDatabase()

    @AfterTest fun tearDown() = db.close()

    @Test
    fun `reconnect replaces an existing credential and refreshes the account`() =
        runTest(UnconfinedTestDispatcher()) {
            val providerId = ProviderId("community-provider")
            val credentials = InMemoryExternalCredentialStore()
            var accessToken = "initial-token"
            val auth =
                ExternalProviderAuthConnector(
                    providerId,
                    credentials,
                    ExternalProviderAuthenticator { accountId ->
                        ExternalStoredCredential(providerId, accountId, accessToken)
                    },
                )
            val fetcher =
                object : ProviderQuotaFetcher {
                    override val providerId = providerId

                    override suspend fun fetch(
                        credentials: ProviderCredentials,
                    ): ProviderQuotaResult =
                        ProviderQuotaResult.Failure(
                            QuotaErrorKind.Network,
                            "quota endpoint unavailable",
                        )
                }
            val runtimes =
                ProviderRuntimeRegistry(
                    dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry(),
                    QuotaFetchers(emptyList()),
                )
            runtimes.registerExternal(auth, fetcher)
            val accounts =
                RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
            val quotas = RoomExternalQuotaRepository(db.quotaDao(), backgroundScope)
            val manager = ExternalAccountManager(accounts, runtimes, quotas)

            manager.signIn(providerId, "account-1")
            assertEquals("initial-token", credentials.load(providerId, "account-1")?.accessToken)

            accessToken = "renewed-token"
            val result = manager.reconnect("account-1")

            assertEquals(QuotaErrorKind.Network, (result as ProviderQuotaResult.Failure).kind)
            assertEquals("renewed-token", credentials.load(providerId, "account-1")?.accessToken)
            assertEquals(listOf("account-1"), accounts.accounts.value.map { it.id })
        }

    @Test
    fun `disabled accounts cannot be refreshed or reauthenticated`() =
        runTest(UnconfinedTestDispatcher()) {
            val providerId = ProviderId("community-provider")
            val credentials = InMemoryExternalCredentialStore()
            var authenticationCalls = 0
            var quotaCalls = 0
            val auth =
                ExternalProviderAuthConnector(
                    providerId,
                    credentials,
                    ExternalProviderAuthenticator { accountId ->
                        authenticationCalls++
                        ExternalStoredCredential(
                            providerId,
                            accountId,
                            "secret-token-$authenticationCalls",
                        )
                    },
                )
            val fetcher =
                object : ProviderQuotaFetcher {
                    override val providerId = providerId

                    override suspend fun fetch(
                        credentials: ProviderCredentials,
                    ): ProviderQuotaResult {
                        quotaCalls++
                        return ProviderQuotaResult.Failure(QuotaErrorKind.Network, "not used")
                    }
                }
            val runtimes =
                ProviderRuntimeRegistry(
                    dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry(),
                    QuotaFetchers(emptyList()),
                )
            runtimes.registerExternal(auth, fetcher)
            val accounts =
                RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
            val quotas = RoomExternalQuotaRepository(db.quotaDao(), backgroundScope)
            val manager = ExternalAccountManager(accounts, runtimes, quotas, credentials)

            manager.signIn(providerId, "disabled-account")
            manager.setAccountEnabled("disabled-account", false)

            assertEquals(false, accounts.accounts.value.single().isEnabled)
            assertEquals(true, runCatching { manager.refresh("disabled-account") }.isFailure)
            assertEquals(true, runCatching { manager.reconnect("disabled-account") }.isFailure)
            assertEquals(1, authenticationCalls)
            assertEquals(0, quotaCalls)
            assertEquals(
                "secret-token-1",
                credentials.load(providerId, "disabled-account")?.accessToken,
            )

            manager.setAccountEnabled("disabled-account", true)
            assertEquals(
                QuotaErrorKind.Network,
                (manager.refresh("disabled-account") as ProviderQuotaResult.Failure).kind,
            )
            assertEquals(1, quotaCalls)
        }

    @Test
    fun `refresh state remains visible until the provider fetch finishes`() =
        runTest(UnconfinedTestDispatcher()) {
            val providerId = ProviderId("community-provider")
            val credentials = InMemoryExternalCredentialStore()
            val auth =
                ExternalProviderAuthConnector(
                    providerId,
                    credentials,
                    ExternalProviderAuthenticator { accountId ->
                        ExternalStoredCredential(providerId, accountId, "secret-token")
                    },
                )
            val fetchStarted = CompletableDeferred<Unit>()
            val finishFetch = CompletableDeferred<Unit>()
            val fetcher =
                object : ProviderQuotaFetcher {
                    override val providerId = providerId

                    override suspend fun fetch(
                        credentials: ProviderCredentials,
                    ): ProviderQuotaResult {
                        fetchStarted.complete(Unit)
                        finishFetch.await()
                        return ProviderQuotaResult.Failure(QuotaErrorKind.Network, "retry later")
                    }
                }
            val runtimes =
                ProviderRuntimeRegistry(
                    dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry(),
                    QuotaFetchers(emptyList()),
                )
            runtimes.registerExternal(auth, fetcher)
            val accounts =
                RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
            val quotas = RoomExternalQuotaRepository(db.quotaDao(), backgroundScope)
            val manager = ExternalAccountManager(accounts, runtimes, quotas)

            manager.signIn(providerId, "account-1")
            val pending = async { manager.refresh("account-1") }
            fetchStarted.await()

            assertEquals(setOf("account-1"), manager.refreshingAccountIds.value)
            finishFetch.complete(Unit)
            pending.await()
            assertEquals(emptySet(), manager.refreshingAccountIds.value)
        }

    @Test
    fun `provider account removal can be retried after a credential deletion failure`() =
        runTest(UnconfinedTestDispatcher()) {
            val providerId = ProviderId("community-provider")
            val backingStore = InMemoryExternalCredentialStore()
            val auth =
                ExternalProviderAuthConnector(
                    providerId,
                    backingStore,
                    ExternalProviderAuthenticator { accountId ->
                        ExternalStoredCredential(
                            providerId = providerId,
                            accountId = accountId,
                            accessToken = "secret-$accountId",
                        )
                    },
                )
            val quotaFetcher =
                object : ProviderQuotaFetcher {
                    override val providerId = providerId

                    override suspend fun fetch(
                        credentials: ProviderCredentials,
                    ): ProviderQuotaResult =
                        ProviderQuotaResult.Failure(QuotaErrorKind.Unknown, "not used")
                }
            val runtimes =
                ProviderRuntimeRegistry(
                    dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry(),
                    QuotaFetchers(emptyList()),
                )
            runtimes.registerExternal(auth, quotaFetcher)
            val accounts =
                RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
            val quotas = RoomExternalQuotaRepository(db.quotaDao(), backgroundScope)
            val manager =
                ExternalAccountManager(
                    accounts,
                    runtimes,
                    quotas,
                    object : ExternalCredentialStore {
                        var failOnce = true

                        override suspend fun load(
                            providerId: ProviderId,
                            accountId: String,
                        ): ExternalStoredCredential? = backingStore.load(providerId, accountId)

                        override suspend fun save(
                            credential: ExternalStoredCredential,
                            expectedRevision: Long?,
                        ): ExternalStoredCredential? =
                            backingStore.save(credential, expectedRevision)

                        override suspend fun delete(
                            providerId: ProviderId,
                            accountId: String,
                            expectedRevision: Long,
                        ): Boolean {
                            if (accountId == "account-2" && failOnce) {
                                failOnce = false
                                error("simulated secure-store failure")
                            }
                            return backingStore.delete(providerId, accountId, expectedRevision)
                        }
                    },
                )

            listOf("account-1", "account-2", "account-3").forEach { manager.signIn(providerId, it) }
            runtimes.unregister(providerId)

            assertEquals(true, runCatching { manager.removeProviderAccounts(providerId) }.isFailure)
            assertEquals(listOf("account-2", "account-3"), accounts.accounts.value.map { it.id })
            assertNull(backingStore.load(providerId, "account-1"))
            assertEquals(
                "secret-account-2",
                backingStore.load(providerId, "account-2")?.accessToken,
            )

            // The operation is intentionally idempotent: retry finishes the remaining accounts.
            manager.removeProviderAccounts(providerId)
            assertEquals(emptyList(), accounts.accounts.value)
            listOf("account-1", "account-2", "account-3").forEach { accountId ->
                assertNull(backingStore.load(providerId, accountId))
                assertEquals(emptyList(), quotas.history(accountId, "weekly").first())
            }
        }

    @Test
    fun `manager coordinates sign in refresh and local account removal`() =
        runTest(UnconfinedTestDispatcher()) {
            val providerId = ProviderId("community-provider")
            val credentialStore = InMemoryExternalCredentialStore()
            val auth =
                ExternalProviderAuthConnector(
                    providerId,
                    credentialStore,
                    ExternalProviderAuthenticator { accountId ->
                        ExternalStoredCredential(
                            providerId = providerId,
                            accountId = accountId,
                            accessToken = "secret-token",
                            providerAccountId = "remote-$accountId",
                        )
                    },
                )
            var throwForAccount: String? = null
            var quotaResult: ProviderQuotaResult =
                ProviderQuotaResult.Failure(QuotaErrorKind.Unknown, "temporary failure")
            val fetcher =
                object : ProviderQuotaFetcher {
                    override val providerId = providerId

                    override suspend fun fetch(
                        credentials: ProviderCredentials,
                    ): ProviderQuotaResult {
                        if (credentials.accountId == throwForAccount)
                            error("provider adapter failed")
                        return quotaResult
                    }
                }
            val authRegistry = ExternalProviderAuthConnectorRegistry()
            val quotaRegistry = ProviderQuotaFetcherRegistry()
            val runtimes =
                ProviderRuntimeRegistry(
                    dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry(),
                    QuotaFetchers(emptyList()),
                    quotaRegistry,
                    authRegistry,
                )
            runtimes.registerExternal(auth, fetcher)
            val accounts =
                RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
            val quotas = RoomExternalQuotaRepository(db.quotaDao(), backgroundScope)
            var unreadableCredentialPurges = 0
            val removalStore =
                object : ExternalCredentialStore {
                    override suspend fun load(
                        providerId: ProviderId,
                        accountId: String,
                    ): ExternalStoredCredential? =
                        null // Simulates a payload that cannot be decoded.

                    override suspend fun save(
                        credential: ExternalStoredCredential,
                        expectedRevision: Long?,
                    ): ExternalStoredCredential? =
                        credentialStore.save(credential, expectedRevision)

                    override suspend fun delete(
                        providerId: ProviderId,
                        accountId: String,
                        expectedRevision: Long,
                    ): Boolean = credentialStore.delete(providerId, accountId, expectedRevision)

                    override suspend fun deleteIfPresent(
                        providerId: ProviderId,
                        accountId: String,
                    ): Boolean {
                        unreadableCredentialPurges++
                        val stored = credentialStore.load(providerId, accountId) ?: return false
                        return credentialStore.delete(providerId, accountId, stored.revision)
                    }
                }
            val manager = ExternalAccountManager(accounts, runtimes, quotas, removalStore)

            val account = manager.signIn(providerId, "account-1")
            assertEquals("remote-account-1", account.label)
            assertEquals("account-1", accounts.accounts.value.single().id)
            assertEquals(
                "temporary failure",
                (manager.refresh("account-1") as ProviderQuotaResult.Failure).message,
            )
            val fetchedAt = Instant.parse("2027-01-01T12:00:00Z")
            quotaResult =
                ProviderQuotaResult.Success(
                    dev.sebastiano.headroom.quota.ProviderQuotaSnapshot(
                        providerId = providerId,
                        accountId = "account-1",
                        planLabel = "Community Pro",
                        windows =
                            listOf(
                                QuotaWindow(
                                    id = "weekly",
                                    label = "Weekly",
                                    kind = WindowKind.Weekly,
                                    usedPercent = 37.0,
                                    resetsAt = fetchedAt.plus(7.days),
                                    length = 7.days,
                                ),
                            ),
                        fetchedAt = fetchedAt,
                    ),
                )
            manager.signIn(providerId, "account-2")
            throwForAccount = "remote-account-2"
            manager.setAccountEnabled("account-1", false)
            assertEquals(setOf("account-2"), manager.refreshEnabledAccounts().keys)
            manager.setAccountEnabled("account-1", true)
            val batchResults = manager.refreshEnabledAccounts()
            assertEquals(setOf("account-1", "account-2"), batchResults.keys)
            assertEquals(
                "Community Pro",
                (batchResults.getValue("account-1") as ProviderQuotaResult.Success)
                    .snapshot
                    .planLabel,
            )
            assertEquals(
                QuotaErrorKind.Unknown,
                (batchResults.getValue("account-2") as ProviderQuotaResult.Failure).kind,
            )
            val first = quotas.accounts.value.first { it.account.id == "account-1" }
            assertEquals("Community Pro", first.snapshot?.planLabel)
            assertEquals(37.0, first.snapshot?.windows?.single()?.usedPercent)
            assertEquals("secret-token", credentialStore.load(providerId, "account-1")?.accessToken)

            // Uninstall preserves credentials for reinstall, but explicit account deletion must
            // still be possible without the provider's runtime being installed.
            runtimes.unregister(providerId)
            manager.removeProviderAccounts(providerId)
            // Every payload is unreadable here, so each of the two accounts is purged.
            assertEquals(2, unreadableCredentialPurges)
            assertEquals(emptyList(), accounts.accounts.value)
            assertNull(credentialStore.load(providerId, "account-1"))
        }

    @Test
    fun `installed runtime falls back to durable purge when credential cannot be decoded`() =
        runTest(UnconfinedTestDispatcher()) {
            val providerId = ProviderId("community-provider")
            val backingStore = InMemoryExternalCredentialStore()
            val unreadableStore =
                object : ExternalCredentialStore {
                    override suspend fun load(
                        providerId: ProviderId,
                        accountId: String,
                    ): ExternalStoredCredential? = null

                    override suspend fun save(
                        credential: ExternalStoredCredential,
                        expectedRevision: Long?,
                    ): ExternalStoredCredential? = backingStore.save(credential, expectedRevision)

                    override suspend fun delete(
                        providerId: ProviderId,
                        accountId: String,
                        expectedRevision: Long,
                    ): Boolean = false

                    override suspend fun deleteIfPresent(
                        providerId: ProviderId,
                        accountId: String,
                    ): Boolean {
                        val stored = backingStore.load(providerId, accountId) ?: return false
                        return backingStore.delete(providerId, accountId, stored.revision)
                    }
                }
            val auth =
                ExternalProviderAuthConnector(
                    providerId,
                    unreadableStore,
                    ExternalProviderAuthenticator { accountId ->
                        ExternalStoredCredential(providerId, accountId, "secret-$accountId")
                    },
                )
            val fetcher =
                object : ProviderQuotaFetcher {
                    override val providerId = providerId

                    override suspend fun fetch(
                        credentials: ProviderCredentials,
                    ): ProviderQuotaResult =
                        ProviderQuotaResult.Failure(QuotaErrorKind.Unknown, "not used")
                }
            val runtimes =
                ProviderRuntimeRegistry(
                    dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry(),
                    QuotaFetchers(emptyList()),
                )
            runtimes.registerExternal(auth, fetcher)
            val accounts =
                RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
            val quotas = RoomExternalQuotaRepository(db.quotaDao(), backgroundScope)
            val manager = ExternalAccountManager(accounts, runtimes, quotas, unreadableStore)

            manager.signIn(providerId, "account-1")
            assertEquals(
                "secret-account-1",
                backingStore.load(providerId, "account-1")?.accessToken,
            )

            manager.removeAccount("account-1")

            assertNull(backingStore.load(providerId, "account-1"))
            assertEquals(emptyList(), accounts.accounts.value)
            assertEquals(emptyList(), quotas.history("account-1", "weekly").first())
        }

    @Test
    fun `removal waits for in-flight sign in and prevents account resurrection`() =
        runTest(UnconfinedTestDispatcher()) {
            val providerId = ProviderId("community-provider")
            val store = InMemoryExternalCredentialStore()
            val authenticationStarted = CompletableDeferred<Unit>()
            val finishAuthentication = CompletableDeferred<Unit>()
            val auth =
                ExternalProviderAuthConnector(
                    providerId,
                    store,
                    ExternalProviderAuthenticator { accountId ->
                        authenticationStarted.complete(Unit)
                        finishAuthentication.await()
                        ExternalStoredCredential(providerId, accountId, "secret-$accountId")
                    },
                )
            val fetcher =
                object : ProviderQuotaFetcher {
                    override val providerId = providerId

                    override suspend fun fetch(
                        credentials: ProviderCredentials,
                    ): ProviderQuotaResult =
                        ProviderQuotaResult.Failure(QuotaErrorKind.Unknown, "not used")
                }
            val runtimes =
                ProviderRuntimeRegistry(
                    dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry(),
                    QuotaFetchers(emptyList()),
                )
            runtimes.registerExternal(auth, fetcher)
            val accounts =
                RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
            val quotas = RoomExternalQuotaRepository(db.quotaDao(), backgroundScope)
            val manager = ExternalAccountManager(accounts, runtimes, quotas, store)

            val signIn = async { manager.signIn(providerId, "account-race") }
            authenticationStarted.await()
            val removal = async { manager.removeAccount("account-race") }
            finishAuthentication.complete(Unit)

            signIn.await()
            removal.await()

            assertNull(store.load(providerId, "account-race"))
            assertEquals(emptyList(), accounts.accounts.value)
        }

    @Test
    fun `provider removal waits for in-flight sign in and removes its account`() =
        runTest(UnconfinedTestDispatcher()) {
            val providerId = ProviderId("community-provider")
            val store = InMemoryExternalCredentialStore()
            val authenticationStarted = CompletableDeferred<Unit>()
            val finishAuthentication = CompletableDeferred<Unit>()
            val auth =
                ExternalProviderAuthConnector(
                    providerId,
                    store,
                    ExternalProviderAuthenticator { accountId ->
                        authenticationStarted.complete(Unit)
                        finishAuthentication.await()
                        ExternalStoredCredential(providerId, accountId, "secret-$accountId")
                    },
                )
            val fetcher =
                object : ProviderQuotaFetcher {
                    override val providerId = providerId

                    override suspend fun fetch(
                        credentials: ProviderCredentials,
                    ): ProviderQuotaResult =
                        ProviderQuotaResult.Failure(QuotaErrorKind.Unknown, "not used")
                }
            val runtimes =
                ProviderRuntimeRegistry(
                    dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry(),
                    QuotaFetchers(emptyList()),
                )
            runtimes.registerExternal(auth, fetcher)
            val accounts =
                RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
            val quotas = RoomExternalQuotaRepository(db.quotaDao(), backgroundScope)
            val manager = ExternalAccountManager(accounts, runtimes, quotas, store)

            val signIn = async { manager.signIn(providerId, "provider-removal-race") }
            authenticationStarted.await()
            val removal = async { manager.removeProviderAccounts(providerId) }
            finishAuthentication.complete(Unit)

            signIn.await()
            removal.await()

            assertNull(store.load(providerId, "provider-removal-race"))
            assertEquals(emptyList(), accounts.accounts.value)
        }

    @Test
    fun `late quota success or failure cannot recreate a removed account`() =
        runTest(UnconfinedTestDispatcher()) {
            val providerId = ProviderId("community-provider")
            val store = InMemoryExternalCredentialStore()
            val fetchStarted = CompletableDeferred<String>()
            val finishFetch = CompletableDeferred<ProviderQuotaResult>()
            val auth =
                ExternalProviderAuthConnector(
                    providerId,
                    store,
                    ExternalProviderAuthenticator { accountId ->
                        ExternalStoredCredential(providerId, accountId, "secret-$accountId")
                    },
                )
            val fetcher =
                object : ProviderQuotaFetcher {
                    override val providerId = providerId

                    override suspend fun fetch(
                        credentials: ProviderCredentials,
                    ): ProviderQuotaResult {
                        fetchStarted.complete(checkNotNull(credentials.accountId))
                        return finishFetch.await()
                    }
                }
            val runtimes =
                ProviderRuntimeRegistry(
                    dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry(),
                    QuotaFetchers(emptyList()),
                )
            runtimes.registerExternal(auth, fetcher)
            val accounts =
                RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
            val quotas = RoomExternalQuotaRepository(db.quotaDao(), backgroundScope)
            val manager = ExternalAccountManager(accounts, runtimes, quotas, store)
            val fetchedAt = Instant.parse("2027-01-01T12:00:00Z")

            manager.signIn(providerId, "late-success")
            val successfulRefresh = async { manager.refresh("late-success") }
            assertEquals("late-success", fetchStarted.await())
            manager.removeAccount("late-success")
            finishFetch.complete(
                ProviderQuotaResult.Success(
                    dev.sebastiano.headroom.quota.ProviderQuotaSnapshot(
                        providerId = providerId,
                        accountId = "late-success",
                        planLabel = "Pro",
                        windows =
                            listOf(
                                QuotaWindow(
                                    id = "weekly",
                                    label = "Weekly",
                                    kind = WindowKind.Weekly,
                                    usedPercent = 51.0,
                                    resetsAt = fetchedAt.plus(7.days),
                                    length = 7.days,
                                ),
                            ),
                        fetchedAt = fetchedAt,
                    ),
                ),
            )
            successfulRefresh.await()
            assertEquals(emptyList(), accounts.accounts.value)
            assertEquals(emptyList(), quotas.history("late-success", "weekly").first())

            // A late failure must also be harmless: recordFailure must not recreate metadata.
            manager.signIn(providerId, "late-failure")
            val secondFetchStarted = CompletableDeferred<String>()
            val secondFinishFetch = CompletableDeferred<ProviderQuotaResult>()
            val failureFetcher =
                object : ProviderQuotaFetcher {
                    override val providerId = providerId

                    override suspend fun fetch(
                        credentials: ProviderCredentials,
                    ): ProviderQuotaResult {
                        secondFetchStarted.complete(checkNotNull(credentials.accountId))
                        return secondFinishFetch.await()
                    }
                }
            runtimes.unregister(providerId)
            runtimes.registerExternal(auth, failureFetcher)
            val failedRefresh = async { manager.refresh("late-failure") }
            assertEquals("late-failure", secondFetchStarted.await())
            manager.removeAccount("late-failure")
            secondFinishFetch.complete(ProviderQuotaResult.Failure(QuotaErrorKind.Auth, "expired"))
            failedRefresh.await()
            assertEquals(emptyList(), accounts.accounts.value)
            assertEquals(emptyList(), quotas.history("late-failure", "weekly").first())
        }

    @Test
    fun `duplicate sign in does not overwrite or delete the existing account credential`() =
        runTest(UnconfinedTestDispatcher()) {
            val providerId = ProviderId("community-provider")
            val store = InMemoryExternalCredentialStore()
            var authenticationCalls = 0
            val auth =
                ExternalProviderAuthConnector(
                    providerId,
                    store,
                    ExternalProviderAuthenticator { accountId ->
                        authenticationCalls++
                        ExternalStoredCredential(
                            providerId,
                            accountId,
                            "secret-$authenticationCalls",
                        )
                    },
                )
            val fetcher =
                object : ProviderQuotaFetcher {
                    override val providerId = providerId

                    override suspend fun fetch(
                        credentials: ProviderCredentials,
                    ): ProviderQuotaResult =
                        ProviderQuotaResult.Failure(QuotaErrorKind.Unknown, "not used")
                }
            val runtimes =
                ProviderRuntimeRegistry(
                    dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry(),
                    QuotaFetchers(emptyList()),
                )
            runtimes.registerExternal(auth, fetcher)
            val accounts =
                RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
            val quotas = RoomExternalQuotaRepository(db.quotaDao(), backgroundScope)
            val manager = ExternalAccountManager(accounts, runtimes, quotas, store)

            manager.signIn(providerId, "existing-account")
            val original = store.load(providerId, "existing-account")
            assertEquals("secret-1", original?.accessToken)

            assertEquals(
                true,
                runCatching { manager.signIn(providerId, "existing-account") }.isFailure,
            )

            assertEquals(1, authenticationCalls)
            assertEquals(original, store.load(providerId, "existing-account"))
            assertEquals(listOf("existing-account"), accounts.accounts.value.map { it.id })
        }
}
