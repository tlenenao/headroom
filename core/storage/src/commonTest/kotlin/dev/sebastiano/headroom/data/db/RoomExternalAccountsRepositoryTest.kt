package dev.sebastiano.headroom.data.db

import dev.sebastiano.headroom.model.ExternalAccount
import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.ProviderId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

class RoomExternalAccountsRepositoryTest {
    private val db = inMemoryDatabase()

    @AfterTest fun tearDown() = db.close()

    @Test
    fun `external accounts persist independently of built in account projections`() =
        runTest(UnconfinedTestDispatcher()) {
            val dao = db.quotaDao()
            val order = db.accountOrderDao()
            val repo = RoomExternalAccountsRepository(dao, order, backgroundScope)
            val provider = ProviderId("community-provider")

            order.insertAccountLast(
                AccountEntity(
                    id = "claude-1",
                    provider = Provider.Claude.id,
                    label = "claude@example.test",
                    planLabel = null,
                    fetchedAtEpochMs = null,
                    lastError = null,
                ),
            )
            repo.addAccount(ExternalAccount("ext-1", provider, "first@example.test"))
            repo.addAccount(ExternalAccount("ext-2", provider, "second@example.test"))

            assertEquals(listOf("ext-1", "ext-2"), repo.accounts.first().map { it.id })
            assertEquals("community-provider", repo.accounts.first().first().providerId.value)
            assertEquals(listOf("claude-1", "ext-1", "ext-2"), dao.accounts().map { it.id })
            assertTrue(repo.accounts.first().none { it.providerId.value == Provider.Claude.id })
        }

    @Test
    fun `external account lifecycle supports naming enabled default selection and removal`() =
        runTest(UnconfinedTestDispatcher()) {
            val repo =
                RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
            val provider = ProviderId("community-provider")
            repo.addAccount(ExternalAccount("one", provider, "one@example.test"))
            repo.addAccount(ExternalAccount("two", provider, "two@example.test"))

            repo.renameAccount("one", "Personal")
            repo.relabelAccount("one", "new@example.test")
            repo.setDefaultAccount(provider, "one")
            assertEquals("Personal", repo.accounts.first().first { it.id == "one" }.nickname)
            assertEquals("new@example.test", repo.accounts.first().first { it.id == "one" }.label)
            assertEquals("one", repo.selectAccount(provider)?.id)

            repo.setAccountEnabled("one", false)
            assertEquals("two", repo.selectAccount(provider)?.id)
            assertNull(repo.selectAccount(provider, "one"))
            assertTrue(runCatching { repo.setDefaultAccount(provider, "one") }.isFailure)

            repo.removeAccount("one")
            assertEquals(listOf("two"), repo.accounts.first().map { it.id })
            assertNull(db.quotaDao().account("one"))
        }

    @Test
    fun `adding an external account cannot overwrite an existing account id`() =
        runTest(UnconfinedTestDispatcher()) {
            val repo =
                RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
            db.accountOrderDao()
                .insertAccountLast(
                    AccountEntity(
                        id = "shared-id",
                        provider = Provider.Claude.id,
                        label = "claude@example.test",
                        planLabel = null,
                        fetchedAtEpochMs = null,
                        lastError = null,
                    ),
                )
            assertTrue(
                runCatching {
                    repo.addAccount(
                        ExternalAccount(
                            "shared-id",
                            ProviderId("community-provider"),
                            "external@example.test",
                        ),
                    )
                }
                    .isFailure,
            )
            val stored = db.quotaDao().account("shared-id")
            assertEquals(Provider.Claude.id, stored?.provider)
            assertEquals("claude@example.test", stored?.label)
        }

    @Test
    fun `external repository rejects built in provider identities and built in account mutations`() =
        runTest(UnconfinedTestDispatcher()) {
            val repo =
                RoomExternalAccountsRepository(db.quotaDao(), db.accountOrderDao(), backgroundScope)
            assertTrue(
                runCatching {
                    ExternalAccount("bad", ProviderId(Provider.Claude.id), "bad@example.test")
                }
                    .isFailure,
            )

            db.accountOrderDao()
                .insertAccountLast(
                    AccountEntity(
                        id = "claude-1",
                        provider = Provider.Claude.id,
                        label = "claude@example.test",
                        planLabel = null,
                        fetchedAtEpochMs = null,
                        lastError = null,
                    ),
                )
            assertTrue(runCatching { repo.removeAccount("claude-1") }.isFailure)
            assertTrue(runCatching { repo.renameAccount("claude-1", "Oops") }.isFailure)
            assertFalse(repo.accounts.first().any { it.id == "claude-1" })
        }
}
