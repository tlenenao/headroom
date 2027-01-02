package dev.sebastiano.headroom.data.db

import dev.sebastiano.headroom.model.ExternalAccount
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.model.QuotaBalance
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.QuotaWindow
import dev.sebastiano.headroom.model.WindowKind
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

class RoomExternalQuotaRepositoryTest {
    private val db = inMemoryDatabase()

    @AfterTest fun tearDown() = db.close()

    @Test
    fun `external snapshots and history persist in shared room tables`() =
        runTest(UnconfinedTestDispatcher()) {
            val provider = ProviderId("community-provider")
            val accounts =
                RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
            accounts.addAccount(ExternalAccount("external-1", provider, "user@example.test"))
            val now = Instant.parse("2027-01-01T12:00:00Z")
            val repository =
                RoomExternalQuotaRepository(
                    db.quotaDao(),
                    backgroundScope,
                    clock = { now },
                )
            val window =
                QuotaWindow(
                    id = "weekly",
                    label = "Weekly",
                    kind = WindowKind.Weekly,
                    usedPercent = 42.0,
                    resetsAt = now.plus(7.days),
                    length = 7.days,
                )
            repository.storeSnapshot(
                dev.sebastiano.headroom.model.ExternalQuotaSnapshot(
                    providerId = provider,
                    accountId = "external-1",
                    planLabel = "Pro",
                    windows = listOf(window),
                    fetchedAt = now,
                    balance = QuotaBalance(12.5, "credits"),
                ),
            )

            val state = repository.accounts.first().single()
            assertEquals(provider, state.account.providerId)
            assertEquals("Pro", state.snapshot?.planLabel)
            assertEquals(12.5, state.snapshot?.balance?.amount)
            assertEquals(42.0, state.snapshot?.windows?.single()?.usedPercent)
            assertEquals(
                listOf(42.0),
                repository.history("external-1", "weekly").first().map { it.usedPercent },
            )

            // Explicit account deletion must remove snapshots and the separately stored history.
            accounts.removeAccount("external-1")
            assertEquals(emptyList(), repository.accounts.first())
            assertEquals(emptyList(), repository.history("external-1", "weekly").first())
        }

    @Test
    fun `external quota errors persist and snapshots reject provider mismatch`() =
        runTest(UnconfinedTestDispatcher()) {
            val provider = ProviderId("community-provider")
            val accounts =
                RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
            accounts.addAccount(ExternalAccount("external-1", provider, "user@example.test"))
            val repository = RoomExternalQuotaRepository(db.quotaDao(), backgroundScope)
            repository.recordFailure("external-1", QuotaErrorKind.Auth)
            assertEquals(QuotaErrorKind.Auth, repository.accounts.first().single().lastError)

            val other = ProviderId("different-provider")
            val snapshot =
                dev.sebastiano.headroom.model.ExternalQuotaSnapshot(
                    providerId = other,
                    accountId = "external-1",
                    planLabel = null,
                    windows = emptyList(),
                    fetchedAt = Instant.parse("2027-01-01T12:00:00Z"),
                )
            assertEquals(
                true,
                runCatching { repository.storeSnapshot(snapshot) }.isFailure,
            )
            assertNull(repository.accounts.first().single().snapshot)
        }
}
