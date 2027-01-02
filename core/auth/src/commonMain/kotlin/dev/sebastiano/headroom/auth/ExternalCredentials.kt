package dev.sebastiano.headroom.auth

import dev.sebastiano.headroom.model.ProviderId
import kotlin.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Credential record for a provider outside the built-in [dev.sebastiano.headroom.model.Provider]
 * enum. Its identity is the pair (providerId, accountId), never an enum ordinal or display name.
 *
 * Revisions are assigned by [ExternalCredentialStore] and used for compare-and-swap updates.
 */
public data class ExternalStoredCredential(
    val providerId: ProviderId,
    val accountId: String,
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresAt: Instant? = null,
    val providerAccountId: String? = null,
    val idToken: String? = null,
    val baseUrl: String? = null,
    /**
     * Public OAuth client identity and endpoint required to refresh dynamically registered clients.
     */
    val oauthClientId: String? = null,
    val oauthTokenEndpoint: String? = null,
    val revision: Long = 0,
) {
    init {
        require(accountId.isNotBlank()) { "An external credential needs an account id" }
        require(accessToken.isNotBlank()) { "An external credential needs an access token" }
        require(revision >= 0) { "Credential revisions cannot be negative" }
    }

    public fun isExpired(now: Instant): Boolean = expiresAt?.let { it <= now } ?: false

    override fun toString(): String =
        "ExternalStoredCredential(providerId=$providerId, accountId=$accountId, " +
            "expiresAt=$expiresAt, revision=$revision, tokens=<redacted>)"
}

/**
 * Storage contract for open-ended provider credentials. Implementations must isolate records by
 * both provider and account, encrypt secrets at rest, and make save/delete compare-and-swap
 * operations atomic. A provider uninstall must not implicitly delete these records.
 */
public interface ExternalCredentialStore {
    public suspend fun load(providerId: ProviderId, accountId: String): ExternalStoredCredential?

    /** Returns the saved record with an increased revision, or null when the CAS check fails. */
    public suspend fun save(
        credential: ExternalStoredCredential,
        expectedRevision: Long?,
    ): ExternalStoredCredential?

    /** Deletes only the matching revision; false means the record changed or was absent. */
    public suspend fun delete(
        providerId: ProviderId,
        accountId: String,
        expectedRevision: Long,
    ): Boolean

    /**
     * Permanently removes any stored entry for an explicitly deleted account. Implementations with
     * unreadable payloads may override this to purge them safely.
     */
    public suspend fun deleteIfPresent(providerId: ProviderId, accountId: String): Boolean {
        val credential = load(providerId, accountId) ?: return false
        return delete(providerId, accountId, credential.revision)
    }
}

/** In-memory implementation for tests and ephemeral runtimes. */
public class InMemoryExternalCredentialStore : ExternalCredentialStore {
    private data class Key(val providerId: ProviderId, val accountId: String)

    private val mutex = Mutex()
    private val credentials = mutableMapOf<Key, ExternalStoredCredential>()
    private val lastRevisions = mutableMapOf<Key, Long>()

    override suspend fun load(
        providerId: ProviderId,
        accountId: String,
    ): ExternalStoredCredential? = mutex.withLock {
        credentials[Key(providerId, accountId)]
    }

    override suspend fun save(
        credential: ExternalStoredCredential,
        expectedRevision: Long?,
    ): ExternalStoredCredential? = mutex.withLock {
        val key = Key(credential.providerId, credential.accountId)
        if (credentials[key]?.revision != expectedRevision) return@withLock null
        val revision = (lastRevisions[key] ?: 0L) + 1L
        credential.copy(revision = revision).also {
            credentials[key] = it
            lastRevisions[key] = revision
        }
    }

    override suspend fun delete(
        providerId: ProviderId,
        accountId: String,
        expectedRevision: Long,
    ): Boolean = mutex.withLock {
        val key = Key(providerId, accountId)
        if (credentials[key]?.revision != expectedRevision) return@withLock false
        credentials.remove(key)
        true
    }
}
