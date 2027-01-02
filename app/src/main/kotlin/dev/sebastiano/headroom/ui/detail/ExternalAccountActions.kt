package dev.sebastiano.headroom.ui.detail

import androidx.compose.runtime.Immutable
import dev.sebastiano.headroom.model.UsagePoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** What the screens can do with the account of a runtime-installed provider. */
@Immutable
class ExternalAccountActions(
    val refresh: suspend (accountId: String) -> Unit = {},
    /** Removes the account and its sign-in for good. */
    val remove: suspend (accountId: String) -> Unit = {},
    /** Signs an existing account in again. */
    val reconnect: suspend (accountId: String) -> Unit = {},
    /** Enables or disables an account without deleting its sign-in. */
    val setEnabled: suspend (accountId: String, enabled: Boolean) -> Unit = { _, _ -> },
    val rename: suspend (accountId: String, nickname: String?) -> Unit = { _, _ -> },
    /** The stored usage history of one window of an account. */
    val quotaHistory: (accountId: String, windowId: String) -> Flow<List<UsagePoint>> = { _, _ ->
        flowOf(emptyList())
    },
)
