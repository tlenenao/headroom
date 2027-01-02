package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.ProviderId
import kotlin.time.Clock

/** Looks up the [QuotaFetcher] for a [Provider]. */
public class QuotaFetchers(fetchers: List<QuotaFetcher>) {
    /** All quota reads are resolved through the shared provider connector registry. */
    public val connectors: ProviderConnectorRegistry =
        ProviderConnectorRegistry(fetchers.map { QuotaProviderConnector(it.provider, it) })

    /** @throws NoSuchElementException when no fetcher is registered for [provider]. */
    public operator fun get(provider: Provider): QuotaFetcher = connectors[provider].quotaFetcher

    public fun getOrNull(provider: Provider): QuotaFetcher? =
        connectors.getOrNull(provider)?.quotaFetcher

    /**
     * Resolves a quota fetcher from its persisted provider id without requiring callers to convert
     * that id through the built-in [Provider] enum.
     *
     * This is the stable-id lookup path used by account and connector orchestration. It does not
     * make the current fetcher contract open-ended: a fetcher still declares a built-in Provider
     * until quota results and persisted account models are migrated to arbitrary provider ids.
     */
    public fun getById(providerId: String): QuotaFetcher? =
        connectors.getById(providerId)?.quotaFetcher

    /** Typed stable-id lookup for callers that already hold a validated provider identity. */
    public fun getById(providerId: ProviderId): QuotaFetcher? =
        connectors.getById(providerId)?.quotaFetcher

    /** Installs a production quota fetcher without rebuilding the registry. */
    public fun register(fetcher: QuotaFetcher) {
        connectors.register(QuotaProviderConnector(fetcher.provider, fetcher))
    }

    /** Removes a provider's quota registration without affecting stored credentials. */
    public fun unregister(providerId: String): QuotaFetcher? =
        connectors.unregister(providerId)?.quotaFetcher

    public companion object {
        /**
         * One fetcher per [Provider], all sharing [httpClient] and [clock].
         *
         * @param jetBrainsLog receives the JetBrains fetcher's diagnostic lines. They carry no
         *   secrets.
         */
        public fun create(
            httpClient: QuotaHttpClient = KtorQuotaHttpClient(),
            clock: Clock = Clock.System,
            jetBrainsLog: (String) -> Unit = {},
        ): QuotaFetchers =
            QuotaFetchers(
                listOf(
                    ClaudeQuotaFetcher(httpClient, clock),
                    CodexQuotaFetcher(httpClient, clock),
                    CopilotQuotaFetcher(httpClient, clock),
                    GrokQuotaFetcher(httpClient, clock),
                    KimiQuotaFetcher(httpClient, clock),
                    ZAiQuotaFetcher(httpClient, clock),
                    OpenCodeGoQuotaFetcher(httpClient, clock),
                    JetBrainsQuotaFetcher(httpClient, clock, jetBrainsLog),
                    MuseQuotaFetcher(httpClient, clock),
                    MuseWebQuotaFetcher(MuseWebUsageReader(httpClient, clock)),
                    DeepSeekQuotaFetcher(httpClient, clock),
                    ManusQuotaFetcher(httpClient, clock),
                    MistralVibeQuotaFetcher(httpClient, clock),
                ),
            )
    }
}

/** Adapts the consumer Muse web reader to the common quota registry. */
private class MuseWebQuotaFetcher(private val reader: MuseWebUsageReader) : QuotaFetcher {
    override val provider: Provider = Provider.MuseWeb

    override suspend fun fetch(
        credentials: ProviderCredentials,
    ): dev.sebastiano.headroom.model.QuotaResult =
        when (val result = reader.read(credentials.accessToken)) {
            is MuseWebResult.Success -> {
                val usage = result.usage
                dev.sebastiano.headroom.model.QuotaResult.Success(
                    dev.sebastiano.headroom.model.QuotaSnapshot(
                        provider = provider,
                        accountId = credentials.accountId.orEmpty(),
                        planLabel = usage.planLabel,
                        windows = listOf(usage.weekly),
                        fetchedAt = usage.fetchedAt,
                        balance = usage.extraBalance,
                    ),
                )
            }
            is MuseWebResult.Failed -> result.failure
        }
}
