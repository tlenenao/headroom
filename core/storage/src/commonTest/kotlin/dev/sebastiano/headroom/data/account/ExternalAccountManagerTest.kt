package dev.sebastiano.headroom.data.account

import dev.sebastiano.headroom.auth.ExternalProviderAuthConnector
import dev.sebastiano.headroom.auth.ExternalProviderAuthConnectorRegistry
import dev.sebastiano.headroom.auth.ExternalProviderAuthenticator
import dev.sebastiano.headroom.auth.ExternalStoredCredential
import dev.sebastiano.headroom.auth.InMemoryExternalCredentialStore
import dev.sebastiano.headroom.data.db.RoomExternalAccountsRepository
import dev.sebastiano.headroom.data.db.RoomExternalQuotaRepository
import dev.sebastiano.headroom.data.db.inMemoryDatabase
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.quota.ProviderCredentials
import dev.sebastiano.headroom.quota.ProviderQuotaFetcher
import dev.sebastiano.headroom.quota.ProviderQuotaFetcherRegistry
import dev.sebastiano.headroom.quota.ProviderQuotaResult
import dev.sebastiano.headroom.quota.QuotaFetchers
import dev.sebastiano.headroom.model.QuotaErrorKind
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

class ExternalAccountManagerTest {
    private val db = inMemoryDatabase()

    @AfterTest
    fun tearDown() = db.close()

    @Test
    fun `manager coordinates sign in refresh and local account removal`() = runTest(UnconfinedTestDispatcher()) {
        val providerId = ProviderId("community-provider")
        val credentialStore = InMemoryExternalCredentialStore()
        val auth = ExternalProviderAuthConnector(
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
        val fetcher = object : ProviderQuotaFetcher {
            override val providerId = providerId
            override suspend fun fetch(credentials: ProviderCredentials): ProviderQuotaResult =
                ProviderQuotaResult.Failure(QuotaErrorKind.Unknown, credentials.accountId.orEmpty())
        }
        val authRegistry = ExternalProviderAuthConnectorRegistry()
        val quotaRegistry = ProviderQuotaFetcherRegistry()
        val runtimes = ProviderRuntimeRegistry(
            dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry(),
            QuotaFetchers(emptyList()),
            quotaRegistry,
            authRegistry,
        )
        runtimes.registerExternal(auth, fetcher)
        val accounts = RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
        val quotas = RoomExternalQuotaRepository(db.quotaDao(), backgroundScope)
        val manager = ExternalAccountManager(accounts, runtimes, quotas)

        val account = manager.signIn(providerId, "account-1")
        assertEquals("remote-account-1", account.label)
        assertEquals("account-1", accounts.accounts.value.single().id)
        assertEquals("remote-account-1", (manager.refresh("account-1") as ProviderQuotaResult.Failure).message)
        assertEquals("secret-token", credentialStore.load(providerId, "account-1")?.accessToken)

        manager.removeAccount("account-1")
        assertEquals(emptyList(), accounts.accounts.value)
        assertNull(credentialStore.load(providerId, "account-1"))
    }
}
