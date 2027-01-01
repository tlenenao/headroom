package dev.sebastiano.headroom.data.account

import dev.sebastiano.headroom.auth.ExternalStoredCredential
import dev.sebastiano.headroom.model.ExternalAccount
import dev.sebastiano.headroom.model.ExternalAccountsRepository
import dev.sebastiano.headroom.model.ExternalQuotaRepository
import dev.sebastiano.headroom.model.ExternalQuotaSnapshot
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.quota.ProviderQuotaResult

/**
 * Coordinates persisted external account metadata with the installed authentication/quota runtime.
 * It deliberately keeps credentials in the secure credential store and metadata in Room.
 */
public class ExternalAccountManager(
    private val accounts: ExternalAccountsRepository,
    private val runtimes: ProviderRuntimeRegistry,
    private val quotas: ExternalQuotaRepository,
) {
    /** Signs in, then publishes the account in the persistent account catalogue. */
    public suspend fun signIn(providerId: ProviderId, accountId: String): ExternalAccount {
        require(accountId.isNotBlank()) { "Account id cannot be blank" }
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
            // Do not leave a credential with no discoverable account record after a failed insert.
            runtime.removeAccount(accountId)
            throw failure
        }
        return account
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
        val account = accounts.accounts.value.firstOrNull { it.id == accountId } ?: return
        val runtime = runtimes.getExternalRuntimeById(account.providerId)
            ?: error("Cannot remove credentials while ${account.providerId} authentication is unavailable")
        runtime.removeAccount(accountId)
        accounts.removeAccount(accountId)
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
