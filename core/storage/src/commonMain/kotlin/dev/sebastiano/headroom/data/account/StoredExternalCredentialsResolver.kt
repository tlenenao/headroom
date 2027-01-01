package dev.sebastiano.headroom.data.account

import dev.sebastiano.headroom.auth.ExternalCredentialStore
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.quota.ExternalProviderCredentialsResolver
import dev.sebastiano.headroom.quota.ProviderCredentials
import kotlin.time.Clock

/**
 * Resolves generic external credential records for quota fetchers.
 *
 * Expired records are rejected rather than sent to a provider. Refresh remains the responsibility
 * of the provider's auth integration; this resolver never guesses a token endpoint or mutates
 * stored credentials.
 */
public class StoredExternalCredentialsResolver(
    private val store: ExternalCredentialStore,
    private val clock: Clock = Clock.System,
) : ExternalProviderCredentialsResolver {
    override suspend fun resolve(
        providerId: ProviderId,
        accountId: String,
    ): ProviderCredentials? {
        val credential = store.load(providerId, accountId) ?: return null
        if (credential.providerId != providerId || credential.accountId != accountId) return null
        if (credential.isExpired(clock.now())) return null
        return ProviderCredentials(
            accessToken = credential.accessToken,
            accountId = credential.providerAccountId,
            baseUrl = credential.baseUrl,
            idToken = credential.idToken,
            refreshToken = credential.refreshToken,
        )
    }
}
