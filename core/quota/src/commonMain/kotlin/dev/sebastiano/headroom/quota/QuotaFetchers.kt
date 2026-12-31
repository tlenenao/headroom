package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.Provider
import kotlin.time.Clock

/** Looks up the [QuotaFetcher] for a [Provider]. */
public class QuotaFetchers(fetchers: List<QuotaFetcher>) {
    private val byProvider: Map<Provider, QuotaFetcher> = fetchers.associateBy { it.provider }

    init {
        require(byProvider.size == fetchers.size) { "Each provider needs exactly one fetcher" }
    }

    /** @throws NoSuchElementException when no fetcher is registered for [provider]. */
    public operator fun get(provider: Provider): QuotaFetcher =
        byProvider[provider] ?: throw NoSuchElementException("No quota fetcher for $provider")

    public fun getOrNull(provider: Provider): QuotaFetcher? = byProvider[provider]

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
                ),
            )
    }
}

/** Adapts the consumer Muse web reader to the common quota registry. */
private class MuseWebQuotaFetcher(private val reader: MuseWebUsageReader) : QuotaFetcher {
    override val provider: Provider = Provider.MuseWeb

    override suspend fun fetch(credentials: ProviderCredentials): dev.sebastiano.headroom.model.QuotaResult =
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
