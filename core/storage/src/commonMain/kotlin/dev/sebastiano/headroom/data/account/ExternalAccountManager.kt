package dev.sebastiano.headroom.data.account

import dev.sebastiano.headroom.auth.ExternalCredentialStore
import dev.sebastiano.headroom.auth.ExternalStoredCredential
import dev.sebastiano.headroom.model.ExternalAccount
import dev.sebastiano.headroom.model.ExternalAccountsRepository
import dev.sebastiano.headroom.model.ExternalQuotaRepository
import dev.sebastiano.headroom.model.ExternalQuotaSnapshot
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.quota.ProviderQuotaResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
    private class AccountLifecycleLock(
        val mutex: Mutex = Mutex(),
        var users: Int = 0,
    )

    private val refreshStateMutex = Mutex()
    private val refreshCounts = mutableMapOf<String, Int>()
    private val mutableRefreshingAccountIds = MutableStateFlow<Set<String>>(emptySet())
    public val refreshingAccountIds: StateFlow<Set<String>> = mutableRefreshingAccountIds

    private suspend fun setRefreshing(accountId: String, refreshing: Boolean) {
        refreshStateMutex.withLock {
            val count = refreshCounts[accountId] ?: 0
            if (refreshing) {
                refreshCounts[accountId] = count + 1
                mutableRefreshingAccountIds.value = mutableRefreshingAccountIds.value + accountId
            } else if (count <= 1) {
                refreshCounts.remove(accountId)
                mutableRefreshingAccountIds.value = mutableRefreshingAccountIds.value - accountId
            } else {
                refreshCounts[accountId] = count - 1
            }
        }
    }

    private val lifecycleMutex = Mutex()
    private val accountLifecycleLocks = mutableMapOf<String, AccountLifecycleLock>()
    private val providerLifecycleLocks = mutableMapOf<ProviderId, AccountLifecycleLock>()

    private suspend fun <T> withProviderLifecycleLock(
        providerId: ProviderId,
        operation: suspend () -> T,
    ): T {
        val entry = lifecycleMutex.withLock {
            providerLifecycleLocks
                .getOrPut(providerId) { AccountLifecycleLock() }
                .also { it.users++ }
        }
        return try {
            entry.mutex.withLock { operation() }
        } finally {
            withContext(NonCancellable) {
                lifecycleMutex.withLock {
                    entry.users--
                    if (entry.users == 0 && providerLifecycleLocks[providerId] === entry) {
                        providerLifecycleLocks.remove(providerId)
                    }
                }
            }
        }
    }

    private suspend fun <T> withAccountLifecycleLock(
        accountId: String,
        operation: suspend () -> T,
    ): T {
        // Count holders and queued callers so an entry is only discarded once nobody can still
        // acquire its Mutex. This bounds memory use as accounts are added and removed over time.
        val entry = lifecycleMutex.withLock {
            accountLifecycleLocks.getOrPut(accountId) { AccountLifecycleLock() }.also { it.users++ }
        }
        return try {
            entry.mutex.withLock { operation() }
        } finally {
            withContext(NonCancellable) {
                lifecycleMutex.withLock {
                    entry.users--
                    if (entry.users == 0 && accountLifecycleLocks[accountId] === entry) {
                        accountLifecycleLocks.remove(accountId)
                    }
                }
            }
        }
    }

    /** Signs in, then publishes the account in the persistent account catalogue. */
    public suspend fun signIn(providerId: ProviderId, accountId: String): ExternalAccount =
        withProviderLifecycleLock(providerId) {
            withAccountLifecycleLock(accountId) {
                require(accountId.isNotBlank()) { "Account id cannot be blank" }
                // Do not authenticate into an identity that is already catalogued: runtime.signIn()
                // persists credentials before addAccount() detects the duplicate, and cleanup would
                // otherwise delete the existing account's credential.
                check(accounts.accounts.value.none { it.id == accountId }) {
                    "External account already exists: $accountId"
                }
                val runtime =
                    runtimes.getExternalRuntimeById(providerId)
                        ?: error("No complete external runtime is installed for $providerId")
                val credential: ExternalStoredCredential = runtime.signIn(accountId)
                val account =
                    ExternalAccount(
                        id = accountId,
                        providerId = providerId,
                        label =
                            credential.providerAccountId?.takeIf { it.isNotBlank() } ?: accountId,
                    )
                try {
                    accounts.addAccount(account)
                } catch (
                    // Rolls the credential back whatever failed, then rethrows.
                    @Suppress("TooGenericExceptionCaught") failure: Throwable,) {
                    // addAccount() is suspending: cancellation can arrive after the runtime has
                    // already
                    // persisted the credential. Complete the compensating deletion despite
                    // cancellation,
                    // while preserving the original insert/cancellation failure for the caller.
                    withContext(NonCancellable) {
                        try {
                            val removed = runtime.removeAccount(accountId)
                            if (!removed) {
                                // The runtime may be unable to decode a persisted credential. The
                                // identity-scoped store purge is safe because this sign-in never
                                // published the account and its ID was checked as unused above.
                                credentials?.deleteIfPresent(providerId, accountId)
                            }
                        } catch (_: Throwable) {
                            // A partially failed runtime cleanup must not leave an orphaned secret
                            // when
                            // the durable store can still remove it without decoding.
                            try {
                                credentials?.deleteIfPresent(providerId, accountId)
                            } catch (_: Throwable) {
                                // Preserve the original insert/cancellation failure.
                            }
                        }
                    }
                    throw failure
                }
                account
            }
        }

    /**
     * Re-runs the provider's interactive authentication for an existing account, replacing its
     * credential only after the provider flow succeeds, then fetches a fresh quota snapshot.
     */
    public suspend fun reconnect(accountId: String): ProviderQuotaResult {
        val initialAccount =
            accounts.accounts.value.firstOrNull { it.id == accountId }
                ?: error("External account does not exist: $accountId")
        return withProviderLifecycleLock(initialAccount.providerId) {
            withAccountLifecycleLock(accountId) {
                val account =
                    accounts.accounts.value.firstOrNull { it.id == accountId }
                        ?: error("External account does not exist: $accountId")
                check(account.isEnabled) { "External account is disabled: $accountId" }
                val runtime =
                    runtimes.getExternalRuntimeById(account.providerId)
                        ?: error(
                            "No complete external runtime is installed for ${account.providerId}",
                        )
                runtime.signIn(accountId)
                refresh(accountId)
            }
        }
    }

    /** Fetches fresh quota for a persisted account using its provider's validated credentials. */
    public suspend fun refresh(accountId: String): ProviderQuotaResult {
        val account =
            accounts.accounts.value.firstOrNull { it.id == accountId }
                ?: error("External account does not exist: $accountId")
        check(account.isEnabled) { "External account is disabled: $accountId" }
        val runtime =
            runtimes.getExternalRuntimeById(account.providerId)
                ?: error("No complete external runtime is installed for ${account.providerId}")
        setRefreshing(accountId, true)
        try {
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
        } finally {
            withContext(NonCancellable) { setRefreshing(accountId, false) }
        }
    }

    /** Removes local credentials and metadata. This does not claim remote token revocation. */
    public suspend fun removeAccount(accountId: String) {
        withAccountLifecycleLock(accountId) {
            val account =
                accounts.current().firstOrNull { it.id == accountId }
                    ?: return@withAccountLifecycleLock
            val runtime = runtimes.getExternalRuntimeById(account.providerId)
            if (runtime != null) {
                val removed = runtime.removeAccount(accountId)
                if (!removed) {
                    // A runtime can report "not found" when its credential payload is unreadable.
                    // The durable store can still purge the account-scoped entry without decoding
                    // it.
                    credentials?.deleteIfPresent(account.providerId, accountId)
                }
            } else {
                // Runtime unregistration preserves credentials for a possible reinstall. Permanent
                // deletion must nevertheless work while the provider implementation is absent.
                val store =
                    credentials
                        ?: error(
                            "Cannot remove credentials while ${account.providerId} authentication is unavailable",
                        )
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
     * deliberately left untouched; one provider failure is returned alongside the other results and
     * does not prevent subsequent accounts from refreshing.
     */
    public suspend fun refreshEnabledAccounts(): Map<String, ProviderQuotaResult> {
        val targets = accounts.accounts.value.filter { it.isEnabled }
        val results = linkedMapOf<String, ProviderQuotaResult>()
        targets.forEach { account ->
            val runtime = runtimes.getExternalRuntimeById(account.providerId)
            if (runtime == null) {
                val failure =
                    ProviderQuotaResult.Failure(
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
    public suspend fun removeProviderAccounts(providerId: ProviderId): Unit =
        withProviderLifecycleLock(providerId) {
            // Snapshot only after acquiring the provider lock: sign-ins already in progress
            // finish before this point, and new sign-ins wait until the entire purge completes.
            val targets = accounts.current().filter { it.providerId == providerId }
            // Account deletion is explicit and remains available after runtime uninstallation.
            targets.forEach { account -> removeAccount(account.id) }
        }

    public suspend fun renameAccount(accountId: String, nickname: String?): Unit =
        accounts.renameAccount(accountId, nickname)

    public suspend fun relabelAccount(accountId: String, label: String): Unit =
        accounts.relabelAccount(accountId, label)

    public suspend fun setAccountEnabled(accountId: String, enabled: Boolean): Unit =
        accounts.setAccountEnabled(accountId, enabled)

    public suspend fun setDefaultAccount(providerId: ProviderId, accountId: String?): Unit =
        accounts.setDefaultAccount(providerId, accountId)

    public suspend fun reorderAccounts(orderedIds: List<String>): Unit =
        accounts.reorderAccounts(orderedIds)
}
