package dev.sebastiano.headroom.data.account

import dev.sebastiano.headroom.auth.ProviderAuthConnector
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
    private val byId: Map<String, ProviderRuntimeConnector>

    /** The underlying auth registry, shared by sign-in and account session operations. */
    public val authentication: ProviderAuthConnectorRegistry = authConnectors

    /** The underlying quota registry, shared by account refresh operations. */
    public val quotas: ProviderConnectorRegistry = quotaFetchers.connectors

    init {
        val authById = authConnectors.all().associateBy { it.provider.id }
        val quotaById = quotas.all().associateBy { it.metadata.id }
        val missingQuota = authById.keys - quotaById.keys
        val missingAuth = quotaById.keys - authById.keys
        require(missingQuota.isEmpty() && missingAuth.isEmpty()) {
            "Provider runtime registry is incomplete; missing quota=$missingQuota, missing auth=$missingAuth"
        }
        byId =
            authById.mapValues { (id, auth) ->
                val quota = checkNotNull(quotaById[id]) { "Missing quota connector $id" }
                ProviderRuntimeConnector(auth, quota.quotaFetcher)
            }
    }

    public operator fun get(provider: Provider): ProviderRuntimeConnector =
        byId[provider.id]
            ?: throw NoSuchElementException("No runtime connector for ${provider.id}")

    public fun getById(id: String): ProviderRuntimeConnector? = byId[id]

    public fun all(): List<ProviderRuntimeConnector> = byId.values.toList()
}
