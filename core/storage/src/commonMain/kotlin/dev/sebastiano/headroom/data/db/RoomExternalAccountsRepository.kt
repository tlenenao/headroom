package dev.sebastiano.headroom.data.db

import dev.sebastiano.headroom.model.ExternalAccount
import dev.sebastiano.headroom.model.ExternalAccountsRepository
import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.ProviderId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Room-backed catalogue for dynamically installed providers. It reuses the existing accounts table
 * and therefore needs no schema migration; unknown provider ids are filtered out of the legacy
 * enum-backed account stream and exposed here instead.
 */
public class RoomExternalAccountsRepository(
    private val dao: QuotaDao,
    private val order: AccountOrderDao,
    scope: CoroutineScope,
) : ExternalAccountsRepository {
    override val accounts: StateFlow<List<ExternalAccount>> =
        dao.observeAccounts()
            .map { rows -> rows.mapNotNull { it.account.toExternal() } }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    override suspend fun current(): List<ExternalAccount> =
        dao.accounts().mapNotNull { it.toExternal() }

    private fun AccountEntity.toExternal(): ExternalAccount? {
        val providerId = ProviderId.parseOrNull(provider) ?: return null
        if (Provider.fromId(providerId.value) != null) return null
        return ExternalAccount(
            id = id,
            providerId = providerId,
            label = label,
            nickname = nickname,
            isEnabled = isEnabled,
            isDefault = isDefault,
        )
    }

    override suspend fun addAccount(account: ExternalAccount) {
        require(Provider.fromId(account.providerId.value) == null)
        check(
            order.insertAccountLast(
                AccountEntity(
                    id = account.id,
                    provider = account.providerId.value,
                    label = account.label,
                    planLabel = null,
                    fetchedAtEpochMs = null,
                    lastError = null,
                    isEnabled = account.isEnabled,
                    isDefault = false,
                ),
            ),
        ) {
            "Account id is already used by another provider"
        }
    }

    override suspend fun removeAccount(accountId: String) {
        val existing = order.account(accountId) ?: return
        require(Provider.fromId(existing.provider) == null) {
            "This repository cannot remove a built-in provider account"
        }
        dao.deleteAccount(accountId)
    }

    override suspend fun renameAccount(accountId: String, nickname: String?) {
        requireExternal(accountId)
        dao.setNickname(accountId, nickname?.trim()?.ifEmpty { null })
    }

    override suspend fun relabelAccount(accountId: String, label: String) {
        require(label.isNotBlank())
        requireExternal(accountId)
        dao.setLabel(accountId, label)
    }

    override suspend fun setAccountEnabled(accountId: String, enabled: Boolean) {
        requireExternal(accountId)
        check(order.updateEnabled(accountId, enabled) == 1) { "Account does not exist: $accountId" }
    }

    override suspend fun setDefaultAccount(providerId: ProviderId, accountId: String?) {
        require(Provider.fromId(providerId.value) == null)
        if (accountId != null) {
            val target = order.account(accountId)
            require(target != null && target.provider == providerId.value && target.isEnabled) {
                "Default account must exist, belong to the provider, and be enabled"
            }
        }
        order.setDefault(providerId.value, accountId)
    }

    override suspend fun selectAccount(
        providerId: ProviderId,
        accountId: String?,
    ): ExternalAccount? {
        require(Provider.fromId(providerId.value) == null)
        val row =
            if (accountId != null) {
                order.account(accountId)?.takeIf { it.provider == providerId.value && it.isEnabled }
            } else {
                order.preferredEnabled(providerId.value)
            } ?: return null
        return ExternalAccount(
            id = row.id,
            providerId = providerId,
            label = row.label,
            nickname = row.nickname,
            isEnabled = row.isEnabled,
            isDefault = row.isDefault,
        )
    }

    override suspend fun reorderAccounts(orderedIds: List<String>) {
        order.reorderAccounts(orderedIds)
    }

    private suspend fun requireExternal(accountId: String) {
        val row = order.account(accountId) ?: error("Account does not exist: $accountId")
        require(Provider.fromId(row.provider) == null) {
            "This repository only manages external provider accounts"
        }
    }
}
