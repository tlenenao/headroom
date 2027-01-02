package dev.sebastiano.headroom.data.account

import dev.sebastiano.headroom.auth.AuthException
import dev.sebastiano.headroom.auth.CredentialKind
import dev.sebastiano.headroom.auth.CursorCredential
import dev.sebastiano.headroom.auth.LinkedCredentialNamespace
import dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry
import dev.sebastiano.headroom.auth.StoredCredential
import dev.sebastiano.headroom.auth.TokenSet
import dev.sebastiano.headroom.auth.TokenStore
import dev.sebastiano.headroom.auth.ZCodeCredential
import dev.sebastiano.headroom.data.AccountsRepository
import dev.sebastiano.headroom.model.Account
import dev.sebastiano.headroom.model.AuthFailureReason
import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.QuotaResult
import dev.sebastiano.headroom.model.QuotaSnapshot
import dev.sebastiano.headroom.quota.ProviderCredentials
import dev.sebastiano.headroom.quota.QuotaFetchers
import kotlin.uuid.Uuid
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.IOException

/**
 * A sign-in to refresh an account finished as another account of the provider, or a second sign-in
 * finished as an account that is already linked to [otherAccount] or does not match
 * [expectedAccount]. Nothing was saved.
 */
public class DifferentAccountException(
    public val accountId: String,
    /**
     * The account in Headroom that already has this sign-in, when a second sign-in finished as an
     * account already linked to another account of the same provider.
     */
    public val otherAccount: String? = null,
    /**
     * The label of the sign-in already linked to [accountId], when replacing it finished as another
     * account of the second provider.
     */
    public val expectedAccount: String? = null,
) : Exception("The sign-in is not for account $accountId")

/**
 * An API key was rejected by [provider] before it could be saved. [reason] carries the specific
 * auth failure reason when the provider gave one, such as [AuthFailureReason.KeyExpired].
 */
public class InvalidApiKeyException(
    public val provider: Provider,
    public val reason: AuthFailureReason? = null,
) : Exception("The API key for $provider was rejected (${reason ?: "unauthorized"})")

/** Turns the tokens of a finished sign-in into an account, and signs accounts out. */
public class SignInManager(
    private val store: TokenStore,
    private val accounts: AccountsRepository,
    private val fetchers: QuotaFetchers? = null,
    private val onSignedIn: suspend () -> Unit = {},
    private val onAllSignedOut: suspend () -> Unit = {},
    private val authConnectors: ProviderAuthConnectorRegistry? = null,
    private val runtimeConnectors: ProviderRuntimeRegistry? = null,
    /** Registered linked-credential namespaces. */
    private val linkedCredentialNamespaces: List<LinkedCredentialNamespace> =
        listOf(ZCodeCredential.namespace, CursorCredential.namespace),
    private val newAccountId: () -> String = { Uuid.random().toString() },
) {
    init {
        require(
            linkedCredentialNamespaces.map { it.id }.distinct().size ==
                linkedCredentialNamespaces.size,
        ) {
            "Linked credential namespace ids must be unique"
        }
    }

    /** Serializes linked sign-ins against parent deletion. */
    private val secondaryLock = Mutex()

    public suspend fun complete(tokens: TokenSet): Account = secondaryLock.withLock {
        completeLocked(tokens)
    }

    /**
     * Must be called while [secondaryLock] is held, so sign-out cannot split credential creation
     * from parent creation and leave an orphaned credential.
     */
    private suspend fun completeLocked(tokens: TokenSet): Account {
        val validated = validateApiKey(tokens)
        val account =
            Account(newAccountId(), tokens.provider, tokens.label ?: tokens.provider.displayName)
        if (persistCredential(account.id, tokens, expectedRevision = null) == null) {
            throw IOException("Could not save the sign-in of account ${account.id}")
        }
        try {
            accounts.addAccount(account)
        } catch (
            // Rolls the credential back whatever failed, then rethrows.
            @Suppress("TooGenericExceptionCaught") failure: Throwable,) {
            // The credential is written first because the repository has no cross-store
            // transaction. Roll it back if the parent cannot be created.
            try {
                store.delete(account.id)
            } catch (@Suppress("TooGenericExceptionCaught") cleanupFailure: Throwable) {
                failure.addSuppressed(cleanupFailure)
            }
            throw failure
        }
        onSignedIn()
        storeValidatedOrRefresh(account.id, validated)
        return account
    }

    /**
     * Stores the tokens of a new sign-in for the existing account [accountId], for example after
     * its sign-in expired. The account keeps its id, and so its history, name and alert switches.
     * When the account is gone, the sign-in adds a new account instead.
     *
     * @throws DifferentAccountException when the provider says the tokens belong to another of its
     *   accounts. The stored credential is left as it was.
     * @throws InvalidApiKeyException when [tokens] is an API key and the provider rejects it.
     * @throws AuthException when validating an API key fails because of a network or fetch error.
     * @throws IOException when the token store keeps refusing the save.
     */
    public suspend fun reauthenticate(accountId: String, tokens: TokenSet): Account =
        secondaryLock.withLock {
            reauthenticateLocked(accountId, tokens)
        }

    /** Must share the lifecycle lock with sign-out and linked-credential writes. */
    private suspend fun reauthenticateLocked(accountId: String, tokens: TokenSet): Account {
        val account =
            accounts.current().firstOrNull { it.account.id == accountId }?.account
                ?: return completeLocked(tokens)
        if (account.provider != tokens.provider) {
            throw DifferentAccountException(accountId)
        }
        val validated = validateApiKey(tokens)
        // A concurrent refresh can bump the revision between the load and the save: try again.
        repeat(SAVE_ATTEMPTS) {
            val current = store.loadForSure(accountId)
            if (isAnotherAccount(account, current, tokens)) {
                throw DifferentAccountException(accountId)
            }
            if (
                persistCredential(
                    accountId,
                    tokens,
                    expectedRevision = current?.revision,
                ) != null
            ) {
                val label = tokens.label?.takeIf { newLabel -> newLabel != account.label }
                if (label != null) accounts.relabelAccount(accountId, label)
                onSignedIn()
                storeValidatedOrRefresh(accountId, validated)
                return if (label != null) account.copy(label = label) else account
            }
        }
        throw IOException("Could not save the new sign-in of account $accountId")
    }

    /**
     * Runs one fetch with an API key before storing it, so an expired or unauthorized key never
     * replaces a stored credential or reports a successful sign-in, and returns the fetched
     * snapshot so the caller can store it without fetching a second time.
     */
    private suspend fun validateApiKey(tokens: TokenSet): QuotaSnapshot? {
        if (tokens.kind != CredentialKind.ApiKey) return null
        val fetcher =
            if (runtimeConnectors != null) {
                runtimeConnectors.getById(tokens.provider.id)?.quotaFetcher
                    ?: throw AuthException.SignInFailed(
                        "No complete provider runtime for ${tokens.provider.id}",
                    )
            } else {
                fetchers?.getOrNull(tokens.provider)
            } ?: return null
        return when (
            val result = fetcher.fetch(ProviderCredentials(accessToken = tokens.accessToken))
        ) {
            is QuotaResult.Success -> result.snapshot
            is QuotaResult.Failure ->
                when (result.kind) {
                    QuotaErrorKind.Auth ->
                        throw InvalidApiKeyException(tokens.provider, result.authReason)
                    QuotaErrorKind.Network -> throw AuthException.Network(result.message)
                    else -> throw AuthException.SignInFailed(result.message)
                }
        }
    }

    /**
     * Stores [validated] for [accountId] when validation already fetched the quota, or refreshes
     * the account otherwise.
     */
    private suspend fun storeValidatedOrRefresh(accountId: String, validated: QuotaSnapshot?) {
        if (validated != null) {
            accounts.storeSnapshot(validated.copy(accountId = accountId))
        } else {
            accounts.refresh(accountId)
        }
    }

    /**
     * Stores the ZCode sign-in of the Z.AI account [accountId], which its resets need, next to its
     * API key. It replaces an earlier ZCode sign-in, then refreshes the account so its resets show.
     * A sign-in that finishes after the account was removed is dropped: nothing would sign it out.
     * It never runs at the same time as [signOut], so a sign-out cannot miss the credential it
     * saves.
     *
     * @throws DifferentAccountException when the ZCode account is already linked to another Z.AI
     *   account, or replaces an existing ZCode sign-in of [accountId] with another ZCode account.
     * @throws IOException when the token store keeps refusing the save.
     */
    /** Stores a secondary sign-in in a registered, provider-independent namespace. */
    public suspend fun signInToLinkedCredential(
        accountId: String,
        namespaceId: String,
        tokens: TokenSet,
    ) {
        val namespace =
            linkedCredentialNamespaces.firstOrNull { it.id == namespaceId }
                ?: throw NoSuchElementException("Unknown linked credential namespace $namespaceId")
        val saved = secondaryLock.withLock { saveSecondary(accountId, namespace, tokens) }
        if (saved) accounts.refresh(accountId)
    }

    /** Compatibility entry point; new integrations should use [signInToLinkedCredential]. */
    public suspend fun signInToZCode(accountId: String, tokens: TokenSet): Unit =
        signInToLinkedCredential(accountId, "zcode", tokens)

    /** Compatibility entry point; new integrations should use [signInToLinkedCredential]. */
    public suspend fun signInToCursor(accountId: String, tokens: TokenSet): Unit =
        signInToLinkedCredential(accountId, "cursor", tokens)

    /** Saves a linked credential; false when the parent account is gone. */
    private suspend fun saveSecondary(
        accountId: String,
        namespace: LinkedCredentialNamespace,
        tokens: TokenSet,
    ): Boolean {
        val currentAccounts = accounts.current().map { it.account }
        val account = currentAccounts.firstOrNull { it.id == accountId } ?: return false
        if (account.provider != tokens.provider) throw DifferentAccountException(accountId)
        findOtherLinkedAccount(account, currentAccounts, namespace, tokens)?.let { other ->
            throw DifferentAccountException(accountId = accountId, otherAccount = other)
        }

        val credentialId = namespace.storageId(accountId)
        repeat(SAVE_ATTEMPTS) {
            // Let the provider auth connector own canonical/legacy lookup and migration.
            // This keeps linked-credential identity rules in one place for every provider.
            val current = restoreLinkedCredential(account.provider, accountId, namespace)
            val canonical = current?.takeIf { stored -> stored.accountId == credentialId }
            if (isAnotherAccount(account, current, tokens)) {
                throw DifferentAccountException(accountId, expectedAccount = current?.label)
            }
            val saved =
                persistCredential(
                    credentialId,
                    tokens.copy(
                        providerAccountId = tokens.providerAccountId ?: current?.providerAccountId,
                        label = tokens.label ?: current?.label,
                    ),
                    expectedRevision = canonical?.revision,
                )
            if (saved != null) {
                return true
            }
        }
        throw IOException("Could not save linked credential ${namespace.id} for account $accountId")
    }

    private suspend fun findOtherLinkedAccount(
        account: Account,
        currentAccounts: List<Account>,
        namespace: LinkedCredentialNamespace,
        tokens: TokenSet,
    ): String? {
        for (other in
            currentAccounts.filter { it.id != account.id && it.provider == account.provider }) {
            val credential = restoreLinkedCredential(account.provider, other.id, namespace)
            if (credential != null && isSameAccount(credential, tokens)) {
                return other.nickname?.takeIf {
                    it.isNotBlank() &&
                        (it != account.nickname || other.label == other.provider.displayName)
                } ?: other.label
            }
        }
        return null
    }

    /**
     * Restores a linked credential through the same auth connector used for persistence. The
     * connector performs the canonical-key migration and validates provider ownership.
     */
    private suspend fun restoreLinkedCredential(
        provider: Provider,
        parentAccountId: String,
        namespace: LinkedCredentialNamespace,
    ): StoredCredential? {
        if (runtimeConnectors != null) {
            val connector =
                runtimeConnectors.getById(provider.id)
                    ?: throw IOException("No complete provider runtime for ${provider.id}")
            return connector.restoreLinked(parentAccountId, namespace)
        }
        if (authConnectors != null) {
            val connector =
                authConnectors.getById(provider.id)
                    ?: throw IOException("No provider auth connector for ${provider.id}")
            return connector.restoreLinked(parentAccountId, namespace)
        }
        val canonicalId = namespace.storageId(parentAccountId)
        store.loadForSure(canonicalId)?.let {
            return it
        }
        val legacyId = namespace.legacyStorageId(parentAccountId) ?: return null
        val legacy = store.loadForSure(legacyId) ?: return null
        val migrated = store.save(legacy.copy(accountId = canonicalId), expectedRevision = null)
        if (migrated != null) {
            store.delete(legacyId, legacy.revision)
            return migrated
        }
        return store.loadForSure(canonicalId)
    }

    /** Saves through the provider registry when the application has wired it. */
    private suspend fun persistCredential(
        accountId: String,
        tokens: TokenSet,
        expectedRevision: Long?,
    ): StoredCredential? {
        if (runtimeConnectors != null) {
            val connector =
                runtimeConnectors.getById(tokens.provider.id)
                    ?: throw IOException("No complete provider runtime for ${tokens.provider.id}")
            return connector.persist(accountId, tokens, expectedRevision)
        }
        authConnectors?.let { registry ->
            return registry.get(tokens.provider).persist(accountId, tokens, expectedRevision)
        }
        return store.save(tokens.toCredential(accountId), expectedRevision)
    }

    public suspend fun signOut(accountId: String) {
        secondaryLock.withLock {
            val provider =
                accounts.current().firstOrNull { it.account.id == accountId }?.account?.provider
            // Credentials first: when the store refuses, the account stays and the user can retry.
            // A late refresh cannot save them again, as it saves against the revision it read.
            val runtimeConnector = provider?.let { runtimeConnectors?.getById(it.id) }
            val authConnector =
                runtimeConnector?.auth ?: provider?.let { authConnectors?.getById(it.id) }
            if (authConnector != null) {
                authConnector.removeAccount(accountId)
                linkedCredentialNamespaces.forEach { namespace ->
                    authConnector.removeLinked(accountId, namespace)
                }
            } else {
                // A partially installed runtime may expose no complete connector. Local cleanup
                // must still succeed and must not depend on provider network availability.
                store.delete(accountId)
                linkedCredentialNamespaces.forEach { namespace ->
                    store.delete(namespace.storageId(accountId))
                    namespace.legacyStorageId(accountId)?.let { store.delete(it) }
                }
            }
            accounts.removeAccount(accountId)
            if (accounts.current().isEmpty()) {
                onAllSignedOut()
            }
        }
    }

    private companion object {
        const val SAVE_ATTEMPTS = 3
    }
}

/**
 * True when [tokens] are for another account than [account]. The provider's own account id decides
 * when both sides have one: Claude and Codex always send it, and Grok, Kimi and JetBrains do when
 * they send an ID token. Otherwise the email or login decides, when both sides have one. A sign-in
 * that names no account is accepted: Copilot, and the API keys of Z.AI and OpenCode Go. Nothing
 * tells those apart, and a key the user pastes is theirs to pick.
 */
private fun isAnotherAccount(
    account: Account,
    current: StoredCredential?,
    tokens: TokenSet,
): Boolean {
    if (account.provider != tokens.provider) return true
    val storedId = current?.providerAccountId
    val signedInId = tokens.providerAccountId
    if (storedId != null && signedInId != null) return storedId != signedInId
    val storedLabel = current?.label ?: return false
    val signedInLabel = tokens.label ?: return false
    return !storedLabel.equals(signedInLabel, ignoreCase = true)
}

private fun isSameAccount(other: StoredCredential, tokens: TokenSet): Boolean {
    val storedId = other.providerAccountId
    val signedInId = tokens.providerAccountId
    if (storedId != null && signedInId != null) return storedId == signedInId
    val storedLabel = other.label ?: return false
    val signedInLabel = tokens.label ?: return false
    return storedLabel.equals(signedInLabel, ignoreCase = true)
}
