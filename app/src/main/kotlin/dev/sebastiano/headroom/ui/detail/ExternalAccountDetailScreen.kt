package dev.sebastiano.headroom.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.sebastiano.headroom.model.ExternalAccountState
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.QuotaWindow
import dev.sebastiano.headroom.model.UsagePoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Detail surface for runtime-installed providers; deliberately independent of built-in Provider. */
@Composable
fun ExternalAccountDetailScreen(
    account: ExternalAccountState,
    providerName: String,
    history: (String, String) -> Flow<List<UsagePoint>>,
    onBack: () -> Unit,
    onRefresh: suspend () -> Unit,
    onRemove: suspend () -> Unit,
    onReconnect: suspend () -> Unit,
    onSetEnabled: suspend (Boolean) -> Unit,
    onRename: suspend (String?) -> Unit,
    onRemoved: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var busy by remember(account.account.id) { mutableStateOf(false) }
    var removeConfirmation by remember { mutableStateOf(false) }
    var renameDialog by remember { mutableStateOf(false) }
    var nickname by remember(account.account.id, account.account.nickname) { mutableStateOf(account.account.nickname.orEmpty()) }
    var actionError by remember(account.account.id) { mutableStateOf<String?>(null) }
    val isWorking = busy || account.isRefreshing

    if (renameDialog) {
        AlertDialog(
            onDismissRequest = { if (!isWorking) renameDialog = false },
            title = { Text("Rename account") },
            text = {
                OutlinedTextField(
                    value = nickname,
                    onValueChange = { nickname = it },
                    singleLine = true,
                    label = { Text("Account name") },
                    supportingText = { Text("Leave empty to use the provider's default name.") },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isWorking,
                    onClick = {
                        busy = true
                        actionError = null
                        scope.launch {
                            try {
                                onRename(nickname.trim().takeIf { it.isNotEmpty() })
                                renameDialog = false
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Throwable) {
                                actionError = failure.message ?: "Could not rename this account"
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(enabled = !isWorking, onClick = { renameDialog = false }) { Text("Cancel") }
            },
        )
    }

    if (removeConfirmation) {
        AlertDialog(
            onDismissRequest = { removeConfirmation = false },
            title = { Text("Remove external account?") },
            text = { Text("This removes the locally stored sign-in and quota history for this account. It does not revoke the provider's remote session.") },
            confirmButton = {
                TextButton(
                    enabled = !isWorking,
                    onClick = {
                        removeConfirmation = false
                        busy = true
                        actionError = null
                        scope.launch {
                            try {
                                onRemove()
                                onRemoved()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Throwable) {
                                actionError = failure.message ?: "Could not remove this account"
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { removeConfirmation = false }) { Text("Cancel") }
            },
        )
    }

    Surface(
        modifier = modifier.fillMaxSize().testTag("external-account-detail"),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onBack) { Text("Back") }
                TextButton(enabled = !isWorking, onClick = { removeConfirmation = true }) { Text("Remove account") }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = account.account.nickname ?: account.account.label,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    enabled = !isWorking,
                    onClick = {
                        nickname = account.account.nickname.orEmpty()
                        renameDialog = true
                    },
                ) { Text("Rename") }
            }
            Text(providerName, style = MaterialTheme.typography.titleMedium)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    if (account.account.isEnabled) "Account enabled" else "Account disabled",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (account.account.isEnabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.error,
                )
                TextButton(
                    enabled = !isWorking,
                    onClick = {
                        busy = true
                        actionError = null
                        scope.launch {
                            try {
                                onSetEnabled(!account.account.isEnabled)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Throwable) {
                                actionError = failure.message ?: "Could not update this account"
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text(if (account.account.isEnabled) "Disable" else "Enable") }
            }
            account.snapshot?.planLabel?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            account.snapshot?.balance?.let { balance ->
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Available balance", style = MaterialTheme.typography.labelMedium)
                        Text("${balance.amount} ${balance.unit}", style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
            account.snapshot?.let { snapshot ->
                Text("Quota windows", style = MaterialTheme.typography.titleMedium)
                snapshot.windows.forEach { window -> ExternalQuotaWindow(account.account.id, window, history) }
                Text(
                    text = "Last successful sync: ${snapshot.fetchedAt}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } ?: Text(
                "No successful quota snapshot yet. Refresh the account to fetch its current limits.",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (account.lastError == QuotaErrorKind.Auth) {
                TextButton(
                    enabled = !isWorking && account.account.isEnabled,
                    onClick = {
                        busy = true
                        actionError = null
                        scope.launch {
                            try {
                                onReconnect()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Throwable) {
                                actionError = failure.message ?: "Could not sign in again"
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text("Sign in again") }
            }
            account.lastError?.let { error ->
                Text(
                    text = "Last quota refresh failed: ${error.name.lowercase().replace('_', ' ')}",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            actionError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            Button(
                enabled = !busy && account.account.isEnabled,
                onClick = {
                    busy = true
                    actionError = null
                    scope.launch {
                        try {
                            onRefresh()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Throwable) {
                            actionError = failure.message ?: "Could not refresh this account"
                        } finally {
                            busy = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (isWorking) "Refreshing…" else "Refresh quota") }
        }
    }
}

@Composable
private fun ExternalQuotaWindow(
    accountId: String,
    window: QuotaWindow,
    history: (String, String) -> Flow<List<UsagePoint>>,
) {
    val points by history(accountId, window.id).collectAsStateWithLifecycle(initialValue = emptyList())
    val progress = (window.usedPercent / 100.0).coerceIn(0.0, 1.0).toFloat()
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("external-quota-window-${window.id}"),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(window.label, style = MaterialTheme.typography.titleSmall)
                Text(if (window.isUnlimited) "Unlimited" else "${window.usedPercent.toInt()}% used", style = MaterialTheme.typography.labelLarge)
            }
            if (!window.isUnlimited) {
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (window.usedAmount != null && window.limitAmount != null) {
                Text("${window.usedAmount} / ${window.limitAmount} ${window.amountUnit.orEmpty()}", style = MaterialTheme.typography.bodySmall)
            }
            window.resetsAt?.let { Text("Resets at $it", style = MaterialTheme.typography.bodySmall) }
            if (points.isNotEmpty()) {
                HorizontalDivider()
                Text("Recent history", style = MaterialTheme.typography.labelMedium)
                points.takeLast(5).asReversed().forEach { point ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(point.at.toString(), style = MaterialTheme.typography.bodySmall)
                        Text("${point.usedPercent.toInt()}%", style = MaterialTheme.typography.bodySmall)
                    }
                }
            } else {
                Text("History will appear after quota samples have been collected.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
