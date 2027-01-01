package dev.sebastiano.headroom.data.account

import dev.sebastiano.headroom.auth.AuthMethods
import dev.sebastiano.headroom.auth.InMemoryTokenStore
import dev.sebastiano.headroom.auth.ProviderAuthConnector
import dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry
import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.QuotaResult
import dev.sebastiano.headroom.quota.ProviderAuthenticationMethod
import dev.sebastiano.headroom.quota.ProviderCredentials
import dev.sebastiano.headroom.quota.QuotaFetcher
import dev.sebastiano.headroom.quota.QuotaFetchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame

class ProviderRuntimeRegistryTest {
    @Test
    fun `runtime registry composes every real auth and quota connector by stable id`() {
        val auth = AuthMethods(http = { error("No network expected") })
            .connectorRegistry(InMemoryTokenStore())
        val quotas = QuotaFetchers(Provider.entries.map(::NoOpFetcher))

        val registry = ProviderRuntimeRegistry(auth, quotas)

        assertEquals(Provider.entries.map { it.id }.toSet(), registry.all().map { it.metadata.id }.toSet())
        assertSame(auth.get(Provider.MuseWeb), registry[Provider.MuseWeb].auth)
        assertSame(auth.get(Provider.Muse), registry.getById("muse")?.auth)
        assertSame(quotas.get(Provider.Grok), registry[Provider.Grok].quotaFetcher)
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
    fun `runtime registry rejects missing quota connector instead of advertising partial provider`() {
        val auth = AuthMethods(http = { error("No network expected") })
            .connectorRegistry(InMemoryTokenStore())
        val quotas = QuotaFetchers(Provider.entries.dropLast(1).map(::NoOpFetcher))

        assertFailsWith<IllegalArgumentException> { ProviderRuntimeRegistry(auth, quotas) }
    }

    @Test
    fun `runtime registry rejects quota connector without matching authentication connector`() {
        val methods = AuthMethods(http = { error("No network expected") })
        val store = InMemoryTokenStore()
        val auth =
            ProviderAuthConnectorRegistry(
                Provider.entries.dropLast(1).map { ProviderAuthConnector(it, methods, store) },
            )
        val quotas = QuotaFetchers(Provider.entries.map(::NoOpFetcher))

        assertNotNull(quotas.getOrNull(Provider.MuseWeb))
        assertFailsWith<IllegalArgumentException> { ProviderRuntimeRegistry(auth, quotas) }
    }

    private fun runtimeRegistry(): ProviderRuntimeRegistry =
        ProviderRuntimeRegistry(
            AuthMethods(http = { error("No network expected") })
                .connectorRegistry(InMemoryTokenStore()),
            QuotaFetchers(Provider.entries.map(::NoOpFetcher)),
        )

    private class NoOpFetcher(override val provider: Provider) : QuotaFetcher {
        override suspend fun fetch(credentials: ProviderCredentials): QuotaResult =
            QuotaResult.Failure(QuotaErrorKind.Unknown, "Not invoked by registry test")
    }
}
