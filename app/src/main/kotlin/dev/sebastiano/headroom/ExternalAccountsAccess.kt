package dev.sebastiano.headroom

import dev.sebastiano.headroom.data.DataGraph
import dev.sebastiano.headroom.model.ExternalAccountState
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.ui.accounts.ExternalProviderOption
import dev.sebastiano.headroom.ui.detail.ExternalAccountActions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/**
 * The accounts of runtime-installed providers, as the app reaches them. They are kept apart from
 * the built-in [dev.sebastiano.headroom.model.Provider] accounts.
 */
class ExternalAccountsAccess(
    val states: StateFlow<List<ExternalAccountState>> = MutableStateFlow(emptyList()),
    val providers: List<ExternalProviderOption> = emptyList(),
    /** Signs a new account in. */
    val connect: suspend (ProviderId, accountId: String) -> Unit = { _, _ -> },
    val actions: ExternalAccountActions = ExternalAccountActions(),
) {
    companion object {
        /** The accounts of [data]; none without the data layer. */
        fun of(data: DataGraph?): ExternalAccountsAccess {
            fun manager(unavailable: String) = data?.externalAccounts ?: error(unavailable)
            val management = "External account management is unavailable"
            return ExternalAccountsAccess(
                states = data?.externalAccountStates ?: MutableStateFlow(emptyList()),
                providers =
                    data
                        ?.providerRuntime
                        ?.allExternal()
                        ?.map { ExternalProviderOption(it.providerId, it.metadata.displayName) }
                        .orEmpty(),
                connect = { providerId, accountId ->
                    val accounts = manager("External account sign-in is unavailable")
                    accounts.signIn(providerId, accountId)
                    // Populate the newly connected account immediately; failures are persisted
                    // in ExternalAccountState and can be retried from the account row.
                    accounts.refresh(accountId)
                },
                actions =
                    ExternalAccountActions(
                        refresh = {
                            manager("External account refresh is unavailable").refresh(it)
                        },
                        remove = { data?.externalAccounts?.removeAccount(it) },
                        reconnect = {
                            manager("External account re-authentication is unavailable")
                                .reconnect(it)
                        },
                        setEnabled = { accountId, enabled ->
                            manager(management).setAccountEnabled(accountId, enabled)
                        },
                        rename = { accountId, nickname ->
                            manager(management).renameAccount(accountId, nickname)
                        },
                        quotaHistory = { accountId, windowId ->
                            data?.externalQuotaHistory(accountId, windowId) ?: flowOf(emptyList())
                        },
                    ),
            )
        }
    }
}
