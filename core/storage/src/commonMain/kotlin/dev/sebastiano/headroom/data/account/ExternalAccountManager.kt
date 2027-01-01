package dev.sebastiano.headroom.data.account

import dev.sebastiano.headroom.auth.ExternalStoredCredential
import dev.sebastiano.headroom.auth.ExternalCredentialStore
import dev.sebastiano.headroom.model.ExternalAccount
import dev.sebastiano.headroom.model.ExternalAccountsRepository
import dev.sebastiano.headroom.model.ExternalQuotaRepository
import dev.sebastiano.headroom.model.ExternalQuotaSnapshot
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.quota.ProviderQuotaResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates persisted external account metadata with the installed authentication/quota runtime.
 * It deliberately keeps credentials in the secure credential store and metadata in Room.
 */
public class ExternalAccountManager(
    private val accounts: ExternalAccountsRepository,
    private val runtimes: ProviderRuntimeRegistry,
    private val quotas: ExternalQuotaRepository,
    private val credentials: ExternalCredentialStore? = null,
) {
    // Serialize account creation and permanent deletion so a late sign-in cannot resurrect a
    // credential or catalogue row after the user has removed that account.
    private data class AccountLifecycleKey(val providerId: ProviderId, val accountId: String)

    private class AccountLifecycleLock(
        val mutex: Mutex = Mutex(),
        var users: Int = 0,
    )

    private val lifecycleMutex = Mutex()
    private val accountLifecycleLocks = mutableMapOf<AccountLifecycleKey, AccountLifecycleLock>()

    private suspend fun <T> withAccountLifecycleLock(
        providerId: ProviderId,
        accountId: String,
        operation: suspend () -> T,
    ): T {
        val key = AccountLifecycleKey(providerId, accountId)
        // Count holders and queued callers so an entry is only discarded once nobody can still
        // acquire its Mutex. This bounds memory use as accounts are added and removed over time.
        val entry = lifecycleMutex.withLock {
            accountLifecycleLocks.getOrPut(key) { AccountLifecycleLock() }.also { it.users++ }
        }
        return try {
            entry.mutex.withLock { operation() }
        } finally {
            lifecycleMutex.withLock {
                entry.users--
                if (entry.users == 0 && accountLifecycleLocks[key] === entry) {
                    accountLifecycleLocks.remove(key)
                }
            }
        }
    }

    /** Signs in, then publishes the account in the persistent account catalogue. */
    public suspend fun signIn(providerId: ProviderId, accountId: String): ExternalAccount =
        withAccountLifecycleLock(providerId, accountId) {
        require(accountId.isNotBlank()) { "Account id cannot be blank" }
        // Do not authenticate into an identity that is already catalogued: runtime.signIn()
        // persists credentials before addAccount() detects the duplicate, and cleanup would
        // otherwise delete the existing account's credential.
        check(accounts.accounts.value.none { it.id == accountId }) {
            "External account already exists: $accountId"
        }
        val runtime = runtimes.getExternalRuntimeById(providerId)
            ?: error("No complete external runtime is installed for $providerId")
        val credential: ExternalStoredCredential = runtime.signIn(accountId)
        val account = ExternalAccount(
            id = accountId,
            providerId = providerId,
            label = credential.providerAccountId?.takeIf { it.isNotBlank() } ?: accountId,
        )
        try {
            accounts.addAccount(account)
        } catch (failure: Throwable) {
            // addAccount() is suspending: cancellation can arrive after the runtime has already
            // persisted the credential. Complete the compensating deletion despite cancellation,
            // while preserving the original insert/cancellation failure for the caller.
            try {
                withContext(NonCancellable) {
                    runtime.removeAccount(accountId)
                }
            } catch (_: Throwable) {
                // Preserve the original failure; a cleanup failure must not mask cancellation.
            }
            throw failure
        }
        account
    }

    /** Fetches fresh quota for a persisted account using its provider's validated credentials. */
    public suspend fun refresh(accountId: String): ProviderQuotaResult {
        val account = accounts.accounts.value.firstOrNull { it.id == accountId }
            ?: error("External account does not exist: $accountId")
        val runtime = runtimes.getExternalRuntimeById(account.providerId)
            ?: error("No complete external runtime is installed for ${account.providerId}")
        return when (val result = runtime.fetchQuota(accountId)) {
            is ProviderQuotaResult.Success -> {
                quotas.storeSnapshot(
                    ExternalQuotaSnapshot(
                        providerId = result.snapshot.providerId,
                        accountId = result.snapshot.accountId,
                        planLabel = result.snapshot.planLabel,
                        windows = result.snapshot.windows,
                        fetchedAt = result.snapshot.fetchedAt,
                        balance = result.snapshot.balance,
                    ),
                )
                result
            }
            is ProviderQuotaResult.Failure -> {
                quotas.recordFailure(accountId, result.kind)
                result
            }
        }
    }

    /** Removes local credentials and metadata. This does not claim remote token revocation. */
    public suspend fun removeAccount(accountId: String) {
        val initialAccount = accounts.accounts.value.firstOrNull { it.id == accountId } ?: return
        withAccountLifecycleLock(initialAccount.providerId, accountId) {
        val account = accounts.accounts.value.firstOrNull { it.id == accountId } ?: return@withAccountLifecycleLock
        val runtime = runtimes.getExternalRuntimeById(account.providerId)
        if (runtime != null) {
            val removed = runtime.removeAccount(accountId)
            if (!removed) {
                // A runtime can report "not found" when its credential payload is unreadable.
                // The durable store can still purge the account-scoped entry without decoding it.
                credentials?.deleteIfPresent(account.providerId, accountId)
            }
        } else {
            // Runtime unregistration preserves credentials for a possible reinstall. Permanent
            // deletion must nevertheless work while the provider implementation is absent.
            val store = credentials
                ?: error("Cannot remove credentials while ${account.providerId} authentication is unavailable")
            val credential = store.load(account.providerId, accountId)
            if (credential != null) {
                check(store.delete(account.providerId, accountId, credential.revision)) {
                    "External credentials changed while removing account $accountId"
                }
            } else {
                // A null read can mean either absence or an unreadable encrypted payload.
                // Ask the store to perform an identity-scoped purge before dropping metadata.
                store.deleteIfPresent(account.providerId, accountId)
            }
        }
        accounts.removeAccount(accountId)
        }
    }

    /**
     * Refreshes every enabled external account once, in catalogue order. Disabled accounts are
     * deliberately left untouched; one provider failure is returned alongside the other results
     * and does not prevent subsequent accounts from refreshing.
     */
    public suspend fun refreshEnabledAccounts(): Map<String, ProviderQuotaResult> {
        val targets = accounts.accounts.value.filter { it.isEnabled }
        val results = linkedMapOf<String, ProviderQuotaResult>()
        targets.forEach { account ->
            val runtime = runtimes.getExternalRuntimeById(account.providerId)
            if (runtime == null) {
                val failure = ProviderQuotaResult.Failure(
                    QuotaErrorKind.Auth,
                    "No complete external runtime is installed for ${account.providerId}",
                )
                quotas.recordFailure(account.id, failure.kind)
                results[account.id] = failure
            } else {
                results[account.id] =
                    try {
                        refresh(account.id)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        quotas.recordFailure(account.id, QuotaErrorKind.Unknown)
                        ProviderQuotaResult.Failure(
                            QuotaErrorKind.Unknown,
                            "External quota refresh failed unexpectedly",
                        )
                    }
            }
        }
        return results
    }

    /**
     * Permanently removes all local accounts for a provider, including their credentials and
     * persisted quota history. Runtime unregistration alone intentionally preserves these records.
     */
    public suspend fun removeProviderAccounts(providerId: ProviderId) {
        val targets = accounts.accounts.value.filter { it.providerId == providerId }
        if (targets.isEmpty()) return
        // Account deletion is explicit and must remain available after runtime uninstallation.
        targets.forEach { account -> removeAccount(account.id) }
    }

    public suspend fun renameAccount(accountId: String, nickname: String?) =
        accounts.renameAccount(accountId, nickname)

    public suspend fun relabelAccount(accountId: String, label: String) =
        accounts.relabelAccount(accountId, label)

    public suspend fun setAccountEnabled(accountId: String, enabled: Boolean) =
        accounts.setAccountEnabled(accountId, enabled)

    public suspend fun setDefaultAccount(providerId: ProviderId, accountId: String?) =
        accounts.setDefaultAccount(providerId, accountId)

    public suspend fun reorderAccounts(orderedIds: List<String>) =
        accounts.reorderAccounts(orderedIds)
}
