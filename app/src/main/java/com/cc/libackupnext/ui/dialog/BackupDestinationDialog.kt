package com.cc.libackupnext.ui.dialog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.cc.libackupnext.data.BackupDestination
import com.cc.libackupnext.ui.di.LocalRepoAdmin
import com.cc.libackupnext.ui.di.LocalRepoDisplay
import kotlinx.coroutines.launch

/** Select an account and backup destination. The service validates before callback. */
@Composable
fun BackupDestinationDialog(
    onDismiss: () -> Unit,
    onSelected: () -> Unit
) {
    val admin = LocalRepoAdmin.current
    val display = LocalRepoDisplay.current
    val scope = rememberCoroutineScope()
    // Capture fresh account summaries and destination list for each opening.
    val accounts = display.accountSummaries
    val destinations = remember(accounts) { admin.destinations() }
    val accountChoices = accounts
    val initialAccountId = accountChoices.firstOrNull { it.id == display.activeAccountId }?.id
        ?: accountChoices.firstOrNull()?.id.orEmpty()
    var selectedAccountId by remember(accounts, initialAccountId) { mutableStateOf(initialAccountId) }
    var cloudFilter by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val filtered = destinations.filter { destination ->
        destination.accountId == selectedAccountId && (cloudFilter == null || destination.cloud == cloudFilter)
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("选择备份目标") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (destinations.isEmpty()) {
                    Text("暂无可用备份目标，请先在账户设置中配置账户和仓库。")
                } else {
                    Text("账户", style = MaterialTheme.typography.labelLarge)
                    accountChoices.forEach { account ->
                        OutlinedButton(
                            onClick = { selectedAccountId = account.id; error = null },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (account.id == selectedAccountId) "✓ ${account.name}"
                                else account.name
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = cloudFilter == null, onClick = { cloudFilter = null }, label = { Text("全部") })
                        FilterChip(selected = cloudFilter == false, onClick = { cloudFilter = false }, label = { Text("本地") })
                        FilterChip(selected = cloudFilter == true, onClick = { cloudFilter = true }, label = { Text("云端") })
                    }
                    if (filtered.isEmpty()) {
                        Text("此账户没有符合筛选条件的目标。", style = MaterialTheme.typography.bodyMedium)
                    }
                    filtered.forEach { destination ->
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                            onClick = {
                                if (!busy) scope.launch {
                                    busy = true
                                    error = null
                                    try {
                                        val result = admin.selectDestination(destination.accountId, destination.location)
                                        result.onSuccess { onSelected() }
                                            .onFailure { error = it.message ?: "目标校验失败" }
                                    } catch (e: Exception) {
                                        error = e.message ?: "目标校验失败"
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                        ) {
                            Column {
                                Text(destination.name.ifBlank { if (destination.cloud) "云端仓库" else "本地仓库" })
                                Text(
                                    "${if (destination.cloud) "云端" else "本地"} · ${destination.address}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) CircularProgressIndicator()
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") } }
    )
}
