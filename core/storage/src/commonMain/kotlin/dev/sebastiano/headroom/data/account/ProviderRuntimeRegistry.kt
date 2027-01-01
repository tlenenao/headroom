package dev.sebastiano.headroom.data.account

import dev.sebastiano.headroom.auth.AuthMethod
import dev.sebastiano.headroom.auth.ProviderAuthConnector
import dev.sebastiano.headroom.auth.StoredCredential
import dev.sebastiano.headroom.auth.TokenSet
import dev.sebastiano.headroom.auth.LinkedCredentialNamespace
import dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry
import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.quota.ProviderConnectorMetadata
import dev.sebastiano.headroom.quota.ProviderAuthenticationMethod
import dev.sebastiano.headroom.quota.ProviderConnectorRegistry
import dev.sebastiano.headroom.quota.QuotaFetcher
import dev.sebastiano.headroom.quota.QuotaFetchers

/**
 * Complete operational connector for one provider. It joins the independently implemented
 * authentication/session lifecycle and quota reader without making either module depend on the
 * other. Account ids remain the isolation key for every credential operation.
 */
public class ProviderRuntimeConnector internal constructor(
    public val auth: ProviderAuthConnector,
    public val quotaFetcher: QuotaFetcher,
) {
    public val provider: Provider = auth.provider

    /** Starts the provider's actual local or remote sign-in flow. */
    public fun beginSignIn(remote: Boolean = false): AuthMethod = auth.beginSignIn(remote)

    /** Saves credentials under this account id, preserving the store's compare-and-swap revision. */
    public suspend fun persist(
        accountId: String,
        tokens: TokenSet,
        expectedRevision: Long?,
    ): StoredCredential? = auth.persist(accountId, tokens, expectedRevision)

    /** Restores exactly one account's credential without refreshing or touching another account. */
    public suspend fun restore(accountId: String): StoredCredential? = auth.restore(accountId)

    /** Returns a valid credential, refreshing only this account when necessary. */
    public suspend fun validate(accountId: String): StoredCredential = auth.validate(accountId)

    /** Explicitly refreshes this account's credential when expired. */
    public suspend fun refresh(accountId: String): StoredCredential = auth.refresh(accountId)

    /** Restores one linked credential, including fallback to its legacy storage identity. */
    public suspend fun restoreLinked(
        parentAccountId: String,
        namespace: LinkedCredentialNamespace,
    ): StoredCredential? = auth.restoreLinked(parentAccountId, namespace)

    /** Validates/refreshes a linked credential independently of the parent credential. */
    public suspend fun validateLinked(
        parentAccountId: String,
        namespace: LinkedCredentialNamespace,
    ): StoredCredential = auth.validateLinked(parentAccountId, namespace)

    /** Removes one linked credential without removing its parent or sibling credentials. */
    public suspend fun removeLinked(
        parentAccountId: String,
        namespace: LinkedCredentialNamespace,
    ) = auth.removeLinked(parentAccountId, namespace)

    /** Removes only this account's local credential; provider-side revocation is not implied. */
    public suspend fun removeAccount(accountId: String) = auth.removeAccount(accountId)

    public val metadata: ProviderConnectorMetadata =
        ProviderConnectorMetadata(
            id = provider.id,
            displayName = provider.displayName,
            authenticationMethods =
                auth.metadata.methods.mapTo(linkedSetOf()) { method ->
                    when (method) {
                        dev.sebastiano.headroom.auth.ProviderAuthMethod.BrowserOAuth ->
                            ProviderAuthenticationMethod.BrowserOAuth
                        dev.sebastiano.headroom.auth.ProviderAuthMethod.DeviceCode ->
                            ProviderAuthenticationMethod.DeviceCode
                        dev.sebastiano.headroom.auth.ProviderAuthMethod.ApiKey ->
                            ProviderAuthenticationMethod.ApiKey
                        dev.sebastiano.headroom.auth.ProviderAuthMethod.WebSession ->
                            ProviderAuthenticationMethod.WebSession
                        dev.sebastiano.headroom.auth.ProviderAuthMethod.ManualCookie ->
                            ProviderAuthenticationMethod.ManualCookie
                        dev.sebastiano.headroom.auth.ProviderAuthMethod.WebViewSession ->
                            ProviderAuthenticationMethod.WebViewSession
                    }
                },
        )

    init {
        require(quotaFetcher.provider == provider) {
            "Quota fetcher for ${quotaFetcher.provider.id} cannot serve ${provider.id}"
        }
    }
}

/**
 * Application-level connector registry. It composes the existing auth and quota registries into
 * one provider-indexed runtime surface while preserving their independent implementations.
 *
 * A runtime connector is published only when both real capabilities exist. This prevents a
 * provider from appearing operational merely because one half (sign-in or quota) was registered.
 */
public class ProviderRuntimeRegistry(
    authConnectors: ProviderAuthConnectorRegistry,
    quotaFetchers: QuotaFetchers,
) {
    /** The underlying auth registry, shared by sign-in and account session operations. */
    public val authentication: ProviderAuthConnectorRegistry = authConnectors

    /** The underlying quota registry, shared by account refresh operations. */
    public val quotas: ProviderConnectorRegistry = quotaFetchers.connectors

    /**
     * Resolves the current registrations on every lookup. Auth and quota connectors may be
     * registered in either order during application startup; a runtime is exposed only after
     * both halves exist. Keeping references to the registries (rather than a startup snapshot)
     * means late provider installation is immediately visible to every consumer of this runtime.
     */
    public operator fun get(provider: Provider): ProviderRuntimeConnector {
        val auth = authentication.get(provider)
        val quota = quotas.getOrNull(provider)
            ?: throw NoSuchElementException("No quota connector for ${provider.id}")
        return ProviderRuntimeConnector(auth, quota.quotaFetcher)
    }

    public fun getById(id: String): ProviderRuntimeConnector? {
        val auth = authentication.getById(id) ?: return null
        val quota = quotas.getById(id) ?: return null
        return ProviderRuntimeConnector(auth, quota.quotaFetcher)
    }

    /**
     * Installs both halves of a provider as one runtime operation. A failed authentication
     * registration rolls back the quota registration created by this call.
     */
    public fun register(auth: ProviderAuthConnector, quotaFetcher: QuotaFetcher) {
        require(auth.provider == quotaFetcher.provider) {
            "Authentication and quota connectors must target the same provider"
        }
        quotaFetchers.register(quotaFetcher)
        try {
            authentication.register(auth)
        } catch (failure: Throwable) {
            quotaFetchers.unregister(auth.provider.id)
            throw failure
        }
    }

    /** Removes both runtime capabilities while retaining persisted account credentials. */
    public fun unregister(providerId: String): ProviderRuntimeConnector? {
        val existing = getById(providerId)
        authentication.unregister(providerId)
        quotaFetchers.unregister(providerId)
        return existing
    }

    /** Returns only providers with both operational capabilities currently registered. */
    public fun all(): List<ProviderRuntimeConnector> {
        val quotaById = quotas.all().associateBy { it.metadata.id }
        return authentication.all().mapNotNull { auth ->
            quotaById[auth.provider.id]?.let { quota ->
                ProviderRuntimeConnector(auth, quota.quotaFetcher)
            }
        }
    }
}
