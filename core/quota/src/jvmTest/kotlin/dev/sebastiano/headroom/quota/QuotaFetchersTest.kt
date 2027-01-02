package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.model.providerId
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class QuotaFetchersTest {

    @Test
    fun `the default registry has a fetcher for every provider`() {
        val fetchers = QuotaFetchers.create(FakeQuotaHttpClient { QuotaHttpResponse(500) })

        for (provider in Provider.entries) {
            assertEquals(provider, fetchers[provider].provider)
        }
        assertTrue(fetchers.getOrNull(Provider.MuseWeb) != null)
    }

    @Test
    fun `the JetBrains fetcher writes its diagnostics to the given log`() = runTest {
        val lines = mutableListOf<String>()
        val client = FakeQuotaHttpClient {
            QuotaHttpResponse(200, body = fixture("jetbrains/auth_test.json"))
        }
        val fetchers = QuotaFetchers.create(client, FIXED_CLOCK, jetBrainsLog = { lines += it })

        fetchers[Provider.JetBrains].fetch(ProviderCredentials(accessToken = "token"))

        assertTrue(lines.isNotEmpty())
    }

    @Test
    fun `returns the fetcher registered for a provider`() {
        val claude = ClaudeQuotaFetcher(FakeQuotaHttpClient { QuotaHttpResponse(500) })

        val fetchers = QuotaFetchers(listOf(claude))

        assertSame(claude, fetchers[Provider.Claude])
        assertSame(claude, fetchers.getById("claude"))
        assertSame(claude, fetchers.getById(ProviderId("claude")))
        assertEquals(null, fetchers.getById("not-installed"))
        assertEquals(null, fetchers.getOrNull(Provider.Codex))
    }

    @Test
    fun `provider ids reject unstable or ambiguous identifiers`() {
        assertEquals("muse-web", ProviderId("muse-web").value)
        assertFailsWith<IllegalArgumentException> { ProviderId("") }
        assertFailsWith<IllegalArgumentException> { ProviderId("Muse") }
        assertFailsWith<IllegalArgumentException> { ProviderId("muse web") }
        assertFailsWith<IllegalArgumentException> { ProviderId("../muse") }
    }

    @Test
    fun `built in providers expose stable typed identities`() {
        assertEquals(Provider.entries.map { it.id }, Provider.entries.map { it.providerId.value })
    }

    @Test
    fun `rejects two fetchers for the same provider`() {
        val client = FakeQuotaHttpClient { QuotaHttpResponse(500) }

        assertFailsWith<IllegalArgumentException> {
            QuotaFetchers(listOf(ClaudeQuotaFetcher(client), ClaudeQuotaFetcher(client)))
        }
    }

    @Test
    fun `default connectors expose stable metadata and real auth methods`() {
        val registry =
            QuotaFetchers.create(FakeQuotaHttpClient { QuotaHttpResponse(500) }).connectors

        assertEquals(
            Provider.entries.map { it.id }.toSet(),
            registry.all().map { it.metadata.id }.toSet(),
        )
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
        assertEquals("Muse Code", registry.getById("muse")?.metadata?.displayName)
        assertEquals("Muse", registry.getById("muse-web")?.metadata?.displayName)
    }

    @Test
    fun `connectors can be registered and removed independently`() {
        val client = FakeQuotaHttpClient { QuotaHttpResponse(500) }
        val claude = ClaudeQuotaFetcher(client)
        val registry = ProviderConnectorRegistry()
        val connector =
            object : ProviderConnector {
                override val provider = Provider.Claude
                override val quotaFetcher: QuotaFetcher = claude
                override val metadata =
                    ProviderConnectorMetadata(
                        id = "claude",
                        displayName = "Claude",
                        authenticationMethods = setOf(ProviderAuthenticationMethod.BrowserOAuth),
                    )
            }

        registry.register(connector)
        assertSame(connector, registry[Provider.Claude])
        assertSame(connector, registry.getById("claude"))
        assertSame(connector, registry.unregister("claude"))
        assertEquals(null, registry.getOrNull(Provider.Claude))
    }

    @Test
    fun `registry rejects mismatched ids providers and duplicate registrations`() {
        val client = FakeQuotaHttpClient { QuotaHttpResponse(500) }
        val fetcher = ClaudeQuotaFetcher(client)
        fun connector(id: String = "claude") =
            object : ProviderConnector {
                override val provider = Provider.Claude
                override val quotaFetcher: QuotaFetcher = fetcher
                override val metadata =
                    ProviderConnectorMetadata(
                        id = id,
                        displayName = "Claude",
                        authenticationMethods = setOf(ProviderAuthenticationMethod.BrowserOAuth),
                    )
            }
        assertFailsWith<IllegalArgumentException> {
            ProviderConnectorRegistry(listOf(connector("wrong")))
        }
        val registry = ProviderConnectorRegistry(listOf(connector()))
        assertFailsWith<IllegalArgumentException> { registry.register(connector()) }
    }

    @Test
    fun `fails clearly for a provider without a fetcher`() {
        val fetchers = QuotaFetchers(emptyList<QuotaFetcher>())

        assertFailsWith<NoSuchElementException> { fetchers[Provider.Grok] }
    }
}
