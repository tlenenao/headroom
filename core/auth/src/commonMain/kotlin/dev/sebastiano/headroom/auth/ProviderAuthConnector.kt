package dev.sebastiano.headroom.auth

import dev.sebastiano.headroom.model.Provider

/** Authentication mechanism exposed by the operational provider-authentication registry. */
public enum class ProviderAuthMethod {
    BrowserOAuth,
    DeviceCode,
    ApiKey,
    WebSession,
    ManualCookie,
    WebViewSession,
}

/** Stable capabilities derived from the sign-in flow that is actually implemented. */
public data class ProviderAuthMetadata(
    val provider: Provider,
    val methods: Set<ProviderAuthMethod>,
) {
    init {
        require(methods.isNotEmpty()) {
            "A provider must expose at least one implemented sign-in method"
        }
    }
}

/**
 * Operational authentication connector for one provider.
 *
 * It delegates sign-in construction to [AuthMethods], persistence to the existing [TokenStore], and
 * expiry/refresh handling to [CredentialProvider]. It deliberately does not claim remote
 * revocation: [removeAccount] removes only this account's locally stored credential.
 */
public class ProviderAuthConnector(
    public val provider: Provider,
    private val authMethods: AuthMethods,
    private val store: TokenStore,
    private val credentials: CredentialProvider = authMethods.credentialProvider(store),
) {
    public val metadata: ProviderAuthMetadata =
        ProviderAuthMetadata(
            provider,
            authMethods.forProvider(provider).toProviderAuthMethods(provider),
        )

    /** Returns the real sign-in flow already implemented for this provider. */
    public fun beginSignIn(remote: Boolean = false): AuthMethod =
        if (remote) authMethods.remote(provider) else authMethods.forProvider(provider)

    /**
     * Persists a completed sign-in using the encrypted store supplied by the application. The
     * account id is the isolation boundary and is never inferred from provider identity. Returns
     * null if another writer changed this account between load and save.
     */
    public suspend fun persist(accountId: String, tokens: TokenSet): StoredCredential? {
        val previous = store.loadForSure(accountId)
        return persist(accountId, tokens, previous?.revision)
    }

    /**
     * Persists against the revision observed by the caller. A changed revision returns null,
     * preserving the sign-in manager's retry and account-identity checks.
     */
    public suspend fun persist(
        accountId: String,
        tokens: TokenSet,
        expectedRevision: Long?,
    ): StoredCredential? {
        require(accountId.isNotBlank()) { "An account id is required" }
        require(tokens.provider == provider) { "Sign-in result belongs to a different provider" }
        val previous = store.loadForSure(accountId)
        require(previous == null || previous.provider == provider) {
            "Account id belongs to a different provider"
        }
        if (previous?.revision != expectedRevision) return null
        return store.save(tokens.toCredential(accountId), expectedRevision = expectedRevision)
    }

    /** Restores one account without refreshing it or touching any other account. */
    public suspend fun restore(accountId: String): StoredCredential? =
        store.loadForSure(accountId)?.also(::requireOwnedCredential)

    /**
     * Returns a currently valid credential, refreshing it through the existing per-account engine.
     */
    public suspend fun validate(accountId: String): StoredCredential {
        restore(accountId) ?: throw AuthException.NotSignedIn(accountId)
        return credentials.validCredential(accountId, provider).also(::requireOwnedCredential)
    }

    /** Explicit refresh entry point; unexpired credentials are returned without network work. */
    public suspend fun refresh(accountId: String): StoredCredential = validate(accountId)

    /**
     * Deletes only the selected account's local credential. This is not remote token revocation.
     */
    public suspend fun removeAccount(accountId: String) {
        require(accountId.isNotBlank()) { "An account id is required" }
        // A corrupt/unreadable ciphertext must not prevent local sign-out and deletion.
        store.load(accountId)?.also(::requireOwnedCredential)
        store.delete(accountId)
    }

    /** Restores a linked credential by namespace, falling back to its historical storage id. */
    public suspend fun restoreLinked(
        parentAccountId: String,
        namespace: LinkedCredentialNamespace,
    ): StoredCredential? {
        require(parentAccountId.isNotBlank()) { "A parent account id is required" }
        val canonicalId = namespace.storageId(parentAccountId)
        val canonical = store.loadForSure(canonicalId)
        val legacyId = namespace.legacyStorageId(parentAccountId)
        if (canonical != null) {
            requireOwnedCredential(canonical)
            require(canonical.accountId == canonicalId) {
                "Linked credential is not owned by parent account $parentAccountId"
            }
            // Canonical data wins. Finish a cleanup interrupted after the canonical save, but
            // compare the revision so a legacy value replaced concurrently is never deleted.
            if (legacyId != null) {
                val legacy = store.loadForSure(legacyId)
                if (legacy != null) {
                    requireOwnedCredential(legacy)
                    require(legacy.accountId == legacyId) {
                        "Legacy linked credential is not owned by parent account $parentAccountId"
                    }
                    store.delete(legacyId, legacy.revision)
                }
            }
            return canonical
        }

        legacyId ?: return null
        val legacy = store.loadForSure(legacyId) ?: return null
        requireOwnedCredential(legacy)
        require(legacy.accountId == legacyId) {
            "Legacy linked credential is not owned by parent account $parentAccountId"
        }

        // Migration competes through CAS with a sign-in writing the canonical key. Only the
        // successful writer may remove the legacy value; a losing migration reads the winner.
        val migrated = store.save(legacy.copy(accountId = canonicalId), expectedRevision = null)
        if (migrated != null) {
            store.delete(legacyId, legacy.revision)
            return migrated
        }
        return store.loadForSure(canonicalId)?.also {
            requireOwnedCredential(it)
            require(it.accountId == canonicalId) {
                "Linked credential is not owned by parent account $parentAccountId"
            }
        }
    }

    /** Validates and refreshes one linked credential without touching its parent or siblings. */
    public suspend fun validateLinked(
        parentAccountId: String,
        namespace: LinkedCredentialNamespace,
    ): StoredCredential {
        val credential =
            restoreLinked(parentAccountId, namespace)
                ?: throw AuthException.NotSignedIn(namespace.storageId(parentAccountId))
        val id = credential.accountId
        return credentials.validCredential(id, provider).also(::requireOwnedCredential)
    }

    /** Deletes only the selected linked credential, including its legacy alias if present. */
    public suspend fun removeLinked(
        parentAccountId: String,
        namespace: LinkedCredentialNamespace,
    ) {
        require(parentAccountId.isNotBlank()) { "A parent account id is required" }
        val canonicalId = namespace.storageId(parentAccountId)
        val legacyId = namespace.legacyStorageId(parentAccountId)
        val allowedIds = setOfNotNull(canonicalId, legacyId)
        store.load(canonicalId)?.also {
            requireOwnedCredential(it)
            require(it.accountId in allowedIds) {
                "Linked credential is not owned by parent account $parentAccountId"
            }
        }
        if (legacyId != null) {
            store.load(legacyId)?.also {
                requireOwnedCredential(it)
                require(it.accountId in allowedIds) {
                    "Linked credential is not owned by parent account $parentAccountId"
                }
            }
        }
        store.delete(canonicalId)
        if (legacyId != null) store.delete(legacyId)
    }

    private fun requireOwnedCredential(credential: StoredCredential) {
        require(credential.provider == provider) { "Account id belongs to a different provider" }
    }
}

/** Registry resolving operational authentication connectors by stable provider id. */
public class ProviderAuthConnectorRegistry(connectors: List<ProviderAuthConnector> = emptyList()) {
    private val byId = linkedMapOf<String, ProviderAuthConnector>()

    init {
        connectors.forEach(::register)
    }

    public fun register(connector: ProviderAuthConnector) {
        val id = connector.provider.id
        require(id !in byId) { "An authentication connector is already registered for $id" }
        byId[id] = connector
    }

    public fun get(provider: Provider): ProviderAuthConnector =
        byId[provider.id]
            ?: throw NoSuchElementException("No authentication connector for ${provider.id}")

    public fun getById(id: String): ProviderAuthConnector? = byId[id]

    /** Removes a registration without deleting any persisted account credentials. */
    public fun unregister(id: String): ProviderAuthConnector? = byId.remove(id)

    public fun all(): List<ProviderAuthConnector> = byId.values.toList()
}

private fun AuthMethod.toProviderAuthMethods(provider: Provider): Set<ProviderAuthMethod> =
    when (this) {
        is AuthMethod.Browser -> setOf(ProviderAuthMethod.BrowserOAuth)
        is AuthMethod.DeviceCode -> setOf(ProviderAuthMethod.DeviceCode)
        is AuthMethod.ApiKey ->
            if (provider == Provider.MuseWeb) {
                setOf(
                    ProviderAuthMethod.WebSession,
                    ProviderAuthMethod.ManualCookie,
                    ProviderAuthMethod.WebViewSession,
                )
            } else {
                setOf(ProviderAuthMethod.ApiKey)
            }
    }
