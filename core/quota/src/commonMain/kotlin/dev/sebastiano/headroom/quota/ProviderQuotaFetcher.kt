package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.AuthFailureReason
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.model.QuotaBalance
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.QuotaWindow
import kotlin.time.Instant

/**
 * Provider-independent quota result.
 *
 * Unlike [dev.sebastiano.headroom.model.QuotaResult], this contract identifies its source by a
 * stable [ProviderId] and does not require the provider to be part of the built-in enum.
 */
public sealed interface ProviderQuotaResult {
    public data class Success(val snapshot: ProviderQuotaSnapshot) : ProviderQuotaResult

    public data class Failure(
        val kind: QuotaErrorKind,
        val message: String,
        val authReason: AuthFailureReason? = null,
    ) : ProviderQuotaResult
}

/** A quota payload whose provider identity remains valid for externally installed connectors. */
public data class ProviderQuotaSnapshot(
    val providerId: ProviderId,
    val accountId: String,
    val planLabel: String?,
    val windows: List<QuotaWindow>,
    val fetchedAt: Instant,
    val balance: QuotaBalance? = null,
)

/**
 * Reads quota for one account without coupling the connector to the built-in Provider enum.
 *
 * Implementations receive already validated credentials. They must report transport and parsing
 * errors as [ProviderQuotaResult.Failure], and must never persist or log credentials.
 */
public interface ProviderQuotaFetcher {
    public val providerId: ProviderId

    public suspend fun fetch(credentials: ProviderCredentials): ProviderQuotaResult
}

/**
 * Resolves a usable credential for an externally identified account.
 *
 * Implementations own credential storage, validation, refresh and account/provider isolation.
 * Returning null means the account has no usable sign-in. Secrets must never be logged.
 */
public fun interface ExternalProviderCredentialsResolver {
    public suspend fun resolve(providerId: ProviderId, accountId: String): ProviderCredentials?
}

/**
 * Registry for open-ended quota fetchers. Built-in [QuotaFetcher] implementations remain supported
 * by [QuotaFetchers]; this registry is the execution surface for providers whose ids are not in the
 * built-in catalogue.
 */
public class ProviderQuotaFetcherRegistry(
    fetchers: List<ProviderQuotaFetcher> = emptyList(),
) {
    private val byId = linkedMapOf<ProviderId, ProviderQuotaFetcher>()

    init {
        fetchers.forEach(::register)
    }

    /** Installs a fetcher. A duplicate stable id is rejected without replacing the current one. */
    public fun register(fetcher: ProviderQuotaFetcher) {
        require(fetcher.providerId !in byId) {
            "A quota fetcher is already registered for ${fetcher.providerId}"
        }
        byId[fetcher.providerId] = fetcher
    }

    /** Removes one registration; persisted credentials are deliberately untouched. */
    public fun unregister(providerId: ProviderId): ProviderQuotaFetcher? = byId.remove(providerId)

    /** Resolves a registered fetcher by validated stable identity. */
    public fun get(providerId: ProviderId): ProviderQuotaFetcher? = byId[providerId]

    /** Resolves untrusted external input without throwing for malformed ids. */
    public fun getById(providerId: String): ProviderQuotaFetcher? =
        ProviderId.parseOrNull(providerId)?.let(::get)

    public fun all(): List<ProviderQuotaFetcher> = byId.values.toList()
}
