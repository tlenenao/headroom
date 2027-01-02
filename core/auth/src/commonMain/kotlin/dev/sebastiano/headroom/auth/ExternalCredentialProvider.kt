package dev.sebastiano.headroom.auth

import dev.sebastiano.headroom.model.ProviderId
import kotlin.time.Clock
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Refreshes one provider's external credential using that provider's own token endpoint. */
public fun interface ExternalCredentialRefresher {
    public suspend fun refresh(credential: ExternalStoredCredential): ExternalStoredCredential
}

/**
 * Returns usable external credentials and persists token rotations with revision-checked writes.
 * Calls for the same provider/account are coalesced within this process.
 */
public class ExternalCredentialProvider(
    private val store: ExternalCredentialStore,
    private val refreshers: Map<ProviderId, ExternalCredentialRefresher>,
    private val clock: Clock = Clock.System,
) {
    private data class Key(val providerId: ProviderId, val accountId: String)

    private class LockEntry(
        val mutex: Mutex = Mutex(),
        var users: Int = 0,
    )

    private val mutexes = mutableMapOf<Key, LockEntry>()
    private val mutexesLock = SynchronizedObject()

    public suspend fun validCredential(
        providerId: ProviderId,
        accountId: String,
    ): ExternalStoredCredential =
        withCredentialLock(Key(providerId, accountId)) {
            val current =
                store.load(providerId, accountId) ?: throw AuthException.NotSignedIn(accountId)
            requireIdentity(current, providerId, accountId)
            if (!current.isExpired(clock.now())) return@withCredentialLock current

            val refresher = refreshers[providerId] ?: throw AuthException.SignInExpired(accountId)
            if (current.refreshToken == null) throw AuthException.SignInExpired(accountId)

            val refreshed =
                try {
                    refresher.refresh(current)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
                    // A different process/provider instance may have rotated the credential while
                    // this refresh failed. Prefer that newer valid record even for transport or
                    // unexpected provider failures; never swallow coroutine cancellation.
                    return@withCredentialLock newerValid(current, providerId, accountId)
                        ?: throw failure
                }
            requireIdentity(refreshed, providerId, accountId)
            store.save(refreshed.copy(revision = current.revision), current.revision)
                ?: newerValid(current, providerId, accountId)
                ?: throw AuthException.SignInExpired(accountId)
        }

    private suspend fun <T> withCredentialLock(
        key: Key,
        operation: suspend () -> T,
    ): T {
        // Count both the active holder and queued callers. Removing an unused entry avoids
        // retaining one Mutex forever for every account ever seen by this process.
        val entry =
            synchronized(mutexesLock) {
                mutexes.getOrPut(key) { LockEntry() }.also { it.users++ }
            }
        return try {
            entry.mutex.withLock { operation() }
        } finally {
            synchronized(mutexesLock) {
                entry.users--
                if (entry.users == 0 && mutexes[key] === entry) {
                    mutexes.remove(key)
                }
            }
        }
    }

    private suspend fun newerValid(
        current: ExternalStoredCredential,
        providerId: ProviderId,
        accountId: String,
    ): ExternalStoredCredential? {
        val latest = store.load(providerId, accountId) ?: throw AuthException.NotSignedIn(accountId)
        requireIdentity(latest, providerId, accountId)
        return latest.takeIf { it.revision != current.revision && !it.isExpired(clock.now()) }
    }

    private fun requireIdentity(
        credential: ExternalStoredCredential,
        providerId: ProviderId,
        accountId: String,
    ) {
        require(credential.providerId == providerId && credential.accountId == accountId) {
            "External credential identity does not match the requested provider account"
        }
    }
}
