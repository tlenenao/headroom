package dev.sebastiano.headroom.data.account

import dev.sebastiano.headroom.auth.ExternalCredentialProvider
import dev.sebastiano.headroom.auth.ExternalCredentialStore
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.quota.ExternalProviderCredentialsResolver
import dev.sebastiano.headroom.quota.ProviderCredentials
import kotlin.time.Clock

/**
 * Resolves generic external credential records for quota fetchers.
 *
 * Pass [ExternalCredentialProvider] when providers have refresh integrations; the compatibility
 * constructor accepts a store directly and rejects expired credentials without attempting refresh.
 */
public class StoredExternalCredentialsResolver
private constructor(
    private val store: ExternalCredentialStore?,
    private val credentialProvider: ExternalCredentialProvider?,
    private val clock: Clock,
) : ExternalProviderCredentialsResolver {
    public constructor(
        store: ExternalCredentialStore,
        clock: Clock = Clock.System,
    ) : this(store, null, clock)

    public constructor(
        credentialProvider: ExternalCredentialProvider,
    ) : this(null, credentialProvider, Clock.System)

    override suspend fun resolve(
        providerId: ProviderId,
        accountId: String,
    ): ProviderCredentials? {
        val credential =
            if (credentialProvider != null) {
                credentialProvider.validCredential(providerId, accountId)
            } else {
                store?.load(providerId, accountId) ?: return null
            }
        if (credential.providerId != providerId || credential.accountId != accountId) return null
        if (credential.isExpired(clock.now())) return null
        return ProviderCredentials(
            accessToken = credential.accessToken,
            // The snapshot is scoped to Headroom's local account id. Keep the provider's
            // remote identity separate so headers can still use it without crossing accounts.
            accountId = accountId,
            baseUrl = credential.baseUrl,
            idToken = credential.idToken,
            refreshToken = credential.refreshToken,
            providerAccountId = credential.providerAccountId,
        )
    }
}
