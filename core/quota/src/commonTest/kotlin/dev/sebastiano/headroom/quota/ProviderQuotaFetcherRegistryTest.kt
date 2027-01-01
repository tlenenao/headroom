package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.model.QuotaErrorKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertFailsWith

class ProviderQuotaFetcherRegistryTest {
    @Test
    fun `external provider ids register and resolve without built in enum values`() {
        val registry = ProviderQuotaFetcherRegistry()
        val fetcher = TestFetcher(ProviderId("my-provider"))

        registry.register(fetcher)

        assertSame(fetcher, registry.get(ProviderId("my-provider")))
        assertSame(fetcher, registry.getById("my-provider"))
        assertNull(registry.getById("not a valid id"))
        assertEquals(listOf(fetcher), registry.all())
    }

    @Test
    fun `duplicate ids are rejected and do not replace the original fetcher`() {
        val original = TestFetcher(ProviderId("custom-ai"))
        val registry = ProviderQuotaFetcherRegistry(listOf(original))

        assertFailsWith<IllegalArgumentException> {
            registry.register(TestFetcher(ProviderId("custom-ai")))
        }

        assertSame(original, registry.get(ProviderId("custom-ai")))
    }

    @Test
    fun `unregister removes only the selected quota fetcher`() {
        val first = TestFetcher(ProviderId("provider-one"))
        val second = TestFetcher(ProviderId("provider-two"))
        val registry = ProviderQuotaFetcherRegistry(listOf(first, second))

        assertSame(first, registry.unregister(first.providerId))
        assertNull(registry.get(first.providerId))
        assertSame(second, registry.get(second.providerId))
    }

    private class TestFetcher(
        override val providerId: ProviderId,
    ) : ProviderQuotaFetcher {
        override suspend fun fetch(credentials: ProviderCredentials): ProviderQuotaResult =
            ProviderQuotaResult.Failure(QuotaErrorKind.Access, "No test endpoint")
    }
}
