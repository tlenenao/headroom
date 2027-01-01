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

    private val mutexes = mutableMapOf<Key, Mutex>()
    private val mutexesLock = SynchronizedObject()

    public suspend fun validCredential(
        providerId: ProviderId,
        accountId: String,
    ): ExternalStoredCredential =
        synchronized(mutexesLock) {
            mutexes.getOrPut(Key(providerId, accountId)) { Mutex() }
        }.withLock {
            val current = store.load(providerId, accountId)
                ?: throw AuthException.NotSignedIn(accountId)
            requireIdentity(current, providerId, accountId)
            if (!current.isExpired(clock.now())) return@withLock current

            val refresher = refreshers[providerId]
                ?: throw AuthException.SignInExpired(accountId)
            if (current.refreshToken == null) throw AuthException.SignInExpired(accountId)

            val refreshed = try {
                refresher.refresh(current)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // A different process/provider instance may have rotated the credential while
                // this refresh failed. Prefer that newer valid record even for transport or
                // unexpected provider failures; never swallow coroutine cancellation.
                return@withLock newerValid(current, providerId, accountId) ?: throw failure
            }
            requireIdentity(refreshed, providerId, accountId)
            store.save(refreshed.copy(revision = current.revision), current.revision)
                ?: newerValid(current, providerId, accountId)
                ?: throw AuthException.SignInExpired(accountId)
        }

    private suspend fun newerValid(
        current: ExternalStoredCredential,
        providerId: ProviderId,
        accountId: String,
    ): ExternalStoredCredential? {
        val latest = store.load(providerId, accountId)
            ?: throw AuthException.NotSignedIn(accountId)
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
