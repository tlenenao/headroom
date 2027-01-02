package dev.sebastiano.headroom.ui.overview

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.sebastiano.headroom.model.ExternalAccountState
import dev.sebastiano.headroom.ui.components.SectionLabel
import dev.sebastiano.headroom.ui.home.HomeUiState

/** One card per account of a runtime-installed provider, under their own heading. */
internal fun LazyGridScope.externalAccountCards(state: HomeUiState, onOpen: (String) -> Unit) {
    if (state.externalAccounts.isEmpty()) return
    fullWidth("external-providers-section") { SectionLabel("Connected external providers") }
    itemsIndexed(
        state.externalAccounts,
        key = { _, external -> "external-${external.account.id}" },
    ) { _, external ->
        val providerId = external.account.providerId.value
        ExternalAccountCard(
            external = external,
            providerName = state.externalProviderNames[providerId] ?: providerId,
            onClick = { onOpen(external.account.id) },
        )
    }
}

@Composable
private fun ExternalAccountCard(
    external: ExternalAccountState,
    providerName: String,
    onClick: () -> Unit,
) {
    Surface(
        modifier =
            Modifier.fillMaxWidth()
                .clickable(onClick = onClick)
                .testTag("external-account-${external.account.id}"),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = external.account.nickname ?: external.account.label,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = providerName + external.snapshot?.planLabel?.let { " · $it" }.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
            )
            external.snapshot?.windows?.forEach { window ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(window.label, style = MaterialTheme.typography.bodySmall)
                    Text(
                        text = "${window.usedPercent.toInt()}% used",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (external.isRefreshing) {
                Text("Refreshing quota…", style = MaterialTheme.typography.bodySmall)
            }
            external.lastError?.let { error ->
                Text(
                    text = "Quota refresh: ${error.name.lowercase()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
