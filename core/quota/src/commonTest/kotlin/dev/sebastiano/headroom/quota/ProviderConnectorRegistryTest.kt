package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.model.QuotaResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

class ProviderConnectorRegistryTest {
    @Test
    fun `connectors can be registered and resolved by stable provider id`() {
        val registry = ProviderConnectorRegistry()
        val museWeb = TestConnector(Provider.MuseWeb)
        val museCode = TestConnector(Provider.Muse)

        registry.register(museWeb)
        registry.register(museCode)

        assertSame(museWeb, registry[Provider.MuseWeb])
        assertSame(museWeb, registry.getById("muse-web"))
        assertSame(museWeb, registry.getById(ProviderId("muse-web")))
        assertSame(museCode, registry[Provider.Muse])
        assertEquals(setOf("muse-web", "muse"), registry.all().map { it.metadata.id }.toSet())
    }

    @Test
    fun `unregister removes only the selected connector and permits registration again`() {
        val registry = ProviderConnectorRegistry()
        val museWeb = TestConnector(Provider.MuseWeb)
        val museCode = TestConnector(Provider.Muse)
        registry.register(museWeb)
        registry.register(museCode)

        assertSame(museWeb, registry.unregister(ProviderId("muse-web")))
        assertNull(registry.getOrNull(Provider.MuseWeb))
        assertSame(museCode, registry[Provider.Muse])
        assertNull(registry.unregister("missing"))
        assertNull(registry.unregister("not a valid id"))

        val replacement = TestConnector(Provider.MuseWeb)
        registry.register(replacement)
        assertSame(replacement, registry[Provider.MuseWeb])
    }

    @Test
    fun `registry rejects a duplicate provider without replacing the original`() {
        val original = TestConnector(Provider.MuseWeb)
        val registry = ProviderConnectorRegistry(listOf(original))

        assertFailsWith<IllegalArgumentException> {
            registry.register(TestConnector(Provider.MuseWeb))
        }

        assertSame(original, registry[Provider.MuseWeb])
        assertEquals(1, registry.all().size)
    }

    @Test
    fun `registry rejects connector ids that do not match persisted provider ids`() {
        val registry = ProviderConnectorRegistry()
        val invalid = TestConnector(Provider.MuseWeb, id = Provider.Muse.id)

        assertFailsWith<IllegalArgumentException> { registry.register(invalid) }
        assertEquals(emptyList(), registry.all())
    }

    @Test
    fun `registry rejects a fetcher targeting a different provider`() {
        val registry = ProviderConnectorRegistry()
        val invalid = TestConnector(Provider.MuseWeb, fetcherProvider = Provider.Muse)

        assertFailsWith<IllegalArgumentException> { registry.register(invalid) }
        assertEquals(emptyList(), registry.all())
    }

    private class TestConnector(
        override val provider: Provider,
        id: String = provider.id,
        fetcherProvider: Provider = provider,
    ) : ProviderConnector {
        override val metadata =
            ProviderConnectorMetadata(
                id = id,
                displayName = provider.displayName,
                authenticationMethods = setOf(ProviderAuthenticationMethod.WebSession),
            )
        override val quotaFetcher: QuotaFetcher = TestFetcher(fetcherProvider)
    }

    private class TestFetcher(override val provider: Provider) : QuotaFetcher {
        override suspend fun fetch(credentials: ProviderCredentials): QuotaResult =
            error("Registry tests must not perform quota requests")
    }
}
