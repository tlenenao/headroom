package dev.sebastiano.headroom.model

import kotlinx.coroutines.flow.StateFlow

/** An account belonging to a dynamically installed provider, whose id is not in [Provider]. */
public data class ExternalAccount(
    val id: String,
    val providerId: ProviderId,
    val label: String,
    val nickname: String? = null,
    val isEnabled: Boolean = true,
    val isDefault: Boolean = false,
) {
    init {
        require(Provider.fromId(providerId.value) == null) {
            "Built-in providers must use the built-in Account model"
        }
        require(id.isNotBlank()) { "Account id cannot be blank" }
        require(label.isNotBlank()) { "Account label cannot be blank" }
    }

    public val name: String
        get() = nickname ?: providerId.value
}

/**
 * Persistent account metadata for providers installed at runtime. Credentials remain in the
 * encrypted external credential store; this repository never receives or stores secrets.
 */
public interface ExternalAccountsRepository {
    public val accounts: StateFlow<List<ExternalAccount>>

    /** The committed accounts. [accounts] can lag behind a write that just returned. */
    public suspend fun current(): List<ExternalAccount>

    public suspend fun addAccount(account: ExternalAccount)

    public suspend fun removeAccount(accountId: String)

    public suspend fun renameAccount(accountId: String, nickname: String?)

    public suspend fun relabelAccount(accountId: String, label: String)

    public suspend fun setAccountEnabled(accountId: String, enabled: Boolean)

    public suspend fun setDefaultAccount(providerId: ProviderId, accountId: String?)

    public suspend fun selectAccount(
        providerId: ProviderId,
        accountId: String? = null,
    ): ExternalAccount?

    public suspend fun reorderAccounts(orderedIds: List<String>)
}
