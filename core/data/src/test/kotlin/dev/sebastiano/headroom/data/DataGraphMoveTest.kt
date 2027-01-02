package dev.sebastiano.headroom.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.sebastiano.headroom.auth.CredentialKind
import dev.sebastiano.headroom.auth.InMemoryTokenStore
import dev.sebastiano.headroom.auth.TokenSet
import dev.sebastiano.headroom.hub.accounts.FileMoveStore
import dev.sebastiano.headroom.hub.accounts.MovePhase
import dev.sebastiano.headroom.hub.accounts.SavedMove
import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.QuotaResult
import dev.sebastiano.headroom.quota.ProviderCredentials
import dev.sebastiano.headroom.quota.QuotaFetcher
import dev.sebastiano.headroom.quota.QuotaFetchers
import java.io.File
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The data layer while its accounts are on their way to a hub. */
@RunWith(RobolectricTestRunner::class)
class DataGraphMoveTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = File(context.noBackupFilesDir, "move.json")
    private val fetcher =
        object : QuotaFetcher {
            var calls = 0

            override val provider = Provider.Claude

            override suspend fun fetch(credentials: ProviderCredentials): QuotaResult {
                calls++
                return QuotaResult.Failure(QuotaErrorKind.Network, "No network")
            }
        }
    private val tokens = TokenSet(Provider.Claude, CredentialKind.OAuth, "token", "refresh", null)
    private var graph: DataGraph? = null

    private fun TestScope.open(): DataGraph =
        DataGraph(
                context,
                backgroundScope,
                tokenStore = InMemoryTokenStore(),
                quotaFetchers = QuotaFetchers(listOf(fetcher)),
                hubContext = backgroundScope.coroutineContext,
            )
            .also { graph = it }

    @AfterTest
    fun close() {
        graph?.close()
        file.delete()
    }

    @Test
    fun `data graph exposes runtime replacement and removal without deleting credentials`() =
        runTest {
            val graph = open()
            val originalAuth = graph.providerRuntime[Provider.Claude].auth
            val replacementAuth =
                dev.sebastiano.headroom.auth.ProviderAuthConnector(
                    Provider.Claude,
                    graph.authMethods,
                    graph.tokenStore,
                    graph.credentialProvider,
                )
            val replacementQuota =
                object : QuotaFetcher {
                    override val provider = Provider.Claude

                    override suspend fun fetch(credentials: ProviderCredentials): QuotaResult =
                        QuotaResult.Failure(QuotaErrorKind.Network, "Replacement test")
                }
            val persisted =
                graph.providerRuntime[Provider.Claude].persist(
                    "dynamic-account",
                    tokens,
                    expectedRevision = null,
                )

            val previous = graph.replaceProviderRuntime(replacementAuth, replacementQuota)

            assertEquals(originalAuth, previous?.auth)
            assertEquals(replacementAuth, graph.providerRuntime[Provider.Claude].auth)
            assertEquals(
                "token",
                graph.providerRuntime[Provider.Claude].restore("dynamic-account")?.accessToken,
            )

            val removed = graph.removeProviderRuntime(Provider.Claude.id)

            assertEquals(replacementAuth, removed?.auth)
            assertEquals(null, graph.providerRuntime.getById(Provider.Claude.id))
            assertEquals(
                persisted?.accessToken,
                graph.tokenStore.load("dynamic-account")?.accessToken,
            )
        }

    @Test
    fun `data graph registers removed runtime again and reports capability availability`() =
        runTest {
            val graph = open()
            val auth = graph.providerRuntime[Provider.Claude].auth
            val quota =
                object : QuotaFetcher {
                    override val provider = Provider.Claude

                    override suspend fun fetch(credentials: ProviderCredentials): QuotaResult =
                        QuotaResult.Failure(QuotaErrorKind.Network, "Reinstalled test")
                }
            val credential =
                graph.providerRuntime[Provider.Claude].persist(
                    "reinstalled-account",
                    tokens,
                    expectedRevision = null,
                )

            graph.removeProviderRuntime(Provider.Claude.id)
            assertEquals(false, graph.providerRuntimeAvailability(Provider.Claude.id).isReady)
            assertEquals(
                false,
                graph.providerRuntimeAvailability(Provider.Claude.id).hasAuthentication,
            )
            assertEquals(false, graph.providerRuntimeAvailability(Provider.Claude.id).hasQuota)

            graph.registerProviderRuntime(auth, quota)

            val availability = graph.providerRuntimeAvailability(Provider.Claude.id)
            assertEquals(true, availability.isReady)
            assertEquals(true, availability.hasAuthentication)
            assertEquals(true, availability.hasQuota)
            val descriptor = graph.providerRuntimeDescriptor(Provider.Claude.id)
            assertEquals(Provider.Claude.id, descriptor?.metadata?.id)
            assertEquals(Provider.Claude.displayName, descriptor?.metadata?.displayName)
            assertEquals(true, descriptor?.availability?.isReady)
            assertEquals(
                1,
                graph.providerRuntimeDescriptors().count {
                    it.metadata.id == Provider.Claude.id
                },
            )
            assertEquals(
                credential?.accessToken,
                graph.providerRuntime[Provider.Claude].restore("reinstalled-account")?.accessToken,
            )
            assertFailsWith<IllegalArgumentException> {
                graph.registerProviderRuntime(auth, quota)
            }
        }

    @Test
    fun `without a move the app signs in and syncs`() = runTest {
        val graph = open()
        graph.saveSignIn { complete(tokens) }
        assertEquals(1, fetcher.calls)
        graph.repository.refresh()
        assertEquals(2, fetcher.calls)
    }

    @Test
    fun `nothing contacts a provider after a restart during a move`() = runTest {
        FileMoveStore(file.toOkioPath()).save(SavedMove(MovePhase.CommitPending, "id", "hub"))
        val graph = open()
        graph.repository.refresh()
        assertFailsWith<IOException> { graph.saveSignIn { complete(tokens) } }
        assertEquals(0, fetcher.calls)
        assertFalse(graph.accountMoves.canLeaveHub)
    }
}
