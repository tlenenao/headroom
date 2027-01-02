package dev.sebastiano.headroom.ui.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.sebastiano.headroom.model.ExternalAccountState

/** The accounts of runtime-installed providers, then one button to connect to each provider. */
internal fun LazyListScope.externalAccountItems(
    state: AccountsUiState,
    actions: AccountsActions,
    modifier: Modifier,
) {
    if (state.externalAccounts.isEmpty() && state.externalProviders.isEmpty()) return
    item {
        Text(
            text = "External providers",
            style = MaterialTheme.typography.titleMedium,
            modifier = modifier.padding(top = SECTION_SPACING),
        )
    }
    state.externalError?.let { error ->
        item {
            Text(
                text = error,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = modifier,
            )
        }
    }
    items(state.externalAccounts, key = { "external-${it.account.id}" }) { external ->
        ExternalAccountItem(
            external = external,
            provider =
                state.externalProviders.firstOrNull {
                    it.providerId == external.account.providerId
                },
            onRefresh = { actions.onRefreshExternal(external.account.id) },
            onRemove = { actions.onRemoveExternal(external.account.id) },
            modifier = modifier,
        )
    }
    items(state.externalProviders, key = { "provider-${it.providerId.value}" }) { option ->
        Button(onClick = { actions.onConnectExternal(option.providerId) }, modifier = modifier) {
            Text("Connect ${option.displayName}")
        }
    }
}

/** [provider] is null when the connector of the account is not installed any more. */
@Composable
private fun ExternalAccountItem(
    external: ExternalAccountState,
    provider: ExternalProviderOption?,
    onRefresh: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = external.account.nickname ?: external.account.label,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = provider?.displayName ?: external.account.providerId.value,
                style = MaterialTheme.typography.bodyMedium,
            )
            external.snapshot?.let { snapshot ->
                snapshot.planLabel?.let { plan ->
                    Text(text = plan, style = MaterialTheme.typography.bodySmall)
                }
                snapshot.windows.forEach { window ->
                    Text(
                        text = "${window.label}: ${window.remainingPercent.toInt()}% remaining",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (provider == null) {
                Text(
                    text =
                        "Provider unavailable — reinstall or re-enable its connector to " +
                            "refresh this account.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            external.lastError?.let { error ->
                Text(
                    text = "Last refresh: ${error.name.lowercase()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    enabled = provider != null && external.account.isEnabled,
                    onClick = onRefresh,
                ) {
                    Text("Refresh")
                }
                TextButton(onClick = onRemove) { Text("Remove") }
            }
        }
    }
}
