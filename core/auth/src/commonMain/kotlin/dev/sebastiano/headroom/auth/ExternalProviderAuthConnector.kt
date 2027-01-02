package dev.sebastiano.headroom.auth

import dev.sebastiano.headroom.model.ProviderId

/**
 * Provider-specific sign-in implementation; browser, device-code and API-key flows plug in here.
 */
public fun interface ExternalProviderAuthenticator {
    public suspend fun authenticate(accountId: String): ExternalStoredCredential
}

/**
 * Generic account lifecycle for an externally registered provider.
 *
 * The connector owns provider/account validation and persistence; the authenticator owns the
 * provider's interactive protocol. Refresh is delegated to [ExternalCredentialProvider].
 */
public class ExternalProviderAuthConnector(
    public val providerId: ProviderId,
    private val store: ExternalCredentialStore,
    private val authenticator: ExternalProviderAuthenticator,
    private val credentialProvider: ExternalCredentialProvider? = null,
    public val displayName: String = providerId.value,
) {
    init {
        require(displayName.isNotBlank()) { "An external provider needs a display name" }
    }

    /** Runs the provider's sign-in protocol and persists its result with compare-and-swap. */
    public suspend fun signIn(accountId: String): ExternalStoredCredential {
        require(accountId.isNotBlank()) { "An account id is required" }
        val tokens = authenticator.authenticate(accountId)
        requireIdentity(tokens, accountId)
        return persist(accountId, tokens)
            ?: throw AuthException.SignInFailed(
                "The external account changed while sign-in was completing; retry sign-in",
            )
    }

    /**
     * Persists a completed provider flow, preserving a concurrent sign-in if its revision changed.
     */
    public suspend fun persist(
        accountId: String,
        credential: ExternalStoredCredential,
    ): ExternalStoredCredential? {
        require(accountId.isNotBlank()) { "An account id is required" }
        requireIdentity(credential, accountId)
        val current = store.load(providerId, accountId)
        return store.save(credential.copy(revision = 0), expectedRevision = current?.revision)
    }

    /** Restores the selected account without changing credentials or contacting the provider. */
    public suspend fun restore(accountId: String): ExternalStoredCredential? =
        store.load(providerId, accountId)?.also { requireIdentity(it, accountId) }

    /** Returns a usable credential, refreshing it when a refresh integration is configured. */
    public suspend fun validate(accountId: String): ExternalStoredCredential {
        require(accountId.isNotBlank()) { "An account id is required" }
        val current =
            store.load(providerId, accountId) ?: throw AuthException.NotSignedIn(accountId)
        requireIdentity(current, accountId)
        if (!current.isExpired(kotlin.time.Clock.System.now())) return current
        val provider = credentialProvider ?: throw AuthException.SignInExpired(accountId)
        return provider.validCredential(providerId, accountId).also {
            requireIdentity(it, accountId)
        }
    }

    /** Removes only this account's local credential; remote provider revocation is separate. */
    public suspend fun removeAccount(accountId: String): Boolean {
        require(accountId.isNotBlank()) { "An account id is required" }
        val current = store.load(providerId, accountId) ?: return false
        requireIdentity(current, accountId)
        return store.delete(providerId, accountId, current.revision)
    }

    private fun requireIdentity(credential: ExternalStoredCredential, accountId: String) {
        require(credential.providerId == providerId && credential.accountId == accountId) {
            "Sign-in result belongs to a different provider or account"
        }
    }
}

/** Registry for generic provider authentication connectors. */
public class ExternalProviderAuthConnectorRegistry(
    connectors: List<ExternalProviderAuthConnector> = emptyList(),
) {
    private val byId = linkedMapOf<ProviderId, ExternalProviderAuthConnector>()

    init {
        connectors.forEach(::register)
    }

    public fun register(connector: ExternalProviderAuthConnector) {
        require(connector.providerId !in byId) {
            "An authentication connector is already registered for ${connector.providerId}"
        }
        byId[connector.providerId] = connector
    }

    public fun get(providerId: ProviderId): ExternalProviderAuthConnector? = byId[providerId]

    public fun unregister(providerId: ProviderId): ExternalProviderAuthConnector? =
        byId.remove(providerId)

    public fun all(): List<ExternalProviderAuthConnector> = byId.values.toList()
}
