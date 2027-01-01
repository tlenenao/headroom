package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.Provider\nimport dev.sebastiano.headroom.model.ProviderId

/** Authentication mechanism actually implemented by a connector. */
public enum class ProviderAuthenticationMethod {
    BrowserOAuth,
    DeviceCode,
    ApiKey,
    WebSession,
    ManualCookie,
    WebViewSession,
}

/** Stable, non-secret information exposed to provider pickers and connector tooling. */
public data class ProviderConnectorMetadata(
    val id: String,
    val displayName: String,
    val authenticationMethods: Set<ProviderAuthenticationMethod>,
) {
    /** Typed form of [id], suitable for routing without relying on enum ordinals. */
    public val providerId: ProviderId
        get() = ProviderId(id)

    init {
        ProviderId(id)
        require(id.isNotBlank()) { "A connector needs a stable id" }
        require(displayName.isNotBlank()) { "A connector needs a display name" }
        require(authenticationMethods.isNotEmpty()) { "A connector must declare a supported authentication method" }
    }
}

/**
 * The registered, operational quota connector for one provider.
 *
 * The quota fetcher is the existing production implementation, not a placeholder. Authentication
 * and session lifecycle operations are intentionally added to this contract only when their
 * implementations can be moved here without bypassing the existing encrypted credential store.
 */
public interface ProviderConnector {
    public val provider: Provider
    public val metadata: ProviderConnectorMetadata
    public val quotaFetcher: QuotaFetcher
}

/** Dynamic registry. Connectors can be installed independently and duplicate identities fail fast. */
public class ProviderConnectorRegistry(connectors: List<ProviderConnector> = emptyList()) {
    private val byId = linkedMapOf<ProviderId, ProviderConnector>()
    private val byProvider = linkedMapOf<Provider, ProviderConnector>()

    init {
        connectors.forEach(::register)
    }

    public fun register(connector: ProviderConnector) {
        require(connector.metadata.providerId == connector.provider.providerId) {
            "Connector id must match the persisted provider id"
        }
        require(connector.quotaFetcher.provider == connector.provider) {
            "Connector quota fetcher must target the same provider"
        }
        require(connector.provider !in byProvider) {
            "A connector is already registered for ${connector.provider.id}"
        }
        require(connector.metadata.id !in byId) {
            "A connector is already registered with id ${connector.metadata.id}"
        }
        byProvider[connector.provider] = connector
        byId[id] = connector
    }

    public fun unregister(id: String): ProviderConnector? {
        val removed = byId.remove(ProviderId(id)) ?: return null
        byProvider.remove(removed.provider)
        return removed
    }

    public operator fun get(provider: Provider): ProviderConnector =
        byProvider[provider] ?: throw NoSuchElementException("No connector for ${provider.id}")

    public fun getById(id: String): ProviderConnector? = byId[ProviderId(id)]\n\n    /** Typed lookup avoids reparsing an already validated provider identity. */\n    public fun getById(id: ProviderId): ProviderConnector? = byId[id]\n\n    /** Typed removal preserves the String API used by persisted identifiers. */\n    public fun unregister(id: ProviderId): ProviderConnector? {\n        val removed = byId.remove(id) ?: return null\n        byProvider.remove(removed.provider)\n        return removed\n    }

    /** Typed stable-id lookup; the String overload remains for persisted-id compatibility. */
    public fun getById(id: ProviderId): ProviderConnector? = byId[id.value]

    public fun getOrNull(provider: Provider): ProviderConnector? = byProvider[provider]

    public fun all(): List<ProviderConnector> = byId.values.toList()
}

/** Adapter that registers an existing production fetcher under the shared connector contract. */
internal class QuotaProviderConnector(
    override val provider: Provider,
    override val quotaFetcher: QuotaFetcher,
) : ProviderConnector {
    override val metadata: ProviderConnectorMetadata =
        ProviderConnectorMetadata(
            id = provider.id,
            displayName = provider.displayName,
            authenticationMethods = provider.authenticationMethods(),
        )
}

private fun Provider.authenticationMethods(): Set<ProviderAuthenticationMethod> =
    when (this) {
        Provider.Claude, Provider.Codex, Provider.Grok, Provider.JetBrains ->
            setOf(ProviderAuthenticationMethod.BrowserOAuth)
        Provider.Copilot, Provider.Kimi, Provider.Muse ->
            setOf(ProviderAuthenticationMethod.DeviceCode)
        Provider.ZAi, Provider.OpenCodeGo ->
            setOf(ProviderAuthenticationMethod.ApiKey)
        Provider.MuseWeb ->
            setOf(
                ProviderAuthenticationMethod.WebSession,
                ProviderAuthenticationMethod.ManualCookie,
                ProviderAuthenticationMethod.WebViewSession,
            )
    }
