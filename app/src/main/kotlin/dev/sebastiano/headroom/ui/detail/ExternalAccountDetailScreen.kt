package dev.sebastiano.headroom.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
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
import dev.sebastiano.headroom.model.ExternalQuotaSnapshot
import dev.sebastiano.headroom.model.QuotaBalance
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.QuotaWindow
import dev.sebastiano.headroom.model.UsagePoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

private const val PERCENT = 100.0
private const val RECENT_POINTS = 5

/** Detail surface for runtime-installed providers; independent of the built-in Provider. */
@Composable
fun ExternalAccountDetailScreen(
    account: ExternalAccountState,
    providerName: String,
    actions: ExternalAccountActions,
    onBack: () -> Unit,
    onRemoveFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val id = account.account.id
    val scope = rememberCoroutineScope()
    val runner = remember(id) { ActionRunner(scope) }
    var removeConfirmation by remember { mutableStateOf(false) }
    var renameDialog by remember { mutableStateOf(false) }
    val isWorking = runner.busy || account.isRefreshing

    if (renameDialog) {
        RenameDialog(
            currentName = account.account.nickname.orEmpty(),
            enabled = !isWorking,
            onConfirm = { name ->
                runner.run("Could not rename this account") {
                    actions.rename(id, name)
                    renameDialog = false
                }
            },
            onDismiss = { renameDialog = false },
        )
    }
    if (removeConfirmation) {
        RemoveDialog(
            enabled = !isWorking,
            onConfirm = {
                removeConfirmation = false
                runner.run("Could not remove this account") {
                    actions.remove(id)
                    onRemoveFinish()
                }
            },
            onDismiss = { removeConfirmation = false },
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
            AccountHeader(
                name = account.account.nickname ?: account.account.label,
                providerName = providerName,
                enabled = !isWorking,
                onBack = onBack,
                onRemove = { removeConfirmation = true },
                onRename = { renameDialog = true },
            )
            EnabledRow(
                isEnabled = account.account.isEnabled,
                canChange = !isWorking,
                onToggle = {
                    runner.run("Could not update this account") {
                        actions.setEnabled(id, !account.account.isEnabled)
                    }
                },
            )
            QuotaSummary(id, account.snapshot, actions)
            if (account.lastError == QuotaErrorKind.Auth) {
                TextButton(
                    enabled = !isWorking && account.account.isEnabled,
                    onClick = {
                        runner.run("Could not sign in again") { actions.reconnect(id) }
                    },
                ) {
                    Text("Sign in again")
                }
            }
            account.lastError?.let { error ->
                ErrorText(
                    "Last quota refresh failed: ${error.name.lowercase().replace('_', ' ')}",
                )
            }
            runner.error?.let { ErrorText(it) }
            Button(
                enabled = !runner.busy && account.account.isEnabled,
                onClick = {
                    runner.run("Could not refresh this account") { actions.refresh(id) }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (isWorking) "Refreshing…" else "Refresh quota")
            }
        }
    }
}

/** Runs one account action at a time and keeps why the last one failed. */
@Stable
private class ActionRunner(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    fun run(failureMessage: String, action: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (
                // Whatever the provider or the store threw is shown to the user.
                @Suppress("TooGenericExceptionCaught") failure: Throwable,) {
                error = failure.message ?: failureMessage
            } finally {
                busy = false
            }
        }
    }
}

@Composable
private fun RenameDialog(
    currentName: String,
    enabled: Boolean,
    onConfirm: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var nickname by remember { mutableStateOf(currentName) }
    AlertDialog(
        onDismissRequest = { if (enabled) onDismiss() },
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
                enabled = enabled,
                onClick = { onConfirm(nickname.trim().takeIf { it.isNotEmpty() }) },
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(enabled = enabled, onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun RemoveDialog(enabled: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove external account?") },
        text = {
            Text(
                "This removes the locally stored sign-in and quota history for this account. " +
                    "It does not revoke the provider's remote session.",
            )
        },
        confirmButton = { TextButton(enabled = enabled, onClick = onConfirm) { Text("Remove") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ColumnScope.AccountHeader(
    name: String,
    providerName: String,
    enabled: Boolean,
    onBack: () -> Unit,
    onRemove: () -> Unit,
    onRename: () -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = onBack) { Text("Back") }
        TextButton(enabled = enabled, onClick = onRemove) { Text("Remove account") }
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            text = name,
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.weight(1f),
        )
        TextButton(enabled = enabled, onClick = onRename) { Text("Rename") }
    }
    Text(providerName, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun EnabledRow(isEnabled: Boolean, canChange: Boolean, onToggle: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            if (isEnabled) "Account enabled" else "Account disabled",
            style = MaterialTheme.typography.bodyMedium,
            color =
                if (isEnabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.error,
        )
        TextButton(enabled = canChange, onClick = onToggle) {
            Text(if (isEnabled) "Disable" else "Enable")
        }
    }
}

/** The plan, balance and windows of the last successful sync. */
@Composable
private fun ColumnScope.QuotaSummary(
    accountId: String,
    snapshot: ExternalQuotaSnapshot?,
    actions: ExternalAccountActions,
) {
    if (snapshot == null) {
        Text(
            "No successful quota snapshot yet. Refresh the account to fetch its current limits.",
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    snapshot.planLabel?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    snapshot.balance?.let { BalanceCard(it) }
    Text("Quota windows", style = MaterialTheme.typography.titleMedium)
    snapshot.windows.forEach { window ->
        ExternalQuotaWindow(accountId, window, actions.quotaHistory)
    }
    Text(
        text = "Last successful sync: ${snapshot.fetchedAt}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun BalanceCard(balance: QuotaBalance) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("Available balance", style = MaterialTheme.typography.labelMedium)
            Text("${balance.amount} ${balance.unit}", style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable
private fun ErrorText(text: String) {
    Text(
        text = text,
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun ExternalQuotaWindow(
    accountId: String,
    window: QuotaWindow,
    history: (String, String) -> Flow<List<UsagePoint>>,
) {
    val points by
        history(accountId, window.id).collectAsStateWithLifecycle(initialValue = emptyList())
    val progress = (window.usedPercent / PERCENT).coerceIn(0.0, 1.0).toFloat()
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("external-quota-window-${window.id}"),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(window.label, style = MaterialTheme.typography.titleSmall)
                Text(
                    if (window.isUnlimited) "Unlimited" else "${window.usedPercent.toInt()}% used",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            if (!window.isUnlimited) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (window.usedAmount != null && window.limitAmount != null) {
                Text(
                    "${window.usedAmount} / ${window.limitAmount} ${window.amountUnit.orEmpty()}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            window.resetsAt?.let {
                Text("Resets at $it", style = MaterialTheme.typography.bodySmall)
            }
            if (points.isNotEmpty()) {
                HorizontalDivider()
                Text("Recent history", style = MaterialTheme.typography.labelMedium)
                points.takeLast(RECENT_POINTS).asReversed().forEach { point ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(point.at.toString(), style = MaterialTheme.typography.bodySmall)
                        Text(
                            "${point.usedPercent.toInt()}%",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            } else {
                Text(
                    "History will appear after quota samples have been collected.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
